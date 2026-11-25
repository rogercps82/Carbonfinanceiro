package com.example

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEventEntity
import com.example.data.local.VexFinDatabase
import com.example.data.repository.FinanceRepository
import com.example.data.repository.OperationResult
import com.example.domain.export.CsvExportDataset
import com.example.domain.export.JvmPdf14Backend
import com.example.domain.export.PdfReportSection
import com.example.domain.export.ReportCsvExporter
import com.example.domain.export.ReportExportContext
import com.example.domain.export.ReportPdfExporter
import com.example.domain.export.ReportPdfLayoutEngine
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.ReportRegime
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.AdvancedReportsCalculator
import com.example.domain.rules.FinancialRulesEngine
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.nio.charset.StandardCharsets
import java.util.Calendar

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Stage2MonthlyAnnualControlTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var context: Context
    private lateinit var db: VexFinDatabase
    private lateinit var repository: FinanceRepository

    @Before
    fun setup() = runTest {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, VexFinDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        repository = FinanceRepository(db, InMemoryAdxKeyTrustStore())
        repository.ensureStructuralDefaults()
    }

    @After
    fun tearDown() {
        db.close()
    }

    private fun dateMillis(year: Int, monthZeroBased: Int, day: Int, hour: Int = 12): Long =
        Calendar.getInstance().apply {
            set(Calendar.YEAR, year)
            set(Calendar.MONTH, monthZeroBased)
            set(Calendar.DAY_OF_MONTH, day)
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

    @Test
    fun `A and B - monthly snapshot isolates selected month and general accumulated remains invariant across month changes`() = runTest {
        val checking = AccountEntity(
            id = "acc_chk",
            name = "Conta Corrente",
            institution = "VexBank",
            type = AccountType.CHECKING,
            initialBalanceCents = 100_000L // R$ 1.000,00 initial balance
        )
        val savings = AccountEntity(
            id = "acc_sav",
            name = "Poupança",
            institution = "VexBank",
            type = AccountType.SAVINGS,
            initialBalanceCents = 50_000L // R$ 500,00 initial balance
        )
        db.accountDao().upsert(checking)
        db.accountDao().upsert(savings)

        val nowNov15 = dateMillis(2026, Calendar.NOVEMBER, 15)
        val nov05 = dateMillis(2026, Calendar.NOVEMBER, 5)
        val nov10 = dateMillis(2026, Calendar.NOVEMBER, 10)
        val oct10 = dateMillis(2026, Calendar.OCTOBER, 10)

        // November income settled (R$ 500), partial (R$ 200 planned / R$ 50 effective), planned (R$ 100)
        // November expense settled (R$ 120), partial (R$ 100 planned / R$ 40 effective), overdue (DUE on Nov 10 R$ 80), cancelled (R$ 999), transfer (R$ 300)
        // October income settled (R$ 300), expense settled (R$ 70)
        val txs = listOf(
            TransactionEntity(
                id = "tx_nov_inc_settled", title = "Salário Nov", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 50_000L, effectiveAmountCents = 50_000L,
                competencyDateMillis = nov05, settlementDateMillis = nov05,
                categoryId = "cat_salary", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_nov_inc_partial", title = "Freela Parcial", type = TransactionType.INCOME,
                status = TransactionStatus.PARTIALLY_SETTLED, plannedAmountCents = 20_000L, effectiveAmountCents = 5_000L,
                competencyDateMillis = nov10, settlementDateMillis = nov10,
                categoryId = "cat_salary", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_nov_inc_planned", title = "Bônus Previsto", type = TransactionType.INCOME,
                status = TransactionStatus.PLANNED, plannedAmountCents = 10_000L, effectiveAmountCents = 0L,
                competencyDateMillis = dateMillis(2026, Calendar.NOVEMBER, 25),
                dueDateMillis = dateMillis(2026, Calendar.NOVEMBER, 25),
                categoryId = "cat_salary", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_nov_exp_settled", title = "Mercado", type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED, plannedAmountCents = 12_000L, effectiveAmountCents = 12_000L,
                competencyDateMillis = nov05, settlementDateMillis = nov05,
                categoryId = "cat_food", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_nov_exp_partial", title = "Internet Parcial", type = TransactionType.EXPENSE,
                status = TransactionStatus.PARTIALLY_SETTLED, plannedAmountCents = 10_000L, effectiveAmountCents = 4_000L,
                competencyDateMillis = nov10, dueDateMillis = dateMillis(2026, Calendar.NOVEMBER, 25), settlementDateMillis = nov10,
                categoryId = "cat_housing", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_nov_exp_overdue", title = "Boleto Vencido", type = TransactionType.EXPENSE,
                status = TransactionStatus.DUE, plannedAmountCents = 8_000L, effectiveAmountCents = 0L,
                competencyDateMillis = nov10, dueDateMillis = nov10,
                categoryId = "cat_housing", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_nov_cancelled", title = "Cancelado", type = TransactionType.EXPENSE,
                status = TransactionStatus.CANCELLED, plannedAmountCents = 99_900L, effectiveAmountCents = 0L,
                competencyDateMillis = nov10, categoryId = "cat_food", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_nov_transfer", title = "Transferência", type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED, plannedAmountCents = 30_000L, effectiveAmountCents = 30_000L,
                competencyDateMillis = nov10, settlementDateMillis = nov10,
                categoryId = "cat_other_expense", accountId = checking.id, destinationAccountId = savings.id
            ),
            TransactionEntity(
                id = "tx_oct_inc", title = "Salário Out", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 30_000L, effectiveAmountCents = 30_000L,
                competencyDateMillis = oct10, settlementDateMillis = oct10,
                categoryId = "cat_salary", accountId = checking.id
            ),
            TransactionEntity(
                id = "tx_oct_exp", title = "Luz Out", type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED, plannedAmountCents = 7_000L, effectiveAmountCents = 7_000L,
                competencyDateMillis = oct10, settlementDateMillis = oct10,
                categoryId = "cat_housing", accountId = checking.id
            )
        )
        txs.forEach { db.transactionDao().upsert(it) }

        val novEvent = VehicleEventEntity(
            id = "ev_nov", vehicleId = "veh1", costType = VehicleCostType.TOLL, tripMode = TripMode.WORK,
            description = "Pedágio Nov", totalAmountCents = 1_500L, eventDateMillis = nov10
        )
        val novReimb = ReimbursementEntity(
            id = "reimb_nov", vehicleId = "veh1", vehicleEventId = novEvent.id,
            description = "Pedágio Nov", distanceKm = 0.0, ratePerKmCents = 0L,
            amountDueCents = 1_500L, amountReceivedCents = 0L, status = ReimbursementStatus.PENDING_DUE,
            createdAtMillis = nov10
        )
        val octEvent = VehicleEventEntity(
            id = "ev_oct", vehicleId = "veh1", costType = VehicleCostType.TOLL, tripMode = TripMode.WORK,
            description = "Pedágio Out", totalAmountCents = 2_000L, eventDateMillis = oct10
        )
        val octReimb = ReimbursementEntity(
            id = "reimb_oct", vehicleId = "veh1", vehicleEventId = octEvent.id,
            description = "Pedágio Out", distanceKm = 0.0, ratePerKmCents = 0L,
            amountDueCents = 2_000L, amountReceivedCents = 0L, status = ReimbursementStatus.PENDING_DUE,
            createdAtMillis = oct10
        )

        val snapNov = FinancialRulesEngine.computeMonthlyControlSnapshot(
            transactions = txs,
            vehicleEvents = listOf(novEvent, octEvent),
            reimbursements = listOf(novReimb, octReimb),
            periods = emptyList(),
            year = 2026,
            monthOneBased = 11,
            nowMillis = nowNov15
        )

        // Effective income = 50_000 + 5_000 = 55_000; Planned income = 50_000 + 20_000 + 10_000 = 80_000
        assertEquals(55_000L, snapNov.incomeEffectiveCents)
        assertEquals(80_000L, snapNov.incomePlannedCents)
        assertEquals(5_000L, snapNov.incomePartiallySettledEffectiveCents)
        assertEquals(25_000L, snapNov.incomePendingCents)

        // Effective expense = 12_000 + 4_000 = 16_000; Planned = 12_000 + 10_000 + 8_000 = 30_000
        assertEquals(16_000L, snapNov.expenseEffectiveCents)
        assertEquals(30_000L, snapNov.expensePlannedCents)
        assertEquals(4_000L, snapNov.expensePartiallySettledEffectiveCents)
        assertEquals(8_000L, snapNov.expenseOverduePendingCents)
        assertEquals(14_000L, snapNov.expensePendingCents)
        assertEquals(39_000L, snapNov.netEffectiveCents)
        assertEquals(50_000L, snapNov.netProjectedCents)

        // Monthly pendencies scoped strictly to Nov
        assertEquals(1_500L, snapNov.pendingReimbursementsInMonthCents)
        assertEquals(25_000L + 1_500L, snapNov.receivableInMonthCents)
        assertEquals(14_000L, snapNov.payableInMonthCents)
        assertEquals(5, snapNov.openItemsCount)
        assertEquals(1, snapNov.cancelledItemsCount)
        assertTrue(snapNov.isCurrentOngoingMonth)

        // General Accumulated Summary:
        // Operational cumulative = ALL months effective income (55_000 + 30_000 = 85_000) minus expenses (16_000 + 7_000 = 23_000) = 62_000
        // Note: initial balances (150_000) & transfers (30_000) do NOT inflate operational income/expense!
        val accWhenViewingNov = FinancialRulesEngine.computeGeneralAccumulatedSummary(
            accounts = listOf(checking, savings),
            transactions = txs,
            reimbursements = listOf(novReimb, octReimb)
        )
        assertEquals(85_000L, accWhenViewingNov.accumulatedEffectiveIncomeCents)
        assertEquals(23_000L, accWhenViewingNov.accumulatedEffectiveExpenseCents)
        assertEquals(62_000L, accWhenViewingNov.accumulatedOperationalNetCents)
        // Consolidated liquid balance = 150_000 initial + 62_000 net operational = 212_000
        assertEquals(212_000L, accWhenViewingNov.consolidatedBalanceCents)
        assertEquals(3_500L, accWhenViewingNov.globalPendingReimbursementsCents)
        assertEquals(28_500L, accWhenViewingNov.globalAccountsReceivableCents)
        assertEquals(14_000L, accWhenViewingNov.globalAccountsPayableCents)

        // Switching selected month (or selecting future month 2027-06) leaves General Accumulated identical
        val futureSnap = FinancialRulesEngine.computeMonthlyControlSnapshot(
            transactions = txs,
            vehicleEvents = listOf(novEvent, octEvent),
            reimbursements = listOf(novReimb, octReimb),
            periods = emptyList(),
            year = 2027,
            monthOneBased = 6,
            nowMillis = nowNov15
        )
        assertEquals(0L, futureSnap.incomeEffectiveCents)
        assertEquals(0L, futureSnap.expenseEffectiveCents)
        assertFalse(futureSnap.isCurrentOngoingMonth)
        assertEquals(txs.size, db.transactionDao().getAllOnce().size)
    }

    @Test
    fun `C - MoM handles year boundary Dec to Jan, zero previous base, and MTD proportional days`() {
        val dec10 = dateMillis(2025, Calendar.DECEMBER, 10)
        val dec28 = dateMillis(2025, Calendar.DECEMBER, 28)
        val jan05 = dateMillis(2026, Calendar.JANUARY, 5)
        val nowJan12 = dateMillis(2026, Calendar.JANUARY, 12)

        val txs = listOf(
            TransactionEntity(
                id = "tx_dec_1", title = "Rec Dez Dia 10", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 100_000L, effectiveAmountCents = 100_000L,
                competencyDateMillis = dec10, settlementDateMillis = dec10,
                categoryId = "cat_salary", accountId = "a1"
            ),
            TransactionEntity(
                id = "tx_dec_2", title = "Rec Dez Dia 28", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 200_000L, effectiveAmountCents = 200_000L,
                competencyDateMillis = dec28, settlementDateMillis = dec28,
                categoryId = "cat_salary", accountId = "a1"
            ),
            TransactionEntity(
                id = "tx_jan_1", title = "Rec Jan Dia 5", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 150_000L, effectiveAmountCents = 150_000L,
                competencyDateMillis = jan05, settlementDateMillis = jan05,
                categoryId = "cat_salary", accountId = "a1"
            )
        )

        val momJan = FinancialRulesEngine.computeMonthOverMonthComparison(
            transactions = txs,
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            periods = emptyList(),
            year = 2026,
            monthOneBased = 1,
            nowMillis = nowJan12
        )

        assertEquals("2026-01", momJan.currentPeriodKey)
        assertEquals("2025-12", momJan.previousPeriodKey)
        assertEquals(150_000L, momJan.currentIncomeEffectiveCents)
        assertEquals(300_000L, momJan.previousIncomeEffectiveCents)
        assertEquals(-150_000L, momJan.incomeDiffCents)
        assertEquals(-50f, momJan.incomeDiffPercent!!, 0.01f)
        // Previous expenses == 0L -> null % ("Sem base anterior")
        assertNull(momJan.expenseDiffPercent)
        // Ongoing month detection + MTD proportional comparison (days 1..12: 150_000 vs 100_000 -> +50%)
        assertTrue(momJan.isPartialCurrentMonth)
        assertNotNull(momJan.partialNotice)
        assertEquals(12, momJan.mtdDaysCompared)
        assertEquals(150_000L, momJan.mtdCurrentIncomeCents)
        assertEquals(100_000L, momJan.mtdPreviousIncomeCents)
        assertEquals(50f, momJan.mtdIncomeDiffPercent!!, 0.01f)
    }

    @Test
    fun `D E and F - period closing creates immutable snapshot, detects post-closing divergence, blocks duplicate logs, and reopens with required reason`() = runTest {
        db.accountDao().upsert(
            AccountEntity("acc_1", "Conta Teste", "Vex", AccountType.CHECKING, initialBalanceCents = 0L)
        )
        val nov10 = dateMillis(2026, Calendar.NOVEMBER, 10)
        db.transactionDao().upsert(
            TransactionEntity(
                id = "tx_1", title = "Venda Nov", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 40_000L, effectiveAmountCents = 40_000L,
                competencyDateMillis = nov10, settlementDateMillis = nov10,
                categoryId = "cat_inc_salary", accountId = "acc_1"
            )
        )

        // 1. Close 2026-11
        val closeRes = repository.closeOrReconcilePeriod("2026-11", PeriodStatus.CLOSED, note = "Fechamento conferido", nowMillis = nov10 + 1000L)
        assertTrue(closeRes is OperationResult.Success)
        val logsAfterClose = repository.getPeriodAuditLogsOnce("2026-11")
        assertEquals(1, logsAfterClose.size)
        val snapParsed = FinancialRulesEngine.extractLatestClosingSnapshot("2026-11", logsAfterClose)
        assertNotNull(snapParsed)
        assertEquals(40_000L, snapParsed!!.effectiveIncomeCents)
        assertEquals("Fechamento conferido", snapParsed.note)

        // 2. Redundant closing to CLOSED produces NO duplicate audit log
        val dupCloseRes = repository.closeOrReconcilePeriod("2026-11", PeriodStatus.CLOSED, nowMillis = nov10 + 2000L)
        assertTrue(dupCloseRes is OperationResult.Error)
        assertEquals(1, repository.getPeriodAuditLogsOnce("2026-11").size)

        // 3. Edit with manualPeriodOverride = true causes PeriodDivergenceReport to flag divergence while immutable snapshot keeps 40_000L
        val overrideRes = repository.updateTransaction(
            transactionId = "tx_1",
            title = "Venda Nov Ajustada",
            notes = "",
            type = TransactionType.INCOME,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 55_000L,
            effectiveAmountCents = 55_000L,
            competencyDateMillis = nov10,
            settlementDateMillis = nov10,
            categoryId = "cat_inc_salary",
            accountId = "acc_1",
            recurrence = RecurrenceFrequency.NONE,
            manualPeriodOverride = true
        )
        assertTrue("Expected Success, got $overrideRes", overrideRes is OperationResult.Success)
        val currentNovSnap = FinancialRulesEngine.computeMonthlyControlSnapshot(
            transactions = db.transactionDao().getAllOnce(),
            vehicleEvents = emptyList(),
            reimbursements = emptyList(),
            periods = db.periodDao().getPeriodsOnce(),
            year = 2026,
            monthOneBased = 11,
            nowMillis = nov10 + 3000L
        )
        val divergence = FinancialRulesEngine.computePeriodDivergence(currentNovSnap, snapParsed)
        assertNotNull(divergence)
        assertTrue(divergence.hasDivergence)
        assertEquals(15_000L, divergence.incomeDeltaCents)
        // Original snapshot remains untouched
        assertEquals(40_000L, FinancialRulesEngine.extractLatestClosingSnapshot("2026-11", repository.getPeriodAuditLogsOnce("2026-11"))!!.effectiveIncomeCents)

        // 4. Reopen requires non-blank reason
        val blankReopen = repository.reopenPeriod("2026-11", "   ")
        assertTrue(blankReopen is OperationResult.Error)
        val validReopen = repository.reopenPeriod("2026-11", "Ajuste autorizado após conferência")
        assertTrue(validReopen is OperationResult.Success)
        val logsAfterReopen = repository.getPeriodAuditLogsOnce("2026-11")
        assertEquals(2, logsAfterReopen.size)
        assertTrue(logsAfterReopen.any { it.action == "REOPEN" })
        assertNotNull(FinancialRulesEngine.extractLatestClosingSnapshot("2026-11", logsAfterReopen))
        assertEquals(PeriodStatus.OPEN, db.periodDao().getPeriodsOnce().firstOrNull { it.periodKey == "2026-11" }?.status)
    }

    @Test
    fun `G H and I - annual consolidated has 12 zero-filled months, flexible year comparison YTD and same-month work, and exports match`() {
        val nowMid2026 = dateMillis(2026, Calendar.JUNE, 20)
        val acc = AccountEntity("a1", "Principal", "Vex", AccountType.CHECKING, initialBalanceCents = 0L)
        val cats = listOf(
            CategoryEntity("cat_salary", "Salário", TransactionType.INCOME, "work", 0xFF00E676),
            CategoryEntity("cat_food", "Alimentação", TransactionType.EXPENSE, "restaurant", 0xFFFF4557)
        )
        val txs = listOf(
            // 2026: Jan (+2000 -500 = +1500), Mar (+1000 -1800 = -800) -> ONLY 2 active months
            TransactionEntity(
                id = "26_jan_inc", title = "Jan26", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 200_000L, effectiveAmountCents = 200_000L,
                competencyDateMillis = dateMillis(2026, Calendar.JANUARY, 10),
                settlementDateMillis = dateMillis(2026, Calendar.JANUARY, 10),
                categoryId = "cat_salary", accountId = acc.id
            ),
            TransactionEntity(
                id = "26_jan_exp", title = "ExpJan26", type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED, plannedAmountCents = 50_000L, effectiveAmountCents = 50_000L,
                competencyDateMillis = dateMillis(2026, Calendar.JANUARY, 12),
                settlementDateMillis = dateMillis(2026, Calendar.JANUARY, 12),
                categoryId = "cat_food", accountId = acc.id
            ),
            TransactionEntity(
                id = "26_mar_inc", title = "Mar26", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 100_000L, effectiveAmountCents = 100_000L,
                competencyDateMillis = dateMillis(2026, Calendar.MARCH, 10),
                settlementDateMillis = dateMillis(2026, Calendar.MARCH, 10),
                categoryId = "cat_salary", accountId = acc.id
            ),
            TransactionEntity(
                id = "26_mar_exp", title = "ExpMar26", type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED, plannedAmountCents = 180_000L, effectiveAmountCents = 180_000L,
                competencyDateMillis = dateMillis(2026, Calendar.MARCH, 15),
                settlementDateMillis = dateMillis(2026, Calendar.MARCH, 15),
                categoryId = "cat_food", accountId = acc.id
            ),
            // 2025: Jan (+1000), Oct (+5000 - excluded when YTD up to June 2026!)
            TransactionEntity(
                id = "25_jan_inc", title = "Jan25", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 100_000L, effectiveAmountCents = 100_000L,
                competencyDateMillis = dateMillis(2025, Calendar.JANUARY, 10),
                settlementDateMillis = dateMillis(2025, Calendar.JANUARY, 10),
                categoryId = "cat_salary", accountId = acc.id
            ),
            TransactionEntity(
                id = "25_oct_inc", title = "Out25", type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED, plannedAmountCents = 500_000L, effectiveAmountCents = 500_000L,
                competencyDateMillis = dateMillis(2025, Calendar.OCTOBER, 10),
                settlementDateMillis = dateMillis(2025, Calendar.OCTOBER, 10),
                categoryId = "cat_salary", accountId = acc.id
            )
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = dateMillis(2026, Calendar.JANUARY, 15)),
            regime = ReportRegime.EFFECTIVE,
            compareYearA = 2026,
            compareYearB = 2025,
            compareMonthNumber = 1,
            useYtdComparison = true
        )

        val report = AdvancedReportsCalculator.compute(
            accounts = listOf(acc),
            categories = cats,
            transactions = txs,
            filter = filter,
            periods = listOf(FinancialPeriodEntity("2026-01", PeriodStatus.CLOSED)),
            nowMillis = nowMid2026
        )

        // G: Annual consolidated always has 12 fixed Jan-Dec rows
        val annual = report.annualConsolidated
        assertEquals(2026, annual.year)
        assertEquals(12, annual.months.size)
        assertEquals("2026-01", annual.months.first().monthKey)
        assertEquals("2026-12", annual.months.last().monthKey)
        assertEquals(PeriodStatus.CLOSED, annual.months[0].periodStatus)
        assertEquals(0L, annual.months[1].effectiveIncomeCents)
        assertFalse(annual.months[1].hasActivity)
        assertEquals(300_000L, annual.totalEffectiveIncomeCents)
        assertEquals(230_000L, annual.totalEffectiveExpenseCents)
        assertEquals(70_000L, annual.totalEffectiveNetCents)
        assertEquals("2026-01", annual.bestMonth?.monthKey)
        assertEquals("2026-03", annual.worstMonth?.monthKey)
        // Average over 2 active months (NOT divided by 12!) -> 300_000 / 2 = 150_000 income
        assertEquals(2, annual.activeMonthsCount)
        assertEquals(150_000L, annual.averageMonthlyEffectiveIncomeCents)
        assertEquals(115_000L, annual.averageMonthlyEffectiveExpenseCents)
        assertTrue(annual.isPartialCurrentYear)

        // H: Flexible Year Comparison with YTD cutoff (Jan..Jun -> excludes Oct 2025!)
        val cmpYtd = report.yearComparison
        assertTrue(cmpYtd.isPartialComparison)
        assertTrue(cmpYtd.isYtdMode)
        assertEquals(6, cmpYtd.ytdCutoffMonth)
        assertEquals(300_000L, cmpYtd.yearAEffectiveIncomeCents)
        assertEquals(100_000L, cmpYtd.yearBEffectiveIncomeCents) // Oct 2025 excluded in YTD!
        assertEquals(200f, cmpYtd.incomeEffectiveDiffPercent!!, 0.01f)
        // Same-month across years: Jan/2026 (200_000) vs Jan/2025 (100_000)
        assertEquals(1, cmpYtd.sameMonthNumber)
        assertEquals(100_000L, cmpYtd.sameMonthIncomeDiffCents)
        assertEquals(100f, cmpYtd.sameMonthIncomeDiffPercent!!, 0.01f)

        // Full-year comparison includes Oct 2025 (100_000 + 500_000 = 600_000)
        val fullYearReport = AdvancedReportsCalculator.compute(
            accounts = listOf(acc),
            categories = cats,
            transactions = txs,
            filter = filter.copy(useYtdComparison = false),
            nowMillis = nowMid2026
        )
        assertEquals(600_000L, fullYearReport.yearComparison.yearBEffectiveIncomeCents)

        // I: CSV & PDF parity for ANNUAL_CONSOLIDATED & YEAR_COMPARISON
        val exportCtx = ReportExportContext(
            report = report,
            accounts = listOf(acc),
            categories = cats,
            transactions = txs,
            generatedAtMillis = nowMid2026
        )
        val outDir = tempFolder.newFolder("stage2_exports")
        val annualCsv = ReportCsvExporter.exportToFile(exportCtx, CsvExportDataset.ANNUAL_CONSOLIDATED, outDir)
        val compareCsv = ReportCsvExporter.exportToFile(exportCtx, CsvExportDataset.YEAR_COMPARISON, outDir)
        assertTrue(annualCsv.file.readText(StandardCharsets.UTF_8).contains("2026-01"))
        assertTrue(compareCsv.file.readText(StandardCharsets.UTF_8).contains("2026"))

        val pdfArtifact = ReportPdfExporter.exportToFile(
            exportCtx,
            listOf(PdfReportSection.ANNUAL_CONSOLIDATED, PdfReportSection.YEAR_COMPARISON),
            outDir,
            JvmPdf14Backend
        )
        assertTrue(pdfArtifact.file.exists())
        assertTrue(pdfArtifact.pageCount >= 1)
        val plan = ReportPdfLayoutEngine.buildPlan(exportCtx, listOf(PdfReportSection.ANNUAL_CONSOLIDATED, PdfReportSection.YEAR_COMPARISON))
        assertEquals(2, plan.sectionsIncluded.size)
    }
}
