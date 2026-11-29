package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LocalGasStation
import androidx.compose.material.icons.filled.Paid
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Toll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import com.example.data.local.ReimbursementEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ReimbursementKind
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType
import com.example.ui.components.AnimatedEngravedCurrency
import com.example.ui.components.DebossedWellBox
import com.example.ui.components.EngravedDivider
import com.example.ui.components.EngravedLabel
import com.example.ui.components.EngravedText
import com.example.ui.components.FinancialTone
import com.example.ui.components.JustifiedEngravedCurrency
import com.example.ui.components.JustifiedKeyValueRow
import com.example.ui.components.MetallicButton
import com.example.ui.components.MetallicFilterChip
import com.example.ui.components.MetallicSteelCard
import com.example.ui.components.SteelAccent
import com.example.ui.components.asymmetricChamferShape
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.theme.NumericKpiStyle
import com.example.ui.viewmodel.FinanceUiState
import com.example.ui.viewmodel.LedgerFilterHelpers

private enum class VehicleSectionTab(val label: String) {
    OPERATIONAL("Custos Operacionais"),
    REIMBURSEMENTS("Reembolsos (Trabalho)")
}

@Composable
fun VehiclesScreen(
    state: FinanceUiState,
    onOpenAddVehicle: () -> Unit,
    onOpenAddVehicleEvent: () -> Unit,
    onRequestReimbursement: (String) -> Unit,
    onReceiveReimbursement: (ReimbursementEntity) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    var selectedTab by remember { mutableStateOf(VehicleSectionTab.OPERATIONAL) }
    var includeAllPeriods by remember { mutableStateOf(false) }
    var selectedTripModeFilter by remember { mutableStateOf<TripMode?>(null) }
    var selectedCostTypeFilter by remember { mutableStateOf<VehicleCostType?>(null) }
    var selectedReimbKindFilter by remember { mutableStateOf<ReimbursementKind?>(null) }

    val eventsById = remember(state.vehicleEvents) { state.vehicleEvents.associateBy { it.id } }

    val eventsResult = remember(
        state.vehicleEvents,
        state.periodFilter,
        includeAllPeriods,
        selectedCostTypeFilter,
        selectedTripModeFilter
    ) {
        LedgerFilterHelpers.filterVehicleEvents(
            events = state.vehicleEvents,
            periodFilter = state.periodFilter,
            includeAllPeriods = includeAllPeriods,
            costTypeFilter = selectedCostTypeFilter,
            tripModeFilter = selectedTripModeFilter
        )
    }

    val reimbResult = remember(
        state.reimbursements,
        state.vehicleEvents,
        state.periodFilter,
        includeAllPeriods,
        selectedReimbKindFilter
    ) {
        LedgerFilterHelpers.filterReimbursements(
            reimbursements = state.reimbursements,
            vehicleEvents = state.vehicleEvents,
            periodFilter = state.periodFilter,
            includeAllPeriods = includeAllPeriods,
            kindFilter = selectedReimbKindFilter
        )
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("vehicles_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        EngravedLabel(
                            text = "FROTA PESSOAL • PREPARADO AUTOVEX 2.0",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan,
                            autoSize = true
                        )
                        EngravedText(
                            text = "Veículos & Custos",
                            style = MaterialTheme.typography.headlineLarge,
                            autoSize = true
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    MetallicButton(
                        text = "+ Veículo",
                        onClick = onOpenAddVehicle,
                        modifier = Modifier.testTag("add_vehicle_button")
                    )
                }
            }

            // Vehicle Telemetry Summary Plate
            item {
                MetallicSteelCard(
                    accent = SteelAccent.CYAN,
                    contentPadding = PaddingValues(18.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        DebossedWellBox(
                            modifier = Modifier.weight(1f),
                            cornerRadius = 12.dp,
                            accent = SteelAccent.CRIMSON,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                        ) {
                            EngravedLabel(
                                text = "CUSTO OPERACIONAL",
                                style = MaterialTheme.typography.labelSmall,
                                autoSize = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            AnimatedEngravedCurrency(
                                amountCents = state.summary.totalVehicleCostsCents,
                                style = NumericKpiStyle,
                                tone = FinancialTone.NEGATIVE,
                                justified = true
                            )
                        }
                        DebossedWellBox(
                            modifier = Modifier.weight(1f),
                            cornerRadius = 12.dp,
                            accent = SteelAccent.CYAN,
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
                        ) {
                            EngravedLabel(
                                text = "CUSTO POR KM",
                                style = MaterialTheme.typography.labelSmall,
                                autoSize = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            EngravedText(
                                text = if (state.summary.vehicleCostPerKmCents > 0L) {
                                    "${CurrencyFormatter.formatCents(state.summary.vehicleCostPerKmCents)}/km"
                                } else "—",
                                style = NumericKpiStyle,
                                tone = FinancialTone.TELEMETRY,
                                glowEnabled = true,
                                textAlign = TextAlign.End,
                                autoSize = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(12.dp))
                    EngravedDivider()
                    Spacer(modifier = Modifier.height(10.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Hub,
                                contentDescription = null,
                                tint = colors.telemetryCyan,
                                modifier = Modifier.size(16.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            EngravedLabel(
                                text = "Pronto p/ ADX (AUTOVEX 2.0 → VexFin) • ${state.vehicles.size} veículo(s)",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.telemetryCyan,
                                autoSize = true
                            )
                        }
                        if (state.vehicles.isNotEmpty()) {
                            Spacer(modifier = Modifier.width(8.dp))
                            MetallicButton(
                                text = "+ Evento",
                                icon = Icons.Default.Add,
                                tone = FinancialTone.TELEMETRY,
                                onClick = onOpenAddVehicleEvent,
                                modifier = Modifier.testTag("add_vehicle_event_button")
                            )
                        }
                    }
                }
            }

            // Registered vehicles strip
            if (state.vehicles.isNotEmpty()) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        state.vehicles.forEach { v ->
                            MetallicSteelCard(
                                cornerRadius = 16.dp,
                                contentPadding = PaddingValues(14.dp)
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(
                                            imageVector = Icons.Default.DirectionsCar,
                                            contentDescription = null,
                                            tint = colors.steelHighlight,
                                            modifier = Modifier.size(21.dp)
                                        )
                                        Spacer(modifier = Modifier.width(8.dp))
                                        Column {
                                            EngravedText(text = v.name, style = MaterialTheme.typography.titleMedium)
                                            EngravedLabel(
                                                text = "Placa ${v.plate.ifBlank { "—" }} • ${String.format("%.0f", v.odometerKm)} km",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textMuted,
                                                autoSize = true
                                            )
                                        }
                                    }
                                    Spacer(modifier = Modifier.width(8.dp))
                                    DebossedWellBox(
                                        modifier = Modifier.widthIn(min = 112.dp, max = 148.dp),
                                        cornerRadius = 10.dp,
                                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp)
                                    ) {
                                        EngravedLabel(
                                            text = "TAXA TRABALHO",
                                            style = MaterialTheme.typography.labelSmall,
                                            textAlign = TextAlign.End,
                                            autoSize = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        EngravedText(
                                            text = "${CurrencyFormatter.formatCents(v.reimbursementRatePerKmCents)}/km",
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.POSITIVE,
                                            textAlign = TextAlign.End,
                                            autoSize = true,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Period Scope Toggle + Operational / Reimbursements Tabs
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetallicFilterChip(
                            label = "Período Ativo (${state.periodFilter.type.labelPt})",
                            selected = !includeAllPeriods,
                            accentColor = colors.telemetryCyan,
                            onClick = { includeAllPeriods = false },
                            modifier = Modifier.weight(1f).testTag("vehicle_scope_period_chip")
                        )
                        MetallicFilterChip(
                            label = "Todo o Histórico",
                            selected = includeAllPeriods,
                            accentColor = colors.warningAmber,
                            onClick = { includeAllPeriods = true },
                            modifier = Modifier.weight(1f).testTag("vehicle_scope_all_chip")
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        VehicleSectionTab.entries.forEach { tab ->
                            MetallicFilterChip(
                                label = tab.label,
                                selected = selectedTab == tab,
                                accentColor = if (tab == VehicleSectionTab.REIMBURSEMENTS) colors.warningAmber else colors.telemetryCyan,
                                onClick = { selectedTab = tab },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("vehicle_tab_${tab.name.lowercase()}")
                            )
                        }
                    }
                }
            }

            item(key = "vehicle_segmented_content") {
                AnimatedContent(
                    targetState = selectedTab,
                    transitionSpec = {
                        val forward = targetState.ordinal > initialState.ordinal
                        val dir = if (forward) 1 else -1
                        (fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                            slideInHorizontally(tween(260, easing = FastOutSlowInEasing)) { dir * it / 8 }) togetherWith
                            (fadeOut(tween(160)) +
                                slideOutHorizontally(tween(220, easing = FastOutSlowInEasing)) { -dir * it / 10 })
                    },
                    label = "vehicle_subtab_transition"
                ) { tab ->
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (tab == VehicleSectionTab.OPERATIONAL) {
                            // WORK vs PERSONAL & Cost Type Breakdown Card
                            MetallicSteelCard(
                                accent = SteelAccent.CYAN,
                                contentPadding = PaddingValues(16.dp),
                                modifier = Modifier.testTag("vehicle_operational_breakdown_card")
                            ) {
                                EngravedText(
                                    text = "Separação Operacional (WORK vs PERSONAL)",
                                    style = MaterialTheme.typography.titleMedium,
                                    tone = FinancialTone.TELEMETRY
                                )
                                Spacer(modifier = Modifier.height(6.dp))
                                DebossedWellBox(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 12.dp,
                                    contentPadding = PaddingValues(11.dp)
                                ) {
                                    JustifiedKeyValueRow(
                                        label = "Modo Trabalho (WORK)",
                                        value = CurrencyFormatter.formatCents(eventsResult.workCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.WARNING
                                    )
                                    JustifiedKeyValueRow(
                                        label = "Modo Pessoal (PERSONAL)",
                                        value = CurrencyFormatter.formatCents(eventsResult.personalCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.NEUTRAL
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    EngravedDivider()
                                    Spacer(modifier = Modifier.height(4.dp))
                                    JustifiedKeyValueRow(
                                        label = "Combustível",
                                        value = CurrencyFormatter.formatCents(eventsResult.fuelCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.NEGATIVE
                                    )
                                    JustifiedKeyValueRow(
                                        label = "Manutenção (s/ reembolso)",
                                        value = CurrencyFormatter.formatCents(eventsResult.maintenanceCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.NEGATIVE
                                    )
                                    JustifiedKeyValueRow(
                                        label = "Pedágios",
                                        value = CurrencyFormatter.formatCents(eventsResult.tollCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.NEGATIVE
                                    )
                                    JustifiedKeyValueRow(
                                        label = "Viagens / Outros (${String.format("%.1f", eventsResult.totalKm)} km)",
                                        value = CurrencyFormatter.formatCents(eventsResult.tripCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.TELEMETRY
                                    )
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    MetallicFilterChip(
                                        label = "Todos Modos",
                                        selected = selectedTripModeFilter == null,
                                        accentColor = colors.steelHighlight,
                                        onClick = { selectedTripModeFilter = null }
                                    )
                                    MetallicFilterChip(
                                        label = "WORK",
                                        selected = selectedTripModeFilter == TripMode.WORK,
                                        accentColor = colors.warningAmber,
                                        onClick = { selectedTripModeFilter = TripMode.WORK }
                                    )
                                    MetallicFilterChip(
                                        label = "PERSONAL",
                                        selected = selectedTripModeFilter == TripMode.PERSONAL,
                                        accentColor = colors.telemetryCyan,
                                        onClick = { selectedTripModeFilter = TripMode.PERSONAL }
                                    )
                                    MetallicFilterChip(
                                        label = "Combustível",
                                        selected = selectedCostTypeFilter == VehicleCostType.FUEL,
                                        accentColor = colors.expenseRed,
                                        onClick = {
                                            selectedCostTypeFilter = if (selectedCostTypeFilter == VehicleCostType.FUEL) null else VehicleCostType.FUEL
                                        }
                                    )
                                    MetallicFilterChip(
                                        label = "Manutenção",
                                        selected = selectedCostTypeFilter == VehicleCostType.MAINTENANCE,
                                        accentColor = colors.expenseRed,
                                        onClick = {
                                            selectedCostTypeFilter = if (selectedCostTypeFilter == VehicleCostType.MAINTENANCE) null else VehicleCostType.MAINTENANCE
                                        }
                                    )
                                    MetallicFilterChip(
                                        label = "Pedágio",
                                        selected = selectedCostTypeFilter == VehicleCostType.TOLL,
                                        accentColor = colors.warningAmber,
                                        onClick = {
                                            selectedCostTypeFilter = if (selectedCostTypeFilter == VehicleCostType.TOLL) null else VehicleCostType.TOLL
                                        }
                                    )
                                }
                            }

                            if (eventsResult.items.isEmpty()) {
                                MetallicSteelCard(contentPadding = PaddingValues(18.dp)) {
                                    EngravedLabel(
                                        text = "Nenhum custo operacional no período/filtro selecionado.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3
                                    )
                                }
                            } else {
                                eventsResult.items.forEach { ev ->
                                    VehicleEventPlate(event = ev)
                                }
                            }
                        } else {
                            // Dedicated Reimbursements Summary (Devido / Solicitado / Recebido / Pendente + KM vs Pedágio)
                            MetallicSteelCard(
                                accent = SteelAccent.AMBER,
                                contentPadding = PaddingValues(16.dp),
                                modifier = Modifier.testTag("reimbursement_summary_card")
                            ) {
                                EngravedText(
                                    text = "Controle Separado de Reembolsos",
                                    style = MaterialTheme.typography.titleMedium,
                                    tone = FinancialTone.WARNING
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                EngravedLabel(
                                    text = "Direitos a receber (KM e Pedágios WORK) não compõem o Saldo Disponível até o recebimento efetivo. Manutenções nunca geram reembolso.",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3
                                )
                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ReimbCounterCell("DEVIDO", reimbResult.dueCents, FinancialTone.WARNING, SteelAccent.AMBER, Modifier.weight(1f))
                                    ReimbCounterCell("SOLICITADO", reimbResult.requestedCents, FinancialTone.TELEMETRY, SteelAccent.CYAN, Modifier.weight(1f))
                                    ReimbCounterCell("RECEBIDO", reimbResult.receivedCents, FinancialTone.POSITIVE, SteelAccent.EMERALD, Modifier.weight(1f))
                                }
                                Spacer(modifier = Modifier.height(8.dp))
                                DebossedWellBox(
                                    modifier = Modifier.fillMaxWidth(),
                                    cornerRadius = 11.dp,
                                    accent = SteelAccent.AMBER,
                                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 8.dp)
                                ) {
                                    JustifiedKeyValueRow(
                                        label = "Saldo pendente (filtro)",
                                        value = CurrencyFormatter.formatCents(reimbResult.pendingCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.WARNING,
                                        glowValue = reimbResult.pendingCents > 0L
                                    )
                                    JustifiedKeyValueRow(
                                        label = "KM pendente",
                                        value = CurrencyFormatter.formatCents(reimbResult.kmPendingCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.NEUTRAL
                                    )
                                    JustifiedKeyValueRow(
                                        label = "Pedágio pendente",
                                        value = CurrencyFormatter.formatCents(reimbResult.tollPendingCents),
                                        valueStyle = NumericCompactStyle,
                                        valueTone = FinancialTone.NEUTRAL
                                    )
                                    if (!includeAllPeriods && state.summary.reimbursementsPendingDueCents != reimbResult.pendingCents) {
                                        JustifiedKeyValueRow(
                                            label = "Total pendente (geral)",
                                            value = CurrencyFormatter.formatCents(state.summary.reimbursementsPendingDueCents),
                                            valueStyle = NumericCompactStyle,
                                            valueTone = FinancialTone.TELEMETRY
                                        )
                                    }
                                }

                                Spacer(modifier = Modifier.height(10.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    MetallicFilterChip(
                                        label = "Todos",
                                        selected = selectedReimbKindFilter == null,
                                        accentColor = colors.steelHighlight,
                                        onClick = { selectedReimbKindFilter = null }
                                    )
                                    MetallicFilterChip(
                                        label = "KM",
                                        selected = selectedReimbKindFilter == ReimbursementKind.KM,
                                        accentColor = colors.telemetryCyan,
                                        onClick = { selectedReimbKindFilter = ReimbursementKind.KM },
                                        modifier = Modifier.testTag("reimb_filter_km_chip")
                                    )
                                    MetallicFilterChip(
                                        label = "Pedágios",
                                        selected = selectedReimbKindFilter == ReimbursementKind.TOLL,
                                        accentColor = colors.warningAmber,
                                        onClick = { selectedReimbKindFilter = ReimbursementKind.TOLL },
                                        modifier = Modifier.testTag("reimb_filter_toll_chip")
                                    )
                                }
                            }

                            if (reimbResult.items.isEmpty()) {
                                MetallicSteelCard(contentPadding = PaddingValues(18.dp)) {
                                    EngravedLabel(
                                        text = "Nenhum reembolso encontrado para o período e filtro selecionados.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3
                                    )
                                }
                            } else {
                                reimbResult.items.forEach { reimb ->
                                    ReimbursementPlate(
                                        item = reimb,
                                        linkedEvent = eventsById[reimb.vehicleEventId],
                                        hasAccount = state.accounts.isNotEmpty(),
                                        onRequest = { onRequestReimbursement(reimb.id) },
                                        onReceive = { onReceiveReimbursement(reimb) }
                                    )
                                }
                            }

                            if (state.summary.weeklyReimbursementCycles.isNotEmpty()) {
                                WeeklyReimbursementCyclesCard(
                                    cycles = state.summary.weeklyReimbursementCycles
                                )
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun VehicleEventPlate(event: VehicleEventEntity) {
    val colors = LocalVexFinColors.current
    val icon = when (event.costType) {
        VehicleCostType.FUEL -> Icons.Default.LocalGasStation
        VehicleCostType.MAINTENANCE -> Icons.Default.Build
        VehicleCostType.TOLL -> Icons.Default.Toll
        VehicleCostType.TRIP -> Icons.Default.Route
        else -> Icons.Default.DirectionsCar
    }

    MetallicSteelCard(
        cornerRadius = 16.dp,
        accent = if (event.tripMode == TripMode.WORK) SteelAccent.AMBER else SteelAccent.NONE,
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = colors.steelHighlight,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column {
                    EngravedText(
                        text = event.description,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2
                    )
                    val modeTag = if (event.tripMode == TripMode.WORK) "Modo Trabalho" else "Modo Pessoal"
                    val extra = buildString {
                        append(event.costType.name)
                        append(" • ")
                        append(modeTag)
                        if (event.distanceKm > 0.0) append(" • ${String.format("%.1f", event.distanceKm)} km")
                        if (!event.tollSource.isNullOrBlank()) append(" • Fonte: ${event.tollSource}")
                    }
                    EngravedLabel(
                        text = extra,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textMuted,
                        autoSize = true
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                DebossedWellBox(
                    modifier = Modifier.widthIn(min = 110.dp, max = 148.dp),
                    cornerRadius = 10.dp,
                    contentPadding = PaddingValues(horizontal = 9.dp, vertical = 5.dp)
                ) {
                    if (event.totalAmountCents > 0L) {
                        JustifiedEngravedCurrency(
                            amountCents = -event.totalAmountCents,
                            style = NumericCompactStyle,
                            tone = FinancialTone.NEGATIVE,
                            glowEnabled = true
                        )
                    } else {
                        EngravedLabel(
                            text = "${String.format("%.1f", event.distanceKm)} km",
                            style = NumericCompactStyle,
                            color = colors.telemetryCyan,
                            textAlign = TextAlign.End,
                            autoSize = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }
                Spacer(modifier = Modifier.height(3.dp))
                EngravedLabel(
                    text = CurrencyFormatter.formatShortDate(event.eventDateMillis),
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }
        }
    }
}

@Composable
private fun ReimbursementPlate(
    item: ReimbursementEntity,
    linkedEvent: VehicleEventEntity?,
    hasAccount: Boolean,
    onRequest: () -> Unit,
    onReceive: () -> Unit
) {
    val colors = LocalVexFinColors.current
    val remaining = (item.amountDueCents - item.amountReceivedCents).coerceAtLeast(0L)
    val kind = LedgerFilterHelpers.classifyReimbursementKind(item, linkedEvent)
    val detailText = LedgerFilterHelpers.formatReimbursementOriginDetail(item, linkedEvent)
    val dateLabel = CurrencyFormatter.formatShortDate(linkedEvent?.eventDateMillis ?: item.createdAtMillis)

    MetallicSteelCard(
        cornerRadius = 16.dp,
        accent = if (item.status == ReimbursementStatus.RECEIVED) SteelAccent.EMERALD else SteelAccent.AMBER,
        contentPadding = PaddingValues(14.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .clip(asymmetricChamferShape(5.dp))
                            .background(if (kind == ReimbursementKind.KM) colors.telemetryCyan.copy(alpha = 0.16f) else colors.warningAmberDim)
                            .padding(horizontal = 6.dp, vertical = 2.dp)
                    ) {
                        EngravedLabel(
                            text = kind.labelPt.uppercase(),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (kind == ReimbursementKind.KM) colors.telemetryCyan else colors.warningAmber
                        )
                    }
                    EngravedLabel(
                        text = dateLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                }
                Spacer(modifier = Modifier.height(4.dp))
                EngravedText(
                    text = item.description,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2
                )
                Spacer(modifier = Modifier.height(2.dp))
                EngravedLabel(
                    text = detailText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                    maxLines = 2
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Box(
                modifier = Modifier
                    .clip(asymmetricChamferShape(5.dp))
                    .background(
                        if (item.status == ReimbursementStatus.RECEIVED) colors.incomeGreenDim else colors.warningAmberDim
                    )
                    .padding(horizontal = 8.dp, vertical = 3.dp)
            ) {
                EngravedLabel(
                    text = item.status.name.replace("_", " "),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (item.status == ReimbursementStatus.RECEIVED) colors.incomeGreen else colors.warningAmber
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ReimbCounterCell("DEVIDO", item.amountDueCents, FinancialTone.WARNING, SteelAccent.AMBER, Modifier.weight(1f))
            ReimbCounterCell("SOLICITADO", item.amountRequestedCents, FinancialTone.TELEMETRY, SteelAccent.CYAN, Modifier.weight(1f))
            ReimbCounterCell("RECEBIDO", item.amountReceivedCents, FinancialTone.POSITIVE, SteelAccent.EMERALD, Modifier.weight(1f))
        }
        if (remaining > 0L && item.amountReceivedCents > 0L) {
            Spacer(modifier = Modifier.height(6.dp))
            JustifiedKeyValueRow(
                label = "Saldo restante a receber",
                value = CurrencyFormatter.formatCents(remaining),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.WARNING
            )
        }

        if (remaining > 0L) {
            Spacer(modifier = Modifier.height(12.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(10.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (item.status == ReimbursementStatus.PENDING_DUE) {
                    MetallicButton(
                        text = "Solicitar",
                        icon = Icons.AutoMirrored.Filled.Send,
                        tone = FinancialTone.TELEMETRY,
                        onClick = onRequest,
                        modifier = Modifier.weight(1f)
                    )
                }
                MetallicButton(
                    text = "Receber no Caixa",
                    icon = if (item.status == ReimbursementStatus.RECEIVED) Icons.Default.CheckCircle else Icons.Default.Paid,
                    tone = FinancialTone.POSITIVE,
                    enabled = hasAccount,
                    onClick = onReceive,
                    modifier = Modifier.weight(1f)
                )
            }
        }
    }
}

@Composable
private fun ReimbCounterCell(
    label: String,
    cents: Long,
    tone: FinancialTone,
    accent: SteelAccent,
    modifier: Modifier = Modifier
) {
    DebossedWellBox(
        modifier = modifier,
        cornerRadius = 11.dp,
        accent = accent,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 8.dp)
    ) {
        EngravedLabel(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            autoSize = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(4.dp))
        JustifiedEngravedCurrency(
            amountCents = cents,
            style = NumericCompactStyle,
            tone = tone,
            glowEnabled = true
        )
    }
}
