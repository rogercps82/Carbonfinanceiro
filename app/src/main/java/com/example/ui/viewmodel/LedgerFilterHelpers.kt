package com.example.ui.viewmodel

import com.example.data.local.ReimbursementEntity
import com.example.data.local.TransactionEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.FinancialPeriodFilter
import com.example.domain.model.ReimbursementKind
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.domain.rules.FinancialRulesEngine
import java.util.Locale

enum class TxTab(val label: String) {
    ALL("Todos"),
    INCOME("Receitas"),
    EXPENSE("Despesas"),
    CASH_FLOW("Caixa Efetivo")
}

enum class TxStatusQuickFilter(val label: String) {
    ALL("Todos"),
    EFFECTIVE("Efetivados"),
    PENDING("Pendentes")
}

data class TransactionsFilterResult(
    val items: List<TransactionEntity> = emptyList(),
    val count: Int = 0,
    val totalEffectiveCents: Long = 0L,
    val totalPlannedCents: Long = 0L,
    val effectiveIncomeCents: Long = 0L,
    val effectiveExpenseCents: Long = 0L,
    val netEffectiveCents: Long = 0L
)

data class VehicleEventsFilterResult(
    val items: List<VehicleEventEntity> = emptyList(),
    val totalCents: Long = 0L,
    val workCents: Long = 0L,
    val personalCents: Long = 0L,
    val fuelCents: Long = 0L,
    val maintenanceCents: Long = 0L,
    val tollCents: Long = 0L,
    val tripCents: Long = 0L,
    val totalKm: Double = 0.0
)

data class ReimbursementsFilterResult(
    val items: List<ReimbursementEntity> = emptyList(),
    val dueCents: Long = 0L,
    val requestedCents: Long = 0L,
    val receivedCents: Long = 0L,
    val pendingCents: Long = 0L,
    val unrequestedPendingCents: Long = 0L,
    val requestedPendingCents: Long = 0L,
    val kmDueCents: Long = 0L,
    val kmPendingCents: Long = 0L,
    val tollDueCents: Long = 0L,
    val tollPendingCents: Long = 0L
)

object LedgerFilterHelpers {

    private val ptBrLocale = Locale("pt", "BR")

    fun filterTransactionsForTab(
        transactions: List<TransactionEntity>,
        tab: TxTab,
        periodFilter: FinancialPeriodFilter,
        statusQuickFilter: TxStatusQuickFilter = TxStatusQuickFilter.ALL,
        searchQuery: String = ""
    ): TransactionsFilterResult {
        val (rangeStart, rangeEnd) = periodFilter.resolveRange()
        val normalizedQuery = searchQuery.trim().lowercase(ptBrLocale)

        val basePeriod = transactions
            .asSequence()
            .filter { it.status != TransactionStatus.CANCELLED }
            .filter { tx -> FinancialRulesEngine.effectiveDateMillis(tx) in rangeStart..rangeEnd }
            .filter { tx ->
                when (tab) {
                    TxTab.ALL -> true
                    TxTab.INCOME -> tx.type == TransactionType.INCOME
                    TxTab.EXPENSE -> tx.type == TransactionType.EXPENSE
                    TxTab.CASH_FLOW -> tx.effectiveAmountCents > 0L
                }
            }
            .filter { tx ->
                when (statusQuickFilter) {
                    TxStatusQuickFilter.ALL -> true
                    TxStatusQuickFilter.EFFECTIVE -> tx.effectiveAmountCents > 0L
                    TxStatusQuickFilter.PENDING -> tx.status != TransactionStatus.SETTLED &&
                        (tx.plannedAmountCents - tx.effectiveAmountCents) > 0L
                }
            }
            .filter { tx ->
                normalizedQuery.isEmpty() ||
                    tx.title.lowercase(ptBrLocale).contains(normalizedQuery) ||
                    tx.notes.lowercase(ptBrLocale).contains(normalizedQuery)
            }
            .sortedWith(
                compareByDescending<TransactionEntity> { FinancialRulesEngine.effectiveDateMillis(it) }
                    .thenByDescending { it.createdAtMillis }
            )
            .toList()

        val incEff = basePeriod.filter { it.type == TransactionType.INCOME }.sumOf { it.effectiveAmountCents }
        val expEff = basePeriod.filter { it.type == TransactionType.EXPENSE }.sumOf { it.effectiveAmountCents }

        return TransactionsFilterResult(
            items = basePeriod,
            count = basePeriod.size,
            totalEffectiveCents = basePeriod.sumOf { it.effectiveAmountCents },
            totalPlannedCents = basePeriod.sumOf { it.plannedAmountCents },
            effectiveIncomeCents = incEff,
            effectiveExpenseCents = expEff,
            netEffectiveCents = incEff - expEff
        )
    }

    fun filterVehicleEvents(
        events: List<VehicleEventEntity>,
        periodFilter: FinancialPeriodFilter,
        includeAllPeriods: Boolean = false,
        costTypeFilter: VehicleCostType? = null,
        tripModeFilter: TripMode? = null
    ): VehicleEventsFilterResult {
        val (rangeStart, rangeEnd) = periodFilter.resolveRange()
        val filtered = events
            .asSequence()
            .filter { !it.isLegacyAggregated }
            .filter { includeAllPeriods || it.eventDateMillis in rangeStart..rangeEnd }
            .filter { costTypeFilter == null || it.costType == costTypeFilter }
            .filter { tripModeFilter == null || it.tripMode == tripModeFilter }
            .sortedByDescending { it.eventDateMillis }
            .toList()

        return VehicleEventsFilterResult(
            items = filtered,
            totalCents = filtered.sumOf { it.totalAmountCents },
            workCents = filtered.filter { it.tripMode == TripMode.WORK }.sumOf { it.totalAmountCents },
            personalCents = filtered.filter { it.tripMode == TripMode.PERSONAL }.sumOf { it.totalAmountCents },
            fuelCents = filtered.filter { it.costType == VehicleCostType.FUEL }.sumOf { it.totalAmountCents },
            maintenanceCents = filtered.filter { it.costType == VehicleCostType.MAINTENANCE }.sumOf { it.totalAmountCents },
            tollCents = filtered.filter { it.costType == VehicleCostType.TOLL }.sumOf { it.totalAmountCents },
            tripCents = filtered.filter {
                it.costType == VehicleCostType.TRIP ||
                    it.costType == VehicleCostType.OPERATIONAL ||
                    it.costType == VehicleCostType.INSURANCE_TAX
            }.sumOf { it.totalAmountCents },
            totalKm = filtered.sumOf { it.distanceKm }
        )
    }

    fun classifyReimbursementKind(
        reimbursement: ReimbursementEntity,
        linkedEvent: VehicleEventEntity?
    ): ReimbursementKind {
        val isToll = reimbursement.id.startsWith("reimb_toll_adx_") ||
            linkedEvent?.costType == VehicleCostType.TOLL ||
            (reimbursement.distanceKm <= 0.0 && reimbursement.ratePerKmCents <= 0L)
        return if (isToll) ReimbursementKind.TOLL else ReimbursementKind.KM
    }

    fun formatReimbursementOriginDetail(
        reimbursement: ReimbursementEntity,
        linkedEvent: VehicleEventEntity?
    ): String {
        return when (classifyReimbursementKind(reimbursement, linkedEvent)) {
            ReimbursementKind.TOLL -> {
                val tollOrigin = linkedEvent?.tollSource?.takeIf { it.isNotBlank() }
                if (tollOrigin != null) {
                    "Pedágio • $tollOrigin • Valor devido ${CurrencyFormatter.formatCents(reimbursement.amountDueCents)}"
                } else {
                    "Pedágio de viagem • Valor devido ${CurrencyFormatter.formatCents(reimbursement.amountDueCents)}"
                }
            }
            ReimbursementKind.KM -> {
                "${String.format(ptBrLocale, "%.1f", reimbursement.distanceKm)} km × ${CurrencyFormatter.formatCents(reimbursement.ratePerKmCents)}/km"
            }
        }
    }

    fun filterReimbursements(
        reimbursements: List<ReimbursementEntity>,
        vehicleEvents: List<VehicleEventEntity>,
        periodFilter: FinancialPeriodFilter,
        includeAllPeriods: Boolean = false,
        statusFilter: ReimbursementStatus? = null,
        kindFilter: ReimbursementKind? = null
    ): ReimbursementsFilterResult {
        val (rangeStart, rangeEnd) = periodFilter.resolveRange()
        val eventsById = vehicleEvents.associateBy { it.id }

        val filtered = reimbursements
            .asSequence()
            .filter { r ->
                if (includeAllPeriods) {
                    true
                } else {
                    val refDate = eventsById[r.vehicleEventId]?.eventDateMillis ?: r.createdAtMillis
                    refDate in rangeStart..rangeEnd
                }
            }
            .filter { r -> statusFilter == null || r.status == statusFilter }
            .filter { r ->
                kindFilter == null || classifyReimbursementKind(r, eventsById[r.vehicleEventId]) == kindFilter
            }
            .sortedByDescending { r -> eventsById[r.vehicleEventId]?.eventDateMillis ?: r.createdAtMillis }
            .toList()

        val due = filtered.sumOf { it.amountDueCents }
        val req = filtered.sumOf { it.amountRequestedCents }
        val rec = filtered.sumOf { it.amountReceivedCents }
        val pending = filtered.sumOf { (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L) }
        val unreqPending = filtered.filter { it.status == ReimbursementStatus.PENDING_DUE }
            .sumOf { (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L) }
        val reqPending = filtered.filter {
            it.status == ReimbursementStatus.REQUESTED || it.status == ReimbursementStatus.PARTIALLY_RECEIVED
        }.sumOf { (it.amountRequestedCents - it.amountReceivedCents).coerceAtLeast(0L) }

        val kmList = filtered.filter { classifyReimbursementKind(it, eventsById[it.vehicleEventId]) == ReimbursementKind.KM }
        val tollList = filtered.filter { classifyReimbursementKind(it, eventsById[it.vehicleEventId]) == ReimbursementKind.TOLL }

        return ReimbursementsFilterResult(
            items = filtered,
            dueCents = due,
            requestedCents = req,
            receivedCents = rec,
            pendingCents = pending,
            unrequestedPendingCents = unreqPending,
            requestedPendingCents = reqPending,
            kmDueCents = kmList.sumOf { it.amountDueCents },
            kmPendingCents = kmList.sumOf { (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L) },
            tollDueCents = tollList.sumOf { it.amountDueCents },
            tollPendingCents = tollList.sumOf { (it.amountDueCents - it.amountReceivedCents).coerceAtLeast(0L) }
        )
    }
}
