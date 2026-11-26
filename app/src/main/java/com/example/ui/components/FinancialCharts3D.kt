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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import kotlinx.coroutines.delay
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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.example.domain.model.CashFlowPoint
import com.example.domain.model.CategoryBreakdownItem
import com.example.domain.model.CurrencyFormatter
import com.example.domain.model.MonthlyEvolutionPoint
import com.example.ui.theme.LocalVexFinColors
import com.example.ui.theme.NumericCompactStyle
import kotlin.math.max

/**
 * 3D-extruded Donut Chart for Expenses by Category, featuring metallic recess depth,
 * lower 3D cylinder extrusion shadow, specular highlight ring, and smooth sweep animation.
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
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(140.dp),
            contentAlignment = Alignment.Center
        ) {
            EngravedLabel(
                text = "Nenhuma despesa categorizada no período.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        return
    }

    val totalCents = items.sumOf { it.amountCents }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        Box(
            modifier = Modifier.size(144.dp),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.fillMaxSize()) {
                val strokeWidth = 22.dp.toPx()
                val inset = strokeWidth / 2f + 6.dp.toPx()
                val arcSize = Size(size.width - inset * 2, size.height - inset * 2)
                val extrusionOffset = 6.dp.toPx()

                // Recessed machined steel well
                drawCircle(
                    brush = Brush.radialGradient(
                        colors = listOf(Color(0xFF0E1116), Color(0xFF1F252E))
                    ),
                    radius = (arcSize.minDimension / 2f) - strokeWidth * 0.45f,
                    center = Offset(size.width / 2f, size.height / 2f)
                )

                // 3D Extruded lower rim shadow
                var startAngle = -90f
                for (item in items) {
                    val sweep = (item.sharePercent / 100f) * 360f * animProgress.value
                    val baseColor = Color(item.colorHex)
                    val darkExtrude = Color(
                        red = baseColor.red * 0.42f,
                        green = baseColor.green * 0.42f,
                        blue = baseColor.blue * 0.42f,
                        alpha = 0.95f
                    )
                    if (sweep > 1f) {
                        drawArc(
                            color = darkExtrude,
                            startAngle = startAngle,
                            sweepAngle = (sweep - 2.5f).coerceAtLeast(1f),
                            useCenter = false,
                            topLeft = Offset(inset, inset + extrusionOffset),
                            size = arcSize,
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                        )
                    }
                    startAngle += sweep
                }

                // Main upper 3D glossy segments
                startAngle = -90f
                for (item in items) {
                    val sweep = (item.sharePercent / 100f) * 360f * animProgress.value
                    val segColor = Color(item.colorHex)
                    if (sweep > 1f) {
                        drawArc(
                            color = segColor,
                            startAngle = startAngle,
                            sweepAngle = (sweep - 2.5f).coerceAtLeast(1f),
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = strokeWidth, cap = StrokeCap.Butt)
                        )
                        // Specular top bevel sheen
                        drawArc(
                            color = Color.White.copy(alpha = 0.24f),
                            startAngle = startAngle,
                            sweepAngle = (sweep - 2.5f).coerceAtLeast(1f),
                            useCenter = false,
                            topLeft = Offset(inset, inset),
                            size = arcSize,
                            style = Stroke(width = 3.dp.toPx(), cap = StrokeCap.Butt)
                        )
                    }
                    startAngle += sweep
                }
            }

            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                EngravedLabel(
                    text = "TOTAL",
                    style = MaterialTheme.typography.labelSmall
                )
                EngravedText(
                    text = CurrencyFormatter.formatCents(totalCents),
                    style = MaterialTheme.typography.labelMedium,
                    tone = FinancialTone.NEGATIVE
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
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            legendEntries.forEach { (label, share, dotColor) ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .drawBehind {
                                drawCircle(dotColor)
                            }
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    EngravedLabel(
                        text = label,
                        style = MaterialTheme.typography.bodySmall,
                        color = colors.textPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    EngravedText(
                        text = "${share.toInt()}%",
                        style = MaterialTheme.typography.labelSmall,
                        tone = FinancialTone.NEUTRAL,
                        textAlign = TextAlign.End,
                        modifier = Modifier.width(36.dp)
                    )
                }
            }
        }
    }
}

/**
 * Interactive 3D Metallic Horizontal Bar Chart of Expense Classes ("Classes de Despesas").
 *
 * Features a subtle, fluid animated transition whenever spending data updates globally:
 * - Smooth spring-eased bar width morphing per category (no abrupt snap-to-zero reset)
 * - Smooth rolling currency totals and animated share percentages
 * - Subtle neutral specular sheen sweep across bars on data update
 * - Smooth container height and empty-to-populated state transitions
 *
 * Tapping any bar triggers [onBarClick] to open the detailed expense breakdown dialog.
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

    // Signature tracking global spending changes (period, categories, or amounts)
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
            // Subtle specular sheen sweep signaling a live monthly spending update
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
                        style = MaterialTheme.typography.bodyMedium
                    )
                }
            }
        } else {
            val maxAmountCents = (animatedItems.maxOfOrNull { it.amountCents } ?: 1L).coerceAtLeast(1L)

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(10.dp)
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
                    color = colors.textMuted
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
        red = barColor.red * 0.45f,
        green = barColor.green * 0.45f,
        blue = barColor.blue * 0.45f,
        alpha = 1f
    )
    val brightBarColor = Color(
        red = (barColor.red + 0.28f).coerceAtMost(1f),
        green = (barColor.green + 0.28f).coerceAtMost(1f),
        blue = (barColor.blue + 0.28f).coerceAtMost(1f),
        alpha = 1f
    )

    // Smooth initial staggered reveal, then continuous morphing on data updates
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
            .clip(RoundedCornerShape(13.dp))
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = colors.steelHighlight),
                onClick = { onBarClick(item) }
            )
            .testTag("expense_bar_${item.categoryId}"),
        cornerRadius = 13.dp,
        accent = SteelAccent.NONE,
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp)
    ) {
        // Header Row: Color indicator + Category Name + Count | Animated Value + Share % + Chevron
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
                        .size(10.dp)
                        .clip(CircleShape)
                        .drawBehind {
                            drawCircle(barColor.copy(alpha = 0.35f), radius = size.minDimension * 0.85f)
                            drawCircle(barColor)
                        }
                )
                Spacer(modifier = Modifier.width(8.dp))
                EngravedText(
                    text = item.categoryName,
                    style = MaterialTheme.typography.labelMedium,
                    tone = FinancialTone.NEUTRAL
                )
                if (item.transactionCount > 0) {
                    Spacer(modifier = Modifier.width(6.dp))
                    EngravedLabel(
                        text = "(${item.transactionCount})",
                        style = MaterialTheme.typography.labelSmall,
                        color = colors.textMuted
                    )
                }
            }

            Row(verticalAlignment = Alignment.CenterVertically) {
                AnimatedEngravedCurrency(
                    amountCents = item.amountCents,
                    style = NumericCompactStyle,
                    tone = valueTone,
                    glowEnabled = true,
                    justified = false,
                    textAlign = TextAlign.End
                )
                Spacer(modifier = Modifier.width(6.dp))
                EngravedLabel(
                    text = "${animatedShare.toInt()}%",
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.textSecondary,
                    textAlign = TextAlign.End,
                    modifier = Modifier.width(34.dp)
                )
                Spacer(modifier = Modifier.width(2.dp))
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "Ver detalhes de ${item.categoryName}",
                    tint = colors.steelHighlight,
                    modifier = Modifier.size(16.dp)
                )
            }
        }

        Spacer(modifier = Modifier.height(8.dp))

        // 3D Recessed Horizontal Bar Track + Smoothly Morphing Metallic Bar Fill + Subtle Update Sweep
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(14.dp)
        ) {
            val corner = CornerRadius(7.dp.toPx(), 7.dp.toPx())
            // Deep dark recessed channel track
            drawRoundRect(
                color = Color(0xCC030406),
                size = size,
                cornerRadius = corner
            )
            drawRoundRect(
                color = Color(0x33DCE6F5),
                size = size,
                cornerRadius = corner,
                style = Stroke(width = 0.8.dp.toPx())
            )

            val barW = (size.width * animatedFraction).coerceAtLeast(12.dp.toPx())
            // 3D cast drop shadow underneath bar
            drawRoundRect(
                color = Color(0xB8000000),
                topLeft = Offset(0f, 2.dp.toPx()),
                size = Size(barW, size.height - 1.dp.toPx()),
                cornerRadius = corner
            )
            // Main 3D shaded bar body (top specular -> vivid core -> deep bottom extrusion)
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(brightBarColor, barColor, darkBarColor)
                ),
                topLeft = Offset.Zero,
                size = Size(barW, size.height),
                cornerRadius = corner
            )
            // Subtle metallic horizontal sheen highlight along upper bevel of bar
            drawLine(
                brush = Brush.horizontalGradient(
                    colors = listOf(
                        Color(0x66FFFFFF),
                        Color(0x99FFFFFF),
                        Color(0x22FFFFFF)
                    ),
                    startX = 0f,
                    endX = barW
                ),
                start = Offset(6.dp.toPx(), 2.2.dp.toPx()),
                end = Offset((barW - 6.dp.toPx()).coerceAtLeast(8.dp.toPx()), 2.2.dp.toPx()),
                strokeWidth = 1.6.dp.toPx(),
                cap = StrokeCap.Round
            )

            // Subtle specular shimmer sweep triggered when monthly spending data updates
            if (sweepProgress > 0.01f && sweepProgress < 0.99f) {
                val sweepWidth = (barW * 0.36f).coerceAtLeast(24.dp.toPx())
                val sweepCenterX = -sweepWidth * 0.5f + (barW + sweepWidth) * sweepProgress
                val startX = (sweepCenterX - sweepWidth / 2f).coerceIn(0f, barW)
                val endX = (sweepCenterX + sweepWidth / 2f).coerceIn(startX, barW)
                if (endX > startX + 2f) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0x52FFFFFF),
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
 * 3D-perspective grouped vertical column chart comparing monthly Receitas (emerald)
 * vs Despesas (crimson) with beveled side faces and subtle metallic horizontal rails.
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
        Box(
            modifier = modifier
                .fillMaxWidth()
                .height(145.dp),
            contentAlignment = Alignment.Center
        ) {
            EngravedLabel(
                text = "Registre lançamentos para visualizar a evolução mensal.",
                style = MaterialTheme.typography.bodyMedium
            )
        }
        return
    }

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(152.dp)
        ) {
            val chartBottom = size.height - 8.dp.toPx()
            val chartTop = 12.dp.toPx()
            val usableHeight = (chartBottom - chartTop).coerceAtLeast(10f)

            // Engraved horizontal metallic reference rails
            for (i in 0..3) {
                val y = chartTop + (usableHeight / 3f) * i
                drawLine(
                    color = Color(0x33A9B4C4),
                    start = Offset(0f, y),
                    end = Offset(size.width, y),
                    strokeWidth = 1.dp.toPx()
                )
            }

            val groupWidth = size.width / points.size.coerceAtLeast(1)
            val barWidth = (groupWidth * 0.28f).coerceIn(8.dp.toPx(), 20.dp.toPx())
            val depthDx = 4.dp.toPx()
            val depthDy = 3.dp.toPx()

            points.forEachIndexed { idx, pt ->
                val centerX = idx * groupWidth + groupWidth / 2f

                // Income 3D bar (left)
                val incH = ((pt.incomeCents.toFloat() / maxVal.toFloat()) * usableHeight * animProgress.value)
                    .coerceAtLeast(if (pt.incomeCents > 0L) 6.dp.toPx() else 0f)
                if (incH > 0f) {
                    val leftX = centerX - barWidth - 3.dp.toPx()
                    val topY = chartBottom - incH
                    // Side 3D prism face
                    val sidePath = Path().apply {
                        moveTo(leftX + barWidth, topY)
                        lineTo(leftX + barWidth + depthDx, topY - depthDy)
                        lineTo(leftX + barWidth + depthDx, chartBottom - depthDy)
                        lineTo(leftX + barWidth, chartBottom)
                        close()
                    }
                    drawPath(sidePath, color = Color(0xFF0A6E3C))
                    // Front glowing bar
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(colors.incomeGreenBright, colors.incomeGreen, Color(0xFF0B5C33)),
                            startY = topY,
                            endY = chartBottom
                        ),
                        topLeft = Offset(leftX, topY),
                        size = Size(barWidth, incH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }

                // Expense 3D bar (right)
                val expH = ((pt.expenseCents.toFloat() / maxVal.toFloat()) * usableHeight * animProgress.value)
                    .coerceAtLeast(if (pt.expenseCents > 0L) 6.dp.toPx() else 0f)
                if (expH > 0f) {
                    val rightX = centerX + 3.dp.toPx()
                    val topY = chartBottom - expH
                    val sidePath = Path().apply {
                        moveTo(rightX + barWidth, topY)
                        lineTo(rightX + barWidth + depthDx, topY - depthDy)
                        lineTo(rightX + barWidth + depthDx, chartBottom - depthDy)
                        lineTo(rightX + barWidth, chartBottom)
                        close()
                    }
                    drawPath(sidePath, color = Color(0xFF7D1924))
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(colors.expenseRedBright, colors.expenseRed, Color(0xFF7A1722)),
                            startY = topY,
                            endY = chartBottom
                        ),
                        topLeft = Offset(rightX, topY),
                        size = Size(barWidth, expH),
                        cornerRadius = CornerRadius(4.dp.toPx(), 4.dp.toPx())
                    )
                }
            }
        }

        Spacer(modifier = Modifier.height(4.dp))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceAround
        ) {
            points.forEach { pt ->
                EngravedLabel(
                    text = pt.monthLabel.substringBefore("/"),
                    style = MaterialTheme.typography.labelSmall
                )
            }
        }
    }
}

/**
 * 3D glowing cash-flow trajectory area chart separating effective balance from future projections.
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

    Column(modifier = modifier.fillMaxWidth()) {
        Canvas(
            modifier = Modifier
                .fillMaxWidth()
                .height(110.dp)
        ) {
            val padX = 18.dp.toPx()
            val padTop = 14.dp.toPx()
            val padBottom = 14.dp.toPx()
            val usableW = (size.width - padX * 2).coerceAtLeast(10f)
            val usableH = (size.height - padTop - padBottom).coerceAtLeast(10f)

            val coords = points.mapIndexed { idx, pt ->
                val x = padX + (usableW * idx / (points.size - 1).coerceAtLeast(1))
                val norm = (pt.closingBalanceCents - minVal).toFloat() / span.toFloat()
                val y = padTop + usableH * (1f - norm)
                Offset(x, y)
            }

            // Fill translucent glowing area beneath trajectory
            val areaPath = Path().apply {
                moveTo(coords.first().x, size.height - padBottom)
                coords.forEach { lineTo(it.x, it.y) }
                lineTo(coords.last().x, size.height - padBottom)
                close()
            }
            val lineColor = if (points.last().closingBalanceCents >= 0L) colors.incomeGreen else colors.expenseRed
            drawPath(
                path = areaPath,
                brush = Brush.verticalGradient(
                    colors = listOf(lineColor.copy(alpha = 0.28f), Color.Transparent)
                )
            )

            // Shadow stroke underneath for 3D hover depth
            val strokePath = Path().apply {
                moveTo(coords.first().x, coords.first().y)
                for (i in 1 until coords.size) lineTo(coords[i].x, coords[i].y)
            }
            drawPath(
                path = strokePath,
                color = Color(0xAA000000),
                style = Stroke(width = 5.dp.toPx(), cap = StrokeCap.Round)
            )
            drawPath(
                path = strokePath,
                color = lineColor,
                style = Stroke(width = 2.6.dp.toPx(), cap = StrokeCap.Round)
            )

            // Metallic node pins
            coords.forEachIndexed { idx, pt ->
                val pinColor = if (points[idx].isProjected) colors.telemetryCyan else lineColor
                drawCircle(color = Color(0xFF0A0C10), radius = 6.dp.toPx(), center = pt)
                drawCircle(color = pinColor, radius = 4.dp.toPx(), center = pt)
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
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
                        modifier = Modifier.fillMaxWidth()
                    )
                    EngravedText(
                        text = CurrencyFormatter.formatCents(pt.closingBalanceCents),
                        style = NumericCompactStyle.copy(fontSize = MaterialTheme.typography.labelSmall.fontSize),
                        tone = if (pt.closingBalanceCents >= 0L) FinancialTone.POSITIVE else FinancialTone.NEGATIVE,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }
    }
}
