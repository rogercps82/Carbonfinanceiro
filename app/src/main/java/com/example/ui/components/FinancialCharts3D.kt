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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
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
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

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
 * Darkens a color smoothly for 3D extruded side walls and recessed bevels.
 */
internal fun Color.darkenMetallic(factor: Float): Color {
    val keep = (1f - factor).coerceIn(0f, 1f)
    return Color(
        red = (red * keep).coerceIn(0f, 1f),
        green = (green * keep).coerceIn(0f, 1f),
        blue = (blue * keep).coerceIn(0f, 1f),
        alpha = alpha
    )
}

/**
 * Lightens a color smoothly for top perspective caps and brushed-steel specular bevels.
 */
internal fun Color.lightenMetallic(factor: Float): Color {
    val lift = factor.coerceIn(0f, 1f)
    return Color(
        red = (red + (1f - red) * lift).coerceIn(0f, 1f),
        green = (green + (1f - green) * lift).coerceIn(0f, 1f),
        blue = (blue + (1f - blue) * lift).coerceIn(0f, 1f),
        alpha = alpha
    )
}

/**
 * Draws a subtle 3D perspective floor shelf along a bar chart baseline to anchor 3D columns.
 */
internal fun DrawScope.draw3DChartFloorPlane(
    chartBottom: Float,
    depthY: Float,
    chartLeft: Float = 0f,
    chartRight: Float = size.width
) {
    val shelfTop = chartBottom - depthY
    val floorPath = Path().apply {
        moveTo(chartLeft + depthY * 0.7f, shelfTop)
        lineTo(chartRight, shelfTop)
        lineTo(chartRight, chartBottom + 2.dp.toPx())
        lineTo(chartLeft, chartBottom + 2.dp.toPx())
        close()
    }
    drawPath(
        path = floorPath,
        brush = Brush.verticalGradient(
            colors = listOf(Color(0xFF141923), Color(0xFF0C1017)),
            startY = shelfTop,
            endY = chartBottom + 2.dp.toPx()
        )
    )
    drawLine(
        color = Color(0x2E8894A8),
        start = Offset(chartLeft, chartBottom),
        end = Offset(chartRight, chartBottom),
        strokeWidth = 0.9.dp.toPx()
    )
}

/**
 * Draws a true 3D extruded brushed-steel prism column with cast floor shadow, right shaded wall,
 * illuminated top perspective cap, directional metallic front face, and crisp machined bevels.
 * Zero neon halos or artificial outer glow.
 */
internal fun DrawScope.draw3DMetallicColumn(
    left: Float,
    top: Float,
    width: Float,
    height: Float,
    baseColor: Color,
    depthX: Float,
    depthY: Float,
    isHighlighted: Boolean = false,
    selectionWeight: Float = if (isHighlighted) 1f else 0f,
    dimUnselected: Boolean = false
) {
    if (width <= 0.5f || height <= 0.5f) return

    val w = selectionWeight.coerceIn(0f, 1f)
    val liftPx = if (dimUnselected && height > 1.5f) 2.5.dp.toPx() * w else 0f
    val effectiveTop = top - liftPx
    val effectiveHeight = height + liftPx
    val effectiveColor = if (dimUnselected && w < 0.99f) {
        baseColor.darkenMetallic((1f - w) * 0.22f)
    } else {
        baseColor
    }

    val right = left + width
    val bottom = effectiveTop + effectiveHeight
    val dx = depthX.coerceAtLeast(2.dp.toPx())
    val dy = depthY.coerceAtLeast(1.5.dp.toPx())

    // 1. Soft grounded floor cast shadow
    val shadowPath = Path().apply {
        moveTo(left + 1.dp.toPx(), bottom)
        lineTo(right + dx + 2.dp.toPx(), bottom - dy * 0.45f)
        lineTo(right + dx + 3.dp.toPx(), bottom + 2.dp.toPx())
        lineTo(left + 2.dp.toPx(), bottom + 2.dp.toPx())
        close()
    }
    drawPath(path = shadowPath, color = Color(0x52020408))

    // 2. Right 3D extruded shaded metallic wall
    val rightWallPath = Path().apply {
        moveTo(right, effectiveTop)
        lineTo(right + dx, effectiveTop - dy)
        lineTo(right + dx, bottom - dy)
        lineTo(right, bottom)
        close()
    }
    drawPath(
        path = rightWallPath,
        brush = Brush.verticalGradient(
            colors = listOf(
                effectiveColor.darkenMetallic(0.38f),
                effectiveColor.darkenMetallic(0.64f)
            ),
            startY = effectiveTop - dy,
            endY = bottom
        )
    )

    // 3. Top 3D perspective cap (catching directional overhead steel light)
    val topCapPath = Path().apply {
        moveTo(left, effectiveTop)
        lineTo(left + dx, effectiveTop - dy)
        lineTo(right + dx, effectiveTop - dy)
        lineTo(right, effectiveTop)
        close()
    }
    drawPath(
        path = topCapPath,
        brush = Brush.linearGradient(
            colors = listOf(
                effectiveColor.lightenMetallic(0.34f + 0.08f * w),
                effectiveColor.lightenMetallic(0.14f)
            ),
            start = Offset(left, effectiveTop - dy),
            end = Offset(right + dx, effectiveTop)
        )
    )

    // 4. Front brushed-metal face with vertical light falloff
    drawRect(
        brush = Brush.verticalGradient(
            colors = listOf(
                effectiveColor.lightenMetallic(0.08f + 0.06f * w),
                effectiveColor,
                effectiveColor.darkenMetallic(0.34f)
            ),
            startY = effectiveTop,
            endY = bottom
        ),
        topLeft = Offset(left, effectiveTop),
        size = Size(width, effectiveHeight)
    )

    // 5. Machined metallic edge bevels (crisp top-front ridge + vertical corner crease)
    drawLine(
        color = Color.White.copy(alpha = 0.32f + 0.16f * w),
        start = Offset(left, effectiveTop + 0.5f),
        end = Offset(right, effectiveTop + 0.5f),
        strokeWidth = 0.9.dp.toPx()
    )
    drawLine(
        color = Color(0x28FFFFFF),
        start = Offset(left + 0.5f, effectiveTop),
        end = Offset(left + 0.5f, bottom),
        strokeWidth = 0.75.dp.toPx()
    )
    drawLine(
        color = Color(0x5A030508),
        start = Offset(right, effectiveTop),
        end = Offset(right, bottom),
        strokeWidth = 0.8.dp.toPx()
    )
    if (w > 0.03f) {
        drawPath(
            path = topCapPath,
            color = Color.White.copy(alpha = 0.40f * w),
            style = Stroke(width = 0.85.dp.toPx())
        )
    }
}

/**
 * Builds an elliptical annular sector path for true 3D tilted extruded donut / pie rings.
 */
internal fun buildEllipticalAnnularSectorPath(
    cx: Float,
    cy: Float,
    outerRx: Float,
    outerRy: Float,
    innerRx: Float,
    innerRy: Float,
    startAngleDeg: Float,
    sweepAngleDeg: Float
): Path {
    val startRad = startAngleDeg * (PI / 180.0)
    val endRad = (startAngleDeg + sweepAngleDeg) * (PI / 180.0)
    val outerRect = Rect(cx - outerRx, cy - outerRy, cx + outerRx, cy + outerRy)
    val innerRect = Rect(cx - innerRx, cy - innerRy, cx + innerRx, cy + innerRy)

    return Path().apply {
        moveTo(
            cx + (outerRx * cos(startRad)).toFloat(),
            cy + (outerRy * sin(startRad)).toFloat()
        )
        arcTo(
            rect = outerRect,
            startAngleDegrees = startAngleDeg,
            sweepAngleDegrees = sweepAngleDeg,
            forceMoveTo = false
        )
        lineTo(
            cx + (innerRx * cos(endRad)).toFloat(),
            cy + (innerRy * sin(endRad)).toFloat()
        )
        arcTo(
            rect = innerRect,
            startAngleDegrees = startAngleDeg + sweepAngleDeg,
            sweepAngleDegrees = -sweepAngleDeg,
            forceMoveTo = false
        )
        close()
    }
}

/**
 * Draws clean, discreet 3D machined metallic chart point markers with a hairline drop-guide on selection.
 */
internal fun DrawScope.drawAutovexPointMarker(
    center: Offset,
    baselineY: Float,
    color: Color,
    isHighlighted: Boolean,
    highlightWeight: Float = if (isHighlighted) 1f else 0f
) {
    val w = highlightWeight.coerceIn(0f, 1f)
    if (w > 0.03f) {
        drawLine(
            color = color.copy(alpha = 0.36f * w),
            start = Offset(center.x, center.y),
            end = Offset(center.x, baselineY),
            strokeWidth = 1.dp.toPx(),
            pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 3.dp.toPx()), 0f)
        )
    }

    val collarR = (3.8f + (6.0f - 3.8f) * w).dp.toPx()
    val coreR = (2.6f + (3.8f - 2.6f) * w).dp.toPx()
    val shadowOffX = (0.7f + 0.3f * w).dp.toPx()
    val shadowOffY = (1.0f + 0.5f * w).dp.toPx()

    // Grounded contact shadow under raised marker
    drawCircle(
        color = Color(0xFF020408).copy(alpha = 0.33f + 0.09f * w),
        radius = collarR + 0.2.dp.toPx(),
        center = Offset(center.x + shadowOffX, center.y + shadowOffY)
    )
    drawCircle(color = Color(0xFF10141B), radius = collarR, center = center)

    if (w > 0.03f) {
        drawCircle(
            color = color.copy(alpha = 0.72f * w),
            radius = collarR,
            center = center,
            style = Stroke(width = 1.2.dp.toPx())
        )
    }

    drawCircle(
        brush = Brush.radialGradient(
            colors = listOf(color.lightenMetallic(0.38f + 0.07f * w), color, color.darkenMetallic(0.30f + 0.05f * w)),
            center = Offset(center.x - (0.8f + 0.4f * w).dp.toPx(), center.y - (0.8f + 0.4f * w).dp.toPx()),
            radius = coreR + 0.4.dp.toPx()
        ),
        radius = coreR,
        center = center
    )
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
    var selectedIndex by remember(items) { mutableStateOf(items.lastIndex.coerceAtLeast(0)) }
    val haptic = LocalHapticFeedback.current
    val selectedItem = items.getOrNull(selectedIndex)
    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val animProgress = remember(items) { Animatable(0f) }

    LaunchedEffect(items, hasEnteredViewport) {
        if (!hasEnteredViewport) {
            animProgress.snapTo(0f)
        } else {
            animProgress.snapTo(0f)
            animProgress.animateTo(1f, tween(durationMillis = 950, easing = FastOutSlowInEasing))
        }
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
        modifier = modifier
            .fillMaxWidth()
            .then(viewportModifier),
        cornerRadius = 8.dp,
        contentPadding = PaddingValues(12.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier.size(width = 148.dp, height = 138.dp),
                contentAlignment = Alignment.Center
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val cx = size.width / 2f
                    val extrusionDepth = 12.dp.toPx()
                    val topCenterY = (size.height - extrusionDepth) / 2f + 1.dp.toPx()
                    val outerRx = (size.width / 2f - 5.dp.toPx()).coerceAtLeast(24f)
                    val outerRy = (outerRx * 0.68f).coerceAtMost((size.height - extrusionDepth) / 2f - 4.dp.toPx())
                    val innerRx = outerRx * 0.57f
                    val innerRy = outerRy * 0.57f

                    // 1. Soft grounded elliptical cast shadow beneath the 3D ring
                    drawOval(
                        color = Color(0x46020408),
                        topLeft = Offset(cx - outerRx + 2.dp.toPx(), topCenterY - outerRy + extrusionDepth + 4.dp.toPx()),
                        size = Size(outerRx * 2f, outerRy * 2f)
                    )
                    drawOval(
                        color = Color(0x28020408),
                        topLeft = Offset(cx - outerRx - 1.dp.toPx(), topCenterY - outerRy + extrusionDepth + 6.dp.toPx()),
                        size = Size(outerRx * 2f + 4.dp.toPx(), outerRy * 2f + 2.dp.toPx())
                    )

                    // 2. Recessed dark metallic bed ring
                    val bedPath = buildEllipticalAnnularSectorPath(
                        cx = cx,
                        cy = topCenterY + extrusionDepth,
                        outerRx = outerRx,
                        outerRy = outerRy,
                        innerRx = innerRx,
                        innerRy = innerRy,
                        startAngleDeg = -90f,
                        sweepAngleDeg = 359.5f
                    )
                    drawPath(path = bedPath, color = Color(0xFF121721))

                    // Precompute active slices
                    data class DonutSlice(val index: Int, val start: Float, val sweep: Float, val color: Color)
                    val slices = buildList {
                        var startAngle = -90f
                        items.forEachIndexed { index, item ->
                            val rawSweep = (item.sharePercent / 100f) * 360f * animProgress.value
                            if (rawSweep > 1f) {
                                val gap = if (items.size > 1) 2.2f else 0.5f
                                val clamped = (rawSweep - gap).coerceAtLeast(1f).coerceAtMost(359.2f)
                                add(DonutSlice(index, startAngle, clamped, Color(item.colorHex)))
                            }
                            startAngle += rawSweep
                        }
                    }

                    // 3. Layered 3D cylinder extrusion walls (bottom to top)
                    val extrusionSteps = 10
                    for (step in extrusionSteps downTo 1) {
                        val t = step.toFloat() / extrusionSteps.toFloat()
                        val yOff = extrusionDepth * t
                        val shadeFactor = 0.28f + 0.38f * t
                        for (slice in slices) {
                            val path = buildEllipticalAnnularSectorPath(
                                cx = cx,
                                cy = topCenterY + yOff,
                                outerRx = outerRx,
                                outerRy = outerRy,
                                innerRx = innerRx,
                                innerRy = innerRy,
                                startAngleDeg = slice.start,
                                sweepAngleDeg = slice.sweep
                            )
                            drawPath(
                                path = path,
                                color = slice.color.darkenMetallic(shadeFactor)
                            )
                        }
                    }

                    // 4. Top illuminated brushed-steel ring faces + crisp bevel edges
                    for (slice in slices) {
                        val topPath = buildEllipticalAnnularSectorPath(
                            cx = cx,
                            cy = topCenterY,
                            outerRx = outerRx,
                            outerRy = outerRy,
                            innerRx = innerRx,
                            innerRy = innerRy,
                            startAngleDeg = slice.start,
                            sweepAngleDeg = slice.sweep
                        )
                        drawPath(
                            path = topPath,
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    slice.color.lightenMetallic(0.28f),
                                    slice.color,
                                    slice.color.darkenMetallic(0.18f)
                                ),
                                start = Offset(cx - outerRx, topCenterY - outerRy),
                                end = Offset(cx + outerRx, topCenterY + outerRy)
                            )
                        )
                        drawPath(
                            path = topPath,
                            color = if (slice.index == selectedIndex) Color.White.copy(alpha = 0.92f) else Color(0x40FFFFFF),
                            style = Stroke(width = if (slice.index == selectedIndex) 1.8.dp.toPx() else 0.85.dp.toPx())
                        )
                    }

                    // 5. Inner machined hub rim shadow & highlight for cylindrical depth perception
                    drawOval(
                        color = Color(0x66020408),
                        topLeft = Offset(cx - innerRx, topCenterY - innerRy + 2.dp.toPx()),
                        size = Size(innerRx * 2f, innerRy * 2f),
                        style = Stroke(width = 1.6.dp.toPx())
                    )
                    drawOval(
                        color = Color(0x4D030508),
                        topLeft = Offset(cx - innerRx, topCenterY - innerRy),
                        size = Size(innerRx * 2f, innerRy * 2f),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }

                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier
                        .widthIn(max = 68.dp)
                        .padding(bottom = 12.dp)
                ) {
                    EngravedLabel(
                        text = selectedItem?.categoryName?.uppercase()?.take(13) ?: "TOTAL",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted,
                        maxLines = 1
                    )
                    AnimatedEngravedCurrency(
                        amountCents = selectedItem?.amountCents ?: totalCents,
                        style = MaterialTheme.typography.labelMedium,
                        tone = FinancialTone.NEGATIVE,
                        justified = false,
                        textAlign = TextAlign.Center,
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
                legendEntries.forEachIndexed { index, (label, share, dotColor) ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(CircleShape)
                            .clickable {
                                if (items.size <= 5 || index < 4) {
                                    selectedIndex = index.coerceAtMost(items.lastIndex)
                                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                                }
                            }
                            .padding(vertical = 2.dp),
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
                        AnimatedEngravedValue(
                            text = "${share.toInt()}%",
                            style = MaterialTheme.typography.labelSmall,
                            tone = FinancialTone.NEUTRAL,
                            textAlign = TextAlign.End,
                            autoSize = true,
                            durationMillis = 740,
                            modifier = Modifier.width(38.dp)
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

    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()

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
            .then(viewportModifier)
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
                            hasEnteredViewport = hasEnteredViewport,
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
    hasEnteredViewport: Boolean,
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
    LaunchedEffect(item.categoryId, hasEnteredViewport) {
        if (hasEnteredViewport && !revealed) {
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
        animationSpec = tween(durationMillis = 720, easing = FastOutSlowInEasing),
        label = "expense_bar_share_${item.categoryId}"
    )

    DebossedWellBox(
        modifier = Modifier
            .fillMaxWidth()
            .defaultMinSize(minHeight = 56.dp)
            .testTag("expense_bar_${item.categoryId}"),
        cornerRadius = 12.dp,
        accent = SteelAccent.NONE,
        onClick = { onBarClick(item) },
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
                    modifier = Modifier.width(38.dp)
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

        // 3D Machined Brushed-Steel Horizontal Bar inside Recessed Milled Track (zero neon)
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(13.dp)
        ) {
            val trackCorner = CornerRadius(4.dp.toPx(), 4.dp.toPx())
            // Recessed milled channel well
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0xFF0E131C), Color(0xFF1A202C)),
                    startY = 0f,
                    endY = size.height
                ),
                size = size,
                cornerRadius = trackCorner
            )
            // Inner milled top shadow and bottom catch-light
            drawLine(
                color = Color(0x88000000),
                start = Offset(2.dp.toPx(), 0.7.dp.toPx()),
                end = Offset(size.width - 2.dp.toPx(), 0.7.dp.toPx()),
                strokeWidth = 1.dp.toPx()
            )
            drawLine(
                color = Color(0x1EFFFFFF),
                start = Offset(2.dp.toPx(), size.height - 0.5.dp.toPx()),
                end = Offset(size.width - 2.dp.toPx(), size.height - 0.5.dp.toPx()),
                strokeWidth = 0.75.dp.toPx()
            )
            // Subtle 25% / 50% / 75% reference ticks
            for (tick in 1..3) {
                val tx = size.width * (tick / 4f)
                drawLine(
                    color = Color(0x268894A8),
                    start = Offset(tx, 1.5.dp.toPx()),
                    end = Offset(tx, size.height - 1.5.dp.toPx()),
                    strokeWidth = 0.75.dp.toPx()
                )
            }

            val barW = (size.width * animatedFraction).coerceAtLeast(10.dp.toPx())
            val insetY = 1.2.dp.toPx()
            val barH = (size.height - insetY * 2f).coerceAtLeast(4f)
            val bevelH = (barH * 0.28f).coerceAtLeast(1.8.dp.toPx())
            val endCapW = (3.5.dp.toPx()).coerceAtMost(barW * 0.25f)
            val frontEndX = (barW - endCapW).coerceAtLeast(2f)

            // Grounded shadow beneath 3D horizontal ingot
            drawRoundRect(
                color = Color(0x55020408),
                topLeft = Offset(1.dp.toPx(), insetY + 1.4.dp.toPx()),
                size = Size(barW, barH),
                cornerRadius = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            )

            // Bottom shaded 3D bevel face
            val bottomBevelPath = Path().apply {
                moveTo(0f, insetY + barH - bevelH)
                lineTo(frontEndX, insetY + barH - bevelH)
                lineTo(barW, insetY + barH)
                lineTo(0f, insetY + barH)
                close()
            }
            drawPath(
                path = bottomBevelPath,
                color = barColor.darkenMetallic(0.55f)
            )

            // Main brushed-metal front face
            drawRect(
                brush = Brush.horizontalGradient(
                    colors = listOf(darkBarColor, barColor, brightBarColor),
                    startX = 0f,
                    endX = frontEndX.coerceAtLeast(1f)
                ),
                topLeft = Offset(0f, insetY + bevelH),
                size = Size(frontEndX, (barH - bevelH * 2f).coerceAtLeast(1f))
            )

            // Top illuminated 3D angled bevel face
            val topBevelPath = Path().apply {
                moveTo(0f, insetY)
                lineTo(barW, insetY)
                lineTo(frontEndX, insetY + bevelH)
                lineTo(0f, insetY + bevelH)
                close()
            }
            drawPath(
                path = topBevelPath,
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        barColor.lightenMetallic(0.18f),
                        barColor.lightenMetallic(0.40f)
                    ),
                    startX = 0f,
                    endX = barW
                )
            )

            // Right 3D beveled end-cap trapezoid
            val rightCapPath = Path().apply {
                moveTo(frontEndX, insetY + bevelH)
                lineTo(barW, insetY)
                lineTo(barW, insetY + barH)
                lineTo(frontEndX, insetY + barH - bevelH)
                close()
            }
            drawPath(
                path = rightCapPath,
                brush = Brush.verticalGradient(
                    colors = listOf(
                        barColor.darkenMetallic(0.28f),
                        barColor.darkenMetallic(0.58f)
                    ),
                    startY = insetY,
                    endY = insetY + barH
                )
            )

            // Crisp top metallic specular hairline
            drawLine(
                color = Color(0x52FFFFFF),
                start = Offset(0.5f, insetY + 0.4.dp.toPx()),
                end = Offset(barW - 0.5f, insetY + 0.4.dp.toPx()),
                strokeWidth = 0.8.dp.toPx()
            )

            // Discreet transition sheen on live update (strictly bounded endX >= startX)
            if (sweepProgress > 0.01f && sweepProgress < 0.99f) {
                val sweepWidth = (barW * 0.30f).coerceAtLeast(20.dp.toPx())
                val sweepCenterX = -sweepWidth * 0.5f + (barW + sweepWidth) * sweepProgress
                val startX = (sweepCenterX - sweepWidth / 2f).coerceIn(0f, barW)
                val endX = (sweepCenterX + sweepWidth / 2f).coerceIn(startX, barW)
                if (endX > startX + 2f) {
                    drawRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0x28FFFFFF),
                                Color.Transparent
                            ),
                            startX = startX,
                            endX = endX
                        ),
                        topLeft = Offset(startX, insetY),
                        size = Size(endX - startX, barH)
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
    var selectedIndex by remember(points) { mutableStateOf(points.lastIndex.coerceAtLeast(0)) }
    val haptic = LocalHapticFeedback.current
    val selectedPoint = points.getOrNull(selectedIndex)
    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val animProgress = remember(points) { Animatable(0f) }

    LaunchedEffect(points, hasEnteredViewport) {
        if (!hasEnteredViewport) {
            animProgress.snapTo(0f)
        } else {
            animProgress.snapTo(0f)
            animProgress.animateTo(1f, tween(durationMillis = 760, easing = FastOutSlowInEasing))
        }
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
        modifier = modifier
            .fillMaxWidth()
            .then(viewportModifier),
        cornerRadius = 8.dp,
        contentPadding = PaddingValues(horizontal = 11.dp, vertical = 10.dp)
    ) {
        selectedPoint?.let { point ->
            DebossedWellBox(
                modifier = Modifier.fillMaxWidth().testTag("monthly_evolution_selected_value"),
                cornerRadius = 9.dp,
                accent = SteelAccent.CYAN,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 7.dp)
            ) {
                Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                    EngravedLabel(text = point.monthLabel, style = MaterialTheme.typography.labelMedium, color = colors.textPrimary)
                    EngravedLabel(text = "Rec. ${CurrencyFormatter.formatCents(point.incomeCents)} • Desp. ${CurrencyFormatter.formatCents(point.expenseCents)}", style = MaterialTheme.typography.labelSmall, color = colors.textSecondary, autoSize = true)
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
        }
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
                .height(154.dp)
        ) {
            val chartBottom = size.height - 8.dp.toPx()
            val chartTop = 12.dp.toPx()
            val usableHeight = (chartBottom - chartTop).coerceAtLeast(10f)

            val groupWidth = size.width / points.size.coerceAtLeast(1)
            val barWidth = (groupWidth * 0.24f).coerceIn(6.5.dp.toPx(), 16.dp.toPx())
            val depthX = (barWidth * 0.36f).coerceIn(3.dp.toPx(), 6.dp.toPx())
            val depthY = depthX * 0.65f
            val pairGap = (depthX + 2.dp.toPx()).coerceAtMost(groupWidth * 0.18f)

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
                val centerX = idx * groupWidth + groupWidth / 2f - depthX * 0.35f
                val isLast = idx == selectedIndex

                if (isLast) {
                    drawRoundRect(
                        color = Color(0x10FFFFFF),
                        topLeft = Offset(idx * groupWidth + 2.dp.toPx(), chartTop),
                        size = Size((groupWidth - 4.dp.toPx()).coerceAtLeast(4f), usableHeight),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }

                // Income 3D column (left - Executive Emerald Green)
                val incH = ((pt.incomeCents.toFloat() / maxVal.toFloat()) * usableHeight * animProgress.value)
                    .coerceAtLeast(if (pt.incomeCents > 0L) 5.dp.toPx() else 0f)
                if (incH > 0f) {
                    val leftX = centerX - barWidth - pairGap * 0.5f
                    val topY = chartBottom - incH
                    draw3DMetallicColumn(
                        left = leftX,
                        top = topY,
                        width = barWidth,
                        height = incH,
                        baseColor = colors.incomeGreen,
                        depthX = depthX,
                        depthY = depthY,
                        isHighlighted = isLast
                    )
                }

                // Expense 3D column (right - Executive Crimson Red)
                val expH = ((pt.expenseCents.toFloat() / maxVal.toFloat()) * usableHeight * animProgress.value)
                    .coerceAtLeast(if (pt.expenseCents > 0L) 5.dp.toPx() else 0f)
                if (expH > 0f) {
                    val rightX = centerX + pairGap * 0.5f
                    val topY = chartBottom - expH
                    draw3DMetallicColumn(
                        left = rightX,
                        top = topY,
                        width = barWidth,
                        height = expH,
                        baseColor = colors.expenseRed,
                        depthX = depthX,
                        depthY = depthY,
                        isHighlighted = isLast
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth()
        ) {
            points.forEachIndexed { idx, pt ->
                EngravedLabel(
                    text = pt.monthLabel.substringBefore("/"),
                    style = MaterialTheme.typography.labelSmall,
                    color = if (idx == selectedIndex) colors.textPrimary else colors.textMuted,
                    textAlign = TextAlign.Center,
                    autoSize = true,
                    modifier = Modifier.weight(1f)
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        Row(
            modifier = Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            points.forEachIndexed { idx, point ->
                MetallicFilterChip(
                    label = point.monthLabel.substringBefore("/"),
                    selected = idx == selectedIndex,
                    accentColor = colors.telemetryCyan,
                    onClick = {
                        selectedIndex = idx
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    },
                    modifier = Modifier.testTag("monthly_evolution_month_${idx}")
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

    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val lineProgress = remember(points) { Animatable(0f) }

    LaunchedEffect(points, hasEnteredViewport) {
        if (!hasEnteredViewport) {
            lineProgress.snapTo(0f)
        } else {
            lineProgress.snapTo(0f)
            lineProgress.animateTo(1f, tween(durationMillis = 900, easing = FastOutSlowInEasing))
        }
    }

    val minVal = points.minOf { it.closingBalanceCents }
    val maxVal = points.maxOf { it.closingBalanceCents }
    val span = (maxVal - minVal).coerceAtLeast(100L)
    val lineColor = if (points.last().closingBalanceCents >= 0L) colors.incomeGreen else colors.expenseRed

    DebossedWellBox(
        modifier = modifier
            .fillMaxWidth()
            .then(viewportModifier),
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

            clipRect(right = size.width * lineProgress.value) {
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
                    AnimatedEngravedValue(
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
