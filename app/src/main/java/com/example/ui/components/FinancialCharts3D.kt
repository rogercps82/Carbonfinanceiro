package com.example.ui.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.domain.model.CashFlowPoint
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.MonthlyEvolutionPoint
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.max

// =================================================================================================
// AUTOVEX 2.0 SHARED DIGITAL INSTRUMENT CLUSTER PRIMITIVES
// =================================================================================================

internal fun formatCompactScaleCents(cents: Long): String {
    val sign = if (cents < 0L) "-" else ""
    val absReais = abs(cents) / 100.0
    return when {
        absReais >= 1_000_000.0 -> "${sign}R$\u00A0${String.format("%.1fM", absReais / 1_000_000.0)}"
        absReais >= 1_000.0 -> "${sign}R$\u00A0${String.format("%.1fk", absReais / 1_000.0)}"
        else -> "${sign}R$\u00A0${absReais.toInt()}"
    }
}

/**
 * Draws a discreet architectural reference grid inside a recessed chart frame.
 */
internal fun DrawScope.drawAutovexTechnicalGrid(
    chartTop: Float,
    chartBottom: Float,
    chartLeft: Float = 0f,
    chartRight: Float = size.width,
    horizontalSteps: Int = 3,
    verticalDivisions: Int = 4
) {
    val usableH = (chartBottom - chartTop).coerceAtLeast(10f)
    val usableW = (chartRight - chartLeft).coerceAtLeast(10f)
    val dashEffect = PathEffect.dashPathEffect(floatArrayOf(4.dp.toPx(), 4.dp.toPx()), 0f)

    if (verticalDivisions > 1) {
        for (v in 1 until verticalDivisions) {
            val x = chartLeft + (usableW * v / verticalDivisions.toFloat())
            drawLine(
                color = Color(0x148894A8),
                start = Offset(x, chartTop),
                end = Offset(x, chartBottom),
                strokeWidth = 0.75.dp.toPx()
            )
        }
    }

    for (i in 0..horizontalSteps) {
        val y = chartTop + (usableH / horizontalSteps.toFloat()) * i
        val isBaseline = i == horizontalSteps
        drawLine(
            color = if (isBaseline) Color(0x3D8894A8) else Color(0x1E8894A8),
            start = Offset(chartLeft, y),
            end = Offset(chartRight, y),
            strokeWidth = if (isBaseline) 1.dp.toPx() else 0.75.dp.toPx(),
            pathEffect = if (isBaseline) null else dashEffect
        )
    }
}

/**
 * Draws a clean, precision executive trend line with optional soft vertical gradient fill.
 * Zero neon halos, zero artificial shadows, zero specular glare lines.
 */
internal fun DrawScope.drawAutovexLuminousLine(
    coords: List<Offset>,
    baselineY: Float,
    lineColor: Color,
    @Suppress("UNUSED_PARAMETER") brightCoreColor: Color = Color.White,
    drawAreaFill: Boolean = true
) {
    if (coords.isEmpty()) return

    val strokePath = Path().apply {
        moveTo(coords.first().x, coords.first().y)
        if (coords.size == 2) {
            lineTo(coords[1].x, coords[1].y)
        } else {
            for (i in 1 until coords.size) {
                val prev = coords[i - 1]
                val curr = coords[i]
                val midX = (prev.x + curr.x) * 0.5f
                cubicTo(midX, prev.y, midX, curr.y, curr.x, curr.y)
            }
        }
    }

    if (drawAreaFill && coords.size >= 2) {
        val areaPath = Path().apply {
            addPath(strokePath)
            lineTo(coords.last().x, baselineY)
            lineTo(coords.first().x, baselineY)
            close()
        }
        drawPath(
            path = areaPath,
            brush = Brush.verticalGradient(
                colors = listOf(
                    lineColor.copy(alpha = 0.16f),
                    lineColor.copy(alpha = 0.04f),
                    Color.Transparent
                ),
                startY = coords.minOf { it.y },
                endY = baselineY
            )
        )
    }

    if (coords.size >= 2) {
        drawPath(
            path = strokePath,
            color = lineColor,
            style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
        )
    }
}

/**
 * Draws clean, discreet executive chart point markers with a hairline drop-guide on selection.
 */
internal fun DrawScope.drawAutovexPointMarker(
    center: Offset,
    baselineY: Float,
    color: Color,
    isHighlighted: Boolean
) {
    if (isHighlighted) {
        drawLine(
            color = color.copy(alpha = 0.34f),
            start = Offset(center.x, center.y),
            end = Offset(center.x, baselineY),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()), 0f)
        )
        drawCircle(color = Color(0xFF10141B), radius = 6.dp.toPx(), center = center)
        drawCircle(
            color = color.copy(alpha = 0.65f),
            radius = 6.dp.toPx(),
            center = center,
            style = Stroke(width = 1.2.dp.toPx())
        )
        drawCircle(color = color, radius = 3.6.dp.toPx(), center = center)
    } else {
        drawCircle(color = Color(0xFF10141B), radius = 3.8.dp.toPx(), center = center)
        drawCircle(color = color, radius = 2.5.dp.toPx(), center = center)
    }
}

/**
 * Compact executive header scale strip displayed above chart canvases for clear legend and bounds.
 */
@Composable
internal fun AutovexScaleHeaderRow(
    minLabel: String,
    maxLabel: String,
    legendItems: List<Pair<String, Color>> = emptyList()
) {
    val colors = LocalVexFinColors.current
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (legendItems.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f, fill = false)
            ) {
                legendItems.forEach { (label, dotColor) ->
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .drawBehind { drawCircle(dotColor) }
                        )
                        Spacer(modifier = Modifier.width(5.dp))
                        EngravedLabel(
                            text = label,
                            style = MaterialTheme.typography.labelSmall,
                            color = colors.textSecondary,
                            autoSize = true
                        )
                    }
                }
            }
            Spacer(modifier = Modifier.width(8.dp))
        }
        EngravedLabel(
            text = "$minLabel — $maxLabel",
            style = MaterialTheme.typography.labelSmall,
            color = colors.textMuted,
            textAlign = TextAlign.End,
            autoSize = true
        )
    }
}

/**
 * 3D-extruded Donut Chart for Expenses by Category housed in an AUTOVEX recessed instrument display,
 * featuring lower 3D cylinder extrusion depth, specular highlight ring, center telemetry readout,
 * and single-line right-aligned legend percentages.
 */
@Composable
fun CategoryDonutChart3D(
    items: List<CategoryBreakdownItem>,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val animProgress = remember(items) { Animatable(0f) }

    LaunchedEffect(items) {
        animProgress.snapTo(0f)
        animProgress.animateTo(1f, tween(durationMillis = 720, easing = FastOutSlowInEasing))
    }

    if (items.isEmpty()) {
        DebossedWellBox(
            modifier = modifier
                .fillMaxWidth()
                .height(124.dp),
            cornerRadius = 8.dp,
            contentPadding = PaddingValues(14.dp)
        ) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                EngravedLabel(
                    text = "Nenhuma despesa categorizada no período.",
                    style = MaterialTheme.typography.bodyMedium
                )
            }
        }
        return
    }

    val totalCents = items.sumOf { it.amountCents }

    DebossedWellBox(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 8.dp,
        contentPadding = PaddingValues(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.size(138.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val strokeWidth = 18.dp.toPx()
                    val inset = strokeWidth / 2f + 6.dp.toPx()
                    val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                    val center = Offset(size.width / 2f, size.height / 2f)

                    // Subtle recessed track ring
                    drawCircle(
                        color = Color(0xFF1A202B),
                        radius = arcSize.minDimension / 2f,
                        center = center,
                        style = Stroke(width = strokeWidth)
                    )

                    // Clean, flat precision segments
                    var startAngle = -90f
                    for (item in items) {
                        val sweep = (item.sharePercent / 100f) * 360f * animProgress.value
                        val segColor = Color(item.colorHex)
                        if (sweep > 1f) {
                            val clampedSweep = (sweep - 2.0f).coerceAtLeast(1f)
                            drawArc(
                                color = segColor,
                                startAngle = startAngle,
                                sweepAngle = clampedSweep,
                                useCenter = false,
                                topLeft = Offset(inset, inset),
                                size = arcSize,
                                style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                            )
                        }
                        startAngle += sweep
                    }
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 18.dp)
                ) {
                    EngravedLabel(
                        text = "TOTAL",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                    EngravedText(
                        text = CurrencyFormatter.formatCents(totalCents),
                        style = MaterialTheme.typography.labelMedium,
                        tone = FinancialTone.NEGATIVE,
                        textAlign = TextAlign.Center,
                        autoSize = true,
                        minAutoSizeSp = 8.5.sp
                    )
                }
            }

            val legendEntries = remember(items) {
                if (items.size <= 5) {
                    items.map { Triple(it.categoryName, it.sharePercent, Color(it.colorHex)) }
                } else {
                    val top4 = items.take(4).map { Triple(it.categoryName, it.sharePercent, Color(it.colorHex)) }
                    val remaining = items.drop(4)
                    val othersShare = remaining.sumOf { it.sharePercent.toDouble() }.toFloat()
                    top4 + Triple("Outros (+${remaining.size})", othersShare, Color(0xFF8C97A8))
                }
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                legendEntries.forEach { (label, share, dotColor) ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(CircleShape)
                                .drawBehind { drawCircle(dotColor) }
                        )
                        Spacer(modifier = Modifier.width(7.dp))
                        EngravedLabel(
                            text = label,
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.textPrimary,
                            autoSize = true,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        EngravedText(
                            text = "${share.toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            tone = FinancialTone.NEUTRAL,
                            textAlign = TextAlign.End,
                            autoSize = true,
                            modifier = Modifier.width(36.dp)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Interactive AUTOVEX-styled 3D Metallic Horizontal Bar Chart of Expense/Income Classes.
 * Preserves the AnimatedContent crash fix (`targetState = items`, `contentKey = { it.isEmpty() }`),
 * shimmer bounds protection, and `expense_bar_*` testTags.
 */
@Composable
fun CategoryExpenseHorizontalBarChart(
    items: List<CategoryBreakdownItem>,
    onBarClick: (CategoryBreakdownItem) -> Unit,
    modifier: Modifier = Modifier,
    periodKey: String = "",
    valueTone: FinancialTone = FinancialTone.NEGATIVE,
    emptyMessage: String = "Nenhuma classe de despesa registrada no período.",
    hintText: String = "Toque em qualquer barra para abrir as despesas detalhadas da classe."
) {
    val colors = LocalVexFinColors.current

    val dataSignature = remember(items, periodKey) {
        buildString {
            append(periodKey)
            items.forEach { append('|').append(it.categoryId).append(':').append(it.amountCents) }
        }
    }

    var hasRenderedOnce by remember { mutableStateOf(false) }
    val updateSweepProgress = remember { Animatable(0f) }

    LaunchedEffect(dataSignature) {
        if (hasRenderedOnce && items.isNotEmpty()) {
            updateSweepProgress.snapTo(0f)
            updateSweepProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 620, easing = FastOutSlowInEasing)
            )
            updateSweepProgress.snapTo(0f)
        } else {
            hasRenderedOnce = true
        }
    }

    AnimatedContent(
        targetState = items,
        contentKey = { it.isEmpty() },
        transitionSpec = {
            (fadeIn(tween(300, easing = FastOutSlowInEasing)) +
                slideInVertically(tween(300, easing = FastOutSlowInEasing)) { it / 12 }) togetherWith
                fadeOut(tween(200, easing = FastOutSlowInEasing))
        },
        label = "expense_bars_empty_transition",
        modifier = modifier
            .fillMaxWidth()
            .animateContentSize(
                animationSpec = spring(
                    dampingRatio = Spring.DampingRatioNoBouncy,
                    stiffness = Spring.StiffnessMediumLow
                )
            )
    ) { animatedItems ->
        if (animatedItems.isEmpty()) {
            DebossedWellBox(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(112.dp),
                cornerRadius = 13.dp,
                contentPadding = PaddingValues(16.dp)
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.Center
                ) {
                    EngravedLabel(
                        text = emptyMessage,
                        style = MaterialTheme.typography.bodyMedium,
                        maxLines = 2,
                        textAlign = TextAlign.Center
                    )
                }
            }
        } else {
            val maxAmountCents = (animatedItems.maxOfOrNull { it.amountCents } ?: 1L).coerceAtLeast(1L)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(9.dp)
            ) {
                animatedItems.forEachIndexed { index, item ->
                    key(item.categoryId) {
                        AnimatedExpenseClassBarRow(
                            item = item,
                            index = index,
                            maxAmountCents = maxAmountCents,
                            sweepProgress = updateSweepProgress.value,
                            valueTone = valueTone,
                            onBarClick = onBarClick
                        )
                    }
                }

                EngravedLabel(
                    text = hintText,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textMuted,
                    maxLines = 2
                )
            }
        }
    }
}

@Composable
private fun AnimatedExpenseClassBarRow(
    item: CategoryBreakdownItem,
    index: Int,
    maxAmountCents: Long,
    sweepProgress: Float,
    valueTone: FinancialTone,
    onBarClick: (CategoryBreakdownItem) -> Unit
) {
    val colors = LocalVexFinColors.current
    val barColor = Color(item.colorHex)
    val darkBarColor = Color(
        red = barColor.red * 0.42f,
        green = barColor.green * 0.42f,
        blue = barColor.blue * 0.42f,
        alpha = 1f
    )
    val brightBarColor = Color(
        red = (barColor.red + 0.28f).coerceAtMost(1f),
        green = (barColor.green + 0.28f).coerceAtMost(1f),
        blue = (barColor.blue + 0.28f).coerceAtMost(1f),
        alpha = 1f
    )

    var revealed by remember(item.categoryId) { mutableStateOf(false) }
    LaunchedEffect(item.categoryId) {
        if (!revealed) {
            delay((index * 45L).coerceAtMost(240L))
            revealed = true
        }
    }

    val targetFraction = if (revealed) {
        (item.amountCents.toFloat() / maxAmountCents.toFloat()).coerceIn(0.05f, 1f)
    } else {
        0.04f
    }

    val animatedFraction by animateFloatAsState(
        targetValue = targetFraction,
        animationSpec = spring(
            dampingRatio = 0.84f,
            stiffness = Spring.StiffnessLow
        ),
        label = "expense_bar_fraction_${item.categoryId}"
    )

    val animatedShare by animateFloatAsState(
        targetValue = if (revealed) item.sharePercent else 0f,
        animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing),
        label = "expense_bar_share_${item.categoryId}"
    )

    val interactionSource = remember(item.categoryId) { MutableInteractionSource() }

    DebossedWellBox(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .clip(asymmetricChamferShape(8.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = colors.steelHighlight),
                onClick = { onBarClick(item) }
            )
            .testTag("expense_bar_${item.categoryId}"),
        cornerRadius = 12.dp,
        accent = SteelAccent.NONE,
        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 9.dp)
    ) {
        // Header Row: Color indicator + Category Name + Count | Attached R$ Value + Share % + Chevron
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.weight(1f)
            ) {
                Box(
                    modifier = Modifier
                        .size(8.dp)
                        .clip(CircleShape)
                        .drawBehind { drawCircle(barColor) }
                )
                Spacer(modifier = Modifier.width(7.dp))
                EngravedText(
                    text = item.categoryName,
                    style = MaterialTheme.typography.labelMedium,
                    tone = FinancialTone.NEUTRAL,
                    autoSize = true,
                    modifier = Modifier.weight(1f, fill = false)
                )
                if (item.transactionCount > 0) {
                    Spacer(modifier = Modifier.width(4.dp))
                    EngravedLabel(
                        text = "(${item.transactionCount})",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                }
            }

            Spacer(modifier = Modifier.width(6.dp))

            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedEngravedCurrency(
                    amountCents = item.amountCents,
                    style = NumericCompactStyle,
                    tone = valueTone,
                    glowEnabled = true,
                    justified = false,
                    textAlign = TextAlign.End
                )
                Spacer(modifier = Modifier.width(5.dp))
                EngravedLabel(
                    text = "${animatedShare.toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    textAlign = TextAlign.End,
                    autoSize = true,
                    modifier = Modifier.width(34.dp)
                )
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Ver detalhes de ${item.categoryName}",
                    tint = colors.steelHighlight,
                    modifier = Modifier.size(15.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(7.dp))

        // Clean Executive Recessed Horizontal Bar Track (zero neon halo, zero specular glare)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(9.dp)
        ) {
            val corner = CornerRadius(4.5.dp.toPx(), 4.5.dp.toPx())
            drawRoundRect(
                color = Color(0xFF1A202B),
                size = size,
                cornerRadius = corner
            )
            // Subtle 25% / 50% / 75% reference ticks
            for (tick in 1..3) {
                val tx = size.width * (tick / 4f)
                drawLine(
                    color = Color(0x228894A8),
                    start = Offset(tx, 1.dp.toPx()),
                    end = Offset(tx, size.height - 1.dp.toPx()),
                    strokeWidth = 0.75.dp.toPx()
                )
            }

            val barW = (size.width * animatedFraction).coerceAtLeast(8.dp.toPx())
            drawRoundRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(darkBarColor, barColor, brightBarColor),
                    startX = 0f,
                    endX = barW
                ),
                topLeft = Offset.Zero,
                size = Size(barW, size.height),
                cornerRadius = corner
            )

            // Discreet transition sheen on live update (strictly bounded endX >= startX)
            if (sweepProgress > 0.01f && sweepProgress < 0.99f) {
                val sweepWidth = (barW * 0.30f).coerceAtLeast(20.dp.toPx())
                val sweepCenterX = -sweepWidth * 0.5f + (barW + sweepWidth) * sweepProgress
                val startX = (sweepCenterX - sweepWidth / 2f).coerceIn(0f, barW)
                val endX = (sweepCenterX + sweepWidth / 2f).coerceIn(startX, barW)
                if (endX > startX + 2f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0x24FFFFFF),
                                Color.Transparent
                            ),
                            startX = startX,
                            endX = endX
                        ),
                        topLeft = Offset(startX, 0f),
                        size = Size(endX - startX, size.height),
                        cornerRadius = corner
                    )
                }
            }
        }
    }
}

/**
 * AUTOVEX-styled 3D grouped vertical column chart comparing monthly Receitas (olive-green)
 * vs Despesas (crimson) inside a recessed digital instrument display with technical grid and scale.
 */
@Composable
fun MonthlyEvolutionBarChart3D(
    points: List<MonthlyEvolutionPoint>,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    val animProgress = remember(points) { Animatable(0f) }

    LaunchedEffect(points) {
        animProgress.snapTo(0f)
        animProgress.animateTo(1f, tween(durationMillis = 760, easing = FastOutSlowInEasing))
    }

    val maxVal = points.maxOfOrNull { max(it.incomeCents, it.expenseCents) } ?: 0L
    if (points.isEmpty() || maxVal <= 0L) {
        DebossedWellBox(
            modifier = modifier
                .fillMaxWidth()
                .height(132.dp),
            cornerRadius = 8.dp,
            contentPadding = PaddingValues(14.dp)
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EngravedLabel(
                    text = "Registre lançamentos para visualizar a evolução mensal.",
                    style = MaterialTheme.typography.bodyMedium,
                    maxLines = 2,
                    textAlign = TextAlign.Center
                )
            }
        }
        return
    }

    DebossedWellBox(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 8.dp,
        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp)
    ) {
        AutovexScaleHeaderRow(
            minLabel = "R$\u00A00",
            maxLabel = formatCompactScaleCents(maxVal),
            legendItems = listOf(
                "Receitas" to colors.incomeGreen,
                "Despesas" to colors.expenseRed
            )
        )
        Spacer(modifier = Modifier.height(6.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(148.dp)
        ) {
            val chartBottom = size.height - 6.dp.toPx()
            val chartTop = 10.dp.toPx()
            val usableHeight = (chartBottom - chartTop).coerceAtLeast(10f)

            drawAutovexTechnicalGrid(
                chartTop = chartTop,
                chartBottom = chartBottom,
                horizontalSteps = 3,
                verticalDivisions = points.size.coerceIn(2, 6)
            )

            val groupWidth = size.width / points.size.coerceAtLeast(1)
            val barWidth = (groupWidth * 0.28f).coerceIn(7.dp.toPx(), 18.dp.toPx())
            val greenBase = Color(0xFF1F6E47)
            val redBase = Color(0xFF8C2A34)

            points.forEachIndexed { idx, pt ->
                val centerX = idx * groupWidth + groupWidth / 2f
                val isLast = idx == points.lastIndex

                if (isLast) {
                    drawRoundRect(
                        color = Color(0x10FFFFFF),
                        topLeft = Offset(idx * groupWidth + 2.dp.toPx(), chartTop),
                        size = Size((groupWidth - 4.dp.toPx()).coerceAtLeast(4f), usableHeight),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }

                // Income bar (left - Executive Emerald Green)
                val incH = ((pt.incomeCents.toFloat() / maxVal.toFloat()) * usableHeight * animProgress.value)
                    .coerceAtLeast(if (pt.incomeCents > 0L) 4.dp.toPx() else 0f)
                if (incH > 0f) {
                    val leftX = centerX - barWidth - 2.dp.toPx()
                    val topY = chartBottom - incH
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(colors.incomeGreen, greenBase),
                            startY = topY,
                            endY = chartBottom
                        ),
                        topLeft = Offset(leftX, topY),
                        size = Size(barWidth, incH),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }

                // Expense bar (right - Executive Crimson Red)
                val expH = ((pt.expenseCents.toFloat() / maxVal.toFloat()) * usableHeight * animProgress.value)
                    .coerceAtLeast(if (pt.expenseCents > 0L) 4.dp.toPx() else 0f)
                if (expH > 0f) {
                    val rightX = centerX + 2.dp.toPx()
                    val topY = chartBottom - expH
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(colors.expenseRed, redBase),
                            startY = topY,
                            endY = chartBottom
                        ),
                        topLeft = Offset(rightX, topY),
                        size = Size(barWidth, expH),
                        cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            points.forEachIndexed { idx, pt ->
                EngravedLabel(
                    text = pt.monthLabel.substringBefore("/"),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (idx == points.lastIndex) colors.textPrimary else colors.textMuted,
                    autoSize = true
                )
            }
        }
    }
}

/**
 * AUTOVEX 2.0 glowing cash-flow trajectory area chart inside a recessed instrument display,
 * with subtle technical grid, Y scale, luminous halo curve, gradient fill, refined markers,
 * and emphasized final projection node.
 */
@Composable
fun CashFlowTimelineChart3D(
    points: List<CashFlowPoint>,
    modifier: Modifier = Modifier
) {
    val colors = LocalVexFinColors.current
    if (points.isEmpty()) return

    val minVal = points.minOf { it.closingBalanceCents }
    val maxVal = points.maxOf { it.closingBalanceCents }
    val span = (maxVal - minVal).coerceAtLeast(100L)
    val lineColor = if (points.last().closingBalanceCents >= 0L) colors.incomeGreen else colors.expenseRed

    DebossedWellBox(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 8.dp,
        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp)
    ) {
        AutovexScaleHeaderRow(
            minLabel = formatCompactScaleCents(minVal),
            maxLabel = formatCompactScaleCents(maxVal),
            legendItems = listOf(
                "Efetivo" to lineColor,
                "Projetado" to colors.telemetryCyan
            )
        )
        Spacer(modifier = Modifier.height(6.dp))

        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(116.dp)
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

            // Zero line when range spans negative and positive
            if (minVal < 0L && maxVal > 0L) {
                val zeroNorm = (0L - minVal).toFloat() / span.toFloat()
                val zeroY = padTop + usableH * (1f - zeroNorm)
                drawLine(
                    color = colors.expenseRed.copy(alpha = 0.45f),
                    start = Offset(0f, zeroY),
                    end = Offset(size.width, zeroY),
                    strokeWidth = 1.dp.toPx()
                )
            }

            val coords = points.mapIndexed { idx, pt ->
                val x = padX + (usableW * idx / (points.size - 1).coerceAtLeast(1))
                val norm = (pt.closingBalanceCents - minVal).toFloat() / span.toFloat()
                val y = padTop + usableH * (1f - norm)
                Offset(x, y)
            }

            drawAutovexLuminousLine(
                coords = coords,
                baselineY = baselineY,
                lineColor = lineColor,
                drawAreaFill = true
            )

            coords.forEachIndexed { idx, pt ->
                val pinColor = if (points[idx].isProjected) colors.telemetryCyan else lineColor
                drawAutovexPointMarker(
                    center = pt,
                    baselineY = baselineY,
                    color = pinColor,
                    isHighlighted = idx == coords.lastIndex
                )
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            points.forEach { pt ->
                Column(
                    modifier = Modifier.weight(1f),
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    EngravedLabel(
                        text = pt.label,
                        style = MaterialTheme.typography.labelSmall,
                        color = if (pt.isProjected) colors.telemetryCyan else colors.textSecondary,
                        textAlign = TextAlign.Center,
                        autoSize = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    EngravedText(
                        text = CurrencyFormatter.formatCents(pt.closingBalanceCents),
                        style = NumericCompactStyle.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize),
                        tone = if (pt.closingBalanceCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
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
