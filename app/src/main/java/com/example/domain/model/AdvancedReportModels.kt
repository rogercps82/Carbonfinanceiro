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
    val topLimit: TopExpensesLimit = TopExpensesLimit.TOP_10,
    val compareYearA: Int? = null,
    val compareYearB: Int? = null,
    val compareMonthNumber: Int? = null,
    val useYtdComparison: Boolean = true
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
    val netTrend: TrendDirection = TrendDirection.INSUFFICIENT_DATA,
    val yoyIsYtd: Boolean = false,
    val yoyCutoffMonth: Int? = null,
    val yoyPeriodScopeLabel: String = "Jan–Dez"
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
    val variableShareOfExpensesPercent: Float = 0f,
    val recurringTransactions: List<TransactionEntity> = emptyList(),
    val evolution: List<RecurringMonthlyPoint> = emptyList()
) {
    val hasExpenseBase: Boolean
        get() = (recurringTotalCents + variableTotalCents) > 0L

    val safeFixedShareOfExpensesPercent: Float?
        get() = if (hasExpenseBase && fixedShareOfExpensesPercent.isFinite()) fixedShareOfExpensesPercent else null

    val safeVariableShareOfExpensesPercent: Float?
        get() = if (hasExpenseBase && variableShareOfExpensesPercent.isFinite()) variableShareOfExpensesPercent else null
}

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

data class VehiclePerVehicleSummary(
    val vehicleId: String,
    val vehicleLabel: String,
    val workCents: Long = 0L,
    val personalCents: Long = 0L,
    val maintenanceCents: Long = 0L,
    val totalDistanceKm: Double = 0.0,
    val reimbursementDueCents: Long = 0L,
    val reimbursementReceivedCents: Long = 0L,
    val reimbursementPendingCents: Long = 0L,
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
    val tollSource: String? = null,
    val vehicleId: String = "",
    val vehicleLabel: String = "",
    val requestDateSourceNote: String = "",
    val receiptInstallmentCount: Int = 0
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
    val weeklyCycles: List<WeeklyReimbursementCycle> = emptyList(),
    val byVehicle: List<VehiclePerVehicleSummary> = emptyList(),
    val groupingCriterionLabel: String = "Agrupamento: competência do evento (data da viagem ou ocorrência)"
)

data class AnnualMonthBreakdownRow(
    val year: Int,
    val monthOneBased: Int,
    val monthKey: String,
    val monthLabel: String,
    val effectiveIncomeCents: Long = 0L,
    val effectiveExpenseCents: Long = 0L,
    val effectiveNetCents: Long = 0L,
    val plannedIncomeCents: Long = 0L,
    val plannedExpenseCents: Long = 0L,
    val plannedNetCents: Long = 0L,
    val periodStatus: PeriodStatus = PeriodStatus.OPEN,
    val hasActivity: Boolean = false
) {
    fun incomeFor(regime: ReportRegime): Long =
        if (regime == ReportRegime.EFFECTIVE) effectiveIncomeCents else plannedIncomeCents

    fun expenseFor(regime: ReportRegime): Long =
        if (regime == ReportRegime.EFFECTIVE) effectiveExpenseCents else plannedExpenseCents

    fun netFor(regime: ReportRegime): Long =
        if (regime == ReportRegime.EFFECTIVE) effectiveNetCents else plannedNetCents

    fun hasActivityFor(regime: ReportRegime): Boolean =
        incomeFor(regime) > 0L || expenseFor(regime) > 0L
}

data class AnnualConsolidatedReport(
    val year: Int = 2026,
    val months: List<AnnualMonthBreakdownRow> = emptyList(),
    val totalEffectiveIncomeCents: Long = 0L,
    val totalEffectiveExpenseCents: Long = 0L,
    val totalEffectiveNetCents: Long = 0L,
    val totalPlannedIncomeCents: Long = 0L,
    val totalPlannedExpenseCents: Long = 0L,
    val totalPlannedNetCents: Long = 0L,
    val bestMonth: AnnualMonthBreakdownRow? = null,
    val worstMonth: AnnualMonthBreakdownRow? = null,
    val averageMonthlyEffectiveIncomeCents: Long = 0L,
    val averageMonthlyEffectiveExpenseCents: Long = 0L,
    val averageMonthlyEffectiveNetCents: Long = 0L,
    val activeMonthsCount: Int = 0,
    val elapsedMonthsCount: Int = 12,
    val averageCriterionLabel: String = "Sem movimentações efetivas no ano.",
    val isPartialCurrentYear: Boolean = false,
    val regime: ReportRegime = ReportRegime.EFFECTIVE,
    val bestPlannedMonth: AnnualMonthBreakdownRow? = null,
    val worstPlannedMonth: AnnualMonthBreakdownRow? = null,
    val averageMonthlyPlannedIncomeCents: Long = 0L,
    val averageMonthlyPlannedExpenseCents: Long = 0L,
    val averageMonthlyPlannedNetCents: Long = 0L,
    val activePlannedMonthsCount: Int = 0,
    val plannedAverageCriterionLabel: String = "Sem movimentações previstas no ano."
) {
    fun totalIncomeFor(targetRegime: ReportRegime = regime): Long =
        if (targetRegime == ReportRegime.EFFECTIVE) totalEffectiveIncomeCents else totalPlannedIncomeCents

    fun totalExpenseFor(targetRegime: ReportRegime = regime): Long =
        if (targetRegime == ReportRegime.EFFECTIVE) totalEffectiveExpenseCents else totalPlannedExpenseCents

    fun totalNetFor(targetRegime: ReportRegime = regime): Long =
        if (targetRegime == ReportRegime.EFFECTIVE) totalEffectiveNetCents else totalPlannedNetCents

    fun bestMonthFor(targetRegime: ReportRegime = regime): AnnualMonthBreakdownRow? =
        if (targetRegime == ReportRegime.EFFECTIVE) bestMonth else bestPlannedMonth

    fun worstMonthFor(targetRegime: ReportRegime = regime): AnnualMonthBreakdownRow? =
        if (targetRegime == ReportRegime.EFFECTIVE) worstMonth else worstPlannedMonth

    fun averageMonthlyIncomeFor(targetRegime: ReportRegime = regime): Long =
        if (targetRegime == ReportRegime.EFFECTIVE) averageMonthlyEffectiveIncomeCents else averageMonthlyPlannedIncomeCents

    fun averageMonthlyExpenseFor(targetRegime: ReportRegime = regime): Long =
        if (targetRegime == ReportRegime.EFFECTIVE) averageMonthlyEffectiveExpenseCents else averageMonthlyPlannedExpenseCents

    fun averageMonthlyNetFor(targetRegime: ReportRegime = regime): Long =
        if (targetRegime == ReportRegime.EFFECTIVE) averageMonthlyEffectiveNetCents else averageMonthlyPlannedNetCents

    fun activeMonthsCountFor(targetRegime: ReportRegime = regime): Int =
        if (targetRegime == ReportRegime.EFFECTIVE) activeMonthsCount else activePlannedMonthsCount

    fun averageCriterionLabelFor(targetRegime: ReportRegime = regime): String =
        if (targetRegime == ReportRegime.EFFECTIVE) averageCriterionLabel else plannedAverageCriterionLabel
}

data class YearComparisonReport(
    val yearA: Int = 2026,
    val yearB: Int = 2025,
    val availableYears: List<Int> = emptyList(),
    val isPartialComparison: Boolean = false,
    val isYtdMode: Boolean = false,
    val ytdCutoffMonth: Int? = null,
    val criterionLabel: String = "",
    // Totals for Year A & Year B (Effective)
    val yearAEffectiveIncomeCents: Long = 0L,
    val yearBEffectiveIncomeCents: Long = 0L,
    val incomeEffectiveDiffCents: Long = 0L,
    val incomeEffectiveDiffPercent: Float? = null,
    val yearAEffectiveExpenseCents: Long = 0L,
    val yearBEffectiveExpenseCents: Long = 0L,
    val expenseEffectiveDiffCents: Long = 0L,
    val expenseEffectiveDiffPercent: Float? = null,
    val yearAEffectiveNetCents: Long = 0L,
    val yearBEffectiveNetCents: Long = 0L,
    val netEffectiveDiffCents: Long = 0L,
    val netEffectiveDiffPercent: Float? = null,
    // Totals for Year A & Year B (Planned)
    val yearAPlannedIncomeCents: Long = 0L,
    val yearBPlannedIncomeCents: Long = 0L,
    val yearAPlannedExpenseCents: Long = 0L,
    val yearBPlannedExpenseCents: Long = 0L,
    val yearAPlannedNetCents: Long = 0L,
    val yearBPlannedNetCents: Long = 0L,
    // Same month across years (e.g., Nov/2026 vs Nov/2025)
    val sameMonthNumber: Int = 1,
    val sameMonthShortName: String = "Jan",
    val sameMonthYearA: AnnualMonthBreakdownRow? = null,
    val sameMonthYearB: AnnualMonthBreakdownRow? = null,
    val sameMonthIncomeDiffCents: Long = 0L,
    val sameMonthIncomeDiffPercent: Float? = null,
    val sameMonthExpenseDiffCents: Long = 0L,
    val sameMonthExpenseDiffPercent: Float? = null,
    val sameMonthNetDiffCents: Long = 0L,
    val sameMonthNetDiffPercent: Float? = null,
    // Regime-aware and validation metadata (Rodada 2A)
    val regime: ReportRegime = ReportRegime.EFFECTIVE,
    val isSameYearInvalid: Boolean = false,
    val hasFutureYear: Boolean = false,
    val incomePlannedDiffCents: Long = 0L,
    val incomePlannedDiffPercent: Float? = null,
    val expensePlannedDiffCents: Long = 0L,
    val expensePlannedDiffPercent: Float? = null,
    val netPlannedDiffCents: Long = 0L,
    val netPlannedDiffPercent: Float? = null,
    val sameMonthPlannedIncomeDiffCents: Long = 0L,
    val sameMonthPlannedIncomeDiffPercent: Float? = null,
    val sameMonthPlannedExpenseDiffCents: Long = 0L,
    val sameMonthPlannedExpenseDiffPercent: Float? = null,
    val sameMonthPlannedNetDiffCents: Long = 0L,
    val sameMonthPlannedNetDiffPercent: Float? = null
) {
    val activeYearAIncomeCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) yearAEffectiveIncomeCents else yearAPlannedIncomeCents
    val activeYearBIncomeCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) yearBEffectiveIncomeCents else yearBPlannedIncomeCents
    val activeIncomeDiffCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) incomeEffectiveDiffCents else incomePlannedDiffCents
    val activeIncomeDiffPercent: Float?
        get() = if (regime == ReportRegime.EFFECTIVE) incomeEffectiveDiffPercent else incomePlannedDiffPercent

    val activeYearAExpenseCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) yearAEffectiveExpenseCents else yearAPlannedExpenseCents
    val activeYearBExpenseCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) yearBEffectiveExpenseCents else yearBPlannedExpenseCents
    val activeExpenseDiffCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) expenseEffectiveDiffCents else expensePlannedDiffCents
    val activeExpenseDiffPercent: Float?
        get() = if (regime == ReportRegime.EFFECTIVE) expenseEffectiveDiffPercent else expensePlannedDiffPercent

    val activeYearANetCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) yearAEffectiveNetCents else yearAPlannedNetCents
    val activeYearBNetCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) yearBEffectiveNetCents else yearBPlannedNetCents
    val activeNetDiffCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) netEffectiveDiffCents else netPlannedDiffCents
    val activeNetDiffPercent: Float?
        get() = if (regime == ReportRegime.EFFECTIVE) netEffectiveDiffPercent else netPlannedDiffPercent

    val activeSameMonthYearAIncomeCents: Long
        get() = sameMonthYearA?.incomeFor(regime) ?: 0L
    val activeSameMonthYearBIncomeCents: Long
        get() = sameMonthYearB?.incomeFor(regime) ?: 0L
    val activeSameMonthIncomeDiffCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) sameMonthIncomeDiffCents else sameMonthPlannedIncomeDiffCents
    val activeSameMonthIncomeDiffPercent: Float?
        get() = if (regime == ReportRegime.EFFECTIVE) sameMonthIncomeDiffPercent else sameMonthPlannedIncomeDiffPercent

    val activeSameMonthYearAExpenseCents: Long
        get() = sameMonthYearA?.expenseFor(regime) ?: 0L
    val activeSameMonthYearBExpenseCents: Long
        get() = sameMonthYearB?.expenseFor(regime) ?: 0L
    val activeSameMonthExpenseDiffCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) sameMonthExpenseDiffCents else sameMonthPlannedExpenseDiffCents
    val activeSameMonthExpenseDiffPercent: Float?
        get() = if (regime == ReportRegime.EFFECTIVE) sameMonthExpenseDiffPercent else sameMonthPlannedExpenseDiffPercent

    val activeSameMonthYearANetCents: Long
        get() = sameMonthYearA?.netFor(regime) ?: 0L
    val activeSameMonthYearBNetCents: Long
        get() = sameMonthYearB?.netFor(regime) ?: 0L
    val activeSameMonthNetDiffCents: Long
        get() = if (regime == ReportRegime.EFFECTIVE) sameMonthNetDiffCents else sameMonthPlannedNetDiffCents
    val activeSameMonthNetDiffPercent: Float?
        get() = if (regime == ReportRegime.EFFECTIVE) sameMonthNetDiffPercent else sameMonthPlannedNetDiffPercent
}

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
    val vehicleReconciliation: VehicleReconciliationReport = VehicleReconciliationReport(),
    val annualConsolidated: AnnualConsolidatedReport = AnnualConsolidatedReport(),
    val yearComparison: YearComparisonReport = YearComparisonReport()
)
