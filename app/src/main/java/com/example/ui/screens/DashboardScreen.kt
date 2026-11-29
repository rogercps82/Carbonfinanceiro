package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.slideInVertically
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
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.CompareArrows
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccountBalanceWallet
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.LayersClear
import androidx.compose.material.icons.automirrored.filled.ReceiptLong
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Science
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.GeneralAccumulatedSummary
import com.example.domain.model.MonthOverMonthComparison
import com.example.domain.model.MonthlyControlSnapshot
import com.example.domain.model.PeriodDivergenceReport
import com.example.domain.model.PeriodFilterType
import com.example.domain.model.PeriodStatus
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.WeeklyReimbursementCycle
import com.example.ui.components.AnimatedEngravedCurrency
import com.example.ui.components.CashFlowTimelineChart3D
import com.example.ui.components.CategoryDonutChart3D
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
import com.example.ui.components.MonthlyEvolutionBarChart3D
import com.example.ui.components.SteelAccent
import com.example.ui.components.asymmetricChamferShape
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import com.example.ui.theme.NumericHeroStyle
import com.example.ui.theme.NumericKpiStyle
import com.example.ui.viewmodel.FinanceUiState

@Composable
fun DashboardScreen(
    state: FinanceUiState,
    onBackToHealthHome: () -> Unit,
    onSelectPeriod: (PeriodFilterType) -> Unit,
    onOpenCustomPeriod: () -> Unit,
    onOpenNewTransaction: (TransactionType) -> Unit,
    onOpenTransfer: () -> Unit,
    onLoadDemo: () -> Unit,
    onClearDemo: () -> Unit,
    onNavigateToVehicles: () -> Unit,
    onShiftMonth: (Int) -> Unit = {},
    onSelectMonthYear: (Int, Int) -> Unit = { _, _ -> },
    modifier: Modifier = Modifier,
    applyStatusBarsPadding: Boolean = true
) {
    val colors = LocalVexFinColors.current
    val summary = state.summary
    var visible by remember { mutableStateOf(false) }

    LaunchedEffect(Unit) {
        visible = true
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.TopCenter
    ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .then(if (applyStatusBarsPadding) Modifier.statusBarsPadding() else Modifier)
                    .widthIn(max = 760.dp)
                    .testTag("dashboard_list"),
                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                // Header on 3D Carbon Fiber background with quick return to SAÚDE FINANCEIRA
                item {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            val activeMonth = remember(state.periodFilter.referenceMillis) {
                                CurrencyFormatter.formatMonthLabel(
                                    CurrencyFormatter.formatMonthKey(state.periodFilter.referenceMillis)
                                ).uppercase()
                            }
                            EngravedLabel(
                                text = "VEXFIN • PAINEL COMPLETO • $activeMonth",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.incomeGreen
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            EngravedText(
                                text = stringResource(R.string.dashboard_title),
                                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold)
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        MetallicFilterChip(
                            label = "Saúde",
                            selected = false,
                            accentColor = colors.incomeGreen,
                            onClick = onBackToHealthHome,
                            modifier = Modifier.testTag("back_to_health_home_button")
                        )
                    }
                }

                // Explicit Demo Identification Banner (ONLY shown when demo records exist)
                if (summary.hasDemoData) {
                    item {
                        MetallicSteelCard(
                            cornerRadius = 10.dp,
                            contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp)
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
                                        imageVector = Icons.Default.Science,
                                        contentDescription = null,
                                        tint = colors.warningAmber,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    EngravedText(
                                        text = stringResource(R.string.demo_mode_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                        tone = FinancialTone.WARNING
                                    )
                                }
                                MetallicFilterChip(
                                    label = "Limpar Demo",
                                    selected = true,
                                    accentColor = colors.warningAmber,
                                    onClick = onClearDemo,
                                    modifier = Modifier.testTag("clear_demo_button")
                                )
                            }
                        }
                    }
                }

                // Direct Month & Year Competence Selector synchronized across all screens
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

                // Period Filter Bar (Diário, Semanal, Mensal, Anual, Personalizado)
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState())
                            .testTag("period_filter_row"),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        PeriodFilterType.entries.forEach { period ->
                            MetallicFilterChip(
                                label = period.labelPt,
                                selected = state.periodFilter.type == period,
                                onClick = {
                                    if (period == PeriodFilterType.CUSTOM) {
                                        onOpenCustomPeriod()
                                    } else {
                                        onSelectPeriod(period)
                                    }
                                },
                                modifier = Modifier.testTag("period_chip_${period.name.lowercase()}")
                            )
                        }
                    }
                }

                // 1. HERO RAISED BRUSHED STEEL 3D CARD: Saldo Total Disponível inside deep DebossedWellBox
                item {
                    AnimatedVisibility(
                        visible = visible,
                        enter = fadeIn() + slideInVertically(initialOffsetY = { 28 })
                    ) {
                        MetallicSteelCard(
                            modifier = Modifier.testTag("hero_balance_card"),
                            cornerRadius = 12.dp,
                            contentPadding = PaddingValues(18.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = Icons.Default.AccountBalanceWallet,
                                        contentDescription = null,
                                        tint = colors.textSecondary,
                                        modifier = Modifier.size(18.dp)
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    EngravedLabel(
                                        text = stringResource(R.string.dashboard_total_balance),
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                                EngravedLabel(
                                    text = "${state.accounts.size} contas",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Main Balance carved inside a deep realistic 3D baixo-relevo pocket
                            DebossedWellBox(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 9.dp,
                                contentPadding = PaddingValues(horizontal = 16.dp, vertical = 14.dp)
                            ) {
                                AnimatedEngravedCurrency(
                                    amountCents = summary.totalAvailableBalanceCents,
                                    style = NumericHeroStyle,
                                    glowEnabled = false,
                                    modifier = Modifier.testTag("hero_balance_value")
                                )
                            }

                            Spacer(modifier = Modifier.height(10.dp))

                            // Twin deep recessed baixo-relevo pockets for Effective vs Projected Result
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                DebossedWellBox(
                                    modifier = Modifier.weight(1f),
                                    cornerRadius = 8.dp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    EngravedLabel(
                                        text = "RESULTADO EFETIVO",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = colors.textMuted,
                                        autoSize = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    JustifiedEngravedCurrency(
                                        amountCents = summary.financialResultEffectiveCents,
                                        showPositiveSign = true,
                                        style = NumericCompactStyle,
                                        tone = if (summary.financialResultEffectiveCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                                        glowEnabled = false
                                    )
                                }
                                DebossedWellBox(
                                    modifier = Modifier.weight(1f),
                                    cornerRadius = 8.dp,
                                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 8.dp)
                                ) {
                                    EngravedLabel(
                                        text = "RESULTADO PREVISTO",
                                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                        color = colors.textMuted,
                                        autoSize = true,
                                        modifier = Modifier.fillMaxWidth()
                                    )
                                    Spacer(modifier = Modifier.height(4.dp))
                                    JustifiedEngravedCurrency(
                                        amountCents = summary.financialResultProjectedCents,
                                        showPositiveSign = true,
                                        style = NumericCompactStyle,
                                        tone = FinancialTone.NEUTRAL,
                                        glowEnabled = false
                                    )
                                }
                            }

                            Spacer(modifier = Modifier.height(14.dp))
                            EngravedDivider()
                            Spacer(modifier = Modifier.height(14.dp))

                            // Symmetrical high-relief brushed steel action buttons
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                MetallicButton(
                                    text = stringResource(R.string.action_add_income),
                                    icon = Icons.Default.Add,
                                    tone = FinancialTone.POSITIVE,
                                    onClick = { onOpenNewTransaction(TransactionType.INCOME) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("quick_add_income_button")
                                )
                                MetallicButton(
                                    text = stringResource(R.string.action_add_expense),
                                    icon = Icons.Default.Remove,
                                    tone = FinancialTone.NEGATIVE,
                                    onClick = { onOpenNewTransaction(TransactionType.EXPENSE) },
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("quick_add_expense_button")
                                )
                            }
                            Spacer(modifier = Modifier.height(10.dp))
                            MetallicButton(
                                text = "Transferência entre Contas",
                                icon = Icons.AutoMirrored.Filled.CompareArrows,
                                tone = FinancialTone.NEUTRAL,
                                onClick = onOpenTransfer,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("quick_transfer_button")
                            )
                        }
                    }
                }

                // First-launch clean guidance card (no fake data injected automatically!)
                if (state.accounts.isEmpty() && state.transactions.isEmpty()) {
                    item {
                        MetallicSteelCard(
                            cornerRadius = 11.dp,
                            contentPadding = PaddingValues(18.dp)
                        ) {
                            EngravedText(
                                text = "Base Financeira Limpa e Independente",
                                style = MaterialTheme.typography.titleMedium,
                                tone = FinancialTone.TELEMETRY
                            )
                            Spacer(modifier = Modifier.height(8.dp))
                            DebossedWellBox(
                                modifier = Modifier.fillMaxWidth(),
                                cornerRadius = 8.dp,
                                contentPadding = PaddingValues(12.dp)
                            ) {
                                EngravedLabel(
                                    text = "Nenhum dado fictício foi inserido como real. Cadastre sua primeira conta ou lançamento acima — ou ative o conjunto demonstrativo rotulado [DEMO] para explorar gráficos 3D, reembolsos e custos veiculares.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = colors.textPrimary,
                                    maxLines = 4
                                )
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            MetallicButton(
                                text = stringResource(R.string.action_load_demo),
                                icon = Icons.Default.Science,
                                tone = FinancialTone.TELEMETRY,
                                onClick = onLoadDemo,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("load_demo_button")
                            )
                        }
                    }
                }

            // 2 & 3. Receitas & Despesas do Período (each inside carved DebossedWellBox!)
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    KpiSteelTile(
                        title = "RECEITAS",
                        amountCents = summary.periodIncomeEffectiveCents,
                        subtitleLabel = "Previsto",
                        subtitleValue = CurrencyFormatter.formatCents(summary.periodIncomePlannedCents),
                        icon = Icons.AutoMirrored.Filled.TrendingUp,
                        accent = SteelAccent.EMERALD,
                        tone = FinancialTone.POSITIVE,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("kpi_income_card")
                    )
                    KpiSteelTile(
                        title = "DESPESAS",
                        amountCents = summary.periodExpenseEffectiveCents,
                        subtitleLabel = "Previsto",
                        subtitleValue = CurrencyFormatter.formatCents(summary.periodExpensePlannedCents),
                        icon = Icons.AutoMirrored.Filled.TrendingDown,
                        accent = SteelAccent.CRIMSON,
                        tone = FinancialTone.NEGATIVE,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("kpi_expense_card")
                    )
                }
            }

            // 4, 5 & 6. Contas a Pagar & Contas a Receber
            item {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    KpiSteelTile(
                        title = "A PAGAR",
                        amountCents = summary.accountsPayableCents,
                        subtitleLabel = "Em aberto",
                        subtitleValue = null,
                        icon = Icons.Default.Schedule,
                        accent = SteelAccent.CRIMSON,
                        tone = if (summary.accountsPayableCents > 0L) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("kpi_payable_card")
                    )
                    KpiSteelTile(
                        title = "A RECEBER",
                        amountCents = summary.accountsReceivableCents,
                        subtitleLabel = if (summary.operationalReceivableCents > 0L) "Reemb.+Oper." else "Reemb. líq.",
                        subtitleValue = if (summary.reimbursementInflowsEffectiveCents > 0L) {
                            "Rec. ${CurrencyFormatter.formatCents(summary.reimbursementInflowsEffectiveCents)}"
                        } else {
                            null
                        },
                        icon = Icons.AutoMirrored.Filled.ReceiptLong,
                        accent = SteelAccent.EMERALD,
                        tone = if (summary.accountsReceivableCents > 0L) FinancialTone.POSITIVE else FinancialTone.NEUTRAL,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("kpi_receivable_card")
                    )
                }
            }

            // Stage 2: Resultado Individual do Mês Selecionado
            item {
                MonthlyIndividualResultCard(
                    snapshot = state.monthlySnapshot,
                    divergence = state.selectedPeriodDivergence
                )
            }

            // Stage 2: Comparativo Mês Atual vs Mês Anterior (MoM)
            item {
                MonthOverMonthComparisonCard(comparison = state.momComparison)
            }

            // Stage 2: Acumulado Geral Histórico (Visualmente Separado do Mês)
            item {
                GeneralAccumulatedCard(accumulated = state.generalAccumulated)
            }

                // 7. Despesas por Categoria (3D Recessed Display inside MetallicSteelCard)
                item {
                    MetallicSteelCard(
                        modifier = Modifier.testTag("chart_category_card"),
                        cornerRadius = 11.dp,
                        contentPadding = PaddingValues(18.dp)
                    ) {
                        SectionPlateHeader(
                            title = stringResource(R.string.dashboard_category_breakdown),
                            subtitle = "Proporção visual do período",
                            icon = Icons.Default.LayersClear
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        CategoryDonutChart3D(
                            items = summary.expensesByCategory
                        )
                    }
                }

                // 8. Evolução Financeira Mensal (3D Recessed Bar Chart inside MetallicSteelCard)
                item {
                    MetallicSteelCard(
                        modifier = Modifier.testTag("chart_evolution_card"),
                        cornerRadius = 11.dp,
                        contentPadding = PaddingValues(18.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            SectionPlateHeader(
                                title = stringResource(R.string.dashboard_monthly_evolution),
                                subtitle = "Últimos 6 meses",
                                icon = Icons.Default.EventRepeat,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                LegendDot(label = "Rec", color = colors.incomeGreen)
                                LegendDot(label = "Desp", color = colors.expenseRed)
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        MonthlyEvolutionBarChart3D(
                            points = summary.monthlyEvolution
                        )
                    }
                }

                // 9. Fluxo de Caixa & Projeção (3D Recessed Curve Display inside MetallicSteelCard)
                item {
                    MetallicSteelCard(
                        modifier = Modifier.testTag("chart_cashflow_card"),
                        cornerRadius = 11.dp,
                        contentPadding = PaddingValues(18.dp)
                    ) {
                        SectionPlateHeader(
                            title = stringResource(R.string.dashboard_cash_flow),
                            subtitle = "Saldo inicial, efetivo e projeção futura",
                            icon = Icons.Default.Insights
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        CashFlowTimelineChart3D(
                            points = summary.cashFlowTimeline
                        )
                    }
                }

                // 10. Indicadores de Desempenho + Resumo Veicular & Reembolsos (deep DebossedWellBox!)
                item {
                    MetallicSteelCard(
                        modifier = Modifier.testTag("kpi_performance_card"),
                        cornerRadius = 11.dp,
                        contentPadding = PaddingValues(18.dp),
                        onClick = onNavigateToVehicles
                    ) {
                        SectionPlateHeader(
                            title = stringResource(R.string.dashboard_performance),
                            subtitle = "Eficiência financeira e custos veiculares",
                            icon = Icons.Default.DirectionsCar
                        )
                        Spacer(modifier = Modifier.height(12.dp))

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            PerformanceMetricCell(
                                label = "POUPANÇA",
                                value = String.format("%.1f%%", summary.savingsRatePercent),
                                tone = if (summary.savingsRatePercent >= 15f) FinancialTone.POSITIVE else FinancialTone.WARNING,
                                accent = if (summary.savingsRatePercent >= 15f) SteelAccent.EMERALD else SteelAccent.AMBER,
                                modifier = Modifier.weight(1f)
                            )
                            PerformanceMetricCell(
                                label = "COMPROMET.",
                                value = String.format("%.1f%%", summary.commitmentRatioPercent),
                                tone = if (summary.commitmentRatioPercent <= 75f) FinancialTone.NEUTRAL else FinancialTone.NEGATIVE,
                                accent = if (summary.commitmentRatioPercent <= 75f) SteelAccent.NONE else SteelAccent.CRIMSON,
                                modifier = Modifier.weight(1f)
                            )
                            PerformanceMetricCell(
                                label = "CUSTO / KM",
                                value = if (summary.vehicleCostPerKmCents > 0L) {
                                    "${CurrencyFormatter.formatCents(summary.vehicleCostPerKmCents)}/km"
                                } else {
                                    "—"
                                },
                                tone = FinancialTone.TELEMETRY,
                                accent = SteelAccent.CYAN,
                                modifier = Modifier.weight(1f)
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Custos Veiculares separados por modo WORK vs PERSONAL
                        DebossedWellBox(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dashboard_vehicle_modes_well"),
                            cornerRadius = 8.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            EngravedLabel(
                                text = "VEÍCULOS NO PERÍODO (WORK VS PERSONAL)",
                                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                color = colors.telemetryCyan
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            JustifiedKeyValueRow(
                                label = "Trabalho (WORK)",
                                value = CurrencyFormatter.formatCents(summary.workVehicleCostsCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.WARNING
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            JustifiedKeyValueRow(
                                label = "Pessoal (PERSONAL)",
                                value = CurrencyFormatter.formatCents(summary.personalVehicleCostsCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.NEUTRAL
                            )
                            Spacer(modifier = Modifier.height(3.dp))
                            JustifiedKeyValueRow(
                                label = "Total operacional (${String.format("%.0f", summary.totalVehicleKm)} km)",
                                value = CurrencyFormatter.formatCents(summary.totalVehicleCostsCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.NEGATIVE
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            EngravedLabel(
                                text = "Manutenções são estritamente despesas operacionais e não geram reembolso.",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textMuted,
                                maxLines = 2
                            )
                        }

                        Spacer(modifier = Modifier.height(10.dp))

                        // Reembolsos e Recebíveis (separados do Saldo Disponível!)
                        DebossedWellBox(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("dashboard_reimbursements_well"),
                            cornerRadius = 7.dp,
                            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                        ) {
                            JustifiedKeyValueRow(
                                label = "REEMBOLSOS (EXTRA CAIXA)",
                                value = CurrencyFormatter.formatCents(summary.reimbursementsPendingDueCents),
                                labelStyle = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                                valueStyle = NumericCompactStyle,
                                labelColor = colors.warningAmber,
                                valueTone = FinancialTone.WARNING
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            JustifiedKeyValueRow(
                                label = "Não solicitado",
                                value = CurrencyFormatter.formatCents(summary.reimbursementPendingUnrequestedCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.WARNING
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            JustifiedKeyValueRow(
                                label = "Solicitado (em aberto)",
                                value = CurrencyFormatter.formatCents(summary.reimbursementsRequestedCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.TELEMETRY
                            )
                            Spacer(modifier = Modifier.height(2.dp))
                            JustifiedKeyValueRow(
                                label = "Recebido (período)",
                                value = CurrencyFormatter.formatCents(summary.reimbursementInflowsEffectiveCents),
                                valueStyle = NumericCompactStyle,
                                valueTone = FinancialTone.POSITIVE
                            )
                            if (summary.operationalReceivableCents > 0L) {
                                Spacer(modifier = Modifier.height(2.dp))
                                JustifiedKeyValueRow(
                                    label = "Outros recebíveis",
                                    value = CurrencyFormatter.formatCents(summary.operationalReceivableCents),
                                    valueStyle = NumericCompactStyle,
                                    valueTone = FinancialTone.NEUTRAL
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                EngravedLabel(
                                    text = "Entram no Saldo Disponível somente após efetivação.",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                    maxLines = 2,
                                    modifier = Modifier.weight(1f)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                EngravedLabel(
                                    text = "Veículos →",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = colors.telemetryCyan
                                )
                            }
                        }
                    }
                }

                // 11. Ciclo Semanal de Reembolsos (Seg–Dom -> Sexta seguinte)
                if (summary.weeklyReimbursementCycles.isNotEmpty()) {
                    item {
                        WeeklyReimbursementCyclesCard(
                            cycles = summary.weeklyReimbursementCycles,
                            onNavigateToVehicles = onNavigateToVehicles
                        )
                    }
                }

                item { Spacer(modifier = Modifier.height(20.dp)) }
            }
        }
}

@Composable
fun WeeklyReimbursementCyclesCard(
    cycles: List<WeeklyReimbursementCycle>,
    onNavigateToVehicles: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    var showAllCycles by remember { mutableStateOf(false) }
    val visibleCycles = remember(cycles, showAllCycles) {
        val sortedDesc = cycles.sortedByDescending { it.weekStartMillis }
        if (showAllCycles) sortedDesc else sortedDesc.take(4)
    }

    val cardContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionPlateHeader(
                title = "Ciclo Semanal de Reembolsos",
                subtitle = "Competência Seg–Dom • Previsão na sexta seguinte",
                icon = Icons.Default.CalendarMonth,
                modifier = Modifier.weight(1f)
            )
            if (onNavigateToVehicles != null) {
                Spacer(modifier = Modifier.width(8.dp))
                MetallicFilterChip(
                    label = "Detalhes",
                    selected = false,
                    accentColor = colors.telemetryCyan,
                    onClick = onNavigateToVehicles
                )
            }
        }

        Spacer(modifier = Modifier.height(12.dp))

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            visibleCycles.forEach { cycle ->
                val statusLabel = when (cycle.status) {
                    ReimbursementStatus.PENDING_DUE -> "PENDENTE"
                    ReimbursementStatus.REQUESTED -> "SOLICITADO"
                    ReimbursementStatus.PARTIALLY_RECEIVED -> "PARCIAL"
                    ReimbursementStatus.RECEIVED -> "RECEBIDO"
                }
                val statusTone = when (cycle.status) {
                    ReimbursementStatus.RECEIVED -> FinancialTone.POSITIVE
                    ReimbursementStatus.REQUESTED -> FinancialTone.TELEMETRY
                    else -> FinancialTone.WARNING
                }
                val accent = if (cycle.status == ReimbursementStatus.RECEIVED) SteelAccent.EMERALD else SteelAccent.AMBER

                val cycleContent: @Composable androidx.compose.foundation.layout.ColumnScope.() -> Unit = {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            EngravedText(
                                text = "Semana ${cycle.weekLabel}",
                                style = MaterialTheme.typography.titleSmall
                            )
                            EngravedLabel(
                                text = if (cycle.isForecastOnly) {
                                    "Sexta prevista: ${CurrencyFormatter.formatShortDate(cycle.expectedPaymentDateMillis)} (Previsão não confirmada)"
                                } else {
                                    "Sexta referência: ${CurrencyFormatter.formatShortDate(cycle.expectedPaymentDateMillis)}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.textMuted,
                                maxLines = 2
                            )
                        }
                        Spacer(modifier = Modifier.width(8.dp))
                        EngravedText(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelSmall,
                            tone = statusTone
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    JustifiedKeyValueRow(
                        label = "KM pendente",
                        value = CurrencyFormatter.formatCents(cycle.kmPendingCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (cycle.kmPendingCents > 0L) FinancialTone.WARNING else FinancialTone.NEUTRAL
                    )
                    JustifiedKeyValueRow(
                        label = "KM previsto",
                        value = CurrencyFormatter.formatCents(cycle.kmDueCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    JustifiedKeyValueRow(
                        label = "Pedágios pendentes",
                        value = CurrencyFormatter.formatCents(cycle.tollPendingCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (cycle.tollPendingCents > 0L) FinancialTone.WARNING else FinancialTone.NEUTRAL
                    )
                    JustifiedKeyValueRow(
                        label = "Pedágios previstos",
                        value = CurrencyFormatter.formatCents(cycle.tollDueCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.NEUTRAL
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    JustifiedKeyValueRow(
                        label = "Solicitado",
                        value = CurrencyFormatter.formatCents(cycle.totalRequestedCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.TELEMETRY
                    )
                    JustifiedKeyValueRow(
                        label = "Recebido",
                        value = CurrencyFormatter.formatCents(cycle.totalReceivedCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.POSITIVE
                    )
                    Spacer(modifier = Modifier.height(4.dp))
                    EngravedDivider()
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(
                        label = "Saldo pendente (${cycle.itemCount} item(ns))",
                        value = CurrencyFormatter.formatCents(cycle.totalPendingCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (cycle.totalPendingCents > 0L) FinancialTone.WARNING else FinancialTone.POSITIVE,
                        glowValue = cycle.totalPendingCents > 0L
                    )
                }

                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 8.dp,
                    accent = accent,
                    contentPadding = PaddingValues(12.dp),
                    content = cycleContent
                )
            }
        }

        if (cycles.size > 4) {
            Spacer(modifier = Modifier.height(10.dp))
            MetallicFilterChip(
                label = if (showAllCycles) "Mostrar recentes (4)" else "Ver todas as semanas (${cycles.size})",
                selected = showAllCycles,
                accentColor = colors.warningAmber,
                onClick = { showAllCycles = !showAllCycles }
            )
        }
    }

    MetallicSteelCard(
        modifier = modifier.testTag("weekly_reimbursement_cycles_card"),
        cornerRadius = 11.dp,
        accent = SteelAccent.AMBER,
        contentPadding = PaddingValues(18.dp),
        content = cardContent
    )
}

@Composable
private fun KpiSteelTile(
    title: String,
    amountCents: Long,
    subtitleLabel: String,
    subtitleValue: String?,
    icon: ImageVector,
    @Suppress("UNUSED_PARAMETER") accent: SteelAccent,
    tone: FinancialTone,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = modifier,
        cornerRadius = 9.dp,
        contentPadding = PaddingValues(15.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            EngravedLabel(
                text = title,
                style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Bold),
                autoSize = true,
                modifier = Modifier.weight(1f)
            )
            Spacer(modifier = Modifier.width(6.dp))
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = when (tone) {
                    FinancialTone.POSITIVE -> colors.incomeGreen
                    FinancialTone.NEGATIVE -> colors.expenseRed
                    else -> colors.textSecondary
                },
                modifier = Modifier.size(16.dp)
            )
        }
        Spacer(modifier = Modifier.height(8.dp))
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 7.dp,
            contentPadding = PaddingValues(horizontal = 9.dp, vertical = 9.dp)
        ) {
            AnimatedEngravedCurrency(
                amountCents = amountCents,
                style = NumericKpiStyle,
                tone = tone,
                glowEnabled = false,
                justified = true
            )
            Spacer(modifier = Modifier.height(4.dp))
            if (subtitleValue != null) {
                JustifiedKeyValueRow(
                    label = subtitleLabel,
                    value = subtitleValue,
                    labelStyle = MaterialTheme.typography.labelSmall,
                    valueStyle = MaterialTheme.typography.labelSmall,
                    labelColor = colors.textMuted,
                    valueTone = FinancialTone.NEUTRAL
                )
            } else {
                EngravedLabel(
                    text = subtitleLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    textAlign = TextAlign.End,
                    autoSize = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        }
    }
}

@Composable
fun SectionPlateHeader(
    title: String,
    subtitle: String,
    icon: ImageVector,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.steelHighlight,
            modifier = Modifier.size(19.dp)
        )
        Spacer(modifier = Modifier.width(7.dp))
        Column {
            EngravedText(
                text = title,
                style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Bold),
                autoSize = true
            )
            EngravedLabel(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = colors.textMuted,
                autoSize = true
            )
        }
    }
}

@Composable
private fun LegendDot(label: String, color: Color) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(asymmetricChamferShape(2.dp))
                .background(color)
        )
        Spacer(modifier = Modifier.width(4.dp))
        EngravedLabel(text = label, style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
private fun PerformanceMetricCell(
    label: String,
    value: String,
    tone: FinancialTone,
    @Suppress("UNUSED_PARAMETER") accent: SteelAccent,
    modifier: Modifier = Modifier
) {
    DebossedWellBox(
        modifier = modifier,
        cornerRadius = 8.dp,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 9.dp)
    ) {
        EngravedLabel(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            autoSize = true,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(5.dp))
        EngravedText(
            text = value,
            style = NumericCompactStyle,
            tone = tone,
            glowEnabled = false,
            textAlign = TextAlign.End,
            autoSize = true,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

@Composable
private fun MonthlyIndividualResultCard(
    snapshot: MonthlyControlSnapshot,
    divergence: PeriodDivergenceReport?
) {
    val colors = LocalVexFinColors.current
    val netTone = if (snapshot.netEffectiveCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE

    MetallicSteelCard(
        modifier = Modifier.testTag("monthly_individual_result_card"),
        cornerRadius = 11.dp,
        contentPadding = PaddingValues(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionPlateHeader(
                title = "Resultado Individual (${snapshot.periodLabel})",
                subtitle = "Competência ${snapshot.periodKey} • Status: ${snapshot.periodStatus.name}",
                icon = Icons.Default.CalendarMonth,
                modifier = Modifier.weight(1f)
            )
            if (snapshot.isCurrentOngoingMonth) {
                EngravedLabel(
                    text = "${snapshot.elapsedDaysInMonth}/${snapshot.totalDaysInMonth}d",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warningAmber
                )
            }
        }

        if (divergence?.hasDivergence == true) {
            Spacer(modifier = Modifier.height(10.dp))
            DebossedWellBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("monthly_divergence_banner"),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(11.dp)
            ) {
                EngravedText(
                    text = "Divergência Pós-Fechamento Detectada",
                    style = MaterialTheme.typography.labelMedium,
                    tone = FinancialTone.WARNING
                )
                Spacer(modifier = Modifier.height(3.dp))
                EngravedLabel(
                    text = divergence.divergenceMessages.joinToString(" • "),
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.warningAmber,
                    maxLines = 3
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            DebossedWellBox(
                modifier = Modifier.weight(1f),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 9.dp)
            ) {
                EngravedLabel(
                    text = "RECEITAS DO MÊS",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.incomeGreen,
                    autoSize = true
                )
                Spacer(modifier = Modifier.height(4.dp))
                JustifiedKeyValueRow(
                    label = "Efet.",
                    value = CurrencyFormatter.formatCents(snapshot.incomeEffectiveCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.POSITIVE
                )
                JustifiedKeyValueRow(
                    label = "Prev.",
                    value = CurrencyFormatter.formatCents(snapshot.incomePlannedCents),
                    valueStyle = NumericCompactStyle
                )
                if (snapshot.incomePartiallySettledEffectiveCents > 0L) {
                    JustifiedKeyValueRow(
                        label = "Parcial",
                        value = CurrencyFormatter.formatCents(snapshot.incomePartiallySettledEffectiveCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.TELEMETRY
                    )
                }
                JustifiedKeyValueRow(
                    label = "A rec.",
                    value = CurrencyFormatter.formatCents(snapshot.incomePendingCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = if (snapshot.incomePendingCents > 0L) FinancialTone.WARNING else FinancialTone.NEUTRAL
                )
            }
            DebossedWellBox(
                modifier = Modifier.weight(1f),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(horizontal = 9.dp, vertical = 9.dp)
            ) {
                EngravedLabel(
                    text = "DESPESAS DO MÊS",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.expenseRedBright,
                    autoSize = true
                )
                Spacer(modifier = Modifier.height(4.dp))
                JustifiedKeyValueRow(
                    label = "Efet.",
                    value = CurrencyFormatter.formatCents(snapshot.expenseEffectiveCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEGATIVE
                )
                JustifiedKeyValueRow(
                    label = "Prev.",
                    value = CurrencyFormatter.formatCents(snapshot.expensePlannedCents),
                    valueStyle = NumericCompactStyle
                )
                if (snapshot.expensePartiallySettledEffectiveCents > 0L) {
                    JustifiedKeyValueRow(
                        label = "Parcial",
                        value = CurrencyFormatter.formatCents(snapshot.expensePartiallySettledEffectiveCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = FinancialTone.WARNING
                    )
                }
                JustifiedKeyValueRow(
                    label = "Venc.",
                    value = CurrencyFormatter.formatCents(snapshot.expenseOverduePendingCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = if (snapshot.expenseOverduePendingCents > 0L) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 8.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
        ) {
            JustifiedKeyValueRow(
                label = "Resultado Efetivo do Mês",
                value = CurrencyFormatter.formatCents(snapshot.netEffectiveCents, showPositiveSign = true),
                valueStyle = NumericCompactStyle,
                valueTone = netTone,
                glowValue = false
            )
            Spacer(modifier = Modifier.height(2.dp))
            JustifiedKeyValueRow(
                label = "Resultado Projetado",
                value = CurrencyFormatter.formatCents(snapshot.netProjectedCents, showPositiveSign = true),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEUTRAL
            )
            Spacer(modifier = Modifier.height(4.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(4.dp))
            JustifiedKeyValueRow(
                label = "A Receber no mês",
                value = CurrencyFormatter.formatCents(snapshot.receivableInMonthCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE
            )
            JustifiedKeyValueRow(
                label = "Reembolsos pendentes",
                value = CurrencyFormatter.formatCents(snapshot.pendingReimbursementsInMonthCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.WARNING
            )
            JustifiedKeyValueRow(
                label = "A Pagar no mês",
                value = CurrencyFormatter.formatCents(snapshot.payableInMonthCents),
                valueStyle = NumericCompactStyle,
                valueTone = if (snapshot.payableInMonthCents > 0L) FinancialTone.NEGATIVE else FinancialTone.NEUTRAL
            )
            JustifiedKeyValueRow(
                label = "Itens em aberto",
                value = "${snapshot.openItemsCount}",
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEUTRAL
            )
        }
    }
}

@Composable
private fun MonthOverMonthComparisonCard(comparison: MonthOverMonthComparison) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("mom_comparison_card"),
        cornerRadius = 11.dp,
        contentPadding = PaddingValues(18.dp)
    ) {
        SectionPlateHeader(
            title = "Comparativo Mensal (MoM)",
            subtitle = "${comparison.currentPeriodLabel} vs ${comparison.previousPeriodLabel}",
            icon = Icons.AutoMirrored.Filled.CompareArrows
        )

        if (comparison.isPartialCurrentMonth && !comparison.partialNotice.isNullOrBlank()) {
            Spacer(modifier = Modifier.height(8.dp))
            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(10.dp)
            ) {
                EngravedLabel(
                    text = "MÊS EM ANDAMENTO • ${comparison.partialNotice}",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.warningAmber,
                    maxLines = 3
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 8.dp,
            contentPadding = PaddingValues(12.dp)
        ) {
            MoMRow(
                label = "Receitas Efetivas",
                currentCents = comparison.currentIncomeEffectiveCents,
                previousCents = comparison.previousIncomeEffectiveCents,
                diffCents = comparison.incomeDiffCents,
                diffPercent = comparison.incomeDiffPercent,
                positiveIsGood = true
            )
            Spacer(modifier = Modifier.height(8.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(8.dp))
            MoMRow(
                label = "Despesas Efetivas",
                currentCents = comparison.currentExpenseEffectiveCents,
                previousCents = comparison.previousExpenseEffectiveCents,
                diffCents = comparison.expenseDiffCents,
                diffPercent = comparison.expenseDiffPercent,
                positiveIsGood = false
            )
            Spacer(modifier = Modifier.height(8.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(8.dp))
            MoMRow(
                label = "Resultado Líquido",
                currentCents = comparison.currentNetEffectiveCents,
                previousCents = comparison.previousNetEffectiveCents,
                diffCents = comparison.netDiffCents,
                diffPercent = comparison.netDiffPercent,
                positiveIsGood = true
            )
        }

        if (comparison.isPartialCurrentMonth && comparison.mtdDaysCompared > 0) {
            Spacer(modifier = Modifier.height(8.dp))
            DebossedWellBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("mom_mtd_well"),
                cornerRadius = 8.dp,
                contentPadding = PaddingValues(11.dp)
            ) {
                EngravedLabel(
                    text = "PROPORCIONAL EQUIVALENTE (ATÉ DIA ${comparison.mtdDaysCompared})",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.telemetryCyan,
                    autoSize = true
                )
                Spacer(modifier = Modifier.height(5.dp))
                JustifiedKeyValueRow(
                    label = "Receitas MTD (${comparison.mtdIncomeDiffPercent?.let { String.format("%+.1f%%", it) } ?: "s/ base"})",
                    value = CurrencyFormatter.formatCents(comparison.mtdCurrentIncomeCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.POSITIVE
                )
                JustifiedKeyValueRow(
                    label = "Base ant. (${comparison.previousPeriodLabel})",
                    value = CurrencyFormatter.formatCents(comparison.mtdPreviousIncomeCents),
                    labelStyle = MaterialTheme.typography.labelSmall,
                    valueStyle = MaterialTheme.typography.labelSmall,
                    labelColor = colors.textMuted,
                    valueTone = FinancialTone.NEUTRAL
                )
                Spacer(modifier = Modifier.height(4.dp))
                JustifiedKeyValueRow(
                    label = "Despesas MTD (${comparison.mtdExpenseDiffPercent?.let { String.format("%+.1f%%", it) } ?: "s/ base"})",
                    value = CurrencyFormatter.formatCents(comparison.mtdCurrentExpenseCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEGATIVE
                )
                JustifiedKeyValueRow(
                    label = "Base ant. (${comparison.previousPeriodLabel})",
                    value = CurrencyFormatter.formatCents(comparison.mtdPreviousExpenseCents),
                    labelStyle = MaterialTheme.typography.labelSmall,
                    valueStyle = MaterialTheme.typography.labelSmall,
                    labelColor = colors.textMuted,
                    valueTone = FinancialTone.NEUTRAL
                )
                Spacer(modifier = Modifier.height(4.dp))
                JustifiedKeyValueRow(
                    label = "Líquido MTD atual",
                    value = CurrencyFormatter.formatCents(comparison.mtdCurrentNetCents, showPositiveSign = true),
                    valueStyle = NumericCompactStyle,
                    valueTone = if (comparison.mtdCurrentNetCents >= comparison.mtdPreviousNetCents) FinancialTone.POSITIVE else FinancialTone.WARNING
                )
                JustifiedKeyValueRow(
                    label = "Líquido MTD anterior",
                    value = CurrencyFormatter.formatCents(comparison.mtdPreviousNetCents, showPositiveSign = true),
                    labelStyle = MaterialTheme.typography.labelSmall,
                    valueStyle = MaterialTheme.typography.labelSmall,
                    labelColor = colors.textMuted,
                    valueTone = FinancialTone.NEUTRAL
                )
            }
        }
    }
}

@Composable
private fun MoMRow(
    label: String,
    currentCents: Long,
    previousCents: Long,
    diffCents: Long,
    diffPercent: Float?,
    positiveIsGood: Boolean
) {
    val colors = LocalVexFinColors.current
    val pctLabel = diffPercent?.let { String.format("%+.1f%%", it) } ?: "Sem base anterior"
    val diffTone = when {
        diffCents == 0L -> FinancialTone.NEUTRAL
        diffCents > 0L -> if (positiveIsGood) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
        else -> if (positiveIsGood) FinancialTone.NEGATIVE else FinancialTone.POSITIVE
    }
    Column(modifier = Modifier.fillMaxWidth()) {
        JustifiedKeyValueRow(
            label = label,
            value = CurrencyFormatter.formatCents(currentCents),
            valueStyle = NumericCompactStyle,
            valueTone = FinancialTone.NEUTRAL
        )
        Spacer(modifier = Modifier.height(2.dp))
        JustifiedKeyValueRow(
            label = "Anterior",
            value = CurrencyFormatter.formatCents(previousCents),
            labelStyle = MaterialTheme.typography.labelSmall,
            valueStyle = MaterialTheme.typography.labelSmall,
            labelColor = colors.textMuted,
            valueTone = FinancialTone.NEUTRAL
        )
        Spacer(modifier = Modifier.height(2.dp))
        JustifiedKeyValueRow(
            label = "Variação",
            value = "${CurrencyFormatter.formatCents(diffCents, showPositiveSign = true)} • $pctLabel",
            labelStyle = MaterialTheme.typography.labelSmall,
            valueStyle = MaterialTheme.typography.labelSmall,
            valueTone = diffTone
        )
    }
}

@Composable
private fun GeneralAccumulatedCard(accumulated: GeneralAccumulatedSummary) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("general_accumulated_card"),
        cornerRadius = 11.dp,
        contentPadding = PaddingValues(18.dp)
    ) {
        EngravedLabel(
            text = "VISÃO GLOBAL • INDEPENDENTE DO MÊS SELECIONADO",
            style = MaterialTheme.typography.labelSmall,
            color = colors.telemetryCyan
        )
        Spacer(modifier = Modifier.height(2.dp))
        EngravedText(
            text = "Acumulado Geral Histórico",
            style = MaterialTheme.typography.titleMedium
        )
        Spacer(modifier = Modifier.height(10.dp))

        // Sub-block A: Acumulado Operacional Histórico
        DebossedWellBox(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("accumulated_operational_well"),
            cornerRadius = 8.dp,
            contentPadding = PaddingValues(12.dp)
        ) {
            EngravedLabel(
                text = "A. ACUMULADO OPERACIONAL HISTÓRICO",
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Spacer(modifier = Modifier.height(5.dp))
            JustifiedKeyValueRow(
                label = "Receitas Efetivas Acumuladas",
                value = CurrencyFormatter.formatCents(accumulated.accumulatedEffectiveIncomeCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE
            )
            JustifiedKeyValueRow(
                label = "Despesas Efetivas Acumuladas",
                value = CurrencyFormatter.formatCents(accumulated.accumulatedEffectiveExpenseCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE
            )
            Spacer(modifier = Modifier.height(4.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(4.dp))
            JustifiedKeyValueRow(
                label = "Resultado Operacional Acumulado",
                value = CurrencyFormatter.formatCents(accumulated.accumulatedOperationalNetCents, showPositiveSign = true),
                valueStyle = NumericCompactStyle,
                valueTone = if (accumulated.accumulatedOperationalNetCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                glowValue = false
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        // Sub-block B: Saldo Atual Consolidado & Posição Global
        DebossedWellBox(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("accumulated_consolidated_well"),
            cornerRadius = 8.dp,
            contentPadding = PaddingValues(12.dp)
        ) {
            EngravedLabel(
                text = "B. SALDO ATUAL CONSOLIDADO",
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Spacer(modifier = Modifier.height(5.dp))
            JustifiedKeyValueRow(
                label = "Saldo Líquido Consolidado (Contas)",
                value = CurrencyFormatter.formatCents(accumulated.consolidatedBalanceCents),
                valueStyle = NumericCompactStyle,
                valueTone = if (accumulated.consolidatedBalanceCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                glowValue = false
            )
            JustifiedKeyValueRow(
                label = "Contas a Receber Globais",
                value = CurrencyFormatter.formatCents(accumulated.globalAccountsReceivableCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE
            )
            JustifiedKeyValueRow(
                label = "Reembolsos Pendentes Globais",
                value = CurrencyFormatter.formatCents(accumulated.globalPendingReimbursementsCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.WARNING
            )
            JustifiedKeyValueRow(
                label = "Contas a Pagar Globais",
                value = CurrencyFormatter.formatCents(accumulated.globalAccountsPayableCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE
            )
        }
    }
}

