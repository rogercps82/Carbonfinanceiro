package com.example.ui.components

import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.domain.model.BalanceHistoryPoint
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.HistoricalIndicatorPoint
import com.example.domain.model.MonthlyEvolutionPoint
import com.example.domain.model.ProjectedCashFlowBucket
import com.example.domain.model.ReportRegime
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import kotlin.math.abs
import kotlin.math.max

/**
 * Interactive 6m/12m 3D evolution chart combining Receitas (emerald), Despesas (crimson),
 * and Net Result trajectory line (cyan), with tappable month inspection for accessible numeric readout.
 */
@Composable
fun InteractiveEvolutionChart3D(
    points: List<MonthlyEvolutionPoint>,
    regime: ReportRegime,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    if (points.isEmpty()) return

    var selectedIndex by remember(points.size) { mutableIntStateOf((points.size - 1).coerceAtLeast(0)) }
    LaunchedEffect(points) {
        if (selectedIndex >= points.size) selectedIndex = (points.size - 1).coerceAtLeast(0)
    }

    fun incOf(p: MonthlyEvolutionPoint) = if (regime == ReportRegime.EFFECTIVE) p.incomeCents else p.plannedIncomeCents
    fun expOf(p: MonthlyEvolutionPoint) = if (regime == ReportRegime.EFFECTIVE) p.expenseCents else p.plannedExpenseCents
    fun netOf(p: MonthlyEvolutionPoint) = incOf(p) - expOf(p)

    val maxBar = points.maxOfOrNull { max(incOf(it), expOf(it)) } ?: 0L
    if (maxBar <= 0L) {
        DebossedWellBox(
            modifier = modifier
                .fillMaxWidth()
                .height(124.dp),
            cornerRadius = 13.dp,
            contentPadding = PaddingValues(14.dp)
        ) {
            Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                EngravedLabel(
                    text = "Sem movimentações no regime ${regime.labelPt.lowercase()} para a janela selecionada.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.textMuted
                )
            }
        }
        return
    }

    val selected = points[selectedIndex.coerceIn(0, points.lastIndex)]
    val prevPoint = if (selectedIndex > 0) points[selectedIndex - 1] else null
    val selInc = incOf(selected)
    val selExp = expOf(selected)
    val selNet = netOf(selected)

    Column(modifier = modifier.fillMaxWidth()) {
        // Accessible numeric readout for the selected month
        DebossedWellBox(
            modifier = Modifier
                .fillMaxWidth()
                .testTag("evolution_selected_tooltip"),
            cornerRadius = 12.dp,
            accent = SteelAccent.CYAN,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 9.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                EngravedText(
                    text = "${selected.monthLabel} (${regime.labelPt})",
                    style = MaterialTheme.typography.labelMedium,
                    tone = FinancialTone.TELEMETRY
                )
                val momText = if (prevPoint != null && incOf(prevPoint) > 0L) {
                    val deltaPct = ((selInc - incOf(prevPoint)).toFloat() / incOf(prevPoint).toFloat()) * 100f
                    String.format("MoM Rec: %+.1f%%", deltaPct)
                } else {
                    "Toque nos meses abaixo"
                }
                EngravedLabel(
                    text = momText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted
                )
            }
            Spacer(modifier = Modifier.height(6.dp))
            JustifiedKeyValueRow(
                label = "Receitas",
                value = CurrencyFormatter.formatCents(selInc),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.POSITIVE,
                glowValue = true
            )
            Spacer(modifier = Modifier.height(2.dp))
            JustifiedKeyValueRow(
                label = "Despesas",
                value = CurrencyFormatter.formatCents(selExp),
                valueStyle = NumericCompactStyle,
                valueTone = FinancialTone.NEGATIVE,
                glowValue = true
            )
            Spacer(modifier = Modifier.height(2.dp))
            JustifiedKeyValueRow(
                label = "Resultado Líquido",
                value = CurrencyFormatter.formatCents(selNet, showPositiveSign = true),
                valueStyle = NumericCompactStyle,
                valueTone = if (selNet >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                glowValue = true
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        // 3D grouped bar chart + net trajectory overlay
        val minNet = points.minOf { netOf(it) }.coerceAtMost(0L)
        val maxNet = points.maxOf { netOf(it) }.coerceAtLeast(100L)
        val netSpan = (maxNet - minNet).coerceAtLeast(100L)

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(164.dp)
        ) {
            val chartBottom = size.height - 8.dp.toPx()
            val chartTop = 14.dp.toPx()
            val usableH = (chartBottom - chartTop).coerceAtLeast(12f)

            for (i in 0..3) {
                val y = chartTop + (usableH / 3f) * i
                drawLine(
                    color = Color(0x33A9B4C4),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            val groupW = size.width / points.size.coerceAtLeast(1)
            val barW = (groupW * 0.28f).coerceIn(5.dp.toPx(), 16.dp.toPx())
            val netCoords = mutableListOf<Offset>()

            points.forEachIndexed { idx, pt ->
                val centerX = idx * groupW + groupW / 2f
                val isSelected = idx == selectedIndex

                if (isSelected) {
                    drawRoundRect(
                        color = Color(0x1C38BDF8),
                        topLeft = Offset(idx * groupW + 2.dp.toPx(), chartTop - 4.dp.toPx()),
                        size = Size((groupW - 4.dp.toPx()).coerceAtLeast(4f), usableH + 8.dp.toPx()),
                        cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx())
                    )
                }

                val incH = ((incOf(pt).toFloat() / maxBar.toFloat()) * usableH)
                    .coerceAtLeast(if (incOf(pt) > 0L) 4.dp.toPx() else 0f)
                if (incH > 0f) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(colors.incomeGreenBright, colors.incomeGreen, Color(0xFF0A542F))
                        ),
                        topLeft = Offset(centerX - barW - 1.5.dp.toPx(), chartBottom - incH),
                        size = Size(barW, incH),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }

                val expH = ((expOf(pt).toFloat() / maxBar.toFloat()) * usableH)
                    .coerceAtLeast(if (expOf(pt) > 0L) 4.dp.toPx() else 0f)
                if (expH > 0f) {
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(colors.expenseRedBright, colors.expenseRed, Color(0xFF70141E))
                        ),
                        topLeft = Offset(centerX + 1.5.dp.toPx(), chartBottom - expH),
                        size = Size(barW, expH),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }

                val normNet = (netOf(pt) - minNet).toFloat() / netSpan.toFloat()
                val netY = chartTop + usableH * (1f - normNet * 0.85f - 0.07f)
                netCoords.add(Offset(centerX, netY))
            }

            if (netCoords.size >= 2) {
                val path = Path().apply {
                    moveTo(netCoords.first().x, netCoords.first().y)
                    for (i in 1 until netCoords.size) lineTo(netCoords[i].x, netCoords[i].y)
                }
                drawPath(path, color = Color(0xAA000000), style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))
                drawPath(path, color = colors.telemetryCyan, style = Stroke(width = 2.dp.toPx(), cap = StrokeCap.Round))
            }

            netCoords.forEachIndexed { idx, offset ->
                val radius = if (idx == selectedIndex) 4.5.dp.toPx() else 3.dp.toPx()
                drawCircle(color = Color(0xFF0A0C10), radius = radius + 1.5.dp.toPx(), center = offset)
                drawCircle(
                    color = if (netOf(points[idx]) >= 0L) colors.telemetryCyan else colors.expenseRedBright,
                    radius = radius,
                    center = offset
                )
            }
        }

        Spacer(modifier = Modifier.height(6.dp))

        // Tappable month selector strip
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            points.forEachIndexed { idx, pt ->
                MetallicFilterChip(
                    label = pt.monthLabel.substringBefore("/"),
                    selected = idx == selectedIndex,
                    accentColor = colors.telemetryCyan,
                    onClick = { selectedIndex = idx },
                    modifier = Modifier.testTag("evolution_month_chip_${pt.monthKey}")
                )
            }
        }
    }
}

/**
 * Interactive chronological line/area chart showing historical balance evolution by date.
 */
@Composable
fun BalanceEvolutionLineChart3D(
    points: List<BalanceHistoryPoint>,
    isCreditCardScope: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    if (points.isEmpty()) return

    var selectedIndex by remember(points.size) { mutableIntStateOf((points.size - 1).coerceAtLeast(0)) }
    LaunchedEffect(points) {
        if (selectedIndex >= points.size) selectedIndex = (points.size - 1).coerceAtLeast(0)
    }

    val minVal = points.minOf { it.balanceCents }
    val maxVal = points.maxOf { it.balanceCents }
    val span = (maxVal - minVal).coerceAtLeast(100L)
    val selected = points[selectedIndex.coerceIn(0, points.lastIndex)]

    Column(modifier = modifier.fillMaxWidth()) {
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 11.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
        ) {
            JustifiedKeyValueRow(
                label = "Data ${selected.label}",
                value = CurrencyFormatter.formatCents(selected.balanceCents),
                valueStyle = NumericCompactStyle,
                valueTone = when {
                    isCreditCardScope -> FinancialTone.WARNING
                    selected.balanceCents >= 0L -> FinancialTone.POSITIVE
                    else -> FinancialTone.NEGATIVE
                },
                glowValue = true
            )
            if (selected.inflowsCents > 0L || selected.outflowsCents > 0L) {
                Spacer(modifier = Modifier.height(3.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    EngravedLabel(
                        text = if (isCreditCardScope) "Compras: ${CurrencyFormatter.formatCents(selected.inflowsCents)}" else "Entradas: ${CurrencyFormatter.formatCents(selected.inflowsCents)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isCreditCardScope) colors.expenseRedBright else colors.incomeGreen
                    )
                    EngravedLabel(
                        text = if (isCreditCardScope) "Pagto/Estorno: ${CurrencyFormatter.formatCents(selected.outflowsCents)}" else "Saídas: ${CurrencyFormatter.formatCents(selected.outflowsCents)}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isCreditCardScope) colors.incomeGreen else colors.expenseRedBright
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(10.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
        ) {
            val padX = 16.dp.toPx()
            val padY = 14.dp.toPx()
            val usableW = (size.width - padX * 2).coerceAtLeast(10f)
            val usableH = (size.height - padY * 2).coerceAtLeast(10f)

            val coords = points.mapIndexed { idx, pt ->
                val x = padX + (usableW * idx / (points.size - 1).coerceAtLeast(1))
                val norm = (pt.balanceCents - minVal).toFloat() / span.toFloat()
                val y = padY + usableH * (1f - norm)
                Offset(x, y)
            }

            val lineColor = when {
                isCreditCardScope -> colors.warningAmber
                points.last().balanceCents >= 0L -> colors.incomeGreen
                else -> colors.expenseRed
            }

            val areaPath = Path().apply {
                moveTo(coords.first().x, size.height - padY)
                coords.forEach { lineTo(it.x, it.y) }
                lineTo(coords.last().x, size.height - padY)
                close()
            }
            drawPath(
                path = areaPath,
                brush = Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.28f), Color.Transparent))
            )

            val strokePath = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                for (i in 1 until coords.size) lineTo(coords[i].x, coords[i].y)
            }
            drawPath(strokePath, color = Color(0xAA000000), style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round))
            drawPath(strokePath, color = lineColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))

            coords.forEachIndexed { idx, pt ->
                val isSel = idx == selectedIndex
                val r = if (isSel) 5.5.dp.toPx() else 3.2.dp.toPx()
                drawCircle(color = Color(0xFF0A0C10), radius = r + 1.5.dp.toPx(), center = pt)
                drawCircle(color = if (isSel) colors.telemetryCyan else lineColor, radius = r, center = pt)
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            points.forEachIndexed { idx, pt ->
                MetallicFilterChip(
                    label = pt.label,
                    selected = idx == selectedIndex,
                    accentColor = colors.telemetryCyan,
                    onClick = { selectedIndex = idx }
                )
            }
        }
    }
}

/**
 * Chronological Cash Flow Projection chart (30 / 60 / 90 days) highlighting projected closing balance
 * and turning crimson whenever a period projects negative cash balance.
 */
@Composable
fun ProjectedCashFlowChart3D(
    buckets: List<ProjectedCashFlowBucket>,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    if (buckets.isEmpty()) return

    val minBal = buckets.minOf { it.projectedClosingBalanceCents }.coerceAtMost(0L)
    val maxBal = buckets.maxOf { it.projectedClosingBalanceCents }.coerceAtLeast(100L)
    val span = (maxBal - minBal).coerceAtLeast(100L)

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(126.dp)
        ) {
            val padX = 18.dp.toPx()
            val padY = 14.dp.toPx()
            val usableW = (size.width - padX * 2).coerceAtLeast(10f)
            val usableH = (size.height - padY * 2).coerceAtLeast(10f)

            // Zero baseline reference rail
            val zeroNorm = (0L - minBal).toFloat() / span.toFloat()
            val zeroY = padY + usableH * (1f - zeroNorm)
            drawLine(
                color = Color(0x66FF4557),
                start = Offset(0f, zeroY),
                end = Offset(size.width, zeroY),
                strokeWidth = 1.dp.toPx()
            )

            val coords = buckets.mapIndexed { idx, b ->
                val x = padX + (usableW * idx / (buckets.size - 1).coerceAtLeast(1))
                val norm = (b.projectedClosingBalanceCents - minBal).toFloat() / span.toFloat()
                val y = padY + usableH * (1f - norm)
                Offset(x, y)
            }

            val lineColor = if (buckets.any { it.isNegativeAlert }) colors.expenseRedBright else colors.telemetryCyan
            val areaPath = Path().apply {
                moveTo(coords.first().x, size.height - padY)
                coords.forEach { lineTo(it.x, it.y) }
                lineTo(coords.last().x, size.height - padY)
                close()
            }
            drawPath(
                path = areaPath,
                brush = Brush.verticalGradient(listOf(lineColor.copy(alpha = 0.25f), Color.Transparent))
            )

            val path = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                for (i in 1 until coords.size) lineTo(coords[i].x, coords[i].y)
            }
            drawPath(path, color = Color(0xAA000000), style = Stroke(width = 4.5.dp.toPx(), cap = StrokeCap.Round))
            drawPath(path, color = lineColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))

            coords.forEachIndexed { idx, pt ->
                val pinColor = if (buckets[idx].isNegativeAlert) colors.expenseRedBright else colors.telemetryCyan
                drawCircle(color = Color(0xFF0A0C10), radius = 5.5.dp.toPx(), center = pt)
                drawCircle(color = pinColor, radius = 3.8.dp.toPx(), center = pt)
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            buckets.forEach { b ->
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    EngravedLabel(
                        text = b.label.substringBefore("–"),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (b.isNegativeAlert) colors.expenseRedBright else colors.textMuted,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                    EngravedText(
                        text = CurrencyFormatter.formatCents(b.projectedClosingBalanceCents),
                        style = NumericCompactStyle.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize),
                        tone = if (b.isNegativeAlert) FinancialTone.NEGATIVE else FinancialTone.TELEMETRY,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}

enum class IndicatorChartMetric(val labelPt: String, val isCurrency: Boolean) {
    SAVINGS("Poupança %", false),
    COMMITMENT("Comprom. %", false),
    RECURRING("Recorrente %", false),
    NET("Resultado R$", true)
}

/**
 * Interactive historical indicator evolution chart supporting Savings %, Commitment %,
 * Recurring Share %, and Net Result over the active 6m/12m window.
 */
@Composable
fun HistoricalIndicatorsChart3D(
    points: List<HistoricalIndicatorPoint>,
    metric: IndicatorChartMetric,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    if (points.isEmpty()) return

    var selectedIdx by remember(points.size, metric) { mutableIntStateOf((points.size - 1).coerceAtLeast(0)) }

    fun valueOf(p: HistoricalIndicatorPoint): Double = when (metric) {
        IndicatorChartMetric.SAVINGS -> p.savingsRatePercent.toDouble()
        IndicatorChartMetric.COMMITMENT -> p.commitmentRatioPercent.toDouble()
        IndicatorChartMetric.RECURRING -> p.recurringShareOfIncomePercent.toDouble()
        IndicatorChartMetric.NET -> p.netCents.toDouble()
    }

    val values = points.map { valueOf(it) }
    val minV = values.min().coerceAtMost(0.0)
    val maxV = values.max().coerceAtLeast(if (metric.isCurrency) 100.0 else 10.0)
    val span = (maxV - minV).coerceAtLeast(1.0)
    val sel = points[selectedIdx.coerceIn(0, points.lastIndex)]
    val selVal = valueOf(sel)

    Column(modifier = modifier.fillMaxWidth()) {
        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 11.dp,
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)
        ) {
            val formatted = if (metric.isCurrency) {
                CurrencyFormatter.formatCents(sel.netCents, showPositiveSign = true)
            } else {
                String.format("%.1f%%", selVal)
            }
            val tone = when (metric) {
                IndicatorChartMetric.SAVINGS -> if (selVal >= 15.0) FinancialTone.POSITIVE else if (selVal > 0.0) FinancialTone.WARNING else FinancialTone.NEGATIVE
                IndicatorChartMetric.COMMITMENT -> if (selVal <= 70.0) FinancialTone.POSITIVE else if (selVal <= 90.0) FinancialTone.WARNING else FinancialTone.NEGATIVE
                IndicatorChartMetric.RECURRING -> if (selVal <= 50.0) FinancialTone.TELEMETRY else FinancialTone.WARNING
                IndicatorChartMetric.NET -> if (sel.netCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
            }
            JustifiedKeyValueRow(
                label = "${metric.labelPt} • ${sel.monthLabel}",
                value = formatted,
                valueStyle = NumericCompactStyle,
                valueTone = tone,
                glowValue = true
            )
        }

        Spacer(modifier = Modifier.height(10.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(116.dp)
        ) {
            val padX = 16.dp.toPx()
            val padY = 12.dp.toPx()
            val usableW = (size.width - padX * 2).coerceAtLeast(10f)
            val usableH = (size.height - padY * 2).coerceAtLeast(10f)

            val coords = points.mapIndexed { idx, p ->
                val x = padX + (usableW * idx / (points.size - 1).coerceAtLeast(1))
                val norm = ((valueOf(p) - minV) / span).toFloat()
                val y = padY + usableH * (1f - norm)
                Offset(x, y)
            }

            val lineColor = when (metric) {
                IndicatorChartMetric.SAVINGS -> colors.incomeGreen
                IndicatorChartMetric.COMMITMENT -> colors.warningAmber
                IndicatorChartMetric.RECURRING -> colors.telemetryCyan
                IndicatorChartMetric.NET -> if (sel.netCents >= 0L) colors.incomeGreen else colors.expenseRedBright
            }

            val path = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                for (i in 1 until coords.size) lineTo(coords[i].x, coords[i].y)
            }
            drawPath(path, color = Color(0xAA000000), style = Stroke(width = 4.dp.toPx(), cap = StrokeCap.Round))
            drawPath(path, color = lineColor, style = Stroke(width = 2.4.dp.toPx(), cap = StrokeCap.Round))

            coords.forEachIndexed { idx, pt ->
                val r = if (idx == selectedIdx) 5.dp.toPx() else 3.dp.toPx()
                drawCircle(color = Color(0xFF0A0C10), radius = r + 1.5.dp.toPx(), center = pt)
                drawCircle(color = if (idx == selectedIdx) colors.steelHighlight else lineColor, radius = r, center = pt)
            }
        }

        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            points.forEachIndexed { idx, p ->
                MetallicFilterChip(
                    label = p.monthLabel.substringBefore("/"),
                    selected = idx == selectedIdx,
                    accentColor = colors.telemetryCyan,
                    onClick = { selectedIdx = idx }
                )
            }
        }
    }
}
