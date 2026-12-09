package com.example.ui.screens

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Category
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.TransactionEntity
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.rules.FinancialRulesEngine
import com.example.ui.components.CashFlowTimelineChart3D
import com.example.ui.components.CompetenceSelectorPlate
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
import com.example.ui.viewmodel.FinanceUiState
import com.example.ui.viewmodel.LedgerFilterHelpers
import com.example.ui.viewmodel.TxStatusQuickFilter
import com.example.ui.viewmodel.TxTab

@Composable
fun TransactionsScreen(
    state: FinanceUiState,
    onOpenNewTransaction: (TransactionType) -> Unit,
    onSettleRemaining: (TransactionEntity) -> Unit,
    onEditTransaction: (TransactionEntity) -> Unit = {},
    onDeleteTransaction: (TransactionEntity) -> Unit = {},
    onOpenHistory: (TransactionEntity) -> Unit = {},
    onOpenManageCategories: (TransactionType) -> Unit = {},
    onShiftMonth: (Int) -> Unit = {},
    onSelectMonthYear: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    var selectedTab by remember { mutableStateOf(TxTab.ALL) }
    var statusQuickFilter by remember { mutableStateOf(TxStatusQuickFilter.ALL) }

    val categoryMap = remember(state.categories) { state.categories.associateBy { it.id } }
    val accountMap = remember(state.accounts) { state.accounts.associateBy { it.id } }
    val lockedPeriodKeys = remember(state.periods) {
        state.periods.filter { it.status != PeriodStatus.OPEN }.map { it.periodKey }.toSet()
    }

    val periodRange = remember(state.periodFilter) { state.periodFilter.resolveRange() }
    val filterResult = remember(state.transactions, selectedTab, state.periodFilter, statusQuickFilter) {
        LedgerFilterHelpers.filterTransactionsForTab(
            transactions = state.transactions,
            tab = selectedTab,
            periodFilter = state.periodFilter,
            statusQuickFilter = statusQuickFilter
        )
    }
    val filteredTx = filterResult.items

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("transactions_list"),
            contentPadding = PaddingValues(start = 16.dp, top = 10.dp, end = 16.dp, bottom = 24.dp),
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
                            text = "RECEITAS • DESPESAS • FLUXO",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan,
                            autoSize = true
                        )
                        EngravedText(
                            text = "Lançamentos",
                            style = MaterialTheme.typography.headlineMedium,
                            autoSize = true
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        MetallicButton(
                            text = "+ Rec",
                            tone = FinancialTone.POSITIVE,
                            onClick = { onOpenNewTransaction(TransactionType.INCOME) },
                            modifier = Modifier.testTag("tx_add_income_button")
                        )
                        MetallicButton(
                            text = "+ Desp",
                            tone = FinancialTone.NEGATIVE,
                            onClick = { onOpenNewTransaction(TransactionType.EXPENSE) },
                            modifier = Modifier.testTag("tx_add_expense_button")
                        )
                    }
                }
            }

            item {
                CompetenceSelectorPlate(
                    year = state.monthlySnapshot.year,
                    monthOneBased = state.monthlySnapshot.monthOneBased,
                    periodStatus = state.monthlySnapshot.periodStatus,
                    isPartialCurrentMonth = state.monthlySnapshot.isCurrentOngoingMonth,
                    onPrevMonth = { onShiftMonth(-1) },
                    onNextMonth = { onShiftMonth(1) },
                    onSelectMonthYear = onSelectMonthYear
                )
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    TxTab.entries.forEach { tab ->
                        MetallicFilterChip(
                            label = tab.label,
                            selected = selectedTab == tab,
                            accentColor = when (tab) {
                                TxTab.INCOME -> colors.incomeGreen
                                TxTab.EXPENSE -> colors.expenseRed
                                TxTab.CASH_FLOW -> colors.telemetryCyan
                                TxTab.ALL -> colors.steelHighlight
                            },
                            onClick = { selectedTab = tab },
                            modifier = Modifier.testTag("tx_tab_${tab.name.lowercase()}")
                        )
                    }
                    MetallicFilterChip(
                        label = "Categorias",
                        selected = false,
                        accentColor = colors.telemetryCyan,
                        onClick = {
                            val defaultCatTab = if (selectedTab == TxTab.INCOME) {
                                TransactionType.INCOME
                            } else {
                                TransactionType.EXPENSE
                            }
                            onOpenManageCategories(defaultCatTab)
                        },
                        modifier = Modifier.testTag("tx_manage_categories_chip")
                    )
                }
            }

            // Status quick filter & compact twin-column 1:1 filtered totals bar
            item {
                MetallicSteelCard(
                    cornerRadius = 14.dp,
                    accent = SteelAccent.NONE,
                    specularTriggerKey = "${state.monthlySnapshot.periodKey}_${selectedTab}_${statusQuickFilter}",
                    contentPadding = PaddingValues(10.dp),
                    modifier = Modifier.testTag("tx_period_summary_card")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        TxStatusQuickFilter.entries.forEach { stFilter ->
                            MetallicFilterChip(
                                label = stFilter.label,
                                selected = statusQuickFilter == stFilter,
                                accentColor = colors.telemetryCyan,
                                onClick = { statusQuickFilter = stFilter },
                                modifier = Modifier.testTag("tx_status_filter_${stFilter.name.lowercase()}")
                            )
                        }
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 10.dp,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        JustifiedKeyValueRow(
                            label = "${state.periodFilter.type.labelPt} (${CurrencyFormatter.formatDayMonth(periodRange.first)}–${CurrencyFormatter.formatShortDate(periodRange.second)})",
                            value = "${filterResult.count} item(ns)",
                            labelStyle = MaterialTheme.typography.labelSmall,
                            valueStyle = MaterialTheme.typography.labelSmall,
                            valueTone = FinancialTone.TELEMETRY
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            when (selectedTab) {
                                TxTab.INCOME -> {
                                    Column(modifier = Modifier.weight(1f)) {
                                        EngravedLabel(
                                            text = "EFETIVADAS",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        EngravedText(
                                            text = CurrencyFormatter.formatCents(filterResult.totalEffectiveCents),
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.POSITIVE,
                                            autoSize = true
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                                        EngravedLabel(
                                            text = "PREVISTAS",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        EngravedText(
                                            text = CurrencyFormatter.formatCents(filterResult.totalPlannedCents),
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.NEUTRAL,
                                            autoSize = true
                                        )
                                    }
                                }
                                TxTab.EXPENSE -> {
                                    Column(modifier = Modifier.weight(1f)) {
                                        EngravedLabel(
                                            text = "EFETIVADAS",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        EngravedText(
                                            text = CurrencyFormatter.formatCents(filterResult.totalEffectiveCents),
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.NEGATIVE,
                                            autoSize = true
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                                        EngravedLabel(
                                            text = "PREVISTAS",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        EngravedText(
                                            text = CurrencyFormatter.formatCents(filterResult.totalPlannedCents),
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.NEUTRAL,
                                            autoSize = true
                                        )
                                    }
                                }
                                else -> {
                                    Column(modifier = Modifier.weight(1f)) {
                                        EngravedLabel(
                                            text = "ENTRADAS",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        EngravedText(
                                            text = CurrencyFormatter.formatCents(filterResult.effectiveIncomeCents),
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.POSITIVE,
                                            autoSize = true
                                        )
                                    }
                                    Column(modifier = Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                                        EngravedLabel(
                                            text = "SAÍDAS",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = colors.textMuted
                                        )
                                        EngravedText(
                                            text = CurrencyFormatter.formatCents(filterResult.effectiveExpenseCents),
                                            style = NumericCompactStyle,
                                            tone = FinancialTone.NEGATIVE,
                                            autoSize = true
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item(key = "cashflow_tab_panel") {
                AnimatedVisibility(
                    visible = selectedTab == TxTab.CASH_FLOW,
                    enter = fadeIn(tween(240, easing = FastOutSlowInEasing)) +
                        expandVertically(tween(260, easing = FastOutSlowInEasing)),
                    exit = fadeOut(tween(160)) + shrinkVertically(tween(200))
                ) {
                    MetallicSteelCard(
                        accent = SteelAccent.CYAN,
                        contentPadding = PaddingValues(16.dp)
                    ) {
                        EngravedText(
                            text = "Fluxo de Caixa Efetivo vs Projetado",
                            style = MaterialTheme.typography.titleMedium,
                            tone = FinancialTone.TELEMETRY
                        )
                        EngravedLabel(
                            text = "Período: ${state.periodFilter.type.labelPt} • ${
                                CurrencyFormatter.formatMonthLabel(
                                    CurrencyFormatter.formatMonthKey(state.periodFilter.referenceMillis)
                                )
                            }",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted
                        )
                        Spacer(modifier = Modifier.height(8.dp))
                        DebossedWellBox(
                            modifier = Modifier.fillMaxWidth(),
                            cornerRadius = 12.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
                        ) {
                            JustifiedKeyValueRow(
                                label = "Entradas efetivas",
                                value = CurrencyFormatter.formatCents(state.summary.periodIncomeEffectiveCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.POSITIVE,
                                glowValue = true
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            JustifiedKeyValueRow(
                                label = "Saídas efetivas",
                                value = CurrencyFormatter.formatCents(state.summary.periodExpenseEffectiveCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.NEGATIVE,
                                glowValue = true
                            )
                            if (state.summary.reimbursementInflowsEffectiveCents > 0L) {
                                Spacer(modifier = Modifier.height(4.dp))
                                JustifiedKeyValueRow(
                                    label = "Reembolsos (fluxo único)",
                                    value = CurrencyFormatter.formatCents(state.summary.reimbursementInflowsEffectiveCents),
                                    valueStyle = NumericCompactStyle,
                                    valueTone = FinancialTone.TELEMETRY
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        CashFlowTimelineChart3D(points = state.summary.cashFlowTimeline)
                    }
                }
            }

            if (filteredTx.isEmpty()) {
                item(key = "empty_tx") {
                    MetallicSteelCard(
                        modifier = Modifier.animateItem(),
                        contentPadding = PaddingValues(22.dp)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ReceiptLong,
                                contentDescription = null,
                                tint = colors.textMuted,
                                modifier = Modifier.size(36.dp)
                            )
                            Spacer(modifier = Modifier.height(10.dp))
                            EngravedText(
                                text = "Nenhum lançamento no período/filtro",
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            EngravedLabel(
                                text = "Ajuste o período, a aba ou os filtros acima — ou use os botões + Rec / + Desp para registrar novos lançamentos.",
                                style = MaterialTheme.typography.bodySmall,
                                maxLines = 3
                            )
                        }
                    }
                }
            } else {
                items(filteredTx, key = { it.id }) { tx ->
                    val catName = categoryMap[tx.categoryId]?.name ?: "Categoria"
                    val accName = accountMap[tx.accountId]?.name ?: "Conta"
                    val periodKey = CurrencyFormatter.formatMonthKey(tx.competencyDateMillis)
                    val isLocked = periodKey in lockedPeriodKeys
                    Box(
                        modifier = Modifier.animateItem(
                            fadeInSpec = tween(320, easing = FastOutSlowInEasing),
                            placementSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessLow),
                            fadeOutSpec = tween(240, easing = FastOutSlowInEasing)
                        )
                    ) {
                        TransactionMetallicRow(
                            tx = tx,
                            categoryName = catName,
                            accountName = accName,
                            isPeriodLocked = isLocked,
                            onSettleRemaining = { onSettleRemaining(tx) },
                            onEdit = { onEditTransaction(tx) },
                            onDelete = { onDeleteTransaction(tx) },
                            onViewHistory = { onOpenHistory(tx) }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
        }
    }
}

@Composable
private fun TransactionMetallicRow(
    tx: TransactionEntity,
    categoryName: String,
    accountName: String,
    isPeriodLocked: Boolean,
    onSettleRemaining: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
    onViewHistory: () -> Unit
) {
    val colors = LocalVexFinColors.current
    var showMenu by remember { mutableStateOf(false) }
    val isProtectedExternal = tx.externalSource != ExternalSourceSystem.MANUAL ||
        tx.syncState != SyncState.LOCAL_ONLY ||
        tx.reimbursementId != null ||
        tx.vehicleId != null
    val accent = when (tx.type) {
        TransactionType.INCOME -> SteelAccent.EMERALD
        TransactionType.EXPENSE -> SteelAccent.CRIMSON
        TransactionType.TRANSFER -> SteelAccent.CYAN
    }
    val tone = when (tx.type) {
        TransactionType.INCOME -> FinancialTone.POSITIVE
        TransactionType.EXPENSE -> FinancialTone.NEGATIVE
        TransactionType.TRANSFER -> FinancialTone.TELEMETRY
    }

    val remaining = (tx.plannedAmountCents - tx.effectiveAmountCents).coerceAtLeast(0L)
    val canSettle = remaining > 0L && tx.status != TransactionStatus.CANCELLED

    MetallicSteelCard(
        accent = accent,
        cornerRadius = 16.dp,
        contentPadding = PaddingValues(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.Top
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    EngravedText(
                        text = tx.title,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isPeriodLocked) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Período fechado",
                            tint = colors.warningAmber,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    if (tx.recurrence != RecurrenceFrequency.NONE) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.Repeat,
                            contentDescription = "Recorrente",
                            tint = colors.telemetryCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                    if (isProtectedExternal) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.Lock,
                            contentDescription = "Lançamento vinculado / protegido",
                            tint = colors.telemetryCyan,
                            modifier = Modifier.size(14.dp)
                        )
                    }
                }
                Spacer(modifier = Modifier.height(5.dp))
                EngravedLabel(
                    text = "$categoryName • $accountName • ${CurrencyFormatter.formatShortDate(tx.competencyDateMillis)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    autoSize = true
                )
            }
            Spacer(modifier = Modifier.width(6.dp))
            Row(verticalAlignment = Alignment.Top) {
                Column(horizontalAlignment = Alignment.End) {
                    val signedCents = if (tx.type == TransactionType.EXPENSE) -tx.plannedAmountCents else tx.plannedAmountCents
                    DebossedWellBox(
                        modifier = Modifier.widthIn(min = 104.dp, max = 142.dp),
                        cornerRadius = 10.dp,
                        accent = accent,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
                    ) {
                        JustifiedEngravedCurrency(
                            amountCents = signedCents,
                            showPositiveSign = tx.type == TransactionType.INCOME,
                            style = NumericCompactStyle,
                            tone = tone,
                            glowEnabled = true
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    StatusTagPill(status = tx.status)
                }
                Box {
                    IconButton(
                        onClick = { showMenu = true },
                        modifier = Modifier
                            .size(48.dp)
                            .testTag("tx_menu_${tx.id.take(8)}")
                    ) {
                        Icon(
                            imageVector = Icons.Default.MoreVert,
                            contentDescription = "Ações do lançamento ${tx.title}",
                            tint = colors.textSecondary
                        )
                    }
                    DropdownMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                        modifier = Modifier.background(colors.graphiteSurface)
                    ) {
                        DropdownMenuItem(
                            text = { Text("Editar", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Edit,
                                    contentDescription = null,
                                    tint = colors.telemetryCyan
                                )
                            },
                            onClick = {
                                showMenu = false
                                onEdit()
                            },
                            modifier = Modifier.testTag("tx_action_edit_${tx.id.take(8)}")
                        )
                        DropdownMenuItem(
                            text = { Text("Consultar histórico", color = colors.textPrimary) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.History,
                                    contentDescription = null,
                                    tint = colors.steelHighlight
                                )
                            },
                            onClick = {
                                showMenu = false
                                onViewHistory()
                            },
                            modifier = Modifier.testTag("tx_action_history_${tx.id.take(8)}")
                        )
                        DropdownMenuItem(
                            text = { Text("Excluir", color = colors.expenseRedBright) },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.DeleteOutline,
                                    contentDescription = null,
                                    tint = colors.expenseRedBright
                                )
                            },
                            onClick = {
                                showMenu = false
                                onDelete()
                            },
                            modifier = Modifier.testTag("tx_action_delete_${tx.id.take(8)}")
                        )
                    }
                }
            }
        }

        if (tx.status == TransactionStatus.PARTIALLY_SETTLED || canSettle || !tx.reimbursementId.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(10.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(8.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    JustifiedKeyValueRow(
                        label = "Efetivado",
                        value = CurrencyFormatter.formatCents(tx.effectiveAmountCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = tone
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    JustifiedKeyValueRow(
                        label = "Previsto",
                        value = CurrencyFormatter.formatCents(tx.plannedAmountCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                    if (!tx.reimbursementId.isNullOrBlank()) {
                        Spacer(modifier = Modifier.height(2.dp))
                        EngravedLabel(
                            text = "Vinculado a Reembolso",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                    }
                }
                if (canSettle) {
                    Spacer(modifier = Modifier.width(10.dp))
                    MetallicButton(
                        text = "Efetivar",
                        icon = Icons.Default.CheckCircle,
                        tone = tone,
                        onClick = onSettleRemaining,
                        modifier = Modifier.testTag("settle_tx_${tx.id.take(6)}")
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusTagPill(status: TransactionStatus) {
    val colors = LocalVexFinColors.current
    val (label, bg, fg) = when (status) {
        TransactionStatus.SETTLED -> Triple("EFETIVADO", colors.incomeGreenDim, colors.incomeGreen)
        TransactionStatus.PARTIALLY_SETTLED -> Triple("PARCIAL", colors.warningAmberDim, colors.warningAmber)
        TransactionStatus.DUE -> Triple("A VENCER", colors.expenseRedDim, colors.expenseRedBright)
        TransactionStatus.PLANNED -> Triple("PREVISTO", colors.graphiteElevated, colors.textSecondary)
        TransactionStatus.CANCELLED -> Triple("CANCELADO", colors.graphiteDeep, colors.textMuted)
    }
    val animatedBg by animateColorAsState(
        targetValue = bg,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "status_pill_bg"
    )
    val animatedFg by animateColorAsState(
        targetValue = fg,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "status_pill_fg"
    )
    Box(
        modifier = Modifier
            .clip(asymmetricChamferShape(5.dp))
            .background(animatedBg)
            .padding(horizontal = 7.dp, vertical = 2.dp)
    ) {
        AnimatedContent(
            targetState = label,
            transitionSpec = {
                fadeIn(tween(340, easing = FastOutSlowInEasing)) togetherWith
                    fadeOut(tween(240, easing = FastOutSlowInEasing))
            },
            label = "status_pill_label"
        ) { targetLabel ->
            EngravedLabel(
                text = targetLabel,
                style = MaterialTheme.typography.labelSmall,
                color = animatedFg
            )
        }
    }
}
