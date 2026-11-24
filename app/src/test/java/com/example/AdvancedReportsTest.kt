package com.example

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.TransactionEntity
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.EvolutionWindowMonths
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.ProjectionHorizonDays
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReportRegime
import com.example.domain.model.TopExpensesLimit
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TrendDirection
import com.example.domain.rules.FinancialRulesEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Calendar

class AdvancedReportsTest {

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

    private val checking = AccountEntity(
        id = "acc_chk",
        name = "Conta Corrente",
        institution = "Banco",
        type = AccountType.CHECKING,
        initialBalanceCents = 1_000_000L // R$ 10.000,00
    )

    private val savings = AccountEntity(
        id = "acc_sav",
        name = "Reserva",
        institution = "Banco",
        type = AccountType.SAVINGS,
        initialBalanceCents = 200_000L // R$ 2.000,00
    )

    private val card = AccountEntity(
        id = "acc_card",
        name = "Cartão Black",
        institution = "Banco",
        type = AccountType.CREDIT_CARD,
        initialBalanceCents = 0L,
        creditLimitCents = 500_000L
    )

    private val categories = listOf(
        CategoryEntity("cat_salary", "Salário", TransactionType.INCOME, "work", 0xFF00E676),
        CategoryEntity("cat_reimb", "Reembolso", TransactionType.INCOME, "car", 0xFF10B981),
        CategoryEntity("cat_freelance", "Serviços", TransactionType.INCOME, "bolt", 0xFF38BDF8),
        CategoryEntity("cat_housing", "Moradia", TransactionType.EXPENSE, "home", 0xFFFF4557),
        CategoryEntity("cat_food", "Alimentação", TransactionType.EXPENSE, "restaurant", 0xFFF59E0B),
        CategoryEntity("cat_vehicle", "Veículo", TransactionType.EXPENSE, "directions_car", 0xFFEF4444),
        CategoryEntity("cat_trf", "Transferência", TransactionType.TRANSFER, "swap_horiz", 0xFF94A3B8)
    )

    @Test
    fun `dre strictly separates effective vs planned and excludes internal transfers and cancelled items`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val txs = listOf(
            // Effective income: R$ 5.000
            TransactionEntity(
                title = "Salário",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 500_000L,
                effectiveAmountCents = 500_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            // Effective reimbursement cash inflow (counted once, highlighted in DRE)
            TransactionEntity(
                title = "Reembolso KM",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 40_000L,
                effectiveAmountCents = 40_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_reimb",
                accountId = checking.id,
                reimbursementId = "reimb_1"
            ),
            // Planned income (not settled): R$ 1.000
            TransactionEntity(
                title = "Consultoria Prevista",
                type = TransactionType.INCOME,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 100_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = ref,
                dueDateMillis = dateMillis(2026, Calendar.MAY, 25),
                categoryId = "cat_freelance",
                accountId = checking.id
            ),
            // Partially settled expense: planned R$ 2.000, effective R$ 1.200
            TransactionEntity(
                title = "Aluguel",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.PARTIALLY_SETTLED,
                plannedAmountCents = 200_000L,
                effectiveAmountCents = 120_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_housing",
                accountId = checking.id
            ),
            // Planned DUE expense: R$ 800
            TransactionEntity(
                title = "Seguro Auto",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.DUE,
                plannedAmountCents = 80_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = ref,
                dueDateMillis = dateMillis(2026, Calendar.MAY, 28),
                categoryId = "cat_vehicle",
                accountId = checking.id
            ),
            // Internal transfer (MUST NOT enter DRE income or expense)
            TransactionEntity(
                title = "Transferência Reserva",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 150_000L,
                effectiveAmountCents = 150_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_trf",
                accountId = checking.id,
                destinationAccountId = savings.id
            ),
            // Card bill payment transfer (MUST NOT duplicate expense in DRE)
            TransactionEntity(
                title = "Pagamento Fatura",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 90_000L,
                effectiveAmountCents = 90_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_trf",
                accountId = checking.id,
                destinationAccountId = card.id
            ),
            // Cancelled expense (MUST NOT enter DRE)
            TransactionEntity(
                title = "Lançamento Cancelado",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.CANCELLED,
                plannedAmountCents = 500_000L,
                effectiveAmountCents = 500_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_food",
                accountId = checking.id
            )
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref)
        )
        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking, savings, card),
            categories = categories,
            transactions = txs,
            filter = filter,
            nowMillis = ref
        )

        // Effective: 500_000 + 40_000 = 540_000 income; 120_000 expense; net = 420_000
        assertEquals(540_000L, report.dre.effectiveIncomeCents)
        assertEquals(120_000L, report.dre.effectiveExpenseCents)
        assertEquals(420_000L, report.dre.effectiveNetCents)
        assertEquals(40_000L, report.dre.effectiveReimbursementsCents)

        // Planned: 500_000 + 40_000 + 100_000 = 640_000 income; 200_000 + 80_000 = 280_000 expense; net = 360_000
        assertEquals(640_000L, report.dre.plannedIncomeCents)
        assertEquals(280_000L, report.dre.plannedExpenseCents)
        assertEquals(360_000L, report.dre.plannedNetCents)
        assertEquals(60_000L, report.dre.netVarianceCents) // 420_000 - 360_000
    }

    @Test
    fun `income by category respects effective vs planned regime and drill-down matches 1 to 1`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val txs = listOf(
            TransactionEntity(
                title = "Salário Maio",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 400_000L,
                effectiveAmountCents = 400_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            TransactionEntity(
                title = "Reembolso Viagem",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 100_000L,
                effectiveAmountCents = 100_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_reimb",
                accountId = checking.id,
                reimbursementId = "r1"
            ),
            TransactionEntity(
                title = "Projeto Previsto",
                type = TransactionType.INCOME,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 250_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = ref,
                categoryId = "cat_freelance",
                accountId = checking.id
            )
        )

        val effectiveFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref),
            regime = ReportRegime.EFFECTIVE
        )
        val effectiveReport = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = effectiveFilter,
            nowMillis = ref
        )
        assertEquals(2, effectiveReport.incomeByCategory.size)
        assertEquals(500_000L, effectiveReport.incomeByCategory.sumOf { it.amountCents })
        assertEquals(80f, effectiveReport.incomeByCategory.first().sharePercent, 0.1f)
        assertEquals(
            1,
            FinancialRulesEngine.getTransactionsForCategoryInReport(
                txs, "cat_salary", TransactionType.INCOME, effectiveFilter
            ).size
        )
        assertEquals(
            0,
            FinancialRulesEngine.getTransactionsForCategoryInReport(
                txs, "cat_freelance", TransactionType.INCOME, effectiveFilter
            ).size
        )

        val plannedFilter = effectiveFilter.copy(regime = ReportRegime.PLANNED)
        val plannedReport = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = plannedFilter,
            nowMillis = ref
        )
        assertEquals(3, plannedReport.incomeByCategory.size)
        assertEquals(750_000L, plannedReport.incomeByCategory.sumOf { it.amountCents })
        assertEquals(
            1,
            FinancialRulesEngine.getTransactionsForCategoryInReport(
                txs, "cat_freelance", TransactionType.INCOME, plannedFilter
            ).size
        )
    }

    @Test
    fun `evolution supports 6 and 12 months, computes MoM and averages, and gates YoY on prior year history`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val april2026 = dateMillis(2026, Calendar.APRIL, 15)
        val may2025 = dateMillis(2025, Calendar.MAY, 15)

        val currentYearOnlyTxs = listOf(
            TransactionEntity(
                title = "Receita Abril",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 400_000L,
                effectiveAmountCents = 400_000L,
                competencyDateMillis = april2026,
                settlementDateMillis = april2026,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            TransactionEntity(
                title = "Despesa Abril",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 200_000L,
                effectiveAmountCents = 200_000L,
                competencyDateMillis = april2026,
                settlementDateMillis = april2026,
                categoryId = "cat_housing",
                accountId = checking.id
            ),
            TransactionEntity(
                title = "Receita Maio",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 500_000L,
                effectiveAmountCents = 500_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            TransactionEntity(
                title = "Despesa Maio",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 250_000L,
                effectiveAmountCents = 250_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_housing",
                accountId = checking.id
            )
        )

        val filter6m = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref),
            evolutionWindow = EvolutionWindowMonths.MONTHS_6
        )
        val report6m = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = currentYearOnlyTxs,
            filter = filter6m,
            nowMillis = ref
        )

        assertEquals(6, report6m.evolution.points.size)
        // MoM income: (500k - 400k) / 400k = +25%
        assertEquals(25f, report6m.evolution.momIncomeDeltaPercent!!, 0.1f)
        // MoM expense: (250k - 200k) / 200k = +25%
        assertEquals(25f, report6m.evolution.momExpenseDeltaPercent!!, 0.1f)
        // No 2025 history -> YoY MUST NOT be invented
        assertFalse(report6m.evolution.hasYoYData)
        assertNotNull(report6m.evolution.yoyNotice)

        // Now add 2025 data and switch to 12-month window -> YoY activates
        val withPrevYear = currentYearOnlyTxs + listOf(
            TransactionEntity(
                title = "Receita Maio 2025",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 450_000L,
                effectiveAmountCents = 450_000L,
                competencyDateMillis = may2025,
                settlementDateMillis = may2025,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            TransactionEntity(
                title = "Despesa Maio 2025",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 225_000L,
                effectiveAmountCents = 225_000L,
                competencyDateMillis = may2025,
                settlementDateMillis = may2025,
                categoryId = "cat_housing",
                accountId = checking.id
            )
        )
        val report12m = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = withPrevYear,
            filter = filter6m.copy(evolutionWindow = EvolutionWindowMonths.MONTHS_12),
            nowMillis = ref
        )
        assertEquals(12, report12m.evolution.points.size)
        assertTrue(report12m.evolution.hasYoYData)
        assertNull(report12m.evolution.yoyNotice)
        assertEquals(900_000L, report12m.evolution.yoyCurrentIncomeCents)
        assertEquals(450_000L, report12m.evolution.yoyPreviousIncomeCents)
        assertEquals(100f, report12m.evolution.yoyIncomeDeltaPercent!!, 0.1f)
    }

    @Test
    fun `balance evolution nets internal transfers in consolidated scope and isolates single account scope`() {
        val april10 = dateMillis(2026, Calendar.APRIL, 10)
        val may05 = dateMillis(2026, Calendar.MAY, 5)
        val may12 = dateMillis(2026, Calendar.MAY, 12)
        val may20 = dateMillis(2026, Calendar.MAY, 20)

        val txs = listOf(
            // Prior period income on checking: +100_000
            TransactionEntity(
                title = "Receita Abril",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 100_000L,
                effectiveAmountCents = 100_000L,
                competencyDateMillis = april10,
                settlementDateMillis = april10,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            // May 5: Income on checking +300_000
            TransactionEntity(
                title = "Salário Maio",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 300_000L,
                effectiveAmountCents = 300_000L,
                competencyDateMillis = may05,
                settlementDateMillis = may05,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            // May 12: Internal transfer Checking -> Savings 150_000 (consolidated net = 0, single checking = -150_000)
            TransactionEntity(
                title = "Aporte Reserva",
                type = TransactionType.TRANSFER,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 150_000L,
                effectiveAmountCents = 150_000L,
                competencyDateMillis = may12,
                settlementDateMillis = may12,
                categoryId = "cat_trf",
                accountId = checking.id,
                destinationAccountId = savings.id
            ),
            // May 20: Expense on checking -80_000
            TransactionEntity(
                title = "Supermercado",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 80_000L,
                effectiveAmountCents = 80_000L,
                competencyDateMillis = may20,
                settlementDateMillis = may20,
                categoryId = "cat_food",
                accountId = checking.id
            )
        )

        val mayFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = may12)
        )
        val consolidated = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking, savings, card),
            categories = categories,
            transactions = txs,
            filter = mayFilter,
            nowMillis = may20
        ).balanceEvolution

        // Opening = checking(1_000_000) + savings(200_000) + april(+100_000) = 1_300_000
        assertEquals(1_300_000L, consolidated.openingBalanceCents)
        assertEquals(300_000L, consolidated.effectiveInflowsCents)
        assertEquals(80_000L, consolidated.effectiveOutflowsCents)
        assertEquals(1_520_000L, consolidated.closingBalanceCents)
        assertEquals(220_000L, consolidated.balanceVariationCents)
        assertTrue(consolidated.points.size >= 3)

        // Single account scope (Checking only): sees internal transfer outflow -150_000
        val checkingOnly = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking, savings, card),
            categories = categories,
            transactions = txs,
            filter = mayFilter.copy(accountId = checking.id),
            nowMillis = may20
        ).balanceEvolution

        assertEquals(1_100_000L, checkingOnly.openingBalanceCents) // 1_000_000 + 100_000
        assertEquals(300_000L, checkingOnly.effectiveInflowsCents)
        assertEquals(230_000L, checkingOnly.effectiveOutflowsCents) // 150_000 transfer + 80_000 expense
        assertEquals(1_170_000L, checkingOnly.closingBalanceCents)
    }

    @Test
    fun `projected cash flow supports 30 60 90 day horizons and flags negative balance alerts`() {
        val now = dateMillis(2026, Calendar.MAY, 1)
        val in10Days = dateMillis(2026, Calendar.MAY, 11)
        val in45Days = dateMillis(2026, Calendar.JUNE, 15)
        val in75Days = dateMillis(2026, Calendar.JULY, 15)

        val tightAccount = checking.copy(initialBalanceCents = 100_000L) // R$ 1.000,00
        val txs = listOf(
            // Due in 10 days: R$ 600 (balance stays +400)
            TransactionEntity(
                title = "Conta 10d",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.DUE,
                plannedAmountCents = 60_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = in10Days,
                dueDateMillis = in10Days,
                categoryId = "cat_housing",
                accountId = tightAccount.id
            ),
            // Due in 45 days: R$ 800 (pushes balance to -400 -> negative alert in 60d and 90d!)
            TransactionEntity(
                title = "IPVA 45d",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 80_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = in45Days,
                dueDateMillis = in45Days,
                categoryId = "cat_vehicle",
                accountId = tightAccount.id
            ),
            // Planned inflow in 75 days: R$ 1.000 (recovers balance to +600 at 90d, lowest still -400)
            TransactionEntity(
                title = "Recebimento 75d",
                type = TransactionType.INCOME,
                status = TransactionStatus.PLANNED,
                plannedAmountCents = 100_000L,
                effectiveAmountCents = 0L,
                competencyDateMillis = in75Days,
                dueDateMillis = in75Days,
                categoryId = "cat_freelance",
                accountId = tightAccount.id
            )
        )

        val baseFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = now)
        )

        val proj30 = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(tightAccount),
            categories = categories,
            transactions = txs,
            filter = baseFilter.copy(projectionHorizon = ProjectionHorizonDays.DAYS_30),
            nowMillis = now
        ).projectedCashFlow
        assertEquals(60_000L, proj30.totalPlannedOutflowsCents)
        assertEquals(40_000L, proj30.finalProjectedBalanceCents)
        assertFalse(proj30.hasNegativeProjectionAlert)

        val proj60 = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(tightAccount),
            categories = categories,
            transactions = txs,
            filter = baseFilter.copy(projectionHorizon = ProjectionHorizonDays.DAYS_60),
            nowMillis = now
        ).projectedCashFlow
        assertEquals(140_000L, proj60.totalPlannedOutflowsCents)
        assertEquals(-40_000L, proj60.finalProjectedBalanceCents)
        assertTrue(proj60.hasNegativeProjectionAlert)
        assertNotNull(proj60.firstNegativePeriodLabel)

        val proj90 = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(tightAccount),
            categories = categories,
            transactions = txs,
            filter = baseFilter.copy(projectionHorizon = ProjectionHorizonDays.DAYS_90),
            nowMillis = now
        ).projectedCashFlow
        assertEquals(100_000L, proj90.totalPlannedInflowsCents)
        assertEquals(140_000L, proj90.totalPlannedOutflowsCents)
        assertEquals(60_000L, proj90.finalProjectedBalanceCents)
        assertEquals(-40_000L, proj90.lowestProjectedBalanceCents)
        assertTrue(proj90.hasNegativeProjectionAlert)
    }

    @Test
    fun `recurring expenses separates real recurring from variable without inventing recurrence`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val txs = listOf(
            TransactionEntity(
                title = "Salário",
                type = TransactionType.INCOME,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 1_000_000L,
                effectiveAmountCents = 1_000_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_salary",
                accountId = checking.id
            ),
            // Monthly recurring: R$ 2.500/mês
            TransactionEntity(
                title = "Aluguel",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 250_000L,
                effectiveAmountCents = 250_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_housing",
                accountId = checking.id,
                recurrence = RecurrenceFrequency.MONTHLY
            ),
            // Yearly recurring: R$ 1.200/ano -> R$ 100/mês committed estimate
            TransactionEntity(
                title = "Anuidade Clube",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 120_000L,
                effectiveAmountCents = 120_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_housing",
                accountId = checking.id,
                recurrence = RecurrenceFrequency.ANNUAL
            ),
            // Variable non-recurring expense: R$ 800
            TransactionEntity(
                title = "Jantar Especial",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 80_000L,
                effectiveAmountCents = 80_000L,
                competencyDateMillis = ref,
                settlementDateMillis = ref,
                categoryId = "cat_food",
                accountId = checking.id,
                recurrence = RecurrenceFrequency.NONE
            )
        )

        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref)
            ),
            nowMillis = ref
        ).recurringExpenses

        assertEquals(2, report.recurringCount)
        assertEquals(1, report.variableCount)
        assertEquals(370_000L, report.recurringTotalCents)
        assertEquals(80_000L, report.variableTotalCents)
        // Monthly committed estimate = 250_000 (monthly) + 120_000/12 (10_000) = 260_000
        assertEquals(260_000L, report.monthlyCommittedEstimateCents)
        // Share of income: 370_000 / 1_000_000 = 37%
        assertEquals(37f, report.fixedShareOfIncomePercent, 0.1f)
    }

    @Test
    fun `top expenses respects Top 5 10 20 limits and transparently flags atypical expenses`() {
        val ref = dateMillis(2026, Calendar.MAY, 15)
        val txs = mutableListOf<TransactionEntity>()
        // 12 regular food expenses around R$ 100
        for (i in 1..12) {
            txs += TransactionEntity(
                title = "Refeição $i",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 10_000L + (i * 100L),
                effectiveAmountCents = 10_000L + (i * 100L),
                competencyDateMillis = dateMillis(2026, Calendar.MAY, i),
                settlementDateMillis = dateMillis(2026, Calendar.MAY, i),
                categoryId = "cat_food",
                accountId = checking.id
            )
        }
        // 1 atypical outlier in food: R$ 950 (~9x category baseline)
        txs += TransactionEntity(
            title = "Evento Corporativo Jantar",
            type = TransactionType.EXPENSE,
            status = TransactionStatus.SETTLED,
            plannedAmountCents = 95_000L,
            effectiveAmountCents = 95_000L,
            competencyDateMillis = dateMillis(2026, Calendar.MAY, 14),
            settlementDateMillis = dateMillis(2026, Calendar.MAY, 14),
            categoryId = "cat_food",
            accountId = checking.id
        )

        val baseFilter = AdvancedReportFilter(
            period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = ref)
        )
        val top5 = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = baseFilter.copy(topLimit = TopExpensesLimit.TOP_5),
            nowMillis = ref
        ).topExpenses
        assertEquals(5, top5.items.size)
        assertEquals("Evento Corporativo Jantar", top5.items.first().transaction.title)
        assertTrue(top5.items.first().isAtypical)
        assertNotNull(top5.items.first().atypicalReason)
        assertEquals(1, top5.atypicalCount)

        val top10 = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = baseFilter.copy(topLimit = TopExpensesLimit.TOP_10),
            nowMillis = ref
        ).topExpenses
        assertEquals(10, top10.items.size)

        val top20 = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = baseFilter.copy(topLimit = TopExpensesLimit.TOP_20),
            nowMillis = ref
        ).topExpenses
        assertEquals(13, top20.items.size)
    }

    @Test
    fun `combined advanced filters consistently scope DRE, categories, recurring, and top expenses`() {
        val start = dateMillis(2026, Calendar.MAY, 1)
        val inside = dateMillis(2026, Calendar.MAY, 10)
        val outside = dateMillis(2026, Calendar.MAY, 25)
        val end = dateMillis(2026, Calendar.MAY, 15, hour = 23)

        val txs = listOf(
            // Matches all filters: inside range, checking, cat_vehicle, SETTLED, AUTOVEX_ADX
            TransactionEntity(
                title = "Manutenção ADX",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 70_000L,
                effectiveAmountCents = 70_000L,
                competencyDateMillis = inside,
                settlementDateMillis = inside,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            ),
            // Different source (MANUAL) -> excluded
            TransactionEntity(
                title = "Lavagem Manual",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 12_000L,
                effectiveAmountCents = 12_000L,
                competencyDateMillis = inside,
                settlementDateMillis = inside,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.MANUAL
            ),
            // Outside custom date range -> excluded
            TransactionEntity(
                title = "Revisão ADX Tardia",
                type = TransactionType.EXPENSE,
                status = TransactionStatus.SETTLED,
                plannedAmountCents = 90_000L,
                effectiveAmountCents = 90_000L,
                competencyDateMillis = outside,
                settlementDateMillis = outside,
                categoryId = "cat_vehicle",
                accountId = checking.id,
                externalSource = ExternalSourceSystem.AUTOVEX_ADX
            )
        )

        val filter = AdvancedReportFilter(
            period = FinancialPeriodFilter(
                type = PeriodFilterType.CUSTOM,
                referenceMillis = inside,
                customStartMillis = start,
                customEndMillis = end
            ),
            regime = ReportRegime.EFFECTIVE,
            accountId = checking.id,
            categoryId = "cat_vehicle",
            status = TransactionStatus.SETTLED,
            source = ExternalSourceSystem.AUTOVEX_ADX
        )
        val report = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = filter,
            nowMillis = inside
        )

        assertEquals(70_000L, report.dre.effectiveExpenseCents)
        assertEquals(1, report.expenseByCategory.size)
        assertEquals(70_000L, report.expenseByCategory.first().amountCents)
        assertEquals(1, report.topExpenses.items.size)
        assertEquals("Manutenção ADX", report.topExpenses.items.first().transaction.title)
        assertEquals(4, filter.activeExtraFilterCount())
    }

    @Test
    fun `historical indicators compute monthly savings, commitment, and trend directions accurately`() {
        val m1 = dateMillis(2026, Calendar.FEBRUARY, 15)
        val m2 = dateMillis(2026, Calendar.MARCH, 15)
        val m3 = dateMillis(2026, Calendar.APRIL, 15)
        val m4 = dateMillis(2026, Calendar.MAY, 15)

        // Improving savings rate over 4 months: 10% -> 20% -> 35% -> 50%
        val txs = listOf(
            // Feb: 1000 inc, 900 exp (10% savings)
            TransactionEntity(title = "Inc Feb", type = TransactionType.INCOME, status = TransactionStatus.SETTLED, plannedAmountCents = 100_000L, effectiveAmountCents = 100_000L, competencyDateMillis = m1, settlementDateMillis = m1, categoryId = "cat_salary", accountId = checking.id),
            TransactionEntity(title = "Exp Feb", type = TransactionType.EXPENSE, status = TransactionStatus.SETTLED, plannedAmountCents = 90_000L, effectiveAmountCents = 90_000L, competencyDateMillis = m1, settlementDateMillis = m1, categoryId = "cat_housing", accountId = checking.id, recurrence = RecurrenceFrequency.MONTHLY),
            // Mar: 1000 inc, 800 exp (20% savings)
            TransactionEntity(title = "Inc Mar", type = TransactionType.INCOME, status = TransactionStatus.SETTLED, plannedAmountCents = 100_000L, effectiveAmountCents = 100_000L, competencyDateMillis = m2, settlementDateMillis = m2, categoryId = "cat_salary", accountId = checking.id),
            TransactionEntity(title = "Exp Mar", type = TransactionType.EXPENSE, status = TransactionStatus.SETTLED, plannedAmountCents = 80_000L, effectiveAmountCents = 80_000L, competencyDateMillis = m2, settlementDateMillis = m2, categoryId = "cat_housing", accountId = checking.id, recurrence = RecurrenceFrequency.MONTHLY),
            // Apr: 1000 inc, 650 exp (35% savings)
            TransactionEntity(title = "Inc Apr", type = TransactionType.INCOME, status = TransactionStatus.SETTLED, plannedAmountCents = 100_000L, effectiveAmountCents = 100_000L, competencyDateMillis = m3, settlementDateMillis = m3, categoryId = "cat_salary", accountId = checking.id),
            TransactionEntity(title = "Exp Apr", type = TransactionType.EXPENSE, status = TransactionStatus.SETTLED, plannedAmountCents = 65_000L, effectiveAmountCents = 65_000L, competencyDateMillis = m3, settlementDateMillis = m3, categoryId = "cat_housing", accountId = checking.id, recurrence = RecurrenceFrequency.MONTHLY),
            // May: 1000 inc, 500 exp (50% savings)
            TransactionEntity(title = "Inc May", type = TransactionType.INCOME, status = TransactionStatus.SETTLED, plannedAmountCents = 100_000L, effectiveAmountCents = 100_000L, competencyDateMillis = m4, settlementDateMillis = m4, categoryId = "cat_salary", accountId = checking.id),
            TransactionEntity(title = "Exp May", type = TransactionType.EXPENSE, status = TransactionStatus.SETTLED, plannedAmountCents = 50_000L, effectiveAmountCents = 50_000L, competencyDateMillis = m4, settlementDateMillis = m4, categoryId = "cat_housing", accountId = checking.id, recurrence = RecurrenceFrequency.MONTHLY)
        )

        val indicators = FinancialRulesEngine.computeAdvancedReport(
            accounts = listOf(checking),
            categories = categories,
            transactions = txs,
            filter = AdvancedReportFilter(
                period = FinancialPeriodFilter(PeriodFilterType.MONTHLY, referenceMillis = m4),
                evolutionWindow = EvolutionWindowMonths.MONTHS_6
            ),
            nowMillis = m4
        ).historicalIndicators

        assertEquals(6, indicators.points.size)
        val latest = indicators.points.last()
        assertEquals(50f, latest.savingsRatePercent, 0.1f)
        assertEquals(50f, latest.commitmentRatioPercent, 0.1f)
        assertEquals(50f, latest.recurringShareOfIncomePercent, 0.1f)
        assertEquals(TrendDirection.UP, indicators.savingsTrend)
        assertEquals(TrendDirection.DOWN, indicators.commitmentTrend)
    }
}
