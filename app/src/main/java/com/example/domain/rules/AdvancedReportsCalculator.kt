package com.example.domain.rules

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.AccountType
import com.example.domain.model.AdvancedFinancialReport
import com.example.domain.model.AdvancedReportFilter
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
import com.example.domain.model.VehicleReconciliationReport
import com.example.domain.model.WeeklyReimbursementCycle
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
        weeklyReimbursementCycles: List<WeeklyReimbursementCycle> = emptyList()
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
            filter = filter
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
            activeAll = activeAll,
            vehicleEvents = vehicleEvents,
            reimbursements = reimbursements,
            weeklyReimbursementCycles = weeklyReimbursementCycles,
            filter = filter,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd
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
            vehicleReconciliation = vehicleReconciliation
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
        filter: AdvancedReportFilter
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

        // Averages across active months with data (or window length if all empty)
        val activeMonthCount = points.count { ptIncome(it) > 0L || ptExpense(it) > 0L }.coerceAtLeast(1)
        val avgInc = points.sumOf { ptIncome(it) } / activeMonthCount
        val avgExp = points.sumOf { ptExpense(it) } / activeMonthCount
        val avgNet = avgInc - avgExp

        // Annual YoY comparison (current calendar year vs previous calendar year)
        val currentYear = refCal.get(Calendar.YEAR)
        val previousYear = currentYear - 1
        val currentYearTxs = scopedOperational.filter {
            yearOf(FinancialRulesEngine.effectiveDateMillis(it)) == currentYear
        }
        val previousYearTxs = scopedOperational.filter {
            yearOf(FinancialRulesEngine.effectiveDateMillis(it)) == previousYear
        }

        val curYrInc = currentYearTxs.filter { it.type == TransactionType.INCOME }.sumOf { amountForRegime(it, filter.regime) }
        val curYrExp = currentYearTxs.filter { it.type == TransactionType.EXPENSE }.sumOf { amountForRegime(it, filter.regime) }
        val prevYrInc = previousYearTxs.filter { it.type == TransactionType.INCOME }.sumOf { amountForRegime(it, filter.regime) }
        val prevYrExp = previousYearTxs.filter { it.type == TransactionType.EXPENSE }.sumOf { amountForRegime(it, filter.regime) }
        val hasYoY = (prevYrInc > 0L || prevYrExp > 0L) && (curYrInc > 0L || curYrExp > 0L)

        return EvolutionComparisonReport(
            window = filter.evolutionWindow,
            points = points,
            momIncomeDeltaPercent = momInc,
            momExpenseDeltaPercent = momExp,
            momNetDeltaPercent = momNet,
            hasYoYData = hasYoY,
            yoyNotice = if (hasYoY) null else "Sem histórico suficiente em $previousYear para comparação anual (YoY).",
            yoyCurrentYearLabel = currentYear.toString(),
            yoyPreviousYearLabel = previousYear.toString(),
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
            netTrend = detectTrend(points.map { ptNet(it).toDouble() })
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
            (recurringTotal.toFloat() / periodIncome.toFloat()) * 100f
        } else 0f
        val fixedShareOfExpenses = if (totalExpenses > 0L) {
            (recurringTotal.toFloat() / totalExpenses.toFloat()) * 100f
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

    private fun percentDelta(current: Long, previous: Long): Float? {
        if (previous == 0L) return null
        return ((current - previous).toFloat() / abs(previous).toFloat()) * 100f
    }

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

    private fun computeVehicleReconciliation(
        activeAll: List<TransactionEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        reimbursements: List<ReimbursementEntity>,
        weeklyReimbursementCycles: List<WeeklyReimbursementCycle>,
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

        val eventsById = vehicleEvents.associateBy { it.id }
        val txById = activeAll.associateBy { it.id }
        val txByReimbId = activeAll
            .filter { !it.reimbursementId.isNullOrBlank() && it.type == TransactionType.INCOME }
            .groupBy { it.reimbursementId!! }

        val scopedReimbursements = reimbursements.filter { r ->
            val ev = eventsById[r.vehicleEventId]
            val competencyMillis = ev?.eventDateMillis ?: r.createdAtMillis
            val inPeriod = competencyMillis in rangeStart..rangeEnd
            val matchesSource = filter.source == null ||
                (ev?.externalSource == filter.source) ||
                (ev == null && filter.source == ExternalSourceSystem.AUTOVEX_ADX && r.id.contains("_adx_"))
            inPeriod && matchesSource
        }

        val rows = scopedReimbursements.map { r ->
            val ev = eventsById[r.vehicleEventId]
            val competencyMillis = ev?.eventDateMillis ?: r.createdAtMillis
            val isToll = r.id.startsWith("reimb_toll_adx_") ||
                ev?.costType == VehicleCostType.TOLL ||
                (r.distanceKm <= 0.0 && r.ratePerKmCents <= 0L)
            val kind = if (isToll) ReimbursementKind.TOLL else ReimbursementKind.KM
            val linkedTx = r.linkedCashFlowTransactionId?.let { txById[it] }
                ?: txByReimbId[r.id]?.firstOrNull { it.effectiveAmountCents > 0L }
            val receiptDateMillis = if (r.amountReceivedCents > 0L) {
                linkedTx?.settlementDateMillis ?: r.updatedAtMillis
            } else {
                null
            }
            val requestDateMillis = if (
                r.status == ReimbursementStatus.REQUESTED ||
                r.status == ReimbursementStatus.PARTIALLY_RECEIVED ||
                (r.status == ReimbursementStatus.RECEIVED && r.amountRequestedCents > 0L)
            ) {
                r.updatedAtMillis
            } else {
                null
            }
            val expectedPayment = FinancialRulesEngine.resolveWeeklyCycleWindow(competencyMillis).third
            val pending = (r.amountDueCents - r.amountReceivedCents).coerceAtLeast(0L)

            ReimbursementReportRow(
                id = r.id,
                kind = kind,
                description = r.description,
                status = r.status,
                competencyDateMillis = competencyMillis,
                requestDateMillis = requestDateMillis,
                receiptDateMillis = receiptDateMillis,
                expectedPaymentDateMillis = expectedPayment,
                amountDueCents = r.amountDueCents,
                amountRequestedCents = r.amountRequestedCents,
                amountReceivedCents = r.amountReceivedCents,
                amountPendingCents = pending,
                distanceKm = r.distanceKm,
                ratePerKmCents = r.ratePerKmCents,
                tollSource = ev?.tollSource
            )
        }.sortedByDescending { it.competencyDateMillis }

        val totalDue = rows.sumOf { it.amountDueCents }
        val pendingUnrequested = rows.filter { it.status == ReimbursementStatus.PENDING_DUE }.sumOf { it.amountPendingCents }
        val requested = rows.filter { it.status == ReimbursementStatus.REQUESTED }
            .sumOf { (it.amountRequestedCents - it.amountReceivedCents).coerceAtLeast(0L) }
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

        val allOpenReimbPending = reimbursements.sumOf { (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L) }

        val allCycles = if (weeklyReimbursementCycles.isNotEmpty() || reimbursements.isEmpty()) {
            weeklyReimbursementCycles
        } else {
            FinancialRulesEngine.computeWeeklyReimbursementCycles(reimbursements, vehicleEvents)
        }
        val periodCycles = allCycles.filter { cycle ->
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
            weeklyCycles = periodCycles.ifEmpty { allCycles }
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
