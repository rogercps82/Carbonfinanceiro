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
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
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
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
 * Targeted integration test suite for Round 1A:
 * Period protection for unseen `revenue_entries` + 1:N residual calculation with manual local receipts.
 * Runs against real in-memory Room v3 (`VexFinDatabase`), `FinanceRepository`, and `AdxReceiverEngine`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Round1ARevenueEntriesIntegrityTest {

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
        String.format(Locale.US, "%08d-1a1a-41a1-81a1-%012d", prefix, idx)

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
    // Teste 1 — KM inédito em período fechado (obrigação ainda inexistente)
    // =========================================================================
    @Test
    fun test01_newKmRevenueEntry_inClosedPeriod_withoutPriorObligation_conflictsWithoutPersisting() = runTest {
        val jan12 = dateMillis(2026, Calendar.JANUARY, 12)
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val vehUuid = uuid(1, 1)
        val tripUuid = uuid(1, 2)
        val revUuid = uuid(1, 3)

        // Import WORK trip in Jan without rate/amount -> creates VehicleEventEntity only, NO ReimbursementEntity yet
        val pkgTrip = buildAdxPackageBytes(
            packageId = "PKG-R1A-T1-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Onix"), "reimbursement_rate_per_km_cents" to AdxJsonValue.Num("0")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("0"),
                    "event_date_millis" to AdxJsonValue.Num(jan12.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgTrip).overallStatus)
        assertTrue(db.reimbursementDao().getAllOnce().isEmpty())
        assertTrue(db.transactionDao().getAllOnce().isEmpty())

        // Close January 2026
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan12 + 1000L) is OperationResult.Success)

        // Unseen KM revenue_entries linked to Jan trip (even with received_at_millis / event_date_millis in OPEN Feb!)
        val pkgNewKmRev = buildAdxPackageBytes(
            packageId = "PKG-R1A-T1-KM",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb05.toString())
                )))
            )
        )
        val receipt = processBytes(pkgNewKmRev)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, receipt.overallStatus)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, receipt.itemConfirmations.single().outcome)
        assertEquals(1, receipt.conflictCount)
        assertNull(receipt.confirmedCursor)

        val conflict = db.adxReceiverDao().getConflictsForPackage("PKG-R1A-T1-KM").single()
        assertEquals("CLOSED_PERIOD_CONFLICT", conflict.conflictCode)
        assertEquals("OPEN", conflict.resolutionStatus)
        assertTrue(db.reimbursementDao().getAllOnce().isEmpty())
        assertTrue(db.transactionDao().getAllOnce().isEmpty())
    }

    // =========================================================================
    // Teste 2 — Pedágio inédito em período RECONCILED (obrigação inexistente)
    // =========================================================================
    @Test
    fun test02_newTollRevenueEntry_inReconciledPeriod_withoutPriorObligation_conflictsWithoutPersisting() = runTest {
        val jan14 = dateMillis(2026, Calendar.JANUARY, 14)
        val feb06 = dateMillis(2026, Calendar.FEBRUARY, 6)
        val vehUuid = uuid(2, 1)
        val tripUuid = uuid(2, 2)
        val tollUuid = uuid(2, 3)
        val revUuid = uuid(2, 4)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T2-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Polo")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("50"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan14.toString())
                ))),
                "toll_entries" to listOf(recordObj(tollUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "amount_cents" to AdxJsonValue.Num("4500"),
                    "event_date_millis" to AdxJsonValue.Num(jan14.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimbsBefore = db.reimbursementDao().getAllOnce()
        assertEquals(1, reimbsBefore.size) // Only KM reimb exists; NO toll reimbursement yet!

        // Reconcile January 2026
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.RECONCILED, nowMillis = jan14 + 1000L) is OperationResult.Success)

        // Unseen Toll revenue_entries linked to Jan reconciled trip/toll, even with Feb open receipt date
        val pkgNewTollRev = buildAdxPackageBytes(
            packageId = "PKG-R1A-T2-TOLL",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revUuid, 4, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("TOLL_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("4500"),
                    "amount_received_cents" to AdxJsonValue.Num("4500"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb06.toString())
                )))
            ),
            links = listOf(
                linkObj(uuid(2, 99), "revenue_entries", revUuid, "COVERS_TOLL", "toll_entries", tollUuid)
            )
        )
        val receipt = processBytes(pkgNewTollRev)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, receipt.overallStatus)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, receipt.itemConfirmations.single().outcome)
        assertEquals("CLOSED_PERIOD_CONFLICT", db.adxReceiverDao().getConflictsForPackage("PKG-R1A-T2-TOLL").single().conflictCode)

        // No new toll obligation created and no transaction created
        assertEquals(1, db.reimbursementDao().getAllOnce().size)
        assertNull(db.reimbursementDao().getById("reimb_toll_adx_$revUuid"))
        assertTrue(db.transactionDao().getByReimbursementId("reimb_toll_adx_$revUuid").isEmpty())
    }

    // =========================================================================
    // Teste 3 — Alteração de obrigação histórica em período fechado
    // =========================================================================
    @Test
    fun test03_newRevenueEntry_alteringHistoricalClosedObligation_conflictsAndPreservesOriginalValues() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val feb07 = dateMillis(2026, Calendar.FEBRUARY, 7)
        val vehUuid = uuid(3, 1)
        val tripUuid = uuid(3, 2)
        val revAlterAmountUuid = uuid(3, 3)
        val revAlterRateUuid = uuid(3, 4)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T3-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("HB20")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val originalReimb = db.reimbursementDao().getAllOnce().single()
        assertEquals(20_000L, originalReimb.amountDueCents)
        assertEquals(100.0, originalReimb.distanceKm, 0.0001)
        assertEquals(200L, originalReimb.ratePerKmCents)

        // Close January 2026
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan15 + 1000L) is OperationResult.Success)

        // Attempt 1: unseen revenue_entries tries to alter amountDueCents (20000 -> 25000) with open Feb receipt date
        val pkgAlterAmount = buildAdxPackageBytes(
            packageId = "PKG-R1A-T3-ALT-AMT",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revAlterAmountUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("25000"),
                    "amount_received_cents" to AdxJsonValue.Num("25000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb07.toString())
                )))
            )
        )
        val rAmt = processBytes(pkgAlterAmount)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rAmt.overallStatus)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, rAmt.itemConfirmations.single().outcome)
        assertEquals("CLOSED_PERIOD_CONFLICT", db.adxReceiverDao().getConflictsForPackage("PKG-R1A-T3-ALT-AMT").single().conflictCode)

        // Attempt 2: unseen revenue_entries tries to alter distance_km / rate_per_km
        val pkgAlterRate = buildAdxPackageBytes(
            packageId = "PKG-R1A-T3-ALT-RATE",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revAlterRateUuid, 4, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "distance_km" to AdxJsonValue.Num("120"),
                    "rate_per_km" to AdxJsonValue.Num("2.50"),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb07.toString())
                )))
            )
        )
        val rRate = processBytes(pkgAlterRate)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, rRate.overallStatus)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, rRate.itemConfirmations.single().outcome)

        // Original closed obligation values completely preserved
        val reimbAfter = db.reimbursementDao().getById(originalReimb.id)!!
        assertEquals(20_000L, reimbAfter.amountDueCents)
        assertEquals(100.0, reimbAfter.distanceKm, 0.0001)
        assertEquals(200L, reimbAfter.ratePerKmCents)
        assertEquals(0L, reimbAfter.amountReceivedCents)
        assertEquals(ReimbursementStatus.PENDING_DUE, reimbAfter.status)
        assertTrue(db.transactionDao().getAllOnce().isEmpty())
    }

    // =========================================================================
    // Teste 4 — Recebimento em período aberto de obrigação fechada inalterada
    // =========================================================================
    @Test
    fun test04_openPeriodReceipt_forUnalteredClosedObligation_isAllowedInFebAndPreservesJan() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val feb06 = dateMillis(2026, Calendar.FEBRUARY, 6)
        val vehUuid = uuid(4, 1)
        val tripUuid = uuid(4, 2)
        val revUuid = uuid(4, 3)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T4-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Corolla")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val originalReimb = db.reimbursementDao().getAllOnce().single()

        // Close January 2026
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan15 + 1000L) is OperationResult.Success)

        // Unseen revenue_entries with event_date_millis in CLOSED Jan, unaltered obligation (R$200),
        // and effective receipt in OPEN Feb!
        val pkgOpenReceipt = buildAdxPackageBytes(
            packageId = "PKG-R1A-T4-REC",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString()),
                    "received_at_millis" to AdxJsonValue.Num(feb06.toString())
                )))
            )
        )
        val receipt = processBytes(pkgOpenReceipt)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)
        assertEquals(1, receipt.importedCount)
        assertEquals(0, receipt.conflictCount)
        assertEquals("chg-3", receipt.confirmedCursor)

        // Historical obligation fields preserved, cash receipt recorded in OPEN Feb
        val updatedReimb = db.reimbursementDao().getById(originalReimb.id)!!
        assertEquals(20_000L, updatedReimb.amountDueCents)
        assertEquals(100.0, updatedReimb.distanceKm, 0.0001)
        assertEquals(200L, updatedReimb.ratePerKmCents)
        assertEquals(originalReimb.vehicleEventId, updatedReimb.vehicleEventId)
        assertEquals(20_000L, updatedReimb.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, updatedReimb.status)

        val reimbTxs = db.transactionDao().getByReimbursementId(updatedReimb.id)
            .filter { it.status != TransactionStatus.CANCELLED }
        assertEquals(1, reimbTxs.size)
        assertEquals(20_000L, reimbTxs.single().effectiveAmountCents)
        assertEquals(feb06, reimbTxs.single().settlementDateMillis)

        // Verify monthly cash-flow separation: Jan cash = 0, Feb cash = R$200
        val allTxs = db.transactionDao().getAllOnce()
        val allEvents = db.vehicleDao().getVehicleEventsOnce()
        val allReimbs = db.reimbursementDao().getAllOnce()
        val allPeriods = db.periodDao().getPeriodsOnce()
        val janSnap = FinancialRulesEngine.computeMonthlyControlSnapshotForKey("2026-01", allTxs, allEvents, allReimbs, allPeriods, feb06)
        val febSnap = FinancialRulesEngine.computeMonthlyControlSnapshotForKey("2026-02", allTxs, allEvents, allReimbs, allPeriods, feb06)
        assertEquals(0L, janSnap.incomeEffectiveCents)
        assertEquals(20_000L, febSnap.incomeEffectiveCents)
    }

    // =========================================================================
    // Teste 5 — Recebimento em período fechado (obrigação existente)
    // =========================================================================
    @Test
    fun test05_receiptDatedInClosedPeriod_forExistingObligation_conflictsWithoutCreatingTx() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val jan25 = dateMillis(2026, Calendar.JANUARY, 25)
        val vehUuid = uuid(5, 1)
        val tripUuid = uuid(5, 2)
        val revUuid = uuid(5, 3)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T5-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Civic")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)

        // Close January 2026
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan25 + 1000L) is OperationResult.Success)

        // Unseen revenue_entries tries to record effective receipt dated in CLOSED Jan (jan25)
        val pkgClosedReceipt = buildAdxPackageBytes(
            packageId = "PKG-R1A-T5-CLOSED-REC",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString()),
                    "received_at_millis" to AdxJsonValue.Num(jan25.toString())
                )))
            )
        )
        val receipt = processBytes(pkgClosedReceipt)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, receipt.overallStatus)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, receipt.itemConfirmations.single().outcome)
        assertEquals("CLOSED_PERIOD_CONFLICT", db.adxReceiverDao().getConflictsForPackage("PKG-R1A-T5-CLOSED-REC").single().conflictCode)
        assertTrue(db.transactionDao().getAllOnce().isEmpty())
        assertEquals(0L, db.reimbursementDao().getAllOnce().single().amountReceivedCents)
    }

    // =========================================================================
    // Teste 6 — Recebimento manual prévio (sem duplicação, soma == amountReceivedCents)
    // =========================================================================
    @Test
    fun test06_priorManualReceipt_matchingAdxRevenueEntry_noDuplicationAndExactSumInvariant() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val jan20 = dateMillis(2026, Calendar.JANUARY, 20)
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val vehUuid = uuid(6, 1)
        val tripUuid = uuid(6, 2)
        val revUuid = uuid(6, 3)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T6-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Tracker")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimb = db.reimbursementDao().getAllOnce().single()

        // User records 2 manual local receipts totalling R$ 200 (R$ 100 in Jan + R$ 100 in Feb)
        assertTrue(repo.receiveReimbursement(reimb.id, 10_000L, "acc_main", receiptDateMillis = jan20) is OperationResult.Success)
        assertTrue(repo.receiveReimbursement(reimb.id, 10_000L, "acc_main", receiptDateMillis = feb05) is OperationResult.Success)
        val manualTxsBefore = db.transactionDao().getByReimbursementId(reimb.id).filter { it.status != TransactionStatus.CANCELLED }
        assertEquals(2, manualTxsBefore.size)

        // Import unseen revenue_entries with amount_received_cents = 20000
        val pkgRev = buildAdxPackageBytes(
            packageId = "PKG-R1A-T6-REV",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString()),
                    "received_at_millis" to AdxJsonValue.Num(feb05.toString())
                )))
            )
        )
        val receipt = processBytes(pkgRev)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)

        val reimbAfter = db.reimbursementDao().getById(reimb.id)!!
        val activeTxs = db.transactionDao().getByReimbursementId(reimb.id)
            .filter { it.status != TransactionStatus.CANCELLED }
        assertEquals(2, activeTxs.size) // NO duplicate ADX header tx created!
        assertEquals(20_000L, reimbAfter.amountReceivedCents)
        assertEquals(reimbAfter.amountReceivedCents, activeTxs.sumOf { it.effectiveAmountCents })
        assertEquals(ReimbursementStatus.RECEIVED, reimbAfter.status)
    }

    // =========================================================================
    // Teste 7 — Recebimento manual parcial + residual ADX
    // =========================================================================
    @Test
    fun test07_priorManualPartialReceipt_higherAdxRevenueEntry_createsOnlyResidualAndPreservesManualTx() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val jan22 = dateMillis(2026, Calendar.JANUARY, 22)
        val feb08 = dateMillis(2026, Calendar.FEBRUARY, 8)
        val vehUuid = uuid(7, 1)
        val tripUuid = uuid(7, 2)
        val revUuid = uuid(7, 3)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T7-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Kicks")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimb = db.reimbursementDao().getAllOnce().single()

        // User records manual partial receipt of R$ 80 in Jan
        assertTrue(repo.receiveReimbursement(reimb.id, 8_000L, "acc_main", receiptDateMillis = jan22) is OperationResult.Success)
        val manualTx = db.transactionDao().getByReimbursementId(reimb.id).single()
        assertEquals(8_000L, manualTx.effectiveAmountCents)

        // Close January 2026 so we also verify manual Jan tx stays untouched when Feb residual arrives!
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan22 + 1000L) is OperationResult.Success)

        // Import unseen revenue_entries with total received R$ 200 in OPEN Feb -> should create ONLY R$ 120 residual!
        val pkgRev = buildAdxPackageBytes(
            packageId = "PKG-R1A-T7-REV",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString()),
                    "received_at_millis" to AdxJsonValue.Num(feb08.toString())
                )))
            )
        )
        val receipt = processBytes(pkgRev)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, receipt.overallStatus)

        val reimbAfter = db.reimbursementDao().getById(reimb.id)!!
        val activeTxs = db.transactionDao().getByReimbursementId(reimb.id)
            .filter { it.status != TransactionStatus.CANCELLED }
        assertEquals(2, activeTxs.size)

        val preservedManual = activeTxs.first { it.id == manualTx.id }
        val residualAdx = activeTxs.first { it.id == "tx_km_reimb_$tripUuid" }
        assertEquals(8_000L, preservedManual.effectiveAmountCents)
        assertEquals(jan22, preservedManual.settlementDateMillis)
        assertEquals(12_000L, residualAdx.effectiveAmountCents)
        assertEquals(12_000L, residualAdx.plannedAmountCents)
        assertEquals(TransactionStatus.SETTLED, residualAdx.status)
        assertEquals(feb08, residualAdx.settlementDateMillis)

        assertEquals(20_000L, reimbAfter.amountReceivedCents)
        assertEquals(reimbAfter.amountReceivedCents, activeTxs.sumOf { it.effectiveAmountCents })
        assertEquals(ReimbursementStatus.RECEIVED, reimbAfter.status)
    }

    // =========================================================================
    // Teste 8 — Reimportação idempotente após aplicação bem-sucedida
    // =========================================================================
    @Test
    fun test08_idempotentReimport_afterSuccessfulApplication_returnsDuplicateWithNoExtraTxOrBalanceChange() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val jan22 = dateMillis(2026, Calendar.JANUARY, 22)
        val feb08 = dateMillis(2026, Calendar.FEBRUARY, 8)
        val vehUuid = uuid(8, 1)
        val tripUuid = uuid(8, 2)
        val revUuid = uuid(8, 3)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T8-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-2",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Pulse")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimb = db.reimbursementDao().getAllOnce().single()
        assertTrue(repo.receiveReimbursement(reimb.id, 8_000L, "acc_main", receiptDateMillis = jan22) is OperationResult.Success)

        val pkgRev = buildAdxPackageBytes(
            packageId = "PKG-R1A-T8-REV",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-2",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "event_date_millis" to AdxJsonValue.Num(jan15.toString()),
                    "received_at_millis" to AdxJsonValue.Num(feb08.toString())
                )))
            )
        )
        val r1 = processBytes(pkgRev)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r1.overallStatus)
        assertEquals(1, r1.importedCount)

        val mainAcc = db.accountDao().getActiveAccountsOnce().first { it.id == "acc_main" }
        val balanceAfterFirst = FinancialRulesEngine.computeAccountBalanceCents(mainAcc, db.transactionDao().getAllOnce())
        assertEquals(120_000L, balanceAfterFirst) // 100k initial + 8k manual + 12k residual

        // Reimport the exact same package
        val r2 = processBytes(pkgRev)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r2.overallStatus)
        assertEquals(0, r2.importedCount)
        assertEquals(1, r2.duplicateCount)
        assertEquals(AdxReceiptItemOutcomeV1.DUPLICATE, r2.itemConfirmations.single().outcome)

        val activeTxsAfter = db.transactionDao().getByReimbursementId(reimb.id)
            .filter { it.status != TransactionStatus.CANCELLED }
        assertEquals(2, activeTxsAfter.size)
        assertEquals(20_000L, activeTxsAfter.sumOf { it.effectiveAmountCents })
        assertEquals(balanceAfterFirst, FinancialRulesEngine.computeAccountBalanceCents(mainAcc, db.transactionDao().getAllOnce()))
    }

    // =========================================================================
    // Teste 9 — Dry-run em cenários de conflito e recebimento
    // =========================================================================
    @Test
    fun test09_dryRun_conflictAndReceiptScenarios_diagnosesWithoutPersistingOrAdvancingCursorOrResolvingConflicts() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val feb09 = dateMillis(2026, Calendar.FEBRUARY, 9)
        val vehUuid = uuid(9, 1)
        val tripWithReimbUuid = uuid(9, 2)
        val tripWithoutReimbUuid = uuid(9, 3)
        val revAllowedUuid = uuid(9, 4)
        val revConflictUuid = uuid(9, 5)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1A-T9-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Virtus"), "reimbursement_rate_per_km_cents" to AdxJsonValue.Num("0")))),
                "trip_entries" to listOf(
                    recordObj(tripWithReimbUuid, 2, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("100"),
                        "rate_per_km" to AdxJsonValue.Num("2.00"),
                        "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                    )),
                    recordObj(tripWithoutReimbUuid, 3, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("0"),
                        "event_date_millis" to AdxJsonValue.Num(jan15.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan15 + 1000L) is OperationResult.Success)

        val pkgMixed = buildAdxPackageBytes(
            packageId = "PKG-R1A-T9-DRY",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "revenue_entries" to listOf(
                    // Allowed: existing unaltered Jan obligation received in OPEN Feb
                    recordObj(revAllowedUuid, 4, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripWithReimbUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("20000"),
                        "amount_received_cents" to AdxJsonValue.Num("20000"),
                        "status" to AdxJsonValue.Str("RECEIVED"),
                        "event_date_millis" to AdxJsonValue.Num(jan15.toString()),
                        "received_at_millis" to AdxJsonValue.Num(feb09.toString())
                    )),
                    // Conflict: unseen KM obligation in CLOSED Jan
                    recordObj(revConflictUuid, 5, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripWithoutReimbUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "amount_received_cents" to AdxJsonValue.Num("10000"),
                        "status" to AdxJsonValue.Str("RECEIVED"),
                        "received_at_millis" to AdxJsonValue.Num(feb09.toString())
                    ))
                )
            )
        )

        val dryReceipt = processBytes(pkgMixed, dryRun = true)
        assertTrue(dryReceipt.dryRun)
        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, dryReceipt.overallStatus)
        assertEquals(1, dryReceipt.importedCount)
        assertEquals(1, dryReceipt.conflictCount)
        assertEquals("chg-4", dryReceipt.confirmedCursor)

        // ZERO database mutations, ZERO persisted conflicts, ZERO cursor advance!
        assertTrue(db.transactionDao().getAllOnce().isEmpty())
        assertEquals(1, db.reimbursementDao().getAllOnce().size)
        assertEquals(0L, db.reimbursementDao().getAllOnce().single().amountReceivedCents)
        assertTrue(db.adxReceiverDao().getConflictsForPackage("PKG-R1A-T9-DRY").isEmpty())
        assertNull(db.adxReceiverDao().findPackageById("PKG-R1A-T9-DRY"))
        assertNull(db.adxReceiverDao().findLatestReceiptForPackage("PKG-R1A-T9-DRY"))
        assertNull(db.adxReceiverDao().findMappingBySyncUuid(revAllowedUuid))
        assertNull(db.adxReceiverDao().findMappingBySyncUuid(revConflictUuid))
        assertEquals("chg-3", db.adxReceiverDao().findPackageById("PKG-R1A-T9-INIT")?.confirmedCursor)

        // Persist the conflict in a real run, reopen Jan, then run dryRun=true -> conflict MUST stay OPEN!
        val realPartial = processBytes(pkgMixed, dryRun = false)
        assertEquals(AdxReceiptStatusV1.PARTIAL_ACK, realPartial.overallStatus)
        assertEquals("OPEN", db.adxReceiverDao().getConflictsForPackage("PKG-R1A-T9-DRY").single().resolutionStatus)

        assertTrue(repo.reopenPeriod("2026-01", "Simular dry-run após reabertura", nowMillis = feb09) is OperationResult.Success)
        val dryAfterReopen = processBytes(pkgMixed, dryRun = true)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, dryAfterReopen.overallStatus)
        assertEquals("OPEN", db.adxReceiverDao().getConflictsForPackage("PKG-R1A-T9-DRY").single().resolutionStatus)
        assertEquals("chg-4", db.adxReceiverDao().findPackageById("PKG-R1A-T9-DRY")?.confirmedCursor)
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
