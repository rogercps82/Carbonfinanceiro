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
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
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
import org.junit.Assert.assertNotEquals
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
 * Targeted integration test suite for Round 1B:
 * 1:N reimbursement integrity across ADX 1.0 tombstones, trip_entries (WORK & WORK->PERSONAL),
 * toll_reimbursement_history, closed-period multi-installment protection, financial invariant, and dry-run.
 * Runs against real in-memory Room v3 (`VexFinDatabase`), `FinanceRepository`, and `AdxReceiverEngine`.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Round1BReimbursementOneToManyIntegrityTest {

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
        String.format(Locale.US, "%08d-1b1b-41b1-81b1-%012d", prefix, idx)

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
    // Teste 1 — Tombstone de pagamento com duas parcelas (Jan R$100 + Fev R$150)
    // =========================================================================
    @Test
    fun test01_revenuePaymentTombstone_withTwoInstallments_cancelsOnlyDeletedAndRecalculates() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan20 = dateMillis(2026, Calendar.JANUARY, 20)
        val feb15 = dateMillis(2026, Calendar.FEBRUARY, 15)
        val vehUuid = uuid(1, 1)
        val tripUuid = uuid(1, 2)
        val revUuid = uuid(1, 3)
        val payJanUuid = uuid(1, 4)
        val payFebUuid = uuid(1, 5)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T1-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Polo"), "reimbursement_rate_per_km_cents" to AdxJsonValue.Num("250")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.50"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("25000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_payments" to listOf(
                    recordObj(payJanUuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(jan20.toString()),
                        "event_date_millis" to AdxJsonValue.Num(jan20.toString())
                    )),
                    recordObj(payFebUuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("15000"),
                        "received_at_millis" to AdxJsonValue.Num(feb15.toString()),
                        "event_date_millis" to AdxJsonValue.Num(feb15.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimbId = "reimb_adx_$tripUuid"
        assertReimbursementInvariant(reimbId)
        assertEquals(25_000L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)
        assertEquals("tx_reimb_pay_${payFebUuid}_$revUuid", db.reimbursementDao().getById(reimbId)!!.linkedCashFlowTransactionId)

        // Tombstone ONLY the Feb payment (R$ 150)
        val pkgTomb = buildAdxPackageBytes(
            packageId = "PKG-R1B-T1-TOMB",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-6",
            entitiesByType = mapOf("revenue_payments" to emptyList()),
            tombstones = listOf(tombstoneObj(payFebUuid, "revenue_payments", 6, feb15 + 1000L))
        )
        val rTomb = processBytes(pkgTomb)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, rTomb.overallStatus)
        assertEquals(1, rTomb.deletedCount)

        val reimbAfter = db.reimbursementDao().getById(reimbId)!!
        val txJan = db.transactionDao().getById("tx_reimb_pay_${payJanUuid}_$revUuid")!!
        val txFeb = db.transactionDao().getById("tx_reimb_pay_${payFebUuid}_$revUuid")!!

        assertEquals(TransactionStatus.SETTLED, txJan.status)
        assertEquals(10_000L, txJan.effectiveAmountCents)
        assertEquals(jan20, txJan.settlementDateMillis)
        assertEquals(TransactionStatus.CANCELLED, txFeb.status)
        assertEquals(0L, txFeb.effectiveAmountCents)

        assertEquals(10_000L, reimbAfter.amountReceivedCents)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, reimbAfter.status)
        assertEquals(txJan.id, reimbAfter.linkedCashFlowTransactionId)
        assertReimbursementInvariant(reimbId)
    }

    // =========================================================================
    // Teste 2 — Tombstone idempotente
    // =========================================================================
    @Test
    fun test02_revenuePaymentTombstone_reprocessedIdempotently_noExtraChanges() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan20 = dateMillis(2026, Calendar.JANUARY, 20)
        val feb15 = dateMillis(2026, Calendar.FEBRUARY, 15)
        val vehUuid = uuid(2, 1)
        val tripUuid = uuid(2, 2)
        val revUuid = uuid(2, 3)
        val pay1Uuid = uuid(2, 4)
        val pay2Uuid = uuid(2, 5)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T2-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Virtus")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.50"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("25000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_payments" to listOf(
                    recordObj(pay1Uuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(jan20.toString())
                    )),
                    recordObj(pay2Uuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("15000"),
                        "received_at_millis" to AdxJsonValue.Num(feb15.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)

        val pkgTomb1 = buildAdxPackageBytes(
            packageId = "PKG-R1B-T2-TOMB1",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-6",
            entitiesByType = mapOf("revenue_payments" to emptyList()),
            tombstones = listOf(tombstoneObj(pay2Uuid, "revenue_payments", 6, feb15 + 1000L))
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgTomb1).overallStatus)

        val balanceBefore = computeAccountBalance("acc_main")
        val txCountBefore = db.transactionDao().getAllOnce().size
        val reimbBefore = db.reimbursementDao().getById("reimb_adx_$tripUuid")!!

        // Reprocess same tombstone in a new incremental package
        val pkgTomb2 = buildAdxPackageBytes(
            packageId = "PKG-R1B-T2-TOMB2",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-6",
            sourceCursorEnd = "chg-7",
            entitiesByType = mapOf("revenue_payments" to emptyList()),
            tombstones = listOf(tombstoneObj(pay2Uuid, "revenue_payments", 7, feb15 + 2000L))
        )
        val r2 = processBytes(pkgTomb2)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, r2.overallStatus)
        assertEquals(1, r2.duplicateCount)
        assertEquals(0, r2.deletedCount)
        assertEquals(AdxReceiptItemOutcomeV1.DUPLICATE, r2.itemConfirmations.single().outcome)

        assertEquals(balanceBefore, computeAccountBalance("acc_main"))
        assertEquals(txCountBefore, db.transactionDao().getAllOnce().size)
        val reimbAfter = db.reimbursementDao().getById("reimb_adx_$tripUuid")!!
        assertEquals(reimbBefore.amountReceivedCents, reimbAfter.amountReceivedCents)
        assertEquals(reimbBefore.status, reimbAfter.status)
        assertEquals(reimbBefore.linkedCashFlowTransactionId, reimbAfter.linkedCashFlowTransactionId)
        assertReimbursementInvariant("reimb_adx_$tripUuid")
    }

    // =========================================================================
    // Teste 3 — Pagamento consolidado com múltiplos reembolsos
    // =========================================================================
    @Test
    fun test03_consolidatedPaymentTombstone_recalculatesAllAffectedReimbursements() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan25 = dateMillis(2026, Calendar.JANUARY, 25)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val vehUuid = uuid(3, 1)
        val tripAUuid = uuid(3, 2)
        val tripBUuid = uuid(3, 3)
        val revAUuid = uuid(3, 4)
        val revBUuid = uuid(3, 5)
        val paySingleAUuid = uuid(3, 6)
        val payConsolUuid = uuid(3, 7)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T3-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-7",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Nivus")))),
                "trip_entries" to listOf(
                    recordObj(tripAUuid, 2, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("100"),
                        "rate_per_km" to AdxJsonValue.Num("1.50"),
                        "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                    )),
                    recordObj(tripBUuid, 3, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("200"),
                        "rate_per_km" to AdxJsonValue.Num("1.00"),
                        "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                    ))
                ),
                "revenue_entries" to listOf(
                    recordObj(revAUuid, 4, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripAUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("15000"),
                        "status" to AdxJsonValue.Str("REQUESTED"),
                        "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                    )),
                    recordObj(revBUuid, 5, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripBUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("20000"),
                        "status" to AdxJsonValue.Str("REQUESTED"),
                        "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                    ))
                ),
                "revenue_payments" to listOf(
                    // Prior installment on A only: R$ 50
                    recordObj(paySingleAUuid, 6, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revAUuid),
                        "amount_cents" to AdxJsonValue.Num("5000"),
                        "received_at_millis" to AdxJsonValue.Num(jan25.toString())
                    )),
                    // Consolidated payment allocating R$ 100 to A and R$ 200 to B (total R$ 300)
                    recordObj(payConsolUuid, 7, mapOf(
                        "amount_cents" to AdxJsonValue.Num("30000"),
                        "received_at_millis" to AdxJsonValue.Num(feb10.toString()),
                        "allocations" to AdxJsonValue.Arr(listOf(
                            AdxJsonValue.Obj(linkedMapOf(
                                "revenue_entry_uuid" to AdxJsonValue.Str(revAUuid),
                                "amount_cents" to AdxJsonValue.Num("10000")
                            )),
                            AdxJsonValue.Obj(linkedMapOf(
                                "revenue_entry_uuid" to AdxJsonValue.Str(revBUuid),
                                "amount_cents" to AdxJsonValue.Num("20000")
                            ))
                        ))
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimbAId = "reimb_adx_$tripAUuid"
        val reimbBId = "reimb_adx_$tripBUuid"
        assertEquals(15_000L, db.reimbursementDao().getById(reimbAId)!!.amountReceivedCents)
        assertEquals(20_000L, db.reimbursementDao().getById(reimbBId)!!.amountReceivedCents)

        // Tombstone consolidated payment -> MUST recalculate BOTH A and B!
        val pkgTomb = buildAdxPackageBytes(
            packageId = "PKG-R1B-T3-TOMB",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-7",
            sourceCursorEnd = "chg-8",
            entitiesByType = mapOf("revenue_payments" to emptyList()),
            tombstones = listOf(tombstoneObj(payConsolUuid, "revenue_payments", 8, feb10 + 1000L))
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgTomb).overallStatus)

        val reimbA = db.reimbursementDao().getById(reimbAId)!!
        val reimbB = db.reimbursementDao().getById(reimbBId)!!

        // A keeps its R$ 50 installment
        assertEquals(5_000L, reimbA.amountReceivedCents)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, reimbA.status)
        assertEquals("tx_reimb_pay_${paySingleAUuid}_$revAUuid", reimbA.linkedCashFlowTransactionId)
        assertEquals(TransactionStatus.CANCELLED, db.transactionDao().getById("tx_reimb_pay_${payConsolUuid}_$revAUuid")!!.status)

        // B drops cleanly to 0 with null pointer
        assertEquals(0L, reimbB.amountReceivedCents)
        assertEquals(ReimbursementStatus.REQUESTED, reimbB.status)
        assertNull(reimbB.linkedCashFlowTransactionId)
        assertEquals(TransactionStatus.CANCELLED, db.transactionDao().getById("tx_reimb_pay_${payConsolUuid}_$revBUuid")!!.status)

        assertReimbursementInvariant(reimbAId)
        assertReimbursementInvariant(reimbBId)
    }

    // =========================================================================
    // Teste 4 — WORK com recebimentos 1:N (não sobrescreve parcelas individuais)
    // =========================================================================
    @Test
    fun test04_workTripUpdate_withOneToManyReceipts_updatesOnlyHeaderResidual() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan20 = dateMillis(2026, Calendar.JANUARY, 20)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val feb20 = dateMillis(2026, Calendar.FEBRUARY, 20)
        val vehUuid = uuid(4, 1)
        val tripUuid = uuid(4, 2)
        val revUuid = uuid(4, 3)
        val pay1Uuid = uuid(4, 4)
        val pay2Uuid = uuid(4, 5)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T4-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Tracker")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.50"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("25000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_payments" to listOf(
                    recordObj(pay1Uuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(jan20.toString())
                    )),
                    recordObj(pay2Uuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("8000"),
                        "received_at_millis" to AdxJsonValue.Num(feb10.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)

        // Update WORK trip declaring total received = R$ 250 (R$ 70 above the R$ 180 in individual payments)
        val pkgUpdateWork = buildAdxPackageBytes(
            packageId = "PKG-R1B-T4-WORK",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-6",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripUuid, 6, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.50"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString()),
                    "amount_received_cents" to AdxJsonValue.Num("25000"),
                    "received_at_millis" to AdxJsonValue.Num(feb20.toString()),
                    "reimbursement_status" to AdxJsonValue.Str("RECEIVED")
                ), recordVersion = 2L))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgUpdateWork).overallStatus)

        val reimbId = "reimb_adx_$tripUuid"
        val tx1 = db.transactionDao().getById("tx_reimb_pay_${pay1Uuid}_$revUuid")!!
        val tx2 = db.transactionDao().getById("tx_reimb_pay_${pay2Uuid}_$revUuid")!!
        val txHeader = db.transactionDao().getById("tx_km_reimb_$tripUuid")!!

        // Individual installments MUST NOT be overwritten
        assertEquals(10_000L, tx1.effectiveAmountCents)
        assertEquals(jan20, tx1.settlementDateMillis)
        assertEquals(TransactionStatus.SETTLED, tx1.status)

        assertEquals(8_000L, tx2.effectiveAmountCents)
        assertEquals(feb10, tx2.settlementDateMillis)
        assertEquals(TransactionStatus.SETTLED, tx2.status)

        // Header receives ONLY the residual (25000 - 18000 = 7000)
        assertEquals(7_000L, txHeader.effectiveAmountCents)
        assertEquals(feb20, txHeader.settlementDateMillis)
        assertEquals(TransactionStatus.SETTLED, txHeader.status)

        val reimb = db.reimbursementDao().getById(reimbId)!!
        assertEquals(25_000L, reimb.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, reimb.status)
        assertEquals(txHeader.id, reimb.linkedCashFlowTransactionId)
        assertReimbursementInvariant(reimbId)
    }

    // =========================================================================
    // Teste 5 — WORK com valor final zero (cancela somente cabeçalho, preserva parcelas)
    // =========================================================================
    @Test
    fun test05_workTripUpdate_headerZero_cancelsOnlyHeaderAndPreservesInstallments() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan20 = dateMillis(2026, Calendar.JANUARY, 20)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val vehUuid = uuid(5, 1)
        val tripUuid = uuid(5, 2)
        val revUuid = uuid(5, 3)
        val pay1Uuid = uuid(5, 4)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T5-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("T-Cross")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "revenue_payments" to listOf(
                    recordObj(pay1Uuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(jan20.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)

        // First create a residual header of R$ 50 via trip_entries (total 150)
        val pkgWithHeader = buildAdxPackageBytes(
            packageId = "PKG-R1B-T5-HDR",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-4",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripUuid, 5, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString()),
                    "amount_received_cents" to AdxJsonValue.Num("15000"),
                    "received_at_millis" to AdxJsonValue.Num(feb10.toString())
                ), recordVersion = 2L))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgWithHeader).overallStatus)
        assertEquals(5_000L, db.transactionDao().getById("tx_km_reimb_$tripUuid")!!.effectiveAmountCents)

        // Now update trip_entries header back to 0 -> MUST cancel ONLY header, keep pay1 (R$ 100)!
        val pkgHeaderZero = buildAdxPackageBytes(
            packageId = "PKG-R1B-T5-ZERO",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-6",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripUuid, 6, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString()),
                    "amount_received_cents" to AdxJsonValue.Num("0"),
                    "reimbursement_status" to AdxJsonValue.Str("PENDING_DUE")
                ), recordVersion = 3L))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgHeaderZero).overallStatus)

        val txPay1 = db.transactionDao().getById("tx_reimb_pay_${pay1Uuid}_$revUuid")!!
        val txHeader = db.transactionDao().getById("tx_km_reimb_$tripUuid")!!
        val reimb = db.reimbursementDao().getById("reimb_adx_$tripUuid")!!

        assertEquals(TransactionStatus.CANCELLED, txHeader.status)
        assertEquals(0L, txHeader.effectiveAmountCents)
        assertEquals(TransactionStatus.SETTLED, txPay1.status)
        assertEquals(10_000L, txPay1.effectiveAmountCents)
        assertEquals(10_000L, reimb.amountReceivedCents)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, reimb.status)
        assertEquals(txPay1.id, reimb.linkedCashFlowTransactionId)
        assertReimbursementInvariant("reimb_adx_$tripUuid")
    }

    // =========================================================================
    // Teste 6 — WORK -> PERSONAL em período aberto com múltiplas parcelas ativas
    // =========================================================================
    @Test
    fun test06_workToPersonal_inOpenPeriod_cancelsAllWorkInstallmentsAndPreservesOtherReimbursements() = runTest {
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val feb15 = dateMillis(2026, Calendar.FEBRUARY, 15)
        val vehUuid = uuid(6, 1)
        val tripWorkUuid = uuid(6, 2)
        val tripOtherUuid = uuid(6, 3)
        val revWorkUuid = uuid(6, 4)
        val revOtherUuid = uuid(6, 5)
        val pay1Uuid = uuid(6, 6)
        val pay2Uuid = uuid(6, 7)
        val payOtherUuid = uuid(6, 8)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T6-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-8",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Onix")))),
                "trip_entries" to listOf(
                    recordObj(tripWorkUuid, 2, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("100"),
                        "rate_per_km" to AdxJsonValue.Num("2.00"),
                        "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                    )),
                    recordObj(tripOtherUuid, 3, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("50"),
                        "rate_per_km" to AdxJsonValue.Num("2.00"),
                        "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                    ))
                ),
                "revenue_entries" to listOf(
                    recordObj(revWorkUuid, 4, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripWorkUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("20000"),
                        "status" to AdxJsonValue.Str("REQUESTED"),
                        "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                    )),
                    recordObj(revOtherUuid, 5, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripOtherUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "status" to AdxJsonValue.Str("REQUESTED"),
                        "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                    ))
                ),
                "revenue_payments" to listOf(
                    recordObj(pay1Uuid, 6, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revWorkUuid),
                        "amount_cents" to AdxJsonValue.Num("7000"),
                        "received_at_millis" to AdxJsonValue.Num(feb10.toString())
                    )),
                    recordObj(pay2Uuid, 7, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revWorkUuid),
                        "amount_cents" to AdxJsonValue.Num("8000"),
                        "received_at_millis" to AdxJsonValue.Num(feb15.toString())
                    )),
                    recordObj(payOtherUuid, 8, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revOtherUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(feb15.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)

        // Also add a manual local installment on tripWorkUuid (total 3 active installments on this WORK trip!)
        val workReimbId = "reimb_adx_$tripWorkUuid"
        val manualRes = repo.receiveReimbursement(
            reimbursementId = workReimbId,
            receivedAmountCents = 5_000L,
            targetAccountId = "acc_main",
            receiptDateMillis = feb15
        )
        assertTrue(manualRes is OperationResult.Success)
        assertEquals(3, db.transactionDao().getByReimbursementId(workReimbId).count { it.status != TransactionStatus.CANCELLED })

        // Reclassify tripWorkUuid from WORK -> PERSONAL
        val pkgToPersonal = buildAdxPackageBytes(
            packageId = "PKG-R1B-T6-PERS",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-8",
            sourceCursorEnd = "chg-9",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripWorkUuid, 9, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("PERSONAL"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                ), recordVersion = 2L))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgToPersonal).overallStatus)

        // Event is PERSONAL, ALL 3 transactions of workReimbId are CANCELLED, workReimb is cleared
        assertEquals(TripMode.PERSONAL, db.vehicleDao().getEventById("ev_adx_$tripWorkUuid")!!.tripMode)
        val workTxsAfter = db.transactionDao().getByReimbursementId(workReimbId)
        assertEquals(3, workTxsAfter.size)
        assertTrue(workTxsAfter.all { it.status == TransactionStatus.CANCELLED && it.effectiveAmountCents == 0L })

        val workReimbAfter = db.reimbursementDao().getById(workReimbId)!!
        assertEquals(0L, workReimbAfter.amountDueCents)
        assertEquals(0L, workReimbAfter.amountRequestedCents)
        assertEquals(0L, workReimbAfter.amountReceivedCents)
        assertNull(workReimbAfter.linkedCashFlowTransactionId)
        assertReimbursementInvariant(workReimbId)

        // Unrelated reimbursement MUST remain 100% untouched!
        val otherReimbId = "reimb_adx_$tripOtherUuid"
        val otherReimbAfter = db.reimbursementDao().getById(otherReimbId)!!
        assertEquals(10_000L, otherReimbAfter.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, otherReimbAfter.status)
        assertEquals(TransactionStatus.SETTLED, db.transactionDao().getById("tx_reimb_pay_${payOtherUuid}_$revOtherUuid")!!.status)
        assertReimbursementInvariant(otherReimbId)
    }

    // =========================================================================
    // Teste 7 — WORK -> PERSONAL com parcela em período fechado (conflito sem parcial)
    // =========================================================================
    @Test
    fun test07_workToPersonal_withInstallmentInClosedPeriod_conflictsWithZeroPartialCancellation() = runTest {
        val jan15 = dateMillis(2026, Calendar.JANUARY, 15)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val feb12 = dateMillis(2026, Calendar.FEBRUARY, 12)
        val vehUuid = uuid(7, 1)
        val tripUuid = uuid(7, 2)
        val revUuid = uuid(7, 3)
        val payJanUuid = uuid(7, 4)
        val payFebUuid = uuid(7, 5)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T7-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Corolla")))),
                "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(feb10.toString())
                ))),
                "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                    "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                    "amount_cents" to AdxJsonValue.Num("20000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(feb10.toString())
                ))),
                "revenue_payments" to listOf(
                    // Parcel 1 in Jan (will be CLOSED)
                    recordObj(payJanUuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("9000"),
                        "received_at_millis" to AdxJsonValue.Num(jan15.toString())
                    )),
                    // Parcel 2 in Feb (OPEN) -> linkedCashFlowTransactionId points HERE!
                    recordObj(payFebUuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("11000"),
                        "received_at_millis" to AdxJsonValue.Num(feb12.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimbId = "reimb_adx_$tripUuid"
        assertEquals("tx_reimb_pay_${payFebUuid}_$revUuid", db.reimbursementDao().getById(reimbId)!!.linkedCashFlowTransactionId)

        // Close January 2026 (February stays OPEN)
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan15 + 1000L) is OperationResult.Success)

        // Attempt WORK -> PERSONAL with event_date in OPEN Feb
        val pkgToPersonal = buildAdxPackageBytes(
            packageId = "PKG-R1B-T7-PERS",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-6",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripUuid, 6, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("PERSONAL"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "event_date_millis" to AdxJsonValue.Num(feb10.toString())
                ), recordVersion = 2L))
            )
        )
        val receipt = processBytes(pkgToPersonal)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, receipt.overallStatus)
        assertEquals(1, receipt.conflictCount)
        assertEquals(AdxReceiptItemOutcomeV1.CONFLICT, receipt.itemConfirmations.single().outcome)
        assertEquals("CLOSED_PERIOD_CONFLICT", db.adxReceiverDao().getConflictsForPackage("PKG-R1B-T7-PERS").single().conflictCode)
        assertNull(receipt.confirmedCursor)

        // ZERO partial cancellations: BOTH Jan and Feb installments remain SETTLED, trip remains WORK!
        assertEquals(TripMode.WORK, db.vehicleDao().getEventById("ev_adx_$tripUuid")!!.tripMode)
        assertEquals(TransactionStatus.SETTLED, db.transactionDao().getById("tx_reimb_pay_${payJanUuid}_$revUuid")!!.status)
        assertEquals(TransactionStatus.SETTLED, db.transactionDao().getById("tx_reimb_pay_${payFebUuid}_$revUuid")!!.status)
        assertEquals(20_000L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)
        assertReimbursementInvariant(reimbId)
    }

    // =========================================================================
    // Teste 8 — toll_reimbursement_history com recebimento manual ativo
    // =========================================================================
    @Test
    fun test08_tollReimbursementHistory_withManualReceipt_createsOnlyResidualAndPreservesManualTx() = runTest {
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val feb08 = dateMillis(2026, Calendar.FEBRUARY, 8)
        val feb15 = dateMillis(2026, Calendar.FEBRUARY, 15)
        val vehUuid = uuid(8, 1)
        val tollUuid = uuid(8, 2)
        val histUuid = uuid(8, 3)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T8-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Civic")))),
                "toll_entries" to listOf(recordObj(tollUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                ))),
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        val reimbId = "reimb_adx_$histUuid"

        // Record manual local receipt of R$ 40
        val manualRes = repo.receiveReimbursement(
            reimbursementId = reimbId,
            receivedAmountCents = 4_000L,
            targetAccountId = "acc_main",
            receiptDateMillis = feb08
        )
        assertTrue(manualRes is OperationResult.Success)
        val manualTx = db.transactionDao().getByReimbursementId(reimbId).single()
        assertEquals(4_000L, manualTx.effectiveAmountCents)

        // Update toll_reimbursement_history declaring total received R$ 100
        val pkgUpdate = buildAdxPackageBytes(
            packageId = "PKG-R1B-T8-UPD",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-4",
            entitiesByType = mapOf(
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 4, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "amount_received_cents" to AdxJsonValue.Num("10000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb15.toString()),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                ), recordVersion = 2L))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgUpdate).overallStatus)

        val manualAfter = db.transactionDao().getById(manualTx.id)!!
        val headerAfter = db.transactionDao().getById("tx_reimb_$histUuid")!!
        val reimbAfter = db.reimbursementDao().getById(reimbId)!!

        // Manual tx preserved untouched; header created ONLY for R$ 60 residual
        assertEquals(4_000L, manualAfter.effectiveAmountCents)
        assertEquals(feb08, manualAfter.settlementDateMillis)
        assertEquals(TransactionStatus.SETTLED, manualAfter.status)
        assertNotEquals(manualAfter.id, headerAfter.id)

        assertEquals(6_000L, headerAfter.effectiveAmountCents)
        assertEquals(feb15, headerAfter.settlementDateMillis)
        assertEquals(TransactionStatus.SETTLED, headerAfter.status)

        assertEquals(10_000L, reimbAfter.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, reimbAfter.status)
        assertEquals(headerAfter.id, reimbAfter.linkedCashFlowTransactionId)
        assertReimbursementInvariant(reimbId)

        // Idempotent reimport (same payload, new package) -> DUPLICATE, zero extra tx
        val pkgDup = buildAdxPackageBytes(
            packageId = "PKG-R1B-T8-DUP",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-4",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 5, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "amount_received_cents" to AdxJsonValue.Num("10000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb15.toString()),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                ), recordVersion = 2L))
            )
        )
        val rDup = processBytes(pkgDup)
        assertEquals(1, rDup.duplicateCount)
        assertEquals(2, db.transactionDao().getByReimbursementId(reimbId).count { it.status != TransactionStatus.CANCELLED })
        assertReimbursementInvariant(reimbId)
    }

    // =========================================================================
    // Teste 9 — toll_reimbursement_history com pagamentos ADX 1:N
    // =========================================================================
    @Test
    fun test09_tollReimbursementHistory_withAdxOneToManyPayments_neverOverwritesIndividualInstallments() = runTest {
        val jan10 = dateMillis(2026, Calendar.JANUARY, 10)
        val jan20 = dateMillis(2026, Calendar.JANUARY, 20)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val feb20 = dateMillis(2026, Calendar.FEBRUARY, 20)
        val vehUuid = uuid(9, 1)
        val tollUuid = uuid(9, 2)
        val histUuid = uuid(9, 3)
        val pay1Uuid = uuid(9, 4)
        val pay2Uuid = uuid(9, 5)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T9-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("HR-V")))),
                "toll_entries" to listOf(recordObj(tollUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ))),
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)

        val pkgPays = buildAdxPackageBytes(
            packageId = "PKG-R1B-T9-PAYS",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    recordObj(pay1Uuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(histUuid),
                        "amount_cents" to AdxJsonValue.Num("3000"),
                        "received_at_millis" to AdxJsonValue.Num(jan20.toString())
                    )),
                    recordObj(pay2Uuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(histUuid),
                        "amount_cents" to AdxJsonValue.Num("5000"),
                        "received_at_millis" to AdxJsonValue.Num(feb10.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgPays).overallStatus)
        val reimbId = "reimb_adx_$histUuid"
        assertEquals(8_000L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)

        // Update toll_reimbursement_history declaring R$ 100 received -> only R$ 20 residual header created
        val pkgUpd = buildAdxPackageBytes(
            packageId = "PKG-R1B-T9-UPD",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-6",
            entitiesByType = mapOf(
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 6, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "amount_received_cents" to AdxJsonValue.Num("10000"),
                    "status" to AdxJsonValue.Str("RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb20.toString()),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ), recordVersion = 2L))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgUpd).overallStatus)

        val txPay1 = db.transactionDao().getById("tx_reimb_pay_${pay1Uuid}_$histUuid")!!
        val txPay2 = db.transactionDao().getById("tx_reimb_pay_${pay2Uuid}_$histUuid")!!
        val txHdr = db.transactionDao().getById("tx_reimb_$histUuid")!!

        assertEquals(3_000L, txPay1.effectiveAmountCents)
        assertEquals(jan20, txPay1.settlementDateMillis)
        assertEquals(5_000L, txPay2.effectiveAmountCents)
        assertEquals(feb10, txPay2.settlementDateMillis)
        assertEquals(2_000L, txHdr.effectiveAmountCents)
        assertEquals(feb20, txHdr.settlementDateMillis)
        assertReimbursementInvariant(reimbId)

        // Now reset header to 0 -> ONLY header cancelled, pay1 & pay2 remain intact!
        val pkgZero = buildAdxPackageBytes(
            packageId = "PKG-R1B-T9-ZERO",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-6",
            sourceCursorEnd = "chg-7",
            entitiesByType = mapOf(
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 7, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("10000"),
                    "amount_received_cents" to AdxJsonValue.Num("0"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(jan10.toString())
                ), recordVersion = 3L))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgZero).overallStatus)
        assertEquals(TransactionStatus.CANCELLED, db.transactionDao().getById("tx_reimb_$histUuid")!!.status)
        assertEquals(TransactionStatus.SETTLED, db.transactionDao().getById(txPay1.id)!!.status)
        assertEquals(TransactionStatus.SETTLED, db.transactionDao().getById(txPay2.id)!!.status)
        assertEquals(8_000L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)
        assertEquals(txPay2.id, db.reimbursementDao().getById(reimbId)!!.linkedCashFlowTransactionId)
        assertReimbursementInvariant(reimbId)
    }

    // =========================================================================
    // Teste 10 — Proteção de todas as parcelas (ponteiro em aberto, outra parcela em CLOSED)
    // =========================================================================
    @Test
    fun test10_periodGuard_checksAllInstallmentsEvenWhenLinkedPointerIsInOpenPeriod() = runTest {
        val jan18 = dateMillis(2026, Calendar.JANUARY, 18)
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val feb12 = dateMillis(2026, Calendar.FEBRUARY, 12)
        val feb18 = dateMillis(2026, Calendar.FEBRUARY, 18)
        val vehUuid = uuid(10, 1)
        val tollUuid = uuid(10, 2)
        val histUuid = uuid(10, 3)
        val payJanUuid = uuid(10, 4)
        val payFebUuid = uuid(10, 5)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T10-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-3",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Kicks")))),
                "toll_entries" to listOf(recordObj(tollUuid, 2, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "amount_cents" to AdxJsonValue.Num("12000"),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                ))),
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 3, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("12000"),
                    "status" to AdxJsonValue.Str("REQUESTED"),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                )))
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)

        val pkgPays = buildAdxPackageBytes(
            packageId = "PKG-R1B-T10-PAYS",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-3",
            sourceCursorEnd = "chg-5",
            entitiesByType = mapOf(
                "revenue_payments" to listOf(
                    // Parcel 1 in Jan (will be CLOSED)
                    recordObj(payJanUuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(histUuid),
                        "amount_cents" to AdxJsonValue.Num("5000"),
                        "received_at_millis" to AdxJsonValue.Num(jan18.toString())
                    )),
                    // Parcel 2 in Feb (OPEN) -> linkedCashFlowTransactionId points to Feb!
                    recordObj(payFebUuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(histUuid),
                        "amount_cents" to AdxJsonValue.Num("5000"),
                        "received_at_millis" to AdxJsonValue.Num(feb12.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgPays).overallStatus)
        val reimbId = "reimb_adx_$histUuid"
        assertEquals("tx_reimb_pay_${payFebUuid}_$histUuid", db.reimbursementDao().getById(reimbId)!!.linkedCashFlowTransactionId)

        // Close January 2026 while February remains OPEN
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan18 + 1000L) is OperationResult.Success)

        // Update toll_reimbursement_history with ONLY Feb dates -> MUST still detect Jan installment and BLOCK!
        val pkgUpd = buildAdxPackageBytes(
            packageId = "PKG-R1B-T10-BLOCK",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-5",
            sourceCursorEnd = "chg-6",
            entitiesByType = mapOf(
                "toll_reimbursement_history" to listOf(recordObj(histUuid, 6, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "toll_entry_uuid" to AdxJsonValue.Str(tollUuid),
                    "amount_cents" to AdxJsonValue.Num("15000"),
                    "amount_received_cents" to AdxJsonValue.Num("12000"),
                    "status" to AdxJsonValue.Str("PARTIALLY_RECEIVED"),
                    "received_at_millis" to AdxJsonValue.Num(feb18.toString()),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                ), recordVersion = 2L))
            )
        )
        val receipt = processBytes(pkgUpd)
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, receipt.overallStatus)
        assertEquals(1, receipt.conflictCount)
        assertEquals("CLOSED_PERIOD_CONFLICT", db.adxReceiverDao().getConflictsForPackage("PKG-R1B-T10-BLOCK").single().conflictCode)
        assertNull(db.transactionDao().getById("tx_reimb_$histUuid"))
        assertEquals(12_000L, db.reimbursementDao().getById(reimbId)!!.amountDueCents)
        assertEquals(10_000L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)
        assertReimbursementInvariant(reimbId)
    }

    // =========================================================================
    // Teste 11 — Invariante financeira central em toda a jornada 1:N
    // =========================================================================
    @Test
    fun test11_financialInvariant_holdsAcrossFullLifecycleOfPaymentsManualHeaderTombstoneAndPersonal() = runTest {
        val feb01 = dateMillis(2026, Calendar.FEBRUARY, 1)
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val feb10 = dateMillis(2026, Calendar.FEBRUARY, 10)
        val feb15 = dateMillis(2026, Calendar.FEBRUARY, 15)
        val feb20 = dateMillis(2026, Calendar.FEBRUARY, 20)
        val vehUuid = uuid(11, 1)
        val tripUuid = uuid(11, 2)
        val revUuid = uuid(11, 3)
        val pay1Uuid = uuid(11, 4)
        val pay2Uuid = uuid(11, 5)
        val reimbId = "reimb_adx_$tripUuid"

        // Step 1: WORK trip + REQUESTED revenue (due = R$ 300)
        assertEquals(
            AdxReceiptStatusV1.ACCEPTED,
            processBytes(buildAdxPackageBytes(
                packageId = "PKG-R1B-T11-S1",
                syncType = AdxSyncType.FULL,
                sourceCursorStart = "0",
                sourceCursorEnd = "chg-3",
                entitiesByType = mapOf(
                    "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Compass")))),
                    "trip_entries" to listOf(recordObj(tripUuid, 2, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("150"),
                        "rate_per_km" to AdxJsonValue.Num("2.00"),
                        "event_date_millis" to AdxJsonValue.Num(feb01.toString())
                    ))),
                    "revenue_entries" to listOf(recordObj(revUuid, 3, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("30000"),
                        "status" to AdxJsonValue.Str("REQUESTED"),
                        "event_date_millis" to AdxJsonValue.Num(feb01.toString())
                    )))
                )
            )).overallStatus
        )
        assertReimbursementInvariant(reimbId)

        // Step 2: ADX payment #1 (Feb 10, R$ 100)
        assertEquals(
            AdxReceiptStatusV1.ACCEPTED,
            processBytes(buildAdxPackageBytes(
                packageId = "PKG-R1B-T11-S2",
                syncType = AdxSyncType.INCREMENTAL,
                sourceCursorStart = "chg-3",
                sourceCursorEnd = "chg-4",
                entitiesByType = mapOf(
                    "revenue_payments" to listOf(recordObj(pay1Uuid, 4, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(feb10.toString())
                    )))
                )
            )).overallStatus
        )
        assertReimbursementInvariant(reimbId)

        // Step 3: Backdated ADX payment #2 (Feb 05, R$ 50) -> pointer MUST STILL be Feb 10 (latest effective date!)
        assertEquals(
            AdxReceiptStatusV1.ACCEPTED,
            processBytes(buildAdxPackageBytes(
                packageId = "PKG-R1B-T11-S3",
                syncType = AdxSyncType.INCREMENTAL,
                sourceCursorStart = "chg-4",
                sourceCursorEnd = "chg-5",
                entitiesByType = mapOf(
                    "revenue_payments" to listOf(recordObj(pay2Uuid, 5, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revUuid),
                        "amount_cents" to AdxJsonValue.Num("5000"),
                        "received_at_millis" to AdxJsonValue.Num(feb05.toString())
                    )))
                )
            )).overallStatus
        )
        assertEquals("tx_reimb_pay_${pay1Uuid}_$revUuid", db.reimbursementDao().getById(reimbId)!!.linkedCashFlowTransactionId)
        assertReimbursementInvariant(reimbId)

        // Step 4: Manual receipt (Feb 15, R$ 50) + WORK header residual (Feb 20, total R$ 300 -> residual R$ 100)
        assertTrue(repo.receiveReimbursement(reimbId, 5_000L, "acc_main", feb15) is OperationResult.Success)
        assertReimbursementInvariant(reimbId)

        assertEquals(
            AdxReceiptStatusV1.ACCEPTED,
            processBytes(buildAdxPackageBytes(
                packageId = "PKG-R1B-T11-S4",
                syncType = AdxSyncType.INCREMENTAL,
                sourceCursorStart = "chg-5",
                sourceCursorEnd = "chg-6",
                entitiesByType = mapOf(
                    "trip_entries" to listOf(recordObj(tripUuid, 6, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("150"),
                        "rate_per_km" to AdxJsonValue.Num("2.00"),
                        "event_date_millis" to AdxJsonValue.Num(feb01.toString()),
                        "amount_received_cents" to AdxJsonValue.Num("30000"),
                        "received_at_millis" to AdxJsonValue.Num(feb20.toString())
                    ), recordVersion = 2L))
                )
            )).overallStatus
        )
        assertEquals(30_000L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)
        assertEquals(ReimbursementStatus.RECEIVED, db.reimbursementDao().getById(reimbId)!!.status)
        assertEquals("tx_km_reimb_$tripUuid", db.reimbursementDao().getById(reimbId)!!.linkedCashFlowTransactionId)
        assertReimbursementInvariant(reimbId)

        // Step 5: Tombstone pay1 (R$ 100) -> remaining = 5000 + 5000 + 10000 = 20000
        assertEquals(
            AdxReceiptStatusV1.ACCEPTED,
            processBytes(buildAdxPackageBytes(
                packageId = "PKG-R1B-T11-S5",
                syncType = AdxSyncType.INCREMENTAL,
                sourceCursorStart = "chg-6",
                sourceCursorEnd = "chg-7",
                entitiesByType = mapOf("revenue_payments" to emptyList()),
                tombstones = listOf(tombstoneObj(pay1Uuid, "revenue_payments", 7, feb20 + 1000L))
            )).overallStatus
        )
        assertEquals(20_000L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)
        assertEquals(ReimbursementStatus.PARTIALLY_RECEIVED, db.reimbursementDao().getById(reimbId)!!.status)
        assertReimbursementInvariant(reimbId)

        // Step 6: WORK -> PERSONAL -> 0 active txs, 0 received, null pointer
        assertEquals(
            AdxReceiptStatusV1.ACCEPTED,
            processBytes(buildAdxPackageBytes(
                packageId = "PKG-R1B-T11-S6",
                syncType = AdxSyncType.INCREMENTAL,
                sourceCursorStart = "chg-7",
                sourceCursorEnd = "chg-8",
                entitiesByType = mapOf(
                    "trip_entries" to listOf(recordObj(tripUuid, 8, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("PERSONAL"),
                        "distance_km" to AdxJsonValue.Num("150"),
                        "event_date_millis" to AdxJsonValue.Num(feb01.toString())
                    ), recordVersion = 3L))
                )
            )).overallStatus
        )
        assertEquals(0L, db.reimbursementDao().getById(reimbId)!!.amountReceivedCents)
        assertNull(db.reimbursementDao().getById(reimbId)!!.linkedCashFlowTransactionId)
        assertReimbursementInvariant(reimbId)
    }

    // =========================================================================
    // Teste 12 — Dry-run (tombstone, WORK update e WORK -> PERSONAL sem mutação)
    // =========================================================================
    @Test
    fun test12_dryRun_tombstoneWorkUpdateAndWorkToPersonal_zeroMutationsOrCursorOrConflictChanges() = runTest {
        val jan12 = dateMillis(2026, Calendar.JANUARY, 12)
        val feb05 = dateMillis(2026, Calendar.FEBRUARY, 5)
        val feb12 = dateMillis(2026, Calendar.FEBRUARY, 12)
        val vehUuid = uuid(12, 1)
        val tripOpenUuid = uuid(12, 2)
        val tripClosedUuid = uuid(12, 3)
        val revOpenUuid = uuid(12, 4)
        val revClosedUuid = uuid(12, 5)
        val payOpen1Uuid = uuid(12, 6)
        val payOpen2Uuid = uuid(12, 7)
        val payClosedUuid = uuid(12, 8)

        val pkgInit = buildAdxPackageBytes(
            packageId = "PKG-R1B-T12-INIT",
            syncType = AdxSyncType.FULL,
            sourceCursorStart = "0",
            sourceCursorEnd = "chg-8",
            entitiesByType = mapOf(
                "vehicles" to listOf(recordObj(vehUuid, 1, mapOf("name" to AdxJsonValue.Str("Pulse")))),
                "trip_entries" to listOf(
                    recordObj(tripOpenUuid, 2, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("100"),
                        "rate_per_km" to AdxJsonValue.Num("2.00"),
                        "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                    )),
                    recordObj(tripClosedUuid, 3, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_mode" to AdxJsonValue.Str("WORK"),
                        "distance_km" to AdxJsonValue.Num("100"),
                        "rate_per_km" to AdxJsonValue.Num("2.00"),
                        "event_date_millis" to AdxJsonValue.Num(jan12.toString())
                    ))
                ),
                "revenue_entries" to listOf(
                    recordObj(revOpenUuid, 4, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripOpenUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("20000"),
                        "status" to AdxJsonValue.Str("REQUESTED"),
                        "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                    )),
                    recordObj(revClosedUuid, 5, mapOf(
                        "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                        "trip_entry_uuid" to AdxJsonValue.Str(tripClosedUuid),
                        "category" to AdxJsonValue.Str("KM_REIMBURSEMENT"),
                        "amount_cents" to AdxJsonValue.Num("20000"),
                        "status" to AdxJsonValue.Str("REQUESTED"),
                        "event_date_millis" to AdxJsonValue.Num(jan12.toString())
                    ))
                ),
                "revenue_payments" to listOf(
                    recordObj(payOpen1Uuid, 6, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revOpenUuid),
                        "amount_cents" to AdxJsonValue.Num("6000"),
                        "received_at_millis" to AdxJsonValue.Num(feb05.toString())
                    )),
                    recordObj(payOpen2Uuid, 7, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revOpenUuid),
                        "amount_cents" to AdxJsonValue.Num("6000"),
                        "received_at_millis" to AdxJsonValue.Num(feb12.toString())
                    )),
                    recordObj(payClosedUuid, 8, mapOf(
                        "revenue_entry_uuid" to AdxJsonValue.Str(revClosedUuid),
                        "amount_cents" to AdxJsonValue.Num("10000"),
                        "received_at_millis" to AdxJsonValue.Num(jan12.toString())
                    ))
                )
            )
        )
        assertEquals(AdxReceiptStatusV1.ACCEPTED, processBytes(pkgInit).overallStatus)
        assertTrue(repo.closeOrReconcilePeriod("2026-01", PeriodStatus.CLOSED, nowMillis = jan12 + 1000L) is OperationResult.Success)

        // Create a real OPEN conflict on tripClosedUuid (WORK -> PERSONAL in closed Jan)
        val pkgClosedPersonal = buildAdxPackageBytes(
            packageId = "PKG-R1B-T12-REAL-CONF",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-8",
            sourceCursorEnd = "chg-9",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripClosedUuid, 9, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("PERSONAL"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "event_date_millis" to AdxJsonValue.Num(jan12.toString())
                ), recordVersion = 2L))
            )
        )
        assertEquals(AdxReceiptStatusV1.CONFLICT_PENDING, processBytes(pkgClosedPersonal, dryRun = false).overallStatus)
        assertEquals("OPEN", db.adxReceiverDao().getConflictsForPackage("PKG-R1B-T12-REAL-CONF").single().resolutionStatus)

        // Snapshot full state before dry-run simulations
        val balanceBefore = computeAccountBalance("acc_main")
        val txsBefore = db.transactionDao().getAllOnce()
        val reimbsBefore = db.reimbursementDao().getAllOnce()
        val eventsBefore = db.vehicleDao().getVehicleEventsOnce()

        // Dry-run 1: Tombstone payOpen2Uuid
        val pkgDryTomb = buildAdxPackageBytes(
            packageId = "PKG-R1B-T12-DRY-TOMB",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-8",
            sourceCursorEnd = "chg-9",
            entitiesByType = mapOf("revenue_payments" to emptyList()),
            tombstones = listOf(tombstoneObj(payOpen2Uuid, "revenue_payments", 9, feb12 + 1000L))
        )
        val dryTombReceipt = processBytes(pkgDryTomb, dryRun = true)
        assertTrue(dryTombReceipt.dryRun)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, dryTombReceipt.overallStatus)
        assertEquals(1, dryTombReceipt.deletedCount)

        // Dry-run 2: WORK update with residual header
        val pkgDryWork = buildAdxPackageBytes(
            packageId = "PKG-R1B-T12-DRY-WORK",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-8",
            sourceCursorEnd = "chg-9",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripOpenUuid, 9, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("WORK"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "rate_per_km" to AdxJsonValue.Num("2.00"),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString()),
                    "amount_received_cents" to AdxJsonValue.Num("20000"),
                    "received_at_millis" to AdxJsonValue.Num(feb12.toString())
                ), recordVersion = 2L))
            )
        )
        val dryWorkReceipt = processBytes(pkgDryWork, dryRun = true)
        assertTrue(dryWorkReceipt.dryRun)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, dryWorkReceipt.overallStatus)

        // Dry-run 3: WORK -> PERSONAL on tripOpenUuid
        val pkgDryPers = buildAdxPackageBytes(
            packageId = "PKG-R1B-T12-DRY-PERS",
            syncType = AdxSyncType.INCREMENTAL,
            sourceCursorStart = "chg-8",
            sourceCursorEnd = "chg-9",
            entitiesByType = mapOf(
                "trip_entries" to listOf(recordObj(tripOpenUuid, 9, mapOf(
                    "vehicle_uuid" to AdxJsonValue.Str(vehUuid),
                    "trip_mode" to AdxJsonValue.Str("PERSONAL"),
                    "distance_km" to AdxJsonValue.Num("100"),
                    "event_date_millis" to AdxJsonValue.Num(feb05.toString())
                ), recordVersion = 2L))
            )
        )
        val dryPersReceipt = processBytes(pkgDryPers, dryRun = true)
        assertTrue(dryPersReceipt.dryRun)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, dryPersReceipt.overallStatus)

        // Verify ZERO DB mutations, ZERO cancellations, ZERO balance changes, ZERO cursor advance!
        assertEquals(balanceBefore, computeAccountBalance("acc_main"))
        assertEquals(txsBefore, db.transactionDao().getAllOnce())
        assertEquals(reimbsBefore, db.reimbursementDao().getAllOnce())
        assertEquals(eventsBefore, db.vehicleDao().getVehicleEventsOnce())
        assertNull(db.adxReceiverDao().findPackageById("PKG-R1B-T12-DRY-TOMB"))
        assertNull(db.adxReceiverDao().findPackageById("PKG-R1B-T12-DRY-WORK"))
        assertNull(db.adxReceiverDao().findPackageById("PKG-R1B-T12-DRY-PERS"))
        assertEquals("chg-8", db.adxReceiverDao().findPackageById("PKG-R1B-T12-INIT")?.confirmedCursor)

        // Reopen Jan and dry-run pkgClosedPersonal -> existing OPEN conflict MUST stay OPEN!
        assertTrue(repo.reopenPeriod("2026-01", "Dry-run pós-reabertura", nowMillis = feb12) is OperationResult.Success)
        val dryAfterReopen = processBytes(pkgClosedPersonal, dryRun = true)
        assertEquals(AdxReceiptStatusV1.ACCEPTED, dryAfterReopen.overallStatus)
        assertEquals("OPEN", db.adxReceiverDao().getConflictsForPackage("PKG-R1B-T12-REAL-CONF").single().resolutionStatus)
        assertEquals(TripMode.WORK, db.vehicleDao().getEventById("ev_adx_$tripClosedUuid")!!.tripMode)
    }

    // =========================================================================
    // Invariant & Balance Assertions
    // =========================================================================
    private suspend fun assertReimbursementInvariant(reimbId: String) {
        val reimb = db.reimbursementDao().getById(reimbId)
        assertNotNull("Reembolso '$reimbId' deve existir", reimb)
        reimb!!
        val activeTxs = db.transactionDao().getByReimbursementId(reimbId)
            .filter { it.type == TransactionType.INCOME && it.status != TransactionStatus.CANCELLED }
        val expectedReceived = activeTxs.sumOf { it.effectiveAmountCents }
        assertEquals(
            "Invariante amountReceivedCents == sum(active txs) falhou para $reimbId",
            expectedReceived,
            reimb.amountReceivedCents
        )
        val expectedStatus = FinancialRulesEngine.resolveReimbursementStatus(
            amountDueCents = reimb.amountDueCents,
            amountRequestedCents = reimb.amountRequestedCents,
            amountReceivedCents = reimb.amountReceivedCents
        )
        assertEquals("Status de reembolso divergente para $reimbId", expectedStatus, reimb.status)
        val expectedLatestId = activeTxs
            .maxWithOrNull(
                compareBy(
                    { FinancialRulesEngine.effectiveDateMillis(it) },
                    { it.updatedAtMillis },
                    { it.createdAtMillis },
                    { it.id }
                )
            )
            ?.id
        assertEquals(
            "Ponteiro linkedCashFlowTransactionId divergente para $reimbId",
            expectedLatestId,
            reimb.linkedCashFlowTransactionId
        )
    }

    private suspend fun computeAccountBalance(accountId: String): Long {
        val acc = db.accountDao().getActiveAccountsOnce().first { it.id == accountId }
        val txs = db.transactionDao().getAllOnce()
        return FinancialRulesEngine.computeAccountBalanceCents(acc, txs)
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

    private fun tombstoneObj(
        syncUuid: String,
        entityType: String,
        changeSeq: Long,
        deletedAtMillis: Long,
        reason: String = "Removido na origem AUTOVEX"
    ): AdxJsonValue.Obj = AdxJsonValue.Obj(
        linkedMapOf(
            "syncUuid" to AdxJsonValue.Str(syncUuid),
            "entityType" to AdxJsonValue.Str(entityType),
            "changeId" to AdxJsonValue.Str("chg-$changeSeq"),
            "changeSequence" to AdxJsonValue.Num(changeSeq.toString()),
            "deletedAtMillis" to AdxJsonValue.Num(deletedAtMillis.toString()),
            "reason" to AdxJsonValue.Str(reason)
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
