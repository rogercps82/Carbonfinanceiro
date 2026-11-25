package com.example.domain.rules

import com.example.data.local.AccountEntity
import com.example.data.local.CategoryEntity
import com.example.data.local.FinancialPeriodEntity
import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEntity
import com.example.data.local.VehicleEventEntity
import com.example.data.local.AuditLogEntity
import com.example.domain.model.AccountType
import com.example.domain.model.AuditLogFormatter
import com.example.domain.model.CashFlowPoint
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.DashboardSummary
import com.example.domain.model.FinancialHealthAnalysis
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.GeneralAccumulatedSummary
import com.example.domain.model.HealthLevel
import com.example.domain.model.HealthPillarInsight
import com.example.domain.model.MonthOverMonthComparison
import com.example.domain.model.MonthlyControlSnapshot
import com.example.domain.model.MonthlyEvolutionPoint
import com.example.domain.model.PeriodClosingSnapshot
import com.example.domain.model.PeriodDivergenceReport
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.model.WeeklyReimbursementCycle
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.Calendar
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToLong

sealed class ValidationResult {
    data object Valid : ValidationResult()
    data class Invalid(val reasons: List<String>) : ValidationResult()
}

sealed class PeriodGuardResult {
    data object Allowed : PeriodGuardResult()
    data class RequiresManualResolution(
        val periodKey: String,
        val periodStatus: PeriodStatus,
        val reason: String
    ) : PeriodGuardResult()
}

sealed class DeduplicationResult {
    data object Unique : DeduplicationResult()
    data class DuplicateDetected(
        val fingerprint: String,
        val existingRecordId: String,
        val reason: String
    ) : DeduplicationResult()
}

/**
 * Pure, deterministic business rules engine enforcing VexFin's core financial consistency guarantees:
 * 1. Planned vs Due vs Effectively Settled cash flow separation
 * 2. Work vs Personal trip reimbursement rules & anti-double-counting in revenue + reimbursement
 * 3. Anti-duplication for maintenance, tolls (preserving original source), and legacy records
 * 4. Closed/Reconciled period lock protection requiring manual conflict resolution
 */
object FinancialRulesEngine {

    /**
     * Canonical date used by period filters and cash-flow reports:
     * settlement date when settled, otherwise due date, otherwise competency date.
     */
    fun effectiveDateMillis(tx: TransactionEntity): Long =
        tx.settlementDateMillis ?: tx.dueDateMillis ?: tx.competencyDateMillis

    /**
     * Guards against duplicate imported transactions (same externalSource + externalRecordId)
     * and accidental rapid duplicate manual submissions within [duplicateWindowMillis].
     */
    fun checkTransactionDuplicate(
        candidate: TransactionEntity,
        existingTransactions: List<TransactionEntity>,
        duplicateWindowMillis: Long = 60_000L,
        excludeTransactionId: String? = null
    ): DeduplicationResult {
        val active = existingTransactions.filter {
            it.status != TransactionStatus.CANCELLED &&
                (excludeTransactionId == null || it.id != excludeTransactionId)
        }

        if (!candidate.externalRecordId.isNullOrBlank()) {
            val extKey = candidate.externalRecordId.trim().uppercase()
            val extMatch = active.firstOrNull {
                it.externalSource == candidate.externalSource &&
                    it.externalRecordId?.trim()?.uppercase() == extKey
            }
            if (extMatch != null) {
                return DeduplicationResult.DuplicateDetected(
                    fingerprint = "TX_EXT:${candidate.externalSource.name}:$extKey",
                    existingRecordId = extMatch.id,
                    reason = "Lançamento externo '${candidate.externalRecordId}' já registrado — duplicidade bloqueada."
                )
            }
        }

        val candidateTitle = candidate.title.trim().lowercase()
        val candidateDayBucket = candidate.competencyDateMillis / (24L * 60L * 60L * 1000L)
        val rapidMatch = active.firstOrNull { existing ->
            val existingDayBucket = existing.competencyDateMillis / (24L * 60L * 60L * 1000L)
            existing.type == candidate.type &&
                existing.accountId == candidate.accountId &&
                existing.destinationAccountId == candidate.destinationAccountId &&
                existing.categoryId == candidate.categoryId &&
                existing.plannedAmountCents == candidate.plannedAmountCents &&
                existing.installmentTotal == candidate.installmentTotal &&
                existingDayBucket == candidateDayBucket &&
                existing.title.trim().lowercase() == candidateTitle &&
                kotlin.math.abs(existing.createdAtMillis - candidate.createdAtMillis) <= duplicateWindowMillis
        }

        return if (rapidMatch != null) {
            DeduplicationResult.DuplicateDetected(
                fingerprint = "TX_SEM:${candidate.type.name}:${candidate.accountId}:$candidateDayBucket:${candidate.plannedAmountCents}:$candidateTitle",
                existingRecordId = rapidMatch.id,
                reason = "Lançamento idêntico já registrado há instantes — duplicidade bloqueada."
            )
        } else {
            DeduplicationResult.Unique
        }
    }

    fun validateTransaction(
        title: String,
        plannedAmountCents: Long,
        effectiveAmountCents: Long,
        installments: Int,
        status: TransactionStatus
    ): ValidationResult {
        val errors = mutableListOf<String>()
        if (title.isBlank()) {
            errors.add("Descrição do lançamento é obrigatória.")
        }
        if (plannedAmountCents <= 0L) {
            errors.add("O valor previsto deve ser maior que zero.")
        }
        if (effectiveAmountCents < 0L) {
            errors.add("O valor efetivado não pode ser negativo.")
        }
        if (effectiveAmountCents > plannedAmountCents && status == TransactionStatus.PARTIALLY_SETTLED) {
            errors.add("Recebimento/pagamento parcial não pode exceder o valor previsto.")
        }
        if (installments !in 1..120) {
            errors.add("Número de parcelas deve estar entre 1 e 120.")
        }
        return if (errors.isEmpty()) ValidationResult.Valid else ValidationResult.Invalid(errors)
    }

    /**
     * Checks if a transaction date falls inside a CLOSED or RECONCILED financial period.
     * Prevents silent overwrites of protected periods.
     */
    fun checkPeriodProtection(
        targetDateMillis: Long,
        periods: List<FinancialPeriodEntity>,
        manualOverrideApproved: Boolean = false
    ): PeriodGuardResult {
        if (manualOverrideApproved) return PeriodGuardResult.Allowed
        val key = CurrencyFormatter.formatMonthKey(targetDateMillis)
        val matched = periods.firstOrNull { it.periodKey == key }
            ?: return PeriodGuardResult.Allowed

        return when (matched.status) {
            PeriodStatus.OPEN -> PeriodGuardResult.Allowed
            PeriodStatus.RECONCILED, PeriodStatus.CLOSED -> PeriodGuardResult.RequiresManualResolution(
                periodKey = matched.periodKey,
                periodStatus = matched.status,
                reason = "O período ${CurrencyFormatter.formatMonthLabel(matched.periodKey)} está ${
                    if (matched.status == PeriodStatus.CLOSED) "FECHADO" else "CONCILIADO"
                }. Alterações exigem resolução manual explícita."
            )
        }
    }

    /**
     * Reimbursement business rule:
     * - WORK trips generate reimbursement = distanceKm * ratePerKmCents using BigDecimal HALF_UP.
     * - PERSONAL trips NEVER generate reimbursement (returns 0L).
     */
    fun calculateReimbursementDueCents(
        tripMode: TripMode,
        distanceKm: Double,
        ratePerKmCents: Long
    ): Long {
        if (tripMode == TripMode.PERSONAL) return 0L
        if (distanceKm <= 0.0 || ratePerKmCents <= 0L) return 0L
        return BigDecimal.valueOf(distanceKm)
            .multiply(BigDecimal.valueOf(ratePerKmCents))
            .setScale(0, RoundingMode.HALF_UP)
            .toLong()
    }

    /**
     * Mandatory rule (Section 14): Vehicle maintenance represents operational cost ONLY and
     * NEVER generates reimbursements, receivables, revenue, or payout forecasts.
     */
    fun isReimbursableVehicleCostType(costType: VehicleCostType): Boolean =
        costType != VehicleCostType.MAINTENANCE &&
            (costType == VehicleCostType.TRIP || costType == VehicleCostType.TOLL)

    /**
     * Resolves reimbursement lifecycle state from separate Due, Requested, and Received counters.
     */
    fun resolveReimbursementStatus(
        amountDueCents: Long,
        amountRequestedCents: Long,
        amountReceivedCents: Long
    ): ReimbursementStatus = when {
        amountReceivedCents >= amountDueCents && amountDueCents > 0L -> ReimbursementStatus.RECEIVED
        amountReceivedCents > 0L -> ReimbursementStatus.PARTIALLY_RECEIVED
        amountRequestedCents > 0L -> ReimbursementStatus.REQUESTED
        else -> ReimbursementStatus.PENDING_DUE
    }

    /**
     * Generates a deterministic deduplication key for vehicle events (Maintenance, Tolls, Fuel)
     * so imported events or legacy aggregated fields can never be duplicated.
     */
    fun buildVehicleEventFingerprint(
        vehicleId: String,
        costType: VehicleCostType,
        eventDateMillis: Long,
        totalAmountCents: Long,
        externalRecordId: String?,
        tollSource: String?
    ): String {
        if (!externalRecordId.isNullOrBlank()) {
            return "EXT:${costType.name}:${externalRecordId.trim().uppercase()}"
        }
        val dayBucket = eventDateMillis / (24L * 60L * 60L * 1000L)
        val sourceToken = tollSource?.trim()?.uppercase().orEmpty()
        return "SEM:${vehicleId}:${costType.name}:${dayBucket}:${totalAmountCents}:${sourceToken}"
    }

    /**
     * Verifies anti-duplication rules for maintenance, tolls, and legacy/historical records.
     */
    fun checkVehicleEventDuplicate(
        candidate: VehicleEventEntity,
        existingEvents: List<VehicleEventEntity>
    ): DeduplicationResult {
        if (candidate.isLegacyAggregated) {
            val existingSameDay = existingEvents.firstOrNull {
                it.vehicleId == candidate.vehicleId &&
                    it.costType == candidate.costType &&
                    it.totalAmountCents == candidate.totalAmountCents &&
                    !it.isLegacyAggregated
            }
            if (existingSameDay != null) {
                return DeduplicationResult.DuplicateDetected(
                    fingerprint = "LEGACY:${existingSameDay.id}",
                    existingRecordId = existingSameDay.id,
                    reason = "Valor histórico/legado já representado em lançamento detalhado."
                )
            }
        }

        val candidateFp = buildVehicleEventFingerprint(
            vehicleId = candidate.vehicleId,
            costType = candidate.costType,
            eventDateMillis = candidate.eventDateMillis,
            totalAmountCents = candidate.totalAmountCents,
            externalRecordId = candidate.externalRecordId,
            tollSource = candidate.tollSource
        )

        val matched = existingEvents.firstOrNull { existing ->
            val existingFp = buildVehicleEventFingerprint(
                vehicleId = existing.vehicleId,
                costType = existing.costType,
                eventDateMillis = existing.eventDateMillis,
                totalAmountCents = existing.totalAmountCents,
                externalRecordId = existing.externalRecordId,
                tollSource = existing.tollSource
            )
            existingFp == candidateFp ||
                (!candidate.externalRecordId.isNullOrBlank() &&
                    existing.externalRecordId == candidate.externalRecordId)
        }

        return if (matched != null) {
            DeduplicationResult.DuplicateDetected(
                fingerprint = candidateFp,
                existingRecordId = matched.id,
                reason = when (candidate.costType) {
                    VehicleCostType.MAINTENANCE -> "Manutenção já registrada — duplicidade bloqueada."
                    VehicleCostType.TOLL -> "Pedágio já importado da fonte '${candidate.tollSource ?: "original"}'."
                    else -> "Registro veicular duplicado detectado."
                }
            )
        } else {
            DeduplicationResult.Unique
        }
    }

    /**
     * Computes the exact DashboardSummary for the selected period while respecting:
     * - Liquid available balance across non-credit-card accounts using effective cash movements
     * - Clear distinction between planned, due, and effective income/expense
     * - Zero double-counting of reimbursement inflows (transactions with reimbursementId != null
     *   count inside cash flow & reimbursement inflows, NEVER duplicated on top of regular income)
     */
    fun computeDashboardSummary(
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        reimbursements: List<ReimbursementEntity>,
        filter: FinancialPeriodFilter
    ): DashboardSummary {
        val (rangeStart, rangeEnd) = filter.resolveRange()
        val activeTransactions = transactions.filter { it.status != TransactionStatus.CANCELLED }

        // 1. Total available liquid balance across bank/cash/investment accounts
        val liquidAccountIds = accounts
            .filter { it.type != AccountType.CREDIT_CARD }
            .map { it.id }
            .toSet()

        val initialLiquidBalance = accounts
            .filter { it.type != AccountType.CREDIT_CARD }
            .sumOf { it.initialBalanceCents }

        var netEffectiveMovements = 0L
        for (tx in activeTransactions) {
            val settledAmount = tx.effectiveAmountCents
            if (settledAmount <= 0L) continue
            when (tx.type) {
                TransactionType.INCOME -> {
                    if (tx.accountId in liquidAccountIds) netEffectiveMovements += settledAmount
                }
                TransactionType.EXPENSE -> {
                    if (tx.accountId in liquidAccountIds) netEffectiveMovements -= settledAmount
                }
                TransactionType.TRANSFER -> {
                    if (tx.accountId in liquidAccountIds) netEffectiveMovements -= settledAmount
                    if (tx.destinationAccountId in liquidAccountIds) netEffectiveMovements += settledAmount
                }
            }
        }
        val totalAvailableBalance = initialLiquidBalance + netEffectiveMovements

        // 2. Period-filtered transactions
        val periodTx = activeTransactions.filter { tx ->
            effectiveDateMillis(tx) in rangeStart..rangeEnd
        }

        // Separate regular incomes vs reimbursement inflows to guarantee ZERO double-counting
        val periodIncomes = periodTx.filter { it.type == TransactionType.INCOME }
        val periodReimbursementInflows = periodIncomes.filter { !it.reimbursementId.isNullOrBlank() }
        val periodRegularIncomes = periodIncomes.filter { it.reimbursementId.isNullOrBlank() }

        // Total effective cash inflows = regular incomes + received reimbursements (each counted exactly once)
        val periodIncomeEffective = periodRegularIncomes.sumOf { it.effectiveAmountCents } +
            periodReimbursementInflows.sumOf { it.effectiveAmountCents }
        val periodIncomePlanned = periodIncomes.sumOf { it.plannedAmountCents }

        val periodExpenses = periodTx.filter { it.type == TransactionType.EXPENSE }
        val periodExpenseEffective = periodExpenses.sumOf { it.effectiveAmountCents }
        val periodExpensePlanned = periodExpenses.sumOf { it.plannedAmountCents }

        val financialResultEffective = periodIncomeEffective - periodExpenseEffective
        val financialResultProjected = periodIncomePlanned - periodExpensePlanned

        // 3. Accounts Payable & Receivable (remaining unpaid/unreceived planned balance)
        // Exclude INCOME transactions already linked to a ReimbursementEntity (reimbursementId != null)
        // so PARTIALLY_RECEIVED reimbursements with a PARTIALLY_SETTLED TransactionEntity are NEVER double-counted.
        val accountsPayable = activeTransactions
            .filter { it.type == TransactionType.EXPENSE }
            .filter { it.status == TransactionStatus.PLANNED || it.status == TransactionStatus.DUE || it.status == TransactionStatus.PARTIALLY_SETTLED }
            .sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }

        val operationalReceivableCents = activeTransactions
            .filter { it.type == TransactionType.INCOME && it.reimbursementId.isNullOrBlank() }
            .filter { it.status == TransactionStatus.PLANNED || it.status == TransactionStatus.DUE || it.status == TransactionStatus.PARTIALLY_SETTLED }
            .sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }

        // 4. Expenses by Category — strictly separated into Effective (cash) and Planned (budgeted)
        // Guarantees expensesByCategory.sumOf { it.amountCents } == periodExpenseEffective
        // and plannedExpensesByCategory.sumOf { it.amountCents } == periodExpensePlanned
        val categoryMap = categories.associateBy { it.id }
        val expensesGroupedByCategory = periodExpenses.groupBy { it.categoryId }

        val effectiveCategoryTotals = expensesGroupedByCategory
            .mapValues { (_, list) -> list.sumOf { it.effectiveAmountCents } }
            .filterValues { it > 0L }
        val totalCategorizedEffective = effectiveCategoryTotals.values.sum().coerceAtLeast(1L)
        val expensesByCategory = effectiveCategoryTotals.entries
            .sortedByDescending { it.value }
            .map { (catId, amount) ->
                val cat = categoryMap[catId]
                val list = expensesGroupedByCategory[catId].orEmpty()
                val effectiveCount = list.count { it.effectiveAmountCents > 0L }
                CategoryBreakdownItem(
                    categoryId = catId,
                    categoryName = cat?.name ?: "Outros",
                    amountCents = amount,
                    sharePercent = (amount.toFloat() / totalCategorizedEffective.toFloat()) * 100f,
                    colorHex = cat?.colorHex ?: 0xFFFF4557,
                    transactionCount = effectiveCount,
                    effectiveAmountCents = amount,
                    plannedAmountCents = list.sumOf { it.plannedAmountCents }
                )
            }

        val plannedCategoryTotals = expensesGroupedByCategory
            .mapValues { (_, list) -> list.sumOf { it.plannedAmountCents } }
            .filterValues { it > 0L }
        val totalCategorizedPlanned = plannedCategoryTotals.values.sum().coerceAtLeast(1L)
        val plannedExpensesByCategory = plannedCategoryTotals.entries
            .sortedByDescending { it.value }
            .map { (catId, amount) ->
                val cat = categoryMap[catId]
                val list = expensesGroupedByCategory[catId].orEmpty()
                CategoryBreakdownItem(
                    categoryId = catId,
                    categoryName = cat?.name ?: "Outros",
                    amountCents = amount,
                    sharePercent = (amount.toFloat() / totalCategorizedPlanned.toFloat()) * 100f,
                    colorHex = cat?.colorHex ?: 0xFFFF4557,
                    transactionCount = list.size,
                    effectiveAmountCents = list.sumOf { it.effectiveAmountCents },
                    plannedAmountCents = amount
                )
            }

        // 5. Monthly Evolution (last 6 months up to reference date — strictly separating effective vs planned)
        val monthlyEvolution = buildMonthlyEvolution(activeTransactions, filter.referenceMillis)

        // 6. Cash Flow Timeline (true liquid-account opening balance, period liquid flows, and period-scoped projections)
        val cashFlowTimeline = buildCashFlowTimeline(
            initialLiquidBalanceCents = initialLiquidBalance,
            liquidAccountIds = liquidAccountIds,
            activeTransactions = activeTransactions,
            rangeStart = rangeStart,
            rangeEnd = rangeEnd
        )

        // 7. Reimbursements & Vehicle Operational Costs (separated between WORK and PERSONAL)
        val periodVehicleEvents = vehicleEvents.filter {
            !it.isLegacyAggregated && it.eventDateMillis in rangeStart..rangeEnd
        }
        val workVehicleCosts = periodVehicleEvents
            .filter { it.tripMode == TripMode.WORK }
            .sumOf { it.totalAmountCents }
        val personalVehicleCosts = periodVehicleEvents
            .filter { it.tripMode == TripMode.PERSONAL }
            .sumOf { it.totalAmountCents }
        val totalVehicleCosts = workVehicleCosts + personalVehicleCosts
        val totalVehicleKm = periodVehicleEvents.sumOf { it.distanceKm }
        val costPerKmCents = if (totalVehicleKm > 0.0) {
            (totalVehicleCosts / totalVehicleKm).roundToLong()
        } else {
            0L
        }

        val reimbursementsPendingDue = reimbursements.sumOf {
            (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L)
        }
        val reimbursementPendingUnrequested = reimbursements
            .filter { it.status == ReimbursementStatus.PENDING_DUE }
            .sumOf { (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L) }
        val reimbursementsRequested = reimbursements
            .filter { it.status == ReimbursementStatus.REQUESTED || it.status == ReimbursementStatus.PARTIALLY_RECEIVED }
            .sumOf { (it.amountRequestedCents - it.amountReceivedCents).coerceAtLeast(0L) }

        // Total Accounts Receivable = operational non-reimbursement receivables + net pending reimbursements (counted ONCE)
        val accountsReceivable = operationalReceivableCents + reimbursementsPendingDue

        val weeklyReimbursementCycles = computeWeeklyReimbursementCycles(
            reimbursements = reimbursements,
            vehicleEvents = vehicleEvents
        )

        val savingsRate = if (periodIncomeEffective > 0L) {
            ((periodIncomeEffective - periodExpenseEffective).toFloat() / periodIncomeEffective.toFloat()) * 100f
        } else {
            0f
        }
        val effectiveCommitmentRatio = if (periodIncomeEffective > 0L) {
            (periodExpenseEffective.toFloat() / periodIncomeEffective.toFloat()) * 100f
        } else {
            0f
        }
        val commitmentRatio = if (periodIncomePlanned > 0L) {
            (periodExpensePlanned.toFloat() / periodIncomePlanned.toFloat()) * 100f
        } else {
            effectiveCommitmentRatio
        }

        return DashboardSummary(
            totalAvailableBalanceCents = totalAvailableBalance,
            periodIncomeEffectiveCents = periodIncomeEffective,
            periodIncomePlannedCents = periodIncomePlanned,
            periodExpenseEffectiveCents = periodExpenseEffective,
            periodExpensePlannedCents = periodExpensePlanned,
            financialResultEffectiveCents = financialResultEffective,
            financialResultProjectedCents = financialResultProjected,
            accountsPayableCents = accountsPayable,
            accountsReceivableCents = accountsReceivable,
            reimbursementInflowsEffectiveCents = periodReimbursementInflows.sumOf { it.effectiveAmountCents },
            reimbursementsPendingDueCents = reimbursementsPendingDue,
            reimbursementsRequestedCents = reimbursementsRequested,
            totalVehicleCostsCents = totalVehicleCosts,
            totalVehicleKm = totalVehicleKm,
            vehicleCostPerKmCents = costPerKmCents,
            savingsRatePercent = savingsRate,
            commitmentRatioPercent = commitmentRatio,
            effectiveCommitmentRatioPercent = effectiveCommitmentRatio,
            expensesByCategory = expensesByCategory,
            plannedExpensesByCategory = plannedExpensesByCategory,
            monthlyEvolution = monthlyEvolution,
            cashFlowTimeline = cashFlowTimeline,
            hasDemoData = transactions.any { it.isDemoData } || accounts.any { it.isDemoData },
            operationalReceivableCents = operationalReceivableCents,
            reimbursementPendingUnrequestedCents = reimbursementPendingUnrequested,
            workVehicleCostsCents = workVehicleCosts,
            personalVehicleCostsCents = personalVehicleCosts,
            weeklyReimbursementCycles = weeklyReimbursementCycles
        )
    }

    /**
     * Resolves the canonical Weekly Reimbursement Cycle window for any event timestamp:
     * - Reference week: Monday 00:00:00.000 through Sunday 23:59:59.999
     * - Expected payment date: Friday of the following week (12:00:00.000)
     */
    fun resolveWeeklyCycleWindow(eventMillis: Long): Triple<Long, Long, Long> {
        val cal = Calendar.getInstance().apply {
            timeInMillis = eventMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val dayOfWeek = cal.get(Calendar.DAY_OF_WEEK)
        val daysSinceMonday = when (dayOfWeek) {
            Calendar.MONDAY -> 0
            Calendar.TUESDAY -> 1
            Calendar.WEDNESDAY -> 2
            Calendar.THURSDAY -> 3
            Calendar.FRIDAY -> 4
            Calendar.SATURDAY -> 5
            Calendar.SUNDAY -> 6
            else -> 0
        }
        cal.add(Calendar.DAY_OF_MONTH, -daysSinceMonday)
        val weekStart = cal.timeInMillis

        val endCal = (cal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_MONTH, 7)
            add(Calendar.MILLISECOND, -1)
        }
        val weekEnd = endCal.timeInMillis

        val payCal = (cal.clone() as Calendar).apply {
            add(Calendar.DAY_OF_MONTH, 11) // Monday + 11 days = following week's Friday
            set(Calendar.HOUR_OF_DAY, 12)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        return Triple(weekStart, weekEnd, payCal.timeInMillis)
    }

    /**
     * Groups KM and Toll reimbursements into independent Weekly Cycles (Monday-Sunday -> following Friday).
     * Forecasted payment on Friday never represents effective cash inflow until actually received.
     */
    fun computeWeeklyReimbursementCycles(
        reimbursements: List<ReimbursementEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        referenceDateOverrides: Map<String, Long> = emptyMap(),
        receivedCentsOverrides: Map<String, Long> = emptyMap()
    ): List<WeeklyReimbursementCycle> {
        if (reimbursements.isEmpty()) return emptyList()
        val eventsById = vehicleEvents.associateBy { it.id }

        data class Bucket(
            val weekStart: Long,
            val weekEnd: Long,
            val expectedPay: Long,
            val items: MutableList<ReimbursementEntity> = mutableListOf()
        )

        val buckets = linkedMapOf<Long, Bucket>()
        for (reimb in reimbursements) {
            val refMillis = referenceDateOverrides[reimb.id]
                ?: eventsById[reimb.vehicleEventId]?.eventDateMillis
                ?: reimb.createdAtMillis
            val (weekStart, weekEnd, expectedPay) = resolveWeeklyCycleWindow(refMillis)
            val bucket = buckets.getOrPut(weekStart) { Bucket(weekStart, weekEnd, expectedPay) }
            bucket.items.add(reimb)
        }

        return buckets.values
            .sortedBy { it.weekStart }
            .map { b ->
                var kmDue = 0L
                var kmReq = 0L
                var kmRec = 0L
                var tollDue = 0L
                var tollReq = 0L
                var tollRec = 0L

                for (r in b.items) {
                    val ev = eventsById[r.vehicleEventId]
                    val isKm = (r.distanceKm > 0.0 || r.ratePerKmCents > 0L) &&
                        !r.id.startsWith("reimb_toll_adx_") &&
                        ev?.costType != VehicleCostType.TOLL
                    val effectiveReceived = receivedCentsOverrides[r.id] ?: r.amountReceivedCents
                    if (isKm) {
                        kmDue += r.amountDueCents
                        kmReq += r.amountRequestedCents
                        kmRec += effectiveReceived
                    } else {
                        tollDue += r.amountDueCents
                        tollReq += r.amountRequestedCents
                        tollRec += effectiveReceived
                    }
                }
                val kmPending = (kmDue - kmRec).coerceAtLeast(0L)
                val tollPending = (tollDue - tollRec).coerceAtLeast(0L)
                val totalDue = kmDue + tollDue
                val totalReq = kmReq + tollReq
                val totalRec = kmRec + tollRec
                val totalPending = (totalDue - totalRec).coerceAtLeast(0L)

                val weekStatus = resolveReimbursementStatus(
                    amountDueCents = totalDue,
                    amountRequestedCents = totalReq,
                    amountReceivedCents = totalRec
                )
                val label = "${CurrencyFormatter.formatDayMonth(b.weekStart)} – ${CurrencyFormatter.formatShortDate(b.weekEnd)}"

                WeeklyReimbursementCycle(
                    weekStartMillis = b.weekStart,
                    weekEndMillis = b.weekEnd,
                    expectedPaymentDateMillis = b.expectedPay,
                    weekLabel = label,
                    kmDueCents = kmDue,
                    kmRequestedCents = kmReq,
                    kmReceivedCents = kmRec,
                    kmPendingCents = kmPending,
                    tollDueCents = tollDue,
                    tollRequestedCents = tollReq,
                    tollReceivedCents = tollRec,
                    tollPendingCents = tollPending,
                    totalDueCents = totalDue,
                    totalRequestedCents = totalReq,
                    totalReceivedCents = totalRec,
                    totalPendingCents = totalPending,
                    status = weekStatus,
                    isForecastOnly = totalRec == 0L && totalPending > 0L,
                    itemCount = b.items.size,
                    reimbursementIds = b.items.map { it.id }
                )
            }
    }

    /**
     * Calculates current balance of a specific account (or net open invoice balance for Credit Cards,
     * deducting bill payment transfers and card refunds so paid invoices never remain inflated).
     */
    fun computeAccountBalanceCents(
        account: AccountEntity,
        transactions: List<TransactionEntity>
    ): Long {
        val active = transactions.filter { it.status != TransactionStatus.CANCELLED }
        if (account.type == AccountType.CREDIT_CARD) {
            val charges = active
                .filter { it.accountId == account.id && it.type == TransactionType.EXPENSE }
                .sumOf { if (it.effectiveAmountCents > 0L) it.effectiveAmountCents else it.plannedAmountCents }
            val billPayments = active
                .filter { it.type == TransactionType.TRANSFER && it.destinationAccountId == account.id }
                .sumOf { it.effectiveAmountCents }
            val refunds = active
                .filter { it.type == TransactionType.INCOME && it.accountId == account.id }
                .sumOf { it.effectiveAmountCents }
            return (charges - billPayments - refunds).coerceAtLeast(0L)
        }
        var balance = account.initialBalanceCents
        for (tx in active) {
            val amt = tx.effectiveAmountCents
            if (amt <= 0L) continue
            when (tx.type) {
                TransactionType.INCOME -> if (tx.accountId == account.id) balance += amt
                TransactionType.EXPENSE -> if (tx.accountId == account.id) balance -= amt
                TransactionType.TRANSFER -> {
                    if (tx.accountId == account.id) balance -= amt
                    if (tx.destinationAccountId == account.id) balance += amt
                }
            }
        }
        return balance
    }

    /**
     * Returns non-cancelled expense transactions matching [categoryId] within the active
     * [filter] period range, ordered from most recent to oldest.
     * When [effectiveOnly] is true (default), matches [DashboardSummary.expensesByCategory] 1:1.
     */
    fun getExpensesForCategoryInPeriod(
        transactions: List<TransactionEntity>,
        categoryId: String,
        filter: FinancialPeriodFilter,
        effectiveOnly: Boolean = true
    ): List<TransactionEntity> {
        val (rangeStart, rangeEnd) = filter.resolveRange()
        return transactions
            .filter { it.status != TransactionStatus.CANCELLED }
            .filter { it.type == TransactionType.EXPENSE && it.categoryId == categoryId }
            .filter { if (effectiveOnly) it.effectiveAmountCents > 0L else it.plannedAmountCents > 0L }
            .filter { tx -> effectiveDateMillis(tx) in rangeStart..rangeEnd }
            .sortedByDescending { effectiveDateMillis(it) }
    }

    private fun buildMonthlyEvolution(
        transactions: List<TransactionEntity>,
        referenceMillis: Long
    ): List<MonthlyEvolutionPoint> {
        val cal = Calendar.getInstance().apply { timeInMillis = referenceMillis }
        cal.set(Calendar.DAY_OF_MONTH, 1)
        val monthKeys = (5 downTo 0).map { offset ->
            val c = (cal.clone() as Calendar).apply { add(Calendar.MONTH, -offset) }
            CurrencyFormatter.formatMonthKey(c.timeInMillis)
        }
        val grouped = transactions.groupBy { CurrencyFormatter.formatMonthKey(effectiveDateMillis(it)) }
        return monthKeys.map { key ->
            val txs = grouped[key].orEmpty()
            val incomes = txs.filter { it.type == TransactionType.INCOME }
            val expenses = txs.filter { it.type == TransactionType.EXPENSE }
            val incEffective = incomes.sumOf { it.effectiveAmountCents }
            val expEffective = expenses.sumOf { it.effectiveAmountCents }
            val incPlanned = incomes.sumOf { it.plannedAmountCents }
            val expPlanned = expenses.sumOf { it.plannedAmountCents }
            MonthlyEvolutionPoint(
                monthKey = key,
                monthLabel = CurrencyFormatter.formatMonthLabel(key),
                incomeCents = incEffective,
                expenseCents = expEffective,
                netCents = incEffective - expEffective,
                plannedIncomeCents = incPlanned,
                plannedExpenseCents = expPlanned
            )
        }
    }

    /**
     * Reconstructs exact liquid cash-flow trajectory for the selected period:
     * - Opening balance = initial liquid balance + all effective liquid movements before [rangeStart]
     * - Effective closing = opening + period liquid inflows - period liquid outflows (credit card
     *   purchases do not distort liquid cash; card bill payment transfers out of liquid accounts do)
     * - Receivables & Payables = period-scoped open planned/partial amounts on liquid accounts
     */
    private fun buildCashFlowTimeline(
        initialLiquidBalanceCents: Long,
        liquidAccountIds: Set<String>,
        activeTransactions: List<TransactionEntity>,
        rangeStart: Long,
        rangeEnd: Long
    ): List<CashFlowPoint> {
        var movementsBeforePeriod = 0L
        var periodLiquidInflows = 0L
        var periodLiquidOutflows = 0L
        var periodLiquidReceivables = 0L
        var periodLiquidPayables = 0L

        for (tx in activeTransactions) {
            val txDate = effectiveDateMillis(tx)
            val settled = tx.effectiveAmountCents

            if (settled > 0L) {
                val netLiquidDelta = when (tx.type) {
                    TransactionType.INCOME -> if (tx.accountId in liquidAccountIds) settled else 0L
                    TransactionType.EXPENSE -> if (tx.accountId in liquidAccountIds) -settled else 0L
                    TransactionType.TRANSFER -> {
                        val outDelta = if (tx.accountId in liquidAccountIds) -settled else 0L
                        val inDelta = if (tx.destinationAccountId in liquidAccountIds) settled else 0L
                        outDelta + inDelta
                    }
                }
                when {
                    txDate < rangeStart -> movementsBeforePeriod += netLiquidDelta
                    txDate in rangeStart..rangeEnd -> {
                        if (netLiquidDelta > 0L) {
                            periodLiquidInflows += netLiquidDelta
                        } else if (netLiquidDelta < 0L) {
                            periodLiquidOutflows += -netLiquidDelta
                        }
                    }
                }
            }

            val isOpenStatus = tx.status == TransactionStatus.PLANNED ||
                tx.status == TransactionStatus.DUE ||
                tx.status == TransactionStatus.PARTIALLY_SETTLED
            if (isOpenStatus && txDate in rangeStart..rangeEnd && tx.accountId in liquidAccountIds) {
                val remaining = (tx.plannedAmountCents - tx.effectiveAmountCents).coerceAtLeast(0L)
                if (remaining > 0L) {
                    when (tx.type) {
                        TransactionType.INCOME -> periodLiquidReceivables += remaining
                        TransactionType.EXPENSE -> periodLiquidPayables += remaining
                        TransactionType.TRANSFER -> Unit
                    }
                }
            }
        }

        val opening = initialLiquidBalanceCents + movementsBeforePeriod
        val effectiveClosing = opening + periodLiquidInflows - periodLiquidOutflows
        val afterReceivables = effectiveClosing + periodLiquidReceivables
        val projectedFinal = afterReceivables - periodLiquidPayables

        return listOf(
            CashFlowPoint(
                label = "Inicial",
                openingBalanceCents = opening,
                inflowsCents = 0L,
                outflowsCents = 0L,
                closingBalanceCents = opening,
                isProjected = false
            ),
            CashFlowPoint(
                label = "Efetivo",
                openingBalanceCents = opening,
                inflowsCents = periodLiquidInflows,
                outflowsCents = periodLiquidOutflows,
                closingBalanceCents = effectiveClosing,
                isProjected = false
            ),
            CashFlowPoint(
                label = "A Receber",
                openingBalanceCents = effectiveClosing,
                inflowsCents = periodLiquidReceivables,
                outflowsCents = 0L,
                closingBalanceCents = afterReceivables,
                isProjected = true
            ),
            CashFlowPoint(
                label = "Projeção",
                openingBalanceCents = afterReceivables,
                inflowsCents = 0L,
                outflowsCents = periodLiquidPayables,
                closingBalanceCents = projectedFinal,
                isProjected = true
            )
        )
    }

    /**
     * Generates an analytical Financial Health Diagnosis (Score 0..100, 4 pillars, and actionable
     * recommendations) strictly from real persisted data without duplicating raw dashboard totals.
     */
    fun computeFinancialHealthAnalysis(
        summary: DashboardSummary,
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        reimbursements: List<ReimbursementEntity>
    ): FinancialHealthAnalysis {
        if (accounts.isEmpty() && transactions.isEmpty()) {
            return FinancialHealthAnalysis(
                hasSufficientData = false,
                score = 0,
                level = HealthLevel.NO_DATA,
                headlineSummary = "Base limpa e pronta. Registre suas contas ou lançamentos para gerar a análise diagnóstica real da sua saúde financeira.",
                pillars = listOf(
                    HealthPillarInsight("Margem & Poupança", "—", "Sem dados", isPositive = false, isWarning = true),
                    HealthPillarInsight("Cobertura Caixa", "—", "Sem dados", isPositive = false, isWarning = true),
                    HealthPillarInsight("Uso de Crédito", "—", "Sem cartões", isPositive = false, isWarning = true),
                    HealthPillarInsight("Comprometimento", "—", "Sem dados", isPositive = false, isWarning = true)
                ),
                recommendations = listOf(
                    "Cadastre suas contas bancárias e cartões no Painel para iniciar o índice de liquidez.",
                    "Ative o modo [DEMO] abaixo se quiser visualizar imediatamente um diagnóstico completo de exemplo."
                )
            )
        }

        // 1. Margin & Savings Pillar (max 30 pts)
        val savingsPts = when {
            summary.periodIncomeEffectiveCents <= 0L && summary.periodExpenseEffectiveCents <= 0L -> 18
            summary.savingsRatePercent >= 25f -> 30
            summary.savingsRatePercent >= 15f -> 24
            summary.savingsRatePercent >= 5f -> 16
            summary.savingsRatePercent > 0f -> 10
            else -> 2
        }

        // 2. Liquidity & Payable Coverage Pillar (max 30 pts)
        val coverageRatio = if (summary.accountsPayableCents > 0L) {
            (summary.totalAvailableBalanceCents + summary.accountsReceivableCents).toFloat() /
                summary.accountsPayableCents.toFloat()
        } else {
            if (summary.totalAvailableBalanceCents >= 0L) 3.0f else 0f
        }
        val coveragePts = when {
            summary.totalAvailableBalanceCents < 0L -> 4
            coverageRatio >= 2.5f -> 30
            coverageRatio >= 1.5f -> 24
            coverageRatio >= 1.0f -> 16
            else -> 6
        }

        // 3. Credit Card Utilization Pillar (max 20 pts)
        val creditCards = accounts.filter { it.type == AccountType.CREDIT_CARD }
        val totalCreditLimit = creditCards.sumOf { it.creditLimitCents }
        val totalCreditSpent = creditCards.sumOf { computeAccountBalanceCents(it, transactions) }
        val creditUsagePct = if (totalCreditLimit > 0L) {
            (totalCreditSpent.toFloat() / totalCreditLimit.toFloat()) * 100f
        } else 0f
        val creditPts = when {
            creditCards.isEmpty() || totalCreditLimit <= 0L -> 20
            creditUsagePct <= 30f -> 20
            creditUsagePct <= 55f -> 15
            creditUsagePct <= 75f -> 9
            else -> 3
        }

        // 4. Budget Commitment Pillar (max 20 pts)
        val commitmentPts = when {
            summary.commitmentRatioPercent <= 65f -> 20
            summary.commitmentRatioPercent <= 80f -> 15
            summary.commitmentRatioPercent <= 95f -> 9
            else -> 4
        }

        val totalScore = (savingsPts + coveragePts + creditPts + commitmentPts).coerceIn(0, 100)
        val level = when {
            totalScore >= 80 -> HealthLevel.EXCELLENT
            totalScore >= 60 -> HealthLevel.HEALTHY
            totalScore >= 40 -> HealthLevel.ATTENTION
            else -> HealthLevel.CRITICAL
        }

        val topCategory = summary.expensesByCategory.firstOrNull()

        val headline = when (level) {
            HealthLevel.EXCELLENT -> "Fluxo sob controle rigoroso, boa margem de retenção e compromissos amplamente cobertos."
            HealthLevel.HEALTHY -> "Situação financeira equilibrada com espaço para otimizar a taxa de poupança."
            HealthLevel.ATTENTION -> "Sinais de pressão no orçamento mensal — revise comprometimento e concentração de gastos."
            HealthLevel.CRITICAL -> "Risco elevado no fluxo de caixa: despesas e obrigações pressionam a liquidez disponível."
            HealthLevel.NO_DATA -> "Aguardando registros."
        }

        val coverageMetric = when {
            summary.accountsPayableCents == 0L -> "Livre"
            coverageRatio >= 10f -> ">10x"
            else -> String.format("%.1fx", coverageRatio)
        }

        val pillars = listOf(
            HealthPillarInsight(
                title = "MARGEM & POUPANÇA",
                metricValue = String.format("%.1f%%", summary.savingsRatePercent),
                statusLabel = when {
                    summary.savingsRatePercent >= 20f -> "Acima da meta"
                    summary.savingsRatePercent >= 10f -> "Equilibrada"
                    summary.savingsRatePercent > 0f -> "Margem curta"
                    else -> "Déficit"
                },
                isPositive = summary.savingsRatePercent >= 15f,
                isWarning = summary.savingsRatePercent in 0.1f..14.99f
            ),
            HealthPillarInsight(
                title = "COBERTURA CAIXA",
                metricValue = coverageMetric,
                statusLabel = when {
                    summary.totalAvailableBalanceCents < 0L -> "Saldo negativo"
                    coverageRatio >= 1.5f -> "Liquidez sólida"
                    coverageRatio >= 1.0f -> "Coberto"
                    else -> "Pressão caixa"
                },
                isPositive = coverageRatio >= 1.5f && summary.totalAvailableBalanceCents >= 0L,
                isWarning = coverageRatio in 1.0f..1.49f
            ),
            HealthPillarInsight(
                title = "USO DE CRÉDITO",
                metricValue = if (creditCards.isEmpty()) "0%" else String.format("%.0f%%", creditUsagePct),
                statusLabel = when {
                    creditCards.isEmpty() -> "Sem fatura"
                    creditUsagePct <= 35f -> "Limite folgado"
                    creditUsagePct <= 70f -> "Uso moderado"
                    else -> "Limite alto"
                },
                isPositive = creditUsagePct <= 35f,
                isWarning = creditUsagePct in 35.01f..70f
            ),
            HealthPillarInsight(
                title = "COMPROMETIMENTO",
                metricValue = String.format("%.1f%%", summary.commitmentRatioPercent),
                statusLabel = when {
                    summary.commitmentRatioPercent <= 65f -> "Sob controle"
                    summary.commitmentRatioPercent <= 80f -> "Moderado"
                    summary.commitmentRatioPercent <= 95f -> "Elevado"
                    else -> "Crítico"
                },
                isPositive = summary.commitmentRatioPercent <= 65f,
                isWarning = summary.commitmentRatioPercent in 65.01f..85f
            )
        )

        val recommendations = mutableListOf<String>()
        if (topCategory != null && topCategory.sharePercent >= 30f) {
            recommendations.add(
                "Maior concentração de despesas em ${topCategory.categoryName} (${topCategory.sharePercent.toInt()}% do período)."
            )
        }
        if (summary.reimbursementsPendingDueCents > 0L) {
            recommendations.add(
                "Há reembolsos corporativos pendentes de recebimento — acompanhe no módulo Veículos sem duplicar receitas."
            )
        }
        if (creditUsagePct > 65f) {
            recommendations.add(
                "Fatura dos cartões acima de ${creditUsagePct.toInt()}% do limite total; evite novos parcelamentos este ciclo."
            )
        }
        if (summary.savingsRatePercent >= 20f && summary.totalAvailableBalanceCents > 0L) {
            recommendations.add(
                "Excedente operacional consistente: ótimo momento para direcionar reserva para liquidez ou investimentos."
            )
        } else if (summary.financialResultEffectiveCents < 0L) {
            recommendations.add(
                "Saídas efetivas superam as entradas do período; priorize a quitação das contas com vencimento próximo."
            )
        }
        if (recommendations.isEmpty()) {
            recommendations.add(
                "Comprometimento sob controle (${summary.commitmentRatioPercent.toInt()}% da receita prevista) e fluxo projetado saudável."
            )
        }

        return FinancialHealthAnalysis(
            hasSufficientData = true,
            score = totalScore,
            level = level,
            headlineSummary = headline,
            pillars = pillars,
            recommendations = recommendations.take(3),
            topExpenseCategoryName = topCategory?.categoryName,
            topExpenseCategoryShare = topCategory?.sharePercent ?: 0f,
            creditUtilizationPercent = creditUsagePct
        )
    }

    /**
     * Official entry point for Etapa 3B Advanced Financial Reports.
     * Reuses Etapa 3A calculation integrity rules without duplicating or bypassing core rules.
     */
    fun computeAdvancedReport(
        accounts: List<AccountEntity>,
        categories: List<CategoryEntity>,
        transactions: List<TransactionEntity>,
        filter: com.example.domain.model.AdvancedReportFilter,
        nowMillis: Long = System.currentTimeMillis(),
        periods: List<FinancialPeriodEntity> = emptyList(),
        vehicleEvents: List<VehicleEventEntity> = emptyList(),
        reimbursements: List<ReimbursementEntity> = emptyList(),
        vehicles: List<VehicleEntity> = emptyList(),
        auditLogs: List<AuditLogEntity> = emptyList()
    ): com.example.domain.model.AdvancedFinancialReport =
        AdvancedReportsCalculator.compute(
            accounts = accounts,
            categories = categories,
            transactions = transactions,
            filter = filter,
            nowMillis = nowMillis,
            vehicleEvents = vehicleEvents,
            reimbursements = reimbursements,
            periods = periods,
            vehicles = vehicles,
            auditLogs = auditLogs
        )

    // ---- STAGE 2: MONTHLY CONTROL, GENERAL CUMULATIVE, MoM & PERIOD CLOSING ----

    fun parsePeriodKey(periodKey: String): Pair<Int, Int>? {
        val parts = periodKey.trim().split("-")
        if (parts.size != 2) return null
        val y = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (y !in 1970..2100 || m !in 1..12) return null
        return y to m
    }

    fun formatPeriodKey(year: Int, monthOneBased: Int): String =
        String.format(Locale.US, "%04d-%02d", year, monthOneBased.coerceIn(1, 12))

    fun monthShortNamePt(monthOneBased: Int): String {
        val names = listOf("", "Jan", "Fev", "Mar", "Abr", "Mai", "Jun", "Jul", "Ago", "Set", "Out", "Nov", "Dez")
        return names.getOrElse(monthOneBased) { monthOneBased.toString() }
    }

    fun resolveMonthBounds(year: Int, monthOneBased: Int): Pair<Long, Long> {
        val normalizedMonth = (monthOneBased - 1).coerceIn(0, 11)
        val cal = Calendar.getInstance().apply {
            set(year, normalizedMonth, 1, 0, 0, 0)
            set(Calendar.MILLISECOND, 0)
        }
        val start = cal.timeInMillis
        cal.add(Calendar.MONTH, 1)
        val end = cal.timeInMillis - 1L
        return start to end
    }

    fun referenceMillisForMonth(year: Int, monthOneBased: Int, dayOfMonth: Int = 15): Long {
        val normalizedMonth = (monthOneBased - 1).coerceIn(0, 11)
        return Calendar.getInstance().apply {
            set(year, normalizedMonth, 1, 12, 0, 0)
            set(Calendar.MILLISECOND, 0)
            val maxDay = getActualMaximum(Calendar.DAY_OF_MONTH)
            set(Calendar.DAY_OF_MONTH, dayOfMonth.coerceIn(1, maxDay))
        }.timeInMillis
    }

    fun computeMonthlyControlSnapshotForKey(
        periodKey: String,
        transactions: List<TransactionEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        reimbursements: List<ReimbursementEntity>,
        periods: List<FinancialPeriodEntity>,
        nowMillis: Long = System.currentTimeMillis()
    ): MonthlyControlSnapshot {
        val parsed = parsePeriodKey(periodKey) ?: run {
            val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
            nowCal.get(Calendar.YEAR) to (nowCal.get(Calendar.MONTH) + 1)
        }
        return computeMonthlyControlSnapshot(
            transactions = transactions,
            vehicleEvents = vehicleEvents,
            reimbursements = reimbursements,
            periods = periods,
            year = parsed.first,
            monthOneBased = parsed.second,
            nowMillis = nowMillis
        )
    }

    fun computeMonthlyControlSnapshot(
        transactions: List<TransactionEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        reimbursements: List<ReimbursementEntity>,
        periods: List<FinancialPeriodEntity>,
        year: Int,
        monthOneBased: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): MonthlyControlSnapshot {
        val (monthStart, monthEnd) = resolveMonthBounds(year, monthOneBased)
        val periodKey = formatPeriodKey(year, monthOneBased)
        val periodStatus = periods.firstOrNull { it.periodKey == periodKey }?.status ?: PeriodStatus.OPEN

        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMillis }
        val nowYear = nowCal.get(Calendar.YEAR)
        val nowMonth = nowCal.get(Calendar.MONTH) + 1
        val nowDay = nowCal.get(Calendar.DAY_OF_MONTH)
        val todayStart = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            set(Calendar.HOUR_OF_DAY, 0)
            set(Calendar.MINUTE, 0)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis

        val monthCal = Calendar.getInstance().apply { timeInMillis = monthStart }
        val totalDaysInMonth = monthCal.getActualMaximum(Calendar.DAY_OF_MONTH)
        val isCurrentOngoing = (year == nowYear && monthOneBased == nowMonth)
        val elapsedDays = when {
            isCurrentOngoing -> nowDay.coerceIn(1, totalDaysInMonth)
            year < nowYear || (year == nowYear && monthOneBased < nowMonth) -> totalDaysInMonth
            else -> 0
        }

        val allMonthTx = transactions.filter { effectiveDateMillis(it) in monthStart..monthEnd }
        val cancelledCount = allMonthTx.count { it.status == TransactionStatus.CANCELLED }
        val activeMonthOperational = allMonthTx.filter {
            it.status != TransactionStatus.CANCELLED && it.type != TransactionType.TRANSFER
        }

        val monthIncomes = activeMonthOperational.filter { it.type == TransactionType.INCOME }
        val monthExpenses = activeMonthOperational.filter { it.type == TransactionType.EXPENSE }

        val incomeEffective = monthIncomes.sumOf { it.effectiveAmountCents }
        val incomePlanned = monthIncomes.sumOf { it.plannedAmountCents }
        val incomePartialEff = monthIncomes
            .filter { it.status == TransactionStatus.PARTIALLY_SETTLED }
            .sumOf { it.effectiveAmountCents }
        val incomePending = monthIncomes
            .filter { it.reimbursementId.isNullOrBlank() }
            .filter {
                it.status == TransactionStatus.PLANNED ||
                    it.status == TransactionStatus.DUE ||
                    it.status == TransactionStatus.PARTIALLY_SETTLED
            }
            .sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }
        val reimbInflowsInMonth = monthIncomes
            .filter { !it.reimbursementId.isNullOrBlank() }
            .sumOf { it.effectiveAmountCents }

        val expenseEffective = monthExpenses.sumOf { it.effectiveAmountCents }
        val expensePlanned = monthExpenses.sumOf { it.plannedAmountCents }
        val expensePartialEff = monthExpenses
            .filter { it.status == TransactionStatus.PARTIALLY_SETTLED }
            .sumOf { it.effectiveAmountCents }
        val openExpenses = monthExpenses.filter {
            it.status == TransactionStatus.PLANNED ||
                it.status == TransactionStatus.DUE ||
                it.status == TransactionStatus.PARTIALLY_SETTLED
        }
        val expensePending = openExpenses.sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }
        val expenseOverduePending = openExpenses
            .filter { tx ->
                val refDue = tx.dueDateMillis ?: tx.competencyDateMillis
                tx.status == TransactionStatus.DUE || refDue < todayStart
            }
            .sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }

        val eventsById = vehicleEvents.associateBy { it.id }
        val monthReimbursements = reimbursements.filter { r ->
            val refMillis = eventsById[r.vehicleEventId]?.eventDateMillis ?: r.createdAtMillis
            refMillis in monthStart..monthEnd
        }
        val pendingReimbInMonth = monthReimbursements.sumOf {
            (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L)
        }
        val openReimbCount = monthReimbursements.count { (it.amountDueCents - it.amountReceivedCents) > 0L }

        val openOperationalTxCount = activeMonthOperational.count { tx ->
            (tx.status == TransactionStatus.PLANNED ||
                tx.status == TransactionStatus.DUE ||
                tx.status == TransactionStatus.PARTIALLY_SETTLED) &&
                (tx.plannedAmountCents - tx.effectiveAmountCents) > 0L &&
                !(tx.type == TransactionType.INCOME && !tx.reimbursementId.isNullOrBlank())
        }

        return MonthlyControlSnapshot(
            year = year,
            monthOneBased = monthOneBased,
            periodKey = periodKey,
            periodLabel = CurrencyFormatter.formatMonthLabel(periodKey),
            periodStatus = periodStatus,
            isCurrentOngoingMonth = isCurrentOngoing,
            elapsedDaysInMonth = elapsedDays,
            totalDaysInMonth = totalDaysInMonth,
            incomeEffectiveCents = incomeEffective,
            incomePlannedCents = incomePlanned,
            incomePartiallySettledEffectiveCents = incomePartialEff,
            incomePendingCents = incomePending,
            reimbursementInflowsInMonthCents = reimbInflowsInMonth,
            expenseEffectiveCents = expenseEffective,
            expensePlannedCents = expensePlanned,
            expensePartiallySettledEffectiveCents = expensePartialEff,
            expenseOverduePendingCents = expenseOverduePending,
            expensePendingCents = expensePending,
            netEffectiveCents = incomeEffective - expenseEffective,
            netProjectedCents = incomePlanned - expensePlanned,
            receivableInMonthCents = incomePending + pendingReimbInMonth,
            payableInMonthCents = expensePending,
            pendingReimbursementsInMonthCents = pendingReimbInMonth,
            openItemsCount = openOperationalTxCount + openReimbCount,
            cancelledItemsCount = cancelledCount
        )
    }

    /**
     * Global cumulative summary invariant to the selected month/year:
     * - A. Historical operational totals (effective only; excludes initialBalanceCents, TRANSFER, CANCELLED)
     * - B. Consolidated current liquid balance + global open receivables/payables/reimbursements
     */
    fun computeGeneralAccumulatedSummary(
        accounts: List<AccountEntity>,
        transactions: List<TransactionEntity>,
        reimbursements: List<ReimbursementEntity>
    ): GeneralAccumulatedSummary {
        val active = transactions.filter { it.status != TransactionStatus.CANCELLED }

        val accIncomeEffective = active
            .filter { it.type == TransactionType.INCOME }
            .sumOf { it.effectiveAmountCents }
        val accExpenseEffective = active
            .filter { it.type == TransactionType.EXPENSE }
            .sumOf { it.effectiveAmountCents }

        val liquidAccountIds = accounts
            .filter { it.type != AccountType.CREDIT_CARD }
            .map { it.id }
            .toSet()
        val initialLiquidBalance = accounts
            .filter { it.type != AccountType.CREDIT_CARD }
            .sumOf { it.initialBalanceCents }

        var netEffectiveLiquidMovements = 0L
        for (tx in active) {
            val settled = tx.effectiveAmountCents
            if (settled <= 0L) continue
            when (tx.type) {
                TransactionType.INCOME -> if (tx.accountId in liquidAccountIds) netEffectiveLiquidMovements += settled
                TransactionType.EXPENSE -> if (tx.accountId in liquidAccountIds) netEffectiveLiquidMovements -= settled
                TransactionType.TRANSFER -> {
                    if (tx.accountId in liquidAccountIds) netEffectiveLiquidMovements -= settled
                    if (tx.destinationAccountId in liquidAccountIds) netEffectiveLiquidMovements += settled
                }
            }
        }
        val consolidatedBalance = initialLiquidBalance + netEffectiveLiquidMovements

        val globalOperationalReceivable = active
            .filter { it.type == TransactionType.INCOME && it.reimbursementId.isNullOrBlank() }
            .filter {
                it.status == TransactionStatus.PLANNED ||
                    it.status == TransactionStatus.DUE ||
                    it.status == TransactionStatus.PARTIALLY_SETTLED
            }
            .sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }

        val globalPendingReimbursements = reimbursements.sumOf {
            (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L)
        }

        val globalAccountsPayable = active
            .filter { it.type == TransactionType.EXPENSE }
            .filter {
                it.status == TransactionStatus.PLANNED ||
                    it.status == TransactionStatus.DUE ||
                    it.status == TransactionStatus.PARTIALLY_SETTLED
            }
            .sumOf { (it.plannedAmountCents - it.effectiveAmountCents).coerceAtLeast(0L) }

        return GeneralAccumulatedSummary(
            accumulatedEffectiveIncomeCents = accIncomeEffective,
            accumulatedEffectiveExpenseCents = accExpenseEffective,
            accumulatedOperationalNetCents = accIncomeEffective - accExpenseEffective,
            consolidatedBalanceCents = consolidatedBalance,
            globalOperationalReceivableCents = globalOperationalReceivable,
            globalPendingReimbursementsCents = globalPendingReimbursements,
            globalAccountsReceivableCents = globalOperationalReceivable + globalPendingReimbursements,
            globalAccountsPayableCents = globalAccountsPayable
        )
    }

    fun computeMonthOverMonthComparison(
        transactions: List<TransactionEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        reimbursements: List<ReimbursementEntity>,
        periods: List<FinancialPeriodEntity>,
        year: Int,
        monthOneBased: Int,
        nowMillis: Long = System.currentTimeMillis()
    ): MonthOverMonthComparison {
        val current = computeMonthlyControlSnapshot(
            transactions = transactions,
            vehicleEvents = vehicleEvents,
            reimbursements = reimbursements,
            periods = periods,
            year = year,
            monthOneBased = monthOneBased,
            nowMillis = nowMillis
        )
        val prevCal = Calendar.getInstance().apply {
            set(year, (monthOneBased - 1).coerceIn(0, 11), 15, 12, 0, 0)
            add(Calendar.MONTH, -1)
        }
        val prevYear = prevCal.get(Calendar.YEAR)
        val prevMonth = prevCal.get(Calendar.MONTH) + 1
        val previous = computeMonthlyControlSnapshot(
            transactions = transactions,
            vehicleEvents = vehicleEvents,
            reimbursements = reimbursements,
            periods = periods,
            year = prevYear,
            monthOneBased = prevMonth,
            nowMillis = nowMillis
        )

        val incomeDiff = current.incomeEffectiveCents - previous.incomeEffectiveCents
        val expenseDiff = current.expenseEffectiveCents - previous.expenseEffectiveCents
        val netDiff = current.netEffectiveCents - previous.netEffectiveCents

        val mtdDays = if (current.isCurrentOngoingMonth) {
            minOf(current.elapsedDaysInMonth, previous.totalDaysInMonth).coerceAtLeast(1)
        } else {
            0
        }

        var mtdCurInc = 0L
        var mtdCurExp = 0L
        var mtdPrevInc = 0L
        var mtdPrevExp = 0L

        if (current.isCurrentOngoingMonth && mtdDays > 0) {
            val (curStart, _) = resolveMonthBounds(year, monthOneBased)
            val curMtdEnd = Calendar.getInstance().apply {
                set(year, (monthOneBased - 1).coerceIn(0, 11), mtdDays.coerceAtMost(current.totalDaysInMonth), 23, 59, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis

            val (prevStart, _) = resolveMonthBounds(prevYear, prevMonth)
            val prevMtdEnd = Calendar.getInstance().apply {
                set(prevYear, (prevMonth - 1).coerceIn(0, 11), mtdDays.coerceAtMost(previous.totalDaysInMonth), 23, 59, 59)
                set(Calendar.MILLISECOND, 999)
            }.timeInMillis

            val activeOps = transactions.filter {
                it.status != TransactionStatus.CANCELLED && it.type != TransactionType.TRANSFER
            }
            for (tx in activeOps) {
                val d = effectiveDateMillis(tx)
                val amt = tx.effectiveAmountCents
                if (amt <= 0L) continue
                if (d in curStart..curMtdEnd) {
                    if (tx.type == TransactionType.INCOME) mtdCurInc += amt else mtdCurExp += amt
                } else if (d in prevStart..prevMtdEnd) {
                    if (tx.type == TransactionType.INCOME) mtdPrevInc += amt else mtdPrevExp += amt
                }
            }
        }

        val mtdCurNet = mtdCurInc - mtdCurExp
        val mtdPrevNet = mtdPrevInc - mtdPrevExp

        val partialNotice = if (current.isCurrentOngoingMonth) {
            "MÊS EM ANDAMENTO (${current.elapsedDaysInMonth} de ${current.totalDaysInMonth} dias): comparando com ${previous.periodLabel} completo (${previous.totalDaysInMonth} dias)."
        } else {
            null
        }

        return MonthOverMonthComparison(
            currentPeriodKey = current.periodKey,
            currentPeriodLabel = current.periodLabel,
            previousPeriodKey = previous.periodKey,
            previousPeriodLabel = previous.periodLabel,
            currentIncomeEffectiveCents = current.incomeEffectiveCents,
            previousIncomeEffectiveCents = previous.incomeEffectiveCents,
            incomeDiffCents = incomeDiff,
            incomeDiffPercent = percentDeltaOrNull(current.incomeEffectiveCents, previous.incomeEffectiveCents),
            currentExpenseEffectiveCents = current.expenseEffectiveCents,
            previousExpenseEffectiveCents = previous.expenseEffectiveCents,
            expenseDiffCents = expenseDiff,
            expenseDiffPercent = percentDeltaOrNull(current.expenseEffectiveCents, previous.expenseEffectiveCents),
            currentNetEffectiveCents = current.netEffectiveCents,
            previousNetEffectiveCents = previous.netEffectiveCents,
            netDiffCents = netDiff,
            netDiffPercent = percentDeltaOrNull(current.netEffectiveCents, previous.netEffectiveCents),
            isPartialCurrentMonth = current.isCurrentOngoingMonth,
            partialNotice = partialNotice,
            elapsedDaysCurrent = current.elapsedDaysInMonth,
            totalDaysCurrent = current.totalDaysInMonth,
            totalDaysPrevious = previous.totalDaysInMonth,
            mtdDaysCompared = mtdDays,
            mtdCurrentIncomeCents = mtdCurInc,
            mtdPreviousIncomeCents = mtdPrevInc,
            mtdIncomeDiffPercent = if (mtdDays > 0) percentDeltaOrNull(mtdCurInc, mtdPrevInc) else null,
            mtdCurrentExpenseCents = mtdCurExp,
            mtdPreviousExpenseCents = mtdPrevExp,
            mtdExpenseDiffPercent = if (mtdDays > 0) percentDeltaOrNull(mtdCurExp, mtdPrevExp) else null,
            mtdCurrentNetCents = mtdCurNet,
            mtdPreviousNetCents = mtdPrevNet,
            mtdNetDiffPercent = if (mtdDays > 0) percentDeltaOrNull(mtdCurNet, mtdPrevNet) else null
        )
    }

    fun extractLatestClosingSnapshot(
        periodKey: String,
        periodAuditLogs: List<AuditLogEntity>
    ): PeriodClosingSnapshot? =
        periodAuditLogs
            .asSequence()
            .filter { it.entityType == "PERIOD" && it.entityId == periodKey }
            .sortedByDescending { it.timestampMillis }
            .mapNotNull { AuditLogFormatter.parsePeriodSnapshot(it.summary) }
            .firstOrNull()

    fun computePeriodDivergence(
        currentSnapshot: MonthlyControlSnapshot,
        latestSnapshot: PeriodClosingSnapshot?
    ): PeriodDivergenceReport {
        if (latestSnapshot == null || currentSnapshot.periodStatus == PeriodStatus.OPEN) {
            return PeriodDivergenceReport(periodKey = currentSnapshot.periodKey, hasDivergence = false)
        }
        val incDelta = currentSnapshot.incomeEffectiveCents - latestSnapshot.effectiveIncomeCents
        val expDelta = currentSnapshot.expenseEffectiveCents - latestSnapshot.effectiveExpenseCents
        val netDelta = currentSnapshot.netEffectiveCents - latestSnapshot.netEffectiveCents
        val payableDelta = currentSnapshot.payableInMonthCents - latestSnapshot.payableInMonthCents
        val recDelta = currentSnapshot.receivableInMonthCents - latestSnapshot.receivableInMonthCents

        val messages = buildList {
            if (incDelta != 0L) add("Receitas efetivas alteraram em ${CurrencyFormatter.formatCents(incDelta, true)} após o fechamento.")
            if (expDelta != 0L) add("Despesas efetivas alteraram em ${CurrencyFormatter.formatCents(expDelta, true)} após o fechamento.")
            if (netDelta != 0L) add("Resultado líquido alterou em ${CurrencyFormatter.formatCents(netDelta, true)} após o fechamento.")
            if (payableDelta != 0L) add("A pagar do mês alterou em ${CurrencyFormatter.formatCents(payableDelta, true)}.")
            if (recDelta != 0L) add("A receber do mês alterou em ${CurrencyFormatter.formatCents(recDelta, true)}.")
        }

        return PeriodDivergenceReport(
            periodKey = currentSnapshot.periodKey,
            hasDivergence = messages.isNotEmpty(),
            snapshotTimestampMillis = latestSnapshot.snapshotTimestampMillis,
            divergenceMessages = messages,
            incomeDeltaCents = incDelta,
            expenseDeltaCents = expDelta,
            netDeltaCents = netDelta
        )
    }

    internal fun percentDeltaOrNull(current: Long, previous: Long): Float? {
        if (previous == 0L) return null
        return ((current - previous).toFloat() / abs(previous).toFloat()) * 100f
    }

    /**
     * Returns filtered transactions for an income or expense category drill-down in Advanced Reports.
     */
    fun getTransactionsForCategoryInReport(
        transactions: List<TransactionEntity>,
        categoryId: String,
        type: TransactionType,
        filter: com.example.domain.model.AdvancedReportFilter
    ): List<TransactionEntity> =
        AdvancedReportsCalculator.getTransactionsForCategory(
            transactions = transactions,
            categoryId = categoryId,
            type = type,
            filter = filter
        )

    /**
     * Official entry point for Stage 3C exports (PDF/CSV) to retrieve filtered transactions
     * matching the exact report filters and active financial regime.
     */
    fun getTransactionsForReportExport(
        transactions: List<TransactionEntity>,
        filter: com.example.domain.model.AdvancedReportFilter,
        typeFilter: TransactionType? = null,
        includeTransfers: Boolean = false
    ): List<TransactionEntity> =
        AdvancedReportsCalculator.getTransactionsForExport(
            transactions = transactions,
            filter = filter,
            typeFilter = typeFilter,
            includeTransfers = includeTransfers
        )
}
