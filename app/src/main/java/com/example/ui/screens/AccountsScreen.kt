package com.example.ui.screens

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.AccountEntity
import com.example.domain.model.AccountType
import com.example.domain.model.AuditLogFormatter
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.PeriodStatus
import com.example.ui.components.AnimatedEngravedCurrency
import com.example.ui.components.AnimatedEngravedValue
import com.example.ui.components.CompetenceSelectorPlate
import com.example.ui.components.DebossedWellBox
import com.example.ui.components.EngravedDivider
import com.example.ui.components.EngravedLabel
import com.example.ui.components.EngravedText
import com.example.ui.components.FinancialTone
import com.example.ui.components.JustifiedKeyValueRow
import com.example.ui.components.MetallicButton
import com.example.ui.components.MetallicFilterChip
import com.example.ui.components.MetallicGaugeBar3D
import com.example.ui.components.MetallicSteelCard
import com.example.ui.components.PeriodConferenceDialog
import com.example.ui.components.ReopenPeriodDialog
import com.example.ui.components.SteelAccent
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.theme.NumericKpiStyle
import com.example.ui.viewmodel.FinanceUiState

private enum class AccountsSubTab(val label: String) {
    WALLET("Contas & Cartões"),
    CLOSING("Fechamento")
}

@Composable
fun AccountsScreen(
    state: FinanceUiState,
    onOpenNewAccount: () -> Unit,
    onOpenTransfer: () -> Unit,
    onUpdatePeriodStatus: (String, PeriodStatus) -> Unit,
    onShiftMonth: (Int) -> Unit = {},
    onSelectMonthYear: (Int, Int) -> Unit = { _, _ -> },
    onCloseOrReconcilePeriod: (String, PeriodStatus, String) -> Unit = { key, st, _ -> onUpdatePeriodStatus(key, st) },
    onReopenPeriod: (String, String) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val bankAccounts = remember(state.accounts) { state.accounts.filter { it.type != AccountType.CREDIT_CARD } }
    val creditCards = remember(state.accounts) { state.accounts.filter { it.type == AccountType.CREDIT_CARD } }
    val snapshot = state.monthlySnapshot
    val selectedMonthKey = snapshot.periodKey
    val currentPeriodStatus = snapshot.periodStatus
    val closingSnapshot = state.selectedPeriodClosingSnapshot
    val divergence = state.selectedPeriodDivergence

    var selectedSubTab by rememberSaveable { mutableStateOf(AccountsSubTab.WALLET) }
    var pendingConferenceTarget by remember { mutableStateOf<PeriodStatus?>(null) }
    var showReopenDialog by remember { mutableStateOf(false) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("accounts_list"),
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
                            text = "BANCOS • CARTÕES • PERÍODOS",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.incomeGreen,
                            autoSize = true
                        )
                        EngravedText(
                            text = "Contas & Cartões",
                            style = MaterialTheme.typography.headlineMedium,
                            autoSize = true
                        )
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    MetallicButton(
                        text = "Nova Conta",
                        icon = Icons.Default.Add,
                        tone = FinancialTone.POSITIVE,
                        onClick = onOpenNewAccount,
                        modifier = Modifier.testTag("add_account_button")
                    )
                }
            }

            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("accounts_subtabs_row"),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    AccountsSubTab.entries.forEach { tab ->
                        MetallicFilterChip(
                            label = tab.label,
                            selected = selectedSubTab == tab,
                            accentColor = if (tab == AccountsSubTab.CLOSING && divergence?.hasDivergence == true) {
                                colors.warningAmber
                            } else {
                                colors.incomeGreen
                            },
                            onClick = { selectedSubTab = tab },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("accounts_subtab_${tab.name.lowercase()}")
                        )
                    }
                }
            }

            if (selectedSubTab == AccountsSubTab.WALLET) {
                // Credit Cards Section
                item {
                    SectionPlateHeader(
                        title = "Cartões de Crédito & Faturas",
                        subtitle = "Limites disponíveis e faturas abertas",
                        icon = Icons.Default.CreditCard
                    )
                }

                if (creditCards.isEmpty()) {
                    item {
                        MetallicSteelCard(contentPadding = PaddingValues(16.dp)) {
                            EngravedLabel(
                                text = "Nenhum cartão de crédito cadastrado. Cadastre um cartão em 'Nova Conta' selecionando o tipo Cartão de Crédito.",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3
                            )
                        }
                    }
                } else {
                    items(creditCards, key = { it.id }) { card ->
                        val spent = state.accountBalances[card.id] ?: 0L
                        Box(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(320, easing = FastOutSlowInEasing),
                                placementSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessLow),
                                fadeOutSpec = tween(240, easing = FastOutSlowInEasing)
                            )
                        ) {
                            CreditCardSteelPlate(card = card, invoiceSpentCents = spent)
                        }
                    }
                }

                // Bank Accounts Section
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SectionPlateHeader(
                            title = "Contas Bancárias & Liquidez",
                            subtitle = "${bankAccounts.size} ativa(s)",
                            icon = Icons.Default.AccountBalance,
                            modifier = Modifier.weight(1f)
                        )
                        if (bankAccounts.size >= 2) {
                            Spacer(modifier = Modifier.width(8.dp))
                            MetallicButton(
                                text = "Transferir",
                                icon = Icons.AutoMirrored.Filled.CompareArrows,
                                onClick = onOpenTransfer,
                                modifier = Modifier.testTag("accounts_transfer_button")
                            )
                        }
                    }
                }

                if (bankAccounts.isEmpty()) {
                    item {
                        MetallicSteelCard(contentPadding = PaddingValues(16.dp)) {
                            EngravedLabel(
                                text = "Nenhuma conta bancária cadastrada. Toque em 'Nova Conta' para iniciar seu controle patrimonial.",
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 3
                            )
                        }
                    }
                } else {
                    items(bankAccounts, key = { it.id }) { acc ->
                        val bal = state.accountBalances[acc.id] ?: acc.initialBalanceCents
                        Box(
                            modifier = Modifier.animateItem(
                                fadeInSpec = tween(320, easing = FastOutSlowInEasing),
                                placementSpec = spring(dampingRatio = 0.82f, stiffness = Spring.StiffnessLow),
                                fadeOutSpec = tween(240, easing = FastOutSlowInEasing)
                            )
                        ) {
                            BankAccountPlate(account = acc, balanceCents = bal)
                        }
                    }
                }
            } else {
                // Multi-Month Fechamento Mensal para Conferência & Proteção de Períodos
                item {
                    CompetenceSelectorPlate(
                        year = snapshot.year,
                        monthOneBased = snapshot.monthOneBased,
                        periodStatus = currentPeriodStatus,
                        isPartialCurrentMonth = snapshot.isCurrentOngoingMonth,
                        onPrevMonth = { onShiftMonth(-1) },
                        onNextMonth = { onShiftMonth(1) },
                        onSelectMonthYear = onSelectMonthYear
                    )
                }

                item {
                    MetallicSteelCard(
                        accent = when {
                            divergence?.hasDivergence == true -> SteelAccent.AMBER
                            currentPeriodStatus == PeriodStatus.CLOSED -> SteelAccent.AMBER
                            currentPeriodStatus == PeriodStatus.RECONCILED -> SteelAccent.CYAN
                            else -> SteelAccent.NONE
                        },
                    specularTriggerKey = selectedMonthKey,
                    contentPadding = PaddingValues(18.dp),
                    modifier = Modifier.testTag("period_lock_card")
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
                                imageVector = when (currentPeriodStatus) {
                                    PeriodStatus.CLOSED -> Icons.Default.Lock
                                    PeriodStatus.RECONCILED -> Icons.Default.VerifiedUser
                                    PeriodStatus.OPEN -> Icons.Default.LockOpen
                                },
                                contentDescription = null,
                                tint = when (currentPeriodStatus) {
                                    PeriodStatus.CLOSED -> colors.warningAmber
                                    PeriodStatus.RECONCILED -> colors.telemetryCyan
                                    PeriodStatus.OPEN -> colors.incomeGreen
                                },
                                modifier = Modifier.size(20.dp)
                            )
                            Spacer(modifier = Modifier.width(10.dp))
                            Column {
                                EngravedText(
                                    text = "Fechamento Mensal (${snapshot.periodLabel})",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                EngravedLabel(
                                    text = "Conferência do mês $selectedMonthKey com snapshot imutável em auditoria.",
                                    style = MaterialTheme.typography.bodySmall,
                                    maxLines = 2
                                )
                            }
                        }
                    }

                    if (divergence?.hasDivergence == true) {
                        Spacer(modifier = Modifier.height(10.dp))
                        DebossedWellBox(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("accounts_period_divergence_banner"),
                            cornerRadius = 12.dp,
                            accent = SteelAccent.AMBER,
                            contentPadding = PaddingValues(11.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Default.Warning,
                                    contentDescription = null,
                                    tint = colors.warningAmber,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                EngravedLabel(
                                    text = "Divergência Pós-Fechamento: ${divergence.divergenceMessages.joinToString(" • ")}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.warningAmber,
                                    maxLines = 3
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(10.dp))

                    // Resumo atual da competência para conferência
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 12.dp,
                        contentPadding = PaddingValues(12.dp)
                    ) {
                        EngravedLabel(
                            text = "RESUMO ATUAL DA COMPETÊNCIA",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        Spacer(modifier = Modifier.height(5.dp))
                        JustifiedKeyValueRow(
                            label = "Receitas efetivas",
                            value = CurrencyFormatter.formatCents(snapshot.incomeEffectiveCents),
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.POSITIVE
                        )
                        JustifiedKeyValueRow(
                            label = "Receitas previstas",
                            value = CurrencyFormatter.formatCents(snapshot.incomePlannedCents),
                            labelStyle = MaterialTheme.typography.labelSmall,
                            valueStyle = MaterialTheme.typography.labelSmall,
                            labelColor = colors.textMuted,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        JustifiedKeyValueRow(
                            label = "Despesas efetivas",
                            value = CurrencyFormatter.formatCents(snapshot.expenseEffectiveCents),
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEGATIVE
                        )
                        JustifiedKeyValueRow(
                            label = "Despesas previstas",
                            value = CurrencyFormatter.formatCents(snapshot.expensePlannedCents),
                            labelStyle = MaterialTheme.typography.labelSmall,
                            valueStyle = MaterialTheme.typography.labelSmall,
                            labelColor = colors.textMuted,
                            valueTone = FinancialTone.NEUTRAL
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        EngravedDivider()
                        Spacer(modifier = Modifier.height(4.dp))
                        JustifiedKeyValueRow(
                            label = "Resultado Efetivo",
                            value = CurrencyFormatter.formatCents(snapshot.netEffectiveCents, showPositiveSign = true),
                            valueStyle = NumericCompactStyle,
                            valueTone = if (snapshot.netEffectiveCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                            glowValue = true
                        )
                        Spacer(modifier = Modifier.height(3.dp))
                        JustifiedKeyValueRow(
                            label = "A Receber no mês",
                            value = CurrencyFormatter.formatCents(snapshot.receivableInMonthCents),
                            labelStyle = MaterialTheme.typography.labelSmall,
                            valueStyle = MaterialTheme.typography.labelSmall,
                            valueTone = FinancialTone.POSITIVE
                        )
                        JustifiedKeyValueRow(
                            label = "A Pagar no mês",
                            value = CurrencyFormatter.formatCents(snapshot.payableInMonthCents),
                            labelStyle = MaterialTheme.typography.labelSmall,
                            valueStyle = MaterialTheme.typography.labelSmall,
                            valueTone = if (snapshot.payableInMonthCents > 0L) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Reembolsos pendentes",
                            value = CurrencyFormatter.formatCents(snapshot.pendingReimbursementsInMonthCents),
                            labelStyle = MaterialTheme.typography.labelSmall,
                            valueStyle = MaterialTheme.typography.labelSmall,
                            valueTone = if (snapshot.pendingReimbursementsInMonthCents > 0L) FinancialTone.WARNING else FinancialTone.NEUTRAL
                        )
                        JustifiedKeyValueRow(
                            label = "Itens em aberto • Cancelados",
                            value = "${snapshot.openItemsCount} • ${snapshot.cancelledItemsCount}",
                            labelStyle = MaterialTheme.typography.labelSmall,
                            valueStyle = MaterialTheme.typography.labelSmall
                        )
                    }

                    if (closingSnapshot != null) {
                        Spacer(modifier = Modifier.height(10.dp))
                        DebossedWellBox(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("latest_closing_snapshot_well"),
                            cornerRadius = 12.dp,
                            accent = SteelAccent.CYAN,
                            contentPadding = PaddingValues(12.dp)
                        ) {
                            EngravedLabel(
                                text = "ÚLTIMO SNAPSHOT CONGELADO (${CurrencyFormatter.formatShortDate(closingSnapshot.snapshotTimestampMillis)})",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.telemetryCyan,
                                autoSize = true
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            JustifiedKeyValueRow(
                                label = "Receitas congeladas",
                                value = CurrencyFormatter.formatCents(closingSnapshot.effectiveIncomeCents),
                                labelStyle = MaterialTheme.typography.labelSmall,
                                valueStyle = MaterialTheme.typography.labelSmall,
                                valueTone = FinancialTone.POSITIVE
                            )
                            JustifiedKeyValueRow(
                                label = "Despesas congeladas",
                                value = CurrencyFormatter.formatCents(closingSnapshot.effectiveExpenseCents),
                                labelStyle = MaterialTheme.typography.labelSmall,
                                valueStyle = MaterialTheme.typography.labelSmall,
                                valueTone = FinancialTone.NEGATIVE
                            )
                            JustifiedKeyValueRow(
                                label = "Líquido congelado",
                                value = CurrencyFormatter.formatCents(closingSnapshot.netEffectiveCents, showPositiveSign = true),
                                labelStyle = MaterialTheme.typography.labelSmall,
                                valueStyle = MaterialTheme.typography.labelSmall,
                                valueTone = FinancialTone.TELEMETRY
                            )
                            if (closingSnapshot.note.isNotBlank()) {
                                Spacer(modifier = Modifier.height(3.dp))
                                EngravedLabel(
                                    text = "Obs.: ${closingSnapshot.note}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                    maxLines = 2
                                )
                            }
                        }
                    }

                    if (state.selectedPeriodAuditLogs.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(10.dp))
                        EngravedLabel(
                            text = "AUDITORIA DA COMPETÊNCIA (${state.selectedPeriodAuditLogs.size})",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.steelHighlight
                        )
                        Spacer(modifier = Modifier.height(4.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            state.selectedPeriodAuditLogs.take(3).forEach { log ->
                                EngravedLabel(
                                    text = "• ${CurrencyFormatter.formatShortDate(log.timestampMillis)}: ${AuditLogFormatter.formatHeadline(log.summary)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                    maxLines = 2
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(14.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        MetallicButton(
                            text = if (currentPeriodStatus == PeriodStatus.RECONCILED) "Conciliado" else "Conciliar",
                            icon = Icons.Default.VerifiedUser,
                            tone = FinancialTone.TELEMETRY,
                            enabled = currentPeriodStatus != PeriodStatus.RECONCILED,
                            onClick = { pendingConferenceTarget = PeriodStatus.RECONCILED },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("period_status_reconciled")
                        )
                        MetallicButton(
                            text = if (currentPeriodStatus == PeriodStatus.CLOSED) "Fechado" else "Fechar Mês",
                            icon = Icons.Default.Lock,
                            tone = FinancialTone.WARNING,
                            enabled = currentPeriodStatus != PeriodStatus.CLOSED,
                            onClick = { pendingConferenceTarget = PeriodStatus.CLOSED },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("period_status_closed")
                        )
                    }

                    if (currentPeriodStatus != PeriodStatus.OPEN) {
                        Spacer(modifier = Modifier.height(8.dp))
                        MetallicButton(
                            text = "Reabrir Período (Auditado)",
                            icon = Icons.Default.LockOpen,
                            tone = FinancialTone.POSITIVE,
                            onClick = { showReopenDialog = true },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("period_status_open")
                        )
                    }

                    if (state.periods.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(12.dp))
                        EngravedDivider()
                        Spacer(modifier = Modifier.height(10.dp))
                        EngravedLabel(
                            text = "PERÍODOS REGISTRADOS (${state.periods.size})",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.telemetryCyan
                        )
                        Spacer(modifier = Modifier.height(6.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            state.periods.sortedByDescending { it.periodKey }.forEach { period ->
                                val parsed = period.periodKey.split("-")
                                val pYear = parsed.getOrNull(0)?.toIntOrNull()
                                val pMonth = parsed.getOrNull(1)?.toIntOrNull()
                                val chipAccent = when (period.status) {
                                    PeriodStatus.CLOSED -> colors.warningAmber
                                    PeriodStatus.RECONCILED -> colors.telemetryCyan
                                    PeriodStatus.OPEN -> colors.incomeGreen
                                }
                                MetallicFilterChip(
                                    label = "${CurrencyFormatter.formatMonthLabel(period.periodKey)} (${period.status.name.take(4)})",
                                    selected = period.periodKey == selectedMonthKey,
                                    accentColor = chipAccent,
                                    onClick = {
                                        if (pYear != null && pMonth != null) {
                                            onSelectMonthYear(pYear, pMonth)
                                        }
                                    },
                                    modifier = Modifier.testTag("period_chip_saved_${period.periodKey}")
                                )
                            }
                        }
                    }
                }
            }
            }
        }

        pendingConferenceTarget?.let { targetStatus ->
            PeriodConferenceDialog(
                snapshot = snapshot,
                targetStatus = targetStatus,
                currentDivergence = divergence,
                onDismiss = { pendingConferenceTarget = null },
                onConfirm = { note ->
                    pendingConferenceTarget = null
                    onCloseOrReconcilePeriod(selectedMonthKey, targetStatus, note)
                }
            )
        }

        if (showReopenDialog) {
            ReopenPeriodDialog(
                periodKey = selectedMonthKey,
                currentStatus = currentPeriodStatus,
                onDismiss = { showReopenDialog = false },
                onConfirm = { reason ->
                    showReopenDialog = false
                    onReopenPeriod(selectedMonthKey, reason)
                }
            )
        }
    }
}

@Composable
private fun BankAccountPlate(
    account: AccountEntity,
    balanceCents: Long
) {
    val colors = LocalVexFinColors.current
    val accent = if (balanceCents >= 0L) SteelAccent.EMERALD else SteelAccent.CRIMSON
    MetallicSteelCard(
        accent = accent,
        contentPadding = PaddingValues(16.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                EngravedText(text = account.name, style = MaterialTheme.typography.titleMedium)
                Spacer(modifier = Modifier.height(2.dp))
                val suffix = if (account.lastFourDigits.isNotBlank()) " • Final ${account.lastFourDigits}" else ""
                EngravedLabel(
                    text = "${account.institution}$suffix",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    autoSize = true
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            DebossedWellBox(
                modifier = Modifier.widthIn(min = 124.dp, max = 160.dp),
                cornerRadius = 11.dp,
                accent = accent,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
            ) {
                AnimatedEngravedCurrency(
                    amountCents = balanceCents,
                    style = NumericKpiStyle,
                    glowEnabled = true,
                    justified = true
                )
            }
        }
    }
}

@Composable
private fun CreditCardSteelPlate(
    card: AccountEntity,
    invoiceSpentCents: Long
) {
    val colors = LocalVexFinColors.current
    val available = (card.creditLimitCents - invoiceSpentCents).coerceAtLeast(0L)
    val usageRatio = if (card.creditLimitCents > 0L) {
        (invoiceSpentCents.toFloat() / card.creditLimitCents.toFloat()).coerceIn(0f, 1f)
    } else 0f

    MetallicSteelCard(
        cornerRadius = 22.dp,
        accent = if (usageRatio > 0.8f) SteelAccent.CRIMSON else SteelAccent.CYAN,
        contentPadding = PaddingValues(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                EngravedLabel(
                    text = card.institution.uppercase(),
                    style = MaterialTheme.typography.labelSmall,
                    autoSize = true
                )
                EngravedText(
                    text = card.name,
                    style = MaterialTheme.typography.titleLarge,
                    autoSize = true
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            DebossedWellBox(
                cornerRadius = 9.dp,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 5.dp)
            ) {
                EngravedLabel(
                    text = "•••• ${card.lastFourDigits.ifBlank { "0000" }}",
                    style = NumericCompactStyle,
                    color = colors.textPrimary
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DebossedWellBox(
                modifier = Modifier.weight(1f),
                cornerRadius = 12.dp,
                accent = if (invoiceSpentCents > 0L) SteelAccent.CRIMSON else SteelAccent.NONE,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
            ) {
                EngravedLabel(
                    text = "FATURA ATUAL",
                    style = MaterialTheme.typography.labelSmall,
                    autoSize = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                AnimatedEngravedCurrency(
                    amountCents = invoiceSpentCents,
                    style = NumericKpiStyle,
                    tone = if (invoiceSpentCents > 0L) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL,
                    glowEnabled = invoiceSpentCents > 0L,
                    justified = true
                )
            }
            DebossedWellBox(
                modifier = Modifier.weight(1f),
                cornerRadius = 12.dp,
                accent = SteelAccent.EMERALD,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
            ) {
                EngravedLabel(
                    text = "LIMITE DISPONÍVEL",
                    style = MaterialTheme.typography.labelSmall,
                    autoSize = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                AnimatedEngravedCurrency(
                    amountCents = available,
                    style = NumericKpiStyle,
                    tone = FinancialTone.POSITIVE,
                    glowEnabled = false,
                    justified = true
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // 3D Machined Brushed-Steel executive limit gauge bar
        MetallicGaugeBar3D(
            progress = usageRatio,
            barColor = if (usageRatio > 0.8f) colors.expenseRed else colors.incomeGreen,
            height = 12.dp,
            shimmerTriggerKey = card.id to invoiceSpentCents
        )

        Spacer(modifier = Modifier.height(10.dp))
        EngravedDivider()
        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            AnimatedEngravedValue(
                text = "Limite Total: ${CurrencyFormatter.formatCents(card.creditLimitCents)}",
                style = MaterialTheme.typography.labelSmall,
                tone = FinancialTone.NEUTRAL,
                autoSize = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(8.dp))
            EngravedLabel(
                text = "Fecha dia ${card.closingDay ?: "—"} • Vence dia ${card.dueDay ?: "—"}",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
                autoSize = true
            )
        }
    }
}
