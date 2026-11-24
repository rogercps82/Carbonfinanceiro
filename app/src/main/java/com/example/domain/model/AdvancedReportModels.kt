package com.example.domain.model

import com.example.data.local.TransactionEntity

enum class ReportRegime(val labelPt: String) {
    EFFECTIVE("Efetivado"),
    PLANNED("Previsto")
}

enum class TrendDirection(val labelPt: String) {
    UP("Alta"),
    DOWN("Queda"),
    STABLE("Estável"),
    INSUFFICIENT_DATA("Dados insuficientes")
}

enum class EvolutionWindowMonths(val months: Int, val labelPt: String) {
    MONTHS_6(6, "6 meses"),
    MONTHS_12(12, "12 meses")
}

enum class ProjectionHorizonDays(val days: Int, val labelPt: String) {
    DAYS_30(30, "30 dias"),
    DAYS_60(60, "60 dias"),
    DAYS_90(90, "90 dias")
}

enum class TopExpensesLimit(val count: Int, val labelPt: String) {
    TOP_5(5, "Top 5"),
    TOP_10(10, "Top 10"),
    TOP_20(20, "Top 20")
}

data class AdvancedReportFilter(
    val period: FinancialPeriodFilter = FinancialPeriodFilter(),
    val regime: ReportRegime = ReportRegime.EFFECTIVE,
    val accountId: String? = null,
    val categoryId: String? = null,
    val status: TransactionStatus? = null,
    val source: ExternalSourceSystem? = null,
    val evolutionWindow: EvolutionWindowMonths = EvolutionWindowMonths.MONTHS_6,
    val projectionHorizon: ProjectionHorizonDays = ProjectionHorizonDays.DAYS_30,
    val topLimit: TopExpensesLimit = TopExpensesLimit.TOP_10
) {
    fun activeExtraFilterCount(): Int {
        var count = 0
        if (accountId != null) count++
        if (categoryId != null) count++
        if (status != null) count++
        if (source != null) count++
        return count
    }
}

data class DreReport(
    val effectiveIncomeCents: Long = 0L,
    val effectiveExpenseCents: Long = 0L,
    val effectiveNetCents: Long = 0L,
    val plannedIncomeCents: Long = 0L,
    val plannedExpenseCents: Long = 0L,
    val plannedNetCents: Long = 0L,
    val netVarianceCents: Long = 0L,
    val netVariancePercent: Float? = null,
    val effectiveReimbursementsCents: Long = 0L
)

data class EvolutionComparisonReport(
    val window: EvolutionWindowMonths = EvolutionWindowMonths.MONTHS_6,
    val points: List<MonthlyEvolutionPoint> = emptyList(),
    val momIncomeDeltaPercent: Float? = null,
    val momExpenseDeltaPercent: Float? = null,
    val momNetDeltaPercent: Float? = null,
    val hasYoYData: Boolean = false,
    val yoyNotice: String? = "Histórico insuficiente no ano anterior para comparação anual (YoY).",
    val yoyCurrentYearLabel: String = "",
    val yoyPreviousYearLabel: String = "",
    val yoyCurrentIncomeCents: Long = 0L,
    val yoyPreviousIncomeCents: Long = 0L,
    val yoyCurrentExpenseCents: Long = 0L,
    val yoyPreviousExpenseCents: Long = 0L,
    val yoyIncomeDeltaPercent: Float? = null,
    val yoyExpenseDeltaPercent: Float? = null,
    val averageMonthlyIncomeCents: Long = 0L,
    val averageMonthlyExpenseCents: Long = 0L,
    val averageMonthlyNetCents: Long = 0L,
    val incomeTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val expenseTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val netTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA
)

data class BalanceHistoryPoint(
    val dateMillis: Long,
    val label: String,
    val balanceCents: Long,
    val inflowsCents: Long,
    val outflowsCents: Long
)

data class BalanceEvolutionReport(
    val scopeLabel: String = "Consolidado (Contas Líquidas)",
    val isCreditCardScope: Boolean = false,
    val openingBalanceCents: Long = 0L,
    val effectiveInflowsCents: Long = 0L,
    val effectiveOutflowsCents: Long = 0L,
    val closingBalanceCents: Long = 0L,
    val balanceVariationCents: Long = 0L,
    val balanceVariationPercent: Float? = null,
    val points: List<BalanceHistoryPoint> = emptyList()
)

data class ProjectedCashFlowBucket(
    val startMillis: Long,
    val endMillis: Long,
    val label: String,
    val effectiveInflowsCents: Long,
    val effectiveOutflowsCents: Long,
    val plannedInflowsCents: Long,
    val plannedOutflowsCents: Long,
    val openingBalanceCents: Long,
    val projectedClosingBalanceCents: Long,
    val isNegativeAlert: Boolean,
    val pendingCommitmentsCount: Int
)

data class ProjectedCashFlowReport(
    val horizon: ProjectionHorizonDays = ProjectionHorizonDays.DAYS_30,
    val scopeLabel: String = "Consolidado (Contas Líquidas)",
    val currentEffectiveBalanceCents: Long = 0L,
    val totalPlannedInflowsCents: Long = 0L,
    val totalPlannedOutflowsCents: Long = 0L,
    val finalProjectedBalanceCents: Long = 0L,
    val lowestProjectedBalanceCents: Long = 0L,
    val hasNegativeProjectionAlert: Boolean = false,
    val firstNegativePeriodLabel: String? = null,
    val buckets: List<ProjectedCashFlowBucket> = emptyList()
)

data class RecurringMonthlyPoint(
    val monthKey: String,
    val monthLabel: String,
    val recurringCents: Long,
    val variableCents: Long,
    val shareOfIncomePercent: Float
)

data class RecurringExpensesReport(
    val recurringTotalCents: Long = 0L,
    val fixedTotalCents: Long = 0L,
    val variableTotalCents: Long = 0L,
    val recurringCount: Int = 0,
    val variableCount: Int = 0,
    val monthlyCommittedEstimateCents: Long = 0L,
    val fixedShareOfIncomePercent: Float = 0f,
    val fixedShareOfExpensesPercent: Float = 0f,
    val recurringTransactions: List<TransactionEntity> = emptyList(),
    val evolution: List<RecurringMonthlyPoint> = emptyList()
)

data class TopExpenseItem(
    val transaction: TransactionEntity,
    val categoryName: String,
    val categoryColorHex: Long,
    val accountName: String,
    val effectiveDateMillis: Long,
    val displayAmountCents: Long,
    val shareOfTotalExpensesPercent: Float,
    val isAtypical: Boolean,
    val atypicalReason: String? = null
)

data class TopExpensesReport(
    val limit: TopExpensesLimit = TopExpensesLimit.TOP_10,
    val items: List<TopExpenseItem> = emptyList(),
    val totalPeriodExpensesCents: Long = 0L,
    val atypicalCount: Int = 0,
    val atypicalCriteriaSummary: String = "Destaque estatístico transparente: valor >= 1,8x a média histórica da categoria (mín. 3 registros) ou >= 2,0x a média geral de despesas (mín. 4 registros)."
)

data class HistoricalIndicatorPoint(
    val monthKey: String,
    val monthLabel: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val netCents: Long,
    val savingsRatePercent: Float,
    val commitmentRatioPercent: Float,
    val recurringShareOfIncomePercent: Float
)

data class HistoricalIndicatorsReport(
    val points: List<HistoricalIndicatorPoint> = emptyList(),
    val savingsTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val commitmentTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val incomeTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val expenseTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val netTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val recurringTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA
)

enum class ReimbursementKind(val labelPt: String) {
    KM("KM"),
    TOLL("Pedágio")
}

data class VehicleModeBreakdown(
    val workCents: Long = 0L,
    val personalCents: Long = 0L,
    val fuelCents: Long = 0L,
    val maintenanceCents: Long = 0L,
    val tollCents: Long = 0L,
    val tripAndOperationalCents: Long = 0L,
    val workCount: Int = 0,
    val personalCount: Int = 0,
    val totalDistanceKm: Double = 0.0,
    val eventCount: Int = 0
)

data class ReimbursementReportRow(
    val id: String,
    val kind: ReimbursementKind,
    val description: String,
    val status: ReimbursementStatus,
    val competencyDateMillis: Long,
    val requestDateMillis: Long? = null,
    val receiptDateMillis: Long? = null,
    val expectedPaymentDateMillis: Long = competencyDateMillis,
    val amountDueCents: Long = 0L,
    val amountRequestedCents: Long = 0L,
    val amountReceivedCents: Long = 0L,
    val amountPendingCents: Long = 0L,
    val distanceKm: Double = 0.0,
    val ratePerKmCents: Long = 0L,
    val tollSource: String? = null
)

data class VehicleReconciliationReport(
    val vehicleBreakdown: VehicleModeBreakdown = VehicleModeBreakdown(),
    val totalDueCents: Long = 0L,
    val pendingUnrequestedCents: Long = 0L,
    val requestedCents: Long = 0L,
    val partiallyReceivedDueCents: Long = 0L,
    val partiallyReceivedPaidCents: Long = 0L,
    val partiallyReceivedPendingCents: Long = 0L,
    val effectivelyReceivedCents: Long = 0L,
    val netPendingCents: Long = 0L,
    val kmPendingCents: Long = 0L,
    val tollPendingCents: Long = 0L,
    val kmReceivedCents: Long = 0L,
    val tollReceivedCents: Long = 0L,
    val operationalReceivableCents: Long = 0L,
    val allOpenReimbursementsPendingCents: Long = 0L,
    val totalAccountsReceivableCents: Long = 0L,
    val items: List<ReimbursementReportRow> = emptyList(),
    val weeklyCycles: List<WeeklyReimbursementCycle> = emptyList()
)

data class AdvancedFinancialReport(
    val filter: AdvancedReportFilter = AdvancedReportFilter(),
    val dre: DreReport = DreReport(),
    val incomeByCategory: List<CategoryBreakdownItem> = emptyList(),
    val expenseByCategory: List<CategoryBreakdownItem> = emptyList(),
    val evolution: EvolutionComparisonReport = EvolutionComparisonReport(),
    val balanceEvolution: BalanceEvolutionReport = BalanceEvolutionReport(),
    val projectedCashFlow: ProjectedCashFlowReport = ProjectedCashFlowReport(),
    val recurringExpenses: RecurringExpensesReport = RecurringExpensesReport(),
    val topExpenses: TopExpensesReport = TopExpensesReport(),
    val historicalIndicators: HistoricalIndicatorsReport = HistoricalIndicatorsReport(),
    val vehicleReconciliation: VehicleReconciliationReport = VehicleReconciliationReport()
)
