package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.BalanceHistoryPoint
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.HistoricalIndicatorPoint
import com.example.domain.model.MonthlyEvolutionPoint
import com.example.domain.model.ProjectedCashFlowBucket
import com.example.domain.model.ReportRegime
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import kotlin.math.max

/**
 * Interactive 6m/12m AUTOVEX 2.0 instrument chart combining Receitas (olive-green), Despesas (crimson),
 * and luminous Net Result trajectory line (cyan), inside a recessed technical instrument well.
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
                    color = colors.textMuted,
                    maxLines = 2,
                    textAlign = TextAlign.Center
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

    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val chartProgress = remember(points, regime) { Animatable(0f) }

    LaunchedEffect(points, regime, hasEnteredViewport) {
        if (!hasEnteredViewport) {
            chartProgress.snapTo(0f)
        } else {
            chartProgress.snapTo(0f)
            chartProgress.animateTo(1f, tween(durationMillis = 820, easing = FastOutSlowInEasing))
        }
    }

    Column(modifier = modifier.fillMaxWidth().then(viewportModifier)) {
        // Accessible numeric telemetry readout for the selected month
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
                    tone = FinancialTone.TELEMETRY,
                    autoSize = true,
                    modifier = Modifier.weight(1f, fill = false)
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
                    color = colors.textMuted,
                    autoSize = true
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

        // Recessed AUTOVEX 2.0 instrument display for bars + luminous net line
        val minNet = points.minOf { netOf(it) }.coerceAtMost(0L)
        val maxNet = points.maxOf { netOf(it) }.coerceAtLeast(100L)
        val netSpan = (maxNet - minNet).coerceAtLeast(100L)

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 13.dp,
            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp)
        ) {
            AutovexScaleHeaderRow(
                minLabel = "R$\u00A00",
                maxLabel = formatCompactScaleCents(maxBar),
                legendItems = listOf(
                    "Rec." to colors.incomeGreen,
                    "Desp." to colors.expenseRed,
                    "Líq." to colors.telemetryCyan
                )
            )
            Spacer(modifier = Modifier.height(6.dp))

            val selectionWeights = key(points.size) {
                points.indices.map { idx ->
                    animateFloatAsState(
                        targetValue = if (idx == selectedIndex) 1f else 0f,
                        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
                        label = "evo_sel_$idx"
                    ).value
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(168.dp)
            ) {
                val chartBottom = size.height - 8.dp.toPx()
                val chartTop = 12.dp.toPx()
                val usableH = (chartBottom - chartTop).coerceAtLeast(12f)

                val groupW = size.width / points.size.coerceAtLeast(1)
                val barW = (groupW * 0.24f).coerceIn(5.dp.toPx(), 14.dp.toPx())
                val depthX = (barW * 0.36f).coerceIn(2.5.dp.toPx(), 5.5.dp.toPx())
                val depthY = depthX * 0.65f
                val pairGap = (depthX + 1.5.dp.toPx()).coerceAtMost(groupW * 0.18f)
                val netCoords = mutableListOf<Offset>()

                draw3DChartFloorPlane(
                    chartBottom = chartBottom,
                    depthY = depthY + 2.dp.toPx()
                )
                drawAutovexTechnicalGrid(
                    chartTop = chartTop,
                    chartBottom = chartBottom,
                    horizontalSteps = 3,
                    verticalDivisions = points.size.coerceIn(2, 6)
                )

                points.forEachIndexed { idx, pt ->
                    val centerX = idx * groupW + groupW / 2f - depthX * 0.3f
                    val selW = selectionWeights.getOrElse(idx) { 0f }
                    val isSelected = idx == selectedIndex

                    if (selW > 0.02f) {
                        drawRoundRect(
                            color = Color.White.copy(alpha = 0.09f * selW),
                            topLeft = Offset(idx * groupW + 2.dp.toPx(), chartTop - 2.dp.toPx()),
                            size = Size((groupW - 4.dp.toPx()).coerceAtLeast(4f), usableH + 4.dp.toPx()),
                            cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                        )
                    }

                    val incH = ((incOf(pt).toFloat() / maxBar.toFloat()) * usableH * chartProgress.value)
                        .coerceAtLeast(if (incOf(pt) > 0L) 5.dp.toPx() * chartProgress.value else 0f)
                    if (incH > 0f) {
                        val leftX = centerX - barW - pairGap * 0.5f
                        val topY = chartBottom - incH
                        draw3DMetallicColumn(
                            left = leftX,
                            top = topY,
                            width = barW,
                            height = incH,
                            baseColor = colors.incomeGreen,
                            depthX = depthX,
                            depthY = depthY,
                            isHighlighted = isSelected,
                            selectionWeight = selW,
                            dimUnselected = true
                        )
                    }

                    val expH = ((expOf(pt).toFloat() / maxBar.toFloat()) * usableH * chartProgress.value)
                        .coerceAtLeast(if (expOf(pt) > 0L) 5.dp.toPx() * chartProgress.value else 0f)
                    if (expH > 0f) {
                        val rightX = centerX + pairGap * 0.5f
                        val topY = chartBottom - expH
                        draw3DMetallicColumn(
                            left = rightX,
                            top = topY,
                            width = barW,
                            height = expH,
                            baseColor = colors.expenseRed,
                            depthX = depthX,
                            depthY = depthY,
                            isHighlighted = isSelected,
                            selectionWeight = selW,
                            dimUnselected = true
                        )
                    }

                    val normNet = (netOf(pt) - minNet).toFloat() / netSpan.toFloat()
                    val netY = chartTop + usableH * (1f - normNet * 0.84f - 0.08f)
                    netCoords.add(Offset(idx * groupW + groupW / 2f, netY))
                }

                // Precision net-result trajectory line over the 3D grouped columns
                clipRect(right = size.width * chartProgress.value) {
                    drawAutovexLuminousLine(
                        coords = netCoords,
                        baselineY = chartBottom,
                        lineColor = colors.telemetryCyan,
                        drawAreaFill = false
                    )

                    netCoords.forEachIndexed { idx, offset ->
                        val nodeColor = if (netOf(points[idx]) >= 0L) colors.telemetryCyan else colors.expenseRedBright
                        val selW = selectionWeights.getOrElse(idx) { 0f }
                        drawAutovexPointMarker(
                            center = offset,
                            baselineY = chartBottom,
                            color = nodeColor,
                            isHighlighted = idx == selectedIndex,
                            highlightWeight = selW
                        )
                    }
                }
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
 * AUTOVEX 2.0 chronological line/area chart showing historical balance evolution by date
 * inside a recessed digital instrument cavity with technical grid, luminous halo, and scale.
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
    val lineColor = when {
        isCreditCardScope -> colors.warningAmber
        points.last().balanceCents >= 0L -> colors.incomeGreen
        else -> colors.expenseRed
    }

    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val lineProgress = remember(points, isCreditCardScope) { Animatable(0f) }

    LaunchedEffect(points, isCreditCardScope, hasEnteredViewport) {
        if (!hasEnteredViewport) {
            lineProgress.snapTo(0f)
        } else {
            lineProgress.snapTo(0f)
            lineProgress.animateTo(1f, tween(durationMillis = 900, easing = FastOutSlowInEasing))
        }
    }

    Column(modifier = modifier.fillMaxWidth().then(viewportModifier)) {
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
                JustifiedKeyValueRow(
                    label = if (isCreditCardScope) "Compras" else "Entradas",
                    value = CurrencyFormatter.formatCents(selected.inflowsCents),
                    labelStyle = MaterialTheme.typography.labelSmall,
                    valueStyle = MaterialTheme.typography.labelSmall,
                    valueTone = if (isCreditCardScope) FinancialTone.NEGATIVE else FinancialTone.POSITIVE
                )
                JustifiedKeyValueRow(
                    label = if (isCreditCardScope) "Pagto / Estorno" else "Saídas",
                    value = CurrencyFormatter.formatCents(selected.outflowsCents),
                    labelStyle = MaterialTheme.typography.labelSmall,
                    valueStyle = MaterialTheme.typography.labelSmall,
                    valueTone = if (isCreditCardScope) FinancialTone.POSITIVE else FinancialTone.NEGATIVE
                )
            }
        }

        Spacer(modifier = Modifier.height(9.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 13.dp,
            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp)
        ) {
            AutovexScaleHeaderRow(
                minLabel = formatCompactScaleCents(minVal),
                maxLabel = formatCompactScaleCents(maxVal),
                legendItems = listOf(
                    (if (isCreditCardScope) "Fatura" else "Saldo") to lineColor
                )
            )
            Spacer(modifier = Modifier.height(6.dp))

            val selectionWeights = key(points.size) {
                points.indices.map { idx ->
                    animateFloatAsState(
                        targetValue = if (idx == selectedIndex) 1f else 0f,
                        animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
                        label = "bal_sel_$idx"
                    ).value
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(132.dp)
            ) {
                val padX = 14.dp.toPx()
                val padTop = 12.dp.toPx()
                val padBottom = 10.dp.toPx()
                val usableW = (size.width - padX * 2).coerceAtLeast(10f)
                val usableH = (size.height - padTop - padBottom).coerceAtLeast(10f)
                val baselineY = size.height - padBottom

                drawAutovexTechnicalGrid(
                    chartTop = padTop,
                    chartBottom = baselineY,
                    horizontalSteps = 3,
                    verticalDivisions = (points.size - 1).coerceIn(2, 6)
                )

                val coords = points.mapIndexed { idx, pt ->
                    val x = padX + (usableW * idx / (points.size - 1).coerceAtLeast(1))
                    val norm = (pt.balanceCents - minVal).toFloat() / span.toFloat()
                    val y = padTop + usableH * (1f - norm)
                    Offset(x, y)
                }

                clipRect(right = size.width * lineProgress.value) {
                    drawAutovexLuminousLine(
                        coords = coords,
                        baselineY = baselineY,
                        lineColor = lineColor,
                        drawAreaFill = true
                    )

                    coords.forEachIndexed { idx, pt ->
                        val selW = selectionWeights.getOrElse(idx) { 0f }
                        drawAutovexPointMarker(
                            center = pt,
                            baselineY = baselineY,
                            color = lerp(lineColor, colors.telemetryCyan, selW),
                            isHighlighted = idx == selectedIndex,
                            highlightWeight = selW
                        )
                    }
                }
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
 * AUTOVEX 2.0 chronological Cash Flow Projection chart (30 / 60 / 90 days) highlighting projected
 * closing balance, zero reference rail, luminous halo curve, and crimson negative-cash alerts.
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
    val lineColor = if (buckets.any { it.isNegativeAlert }) colors.expenseRedBright else colors.incomeGreen

    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val lineProgress = remember(buckets) { Animatable(0f) }

    LaunchedEffect(buckets, hasEnteredViewport) {
        if (!hasEnteredViewport) {
            lineProgress.snapTo(0f)
        } else {
            lineProgress.snapTo(0f)
            lineProgress.animateTo(1f, tween(durationMillis = 900, easing = FastOutSlowInEasing))
        }
    }

    DebossedWellBox(
        modifier = modifier
            .fillMaxWidth()
            .then(viewportModifier),
        cornerRadius = 13.dp,
        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp)
    ) {
        AutovexScaleHeaderRow(
            minLabel = formatCompactScaleCents(minBal),
            maxLabel = formatCompactScaleCents(maxBal),
            legendItems = listOf(
                "Projeção" to lineColor,
                "Linha R$\u00A00" to colors.expenseRed
            )
        )
        Spacer(modifier = Modifier.height(6.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(130.dp)
        ) {
            val padX = 16.dp.toPx()
            val padTop = 12.dp.toPx()
            val padBottom = 10.dp.toPx()
            val usableW = (size.width - padX * 2).coerceAtLeast(10f)
            val usableH = (size.height - padTop - padBottom).coerceAtLeast(10f)
            val baselineY = size.height - padBottom

            drawAutovexTechnicalGrid(
                chartTop = padTop,
                chartBottom = baselineY,
                horizontalSteps = 3,
                verticalDivisions = (buckets.size - 1).coerceIn(2, 5)
            )

            // Zero baseline reference rail
            val zeroNorm = (0L - minBal).toFloat() / span.toFloat()
            val zeroY = padTop + usableH * (1f - zeroNorm)
            drawLine(
                color = colors.expenseRed.copy(alpha = 0.62f),
                start = Offset(0f, zeroY),
                end = Offset(size.width, zeroY),
                strokeWidth = 1.2.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 4.dp.toPx()), 0f)
            )

            val coords = buckets.mapIndexed { idx, b ->
                val x = padX + (usableW * idx / (buckets.size - 1).coerceAtLeast(1))
                val norm = (b.projectedClosingBalanceCents - minBal).toFloat() / span.toFloat()
                val y = padTop + usableH * (1f - norm)
                Offset(x, y)
            }

            clipRect(right = size.width * lineProgress.value) {
                drawAutovexLuminousLine(
                    coords = coords,
                    baselineY = baselineY,
                    lineColor = lineColor,
                    drawAreaFill = true
                )

                coords.forEachIndexed { idx, pt ->
                    val isAlert = buckets[idx].isNegativeAlert
                    val pinColor = if (isAlert) colors.expenseRedBright else colors.incomeGreen
                    drawAutovexPointMarker(
                        center = pt,
                        baselineY = baselineY,
                        color = pinColor,
                        isHighlighted = isAlert || idx == coords.lastIndex
                    )
                }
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
                        autoSize = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    AnimatedEngravedValue(
                        text = CurrencyFormatter.formatCents(b.projectedClosingBalanceCents),
                        style = NumericCompactStyle.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize),
                        tone = if (b.isNegativeAlert) FinancialTone.NEGATIVE else FinancialTone.POSITIVE,
                        textAlign = TextAlign.Center,
                        autoSize = true,
                        minAutoSizeSp = 8.5.sp,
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
 * Interactive AUTOVEX 2.0 historical indicator evolution chart supporting Savings %, Commitment %,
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

    val lineColor = when (metric) {
        IndicatorChartMetric.SAVINGS -> colors.incomeGreen
        IndicatorChartMetric.COMMITMENT -> colors.warningAmber
        IndicatorChartMetric.RECURRING -> colors.telemetryCyan
        IndicatorChartMetric.NET -> if (sel.netCents >= 0L) colors.incomeGreen else colors.expenseRedBright
    }

    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val lineProgress = remember(points, metric) { Animatable(0f) }

    LaunchedEffect(points, metric, hasEnteredViewport) {
        if (!hasEnteredViewport) {
            lineProgress.snapTo(0f)
        } else {
            lineProgress.snapTo(0f)
            lineProgress.animateTo(1f, tween(durationMillis = 900, easing = FastOutSlowInEasing))
        }
    }

    Column(modifier = modifier.fillMaxWidth().then(viewportModifier)) {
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

        Spacer(modifier = Modifier.height(9.dp))

        DebossedWellBox(
            modifier = Modifier.fillMaxWidth(),
            cornerRadius = 13.dp,
            contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp)
        ) {
            val minLabel = if (metric.isCurrency) formatCompactScaleCents(minV.toLong()) else String.format("%.0f%%", minV)
            val maxLabel = if (metric.isCurrency) formatCompactScaleCents(maxV.toLong()) else String.format("%.0f%%", maxV)

            AutovexScaleHeaderRow(
                minLabel = minLabel,
                maxLabel = maxLabel,
                legendItems = listOf(metric.labelPt to lineColor)
            )
            Spacer(modifier = Modifier.height(6.dp))

            val selectionWeights = key(points.size) {
                points.indices.map { idx ->
                    animateFloatAsState(
                        targetValue = if (idx == selectedIdx) 1f else 0f,
                        animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
                        label = "hist_sel_$idx"
                    ).value
                }
            }

            Canvas(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(122.dp)
            ) {
                val padX = 14.dp.toPx()
                val padTop = 12.dp.toPx()
                val padBottom = 10.dp.toPx()
                val usableW = (size.width - padX * 2).coerceAtLeast(10f)
                val usableH = (size.height - padTop - padBottom).coerceAtLeast(10f)
                val baselineY = size.height - padBottom

                drawAutovexTechnicalGrid(
                    chartTop = padTop,
                    chartBottom = baselineY,
                    horizontalSteps = 3,
                    verticalDivisions = (points.size - 1).coerceIn(2, 6)
                )

                val coords = points.mapIndexed { idx, p ->
                    val x = padX + (usableW * idx / (points.size - 1).coerceAtLeast(1))
                    val norm = ((valueOf(p) - minV) / span).toFloat()
                    val y = padTop + usableH * (1f - norm)
                    Offset(x, y)
                }

                clipRect(right = size.width * lineProgress.value) {
                    drawAutovexLuminousLine(
                        coords = coords,
                        baselineY = baselineY,
                        lineColor = lineColor,
                        drawAreaFill = true
                    )

                    coords.forEachIndexed { idx, pt ->
                        val selW = selectionWeights.getOrElse(idx) { 0f }
                        drawAutovexPointMarker(
                            center = pt,
                            baselineY = baselineY,
                            color = lerp(lineColor, colors.textPrimary, selW),
                            isHighlighted = idx == selectedIdx,
                            highlightWeight = selW
                        )
                    }
                }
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
