package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CreditCard
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.LockOpen
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.local.AccountEntity
import com.example.domain.model.AccountType
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.PeriodStatus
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

@Composable
fun AccountsScreen(
    state: FinanceUiState,
    onOpenNewAccount: () -> Unit,
    onOpenTransfer: () -> Unit,
    onUpdatePeriodStatus: (String, PeriodStatus) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val bankAccounts = remember(state.accounts) { state.accounts.filter { it.type != AccountType.CREDIT_CARD } }
    val creditCards = remember(state.accounts) { state.accounts.filter { it.type == AccountType.CREDIT_CARD } }
    val currentMonthKey = remember { CurrencyFormatter.formatMonthKey(System.currentTimeMillis()) }
    val currentPeriodStatus = state.periods.firstOrNull { it.periodKey == currentMonthKey }?.status ?: PeriodStatus.OPEN

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .testTag("accounts_list"),
            contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column {
                        EngravedLabel(
                            text = "BANCOS • CARTÕES • PERÍODOS",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.incomeGreen
                        )
                        EngravedText(
                            text = "Contas & Cartões",
                            style = MaterialTheme.typography.headlineLarge
                        )
                    }
                    MetallicButton(
                        text = "Nova Conta",
                        icon = Icons.Default.Add,
                        tone = FinancialTone.POSITIVE,
                        onClick = onOpenNewAccount,
                        modifier = Modifier.testTag("add_account_button")
                    )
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
                        icon = Icons.Default.AccountBalance
                    )
                    if (bankAccounts.size >= 2) {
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
                    MetallicSteelCard(contentPadding = PaddingValues(18.dp)) {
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
                    BankAccountPlate(account = acc, balanceCents = bal)
                }
            }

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
                    MetallicSteelCard(contentPadding = PaddingValues(18.dp)) {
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
                    CreditCardSteelPlate(card = card, invoiceSpentCents = spent)
                }
            }

            // Financial Period Lock Management (Proteção de Períodos Fechados / Conciliados)
            item {
                MetallicSteelCard(
                    accent = when (currentPeriodStatus) {
                        PeriodStatus.CLOSED -> SteelAccent.AMBER
                        PeriodStatus.RECONCILED -> SteelAccent.CYAN
                        PeriodStatus.OPEN -> SteelAccent.NONE
                    },
                    contentPadding = PaddingValues(18.dp),
                    modifier = Modifier.testTag("period_lock_card")
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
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
                                    text = "Proteção de Período (${CurrencyFormatter.formatMonthLabel(currentMonthKey)})",
                                    style = MaterialTheme.typography.titleMedium
                                )
                                EngravedLabel(
                                    text = "Alterações em períodos fechados ou conciliados exigem resolução manual explícita.",
                                    style = MaterialTheme.typography.bodySmall,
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
                        MetallicFilterChip(
                            label = "Aberto",
                            selected = currentPeriodStatus == PeriodStatus.OPEN,
                            accentColor = colors.incomeGreen,
                            onClick = { onUpdatePeriodStatus(currentMonthKey, PeriodStatus.OPEN) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("period_status_open")
                        )
                        MetallicFilterChip(
                            label = "Conciliado",
                            selected = currentPeriodStatus == PeriodStatus.RECONCILED,
                            accentColor = colors.telemetryCyan,
                            onClick = { onUpdatePeriodStatus(currentMonthKey, PeriodStatus.RECONCILED) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("period_status_reconciled")
                        )
                        MetallicFilterChip(
                            label = "Fechado",
                            selected = currentPeriodStatus == PeriodStatus.CLOSED,
                            accentColor = colors.warningAmber,
                            onClick = { onUpdatePeriodStatus(currentMonthKey, PeriodStatus.CLOSED) },
                            modifier = Modifier
                                .weight(1f)
                                .testTag("period_status_closed")
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(20.dp)) }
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
                    color = colors.textMuted
                )
            }
            Spacer(modifier = Modifier.width(10.dp))
            DebossedWellBox(
                modifier = Modifier.width(138.dp),
                cornerRadius = 11.dp,
                accent = accent,
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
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
            Column {
                EngravedLabel(text = card.institution.uppercase(), style = MaterialTheme.typography.labelSmall)
                EngravedText(text = card.name, style = MaterialTheme.typography.titleLarge)
            }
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
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
            ) {
                EngravedLabel(
                    text = "FATURA ATUAL",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                JustifiedEngravedCurrency(
                    amountCents = invoiceSpentCents,
                    style = NumericKpiStyle,
                    tone = if (invoiceSpentCents > 0L) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL,
                    glowEnabled = invoiceSpentCents > 0L
                )
            }
            DebossedWellBox(
                modifier = Modifier.weight(1f),
                cornerRadius = 12.dp,
                accent = SteelAccent.EMERALD,
                contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
            ) {
                EngravedLabel(
                    text = "LIMITE DISPONÍVEL",
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                JustifiedEngravedCurrency(
                    amountCents = available,
                    style = NumericKpiStyle,
                    tone = FinancialTone.POSITIVE,
                    glowEnabled = false
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        // Metallic recessed limit gauge bar
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(8.dp)
                .clip(RoundedCornerShape(4.dp))
                .background(colors.obsidianVoid)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(usageRatio)
                    .fillMaxHeight()
                    .clip(RoundedCornerShape(4.dp))
                    .background(
                        Brush.horizontalGradient(
                            colors = if (usageRatio > 0.8f) {
                                listOf(colors.warningAmber, colors.expenseRed)
                            } else {
                                listOf(colors.telemetryCyan, colors.incomeGreen)
                            }
                        )
                    )
            )
        }

        Spacer(modifier = Modifier.height(10.dp))
        EngravedDivider()
        Spacer(modifier = Modifier.height(8.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            EngravedLabel(
                text = "Limite Total: ${CurrencyFormatter.formatCents(card.creditLimitCents)}",
                style = MaterialTheme.typography.labelSmall
            )
            EngravedLabel(
                text = "Fecha dia ${card.closingDay ?: "—"} • Vence dia ${card.dueDay ?: "—"}",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted
            )
        }
    }
}
