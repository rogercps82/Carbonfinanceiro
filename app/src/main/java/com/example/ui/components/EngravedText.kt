package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.example.domain.model.CurrencyFormatter
import com.example.ui.theme.LocalVexFinColors
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.math.roundToLong

enum class FinancialTone {
    NEUTRAL,
    POSITIVE,
    NEGATIVE,
    WARNING,
    TELEMETRY
}

enum class TrendArrowDirection {
    UP,
    DOWN,
    FLAT
}

/**
 * Crisp metallic trend arrow indicator that glides smoothly along its trajectory upon entering
 * the user's viewport. Zero neon or decorative halos.
 */
@Composable
fun AnimatedTrendArrow(
    direction: TrendArrowDirection,
    tone: FinancialTone,
    modifier: Modifier = Modifier,
    iconSize: Dp = 15.dp
) {
    val colors = LocalVexFinColors.current
    val density = LocalDensity.current
    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()

    val slideProgress by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 1f else 0f,
        animationSpec = tween(durationMillis = 540, easing = FastOutSlowInEasing),
        label = "trend_arrow_slide"
    )
    val revealAlpha by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 1f else 0.25f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "trend_arrow_alpha"
    )

    val tint = when (tone) {
        FinancialTone.POSITIVE -> colors.incomeGreen
        FinancialTone.NEGATIVE -> colors.expenseRedBright
        FinancialTone.WARNING -> colors.warningAmber
        FinancialTone.TELEMETRY -> colors.telemetryCyan
        FinancialTone.NEUTRAL -> colors.steelHighlight
    }

    val icon = when (direction) {
        TrendArrowDirection.UP -> Icons.AutoMirrored.Filled.TrendingUp
        TrendArrowDirection.DOWN -> Icons.AutoMirrored.Filled.TrendingDown
        TrendArrowDirection.FLAT -> Icons.AutoMirrored.Filled.TrendingFlat
    }
    val desc = when (direction) {
        TrendArrowDirection.UP -> "Tendência de alta"
        TrendArrowDirection.DOWN -> "Tendência de queda"
        TrendArrowDirection.FLAT -> "Tendência estável"
    }

    Icon(
        imageVector = icon,
        contentDescription = desc,
        tint = tint,
        modifier = modifier
            .then(viewportModifier)
            .size(iconSize)
            .graphicsLayer {
                alpha = revealAlpha
                val rem = 1f - slideProgress
                val maxDisp = with(density) { 5.dp.toPx() }
                when (direction) {
                    TrendArrowDirection.UP -> translationY = maxDisp * rem
                    TrendArrowDirection.DOWN -> translationY = -maxDisp * rem
                    TrendArrowDirection.FLAT -> translationX = -with(density) { 4.dp.toPx() } * rem
                }
                val sc = 0.86f + 0.14f * slideProgress
                scaleX = sc
                scaleY = sc
            }
    )
}

/**
 * Ensures the Brazilian currency symbol ("R$") is ALWAYS bonded to its numeric amount with a
 * non-breaking space (`\u00A0`) so no layout can ever split "R$" from the digits.
 */
internal fun bindCurrencySymbol(raw: String): String {
    if (!raw.contains("R$")) return raw
    return raw.replace("R$ ", "R$\u00A0")
}

/**
 * Tracks whether a composable has physically entered the visible screen/window viewport
 * ("campo de visão") so values and gauges only animate once the user actually sees them.
 */
@Composable
internal fun rememberViewportEntry(): Pair<Boolean, Modifier> {
    val view = LocalView.current
    var entered by remember { mutableStateOf(false) }
    val trackerModifier = Modifier.onGloballyPositioned { coords ->
        if (!entered && coords.isAttached) {
            val bounds = coords.boundsInWindow()
            val vw = view.width.toFloat()
            val vh = view.height.toFloat()
            if (vw > 0f && vh > 0f) {
                val overlaps = bounds.width > 0f &&
                    bounds.height > 0f &&
                    bounds.bottom > 0f &&
                    bounds.top < vh &&
                    bounds.right > 0f &&
                    bounds.left < vw
                if (overlaps) {
                    entered = true
                }
            }
        }
    }
    return entered to trackerModifier
}

/**
 * Exact `Long` cent counter that stays at `0L` until entering the viewport, then counts smoothly
 * to [amountCents] (preserving single-cent accuracy even on large balances) and smoothly transitions
 * from its current value whenever [amountCents] changes afterwards.
 */
@Composable
internal fun rememberViewportAnimatedCents(
    amountCents: Long,
    hasEnteredViewport: Boolean,
    entryDurationMillis: Int = 780,
    updateDurationMillis: Int = 680
): Long {
    var hasCompletedFirstEntry by remember { mutableStateOf(false) }
    var fromCents by remember { mutableLongStateOf(0L) }
    var toCents by remember { mutableLongStateOf(amountCents) }
    var currentDisplayedCents by remember { mutableLongStateOf(0L) }
    val progress = remember { Animatable(0f) }

    LaunchedEffect(hasEnteredViewport, amountCents) {
        if (!hasEnteredViewport) {
            currentDisplayedCents = 0L
            fromCents = 0L
            toCents = amountCents
            progress.snapTo(0f)
        } else {
            val duration = if (!hasCompletedFirstEntry) entryDurationMillis else updateDurationMillis
            fromCents = currentDisplayedCents
            toCents = amountCents
            if (fromCents != toCents) {
                progress.snapTo(0f)
                progress.animateTo(
                    targetValue = 1f,
                    animationSpec = tween(durationMillis = duration, easing = FastOutSlowInEasing)
                )
            } else {
                progress.snapTo(1f)
            }
            hasCompletedFirstEntry = true
        }
    }

    val p = progress.value
    val resolved = when {
        !hasEnteredViewport -> 0L
        p >= 0.999f -> toCents
        else -> (fromCents + ((toCents - fromCents).toDouble() * p)).roundToLong()
    }
    currentDisplayedCents = resolved
    return resolved
}

private val PtBrAnimLocale: Locale = Locale.forLanguageTag("pt-BR")
private val CurrencyTokenRegex = Regex("""([+-]?)\s*R\$\u00A0?\s*(\d{1,3}(?:\.\d{3})*|\d+),(\d{2})""")
private val PercentTokenRegex = Regex("""(?<!\d)([+-]?\d+(?:[.,]\d+)?)%""")
private val PureIntegerRegex = Regex("""^\d{1,7}$""")
private val RevisionTokenRegex = Regex("""\bRev\.\s*#(\d+)\b""")
private val TotalSuffixRegex = Regex("""^(\d{1,7})\s+total$""")
private val KmTokenRegex = Regex("""^(\d+(?:[.,]\d+)?)\s*km$""")

/**
 * Smoothly interpolates numeric/monetary tokens (R$ currency, percentages, and explicit counters)
 * inside formatted executive strings while leaving dates, times, IDs, and labels intact.
 */
internal fun interpolateFormattedMetric(raw: String, progress: Float): String {
    val p = progress.coerceIn(0f, 1f)
    if (p >= 0.999f) return bindCurrencySymbol(raw)

    var result = raw
    var replacedAny = false

    // 1. Monetary R$ amounts (exact Long cent interpolation)
    if (result.contains("R$")) {
        result = CurrencyTokenRegex.replace(result) { match ->
            replacedAny = true
            val signStr = match.groupValues[1]
            val intPart = match.groupValues[2].replace(".", "")
            val decPart = match.groupValues[3]
            val absCents = (intPart.toLongOrNull() ?: 0L) * 100L + (decPart.toLongOrNull() ?: 0L)
            val signedCents = if (signStr == "-") -absCents else absCents
            val currentCents = (signedCents.toDouble() * p).roundToLong()
            val formatted = CurrencyFormatter.formatCents(
                cents = currentCents,
                showPositiveSign = signStr == "+"
            )
            bindCurrencySymbol(formatted)
        }
    }

    // 2. Percentages (e.g. "+12.5%", "62%", "-3,2%")
    if (result.contains("%")) {
        result = PercentTokenRegex.replace(result) { match ->
            val rawNum = match.groupValues[1]
            val parsed = rawNum.replace(',', '.').toDoubleOrNull()
            if (parsed != null) {
                replacedAny = true
                val hasPlus = rawNum.startsWith("+")
                val sepChar = if (rawNum.contains(',')) ',' else '.'
                val decimalDigits = rawNum.substringAfter('.', "")
                    .ifEmpty { rawNum.substringAfter(',', "") }
                    .length
                    .coerceIn(0, 2)
                val current = parsed * p
                val pattern = if (hasPlus) "%+.${decimalDigits}f" else "%.${decimalDigits}f"
                val formattedNum = String.format(Locale.US, pattern, current).let {
                    if (sepChar == ',') it.replace('.', ',') else it
                }
                "$formattedNum%"
            } else {
                match.value
            }
        }
    }

    // 3. Explicit standalone integer counters (avoid touching dates/times/IDs)
    if (!replacedAny) {
        val trimmed = result.trim()
        when {
            PureIntegerRegex.matches(trimmed) -> {
                val target = trimmed.toIntOrNull() ?: 0
                result = (target * p).roundToInt().toString()
            }
            RevisionTokenRegex.containsMatchIn(result) -> {
                result = RevisionTokenRegex.replace(result) { match ->
                    val target = match.groupValues[1].toIntOrNull() ?: 0
                    "Rev. #${(target * p).roundToInt()}"
                }
            }
            TotalSuffixRegex.matches(trimmed) -> {
                result = TotalSuffixRegex.replace(trimmed) { match ->
                    val target = match.groupValues[1].toIntOrNull() ?: 0
                    "${(target * p).roundToInt()} total"
                }
            }
            KmTokenRegex.matches(trimmed) -> {
                result = KmTokenRegex.replace(trimmed) { match ->
                    val rawNum = match.groupValues[1]
                    val parsed = rawNum.replace(',', '.').toDoubleOrNull()
                    if (parsed != null) {
                        val sepChar = if (rawNum.contains(',')) ',' else '.'
                        val decDigits = rawNum.substringAfter('.', "")
                            .ifEmpty { rawNum.substringAfter(',', "") }
                            .length
                            .coerceIn(0, 2)
                        val formattedNum = String.format(Locale.US, "%.${decDigits}f", parsed * p).let {
                            if (sepChar == ',') it.replace('.', ',') else it
                        }
                        "$formattedNum km"
                    } else {
                        match.value
                    }
                }
            }
        }
    }

    return bindCurrencySymbol(result)
}

/**
 * Crisp, razor-sharp Executive typography renderer with high contrast and ZERO decorative neon glow
 * or fuzzy multi-layer halos.
 */
@Composable
/**
 * Shared text entry point. Financial values and safe standalone counters automatically receive
 * viewport-triggered count-up motion, including screens that use EngravedText directly.
 * Labels, dates, identifiers and ordinary prose remain static.
 */
@Composable
fun EngravedText(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone = FinancialTone.NEUTRAL,
    glowEnabled: Boolean = false,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    textAlign: TextAlign? = null,
    autoSize: Boolean = false,
    minAutoSizeSp: TextUnit = 10.sp
) {
    if (shouldAnimateFormattedMetric(text)) {
        AnimatedEngravedValue(
            text = text,
            modifier = modifier,
            style = style,
            tone = tone,
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            autoSize = autoSize,
            minAutoSizeSp = minAutoSizeSp
        )
    } else {
        EngravedTextStatic(
            text = text,
            modifier = modifier,
            style = style,
            tone = tone,
            glowEnabled = glowEnabled,
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            autoSize = autoSize,
            minAutoSizeSp = minAutoSizeSp
        )
    }
}

private fun shouldAnimateFormattedMetric(raw: String): Boolean {
    val value = raw.trim()
    return raw.contains("R$") ||
        PercentTokenRegex.containsMatchIn(raw) ||
        PureIntegerRegex.matches(value) ||
        RevisionTokenRegex.containsMatchIn(raw) ||
        TotalSuffixRegex.matches(value) ||
        KmTokenRegex.matches(value)
}

private fun EngravedTextStatic(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone = FinancialTone.NEUTRAL,
    @Suppress("UNUSED_PARAMETER") glowEnabled: Boolean = false,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    textAlign: TextAlign? = null,
    autoSize: Boolean = false,
    minAutoSizeSp: TextUnit = 10.sp
) {
    val colors = LocalVexFinColors.current
    val safeText = remember(text) { bindCurrencySymbol(text) }

    val mainColor = when (tone) {
        FinancialTone.NEUTRAL -> colors.textPrimary
        FinancialTone.POSITIVE -> colors.incomeGreen
        FinancialTone.NEGATIVE -> colors.expenseRed
        FinancialTone.WARNING -> colors.warningAmber
        FinancialTone.TELEMETRY -> colors.telemetryCyan
    }

    val baseFontSize = if (style.fontSize.isSpecified) style.fontSize else 14.sp
    var scaledFontSize by remember(safeText, baseFontSize, autoSize) {
        mutableStateOf(baseFontSize)
    }
    val effectiveStyle = if (autoSize && scaledFontSize != baseFontSize) {
        val ratio = (scaledFontSize.value / baseFontSize.value).coerceIn(0.72f, 1f)
        style.copy(
            fontSize = scaledFontSize,
            lineHeight = if (style.lineHeight.isSpecified) style.lineHeight * ratio else style.lineHeight
        )
    } else {
        style
    }

    Text(
        text = safeText,
        modifier = modifier,
        style = effectiveStyle.copy(color = mainColor),
        maxLines = maxLines,
        softWrap = maxLines > 1,
        overflow = overflow,
        textAlign = textAlign,
        onTextLayout = { result ->
            if (autoSize && maxLines == 1 && result.didOverflowWidth) {
                val nextSp = scaledFontSize.value * 0.92f
                if (nextSp >= minAutoSizeSp.value) {
                    scaledFontSize = nextSp.sp
                } else if (scaledFontSize.value > minAutoSizeSp.value) {
                    scaledFontSize = minAutoSizeSp
                }
            }
        }
    )
}

/**
 * Animated executive value display that detects viewport entry ("campo de visão") and smoothly
 * animates currency amounts, percentages, and counters from 0 to target while gliding into place.
 */
@Composable
fun AnimatedEngravedValue(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone = FinancialTone.NEUTRAL,
    maxLines: Int = 1,
    overflow: TextOverflow = TextOverflow.Ellipsis,
    textAlign: TextAlign? = null,
    autoSize: Boolean = false,
    minAutoSizeSp: TextUnit = 10.sp,
    durationMillis: Int = 740
) {
    val density = LocalDensity.current
    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val valueProgress = remember { Animatable(0f) }

    LaunchedEffect(hasEnteredViewport, text) {
        if (!hasEnteredViewport) {
            valueProgress.snapTo(0f)
        } else {
            valueProgress.snapTo(0f)
            valueProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = durationMillis, easing = FastOutSlowInEasing)
            )
        }
    }

    val revealAlpha by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 1f else 0.25f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "value_reveal_alpha"
    )
    val slideYPx by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 0f else with(density) { 5.dp.toPx() },
        animationSpec = tween(durationMillis = 440, easing = FastOutSlowInEasing),
        label = "value_reveal_slide"
    )

    val displayText = if (!hasEnteredViewport) {
        interpolateFormattedMetric(text, 0f)
    } else {
        interpolateFormattedMetric(text, valueProgress.value)
    }

    EngravedTextStatic(
        text = displayText,
        modifier = modifier
            .then(viewportModifier)
            .graphicsLayer {
                alpha = revealAlpha
                translationY = slideYPx
            },
        style = style,
        tone = tone,
        maxLines = maxLines,
        overflow = overflow,
        textAlign = textAlign,
        autoSize = autoSize,
        minAutoSizeSp = minAutoSizeSp
    )
}

/**
 * Right-aligned executive currency display where "R$" ALWAYS stays directly attached to the digits
 * (`R$\u00A01.250,00`) on a single crisp line with tabular figures.
 *
 * Animates smoothly from `0` to [amountCents] upon entering the user's field of view when
 * [animateOnViewportEntry] is true.
 */
@Composable
fun JustifiedEngravedCurrency(
    amountCents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone? = null,
    showPositiveSign: Boolean = false,
    @Suppress("UNUSED_PARAMETER") glowEnabled: Boolean = false,
    textAlign: TextAlign = TextAlign.End,
    minAutoSizeSp: TextUnit = 10.5.sp,
    animateOnViewportEntry: Boolean = true
) {
    val resolvedTone = tone ?: when {
        amountCents > 0L -> FinancialTone.POSITIVE
        amountCents < 0L -> FinancialTone.NEGATIVE
        else -> FinancialTone.NEUTRAL
    }

    if (animateOnViewportEntry) {
        val density = LocalDensity.current
        val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
        val animatedCents = rememberViewportAnimatedCents(
            amountCents = amountCents,
            hasEnteredViewport = hasEnteredViewport,
            entryDurationMillis = 760,
            updateDurationMillis = 680
        )
        val revealAlpha by animateFloatAsState(
            targetValue = if (hasEnteredViewport) 1f else 0.25f,
            animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
            label = "justified_currency_alpha"
        )
        val slideYPx by animateFloatAsState(
            targetValue = if (hasEnteredViewport) 0f else with(density) { 4.dp.toPx() },
            animationSpec = tween(durationMillis = 440, easing = FastOutSlowInEasing),
            label = "justified_currency_slide"
        )
        val formatted = remember(animatedCents, showPositiveSign) {
            bindCurrencySymbol(
                CurrencyFormatter.formatCents(
                    cents = animatedCents,
                    showPositiveSign = showPositiveSign
                )
            )
        }
        EngravedTextStatic(
            text = formatted,
            modifier = modifier
                .fillMaxWidth()
                .then(viewportModifier)
                .graphicsLayer {
                    alpha = revealAlpha
                    translationY = slideYPx
                },
            style = style,
            tone = resolvedTone,
            maxLines = 1,
            textAlign = textAlign,
            autoSize = true,
            minAutoSizeSp = minAutoSizeSp
        )
    } else {
        val formatted = remember(amountCents, showPositiveSign) {
            bindCurrencySymbol(
                CurrencyFormatter.formatCents(
                    cents = amountCents,
                    showPositiveSign = showPositiveSign
                )
            )
        }

        EngravedTextStatic(
            text = formatted,
            modifier = modifier.fillMaxWidth(),
            style = style,
            tone = resolvedTone,
            maxLines = 1,
            textAlign = textAlign,
            autoSize = true,
            minAutoSizeSp = minAutoSizeSp
        )
    }
}

/**
 * Executive currency indicator with smooth numeric transitions when entering the viewport AND when
 * financial totals update. Keeps "R$" permanently attached to its value in single-line tabular format.
 */
@Composable
fun AnimatedEngravedCurrency(
    amountCents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone? = null,
    showPositiveSign: Boolean = false,
    @Suppress("UNUSED_PARAMETER") glowEnabled: Boolean = false,
    justified: Boolean = true,
    textAlign: TextAlign = TextAlign.End,
    minAutoSizeSp: TextUnit = 10.5.sp
) {
    val density = LocalDensity.current
    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val animatedCents = rememberViewportAnimatedCents(
        amountCents = amountCents,
        hasEnteredViewport = hasEnteredViewport,
        entryDurationMillis = 780,
        updateDurationMillis = 680
    )
    val revealAlpha by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 1f else 0.25f,
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "currency_reveal_alpha"
    )
    val slideYPx by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 0f else with(density) { 5.dp.toPx() },
        animationSpec = tween(durationMillis = 440, easing = FastOutSlowInEasing),
        label = "currency_reveal_slide"
    )

    val resolvedTone = tone ?: when {
        amountCents > 0L -> FinancialTone.POSITIVE
        amountCents < 0L -> FinancialTone.NEGATIVE
        else -> FinancialTone.NEUTRAL
    }

    val motionModifier = modifier
        .then(viewportModifier)
        .graphicsLayer {
            alpha = revealAlpha
            translationY = slideYPx
        }

    if (justified) {
        JustifiedEngravedCurrency(
            amountCents = animatedCents,
            modifier = motionModifier,
            style = style,
            tone = resolvedTone,
            showPositiveSign = showPositiveSign,
            textAlign = textAlign,
            minAutoSizeSp = minAutoSizeSp,
            animateOnViewportEntry = false
        )
    } else {
        EngravedTextStatic(
            text = bindCurrencySymbol(
                CurrencyFormatter.formatCents(
                    cents = animatedCents,
                    showPositiveSign = showPositiveSign
                )
            ),
            modifier = motionModifier,
            style = style,
            tone = resolvedTone,
            maxLines = 1,
            textAlign = textAlign,
            autoSize = true,
            minAutoSizeSp = minAutoSizeSp
        )
    }
}

/**
 * Edge-to-edge aligned label + value row (label flush-left, value flush-right).
 * Keeps currency symbols attached (`R$\u00A0`) and animates values cleanly upon entering viewport.
 */
@Composable
fun JustifiedKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    labelStyle: TextStyle = MaterialTheme.typography.labelSmall,
    valueStyle: TextStyle = MaterialTheme.typography.labelSmall,
    labelColor: Color = LocalVexFinColors.current.textSecondary,
    valueTone: FinancialTone = FinancialTone.NEUTRAL,
    @Suppress("UNUSED_PARAMETER") glowValue: Boolean = false,
    animateOnViewportEntry: Boolean = true,
    leadingValueContent: (@Composable () -> Unit)? = null
) {
    if (!animateOnViewportEntry) {
        Row(
            modifier = modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            EngravedLabel(
                text = label,
                style = labelStyle,
                color = labelColor,
                maxLines = 1,
                autoSize = true,
                minAutoSizeSp = 9.5.sp,
                modifier = Modifier.weight(1f, fill = false)
            )
            Spacer(modifier = Modifier.width(8.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (leadingValueContent != null) {
                    leadingValueContent()
                    Spacer(modifier = Modifier.width(4.dp))
                }
                EngravedTextStatic(
                    text = value,
                    style = valueStyle,
                    tone = valueTone,
                    maxLines = 1,
                    textAlign = TextAlign.End,
                    autoSize = true,
                    minAutoSizeSp = 9.5.sp
                )
            }
        }
        return
    }

    val density = LocalDensity.current
    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val valueProgress = remember { Animatable(0f) }

    LaunchedEffect(hasEnteredViewport, value) {
        if (!hasEnteredViewport) {
            valueProgress.snapTo(0f)
        } else {
            valueProgress.snapTo(0f)
            valueProgress.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 740, easing = FastOutSlowInEasing)
            )
        }
    }

    val revealAlpha by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 1f else 0.25f,
        animationSpec = tween(durationMillis = 400, easing = FastOutSlowInEasing),
        label = "kv_value_alpha"
    )
    val slideYPx by animateFloatAsState(
        targetValue = if (hasEnteredViewport) 0f else with(density) { 4.dp.toPx() },
        animationSpec = tween(durationMillis = 420, easing = FastOutSlowInEasing),
        label = "kv_value_slide"
    )

    val displayedValue = if (!hasEnteredViewport) {
        interpolateFormattedMetric(value, 0f)
    } else {
        interpolateFormattedMetric(value, valueProgress.value)
    }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .then(viewportModifier),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        EngravedLabel(
            text = label,
            style = labelStyle,
            color = labelColor,
            maxLines = 1,
            autoSize = true,
            minAutoSizeSp = 9.5.sp,
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(modifier = Modifier.width(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            if (leadingValueContent != null) {
                leadingValueContent()
                Spacer(modifier = Modifier.width(4.dp))
            }
            EngravedTextStatic(
                text = displayedValue,
                style = valueStyle,
                tone = valueTone,
                maxLines = 1,
                textAlign = TextAlign.End,
                autoSize = true,
                minAutoSizeSp = 9.5.sp,
                modifier = Modifier.graphicsLayer {
                    alpha = revealAlpha
                    translationY = slideYPx
                }
            )
        }
    }
}

/**
 * Crisp secondary / caption label text with strong contrast on dark graphite surfaces.
 */
@Composable
fun EngravedLabel(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = LocalVexFinColors.current.textSecondary,
    maxLines: Int = 1,
    textAlign: TextAlign? = null,
    autoSize: Boolean = false,
    minAutoSizeSp: TextUnit = 9.5.sp
) {
    val safeText = remember(text) { bindCurrencySymbol(text) }

    val baseFontSize = if (style.fontSize.isSpecified) style.fontSize else 12.sp
    var scaledFontSize by remember(safeText, baseFontSize, autoSize) {
        mutableStateOf(baseFontSize)
    }
    val effectiveStyle = if (autoSize && scaledFontSize != baseFontSize) {
        val ratio = (scaledFontSize.value / baseFontSize.value).coerceIn(0.75f, 1f)
        style.copy(
            fontSize = scaledFontSize,
            lineHeight = if (style.lineHeight.isSpecified) style.lineHeight * ratio else style.lineHeight
        )
    } else {
        style
    }

    Text(
        text = safeText,
        modifier = modifier,
        style = effectiveStyle.copy(color = color),
        maxLines = maxLines,
        softWrap = maxLines > 1,
        overflow = TextOverflow.Ellipsis,
        textAlign = textAlign,
        onTextLayout = { result ->
            if (autoSize && maxLines == 1 && result.didOverflowWidth) {
                val nextSp = scaledFontSize.value * 0.92f
                if (nextSp >= minAutoSizeSp.value) {
                    scaledFontSize = nextSp.sp
                } else if (scaledFontSize.value > minAutoSizeSp.value) {
                    scaledFontSize = minAutoSizeSp
                }
            }
        }
    )
}
