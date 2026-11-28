package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.example.domain.model.CurrencyFormatter
import com.example.ui.theme.LocalVexFinColors

enum class FinancialTone {
    NEUTRAL,
    POSITIVE,
    NEGATIVE,
    WARNING,
    TELEMETRY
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
 * Crisp, razor-sharp Executive typography renderer with high contrast and ZERO decorative neon glow
 * or fuzzy multi-layer halos.
 *
 * Preserves full signature compatibility (`glowEnabled` is accepted for call-site stability but
 * intentionally renders no decorative glow under the Premium Executive design system) and maintains
 * single-line adaptive protection (`autoSize = true`) so monetary values, percentages, and dates
 * remain intact without awkward line breaks.
 */
@Composable
fun EngravedText(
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
 * Right-aligned executive currency display where "R$" ALWAYS stays directly attached to the digits
 * (`R$\u00A01.250,00`) on a single crisp line with tabular figures.
 */
@Composable
fun JustifiedEngravedCurrency(
    amountCents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone? = null,
    showPositiveSign: Boolean = false,
    @Suppress("UNUSED_PARAMETER") glowEnabled: Boolean = false,
    textAlign: TextAlign = TextAlign.End
) {
    val resolvedTone = tone ?: when {
        amountCents > 0L -> FinancialTone.POSITIVE
        amountCents < 0L -> FinancialTone.NEGATIVE
        else -> FinancialTone.NEUTRAL
    }
    val formatted = remember(amountCents, showPositiveSign) {
        bindCurrencySymbol(
            CurrencyFormatter.formatCents(
                cents = amountCents,
                showPositiveSign = showPositiveSign
            )
        )
    }

    EngravedText(
        text = formatted,
        modifier = modifier.fillMaxWidth(),
        style = style,
        tone = resolvedTone,
        maxLines = 1,
        textAlign = textAlign,
        autoSize = true,
        minAutoSizeSp = 10.5.sp
    )
}

/**
 * Executive currency indicator with smooth numeric transitions when financial totals update.
 * Keeps "R$" permanently attached to its value in single-line tabular format.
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
    textAlign: TextAlign = TextAlign.End
) {
    val animatedValue by animateFloatAsState(
        targetValue = amountCents.toFloat(),
        animationSpec = tween(durationMillis = 420),
        label = "currency_counter"
    )

    val resolvedTone = tone ?: when {
        amountCents > 0L -> FinancialTone.POSITIVE
        amountCents < 0L -> FinancialTone.NEGATIVE
        else -> FinancialTone.NEUTRAL
    }

    if (justified) {
        JustifiedEngravedCurrency(
            amountCents = animatedValue.toLong(),
            modifier = modifier,
            style = style,
            tone = resolvedTone,
            showPositiveSign = showPositiveSign,
            textAlign = textAlign
        )
    } else {
        EngravedText(
            text = bindCurrencySymbol(
                CurrencyFormatter.formatCents(
                    cents = animatedValue.toLong(),
                    showPositiveSign = showPositiveSign
                )
            ),
            modifier = modifier,
            style = style,
            tone = resolvedTone,
            maxLines = 1,
            textAlign = textAlign,
            autoSize = true,
            minAutoSizeSp = 10.5.sp
        )
    }
}

/**
 * Edge-to-edge aligned label + value row (label flush-left, value flush-right).
 * Keeps currency symbols attached (`R$\u00A0`) and prevents awkward line breaks.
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
    @Suppress("UNUSED_PARAMETER") glowValue: Boolean = false
) {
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
        EngravedText(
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
