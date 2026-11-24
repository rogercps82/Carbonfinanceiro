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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import com.example.data.local.ReimbursementEntity
import com.example.data.local.VehicleEventEntity
import com.example.domain.model.CurrencyFormatter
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
import com.example.ui.components.MetallicButton
import com.example.ui.components.MetallicFilterChip
import com.example.ui.components.MetallicSteelCard
import com.example.ui.components.SteelAccent
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.theme.NumericKpiStyle
import com.example.ui.viewmodel.FinanceUiState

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

    val totalDue = state.reimbursements.sumOf { it.amountDueCents }
    val totalRequested = state.reimbursements.sumOf { it.amountRequestedCents }
    val totalReceived = state.reimbursements.sumOf { it.amountReceivedCents }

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
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        EngravedLabel(
                            text = "FROTA PESSOAL • PREPARADO AUTOVEX 2.0",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        EngravedText(
                            text = "Veículos & Custos",
                            style = MaterialTheme.typography.headlineLarge
                        )
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        MetallicButton(
                            text = "+ Veículo",
                            onClick = onOpenAddVehicle,
                            modifier = Modifier.testTag("add_vehicle_button")
                        )
                    }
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
                            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
                        ) {
                            EngravedLabel(
                                text = "CUSTO OPERACIONAL",
                                style = MaterialTheme.typography.labelSmall,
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
                            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
                        ) {
                            EngravedLabel(
                                text = "CUSTO POR KM",
                                style = MaterialTheme.typography.labelSmall,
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
                        Row(verticalAlignment = Alignment.CenterVertically) {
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
                                color = colors.telemetryCyan
                            )
                        }
                        if (state.vehicles.isNotEmpty()) {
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
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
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
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(
                                            imageVector = Icons.Default.DirectionsCar,
                                            contentDescription = null,
                                            tint = colors.steelHighlight,
                                            modifier = Modifier.size(22.dp)
                                        )
                                        Spacer(modifier = Modifier.width(10.dp))
                                        Column {
                                            EngravedText(text = v.name, style = MaterialTheme.typography.titleMedium)
                                            EngravedLabel(
                                                text = "Placa ${v.plate.ifBlank { "—" }} • ${String.format("%.0f", v.odometerKm)} km",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = colors.textMuted
                                            )
                                        }
                                    }
                                    DebossedWellBox(
                                        modifier = Modifier.width(114.dp),
                                        cornerRadius = 10.dp,
                                        contentPadding = PaddingValues(horizontal = 9.dp, vertical = 6.dp)
                                    ) {
                                        EngravedLabel(
                                            text = "TAXA TRABALHO",
                                            style = MaterialTheme.typography.labelSmall,
                                            textAlign = TextAlign.End,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                        EngravedText(
                                            text = "${CurrencyFormatter.formatCents(v.reimbursementRatePerKmCents)}/km",
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.POSITIVE,
                                            textAlign = TextAlign.End,
                                            modifier = Modifier.fillMaxWidth()
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Segmented View: Custos Operacionais vs Reembolsos (dedicated separated view!)
            item {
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
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        if (tab == VehicleSectionTab.OPERATIONAL) {
                            if (state.vehicleEvents.isEmpty()) {
                                MetallicSteelCard(contentPadding = PaddingValues(18.dp)) {
                                    EngravedLabel(
                                        text = "Nenhum custo operacional registrado. Cadastre um veículo e lance abastecimentos, manutenções, pedágios ou viagens.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3
                                    )
                                }
                            } else {
                                state.vehicleEvents.forEach { ev ->
                                    VehicleEventPlate(event = ev)
                                }
                            }
                        } else {
                            // Dedicated Reimbursements Summary (Devido / Solicitado / Recebido separated)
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
                                    text = "Apenas deslocamentos em modo Trabalho geram reembolso. Ao receber, o valor entra uma única vez no Fluxo de Caixa (sem duplicidade).",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 3
                                )
                                Spacer(modifier = Modifier.height(12.dp))
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    ReimbCounterCell("DEVIDO", totalDue, FinancialTone.WARNING, SteelAccent.AMBER, Modifier.weight(1f))
                                    ReimbCounterCell("SOLICITADO", totalRequested, FinancialTone.TELEMETRY, SteelAccent.CYAN, Modifier.weight(1f))
                                    ReimbCounterCell("RECEBIDO", totalReceived, FinancialTone.POSITIVE, SteelAccent.EMERALD, Modifier.weight(1f))
                                }
                            }

                            if (state.reimbursements.isEmpty()) {
                                MetallicSteelCard(contentPadding = PaddingValues(18.dp)) {
                                    EngravedLabel(
                                        text = "Nenhum reembolso gerado ainda. Registre uma Viagem em modo Trabalho para cálculo automático por km rodado.",
                                        style = MaterialTheme.typography.bodyMedium,
                                        maxLines = 3
                                    )
                                }
                            } else {
                                state.reimbursements.forEach { reimb ->
                                    ReimbursementPlate(
                                        item = reimb,
                                        hasAccount = state.accounts.isNotEmpty(),
                                        onRequest = { onRequestReimbursement(reimb.id) },
                                        onReceive = { onReceiveReimbursement(reimb) }
                                    )
                                }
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
                Spacer(modifier = Modifier.width(10.dp))
                Column {
                    EngravedText(text = event.description, style = MaterialTheme.typography.titleMedium)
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
                        color = colors.textMuted
                    )
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
            Column(horizontalAlignment = Alignment.End) {
                DebossedWellBox(
                    modifier = Modifier.width(116.dp),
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
    hasAccount: Boolean,
    onRequest: () -> Unit,
    onReceive: () -> Unit
) {
    val colors = LocalVexFinColors.current
    val remaining = (item.amountDueCents - item.amountReceivedCents).coerceAtLeast(0L)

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
                EngravedText(text = item.description, style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(2.dp))
                EngravedLabel(
                    text = "ID ${item.id.take(8).uppercase()} • ${String.format("%.1f", item.distanceKm)} km × ${CurrencyFormatter.formatCents(item.ratePerKmCents)}/km",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(6.dp))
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
