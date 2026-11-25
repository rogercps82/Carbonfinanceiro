package com.example

import android.content.Context
import androidx.room.Room
import androidx.room.withTransaction
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AccountEntity
import com.example.data.local.VexFinDatabase
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.model.AccountType
import com.example.domain.model.AuditLogFormatter
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.FinancialRulesEngine
import com.example.integration.adx.AdxCanonicalJson
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxJsonValue
import com.example.integration.adx.AdxManifestV1
import com.example.integration.adx.AdxPackageReader
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.AdxReceiptItemOutcomeV1
import com.example.integration.adx.AdxReceiptStatusV1
import com.example.integration.adx.AdxReceiverEngine
import com.example.integration.adx.AdxSyncType
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.security.KeyPair
import java.util.Base64
import java.util.Calendar
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Targeted integration test suite for Round 1 Audit Corrections:
 * 1. Closed/reconciled period protection on local write flows.
 * 2. Legitimate open-month operations referencing closed-month vehicle events.
 * 3. Partial reimbursement receipts across different months (Jan R$100 + Feb R$100 = R$200) — local & ADX.
 * 4. ADX reimport idempotency without duplicating payments or overwriting prior months.
 * 5. Traceable ADX conflict lifecycle (OPEN -> RESOLVED only after confirmed import/idempotency).
 * 6. ADX tombstone without linkedTx referencing a closed-period VehicleEventEntity.
 * 7. Room transaction atomicity on closeOrReconcilePeriod() and reopenPeriod() under write faults.
 * 8. Preservation of historical append-only closing snapshots across reopen + second close.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Round1TargetedIntegrityTest {

    private lateinit var db: VexFinDatabase
    private lateinit var repo: FinanceRepository
    private lateinit var senderKeyPair: KeyPair
    private lateinit var trustStore: InMemoryAdxKeyTrustStore
    private lateinit var adxEngine: AdxReceiverEngine

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int): Long =
        Calendar.getInstance().apply {
            set(year, monthZeroBased, day, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    private fun uuid(prefix: Int, idx: Int): String =
        String.format(Locale.US, "%08d-1234-4123-8123-%012d", prefix, idx)

    @Before
    fun setup() = runTest {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, VexFinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repo = FinanceRepository(db)
        repo.ensureStructuralDefaults()

        db.accountDao().upsert(
            AccountEntity(
                id = "acc_main",
                name = "Conta Principal",
                institution = "Banco Teste",
                type = AccountType.CHECKING,
                initialBalanceCents = 100_000L
            )
        )
        db.accountDao().upsert(
            AccountEntity(
                id = "acc_save",
                name = "Reserva",
                institution = "Banco Teste",
                type = AccountType.SAVINGS,
                initialBalanceCents = 50_000L
            )
        )

        senderKeyPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        trustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender(AdxProtocolConstants.EXPECTED_SOURCE_APP, senderKeyPair.public)
        }
        adxEngine = AdxReceiverEngine(
            adxReceiverDao = db.adxReceiverDao(),
            adxImportDao = db.adxImportDao(),
            accountDao = db.accountDao(),
            transactionDao = db.transactionDao(),
            vehicleDao = db.vehicleDao(),
            reimbursementDao = db.reimbursementDao(),
            periodDao = db.periodDao(),
            auditLogDao = db.auditLogDao(),
            trustStore = trustStore,
            runInTransaction = { block -> db.withTransaction { block() } }
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    // =========================================================================
    // 1. Escrita local em período fechado (createTransfer, registerVehicleEvent,
    //    requestReimbursement, receiveReimbursement)
    // =========================================================================
    @Test
    fun test01_localWriteFlows_blockClosedAndReconciledPeriods_andAllowExplicitOverride() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val jan20 = dateMillis(2026, Calendar.JANUARY, 20)
        val veh = (repo.createVehicle("Corolla", "ABC1D23", 10_000.0, 200L) as OperationResult.Success).data

        // Create an open-period WORK trip in Jan first so we have a reimbursement to test request/receive
        val tripRes = repo.registerVehicleEvent(
            vehicleId = veh.id,
            costType = VehicleCostType.TRIP,
            tripMode = TripMode.WORK,
            description = "Viagem Cliente Jan",
            amountCents = 0L,
            distanceKm = 100.0, // 100 * 200c = R$ 200,00
            liters = 0.0,
            tollSource = null,
            accountId = null,
            eventDateMillis = jan15
        )
        assertTrue(tripRes is OperationResult.Success)
        val reimb = db.reimbursementDao().getAllOnce().single()

        // Close January 2026
        val closeRes = repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan20)
        assertTrue(closeRes is OperationResult.Success)

        val txCountBefore = db.transactionDao().getAllOnce().size
        val evCountBefore = db.vehicleDao().getVehicleEventsOnce().size

        // 1a. createTransfer in closed Jan -> blocked
        val transferBlocked = repo.createTransfer(
            fromAccountId = "acc_main",
            toAccountId = "acc_save",
            amountCents = 10_000L,
            description = "Transferência Jan",
            transferDateMillis = jan20
        )
        assertTrue(transferBlocked is OperationResult.PeriodConflict)
        assertEquals("2026-01", (transferBlocked as OperationResult.PeriodConflict).periodKey)

        // 1b. registerVehicleEvent in closed Jan -> blocked (no tx, no event, no reimbursement)
        val eventBlocked = repo.registerVehicleEvent(
            vehicleId = veh.id,
            costType = VehicleCostType.FUEL,
            tripMode = TripMode.PERSONAL,
            description = "Abastecimento Jan",
            amountCents = 25_000L,
            distanceKm = 0.0,
            liters = 40.0,
            tollSource = null,
            accountId = "acc_main",
            eventDateMillis = jan20
        )
        assertTrue(eventBlocked is OperationResult.PeriodConflict)

        // 1c. requestReimbursement dated in closed Jan -> blocked
        val reqBlocked = repo.requestReimbursement(
            reimbursementId = reimb.id,
            requestDateMillis = jan20
        )
        assertTrue(reqBlocked is OperationResult.PeriodConflict)
        assertEquals(ReimbursementStatus.PENDING_DUE, db.reimbursementDao().getById(reimb.id)!!.status)

        // 1d. receiveReimbursement dated in closed Jan -> blocked
        val recvBlocked = repo.receiveReimbursement(
            reimbursementId = reimb.id,
            receivedAmountCents = 10_000L,
            targetAccountId = "acc_main",
            receiptDateMillis = jan20
        )
        assertTrue(recvBlocked is OperationResult.PeriodConflict)
        assertEquals(0L, db.reimbursementDao().getById(reimb.id)!!.amountReceivedCents)

        // Confirm ZERO silent mutations happened
        assertEquals(txCountBefore, db.transactionDao().getAllOnce().size)
        assertEquals(evCountBefore, db.vehicleDao().getVehicleEventsOnce().size)

        // Explicit manual override succeeds and logs audit tag
        val transferOverride = repo.createTransfer(
            fromAccountId = "acc_main",
            toAccountId = "acc_save",
            amountCents = 10_000L,
            description = "Transferência Autorizada",
            transferDateMillis = jan20,
            manualPeriodOverride = true
        )
        assertTrue(transferOverride is OperationResult.Success)
        val transferLogs = db.auditLogDao().getLogsForEntityOnce("TRANSFER", (transferOverride as OperationResult.Success).data.id)
        assertTrue(transferLogs.any { it.summary.contains("Resolução manual em período fechado") })
    }

    // =========================================================================
    // 2. Operação legítima em mês aberto referente a evento de mês anterior fechado
    // =========================================================================
    @Test
    fun test02_openMonthOperations_referencingClosedMonthVehicleEvent_areAllowed() = runTest {
        val jan18 = dateMillis(2026, Calendar.JANUARY, 18)
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val veh = (repo.createVehicle("Civic", "XYZ9K88", 20_000.0, 200L) as OperationResult.Success).data

        // Trip happens in Jan (R$ 200,00 due)
        assertTrue(
            repo.registerVehicleEvent(
                vehicleId = veh.id,
                costType = VehicleCostType.TRIP,
                tripMode = TripMode.WORK,
                description = "Viagem Jan Fechado",
                amountCents = 0L,
                distanceKm = 100.0,
                liters = 0.0,
                tollSource = null,
                accountId = null,
                eventDateMillis = jan18
            ) is OperationResult.Success
        )
        val reimb = db.reimbursementDao().getAllOnce().single()

        // Close Jan 2026 (Feb 2026 remains OPEN)
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan18 + 86_400_000L) is OperationResult.Success)

        // Request and Receive in OPEN Feb 2026 must NOT be blocked by Jan's closed status!
        val reqFeb = repo.requestReimbursement(reimb.id, requestDateMillis = feb05)
        assertTrue(reqFeb is OperationResult.Success)
        assertEquals(ReimbursementStatus.REQUESTED, db.reimbursementDao().getById(reimb.id)!!.status)

        val recvFeb = repo.receiveReimbursement(
            reimbursementId = reimb.id,
            receivedAmountCents = 20_000L,
            targetAccountId = "acc_main",
            receiptDateMillis = feb05
        )
        assertTrue(recvFeb is OperationResult.Success)

        val txs = db.transactionDao().getAllOnce()
        val janSnapshot = FinancialRulesEngine.computeMonthlyControlSnapshotForKey(
            "2026-01", txs, db.vehicleDao().getVehicleEventsOnce(), db.reimbursementDao().getAllOnce(), db.periodDao().getPeriodsOnce(), feb05
        )
        val febSnapshot = FinancialRulesEngine.computeMonthlyControlSnapshotForKey(
            "2026-02", txs, db.vehicleDao().getVehicleEventsOnce(), db.reimbursementDao().getAllOnce(), db.periodDao().getPeriodsOnce(), feb05
        )
        assertEquals(0L, janSnapshot.incomeEffectiveCents)
        assertEquals(20_000L, febSnapshot.incomeEffectiveCents)
        assertEquals(0L, (db.reimbursementDao().getById(reimb.id)!!.amountDueCents - db.reimbursementDao().getById(reimb.id)!!.amountReceivedCents))
    }

    // =========================================================================
    // 3. Recebimentos parciais em competências diferentes (Local: Jan R$100 + Fev R$100 = R$200)
    // =========================================================================
    @Test
    fun test03_localPartialReimbursementReceipts_acrossJanAndFeb_preserveBothCompetencies() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan25 = dateMillis(2026, Calendar.JANUARY, 25)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val veh = (repo.createVehicle("Onix", "DEF4G56", 15_000.0, 200L) as OperationResult.Success).data

        assertTrue(
            repo.registerVehicleEvent(
                vehicleId = veh.id,
                costType = VehicleCostType.TRIP,
                tripMode = TripMode.WORK,
                description = "Viagem 100km",
                amountCents = 0L,
                distanceKm = 100.0, // R$ 200,00
                liters = 0.0,
                tollSource = null,
                accountId = null,
                eventDateMillis = jan10
            ) is OperationResult.Success
        )
        val reimb = db.reimbursementDao().getAllOnce().single()
        assertEquals(20_000L, reimb.amountDueCents)

        // January partial receipt: R$ 100,00
        val rJan = repo.receiveReimbursement(reimb.id, 10_000L, "acc_main", receiptDateMillis = jan25)
        assertTrue(rJan is OperationResult.Success)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, db.reimbursementDao().getById(reimb.id)!!.status)
        assertEquals(10_000L, db.reimbursementDao().getById(reimb.id)!!.amountReceivedCents)

        // Close January after conference
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan25 + 1000L) is OperationResult.Success)

        // February second partial receipt: R$ 100,00 (legitimate receipt in OPEN Feb!)
        val rFeb = repo.receiveReimbursement(reimb.id, 10_000L, "acc_main", receiptDateMillis = feb10)
        assertTrue(rFeb is OperationResult.Success)

        val finalReimb = db.reimbursementDao().getById(reimb.id)!!
        assertEquals(ReimbursementStatus.RECEIVED, finalReimb.status)
        assertEquals(20_000L, finalReimb.amountReceivedCents)
        assertEquals(0L, finalReimb.amountDueCents - finalReimb.amountReceivedCents)

        // Two distinct receipt transactions, both linked to same reimbursementId, with preserved dates!
        val linkedTxs = db.transactionDao().getByReimbursementId(reimb.id)
        assertEquals(2, linkedTxs.size)
        assertNotEquals(linkedTxs[0].id, linkedTxs[1].id)
        assertEquals(10_000L, linkedTxs[0].effectiveAmountCents)
        assertEquals(jan25, linkedTxs[0].settlementDateMillis)
        assertEquals(10_000L, linkedTxs[1].effectiveAmountCents)
        assertEquals(feb10, linkedTxs[1].settlementDateMillis)

        // Monthly control snapshots verify Jan keeps R$ 100 and Feb receives R$ 100
        val allTxs = db.transactionDao().getAllOnce()
        val allEvents = db.vehicleDao().getVehicleEventsOnce()
        val allReimbs = db.reimbursementDao().getAllOnce()
        val allPeriods = db.periodDao().getPeriodsOnce()
        val janSnap = FinancialRulesEngine.computeMonthlyControlSnapshotForKey("2026-01", allTxs, allEvents, allReimbs, allPeriods, feb10)
        val febSnap = FinancialRulesEngine.computeMonthlyControlSnapshotForKey("2026-02", allTxs, allEvents, allReimbs, allPeriods, feb10)
        assertEquals(10_000L, janSnap.incomeEffectiveCents)
        assertEquals(10_000L, febSnap.incomeEffectiveCents)
        assertEquals(10_000L, janSnap.reimbursementInflowsInMonthCents)
        assertEquals(10_000L, febSnap.reimbursementInflowsInMonthCents)
    }

    // =========================================================================
    // 3b & 4. Recebimentos parciais ADX em meses distintos + Reimportação sem duplicação
    // =========================================================================
    @Test
    fun test04_adxPartialReimbursementPayments_acrossMonths_andReimportIdempotency() = runTest {
        val jan12 = dateMillis(2026, Calendar.JANUARY, 12)
        val jan24 = dateMillis(2026, Calendar.JANUARY, 24)
        val feb06 = dateMillis(2026, Calendar.FEBRUARY, 6)

        val vehUuid = uuid(1, 1)
        val tripUuid = uuid(2, 1)
        val revKmUuid = uuid(3, 1)
        val payJanUuid = uuid(4, 1)
        val payFebUuid = uuid(4, 2)

        // Package 1: Trip WORK in Jan (200 km * R$ 1,00 = R$ 200,00) + revenue_entries PENDING_DUE
        val pkg1 = buildAdxPackageBytes(
            packageId = "PKG-R1-PARTIAL-01",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Virtus")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("200"),
                    "rate_per_km" to AdxJsonValue.Num("1.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan12.toString())
                ))),
                "revenue_entries" to listOf(recordObj(revKmUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "status" to AdxJsonValue.Str("PENDING_DUE"),
                    "event_date_millis" to AdxJsonValue.Num(jan12.toString())
                )))
            ),
            links = listOf(
                linkObj(uuid(9, 1), "trip_entries", tripUuid, "KM_REIMBURSEMENT_REVENUE", "revenue_entries", revKmUuid)
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkg1).overallStatus)

        // Package 2: Payment #1 in January (R$ 100,00)
        val pkgPayJan = buildAdxPackageBytes(
            packageId = "PKG-R1-PARTIAL-02",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "3",
            sourceCursorEnd = "4",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(recordObj(payJanUuid, 4, mapOf(
                    "revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "received_at_millis" to AdxJsonValue.Num(jan24.toString()),
                    "event_date_millis" to AdxJsonValue.Num(jan24.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgPayJan).overallStatus)

        // Close January 2026!
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan24 + 5000L) is OperationResult.Success)

        // Package 3: Payment #2 in OPEN February (R$ 100,00) -> MUST succeed without touching Jan or blocking on Jan!
        val pkgPayFeb = buildAdxPackageBytes(
            packageId = "PKG-R1-PARTIAL-03",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "4",
            sourceCursorEnd = "5",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(recordObj(payFebUuid, 5, mapOf(
                    "revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "received_at_millis" to AdxJsonValue.Num(feb06.toString()),
                    "event_date_millis" to AdxJsonValue.Num(feb06.toString())
                )))
            )
        )
        val rPayFeb = processBytes(pkgPayFeb)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rPayFeb.overallStatus)

        // Package 4: Reimport both payment records under a new packageId -> strictly DUPLICATE, ZERO duplication!
        val pkgReimport = buildAdxPackageBytes(
            packageId = "PKG-R1-PARTIAL-04-REIMPORT",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "3",
            sourceCursorEnd = "5",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(payJanUuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(jan24.toString()),
                        "event_date_millis" to AdxJsonValue.Num(jan24.toString())
                    )),
                    recordObj(payFebUuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revKmUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(feb06.toString()),
                        "event_date_millis" to AdxJsonValue.Num(feb06.toString())
                    ))
                )
            )
        )
        val rReimport = processBytes(pkgReimport)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rReimport.overallStatus)
        assertEquals(2, rReimport.duplicateCount)
        assertEquals(0, rReimport.importedCount)

        // Verify final state: 2 distinct receipt transactions, R$ 100 in Jan, R$ 100 in Feb, R$ 200 total received
        val reimb = db.reimbursementDao().getAllOnce().single()
        assertEquals(ReimbursementStatus.RECEIVED, reimb.status)
        assertEquals(20_000L, reimb.amountReceivedCents)
        assertEquals(0L, reimb.amountDueCents - reimb.amountReceivedCents)

        val reimbTxs = db.transactionDao().getByReimbursementId(reimb.id)
            .filter { it.status != TransactionStatus.CANCELLED }
        assertEquals(2, reimbTxs.size)
        assertEquals(10_000L, reimbTxs[0].effectiveAmountCents)
        assertEquals(jan24, reimbTxs[0].settlementDateMillis)
        assertEquals(10_000L, reimbTxs[1].effectiveAmountCents)
        assertEquals(feb06, reimbTxs[1].settlementDateMillis)

        val allTxs = db.transactionDao().getAllOnce()
        val allEvents = db.vehicleDao().getVehicleEventsOnce()
        val allReimbs = db.reimbursementDao().getAllOnce()
        val allPeriods = db.periodDao().getPeriodsOnce()
        val janSnap = FinancialRulesEngine.computeMonthlyControlSnapshotForKey("2026-01", allTxs, allEvents, allReimbs, allPeriods, feb06)
        val febSnap = FinancialRulesEngine.computeMonthlyControlSnapshotForKey("2026-02", allTxs, allEvents, allReimbs, allPeriods, feb06)
        assertEquals(10_000L, janSnap.incomeEffectiveCents)
        assertEquals(10_000L, febSnap.incomeEffectiveCents)
    }

    // =========================================================================
    // 5. Ciclo de vida dos conflitos ADX: OPEN -> RESOLVED apenas após confirmação real
    // =========================================================================
    @Test
    fun test05_adxConflictLifecycle_staysOpenOnRetryWhileClosed_andResolvesOnlyAfterConfirmedImport() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val feb15 = dateMillis(2026, Calendar.FEBRUARY, 15)
        val vehUuid = uuid(10, 1)
        val fuelOpenFebUuid = uuid(10, 2)
        val fuelClosedJanUuid = uuid(10, 3)

        // Close January 2026
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan15 + 1000L) is OperationResult.Success)

        // Package has: (1) vehicle, (2) open Feb fuel, (3) closed Jan fuel -> PARTIAL_ACK!
        val pkgBytes = buildAdxPackageBytes(
            packageId = "PKG-CONFLICT-LIFECYCLE-01",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Polo")))),
                "fuel_entries" to listOf(
                    recordObj(fuelOpenFebUuid, 2, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "amount_cents" to AdxJsonValue.Num("15000"),
                        "event_date_millis" to AdxJsonValue.Num(feb15.toString())
                    )),
                    recordObj(fuelClosedJanUuid, 3, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "amount_cents" to AdxJsonValue.Num("18000"),
                        "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                    ))
                )
            )
        )

        // Run 1: Jan is CLOSED -> PARTIAL_ACK, cursor stops at chg-2 (before conflict chg-3), conflict is OPEN
        val r1 = processBytes(pkgBytes)
        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, r1.overallStatus)
        assertEquals("chg-2", r1.confirmedCursor)
        val conflictsAfterRun1 = db.adxReceiverDao().getConflictsForPackage("PKG-CONFLICT-LIFECYCLE-01")
        assertEquals(1, conflictsAfterRun1.size)
        val originalConflict = conflictsAfterRun1.single()
        assertEquals("CLOSED_PERIOD_CONFLICT", originalConflict.conflictCode)
        assertEquals("OPEN", originalConflict.resolutionStatus)
        assertEquals(fuelClosedJanUuid, originalConflict.syncUuid)
        val originalReason = originalConflict.reason

        // Dry-run selection while still closed MUST NOT resolve conflict
        val rDry = processBytes(pkgBytes, dryRun = true)
        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, rDry.overallStatus)
        assertEquals("OPEN", db.adxReceiverDao().getConflictsForPackage("PKG-CONFLICT-LIFECYCLE-01").single().resolutionStatus)

        // Re-processing while Jan is STILL closed MUST keep conflict OPEN (and not spam duplicates)
        val rStillClosed = processBytes(pkgBytes)
        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, rStillClosed.overallStatus)
        assertEquals("chg-2", rStillClosed.confirmedCursor)
        val conflictsStillClosed = db.adxReceiverDao().getConflictsForPackage("PKG-CONFLICT-LIFECYCLE-01")
        assertEquals(1, conflictsStillClosed.size)
        assertEquals("OPEN", conflictsStillClosed.single().resolutionStatus)

        // Reopen January 2026 with mandatory justification
        assertTrue(repo.reopenPeriod("2026-01", "Liberar abastecimento ADX pendente", nowMillis = feb15) is OperationResult.Success)

        // Re-import package -> previously accepted items are DUPLICATE, previously blocked item is ACCEPTED!
        val rAfterReopen = processBytes(pkgBytes)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rAfterReopen.overallStatus)
        assertEquals("chg-3", rAfterReopen.confirmedCursor)
        assertEquals(1, rAfterReopen.importedCount)
        assertEquals(2, rAfterReopen.duplicateCount)
        assertEquals(0, rAfterReopen.conflictCount)

        // Conflict row is NOT deleted, original reason preserved, status is now RESOLVED, and audit trail exists!
        val conflictsAfterReopen = db.adxReceiverDao().getConflictsForPackage("PKG-CONFLICT-LIFECYCLE-01")
        assertEquals(1, conflictsAfterReopen.size)
        val resolvedConflict = conflictsAfterReopen.single()
        assertEquals(originalConflict.id, resolvedConflict.id)
        assertEquals("RESOLVED", resolvedConflict.resolutionStatus)
        assertEquals(originalReason, resolvedConflict.reason)
        assertTrue(db.adxReceiverDao().getAllUnresolvedConflictsOnce().isEmpty())

        val conflictAuditLogs = db.auditLogDao().getLogsForEntityOnce("ADX_CONFLICT", originalConflict.id)
        assertEquals(1, conflictAuditLogs.size)
        assertEquals("RESOLVED", conflictAuditLogs.single().action)
        assertTrue(conflictAuditLogs.single().summary.contains(originalReason))
    }

    // =========================================================================
    // 6. Tombstone sem linkedTx referente a evento de período fechado
    // =========================================================================
    @Test
    fun test06_adxTombstoneWithoutLinkedTx_respectsClosedVehicleEventDate_andResolvesAfterReopen() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val feb12 = dateMillis(2026, Calendar.FEBRUARY, 12)
        val vehUuid = uuid(20, 1)
        val tripUuid = uuid(20, 2)

        // Import WORK trip in Jan (generates VehicleEventEntity + PENDING_DUE ReimbursementEntity, NO linkedTx!)
        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-TOMB-01",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Tracker")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("120"),
                    "rate_per_km" to AdxJsonValue.Num("1.50"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimbBefore = db.reimbursementDao().getAllOnce().single()
        assertEquals(null, reimbBefore.linkedCashFlowTransactionId)
        assertTrue(db.transactionDao().getAllOnce().isEmpty())

        // Close January 2026
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan10 + 1000L) is OperationResult.Success)

        // Send tombstone with deletedAtMillis in OPEN February -> MUST be blocked because VehicleEventEntity is in CLOSED January!
        val pkgTombstone = buildAdxPackageBytes(
            packageId = "PKG-TOMB-02",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "2",
            sourceCursorEnd = "3",
            entitiesByType = mapOf("trip_entries" to emptyList()),
            tombstones = listOf(
                AdxJsonValue.Obj(linkedMapOf(
                    "syncUuid" to AdxJsonValue.Str(tripUuid),
                    "entityType" to AdxJsonValue.Str("trip_entries"),
                    "changeId" to AdxJsonValue.Str("chg-3"),
                    "changeSequence" to AdxJsonValue.Num("3"),
                    "deletedAtMillis" to AdxJsonValue.Num(feb12.toString())
                ))
            )
        )
        val rBlocked = processBytes(pkgTombstone)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rBlocked.overallStatus)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, rBlocked.itemConfirmations.single().outcome)
        assertFalse(db.adxReceiverDao().findMappingBySyncUuid(tripUuid)!!.isDeleted)

        val tombConflict = db.adxReceiverDao().getUnresolvedConflictsForSyncUuid(tripUuid).single()
        assertEquals("CLOSED_PERIOD_TOMBSTONE_CONFLICT", tombConflict.conflictCode)
        assertEquals("OPEN", tombConflict.resolutionStatus)

        // Reopen January -> reprocess tombstone -> ACCEPTED & conflict RESOLVED!
        assertTrue(repo.reopenPeriod("2026-01", "Autorizar exclusão de viagem", nowMillis = feb12) is OperationResult.Success)
        val rApplied = processBytes(pkgTombstone)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rApplied.overallStatus)
        assertTrue(db.adxReceiverDao().findMappingBySyncUuid(tripUuid)!!.isDeleted)
        assertTrue(db.adxReceiverDao().getUnresolvedConflictsForSyncUuid(tripUuid).isEmpty())
        assertEquals("RESOLVED", db.adxReceiverDao().getConflictsForPackage("PKG-TOMB-02").single().resolutionStatus)
    }

    // =========================================================================
    // 7 & 8. Atomicidade sob falha de escrita no fechamento/reabertura +
    //        Preservação de snapshots históricos append-only
    // =========================================================================
    @Test
    fun test07_and_08_periodCloseAndReopen_atomicRollbackOnWriteFault_andPreserveHistoricalSnapshots() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan31 = dateMillis(2026, Calendar.JANUARY, 31)
        val feb01 = dateMillis(2026, Calendar.FEBRUARY, 1)
        val feb02 = dateMillis(2026, Calendar.FEBRUARY, 2)

        // Seed a January income so snapshot has real values
        assertTrue(
            repo.createTransaction(
                title = "Serviço Jan",
                notes = "",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 50_000L,
                effectiveAmountCents = 50_000L,
                dateMillis = jan10,
                categoryId = "cat_inc_services",
                accountId = "acc_main"
            ) is OperationResult.Success
        )

        // (7a) Fault injection on audit_logs insert during closeOrReconcilePeriod -> MUST roll back financial_periods!
        val writableDb = db.openHelper.writableDatabase
        writableDb.execSQL(
            """
            CREATE TRIGGER fail_audit_insert
            BEFORE INSERT ON audit_logs
            BEGIN
                SELECT RAISE(ABORT, 'Simulated audit_logs write failure');
            END;
            """.trimIndent()
        )
        try {
            repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, note = "Fechamento 1", nowMillis = jan31)
            fail("Expected exception from simulated audit_logs write fault")
        } catch (_: Exception) {
            // Expected abort from SQLite trigger
        } finally {
            writableDb.execSQL("DROP TRIGGER IF EXISTS fail_audit_insert")
        }

        // Verify complete rollback: financial_periods must NOT be marked CLOSED without snapshot!
        assertTrue(db.periodDao().getPeriodsOnce().none { it.periodKey == "2026-01" && it.status == PeriodStatus.CLOSED })
        assertTrue(repo.getPeriodAuditLogsOnce("2026-01").isEmpty())

        // Close #1 succeeds cleanly now
        val close1 = repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, note = "Fechamento #1", nowMillis = jan31)
        assertTrue(close1 is OperationResult.Success)
        assertEquals(PeriodStatus.CLOSED, db.periodDao().getPeriodsOnce().single { it.periodKey == "2026-01" }.status)
        assertEquals(1, repo.getPeriodAuditLogsOnce("2026-01").size)

        // (7b) Fault injection on audit_logs insert during reopenPeriod -> MUST roll back financial_periods!
        writableDb.execSQL(
            """
            CREATE TRIGGER fail_audit_insert
            BEFORE INSERT ON audit_logs
            BEGIN
                SELECT RAISE(ABORT, 'Simulated audit_logs write failure on reopen');
            END;
            """.trimIndent()
        )
        try {
            repo.reopenPeriod("2026-01", "Reabertura com falha simulada", nowMillis = feb01)
            fail("Expected exception from simulated audit_logs write fault during reopen")
        } catch (_: Exception) {
            // Expected abort
        } finally {
            writableDb.execSQL("DROP TRIGGER IF EXISTS fail_audit_insert")
        }

        // Verify complete rollback: period MUST still be CLOSED with original closedAtMillis!
        val periodAfterFailedReopen = db.periodDao().getPeriodsOnce().single { it.periodKey == "2026-01" }
        assertEquals(PeriodStatus.CLOSED, periodAfterFailedReopen.status)
        assertEquals(jan31, periodAfterFailedReopen.closedAtMillis)
        assertEquals(1, repo.getPeriodAuditLogsOnce("2026-01").size)

        // (8) Reopen cleanly -> add adjustment in Jan -> Close #2 -> verify BOTH snapshots + REOPEN preserved append-only!
        assertTrue(repo.reopenPeriod("2026-01", "Incluir receita esquecida", nowMillis = feb01) is OperationResult.Success)
        assertTrue(
            repo.createTransaction(
                title = "Receita Complementar Jan",
                notes = "",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 25_000L,
                effectiveAmountCents = 25_000L,
                dateMillis = jan10,
                categoryId = "cat_inc_services",
                accountId = "acc_main"
            ) is OperationResult.Success
        )
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, note = "Fechamento #2", nowMillis = feb02) is OperationResult.Success)

        val logs = repo.getPeriodAuditLogsOnce("2026-01")
        assertEquals(3, logs.size)
        assertEquals("CLOSED", logs[0].action)
        assertEquals("REOPEN", logs[1].action)
        assertEquals("CLOSED", logs[2].action)

        val snap1 = AuditLogFormatter.parsePeriodSnapshot(logs[0].summary)
        val snap2 = AuditLogFormatter.parsePeriodSnapshot(logs[2].summary)
        assertNotNull(snap1)
        assertNotNull(snap2)
        assertEquals(50_000L, snap1!!.effectiveIncomeCents)
        assertEquals(75_000L, snap2!!.effectiveIncomeCents)

        val latest = FinancialRulesEngine.extractLatestClosingSnapshot("2026-01", logs)
        assertNotNull(latest)
        assertEquals(75_000L, latest!!.effectiveIncomeCents)
        assertEquals("Fechamento #2", latest.note)
    }

    // =========================================================================
    // Helpers for signed ADX 1.0 ZIP package construction
    // =========================================================================
    private suspend fun processBytes(bytes: ByteArray, dryRun: Boolean = false) =
        adxEngine.processPackage(
            (AdxPackageReader.readAndValidateBytes(bytes, trustStore) as AdxPackageReader.ReadOutcome.Parsed).pkg,
            dryRun = dryRun
        )

    private fun recordObj(
        syncUuid: String,
        changeSeq: Long,
        dataFields: Map<String, AdxJsonValue>,
        recordVersion: Long = 1L
    ): AdxJsonValue.Obj {
        val dataObj = AdxJsonValue.Obj(LinkedHashMap(dataFields))
        val contentDigest = AdxCryptoSecurity.computeCanonicalDigest(dataObj)
        return AdxJsonValue.Obj(
            linkedMapOf(
                "syncUuid" to AdxJsonValue.Str(syncUuid),
                "changeId" to AdxJsonValue.Str("chg-$changeSeq"),
                "changeSequence" to AdxJsonValue.Num(changeSeq.toString()),
                "recordVersion" to AdxJsonValue.Num(recordVersion.toString()),
                "contentDigest" to AdxJsonValue.Str(contentDigest),
                "data" to dataObj
            )
        )
    }

    private fun linkObj(
        linkUuid: String,
        fromType: String,
        fromUuid: String,
        relation: String,
        toType: String,
        toUuid: String
    ): AdxJsonValue.Obj = AdxJsonValue.Obj(
        linkedMapOf(
            "linkUuid" to AdxJsonValue.Str(linkUuid),
            "fromEntityType" to AdxJsonValue.Str(fromType),
            "fromSyncUuid" to AdxJsonValue.Str(fromUuid),
            "relation" to AdxJsonValue.Str(relation),
            "toEntityType" to AdxJsonValue.Str(toType),
            "toSyncUuid" to AdxJsonValue.Str(toUuid)
        )
    )

    private fun buildAdxPackageBytes(
        packageId: String,
        syncType: AdxSyncType,
        sourceCursorStart: String,
        sourceCursorEnd: String,
        entitiesByType: Map<String, List<AdxJsonValue.Obj>>,
        links: List<AdxJsonValue.Obj> = emptyList(),
        tombstones: List<AdxJsonValue.Obj> = emptyList()
    ): ByteArray {
        val protocolVersion = AdxProtocolConstants.SUPPORTED_PROTOCOL_VERSION
        val sourceApp = AdxProtocolConstants.EXPECTED_SOURCE_APP
        val destinationApp = AdxProtocolConstants.DESTINATION_APP
        val profile = AdxProtocolConstants.PROFILE_FINANCIAL_CORE

        val files = linkedMapOf<String, ByteArray>()
        val entityCountsMap = linkedMapOf<String, AdxJsonValue>()
        entitiesByType.forEach { (entityType, records) ->
            entityCountsMap[entityType] = AdxJsonValue.Num(records.size.toString())
            val json = AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(linkedMapOf("records" to AdxJsonValue.Arr(records))))
            files["entities/$entityType.json"] = json.toByteArray(StandardCharsets.UTF_8)
        }

        val manifestFields = linkedMapOf<String, AdxJsonValue>(
            "protocol_version" to AdxJsonValue.Str(protocolVersion),
            "package_id" to AdxJsonValue.Str(packageId),
            "source_app" to AdxJsonValue.Str(sourceApp),
            "destination_app" to AdxJsonValue.Str(destinationApp),
            "profile" to AdxJsonValue.Str(profile),
            "sync_type" to AdxJsonValue.Str(syncType.name),
            "exported_at_millis" to AdxJsonValue.Num("1770000000000"),
            "active_uuids" to AdxJsonValue.Arr(emptyList()),
            "entity_counts" to AdxJsonValue.Obj(entityCountsMap),
            "source_cursor_start" to AdxJsonValue.Str(sourceCursorStart),
            "source_cursor_end" to AdxJsonValue.Str(sourceCursorEnd)
        )
        files["manifest.json"] = AdxCanonicalJson.canonicalize(AdxJsonValue.Obj(manifestFields)).toByteArray(StandardCharsets.UTF_8)
        files["relationships/links.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("links" to AdxJsonValue.Arr(links)))
        ).toByteArray(StandardCharsets.UTF_8)
        files["deletions/tombstones.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("tombstones" to AdxJsonValue.Arr(tombstones)))
        ).toByteArray(StandardCharsets.UTF_8)
        files["attachments/index.json"] = AdxCanonicalJson.canonicalize(
            AdxJsonValue.Obj(linkedMapOf("attachments" to AdxJsonValue.Arr(emptyList())))
        ).toByteArray(StandardCharsets.UTF_8)

        val fileHashes = linkedMapOf<String, String>()
        files.forEach { (path, bytes) ->
            fileHashes[path] = AdxCryptoSecurity.sha256Hex(bytes)
        }
        val rootDigest = AdxCryptoSecurity.computeFramedRootDigest(fileHashes)
        val manifestForSig = AdxManifestV1(
            protocolVersion = protocolVersion,
            packageId = packageId,
            sourceApp = sourceApp,
            destinationApp = destinationApp,
            profile = profile,
            syncType = syncType,
            exportedAtMillis = 1770000000000L
        )
        val sigPayload = AdxPackageReader.buildSignaturePayload(manifestForSig, rootDigest)
        val signatureBase64 = Base64.getEncoder().encodeToString(
            AdxCryptoSecurity.signBytes(senderKeyPair.private, sigPayload)
        )
        val integrityObj = AdxJsonValue.Obj(
            linkedMapOf(
                "framing" to AdxJsonValue.Str(AdxCryptoSecurity.ROOT_FRAMING_V1),
                "hash_algorithm" to AdxJsonValue.Str("SHA-256"),
                "root_digest" to AdxJsonValue.Str(rootDigest),
                "signature_algorithm" to AdxJsonValue.Str(AdxCryptoSecurity.SIGNATURE_ALGORITHM_LABEL),
                "signature_base64" to AdxJsonValue.Str(signatureBase64),
                "files" to AdxJsonValue.Obj(
                    LinkedHashMap(fileHashes.entries.associate { (k, v) -> k to AdxJsonValue.Str(v) })
                )
            )
        )
        files["integrity.json"] = AdxCanonicalJson.canonicalize(integrityObj).toByteArray(StandardCharsets.UTF_8)

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos, StandardCharsets.UTF_8).use { zos ->
            files.forEach { (path, bytes) ->
                zos.putNextEntry(ZipEntry(path))
                zos.write(bytes)
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
