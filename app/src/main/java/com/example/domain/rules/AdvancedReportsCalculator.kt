package com.example.domain.rules

import com.example.data.local.AccountEntity
import com.example.data.local.AuditLogEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedFinancialReport
import com.example.domain.model.AdvancedReportFilter
import com.example.domain.model.AnnualConsolidatedReport
import com.example.domain.model.AnnualMonthBreakdownRow
import com.example.domain.model.BalanceEvolutionReport
import com.example.domain.model.BalanceHistoryPoint
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.DreReport
import com.example.domain.model.EvolutionComparisonReport
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.HistoricalIndicatorPoint
import com.example.domain.model.HistoricalIndicatorsReport
import com.example.domain.model.MonthlyEvolutionPoint
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ProjectedCashFlowBucket
import com.example.domain.model.ProjectedCashFlowReport
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.RecurringExpensesReport
import com.example.domain.model.RecurringMonthlyPoint
import com.example.domain.model.ReimbursementKind
import com.example.domain.model.ReimbursementReportRow
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.ReportRegime
import com.example.domain.model.TopExpenseItem
import com.example.domain.model.TopExpensesReport
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TrendDirection
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.model.VehicleModeBreakdown
import com.example.domain.model.VehiclePerVehicleSummary
import com.example.domain.model.VehicleReconciliationReport
import com.example.domain.model.WeeklyReimbursementCycle
import com.example.domain.model.YearComparisonReport
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.roundToLong

/**
 * Pure analytical calculator invoked exclusively through [FinancialRulesEngine]
 * so all Etapa 3B advanced reports strictly obey Etapa 3A financial integrity rules:
 * - Zero double-counting of transfers, reimbursements, card bill payments, or vehicle events
 * - Strict separation between EFFECTIVE (cash) and PLANNED (budgeted) regimes
 * - Authentic historical balance reconstruction and chronological cash-flow projection
 */
internal object AdvancedReportsCalculator {

    private const val DAY_MILLIS = 24L * 60L * 60L * 1000L

    fun compute(
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        filter: AdvancedReportFilter,
        nowMillis: Long = System.currentTimeMillis(),
        vehicleEvents: List<VehicleEventEntity> = emptyList(),
        reimbursements: List<ReimbursementEntity> = emptyList(),
        weeklyReimbursementCycles: List<WeeklyReimbursementCycle> = emptyList(),
        periods: List<FinancialPeriodEntity> = emptyList(),
        vehicles: List<VehicleEntity> = emptyList(),
        auditLogs: List<AuditLogEntity> = emptyList()
    ): AdvancedFinancialReport {
        val (rangeStart, rangeEnd) = filter.period.resolveRange()
        val categoryMap = categories.associateBy { it.id }
        val accountMap = accounts.associateBy { it.id }

        // Base non-cancelled transactions filtered by optional non-period dimensions
        // (transfers excluded from income/expense analytics; kept for balance/cashflow calculations)
        val activeAll = transactions.filter { it.status != TransactionStatus.CANCELLED }

        val scopedOperational = activeAll.filter { tx ->
            matchesOperationalFilter(tx, filter)
        }

        val periodOperational = scopedOperational.filter { tx ->
            FinancialRulesEngine.effectiveDateMillis(tx) in rangeStart..rangeEnd
        }

        // 1. DRE (strictly separates EFFECTIVE vs PLANNED; excludes TRANSFER; counts reimbursements once)
        val dre = computeDre(periodOperational)

        // 2. Income & Expense by Category (respects active regime EFFECTIVE vs PLANNED)
        val incomeByCategory = computeCategoryBreakdown(
            txs = periodOperational.filter { it.type == TransactionType.INCOME },
            categoryMap = categoryMap,
            regime = filter.regime,
            fallbackColorHex = 0xFF00E676
        )
        val expenseByCategory = computeCategoryBreakdown(
            txs = periodOperational.filter { it.type == TransactionType.EXPENSE },
            categoryMap = categoryMap,
            regime = filter.regime,
            fallbackColorHex = 0xFFFF4557
        )

        // 3. Monthly (6m / 12m) & Annual (YoY) Evolution
        val evolution = computeEvolution(
            scopedOperational = scopedOperational,
            filter = filter,
            nowMillis = nowMillis
        )

        // 4. Historical Balance Evolution (consolidated liquid accounts OR selected account scope)
        val balanceEvolution = computeBalanceEvolution(
            accounts = accounts,
            activeAll = activeAll,
            filter = filter,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd
        )

        // 5. Chronological Projected Cash Flow (30 / 60 / 90 days)
        val projectedCashFlow = computeProjectedCashFlow(
            accounts = accounts,
            activeAll = activeAll,
            filter = filter,
            nowMillis = nowMillis
        )

        // 6. Recurring & Fixed vs Variable Expenses
        val recurringExpenses = computeRecurringExpenses(
            periodOperational = periodOperational,
            scopedOperational = scopedOperational,
            filter = filter
        )

        // 7. Top N Individual Expenses & Transparent Atypical Detection
        val topExpenses = computeTopExpenses(
            periodOperational = periodOperational,
            scopedOperational = scopedOperational,
            categoryMap = categoryMap,
            accountMap = accountMap,
            filter = filter
        )

        // 8. Historical Financial Indicators (Savings, Commitment, Net, Income, Expense, Recurring %)
        val historicalIndicators = computeHistoricalIndicators(
            scopedOperational = scopedOperational,
            filter = filter
        )

        // 9. Vehicle Operational Costs (WORK vs PERSONAL) & Reimbursement Reconciliation
        val vehicleReconciliation = computeVehicleReconciliation(
            allTransactions = transactions,
            activeAll = activeAll,
            vehicleEvents = vehicleEvents,
            reimbursements = reimbursements,
            weeklyReimbursementCycles = weeklyReimbursementCycles,
            vehicles = vehicles,
            auditLogs = auditLogs,
            filter = filter,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd
        )

        // 10. Consolidated Annual Report (fixed Jan–Dec 12 months) & Flexible Year Comparison
        val annualConsolidated = computeAnnualConsolidated(
            scopedOperational = scopedOperational,
            periods = periods,
            targetYear = yearOf(filter.period.referenceMillis),
            regime = filter.regime,
            nowMillis = nowMillis
        )
        val yearComparison = computeYearComparison(
            scopedOperational = scopedOperational,
            periods = periods,
            filter = filter,
            nowMillis = nowMillis
        )

        return AdvancedFinancialReport(
            filter = filter,
            dre = dre,
            incomeByCategory = incomeByCategory,
            expenseByCategory = expenseByCategory,
            evolution = evolution,
            balanceEvolution = balanceEvolution,
            projectedCashFlow = projectedCashFlow,
            recurringExpenses = recurringExpenses,
            topExpenses = topExpenses,
            historicalIndicators = historicalIndicators,
            vehicleReconciliation = vehicleReconciliation,
            annualConsolidated = annualConsolidated,
            yearComparison = yearComparison
        )
    }

    fun getTransactionsForCategory(
        transactions: List<TransactionEntity>,
        categoryId: String,
        type: TransactionType,
        filter: AdvancedReportFilter
    ): List<TransactionEntity> {
        val (rangeStart, rangeEnd) = filter.period.resolveRange()
        return transactions
            .filter { it.status != TransactionStatus.CANCELLED }
            .filter { it.type == type && it.categoryId == categoryId }
            .filter { matchesOperationalFilter(it, filter.copy(categoryId = categoryId)) }
            .filter { amountForRegime(it, filter.regime) > 0L }
            .filter { FinancialRulesEngine.effectiveDateMillis(it) in rangeStart..rangeEnd }
            .sortedByDescending { FinancialRulesEngine.effectiveDateMillis(it) }
    }

    /**
     * Single source of truth for exporting period-scoped transactions (CSV/PDF).
     * Strictly applies Etapa 3A/3B non-cancelled, date-range, operational filters, and regime filtering.
     */
    fun getTransactionsForExport(
        transactions: List<TransactionEntity>,
        filter: AdvancedReportFilter,
        typeFilter: TransactionType? = null,
        includeTransfers: Boolean = false
    ): List<TransactionEntity> {
        val (rangeStart, rangeEnd) = filter.period.resolveRange()
        return transactions
            .filter { it.status != TransactionStatus.CANCELLED }
            .filter { tx ->
                when {
                    typeFilter != null -> tx.type == typeFilter
                    includeTransfers -> true
                    else -> tx.type != TransactionType.TRANSFER
                }
            }
            .filter { matchesOperationalFilter(it, filter) }
            .filter { amountForRegime(it, filter.regime) > 0L }
            .filter { FinancialRulesEngine.effectiveDateMillis(it) in rangeStart..rangeEnd }
            .sortedByDescending { FinancialRulesEngine.effectiveDateMillis(it) }
    }

    private fun matchesOperationalFilter(tx: TransactionEntity, filter: AdvancedReportFilter): Boolean {
        if (filter.accountId != null && tx.accountId != filter.accountId && tx.destinationAccountId != filter.accountId) {
            return false
        }
        if (filter.categoryId != null && tx.categoryId != filter.categoryId) {
            return false
        }
        if (filter.status != null && tx.status != filter.status) {
            return false
        }
        if (filter.source != null && tx.externalSource != filter.source) {
            return false
        }
        return true
    }

    private fun amountForRegime(tx: TransactionEntity, regime: ReportRegime): Long = when (regime) {
        ReportRegime.EFFECTIVE -> tx.effectiveAmountCents
        ReportRegime.PLANNED -> tx.plannedAmountCents
    }

    private fun computeDre(periodOperational: List<TransactionEntity>): DreReport {
        val incomes = periodOperational.filter { it.type == TransactionType.INCOME }
        val expenses = periodOperational.filter { it.type == TransactionType.EXPENSE }

        val regularIncomes = incomes.filter { it.reimbursementId.isNullOrBlank() }
        val reimbIncomes = incomes.filter { !it.reimbursementId.isNullOrBlank() }

        val effectiveReimb = reimbIncomes.sumOf { it.effectiveAmountCents }
        val effectiveIncome = regularIncomes.sumOf { it.effectiveAmountCents } + effectiveReimb
        val effectiveExpense = expenses.sumOf { it.effectiveAmountCents }
        val effectiveNet = effectiveIncome - effectiveExpense

        val plannedIncome = incomes.sumOf { it.plannedAmountCents }
        val plannedExpense = expenses.sumOf { it.plannedAmountCents }
        val plannedNet = plannedIncome - plannedExpense

        val netVariance = effectiveNet - plannedNet
        val netVariancePct = if (plannedNet != 0L) {
            (netVariance.toFloat() / abs(plannedNet).toFloat()) * 100f
        } else {
            null
        }

        return DreReport(
            effectiveIncomeCents = effectiveIncome,
            effectiveExpenseCents = effectiveExpense,
            effectiveNetCents = effectiveNet,
            plannedIncomeCents = plannedIncome,
            plannedExpenseCents = plannedExpense,
            plannedNetCents = plannedNet,
            netVarianceCents = netVariance,
            netVariancePercent = netVariancePct,
            effectiveReimbursementsCents = effectiveReimb
        )
    }

    private fun computeCategoryBreakdown(
        txs: List<TransactionEntity>,
        categoryMap: Map<String, CategoryEntity>,
        regime: ReportRegime,
        fallbackColorHex: Long
    ): List<CategoryBreakdownItem> {
        val grouped = txs.groupBy { it.categoryId }
        val totals = grouped
            .mapValues { (_, list) -> list.sumOf { amountForRegime(it, regime) } }
            .filterValues { it > 0L }

        val grandTotal = totals.values.sum().coerceAtLeast(1L)
        return totals.entries
            .sortedByDescending { it.value }
            .map { (catId, amount) ->
                val cat = categoryMap[catId]
                val list = grouped[catId].orEmpty()
                val activeCount = list.count { amountForRegime(it, regime) > 0L }
                CategoryBreakdownItem(
                    categoryId = catId,
                    categoryName = cat?.name ?: "Outros",
                    amountCents = amount,
                    sharePercent = (amount.toFloat() / grandTotal.toFloat()) * 100f,
                    colorHex = cat?.colorHex ?: fallbackColorHex,
                    transactionCount = activeCount,
                    effectiveAmountCents = list.sumOf { it.effectiveAmountCents },
                    plannedAmountCents = list.sumOf { it.plannedAmountCents }
                )
            }
    }

    private fun computeEvolution(
        scopedOperational: List<TransactionEntity>,
        filter: AdvancedReportFilter,
        nowMillis: Long
    ): EvolutionComparisonReport {
        val monthsCount = filter.evolutionWindow.months
        val refCal = Calendar.getInstance().apply {
            timeInMillis = filter.period.referenceMillis
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val monthKeys = ((monthsCount - 1) downTo 0).map { offset ->
            val c = (refCal.clone() as Calendar).apply { add(Calendar.MONTH, -offset) }
            CurrencyFormatter.formatMonthKey(c.timeInMillis)
        }

        val grouped = scopedOperational.groupBy {
            CurrencyFormatter.formatMonthKey(FinancialRulesEngine.effectiveDateMillis(it))
        }

        val points = monthKeys.map { key ->
            val txs = grouped[key].orEmpty()
            val incomes = txs.filter { it.type == TransactionType.INCOME }
            val expenses = txs.filter { it.type == TransactionType.EXPENSE }
            val incEff = incomes.sumOf { it.effectiveAmountCents }
            val expEff = expenses.sumOf { it.effectiveAmountCents }
            val incPlan = incomes.sumOf { it.plannedAmountCents }
            val expPlan = expenses.sumOf { it.plannedAmountCents }
            MonthlyEvolutionPoint(
                monthKey = key,
                monthLabel = CurrencyFormatter.formatMonthLabel(key),
                incomeCents = incEff,
                expenseCents = expEff,
                netCents = incEff - expEff,
                plannedIncomeCents = incPlan,
                plannedExpenseCents = expPlan
            )
        }

        fun ptIncome(p: MonthlyEvolutionPoint) = if (filter.regime == ReportRegime.EFFECTIVE) p.incomeCents else p.plannedIncomeCents
        fun ptExpense(p: MonthlyEvolutionPoint) = if (filter.regime == ReportRegime.EFFECTIVE) p.expenseCents else p.plannedExpenseCents
        fun ptNet(p: MonthlyEvolutionPoint) = ptIncome(p) - ptExpense(p)

        // MoM comparison (last month vs previous month)
        val last = points.lastOrNull()
        val prev = if (points.size >= 2) points[points.size - 2] else null
        val momInc = if (last != null && prev != null) percentDelta(ptIncome(last), ptIncome(prev)) else null
        val momExp = if (last != null && prev != null) percentDelta(ptExpense(last), ptExpense(prev)) else null
        val momNet = if (last != null && prev != null) percentDelta(ptNet(last), ptNet(prev)) else null

        // Averages across active months with data (DIV-12: consistent rounding & avgNet == avgInc - avgExp)
        val activeMonthCount = points.count { ptIncome(it) > 0L || ptExpense(it) > 0L }
        val avgInc = roundedAverageCents(points.sumOf { ptIncome(it) }, activeMonthCount)
        val avgExp = roundedAverageCents(points.sumOf { ptExpense(it) }, activeMonthCount)
        val avgNet = avgInc - avgExp

        // Annual YoY comparison (current calendar year vs previous calendar year)
        // DIV-04: when currentYear == nowYear, enforce equivalent YTD cutoff on both years
        val currentYear = refCal.get(Calendar.YEAR)
        val previousYear = currentYear - 1
        val refMonth = refCal.get(Calendar.MONTH) + 1
        val nowYear = yearOf(nowMillis)
        val nowMonth = monthOneBasedOf(nowMillis)

        val yoyCutoffMonth: Int? = if (currentYear == nowYear) {
            val targetCutoff = when {
                filter.period.type == com.example.domain.model.PeriodFilterType.ANNUAL -> nowMonth
                filter.regime == ReportRegime.EFFECTIVE -> minOf(refMonth, nowMonth)
                else -> refMonth
            }.coerceIn(1, 12)
            if (targetCutoff < 12) targetCutoff else null
        } else {
            null
        }
        val yoyIsYtd = yoyCutoffMonth != null
        val yoyRangeShort = yoyCutoffMonth?.let { "Jan–${FinancialRulesEngine.monthShortNamePt(it)}" }
        val yoyPeriodScopeLabel = if (yoyRangeShort != null) "YTD $yoyRangeShort" else "Jan–Dez"

        val currentYearTxs = scopedOperational.filter { tx ->
            val effDate = FinancialRulesEngine.effectiveDateMillis(tx)
            yearOf(effDate) == currentYear &&
                (yoyCutoffMonth == null || monthOneBasedOf(effDate) <= yoyCutoffMonth)
        }
        val previousYearTxs = scopedOperational.filter { tx ->
            val effDate = FinancialRulesEngine.effectiveDateMillis(tx)
            yearOf(effDate) == previousYear &&
                (yoyCutoffMonth == null || monthOneBasedOf(effDate) <= yoyCutoffMonth)
        }

        val curYrInc = currentYearTxs.filter { it.type == TransactionType.INCOME }.sumOf { amountForRegime(it, filter.regime) }
        val curYrExp = currentYearTxs.filter { it.type == TransactionType.EXPENSE }.sumOf { amountForRegime(it, filter.regime) }
        val prevYrInc = previousYearTxs.filter { it.type == TransactionType.INCOME }.sumOf { amountForRegime(it, filter.regime) }
        val prevYrExp = previousYearTxs.filter { it.type == TransactionType.EXPENSE }.sumOf { amountForRegime(it, filter.regime) }
        val hasYoY = (prevYrInc > 0L || prevYrExp > 0L) && (curYrInc > 0L || curYrExp > 0L)

        val currentYearLabel = if (yoyRangeShort != null) "$currentYear ($yoyRangeShort)" else currentYear.toString()
        val previousYearLabel = if (yoyRangeShort != null) "$previousYear ($yoyRangeShort)" else previousYear.toString()

        return EvolutionComparisonReport(
            window = filter.evolutionWindow,
            points = points,
            momIncomeDeltaPercent = momInc,
            momExpenseDeltaPercent = momExp,
            momNetDeltaPercent = momNet,
            hasYoYData = hasYoY,
            yoyNotice = if (hasYoY) {
                null
            } else if (yoyRangeShort != null) {
                "Sem histórico suficiente em $previousYear ($yoyRangeShort) para comparação anual (YoY)."
            } else {
                "Sem histórico suficiente em $previousYear para comparação anual (YoY)."
            },
            yoyCurrentYearLabel = currentYearLabel,
            yoyPreviousYearLabel = previousYearLabel,
            yoyCurrentIncomeCents = curYrInc,
            yoyPreviousIncomeCents = prevYrInc,
            yoyCurrentExpenseCents = curYrExp,
            yoyPreviousExpenseCents = prevYrExp,
            yoyIncomeDeltaPercent = if (hasYoY) percentDelta(curYrInc, prevYrInc) else null,
            yoyExpenseDeltaPercent = if (hasYoY) percentDelta(curYrExp, prevYrExp) else null,
            averageMonthlyIncomeCents = avgInc,
            averageMonthlyExpenseCents = avgExp,
            averageMonthlyNetCents = avgNet,
            incomeTrend = detectTrend(points.map { ptIncome(it).toDouble() }),
            expenseTrend = detectTrend(points.map { ptExpense(it).toDouble() }),
            netTrend = detectTrend(points.map { ptNet(it).toDouble() }),
            yoyIsYtd = yoyIsYtd,
            yoyCutoffMonth = yoyCutoffMonth,
            yoyPeriodScopeLabel = yoyPeriodScopeLabel
        )
    }

    private fun computeBalanceEvolution(
        accounts: List<AccountEntity>,
        activeAll: List<TransactionEntity>,
        filter: AdvancedReportFilter,
        rangeStart: Long,
        rangeEnd: Long
    ): BalanceEvolutionReport {
        val selectedAccount = filter.accountId?.let { id -> accounts.firstOrNull { it.id == id } }
        val isCreditCardScope = selectedAccount?.type == AccountType.CREDIT_CARD

        val liquidAccountIds = accounts
            .filter { it.type != AccountType.CREDIT_CARD }
            .map { it.id }
            .toSet()

        val scopeLabel = when {
            selectedAccount != null && isCreditCardScope -> "${selectedAccount.name} (Fatura Cartão)"
            selectedAccount != null -> selectedAccount.name
            else -> "Consolidado (Contas Líquidas)"
        }

        val initialBalance = when {
            selectedAccount != null && isCreditCardScope -> 0L
            selectedAccount != null -> selectedAccount.initialBalanceCents
            else -> accounts.filter { it.type != AccountType.CREDIT_CARD }.sumOf { it.initialBalanceCents }
        }

        // Balance delta function respecting scope strictly:
        // - Consolidated: internal transfers between liquid accounts ALWAYS net to 0
        // - Single liquid account: includes inflows/outflows and transfers to/from this account
        // - Single credit card: invoice balance = charges - bill payments - refunds
        fun signedDelta(tx: TransactionEntity): Long {
            val settled = tx.effectiveAmountCents
            if (settled <= 0L) return 0L
            if (filter.status != null && tx.status != filter.status) return 0L
            if (filter.source != null && tx.externalSource != filter.source) return 0L
            if (filter.categoryId != null && tx.type != TransactionType.TRANSFER && tx.categoryId != filter.categoryId) return 0L

            return when {
                selectedAccount != null && isCreditCardScope -> when {
                    tx.type == TransactionType.EXPENSE && tx.accountId == selectedAccount.id -> settled
                    tx.type == TransactionType.TRANSFER && tx.destinationAccountId == selectedAccount.id -> -settled
                    tx.type == TransactionType.INCOME && tx.accountId == selectedAccount.id -> -settled
                    else -> 0L
                }
                selectedAccount != null -> when (tx.type) {
                    TransactionType.INCOME -> if (tx.accountId == selectedAccount.id) settled else 0L
                    TransactionType.EXPENSE -> if (tx.accountId == selectedAccount.id) -settled else 0L
                    TransactionType.TRANSFER -> {
                        val outD = if (tx.accountId == selectedAccount.id) -settled else 0L
                        val inD = if (tx.destinationAccountId == selectedAccount.id) settled else 0L
                        outD + inD
                    }
                }
                else -> when (tx.type) {
                    TransactionType.INCOME -> if (tx.accountId in liquidAccountIds) settled else 0L
                    TransactionType.EXPENSE -> if (tx.accountId in liquidAccountIds) -settled else 0L
                    TransactionType.TRANSFER -> {
                        val outD = if (tx.accountId in liquidAccountIds) -settled else 0L
                        val inD = if (tx.destinationAccountId in liquidAccountIds) settled else 0L
                        outD + inD
                    }
                }
            }
        }

        var beforeDelta = 0L
        var periodInflows = 0L
        var periodOutflows = 0L
        val periodEvents = mutableListOf<Pair<Long, Long>>() // (dateMillis, delta)

        for (tx in activeAll) {
            val delta = signedDelta(tx)
            if (delta == 0L) continue
            val d = FinancialRulesEngine.effectiveDateMillis(tx)
            when {
                d < rangeStart -> beforeDelta += delta
                d in rangeStart..rangeEnd -> {
                    periodEvents.add(d to delta)
                    if (delta > 0L) periodInflows += delta else periodOutflows += -delta
                }
            }
        }

        val opening = if (isCreditCardScope) (initialBalance + beforeDelta).coerceAtLeast(0L) else initialBalance + beforeDelta
        val closing = if (isCreditCardScope) (opening + periodInflows - periodOutflows).coerceAtLeast(0L) else opening + periodInflows - periodOutflows
        val variation = closing - opening
        val variationPct = if (opening != 0L) (variation.toFloat() / abs(opening).toFloat()) * 100f else null

        // Build chronological points (grouped by day for <= 62 days, or by month for wider spans)
        val spanDays = ((rangeEnd - rangeStart) / DAY_MILLIS).coerceAtLeast(1L)
        val useMonthlyBuckets = spanDays > 62L

        val points = mutableListOf<BalanceHistoryPoint>()
        points.add(
            BalanceHistoryPoint(
                dateMillis = rangeStart,
                label = if (useMonthlyBuckets) CurrencyFormatter.formatMonthLabel(CurrencyFormatter.formatMonthKey(rangeStart)) else CurrencyFormatter.formatDayMonth(rangeStart),
                balanceCents = opening,
                inflowsCents = 0L,
                outflowsCents = 0L
            )
        )

        var running = opening
        val groupedEvents = if (useMonthlyBuckets) {
            periodEvents.groupBy { CurrencyFormatter.formatMonthKey(it.first) }.toSortedMap()
        } else {
            periodEvents.groupBy { CurrencyFormatter.formatShortDate(it.first) }
                .entries
                .sortedBy { it.value.minOf { pair -> pair.first } }
                .associate { it.key to it.value }
        }

        groupedEvents.forEach { (key, list) ->
            val inc = list.filter { it.second > 0L }.sumOf { it.second }
            val out = list.filter { it.second < 0L }.sumOf { -it.second }
            running = if (isCreditCardScope) (running + inc - out).coerceAtLeast(0L) else running + inc - out
            val reprDate = list.maxOf { it.first }
            val label = if (useMonthlyBuckets) CurrencyFormatter.formatMonthLabel(key) else CurrencyFormatter.formatDayMonth(reprDate)
            points.add(
                BalanceHistoryPoint(
                    dateMillis = reprDate,
                    label = label,
                    balanceCents = running,
                    inflowsCents = inc,
                    outflowsCents = out
                )
            )
        }

        if (points.size == 1) {
            points.add(
                BalanceHistoryPoint(
                    dateMillis = rangeEnd,
                    label = if (useMonthlyBuckets) CurrencyFormatter.formatMonthLabel(CurrencyFormatter.formatMonthKey(rangeEnd)) else CurrencyFormatter.formatDayMonth(rangeEnd),
                    balanceCents = closing,
                    inflowsCents = 0L,
                    outflowsCents = 0L
                )
            )
        }

        return BalanceEvolutionReport(
            scopeLabel = scopeLabel,
            isCreditCardScope = isCreditCardScope,
            openingBalanceCents = opening,
            effectiveInflowsCents = periodInflows,
            effectiveOutflowsCents = periodOutflows,
            closingBalanceCents = closing,
            balanceVariationCents = variation,
            balanceVariationPercent = variationPct,
            points = points
        )
    }

    private fun computeProjectedCashFlow(
        accounts: List<AccountEntity>,
        activeAll: List<TransactionEntity>,
        filter: AdvancedReportFilter,
        nowMillis: Long
    ): ProjectedCashFlowReport {
        val selectedAccount = filter.accountId?.let { id -> accounts.firstOrNull { it.id == id } }
        val liquidAccountIds = if (selectedAccount != null && selectedAccount.type != AccountType.CREDIT_CARD) {
            setOf(selectedAccount.id)
        } else {
            accounts.filter { it.type != AccountType.CREDIT_CARD }.map { it.id }.toSet()
        }
        val scopeLabel = if (selectedAccount != null && selectedAccount.type != AccountType.CREDIT_CARD) {
            selectedAccount.name
        } else {
            "Consolidado (Contas Líquidas)"
        }

        val startOfToday = startOfDayMillis(nowMillis)
        val horizonDays = filter.projectionHorizon.days
        val bucketCount = when (horizonDays) {
            30 -> 4
            60 -> 4
            else -> 6
        }
        val bucketSpanDays = (horizonDays.toDouble() / bucketCount.toDouble()).roundToLong().coerceAtLeast(1L)

        // Current effective balance on scoped liquid accounts up to end of today
        val initialLiquid = accounts
            .filter { it.id in liquidAccountIds }
            .sumOf { it.initialBalanceCents }
        var effectiveUpToNow = initialLiquid
        for (tx in activeAll) {
            val settled = tx.effectiveAmountCents
            if (settled <= 0L) continue
            val d = FinancialRulesEngine.effectiveDateMillis(tx)
            if (d > startOfToday + DAY_MILLIS - 1L) continue
            effectiveUpToNow += when (tx.type) {
                TransactionType.INCOME -> if (tx.accountId in liquidAccountIds) settled else 0L
                TransactionType.EXPENSE -> if (tx.accountId in liquidAccountIds) -settled else 0L
                TransactionType.TRANSFER -> {
                    val outD = if (tx.accountId in liquidAccountIds) -settled else 0L
                    val inD = if (tx.destinationAccountId in liquidAccountIds) settled else 0L
                    outD + inD
                }
            }
        }

        val buckets = mutableListOf<ProjectedCashFlowBucket>()
        var runningBalance = effectiveUpToNow
        var totalPlannedIn = 0L
        var totalPlannedOut = 0L
        var lowestBalance = effectiveUpToNow
        var firstNegativeLabel: String? = null

        for (i in 0 until bucketCount) {
            val bStart = startOfToday + (i * bucketSpanDays * DAY_MILLIS)
            val bEnd = if (i == bucketCount - 1) {
                startOfToday + (horizonDays * DAY_MILLIS) - 1L
            } else {
                startOfToday + ((i + 1) * bucketSpanDays * DAY_MILLIS) - 1L
            }

            var effIn = 0L
            var effOut = 0L
            var planIn = 0L
            var planOut = 0L
            var commitmentsCount = 0

            for (tx in activeAll) {
                if (filter.categoryId != null && tx.type != TransactionType.TRANSFER && tx.categoryId != filter.categoryId) continue
                if (filter.source != null && tx.externalSource != filter.source) continue
                if (tx.accountId !in liquidAccountIds && tx.destinationAccountId !in liquidAccountIds) continue

                val dueOrRefDate = tx.dueDateMillis ?: tx.competencyDateMillis
                val isOpen = tx.status == TransactionStatus.PLANNED ||
                    tx.status == TransactionStatus.DUE ||
                    tx.status == TransactionStatus.PARTIALLY_SETTLED

                // Include overdue unpaid items in the very first projection bucket so liquidity risk is never hidden
                val inBucketForPlanned = (dueOrRefDate in bStart..bEnd) || (i == 0 && dueOrRefDate < bStart)
                if (isOpen && inBucketForPlanned && tx.accountId in liquidAccountIds) {
                    val remaining = (tx.plannedAmountCents - tx.effectiveAmountCents).coerceAtLeast(0L)
                    if (remaining > 0L) {
                        when (tx.type) {
                            TransactionType.INCOME -> planIn += remaining
                            TransactionType.EXPENSE -> {
                                planOut += remaining
                                commitmentsCount++
                            }
                            TransactionType.TRANSFER -> Unit
                        }
                    }
                }

                // Track any future-dated already-effective entries inside the horizon window without double counting
                if (tx.effectiveAmountCents > 0L) {
                    val effDate = FinancialRulesEngine.effectiveDateMillis(tx)
                    if (effDate > startOfToday + DAY_MILLIS - 1L && effDate in bStart..bEnd) {
                        val delta = when (tx.type) {
                            TransactionType.INCOME -> if (tx.accountId in liquidAccountIds) tx.effectiveAmountCents else 0L
                            TransactionType.EXPENSE -> if (tx.accountId in liquidAccountIds) -tx.effectiveAmountCents else 0L
                            TransactionType.TRANSFER -> {
                                (if (tx.accountId in liquidAccountIds) -tx.effectiveAmountCents else 0L) +
                                    (if (tx.destinationAccountId in liquidAccountIds) tx.effectiveAmountCents else 0L)
                            }
                        }
                        if (delta > 0L) effIn += delta else if (delta < 0L) effOut += -delta
                    }
                }
            }

            val opening = runningBalance
            val closing = opening + effIn - effOut + planIn - planOut
            val isNeg = closing < 0L
            val label = "${CurrencyFormatter.formatDayMonth(bStart)}–${CurrencyFormatter.formatDayMonth(bEnd)}"
            if (isNeg && firstNegativeLabel == null) {
                firstNegativeLabel = label
            }
            if (closing < lowestBalance) lowestBalance = closing
            totalPlannedIn += planIn
            totalPlannedOut += planOut
            runningBalance = closing

            buckets.add(
                ProjectedCashFlowBucket(
                    startMillis = bStart,
                    endMillis = bEnd,
                    label = label,
                    effectiveInflowsCents = effIn,
                    effectiveOutflowsCents = effOut,
                    plannedInflowsCents = planIn,
                    plannedOutflowsCents = planOut,
                    openingBalanceCents = opening,
                    projectedClosingBalanceCents = closing,
                    isNegativeAlert = isNeg,
                    pendingCommitmentsCount = commitmentsCount
                )
            )
        }

        return ProjectedCashFlowReport(
            horizon = filter.projectionHorizon,
            scopeLabel = scopeLabel,
            currentEffectiveBalanceCents = effectiveUpToNow,
            totalPlannedInflowsCents = totalPlannedIn,
            totalPlannedOutflowsCents = totalPlannedOut,
            finalProjectedBalanceCents = runningBalance,
            lowestProjectedBalanceCents = lowestBalance,
            hasNegativeProjectionAlert = firstNegativeLabel != null,
            firstNegativePeriodLabel = firstNegativeLabel,
            buckets = buckets
        )
    }

    private fun computeRecurringExpenses(
        periodOperational: List<TransactionEntity>,
        scopedOperational: List<TransactionEntity>,
        filter: AdvancedReportFilter
    ): RecurringExpensesReport {
        val periodExpenses = periodOperational.filter { it.type == TransactionType.EXPENSE }
        val periodIncomes = periodOperational.filter { it.type == TransactionType.INCOME }

        val recurringTx = periodExpenses
            .filter { it.recurrence != RecurrenceFrequency.NONE && amountForRegime(it, filter.regime) > 0L }
            .sortedByDescending { amountForRegime(it, filter.regime) }
        val variableTx = periodExpenses
            .filter { it.recurrence == RecurrenceFrequency.NONE && amountForRegime(it, filter.regime) > 0L }

        val recurringTotal = recurringTx.sumOf { amountForRegime(it, filter.regime) }
        val variableTotal = variableTx.sumOf { amountForRegime(it, filter.regime) }
        val totalExpenses = recurringTotal + variableTotal
        val periodIncome = periodIncomes.sumOf { amountForRegime(it, filter.regime) }

        // Normalize identified recurring commitments to monthly equivalent (never inventing recurrence!)
        val monthlyCommittedEstimate = recurringTx.sumOf { tx ->
            val amt = amountForRegime(tx, filter.regime)
            when (tx.recurrence) {
                RecurrenceFrequency.WEEKLY -> (amt * 4.333).roundToLong()
                RecurrenceFrequency.MONTHLY -> amt
                RecurrenceFrequency.ANNUAL -> amt / 12L
                RecurrenceFrequency.NONE -> 0L
            }
        }

        val fixedShareOfIncome = if (periodIncome > 0L) {
            ((recurringTotal.toDouble() / periodIncome.toDouble()) * 100.0).toFloat()
                .takeIf { it.isFinite() }?.coerceAtLeast(0f) ?: 0f
        } else 0f
        val fixedShareOfExpenses = if (totalExpenses > 0L) {
            ((recurringTotal.toDouble() / totalExpenses.toDouble()) * 100.0).toFloat()
                .takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: 0f
        } else 0f
        val variableShareOfExpenses = if (totalExpenses > 0L) {
            ((variableTotal.toDouble() / totalExpenses.toDouble()) * 100.0).toFloat()
                .takeIf { it.isFinite() }?.coerceIn(0f, 100f) ?: 0f
        } else 0f

        // Evolution of recurring commitments across the selected evolution window
        val monthsCount = filter.evolutionWindow.months
        val refCal = Calendar.getInstance().apply {
            timeInMillis = filter.period.referenceMillis
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val monthKeys = ((monthsCount - 1) downTo 0).map { offset ->
            val c = (refCal.clone() as Calendar).apply { add(Calendar.MONTH, -offset) }
            CurrencyFormatter.formatMonthKey(c.timeInMillis)
        }
        val grouped = scopedOperational.groupBy {
            CurrencyFormatter.formatMonthKey(FinancialRulesEngine.effectiveDateMillis(it))
        }
        val evolution = monthKeys.map { key ->
            val txs = grouped[key].orEmpty()
            val inc = txs.filter { it.type == TransactionType.INCOME }.sumOf { amountForRegime(it, filter.regime) }
            val exps = txs.filter { it.type == TransactionType.EXPENSE }
            val rec = exps.filter { it.recurrence != RecurrenceFrequency.NONE }.sumOf { amountForRegime(it, filter.regime) }
            val varb = exps.filter { it.recurrence == RecurrenceFrequency.NONE }.sumOf { amountForRegime(it, filter.regime) }
            val share = if (inc > 0L) (rec.toFloat() / inc.toFloat()) * 100f else 0f
            RecurringMonthlyPoint(
                monthKey = key,
                monthLabel = CurrencyFormatter.formatMonthLabel(key),
                recurringCents = rec,
                variableCents = varb,
                shareOfIncomePercent = share
            )
        }

        return RecurringExpensesReport(
            recurringTotalCents = recurringTotal,
            fixedTotalCents = recurringTotal,
            variableTotalCents = variableTotal,
            recurringCount = recurringTx.size,
            variableCount = variableTx.size,
            monthlyCommittedEstimateCents = monthlyCommittedEstimate,
            fixedShareOfIncomePercent = fixedShareOfIncome,
            fixedShareOfExpensesPercent = fixedShareOfExpenses,
            variableShareOfExpensesPercent = variableShareOfExpenses,
            recurringTransactions = recurringTx,
            evolution = evolution
        )
    }

    private fun computeTopExpenses(
        periodOperational: List<TransactionEntity>,
        scopedOperational: List<TransactionEntity>,
        categoryMap: Map<String, CategoryEntity>,
        accountMap: Map<String, AccountEntity>,
        filter: AdvancedReportFilter
    ): TopExpensesReport {
        val periodExpenses = periodOperational
            .filter { it.type == TransactionType.EXPENSE && amountForRegime(it, filter.regime) > 0L }
        val totalPeriodExpenses = periodExpenses.sumOf { amountForRegime(it, filter.regime) }.coerceAtLeast(1L)

        // Historical reference stats for transparent atypical detection (never flags as irregular)
        val historicalExpenses = scopedOperational
            .filter { it.type == TransactionType.EXPENSE && amountForRegime(it, filter.regime) > 0L }
        val historicalByCategory = historicalExpenses.groupBy { it.categoryId }
        val overallMean = if (historicalExpenses.size >= 4) {
            historicalExpenses.map { amountForRegime(it, filter.regime).toDouble() }.average()
        } else null

        val ranked = periodExpenses
            .sortedByDescending { amountForRegime(it, filter.regime) }
            .take(filter.topLimit.count)
            .map { tx ->
                val amt = amountForRegime(tx, filter.regime)
                val cat = categoryMap[tx.categoryId]
                val acc = accountMap[tx.accountId]

                val catHistory = historicalByCategory[tx.categoryId].orEmpty()
                val catMean = if (catHistory.size >= 3) {
                    catHistory.map { amountForRegime(it, filter.regime).toDouble() }.average()
                } else null

                val (isAtypical, reason) = when {
                    catMean != null && amt.toDouble() >= catMean * 1.8 -> {
                        true to "Acima de 1,8x a média histórica de ${cat?.name ?: "categoria"} (${CurrencyFormatter.formatCents(catMean.roundToLong())})"
                    }
                    overallMean != null && amt.toDouble() >= overallMean * 2.0 -> {
                        true to "Acima de 2,0x a média geral de despesas (${CurrencyFormatter.formatCents(overallMean.roundToLong())})"
                    }
                    else -> false to null
                }

                TopExpenseItem(
                    transaction = tx,
                    categoryName = cat?.name ?: "Outros",
                    categoryColorHex = cat?.colorHex ?: 0xFFFF4557,
                    accountName = acc?.name ?: "Conta",
                    effectiveDateMillis = FinancialRulesEngine.effectiveDateMillis(tx),
                    displayAmountCents = amt,
                    shareOfTotalExpensesPercent = (amt.toFloat() / totalPeriodExpenses.toFloat()) * 100f,
                    isAtypical = isAtypical,
                    atypicalReason = reason
                )
            }

        return TopExpensesReport(
            limit = filter.topLimit,
            items = ranked,
            totalPeriodExpensesCents = periodExpenses.sumOf { amountForRegime(it, filter.regime) },
            atypicalCount = ranked.count { it.isAtypical }
        )
    }

    private fun computeHistoricalIndicators(
        scopedOperational: List<TransactionEntity>,
        filter: AdvancedReportFilter
    ): HistoricalIndicatorsReport {
        val monthsCount = filter.evolutionWindow.months
        val refCal = Calendar.getInstance().apply {
            timeInMillis = filter.period.referenceMillis
            set(Calendar.DAY_OF_MONTH, 1)
        }
        val monthKeys = ((monthsCount - 1) downTo 0).map { offset ->
            val c = (refCal.clone() as Calendar).apply { add(Calendar.MONTH, -offset) }
            CurrencyFormatter.formatMonthKey(c.timeInMillis)
        }
        val grouped = scopedOperational.groupBy {
            CurrencyFormatter.formatMonthKey(FinancialRulesEngine.effectiveDateMillis(it))
        }

        val points = monthKeys.map { key ->
            val txs = grouped[key].orEmpty()
            val incomes = txs.filter { it.type == TransactionType.INCOME }
            val expenses = txs.filter { it.type == TransactionType.EXPENSE }

            val inc = incomes.sumOf { amountForRegime(it, filter.regime) }
            val exp = expenses.sumOf { amountForRegime(it, filter.regime) }
            val recExp = expenses.filter { it.recurrence != RecurrenceFrequency.NONE }
                .sumOf { amountForRegime(it, filter.regime) }
            val net = inc - exp

            val savingsRate = if (inc > 0L) (net.toFloat() / inc.toFloat()) * 100f else 0f
            val commitment = if (inc > 0L) (exp.toFloat() / inc.toFloat()) * 100f else 0f
            val recurringShare = if (inc > 0L) (recExp.toFloat() / inc.toFloat()) * 100f else 0f

            HistoricalIndicatorPoint(
                monthKey = key,
                monthLabel = CurrencyFormatter.formatMonthLabel(key),
                incomeCents = inc,
                expenseCents = exp,
                netCents = net,
                savingsRatePercent = savingsRate,
                commitmentRatioPercent = commitment,
                recurringShareOfIncomePercent = recurringShare
            )
        }

        val activePoints = points.filter { it.incomeCents > 0L || it.expenseCents > 0L }
        return HistoricalIndicatorsReport(
            points = points,
            savingsTrend = detectTrend(activePoints.map { it.savingsRatePercent.toDouble() }),
            commitmentTrend = detectTrend(activePoints.map { it.commitmentRatioPercent.toDouble() }),
            incomeTrend = detectTrend(activePoints.map { it.incomeCents.toDouble() }),
            expenseTrend = detectTrend(activePoints.map { it.expenseCents.toDouble() }),
            netTrend = detectTrend(activePoints.map { it.netCents.toDouble() }),
            recurringTrend = detectTrend(activePoints.map { it.recurringShareOfIncomePercent.toDouble() })
        )
    }

    private fun percentDelta(current: Long, previous: Long): Float? =
        FinancialRulesEngine.percentDeltaOrNull(current, previous)

    private fun detectTrend(values: List<Double>): TrendDirection {
        val nonZero = values.filter { it != 0.0 }
        if (nonZero.size < 2) return TrendDirection.INSUFFICIENT_DATA
        val mid = values.size / 2
        val firstHalfAvg = values.take(mid.coerceAtLeast(1)).average()
        val secondHalfAvg = values.drop(mid.coerceAtLeast(1)).average()
        val baseline = abs(firstHalfAvg).coerceAtLeast(1.0)
        val relativeChange = (secondHalfAvg - firstHalfAvg) / baseline
        return when {
            relativeChange > 0.05 -> TrendDirection.UP
            relativeChange < -0.05 -> TrendDirection.DOWN
            else -> TrendDirection.STABLE
        }
    }

    private fun yearOf(millis: Long): Int =
        Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.YEAR)

    private fun monthOneBasedOf(millis: Long): Int =
        Calendar.getInstance().apply { timeInMillis = millis }.get(Calendar.MONTH) + 1

    private fun buildYearMonthsRows(
        year: Int,
        scopedOperational: List<TransactionEntity>,
        periodsByKey: Map<String, FinancialPeriodEntity>
    ): List<AnnualMonthBreakdownRow> {
        val groupedByKey = scopedOperational
            .filter { yearOf(FinancialRulesEngine.effectiveDateMillis(it)) == year }
            .groupBy { CurrencyFormatter.formatMonthKey(FinancialRulesEngine.effectiveDateMillis(it)) }

        return (1..12).map { monthNum ->
            val key = FinancialRulesEngine.formatPeriodKey(year, monthNum)
            val txs = groupedByKey[key].orEmpty()
            val incomes = txs.filter { it.type == TransactionType.INCOME }
            val expenses = txs.filter { it.type == TransactionType.EXPENSE }

            val effInc = incomes.sumOf { it.effectiveAmountCents }
            val effExp = expenses.sumOf { it.effectiveAmountCents }
            val planInc = incomes.sumOf { it.plannedAmountCents }
            val planExp = expenses.sumOf { it.plannedAmountCents }
            val hasActivity = txs.isNotEmpty() && (effInc > 0L || effExp > 0L || planInc > 0L || planExp > 0L)

            AnnualMonthBreakdownRow(
                year = year,
                monthOneBased = monthNum,
                monthKey = key,
                monthLabel = CurrencyFormatter.formatMonthLabel(key),
                effectiveIncomeCents = effInc,
                effectiveExpenseCents = effExp,
                effectiveNetCents = effInc - effExp,
                plannedIncomeCents = planInc,
                plannedExpenseCents = planExp,
                plannedNetCents = planInc - planExp,
                periodStatus = periodsByKey[key]?.status ?: PeriodStatus.OPEN,
                hasActivity = hasActivity
            )
        }
    }

    private fun computeAnnualConsolidated(
        scopedOperational: List<TransactionEntity>,
        periods: List<FinancialPeriodEntity>,
        targetYear: Int,
        regime: ReportRegime,
        nowMillis: Long
    ): AnnualConsolidatedReport {
        val periodsByKey = periods.associateBy { it.periodKey }
        val months = buildYearMonthsRows(targetYear, scopedOperational, periodsByKey)

        val nowYear = yearOf(nowMillis)
        val nowMonth = monthOneBasedOf(nowMillis)
        val isPartialCurrentYear = targetYear == nowYear
        val elapsedMonthsCount = when {
            targetYear < nowYear -> 12
            targetYear == nowYear -> nowMonth.coerceIn(1, 12)
            else -> 0
        }

        val totalEffInc = months.sumOf { it.effectiveIncomeCents }
        val totalEffExp = months.sumOf { it.effectiveExpenseCents }
        val totalEffNet = totalEffInc - totalEffExp

        val totalPlanInc = months.sumOf { it.plannedIncomeCents }
        val totalPlanExp = months.sumOf { it.plannedExpenseCents }
        val totalPlanNet = totalPlanInc - totalPlanExp

        // Effective averages & best/worst (DIV-12: consistent rounding & avgNet == avgInc - avgExp)
        val activeMonths = months.filter { it.effectiveIncomeCents > 0L || it.effectiveExpenseCents > 0L }
        val avgDivisor = activeMonths.size
        val avgEffInc = roundedAverageCents(totalEffInc, avgDivisor)
        val avgEffExp = roundedAverageCents(totalEffExp, avgDivisor)
        val avgEffNet = avgEffInc - avgEffExp

        val bestMonth = activeMonths.maxByOrNull { it.effectiveNetCents }
        val worstMonth = activeMonths.minByOrNull { it.effectiveNetCents }

        val criterion = when {
            avgDivisor == 0 -> "Sem movimentações efetivas registradas em $targetYear."
            isPartialCurrentYear -> "Média mensal efetiva sobre $avgDivisor mês(es) com movimento (ano $targetYear em andamento até ${FinancialRulesEngine.monthShortNamePt(nowMonth)}/$targetYear)."
            else -> "Média mensal efetiva sobre $avgDivisor mês(es) com movimentação em $targetYear (meses zerados não distorcem a média)."
        }

        // Planned averages & best/worst (DIV-02 & DIV-12: strictly separated, consistent rounding)
        val activePlannedMonths = months.filter { it.plannedIncomeCents > 0L || it.plannedExpenseCents > 0L }
        val avgPlanDivisor = activePlannedMonths.size
        val avgPlanInc = roundedAverageCents(totalPlanInc, avgPlanDivisor)
        val avgPlanExp = roundedAverageCents(totalPlanExp, avgPlanDivisor)
        val avgPlanNet = avgPlanInc - avgPlanExp

        val bestPlannedMonth = activePlannedMonths.maxByOrNull { it.plannedNetCents }
        val worstPlannedMonth = activePlannedMonths.minByOrNull { it.plannedNetCents }

        val plannedCriterion = when {
            avgPlanDivisor == 0 -> "Sem movimentações previstas registradas em $targetYear."
            isPartialCurrentYear -> "Média mensal prevista sobre $avgPlanDivisor mês(es) com movimento (ano $targetYear em andamento até ${FinancialRulesEngine.monthShortNamePt(nowMonth)}/$targetYear)."
            else -> "Média mensal prevista sobre $avgPlanDivisor mês(es) com movimentação em $targetYear (meses zerados não distorcem a média)."
        }

        return AnnualConsolidatedReport(
            year = targetYear,
            months = months,
            totalEffectiveIncomeCents = totalEffInc,
            totalEffectiveExpenseCents = totalEffExp,
            totalEffectiveNetCents = totalEffNet,
            totalPlannedIncomeCents = totalPlanInc,
            totalPlannedExpenseCents = totalPlanExp,
            totalPlannedNetCents = totalPlanNet,
            bestMonth = bestMonth,
            worstMonth = worstMonth,
            averageMonthlyEffectiveIncomeCents = avgEffInc,
            averageMonthlyEffectiveExpenseCents = avgEffExp,
            averageMonthlyEffectiveNetCents = avgEffNet,
            activeMonthsCount = avgDivisor,
            elapsedMonthsCount = elapsedMonthsCount,
            averageCriterionLabel = criterion,
            isPartialCurrentYear = isPartialCurrentYear,
            regime = regime,
            bestPlannedMonth = bestPlannedMonth,
            worstPlannedMonth = worstPlannedMonth,
            averageMonthlyPlannedIncomeCents = avgPlanInc,
            averageMonthlyPlannedExpenseCents = avgPlanExp,
            averageMonthlyPlannedNetCents = avgPlanNet,
            activePlannedMonthsCount = avgPlanDivisor,
            plannedAverageCriterionLabel = plannedCriterion
        )
    }

    private fun roundedAverageCents(totalCents: Long, divisor: Int): Long {
        if (divisor <= 0) return 0L
        return (totalCents.toDouble() / divisor.toDouble()).roundToLong()
    }

    private fun computeYearComparison(
        scopedOperational: List<TransactionEntity>,
        periods: List<FinancialPeriodEntity>,
        filter: AdvancedReportFilter,
        nowMillis: Long
    ): YearComparisonReport {
        val selectedYear = yearOf(filter.period.referenceMillis)
        val selectedMonth = monthOneBasedOf(filter.period.referenceMillis)
        val nowYear = yearOf(nowMillis)
        val nowMonth = monthOneBasedOf(nowMillis)
        val periodsByKey = periods.associateBy { it.periodKey }

        val yearA = filter.compareYearA ?: selectedYear
        val yearB = filter.compareYearB ?: (yearA - 1)
        val sameMonth = (filter.compareMonthNumber ?: selectedMonth).coerceIn(1, 12)
        val sameMonthShort = FinancialRulesEngine.monthShortNamePt(sameMonth)

        val availableYears = buildSet {
            add(selectedYear)
            add(nowYear)
            add(nowYear - 1)
            add(yearA)
            add(yearB)
            scopedOperational.forEach { add(yearOf(FinancialRulesEngine.effectiveDateMillis(it))) }
            periods.mapNotNull { FinancialRulesEngine.parsePeriodKey(it.periodKey)?.first }.forEach { add(it) }
        }.sortedDescending()

        // DIV-07: reject identical years (yearA == yearB) instead of producing a misleading 0-diff comparison
        if (yearA == yearB) {
            return YearComparisonReport(
                yearA = yearA,
                yearB = yearB,
                availableYears = availableYears,
                isPartialComparison = false,
                isYtdMode = false,
                ytdCutoffMonth = null,
                criterionLabel = "Selecione dois anos distintos para comparar (Ano A e Ano B não podem ser iguais: $yearA).",
                sameMonthNumber = sameMonth,
                sameMonthShortName = sameMonthShort,
                regime = filter.regime,
                isSameYearInvalid = true,
                hasFutureYear = yearA > nowYear
            )
        }

        val rowsA = buildYearMonthsRows(yearA, scopedOperational, periodsByKey)
        val rowsB = buildYearMonthsRows(yearB, scopedOperational, periodsByKey)

        val involvesFutureYear = (yearA > nowYear || yearB > nowYear)
        val involvesCurrentOngoingYear = (yearA == nowYear || yearB == nowYear)
        val isPartialYear = involvesCurrentOngoingYear && nowMonth < 12
        val isYtdMode = involvesCurrentOngoingYear && filter.useYtdComparison
        val ytdCutoffMonth = if (isYtdMode) nowMonth.coerceIn(1, 12) else null
        val isPartialComparison = isPartialYear || involvesCurrentOngoingYear || involvesFutureYear

        val filteredA = if (ytdCutoffMonth != null) rowsA.filter { it.monthOneBased <= ytdCutoffMonth } else rowsA
        val filteredB = if (ytdCutoffMonth != null) rowsB.filter { it.monthOneBased <= ytdCutoffMonth } else rowsB

        // Effective totals & diffs (strictly preserved)
        val aEffInc = filteredA.sumOf { it.effectiveIncomeCents }
        val bEffInc = filteredB.sumOf { it.effectiveIncomeCents }
        val aEffExp = filteredA.sumOf { it.effectiveExpenseCents }
        val bEffExp = filteredB.sumOf { it.effectiveExpenseCents }
        val aEffNet = aEffInc - aEffExp
        val bEffNet = bEffInc - bEffExp

        // Planned totals & diffs (DIV-03: computed independently, never mixed with effective)
        val aPlanInc = filteredA.sumOf { it.plannedIncomeCents }
        val bPlanInc = filteredB.sumOf { it.plannedIncomeCents }
        val aPlanExp = filteredA.sumOf { it.plannedExpenseCents }
        val bPlanExp = filteredB.sumOf { it.plannedExpenseCents }
        val aPlanNet = aPlanInc - aPlanExp
        val bPlanNet = bPlanInc - bPlanExp

        val sameRowA = rowsA.firstOrNull { it.monthOneBased == sameMonth }
        val sameRowB = rowsB.firstOrNull { it.monthOneBased == sameMonth }
        val smEffIncA = sameRowA?.effectiveIncomeCents ?: 0L
        val smEffIncB = sameRowB?.effectiveIncomeCents ?: 0L
        val smEffExpA = sameRowA?.effectiveExpenseCents ?: 0L
        val smEffExpB = sameRowB?.effectiveExpenseCents ?: 0L
        val smEffNetA = sameRowA?.effectiveNetCents ?: 0L
        val smEffNetB = sameRowB?.effectiveNetCents ?: 0L

        val smPlanIncA = sameRowA?.plannedIncomeCents ?: 0L
        val smPlanIncB = sameRowB?.plannedIncomeCents ?: 0L
        val smPlanExpA = sameRowA?.plannedExpenseCents ?: 0L
        val smPlanExpB = sameRowB?.plannedExpenseCents ?: 0L
        val smPlanNetA = sameRowA?.plannedNetCents ?: 0L
        val smPlanNetB = sameRowB?.plannedNetCents ?: 0L

        val futureYearsLabel = listOf(yearA, yearB).filter { it > nowYear }.distinct().joinToString("/")
        val regimeLabel = filter.regime.labelPt

        val criterion = when {
            involvesFutureYear && isYtdMode && ytdCutoffMonth != null ->
                "ANO FUTURO ($futureYearsLabel) + YTD (Jan–${FinancialRulesEngine.monthShortNamePt(ytdCutoffMonth)}): comparação parcial • Regime $regimeLabel."
            involvesFutureYear && involvesCurrentOngoingYear ->
                "ANO FUTURO ($futureYearsLabel) e ANO EM ANDAMENTO ($nowYear até ${FinancialRulesEngine.monthShortNamePt(nowMonth)}): comparação parcial sem corte YTD • Regime $regimeLabel."
            involvesFutureYear ->
                "ANO FUTURO ($futureYearsLabel): comparação parcial (ano futuro ainda não decorrido) entre $yearA e $yearB • Regime $regimeLabel."
            isYtdMode && ytdCutoffMonth != null ->
                "Comparação equivalente YTD (Jan–${FinancialRulesEngine.monthShortNamePt(ytdCutoffMonth)}) — ANO EM ANDAMENTO • Regime $regimeLabel."
            involvesCurrentOngoingYear ->
                "ANO EM ANDAMENTO ($nowYear até ${FinancialRulesEngine.monthShortNamePt(nowMonth)}): exibindo totais anuais completos (Jan–Dez) sem corte YTD • Regime $regimeLabel."
            else ->
                "Comparação anual completa (Jan–Dez) entre $yearA e $yearB • Regime $regimeLabel."
        }

        return YearComparisonReport(
            yearA = yearA,
            yearB = yearB,
            availableYears = availableYears,
            isPartialComparison = isPartialComparison,
            isYtdMode = isYtdMode,
            ytdCutoffMonth = ytdCutoffMonth,
            criterionLabel = criterion,
            yearAEffectiveIncomeCents = aEffInc,
            yearBEffectiveIncomeCents = bEffInc,
            incomeEffectiveDiffCents = aEffInc - bEffInc,
            incomeEffectiveDiffPercent = percentDelta(aEffInc, bEffInc),
            yearAEffectiveExpenseCents = aEffExp,
            yearBEffectiveExpenseCents = bEffExp,
            expenseEffectiveDiffCents = aEffExp - bEffExp,
            expenseEffectiveDiffPercent = percentDelta(aEffExp, bEffExp),
            yearAEffectiveNetCents = aEffNet,
            yearBEffectiveNetCents = bEffNet,
            netEffectiveDiffCents = aEffNet - bEffNet,
            netEffectiveDiffPercent = percentDelta(aEffNet, bEffNet),
            yearAPlannedIncomeCents = aPlanInc,
            yearBPlannedIncomeCents = bPlanInc,
            yearAPlannedExpenseCents = aPlanExp,
            yearBPlannedExpenseCents = bPlanExp,
            yearAPlannedNetCents = aPlanNet,
            yearBPlannedNetCents = bPlanNet,
            sameMonthNumber = sameMonth,
            sameMonthShortName = sameMonthShort,
            sameMonthYearA = sameRowA,
            sameMonthYearB = sameRowB,
            sameMonthIncomeDiffCents = smEffIncA - smEffIncB,
            sameMonthIncomeDiffPercent = percentDelta(smEffIncA, smEffIncB),
            sameMonthExpenseDiffCents = smEffExpA - smEffExpB,
            sameMonthExpenseDiffPercent = percentDelta(smEffExpA, smEffExpB),
            sameMonthNetDiffCents = smEffNetA - smEffNetB,
            sameMonthNetDiffPercent = percentDelta(smEffNetA, smEffNetB),
            regime = filter.regime,
            isSameYearInvalid = false,
            hasFutureYear = involvesFutureYear,
            incomePlannedDiffCents = aPlanInc - bPlanInc,
            incomePlannedDiffPercent = percentDelta(aPlanInc, bPlanInc),
            expensePlannedDiffCents = aPlanExp - bPlanExp,
            expensePlannedDiffPercent = percentDelta(aPlanExp, bPlanExp),
            netPlannedDiffCents = aPlanNet - bPlanNet,
            netPlannedDiffPercent = percentDelta(aPlanNet, bPlanNet),
            sameMonthPlannedIncomeDiffCents = smPlanIncA - smPlanIncB,
            sameMonthPlannedIncomeDiffPercent = percentDelta(smPlanIncA, smPlanIncB),
            sameMonthPlannedExpenseDiffCents = smPlanExpA - smPlanExpB,
            sameMonthPlannedExpenseDiffPercent = percentDelta(smPlanExpA, smPlanExpB),
            sameMonthPlannedNetDiffCents = smPlanNetA - smPlanNetB,
            sameMonthPlannedNetDiffPercent = percentDelta(smPlanNetA, smPlanNetB)
        )
    }

    private fun computeVehicleReconciliation(
        allTransactions: List<TransactionEntity>,
        activeAll: List<TransactionEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        reimbursements: List<ReimbursementEntity>,
        weeklyReimbursementCycles: List<WeeklyReimbursementCycle>,
        vehicles: List<VehicleEntity>,
        auditLogs: List<AuditLogEntity>,
        filter: AdvancedReportFilter,
        rangeStart: Long,
        rangeEnd: Long
    ): VehicleReconciliationReport {
        val periodEvents = vehicleEvents
            .filter { !it.isLegacyAggregated && it.eventDateMillis in rangeStart..rangeEnd }
            .filter { ev -> filter.source == null || ev.externalSource == filter.source }

        val workEvents = periodEvents.filter { it.tripMode == TripMode.WORK }
        val personalEvents = periodEvents.filter { it.tripMode == TripMode.PERSONAL }

        val breakdown = VehicleModeBreakdown(
            workCents = workEvents.sumOf { it.totalAmountCents },
            personalCents = personalEvents.sumOf { it.totalAmountCents },
            fuelCents = periodEvents.filter { it.costType == VehicleCostType.FUEL }.sumOf { it.totalAmountCents },
            maintenanceCents = periodEvents.filter { it.costType == VehicleCostType.MAINTENANCE }.sumOf { it.totalAmountCents },
            tollCents = periodEvents.filter { it.costType == VehicleCostType.TOLL }.sumOf { it.totalAmountCents },
            tripAndOperationalCents = periodEvents.filter {
                it.costType == VehicleCostType.TRIP ||
                    it.costType == VehicleCostType.OPERATIONAL ||
                    it.costType == VehicleCostType.INSURANCE_TAX
            }.sumOf { it.totalAmountCents },
            workCount = workEvents.size,
            personalCount = personalEvents.size,
            totalDistanceKm = periodEvents.sumOf { it.distanceKm },
            eventCount = periodEvents.size
        )

        val vehiclesById = vehicles.associateBy { it.id }
        fun formatVehicleLabel(vehicleId: String): String {
            if (vehicleId.isBlank()) return "Sem veículo"
            val v = vehiclesById[vehicleId]
            return if (v != null) {
                if (v.plate.isNotBlank()) "${v.name} (${v.plate})" else v.name
            } else {
                vehicleId
            }
        }

        val eventsById = vehicleEvents.associateBy { it.id }

        // Track reimbursements that have any linked INCOME transaction (including CANCELLED)
        // so cancelled-only reimbursements never fall back to stale r.amountReceivedCents.
        val reimbIdsWithAnyIncomeTx: Set<String> = allTransactions
            .asSequence()
            .filter { !it.reimbursementId.isNullOrBlank() && it.type == TransactionType.INCOME }
            .map { it.reimbursementId!! }
            .toSet()

        // DIV-09: strictly aggregate ALL active INCOME transactions by reimbursementId (1:N invariant)
        val allActiveIncomeByReimbId = activeAll
            .filter { !it.reimbursementId.isNullOrBlank() && it.type == TransactionType.INCOME && it.effectiveAmountCents > 0L }
            .groupBy { it.reimbursementId!! }

        // DIV-09 (ressalva): apply filter.source to active INCOME transactions when source filter is active
        val scopedActiveIncomeByReimbId = if (filter.source == null) {
            allActiveIncomeByReimbId
        } else {
            allActiveIncomeByReimbId
                .mapValues { (_, txs) -> txs.filter { it.externalSource == filter.source } }
                .filterValues { it.isNotEmpty() }
        }

        // DIV-10: recover immutable original REQUEST date from Room v3 audit_logs (never presume updatedAtMillis)
        val originalRequestDateByReimbId: Map<String, Long> = auditLogs
            .filter { it.entityType == "REIMBURSEMENT" && it.action == "REQUEST" }
            .groupBy { it.entityId }
            .mapValues { (_, logs) -> logs.minOf { it.timestampMillis } }

        fun resolveReimbursementOrigin(r: ReimbursementEntity, ev: VehicleEventEntity?): ExternalSourceSystem =
            ev?.externalSource ?: if (r.id.contains("_adx_")) ExternalSourceSystem.AUTOVEX_ADX else ExternalSourceSystem.MANUAL

        fun resolvedGlobalReceivedCentsFor(r: ReimbursementEntity): Long {
            val activeTxs = allActiveIncomeByReimbId[r.id].orEmpty()
            return when {
                activeTxs.isNotEmpty() -> activeTxs.sumOf { it.effectiveAmountCents }
                r.id in reimbIdsWithAnyIncomeTx -> 0L
                else -> r.amountReceivedCents
            }
        }

        fun resolvedScopedReceivedCentsFor(r: ReimbursementEntity): Long {
            val activeTxs = scopedActiveIncomeByReimbId[r.id].orEmpty()
            return when {
                activeTxs.isNotEmpty() -> activeTxs.sumOf { it.effectiveAmountCents }
                filter.source != null -> 0L
                r.id in reimbIdsWithAnyIncomeTx -> 0L
                else -> r.amountReceivedCents
            }
        }

        val scopedReimbursements = reimbursements.filter { r ->
            val ev = eventsById[r.vehicleEventId]
            val competencyMillis = ev?.eventDateMillis ?: r.createdAtMillis
            val inPeriod = competencyMillis in rangeStart..rangeEnd
            val matchesSource = filter.source == null || resolveReimbursementOrigin(r, ev) == filter.source
            inPeriod && matchesSource
        }

        val rows = scopedReimbursements.map { r ->
            val ev = eventsById[r.vehicleEventId]
            val competencyMillis = ev?.eventDateMillis ?: r.createdAtMillis
            val isToll = r.id.startsWith("reimb_toll_adx_") ||
                ev?.costType == VehicleCostType.TOLL ||
                (r.distanceKm <= 0.0 && r.ratePerKmCents <= 0L)
            val kind = if (isToll) ReimbursementKind.TOLL else ReimbursementKind.KM

            val activeInstallments = scopedActiveIncomeByReimbId[r.id].orEmpty()
            val resolvedReceivedCents = resolvedScopedReceivedCentsFor(r)
            val resolvedStatus = FinancialRulesEngine.resolveReimbursementStatus(
                amountDueCents = r.amountDueCents,
                amountRequestedCents = r.amountRequestedCents,
                amountReceivedCents = resolvedReceivedCents
            )
            val latestInstallment = activeInstallments.maxByOrNull { it.settlementDateMillis ?: it.competencyDateMillis }
            val receiptDateMillis = if (resolvedReceivedCents > 0L) {
                latestInstallment?.settlementDateMillis ?: latestInstallment?.competencyDateMillis
            } else {
                null
            }

            // DIV-10: never substitute updatedAtMillis for original request date
            val auditRequestMillis = originalRequestDateByReimbId[r.id]
            val requestDateMillis: Long?
            val requestDateSourceNote: String
            when {
                resolvedStatus == ReimbursementStatus.PENDING_DUE -> {
                    requestDateMillis = null
                    requestDateSourceNote = "Não solicitado"
                }
                auditRequestMillis != null -> {
                    requestDateMillis = auditRequestMillis
                    requestDateSourceNote = "Registro original de solicitação (auditoria)"
                }
                else -> {
                    requestDateMillis = null
                    requestDateSourceNote = "Indisponível (sem registro original de solicitação)"
                }
            }

            val expectedPayment = FinancialRulesEngine.resolveWeeklyCycleWindow(competencyMillis).third
            val pending = (r.amountDueCents - resolvedReceivedCents).coerceAtLeast(0L)
            val effectiveVehicleId = r.vehicleId.ifBlank { ev?.vehicleId.orEmpty() }

            ReimbursementReportRow(
                id = r.id,
                kind = kind,
                description = r.description,
                status = resolvedStatus,
                competencyDateMillis = competencyMillis,
                requestDateMillis = requestDateMillis,
                receiptDateMillis = receiptDateMillis,
                expectedPaymentDateMillis = expectedPayment,
                amountDueCents = r.amountDueCents,
                amountRequestedCents = r.amountRequestedCents,
                amountReceivedCents = resolvedReceivedCents,
                amountPendingCents = pending,
                distanceKm = r.distanceKm,
                ratePerKmCents = r.ratePerKmCents,
                tollSource = ev?.tollSource,
                vehicleId = effectiveVehicleId,
                vehicleLabel = formatVehicleLabel(effectiveVehicleId),
                requestDateSourceNote = requestDateSourceNote,
                receiptInstallmentCount = activeInstallments.size
            )
        }.sortedByDescending { it.competencyDateMillis }

        // DIV-09: exact accounting closure (pendingUnrequested + requested + partialPending == netPending)
        val totalDue = rows.sumOf { it.amountDueCents }
        val pendingUnrequested = rows.filter { it.status == ReimbursementStatus.PENDING_DUE }.sumOf { it.amountPendingCents }
        val requested = rows.filter { it.status == ReimbursementStatus.REQUESTED }.sumOf { it.amountPendingCents }
        val partialRows = rows.filter { it.status == ReimbursementStatus.PARTIALLY_RECEIVED }
        val partialDue = partialRows.sumOf { it.amountDueCents }
        val partialPaid = partialRows.sumOf { it.amountReceivedCents }
        val partialPending = partialRows.sumOf { it.amountPendingCents }
        val effectivelyReceived = rows.sumOf { it.amountReceivedCents }
        val netPending = rows.sumOf { it.amountPendingCents }

        val kmPending = rows.filter { it.kind == ReimbursementKind.KM }.sumOf { it.amountPendingCents }
        val tollPending = rows.filter { it.kind == ReimbursementKind.TOLL }.sumOf { it.amountPendingCents }
        val kmReceived = rows.filter { it.kind == ReimbursementKind.KM }.sumOf { it.amountReceivedCents }
        val tollReceived = rows.filter { it.kind == ReimbursementKind.TOLL }.sumOf { it.amountReceivedCents }

        val operationalReceivable = activeAll
            .filter { it.type == TransactionType.INCOME && it.reimbursementId.isNullOrBlank() }
            .filter { it.status == TransactionStatus.PLANNED || it.status == TransactionStatus.DUE || it.status == TransactionStatus.PARTIALLY_SETTLED }
            .sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }

        val allOpenReimbPending = reimbursements.sumOf { r ->
            (r.amountDueCents - resolvedGlobalReceivedCentsFor(r)).coerceAtLeast(0L)
        }

        // Per-vehicle reconciliation summary (shared across UI and PDF)
        val allVehicleIds = buildSet {
            periodEvents.mapTo(this) { it.vehicleId }
            rows.mapTo(this) { it.vehicleId }
        }.filter { it.isNotBlank() }

        val byVehicle = allVehicleIds.map { vId ->
            val vEvents = periodEvents.filter { it.vehicleId == vId }
            val vReimbs = rows.filter { it.vehicleId == vId }
            VehiclePerVehicleSummary(
                vehicleId = vId,
                vehicleLabel = formatVehicleLabel(vId),
                workCents = vEvents.filter { it.tripMode == TripMode.WORK }.sumOf { it.totalAmountCents },
                personalCents = vEvents.filter { it.tripMode == TripMode.PERSONAL }.sumOf { it.totalAmountCents },
                maintenanceCents = vEvents.filter { it.costType == VehicleCostType.MAINTENANCE }.sumOf { it.totalAmountCents },
                totalDistanceKm = vEvents.sumOf { it.distanceKm },
                reimbursementDueCents = vReimbs.sumOf { it.amountDueCents },
                reimbursementReceivedCents = vReimbs.sumOf { it.amountReceivedCents },
                reimbursementPendingCents = vReimbs.sumOf { it.amountPendingCents },
                eventCount = vEvents.size
            )
        }.sortedByDescending { it.workCents + it.personalCents + it.reimbursementDueCents }

        // DIV-09 (ressalva): recompute weekly cycles directly from scopedReimbursements and
        // 1:N filtered active INCOME receipts (never reuse unfiltered summary cycles or r.amountReceivedCents).
        val receivedOverridesByReimbId = rows.associate { it.id to it.amountReceivedCents }
        val computedCycles = if (reimbursements.isEmpty() && weeklyReimbursementCycles.isNotEmpty() && filter.source == null) {
            weeklyReimbursementCycles
        } else {
            FinancialRulesEngine.computeWeeklyReimbursementCycles(
                reimbursements = scopedReimbursements,
                vehicleEvents = vehicleEvents,
                receivedCentsOverrides = receivedOverridesByReimbId
            )
        }
        val periodCycles = computedCycles.filter { cycle ->
            cycle.weekStartMillis <= rangeEnd && cycle.weekEndMillis >= rangeStart
        }

        return VehicleReconciliationReport(
            vehicleBreakdown = breakdown,
            totalDueCents = totalDue,
            pendingUnrequestedCents = pendingUnrequested,
            requestedCents = requested,
            partiallyReceivedDueCents = partialDue,
            partiallyReceivedPaidCents = partialPaid,
            partiallyReceivedPendingCents = partialPending,
            effectivelyReceivedCents = effectivelyReceived,
            netPendingCents = netPending,
            kmPendingCents = kmPending,
            tollPendingCents = tollPending,
            kmReceivedCents = kmReceived,
            tollReceivedCents = tollReceived,
            operationalReceivableCents = operationalReceivable,
            allOpenReimbursementsPendingCents = allOpenReimbPending,
            totalAccountsReceivableCents = operationalReceivable + allOpenReimbPending,
            items = rows,
            weeklyCycles = periodCycles,
            byVehicle = byVehicle,
            groupingCriterionLabel = "Agrupamento: competência do evento (data da viagem ou ocorrência)"
        )
    }

    private fun startOfDayMillis(millis: Long): Long =
        Calendar.getInstance().apply {
            timeInMillis = millis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
}
