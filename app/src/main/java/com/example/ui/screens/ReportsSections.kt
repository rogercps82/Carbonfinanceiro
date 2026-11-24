package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.AccountBalance
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.DirectionsCar
import androidx.compose.material.icons.filled.EventRepeat
import androidx.compose.material.icons.filled.Insights
import androidx.compose.material.icons.filled.Leaderboard
import androidx.compose.material.icons.filled.Schedule
import androidx.compose.material.icons.filled.Warning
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.data.local.TransactionEntity
import com.example.domain.model.BalanceEvolutionReport
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.DreReport
import com.example.domain.model.EvolutionComparisonReport
import com.example.domain.model.EvolutionWindowMonths
import com.example.domain.model.HistoricalIndicatorsReport
import com.example.domain.model.ProjectedCashFlowReport
import com.example.domain.model.ProjectionHorizonDays
import com.example.domain.model.RecurringExpensesReport
import com.example.domain.model.ReimbursementKind
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.ReportRegime
import com.example.domain.model.TopExpenseItem
import com.example.domain.model.TopExpensesLimit
import com.example.domain.model.TopExpensesReport
import com.example.domain.model.TrendDirection
import com.example.domain.model.VehicleReconciliationReport
import com.example.ui.components.BalanceEvolutionLineChart3D
import com.example.ui.components.DebossedWellBox
import com.example.ui.components.EngravedDivider
import com.example.ui.components.EngravedLabel
import com.example.ui.components.EngravedText
import com.example.ui.components.FinancialTone
import com.example.ui.components.HistoricalIndicatorsChart3D
import com.example.ui.components.IndicatorChartMetric
import com.example.ui.components.InteractiveEvolutionChart3D
import com.example.ui.components.JustifiedEngravedCurrency
import com.example.ui.components.JustifiedKeyValueRow
import com.example.ui.components.MetallicFilterChip
import com.example.ui.components.MetallicSteelCard
import com.example.ui.components.ProjectedCashFlowChart3D
import com.example.ui.components.SteelAccent
import com.example.ui.components.statusLabelPt
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle

@Composable
fun DreReportCard(
    dre: DreReport,
    periodSummaryLabel: String
) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("dre_report_card"),
        contentPadding = PaddingValues(18.dp)
    ) {
        SectionPlateHeader(
            title = "DRE Gerencial Simplificada",
            subtitle = "Efetivado vs Previsto • $periodSummaryLabel",
            icon = Icons.Default.Assessment
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            DebossedWellBox(
                modifier = Modifier.weight(1f),
                cornerRadius = 13.dp,
                accent = if (dre.effectiveNetCents >= 0L) SteelAccent.EMERALD else SteelAccent.CRIMSON,
                contentPadding = PaddingValues(11.dp)
            ) {
                EngravedLabel(
                    text = "REGIME EFETIVADO",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.telemetryCyan
                )
                Spacer(modifier = Modifier.height(6.dp))
                JustifiedKeyValueRow(
                    label = "Receitas",
                    value = CurrencyFormatter.formatCents(dre.effectiveIncomeCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.POSITIVE
                )
                Spacer(modifier = Modifier.height(3.dp))
                JustifiedKeyValueRow(
                    label = "Despesas",
                    value = CurrencyFormatter.formatCents(dre.effectiveExpenseCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEGATIVE
                )
                Spacer(modifier = Modifier.height(6.dp))
                EngravedDivider()
                Spacer(modifier = Modifier.height(5.dp))
                EngravedLabel(text = "RESULTADO LÍQUIDO", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                JustifiedEngravedCurrency(
                    amountCents = dre.effectiveNetCents,
                    showPositiveSign = true,
                    style = NumericCompactStyle,
                    tone = if (dre.effectiveNetCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                    glowEnabled = true
                )
            }

            DebossedWellBox(
                modifier = Modifier.weight(1f),
                cornerRadius = 13.dp,
                accent = SteelAccent.NONE,
                contentPadding = PaddingValues(11.dp)
            ) {
                EngravedLabel(
                    text = "REGIME PREVISTO",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
                Spacer(modifier = Modifier.height(6.dp))
                JustifiedKeyValueRow(
                    label = "Receitas",
                    value = CurrencyFormatter.formatCents(dre.plannedIncomeCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEUTRAL
                )
                Spacer(modifier = Modifier.height(3.dp))
                JustifiedKeyValueRow(
                    label = "Despesas",
                    value = CurrencyFormatter.formatCents(dre.plannedExpenseCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEUTRAL
                )
                Spacer(modifier = Modifier.height(6.dp))
                EngravedDivider()
                Spacer(modifier = Modifier.height(5.dp))
                EngravedLabel(text = "RESULTADO PROJET.", style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
                JustifiedEngravedCurrency(
                    amountCents = dre.plannedNetCents,
                    showPositiveSign = true,
                    style = NumericCompactStyle,
                    tone = if (dre.plannedNetCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                    glowEnabled = false
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
        ) {
            val varLabel = dre.netVariancePercent?.let { String.format(" (%+.1f%%)", it) } ?: ""
            JustifiedKeyValueRow(
                label = "Desvio Efetivo vs Projetado",
                value = "${CurrencyFormatter.formatCents(dre.netVarianceCents, showPositiveSign = true)}$varLabel",
                valueStyle = NumericCompactStyle,
                valueTone = if (dre.netVarianceCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                glowValue = true
            )
            if (dre.effectiveReimbursementsCents > 0L) {
                Spacer(modifier = Modifier.height(4.dp))
                JustifiedKeyValueRow(
                    label = "Reembolsos inclusos (fluxo único)",
                    value = CurrencyFormatter.formatCents(dre.effectiveReimbursementsCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.TELEMETRY
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            EngravedLabel(
                text = "Transferências internas, pagamentos de fatura e eventos veiculares vinculados não duplicam a DRE.",
                style = MaterialTheme.typography.labelSmall,
                color = colors.textMuted,
                maxLines = 2
            )
        }
    }
}

@Composable
fun EvolutionComparisonSection(
    evolution: EvolutionComparisonReport,
    regime: ReportRegime,
    onSelectWindow: (EvolutionWindowMonths) -> Unit
) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("evolution_comparison_card"),
        contentPadding = PaddingValues(18.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            SectionPlateHeader(
                title = "Evolução Mensal & Anual",
                subtitle = "Receitas, despesas e líquido (${regime.labelPt})",
                icon = Icons.Default.EventRepeat,
                modifier = Modifier.weight(1f)
            )
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                EvolutionWindowMonths.entries.forEach { win ->
                    MetallicFilterChip(
                        label = win.labelPt,
                        selected = evolution.window == win,
                        accentColor = colors.telemetryCyan,
                        onClick = { onSelectWindow(win) },
                        modifier = Modifier.testTag("evolution_window_${win.months}")
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(12.dp))
        InteractiveEvolutionChart3D(points = evolution.points, regime = regime)

        Spacer(modifier = Modifier.height(12.dp))

        // MoM, Averages & Trends
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactMetricWell(
                label = "MoM RECEITAS",
                value = evolution.momIncomeDeltaPercent?.let { String.format("%+.1f%%", it) } ?: "—",
                sub = "Tendência: ${evolution.incomeTrend.labelPt}",
                tone = deltaTone(evolution.momIncomeDeltaPercent, positiveIsGood = true),
                modifier = Modifier.weight(1f)
            )
            CompactMetricWell(
                label = "MoM DESPESAS",
                value = evolution.momExpenseDeltaPercent?.let { String.format("%+.1f%%", it) } ?: "—",
                sub = "Tendência: ${evolution.expenseTrend.labelPt}",
                tone = deltaTone(evolution.momExpenseDeltaPercent, positiveIsGood = false),
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(12.dp)
        ) {
            EngravedLabel(text = "MÉDIAS MENSAIS DA JANELA", style = MaterialTheme.typography.labelSmall, color = colors.telemetryCyan)
            Spacer(modifier = Modifier.height(6.dp))
            JustifiedKeyValueRow(
                label = "Média Receitas",
                value = CurrencyFormatter.formatCents(evolution.averageMonthlyIncomeCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE
            )
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(
                label = "Média Despesas",
                value = CurrencyFormatter.formatCents(evolution.averageMonthlyExpenseCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE
            )
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(
                label = "Média Resultado Líquido (${evolution.netTrend.labelPt})",
                value = CurrencyFormatter.formatCents(evolution.averageMonthlyNetCents, showPositiveSign = true),
                valueStyle = NumericCompactStyle,
                valueTone = if (evolution.averageMonthlyNetCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Annual YoY Comparison Card (never fabricated when history is missing)
        DebossedWellBox(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("yoy_comparison_box"),
            cornerRadius = 12.dp,
            accent = SteelAccent.CYAN,
            contentPadding = PaddingValues(12.dp)
        ) {
            EngravedLabel(
                text = "COMPARATIVO ANUAL (YoY: ${evolution.yoyCurrentYearLabel} vs ${evolution.yoyPreviousYearLabel})",
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            if (!evolution.hasYoYData) {
                EngravedLabel(
                    text = evolution.yoyNotice ?: "Histórico insuficiente no ano anterior para comparação anual.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 3
                )
            } else {
                val incDelta = evolution.yoyIncomeDeltaPercent?.let { String.format(" (%+.1f%%)", it) } ?: ""
                val expDelta = evolution.yoyExpenseDeltaPercent?.let { String.format(" (%+.1f%%)", it) } ?: ""
                JustifiedKeyValueRow(
                    label = "Receitas ${evolution.yoyCurrentYearLabel}",
                    value = "${CurrencyFormatter.formatCents(evolution.yoyCurrentIncomeCents)}$incDelta",
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.POSITIVE
                )
                Spacer(modifier = Modifier.height(3.dp))
                JustifiedKeyValueRow(
                    label = "Receitas ${evolution.yoyPreviousYearLabel}",
                    value = CurrencyFormatter.formatCents(evolution.yoyPreviousIncomeCents),
                    valueStyle = NumericCompactStyle
                )
                Spacer(modifier = Modifier.height(5.dp))
                JustifiedKeyValueRow(
                    label = "Despesas ${evolution.yoyCurrentYearLabel}",
                    value = "${CurrencyFormatter.formatCents(evolution.yoyCurrentExpenseCents)}$expDelta",
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEGATIVE
                )
                Spacer(modifier = Modifier.height(3.dp))
                JustifiedKeyValueRow(
                    label = "Despesas ${evolution.yoyPreviousYearLabel}",
                    value = CurrencyFormatter.formatCents(evolution.yoyPreviousExpenseCents),
                    valueStyle = NumericCompactStyle
                )
            }
        }
    }
}

@Composable
fun BalanceEvolutionSection(balance: BalanceEvolutionReport) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("balance_evolution_card"),
        contentPadding = PaddingValues(18.dp)
    ) {
        SectionPlateHeader(
            title = "Evolução Histórica do Saldo",
            subtitle = "Escopo: ${balance.scopeLabel}",
            icon = Icons.Default.AccountBalance
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactMetricWell(
                label = "SALDO INICIAL",
                value = CurrencyFormatter.formatCents(balance.openingBalanceCents),
                sub = "Abertura período",
                tone = FinancialTone.NEUTRAL,
                modifier = Modifier.weight(1f)
            )
            CompactMetricWell(
                label = "SALDO FINAL",
                value = CurrencyFormatter.formatCents(balance.closingBalanceCents),
                sub = balance.balanceVariationPercent?.let { String.format("Var: %+.1f%%", it) } ?: "Fechamento",
                tone = if (balance.closingBalanceCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
        ) {
            JustifiedKeyValueRow(
                label = if (balance.isCreditCardScope) "Compras Efetivadas" else "Entradas Efetivas",
                value = CurrencyFormatter.formatCents(balance.effectiveInflowsCents),
                valueStyle = NumericCompactStyle,
                valueTone = if (balance.isCreditCardScope) FinancialTone.NEGATIVE else FinancialTone.POSITIVE
            )
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(
                label = if (balance.isCreditCardScope) "Pagamentos / Estornos" else "Saídas Efetivas",
                value = CurrencyFormatter.formatCents(balance.effectiveOutflowsCents),
                valueStyle = NumericCompactStyle,
                valueTone = if (balance.isCreditCardScope) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
            )
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(
                label = "Variação no Período",
                value = CurrencyFormatter.formatCents(balance.balanceVariationCents, showPositiveSign = true),
                valueStyle = NumericCompactStyle,
                valueTone = if (balance.balanceVariationCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                glowValue = true
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        BalanceEvolutionLineChart3D(
            points = balance.points,
            isCreditCardScope = balance.isCreditCardScope
        )
        Spacer(modifier = Modifier.height(6.dp))
        EngravedLabel(
            text = "Transferências internas entre contas líquidas não alteram o saldo consolidado.",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted
        )
    }
}

@Composable
fun ProjectedCashFlowSection(
    projection: ProjectedCashFlowReport,
    onSelectHorizon: (ProjectionHorizonDays) -> Unit
) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("projected_cashflow_card"),
        accent = if (projection.hasNegativeProjectionAlert) SteelAccent.CRIMSON else SteelAccent.CYAN,
        contentPadding = PaddingValues(18.dp)
    ) {
        SectionPlateHeader(
            title = "Fluxo de Caixa Projetado",
            subtitle = "Escopo: ${projection.scopeLabel} • Vencimentos previstos",
            icon = Icons.Default.Schedule
        )
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ProjectionHorizonDays.entries.forEach { h ->
                MetallicFilterChip(
                    label = h.labelPt,
                    selected = projection.horizon == h,
                    accentColor = colors.telemetryCyan,
                    onClick = { onSelectHorizon(h) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("projection_horizon_${h.days}")
                )
            }
        }

        if (projection.hasNegativeProjectionAlert) {
            Spacer(modifier = Modifier.height(10.dp))
            DebossedWellBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("negative_projection_alert"),
                cornerRadius = 12.dp,
                accent = SteelAccent.CRIMSON,
                contentPadding = PaddingValues(11.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = colors.expenseRedBright,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    EngravedLabel(
                        text = "Alerta de liquidez: projeção negativa em ${projection.firstNegativePeriodLabel} (menor saldo: ${CurrencyFormatter.formatCents(projection.lowestProjectedBalanceCents)}).",
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.expenseRedBright,
                        maxLines = 3
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(12.dp)
        ) {
            JustifiedKeyValueRow(
                label = "Saldo Efetivo Atual (Real)",
                value = CurrencyFormatter.formatCents(projection.currentEffectiveBalanceCents),
                valueStyle = NumericCompactStyle,
                valueTone = if (projection.currentEffectiveBalanceCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
            )
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(
                label = "Receitas Previstas (${projection.horizon.labelPt})",
                value = CurrencyFormatter.formatCents(projection.totalPlannedInflowsCents, showPositiveSign = true),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE
            )
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(
                label = "Despesas Previstas (${projection.horizon.labelPt})",
                value = CurrencyFormatter.formatCents(-projection.totalPlannedOutflowsCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE
            )
            Spacer(modifier = Modifier.height(5.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(5.dp))
            JustifiedKeyValueRow(
                label = "Saldo Projetado Final",
                value = CurrencyFormatter.formatCents(projection.finalProjectedBalanceCents),
                valueStyle = NumericCompactStyle,
                valueTone = if (projection.finalProjectedBalanceCents >= 0L) FinancialTone.TELEMETRY else FinancialTone.NEGATIVE,
                glowValue = true
            )
        }

        Spacer(modifier = Modifier.height(12.dp))
        ProjectedCashFlowChart3D(buckets = projection.buckets)

        Spacer(modifier = Modifier.height(12.dp))
        EngravedLabel(
            text = "CRONOGRAMA DE COMPROMISSOS FUTUROS",
            style = MaterialTheme.typography.labelSmall,
            color = colors.telemetryCyan
        )
        Spacer(modifier = Modifier.height(6.dp))
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            projection.buckets.forEach { b ->
                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 11.dp,
                    accent = if (b.isNegativeAlert) SteelAccent.CRIMSON else SteelAccent.NONE,
                    contentPadding = PaddingValues(horizontal = 11.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        EngravedText(text = b.label, style = MaterialTheme.typography.labelMedium)
                        EngravedLabel(
                            text = "${b.pendingCommitmentsCount} comprom.",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted
                        )
                    }
                    Spacer(modifier = Modifier.height(4.dp))
                    JustifiedKeyValueRow(
                        label = "Previsto (+ / -)",
                        value = "+${CurrencyFormatter.formatCents(b.plannedInflowsCents)} / -${CurrencyFormatter.formatCents(b.plannedOutflowsCents)}",
                        labelStyle = MaterialTheme.typography.labelSmall,
                        valueStyle = MaterialTheme.typography.labelSmall
                    )
                    Spacer(modifier = Modifier.height(2.dp))
                    JustifiedKeyValueRow(
                        label = "Saldo Projetado",
                        value = CurrencyFormatter.formatCents(b.projectedClosingBalanceCents),
                        valueStyle = NumericCompactStyle,
                        valueTone = if (b.isNegativeAlert) FinancialTone.NEGATIVE else FinancialTone.TELEMETRY
                    )
                }
            }
        }
    }
}

@Composable
fun RecurringExpensesSection(
    report: RecurringExpensesReport,
    regime: ReportRegime,
    onTransactionClick: (TransactionEntity) -> Unit
) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("recurring_expenses_card"),
        contentPadding = PaddingValues(18.dp)
    ) {
        SectionPlateHeader(
            title = "Despesas Recorrentes • Fixas vs Variáveis",
            subtitle = "Somente recorrências identificadas (${regime.labelPt})",
            icon = Icons.AutoMirrored.Filled.ShowChart
        )
        Spacer(modifier = Modifier.height(12.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            CompactMetricWell(
                label = "FIXAS / RECORRENTES",
                value = CurrencyFormatter.formatCents(report.fixedTotalCents),
                sub = "${report.recurringCount} itens (${String.format("%.1f%%", report.fixedShareOfExpensesPercent)} desp.)",
                tone = FinancialTone.WARNING,
                modifier = Modifier.weight(1f)
            )
            CompactMetricWell(
                label = "VARIÁVEIS",
                value = CurrencyFormatter.formatCents(report.variableTotalCents),
                sub = "${report.variableCount} lançamentos",
                tone = FinancialTone.NEUTRAL,
                modifier = Modifier.weight(1f)
            )
        }

        Spacer(modifier = Modifier.height(8.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(12.dp)
        ) {
            JustifiedKeyValueRow(
                label = "Compromisso Mensal Estimado",
                value = CurrencyFormatter.formatCents(report.monthlyCommittedEstimateCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE,
                glowValue = true
            )
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(
                label = "Participação Fixas na Renda",
                value = String.format("%.1f%%", report.fixedShareOfIncomePercent),
                valueStyle = NumericCompactStyle,
                valueTone = if (report.fixedShareOfIncomePercent <= 50f) FinancialTone.POSITIVE else FinancialTone.WARNING
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        if (report.recurringTransactions.isEmpty()) {
            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 11.dp,
                contentPadding = PaddingValues(12.dp)
            ) {
                EngravedLabel(
                    text = "Nenhuma despesa com recorrência marcada neste período/regime. Marque recorrência ao cadastrar para acompanhar custos fixos.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted,
                    maxLines = 3
                )
            }
        } else {
            EngravedLabel(
                text = "COMPROMISSOS RECORRENTES IDENTIFICADOS",
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                report.recurringTransactions.forEach { tx ->
                    val amount = if (regime == ReportRegime.EFFECTIVE) tx.effectiveAmountCents else tx.plannedAmountCents
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(11.dp))
                            .clickable { onTransactionClick(tx) },
                        cornerRadius = 11.dp,
                        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 8.dp)
                    ) {
                        JustifiedKeyValueRow(
                            label = "${tx.title} (${tx.recurrence.name})",
                            value = CurrencyFormatter.formatCents(amount),
                            valueStyle = NumericCompactStyle,
                            valueTone = FinancialTone.NEGATIVE
                        )
                    }
                }
            }
        }

        if (report.evolution.any { it.recurringCents > 0L }) {
            Spacer(modifier = Modifier.height(10.dp))
            EngravedLabel(
                text = "EVOLUÇÃO MENSAL DE RECORRENTES",
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                report.evolution.takeLast(6).forEach { pt ->
                    JustifiedKeyValueRow(
                        label = pt.monthLabel,
                        value = "${CurrencyFormatter.formatCents(pt.recurringCents)} (${String.format("%.0f%%", pt.shareOfIncomePercent)} renda)",
                        labelStyle = MaterialTheme.typography.labelSmall,
                        valueStyle = MaterialTheme.typography.labelSmall,
                        valueTone = FinancialTone.NEUTRAL
                    )
                }
            }
        }
    }
}

@Composable
fun TopExpensesSection(
    report: TopExpensesReport,
    onSelectLimit: (TopExpensesLimit) -> Unit,
    onInspectItem: (TopExpenseItem) -> Unit
) {
    val colors = LocalVexFinColors.current
    MetallicSteelCard(
        modifier = Modifier.testTag("top_expenses_card"),
        contentPadding = PaddingValues(18.dp)
    ) {
        SectionPlateHeader(
            title = "Maiores Despesas & Gastos Atípicos",
            subtitle = "Toque em qualquer lançamento para abrir detalhes",
            icon = Icons.Default.Leaderboard
        )
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            TopExpensesLimit.entries.forEach { lim ->
                MetallicFilterChip(
                    label = lim.labelPt,
                    selected = report.limit == lim,
                    accentColor = colors.expenseRedBright,
                    onClick = { onSelectLimit(lim) },
                    modifier = Modifier
                        .weight(1f)
                        .testTag("top_limit_${lim.count}")
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))
        EngravedLabel(
            text = report.atypicalCriteriaSummary,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
            maxLines = 3
        )
        Spacer(modifier = Modifier.height(10.dp))

        if (report.items.isEmpty()) {
            DebossedWellBox(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 11.dp,
                contentPadding = PaddingValues(12.dp)
            ) {
                EngravedLabel(
                    text = "Nenhuma despesa encontrada para os filtros selecionados.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                report.items.forEachIndexed { idx, item ->
                    DebossedWellBox(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(12.dp))
                            .clickable { onInspectItem(item) }
                            .testTag("top_expense_row_$idx"),
                        cornerRadius = 12.dp,
                        accent = if (item.isAtypical) SteelAccent.AMBER else SteelAccent.NONE,
                        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.Top
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Box(
                                        modifier = Modifier
                                            .size(8.dp)
                                            .clip(CircleShape)
                                            .background(Color(item.categoryColorHex))
                                    )
                                    Spacer(modifier = Modifier.width(6.dp))
                                    EngravedText(
                                        text = "#${idx + 1} ${item.transaction.title}",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                                Spacer(modifier = Modifier.height(3.dp))
                                EngravedLabel(
                                    text = "${item.categoryName} • ${item.accountName} • ${CurrencyFormatter.formatShortDate(item.effectiveDateMillis)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textMuted,
                                    maxLines = 2
                                )
                                if (item.isAtypical && !item.atypicalReason.isNullOrBlank()) {
                                    Spacer(modifier = Modifier.height(4.dp))
                                    EngravedLabel(
                                        text = "ATÍPICO • ${item.atypicalReason}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = colors.warningAmber,
                                        maxLines = 2
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.width(8.dp))
                            Column(
                                modifier = Modifier.width(108.dp),
                                horizontalAlignment = Alignment.End
                            ) {
                                JustifiedEngravedCurrency(
                                    amountCents = item.displayAmountCents,
                                    style = NumericCompactStyle,
                                    tone = FinancialTone.NEGATIVE,
                                    glowEnabled = true
                                )
                                EngravedLabel(
                                    text = "${statusLabelPt(item.transaction.status)} • ${String.format("%.1f%%", item.shareOfTotalExpensesPercent)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = colors.textSecondary,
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
}

@Composable
fun HistoricalIndicatorsSection(report: HistoricalIndicatorsReport) {
    val colors = LocalVexFinColors.current
    var selectedMetric by remember { mutableStateOf(IndicatorChartMetric.SAVINGS) }

    MetallicSteelCard(
        modifier = Modifier.testTag("historical_indicators_card"),
        contentPadding = PaddingValues(18.dp)
    ) {
        SectionPlateHeader(
            title = "Indicadores Históricos & Tendências",
            subtitle = "Poupança, comprometimento, resultado e recorrentes",
            icon = Icons.Default.Insights
        )
        Spacer(modifier = Modifier.height(10.dp))

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            IndicatorChartMetric.entries.forEach { m ->
                MetallicFilterChip(
                    label = m.labelPt,
                    selected = selectedMetric == m,
                    accentColor = colors.telemetryCyan,
                    onClick = { selectedMetric = m }
                )
            }
        }

        Spacer(modifier = Modifier.height(10.dp))
        HistoricalIndicatorsChart3D(points = report.points, metric = selectedMetric)

        Spacer(modifier = Modifier.height(10.dp))
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 12.dp,
            contentPadding = PaddingValues(11.dp)
        ) {
            JustifiedKeyValueRow(label = "Tendência Poupança", value = report.savingsTrend.labelPt, valueTone = trendTone(report.savingsTrend, true))
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(label = "Tendência Comprometimento", value = report.commitmentTrend.labelPt, valueTone = trendTone(report.commitmentTrend, false))
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(label = "Tendência Receitas", value = report.incomeTrend.labelPt, valueTone = trendTone(report.incomeTrend, true))
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(label = "Tendência Despesas", value = report.expenseTrend.labelPt, valueTone = trendTone(report.expenseTrend, false))
            Spacer(modifier = Modifier.height(3.dp))
            JustifiedKeyValueRow(label = "Tendência Recorrentes %", value = report.recurringTrend.labelPt, valueTone = trendTone(report.recurringTrend, false))
        }
    }
}

@Composable
private fun CompactMetricWell(
    label: String,
    value: String,
    sub: String,
    tone: FinancialTone,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    DebossedWellBox(
        modifier = modifier,
        cornerRadius = 12.dp,
        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 9.dp)
    ) {
        EngravedLabel(text = label, style = MaterialTheme.typography.labelSmall, color = colors.textMuted)
        Spacer(modifier = Modifier.height(4.dp))
        EngravedText(
            text = value,
            style = NumericCompactStyle,
            tone = tone,
            glowEnabled = tone != FinancialTone.NEUTRAL,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth()
        )
        Spacer(modifier = Modifier.height(2.dp))
        EngravedLabel(
            text = sub,
            style = MaterialTheme.typography.labelSmall,
            color = colors.textSecondary,
            textAlign = TextAlign.End,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun deltaTone(delta: Float?, positiveIsGood: Boolean): FinancialTone {
    if (delta == null) return FinancialTone.NEUTRAL
    return when {
        delta > 0.5f -> if (positiveIsGood) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
        delta < -0.5f -> if (positiveIsGood) FinancialTone.NEGATIVE else FinancialTone.POSITIVE
        else -> FinancialTone.NEUTRAL
    }
}

private fun trendTone(trend: TrendDirection, upIsGood: Boolean): FinancialTone = when (trend) {
    TrendDirection.UP -> if (upIsGood) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
    TrendDirection.DOWN -> if (upIsGood) FinancialTone.NEGATIVE else FinancialTone.POSITIVE
    TrendDirection.STABLE -> FinancialTone.TELEMETRY
    TrendDirection.INSUFFICIENT_DATA -> FinancialTone.NEUTRAL
}

@Composable
fun VehicleReconciliationSection(
    reconciliation: VehicleReconciliationReport,
    periodSummaryLabel: String
) {
    val colors = LocalVexFinColors.current
    val vb = reconciliation.vehicleBreakdown

    MetallicSteelCard(
        accent = SteelAccent.AMBER,
        contentPadding = PaddingValues(18.dp),
        modifier = Modifier.testTag("report_vehicle_reconciliation_card")
    ) {
        SectionPlateHeader(
            title = "Veículos (WORK/PERSONAL) & Reembolsos",
            subtitle = "Conciliação do período $periodSummaryLabel • Direitos a receber separados do caixa",
            icon = Icons.Default.DirectionsCar
        )
        Spacer(modifier = Modifier.height(12.dp))

        // Accounts Receivable vs Effective Receipts Summary
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 13.dp,
            accent = SteelAccent.EMERALD,
            contentPadding = PaddingValues(12.dp)
        ) {
            EngravedLabel(
                text = "CONTAS A RECEBER & SITUAÇÃO DOS REEMBOLSOS",
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            JustifiedKeyValueRow(
                label = "Total Contas a Receber (em aberto)",
                value = CurrencyFormatter.formatCents(reconciliation.totalAccountsReceivableCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE,
                glowValue = reconciliation.totalAccountsReceivableCents > 0L
            )
            if (reconciliation.operationalReceivableCents > 0L) {
                JustifiedKeyValueRow(
                    label = "Recebíveis operacionais (não reembolso)",
                    value = CurrencyFormatter.formatCents(reconciliation.operationalReceivableCents),
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.NEUTRAL
                )
            }
            JustifiedKeyValueRow(
                label = "Reembolsos a receber (todos períodos)",
                value = CurrencyFormatter.formatCents(reconciliation.allOpenReimbursementsPendingCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.WARNING
            )
            Spacer(modifier = Modifier.height(4.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(4.dp))
            JustifiedKeyValueRow(
                label = "No período • Pendente (PENDING_DUE)",
                value = CurrencyFormatter.formatCents(reconciliation.pendingUnrequestedCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.WARNING
            )
            JustifiedKeyValueRow(
                label = "No período • Solicitado (REQUESTED)",
                value = CurrencyFormatter.formatCents(reconciliation.requestedCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.TELEMETRY
            )
            if (reconciliation.partiallyReceivedDueCents > 0L) {
                JustifiedKeyValueRow(
                    label = "No período • Parcial (Pago / Restante)",
                    value = "${CurrencyFormatter.formatCents(reconciliation.partiallyReceivedPaidCents)} / ${CurrencyFormatter.formatCents(reconciliation.partiallyReceivedPendingCents)}",
                    valueStyle = NumericCompactStyle,
                    valueTone = FinancialTone.WARNING
                )
            }
            JustifiedKeyValueRow(
                label = "No período • Efetivamente recebido",
                value = CurrencyFormatter.formatCents(reconciliation.effectivelyReceivedCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE
            )
            JustifiedKeyValueRow(
                label = "KM pendente / Pedágio pendente",
                value = "${CurrencyFormatter.formatCents(reconciliation.kmPendingCents)} / ${CurrencyFormatter.formatCents(reconciliation.tollPendingCents)}",
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEUTRAL
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // Vehicle Operational Costs WORK vs PERSONAL
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 13.dp,
            accent = SteelAccent.CYAN,
            contentPadding = PaddingValues(12.dp)
        ) {
            EngravedLabel(
                text = "CUSTOS VEICULARES OPERACIONAIS ($periodSummaryLabel)",
                style = MaterialTheme.typography.labelSmall,
                color = colors.telemetryCyan
            )
            Spacer(modifier = Modifier.height(6.dp))
            JustifiedKeyValueRow(
                label = "Trabalho (WORK • ${vb.workCount} evento(s))",
                value = CurrencyFormatter.formatCents(vb.workCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.WARNING
            )
            JustifiedKeyValueRow(
                label = "Pessoal (PERSONAL • ${vb.personalCount} evento(s))",
                value = CurrencyFormatter.formatCents(vb.personalCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEUTRAL
            )
            Spacer(modifier = Modifier.height(4.dp))
            EngravedDivider()
            Spacer(modifier = Modifier.height(4.dp))
            JustifiedKeyValueRow(
                label = "Combustível",
                value = CurrencyFormatter.formatCents(vb.fuelCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE
            )
            JustifiedKeyValueRow(
                label = "Manutenção (despesa, sem reembolso)",
                value = CurrencyFormatter.formatCents(vb.maintenanceCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE
            )
            JustifiedKeyValueRow(
                label = "Pedágios",
                value = CurrencyFormatter.formatCents(vb.tollCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE
            )
            JustifiedKeyValueRow(
                label = "Viagens / Operacional (${String.format("%.1f", vb.totalDistanceKm)} km)",
                value = CurrencyFormatter.formatCents(vb.tripAndOperationalCents),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.TELEMETRY
            )
        }

        if (reconciliation.items.isNotEmpty()) {
            Spacer(modifier = Modifier.height(12.dp))
            EngravedLabel(
                text = "LANÇAMENTOS DE REEMBOLSO NO PERÍODO (${reconciliation.items.size})",
                style = MaterialTheme.typography.labelSmall,
                color = colors.steelHighlight
            )
            Spacer(modifier = Modifier.height(6.dp))
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                reconciliation.items.forEach { row ->
                    val statusTone = when (row.status) {
                        ReimbursementStatus.RECEIVED -> FinancialTone.POSITIVE
                        ReimbursementStatus.REQUESTED -> FinancialTone.TELEMETRY
                        else -> FinancialTone.WARNING
                    }
                    DebossedWellBox(
                        modifier = Modifier.fillMaxWidth(),
                        cornerRadius = 11.dp,
                        accent = if (row.status == ReimbursementStatus.RECEIVED) SteelAccent.EMERALD else SteelAccent.AMBER,
                        contentPadding = PaddingValues(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            EngravedText(
                                text = "[${row.kind.labelPt}] ${row.description}",
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            EngravedText(
                                text = row.status.name,
                                style = MaterialTheme.typography.labelSmall,
                                tone = statusTone
                            )
                        }
                        Spacer(modifier = Modifier.height(3.dp))
                        val originDetail = if (row.kind == ReimbursementKind.KM) {
                            "${String.format("%.1f", row.distanceKm)} km × ${CurrencyFormatter.formatCents(row.ratePerKmCents)}/km"
                        } else {
                            "Pedágio${row.tollSource?.let { " • $it" } ?: ""}"
                        }
                        EngravedLabel(
                            text = "$originDetail • Comp.: ${CurrencyFormatter.formatShortDate(row.competencyDateMillis)} • Prev. Sexta: ${CurrencyFormatter.formatShortDate(row.expectedPaymentDateMillis)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textMuted,
                            maxLines = 2
                        )
                        if (row.receiptDateMillis != null) {
                            EngravedLabel(
                                text = "Recebido em: ${CurrencyFormatter.formatShortDate(row.receiptDateMillis)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = colors.incomeGreen
                            )
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        JustifiedKeyValueRow(
                            label = "Devido / Recebido / Pendente",
                            value = "${CurrencyFormatter.formatCents(row.amountDueCents)} / ${CurrencyFormatter.formatCents(row.amountReceivedCents)} / ${CurrencyFormatter.formatCents(row.amountPendingCents)}",
                            valueStyle = NumericCompactStyle,
                            valueTone = if (row.amountPendingCents > 0L) FinancialTone.WARNING else FinancialTone.POSITIVE
                        )
                    }
                }
            }
        }
    }
}
