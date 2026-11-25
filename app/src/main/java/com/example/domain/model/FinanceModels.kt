package com.example.domain.model

import java.text.NumberFormat
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.abs

enum class TransactionType {
    INCOME,
    EXPENSE,
    TRANSFER
}

enum class TransactionStatus {
    PLANNED,
    DUE,
    PARTIALLY_SETTLED,
    SETTLED,
    CANCELLED
}

enum class RecurrenceFrequency {
    NONE,
    WEEKLY,
    MONTHLY,
    ANNUAL
}

enum class AccountType {
    CHECKING,
    SAVINGS,
    CASH,
    INVESTMENT,
    CREDIT_CARD
}

enum class VehicleCostType {
    FUEL,
    MAINTENANCE,
    TOLL,
    OPERATIONAL,
    TRIP,
    INSURANCE_TAX
}

enum class TripMode {
    WORK,
    PERSONAL
}

enum class ReimbursementStatus {
    PENDING_DUE,
    REQUESTED,
    PARTIALLY_RECEIVED,
    RECEIVED
}

enum class PeriodStatus {
    OPEN,
    RECONCILED,
    CLOSED
}

enum class ExternalSourceSystem {
    MANUAL,
    AUTOVEX_ADX,
    FUTURE_SYNC
}

enum class SyncState {
    LOCAL_ONLY,
    PENDING_SYNC,
    SYNCED
}

enum class PeriodFilterType(val labelPt: String) {
    DAILY("Diário"),
    WEEKLY("Semanal"),
    MONTHLY("Mensal"),
    ANNUAL("Anual"),
    CUSTOM("Personalizado")
}

data class FinancialPeriodFilter(
    val type: PeriodFilterType = PeriodFilterType.MONTHLY,
    val customStartMillis: Long? = null,
    val customEndMillis: Long? = null,
    val referenceMillis: Long = System.currentTimeMillis()
) {
    fun resolveRange(): Pair<Long, Long> {
        if (type == PeriodFilterType.CUSTOM && customStartMillis != null && customEndMillis != null) {
            return minOf(customStartMillis, customEndMillis) to maxOf(customStartMillis, customEndMillis)
        }
        val cal = Calendar.getInstance().apply { timeInMillis = referenceMillis }
        return when (type) {
            PeriodFilterType.DAILY -> {
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis
                cal.add(Calendar.DAY_OF_MONTH, 1)
                start to (cal.timeInMillis - 1L)
            }
            PeriodFilterType.WEEKLY -> {
                cal.set(Calendar.DAY_OF_WEEK, cal.firstDayOfWeek)
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis
                cal.add(Calendar.DAY_OF_YEAR, 7)
                start to (cal.timeInMillis - 1L)
            }
            PeriodFilterType.MONTHLY -> {
                cal.set(Calendar.DAY_OF_MONTH, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis
                cal.add(Calendar.MONTH, 1)
                start to (cal.timeInMillis - 1L)
            }
            PeriodFilterType.ANNUAL -> {
                cal.set(Calendar.DAY_OF_YEAR, 1)
                cal.set(Calendar.HOUR_OF_DAY, 0)
                cal.set(Calendar.MINUTE, 0)
                cal.set(Calendar.SECOND, 0)
                cal.set(Calendar.MILLISECOND, 0)
                val start = cal.timeInMillis
                cal.add(Calendar.YEAR, 1)
                start to (cal.timeInMillis - 1L)
            }
            PeriodFilterType.CUSTOM -> {
                val end = referenceMillis
                val start = end - (30L * 24L * 60L * 60L * 1000L)
                start to end
            }
        }
    }
}

data class CategoryBreakdownItem(
    val categoryId: String,
    val categoryName: String,
    val amountCents: Long,
    val sharePercent: Float,
    val colorHex: Long,
    val transactionCount: Int = 0,
    val effectiveAmountCents: Long = amountCents,
    val plannedAmountCents: Long = amountCents
)

data class MonthlyEvolutionPoint(
    val monthKey: String,
    val monthLabel: String,
    val incomeCents: Long,
    val expenseCents: Long,
    val netCents: Long,
    val plannedIncomeCents: Long = incomeCents,
    val plannedExpenseCents: Long = expenseCents
)

data class CashFlowPoint(
    val label: String,
    val openingBalanceCents: Long,
    val inflowsCents: Long,
    val outflowsCents: Long,
    val closingBalanceCents: Long,
    val isProjected: Boolean
)

data class WeeklyReimbursementCycle(
    val weekStartMillis: Long,
    val weekEndMillis: Long,
    val expectedPaymentDateMillis: Long,
    val weekLabel: String,
    val kmDueCents: Long = 0L,
    val kmRequestedCents: Long = 0L,
    val kmReceivedCents: Long = 0L,
    val kmPendingCents: Long = 0L,
    val tollDueCents: Long = 0L,
    val tollRequestedCents: Long = 0L,
    val tollReceivedCents: Long = 0L,
    val tollPendingCents: Long = 0L,
    val totalDueCents: Long = 0L,
    val totalRequestedCents: Long = 0L,
    val totalReceivedCents: Long = 0L,
    val totalPendingCents: Long = 0L,
    val status: ReimbursementStatus = ReimbursementStatus.PENDING_DUE,
    val isForecastOnly: Boolean = true,
    val itemCount: Int = 0,
    val reimbursementIds: List<String> = emptyList()
)

data class DashboardSummary(
    val totalAvailableBalanceCents: Long = 0L,
    val periodIncomeEffectiveCents: Long = 0L,
    val periodIncomePlannedCents: Long = 0L,
    val periodExpenseEffectiveCents: Long = 0L,
    val periodExpensePlannedCents: Long = 0L,
    val financialResultEffectiveCents: Long = 0L,
    val financialResultProjectedCents: Long = 0L,
    val accountsPayableCents: Long = 0L,
    val accountsReceivableCents: Long = 0L,
    val reimbursementInflowsEffectiveCents: Long = 0L,
    val reimbursementsPendingDueCents: Long = 0L,
    val reimbursementsRequestedCents: Long = 0L,
    val totalVehicleCostsCents: Long = 0L,
    val totalVehicleKm: Double = 0.0,
    val vehicleCostPerKmCents: Long = 0L,
    val savingsRatePercent: Float = 0f,
    val commitmentRatioPercent: Float = 0f,
    val effectiveCommitmentRatioPercent: Float = 0f,
    val expensesByCategory: List<CategoryBreakdownItem> = emptyList(),
    val plannedExpensesByCategory: List<CategoryBreakdownItem> = emptyList(),
    val monthlyEvolution: List<MonthlyEvolutionPoint> = emptyList(),
    val cashFlowTimeline: List<CashFlowPoint> = emptyList(),
    val hasDemoData: Boolean = false,
    val operationalReceivableCents: Long = 0L,
    val reimbursementPendingUnrequestedCents: Long = 0L,
    val workVehicleCostsCents: Long = 0L,
    val personalVehicleCostsCents: Long = 0L,
    val weeklyReimbursementCycles: List<WeeklyReimbursementCycle> = emptyList()
)

enum class HealthLevel(val labelPt: String) {
    NO_DATA("AGUARDANDO DADOS"),
    EXCELLENT("SAÚDE EXCELENTE"),
    HEALTHY("SAÚDE EQUILIBRADA"),
    ATTENTION("PONTO DE ATENÇÃO"),
    CRITICAL("ALERTA DE FLUXO")
}

data class HealthPillarInsight(
    val title: String,
    val metricValue: String,
    val statusLabel: String,
    val isPositive: Boolean,
    val isWarning: Boolean = false
)

data class FinancialHealthAnalysis(
    val hasSufficientData: Boolean = false,
    val score: Int = 0, // 0..100
    val level: HealthLevel = HealthLevel.NO_DATA,
    val headlineSummary: String = "Cadastre contas e lançamentos para gerar o diagnóstico real da sua saúde financeira.",
    val pillars: List<HealthPillarInsight> = emptyList(),
    val recommendations: List<String> = emptyList(),
    val topExpenseCategoryName: String? = null,
    val topExpenseCategoryShare: Float = 0f,
    val creditUtilizationPercent: Float = 0f
)

data class MonthlyControlSnapshot(
    val year: Int = 2026,
    val monthOneBased: Int = 1,
    val periodKey: String = "2026-01",
    val periodLabel: String = "Jan/26",
    val periodStatus: PeriodStatus = PeriodStatus.OPEN,
    val isCurrentOngoingMonth: Boolean = false,
    val elapsedDaysInMonth: Int = 30,
    val totalDaysInMonth: Int = 30,
    // Receitas no mês
    val incomeEffectiveCents: Long = 0L,
    val incomePlannedCents: Long = 0L,
    val incomePartiallySettledEffectiveCents: Long = 0L,
    val incomePendingCents: Long = 0L,
    val reimbursementInflowsInMonthCents: Long = 0L,
    // Despesas no mês
    val expenseEffectiveCents: Long = 0L,
    val expensePlannedCents: Long = 0L,
    val expensePartiallySettledEffectiveCents: Long = 0L,
    val expenseOverduePendingCents: Long = 0L,
    val expensePendingCents: Long = 0L,
    // Resultado do mês
    val netEffectiveCents: Long = 0L,
    val netProjectedCents: Long = 0L,
    // Pendências do mês
    val receivableInMonthCents: Long = 0L,
    val payableInMonthCents: Long = 0L,
    val pendingReimbursementsInMonthCents: Long = 0L,
    val openItemsCount: Int = 0,
    val cancelledItemsCount: Int = 0
) {
    val hasPendingItems: Boolean
        get() = openItemsCount > 0 || receivableInMonthCents > 0L || payableInMonthCents > 0L || pendingReimbursementsInMonthCents > 0L
}

data class GeneralAccumulatedSummary(
    // A. Acumulado Operacional Histórico (invariante ao mês selecionado)
    val accumulatedEffectiveIncomeCents: Long = 0L,
    val accumulatedEffectiveExpenseCents: Long = 0L,
    val accumulatedOperationalNetCents: Long = 0L,
    // B. Saldo Atual Consolidado & Globais
    val consolidatedBalanceCents: Long = 0L,
    val globalOperationalReceivableCents: Long = 0L,
    val globalPendingReimbursementsCents: Long = 0L,
    val globalAccountsReceivableCents: Long = 0L,
    val globalAccountsPayableCents: Long = 0L
)

data class MonthOverMonthComparison(
    val currentPeriodKey: String = "",
    val currentPeriodLabel: String = "",
    val previousPeriodKey: String = "",
    val previousPeriodLabel: String = "",
    val currentIncomeEffectiveCents: Long = 0L,
    val previousIncomeEffectiveCents: Long = 0L,
    val incomeDiffCents: Long = 0L,
    val incomeDiffPercent: Float? = null,
    val currentExpenseEffectiveCents: Long = 0L,
    val previousExpenseEffectiveCents: Long = 0L,
    val expenseDiffCents: Long = 0L,
    val expenseDiffPercent: Float? = null,
    val currentNetEffectiveCents: Long = 0L,
    val previousNetEffectiveCents: Long = 0L,
    val netDiffCents: Long = 0L,
    val netDiffPercent: Float? = null,
    val isPartialCurrentMonth: Boolean = false,
    val partialNotice: String? = null,
    val elapsedDaysCurrent: Int = 0,
    val totalDaysCurrent: Int = 0,
    val totalDaysPrevious: Int = 0,
    // Comparativo proporcional por dias equivalentes (MTD) quando mês atual está em andamento
    val mtdDaysCompared: Int = 0,
    val mtdCurrentIncomeCents: Long = 0L,
    val mtdPreviousIncomeCents: Long = 0L,
    val mtdIncomeDiffPercent: Float? = null,
    val mtdCurrentExpenseCents: Long = 0L,
    val mtdPreviousExpenseCents: Long = 0L,
    val mtdExpenseDiffPercent: Float? = null,
    val mtdCurrentNetCents: Long = 0L,
    val mtdPreviousNetCents: Long = 0L,
    val mtdNetDiffPercent: Float? = null
)

data class PeriodClosingSnapshot(
    val periodKey: String,
    val previousStatus: PeriodStatus,
    val newStatus: PeriodStatus,
    val snapshotTimestampMillis: Long,
    val effectiveIncomeCents: Long,
    val plannedIncomeCents: Long,
    val effectiveExpenseCents: Long,
    val plannedExpenseCents: Long,
    val netEffectiveCents: Long,
    val netProjectedCents: Long,
    val payableInMonthCents: Long,
    val receivableInMonthCents: Long,
    val pendingReimbursementsInMonthCents: Long,
    val openItemsCount: Int,
    val cancelledItemsCount: Int,
    val note: String = ""
)

data class PeriodDivergenceReport(
    val periodKey: String,
    val hasDivergence: Boolean = false,
    val snapshotTimestampMillis: Long = 0L,
    val divergenceMessages: List<String> = emptyList(),
    val incomeDeltaCents: Long = 0L,
    val expenseDeltaCents: Long = 0L,
    val netDeltaCents: Long = 0L
)

object CurrencyFormatter {
    private val ptBrLocale = Locale("pt", "BR")

    fun formatCents(cents: Long, showPositiveSign: Boolean = false): String {
        val formatter = NumberFormat.getCurrencyInstance(ptBrLocale)
        val absFormatted = formatter.format(abs(cents) / 100.0)
        return when {
            cents < 0L -> "-$absFormatted"
            cents > 0L && showPositiveSign -> "+$absFormatted"
            else -> absFormatted
        }
    }

    /**
     * Splits a formatted PT-BR monetary amount into (prefix, numeric) pairs (e.g. "R$" to "12.450,00")
     * so financial fields can justify currency symbols flush-left and digits flush-right.
     */
    fun formatCurrencyParts(cents: Long, showPositiveSign: Boolean = false): Pair<String, String> {
        val decimal = NumberFormat.getNumberInstance(ptBrLocale).apply {
            minimumFractionDigits = 2
            maximumFractionDigits = 2
        }
        val numeric = decimal.format(abs(cents) / 100.0)
        val prefix = when {
            cents < 0L -> "-R$"
            cents > 0L && showPositiveSign -> "+R$"
            else -> "R$"
        }
        return prefix to numeric
    }

    fun formatMonthKey(millis: Long): String {
        val sdf = SimpleDateFormat("yyyy-MM", Locale.US)
        return sdf.format(Date(millis))
    }

    fun formatShortDate(millis: Long): String {
        val sdf = SimpleDateFormat("dd/MM/yyyy", ptBrLocale)
        return sdf.format(Date(millis))
    }

    fun formatDayMonth(millis: Long): String {
        val sdf = SimpleDateFormat("dd/MM", ptBrLocale)
        return sdf.format(Date(millis))
    }

    fun formatMonthLabel(monthKey: String): String {
        val parts = monthKey.split("-")
        if (parts.size != 2) return monthKey
        val monthIdx = parts[1].toIntOrNull() ?: return monthKey
        val names = listOf("", "Jan", "Fev", "Mar", "Abr", "Mai", "Jun", "Jul", "Ago", "Set", "Out", "Nov", "Dez")
        val shortName = names.getOrElse(monthIdx) { parts[1] }
        return "$shortName/${parts[0].takeLast(2)}"
    }
}
