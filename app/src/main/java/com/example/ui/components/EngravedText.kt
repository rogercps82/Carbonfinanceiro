package com.example.ui.components

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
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
 * Renders text with an authentic engraved / debossed (baixo-relevo) appearance on brushed steel:
 * - Upper-left dark recessed shadow simulating depth carved into metal
 * - Lower-right bright catch-light lip simulating specular light hitting the lower groove bevel
 * - High-contrast foreground fill with optional restrained semantic glow for key financial values
 * - Uses propagateMinConstraints so textAlign (End / Center / Justify) always aligns accurately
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
    textAlign: TextAlign? = null
) {
    val colors = LocalVexFinColors.current

    val mainColor = when (tone) {
        FinancialTone.NEUTRAL -> colors.textPrimary
        FinancialTone.POSITIVE -> colors.incomeGreen
        FinancialTone.NEGATIVE -> colors.expenseRed
        FinancialTone.WARNING -> colors.warningAmber
        FinancialTone.TELEMETRY -> colors.telemetryCyan
    }

    val catchLightColor = when (tone) {
        FinancialTone.NEUTRAL -> colors.engravedLightLip
        FinancialTone.POSITIVE -> colors.incomeGreenBright.copy(alpha = 0.24f)
        FinancialTone.NEGATIVE -> colors.expenseRedBright.copy(alpha = 0.24f)
        FinancialTone.WARNING -> colors.warningAmber.copy(alpha = 0.22f)
        FinancialTone.TELEMETRY -> colors.telemetryCyan.copy(alpha = 0.22f)
    }

    val foregroundStyle = if (glowEnabled && tone != FinancialTone.NEUTRAL) {
        style.copy(
            color = mainColor,
            shadow = Shadow(
                color = mainColor.copy(alpha = 0.42f),
                offset = Offset(0f, 0f),
                blurRadius = 16f
            )
        )
    } else {
        style.copy(color = mainColor)
    }

    Box(
        modifier = modifier,
        propagateMinConstraints = true
    ) {
        // 1. Lower-right specular lip catch-light (pronounced debossed lower rim)
        Text(
            text = text,
            style = style.copy(color = catchLightColor.copy(alpha = (catchLightColor.alpha * 1.45f).coerceAtMost(0.55f))),
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            modifier = Modifier
                .clearAndSetSemantics {}
                .offset(x = 1.0.dp, y = 1.1.dp)
        )
        // 2. Upper-left deep dark carved recess shadow (pronounced debossed upper wall)
        Text(
            text = text,
            style = style.copy(color = colors.engravedDarkShadow),
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign,
            modifier = Modifier
                .clearAndSetSemantics {}
                .offset(x = (-1.1).dp, y = (-1.2).dp)
        )
        // 3. Crisp legible engraved face
        Text(
            text = text,
            style = foregroundStyle,
            maxLines = maxLines,
            overflow = overflow,
            textAlign = textAlign
        )
    }
}

/**
 * Accounting-justified engraved currency field: currency symbol ("R$" / "+R$" / "-R$") sits flush-left
 * and tabular numeric digits align flush-right across the available field width.
 */
@Composable
fun JustifiedEngravedCurrency(
    amountCents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone? = null,
    showPositiveSign: Boolean = false,
    glowEnabled: Boolean = true
) {
    val resolvedTone = tone ?: when {
        amountCents > 0L -> FinancialTone.POSITIVE
        amountCents < 0L -> FinancialTone.NEGATIVE
        else -> FinancialTone.NEUTRAL
    }
    val (prefix, numeric) = CurrencyFormatter.formatCurrencyParts(
        cents = amountCents,
        showPositiveSign = showPositiveSign
    )
    val prefixStyle = style.copy(fontSize = style.fontSize * 0.78f)

    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.Bottom
    ) {
        EngravedText(
            text = prefix,
            style = prefixStyle,
            tone = resolvedTone,
            glowEnabled = glowEnabled,
            maxLines = 1
        )
        Spacer(modifier = Modifier.width(4.dp))
        EngravedText(
            text = numeric,
            style = style,
            tone = resolvedTone,
            glowEnabled = glowEnabled,
            maxLines = 1,
            textAlign = TextAlign.End,
            modifier = Modifier.weight(1f)
        )
    }
}

/**
 * Engraved currency indicator with smooth animated value transitions when financial totals update.
 * Set [justified] = true (default) for accounting edge-to-edge justification ("R$" left, digits right)
 * inside full-width KPI/metric fields, or false for compact inline right-aligned indicators.
 */
@Composable
fun AnimatedEngravedCurrency(
    amountCents: Long,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    tone: FinancialTone? = null,
    showPositiveSign: Boolean = false,
    glowEnabled: Boolean = true,
    justified: Boolean = true,
    textAlign: TextAlign = TextAlign.End
) {
    val animatedValue by animateFloatAsState(
        targetValue = amountCents.toFloat(),
        animationSpec = tween(durationMillis = 480),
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
            glowEnabled = glowEnabled
        )
    } else {
        EngravedText(
            text = CurrencyFormatter.formatCents(
                cents = animatedValue.toLong(),
                showPositiveSign = showPositiveSign
            ),
            modifier = modifier,
            style = style,
            tone = resolvedTone,
            glowEnabled = glowEnabled,
            textAlign = textAlign
        )
    }
}

/**
 * Edge-to-edge justified label + value row (label flush-left, value flush-right).
 */
@Composable
fun JustifiedKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
    labelStyle: TextStyle = MaterialTheme.typography.labelSmall,
    valueStyle: TextStyle = MaterialTheme.typography.labelSmall,
    labelColor: Color = LocalVexFinColors.current.textMuted,
    valueTone: FinancialTone = FinancialTone.NEUTRAL,
    glowValue: Boolean = false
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
            modifier = Modifier.weight(1f, fill = false)
        )
        Spacer(modifier = Modifier.width(6.dp))
        EngravedText(
            text = value,
            style = valueStyle,
            tone = valueTone,
            glowEnabled = glowValue,
            textAlign = TextAlign.End
        )
    }
}

/**
 * Engraved subtle label text stamped into brushed steel (e.g., card captions & telemetry headers).
 */
@Composable
fun EngravedLabel(
    text: String,
    modifier: Modifier = Modifier,
    style: TextStyle = LocalTextStyle.current,
    color: Color = LocalVexFinColors.current.textSecondary,
    maxLines: Int = 1,
    textAlign: TextAlign? = null
) {
    val colors = LocalVexFinColors.current
    Box(
        modifier = modifier,
        propagateMinConstraints = true
    ) {
        Text(
            text = text,
            style = style.copy(color = colors.engravedLightLip.copy(alpha = 0.18f)),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            textAlign = textAlign,
            modifier = Modifier
                .clearAndSetSemantics {}
                .offset(x = 0.5.dp, y = 0.6.dp)
        )
        Text(
            text = text,
            style = style.copy(color = colors.engravedDarkShadow.copy(alpha = 0.8f)),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            textAlign = textAlign,
            modifier = Modifier
                .clearAndSetSemantics {}
                .offset(x = (-0.5).dp, y = (-0.6).dp)
        )
        Text(
            text = text,
            style = style.copy(color = color),
            maxLines = maxLines,
            overflow = TextOverflow.Ellipsis,
            textAlign = textAlign
        )
    }
}
