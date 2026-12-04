package com.example.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.example.ui.theme.LocalVexFinColors
import kotlinx.coroutines.launch

enum class SteelAccent {
    NONE,
    EMERALD,
    CRIMSON,
    AMBER,
    CYAN
}

/**
 * Symmetrical 4-corner CNC chamfer shape (`CutCornerShape`) shared globally across all cards,
 * recessed fields, buttons, chips, badges, text fields, and dialogs.
 * (Name retained for compatibility with all call sites across the UI layer.)
 */
fun asymmetricChamferShape(chamferSize: Dp): Shape = symmetricalChamferShape(
    chamfer = chamferSize.coerceIn(2.dp, 13.dp)
)

/**
 * Standardized deep obsidian-graphite recessed colors for OutlinedTextFields across all forms
 * and dialogs, matching [DebossedWellBox] / [RecessedWell3D] seamlessly.
 */
@Composable
fun vexFinMetallicTextFieldColors(
    accentColor: Color = LocalVexFinColors.current.incomeGreen
): TextFieldColors {
    val colors = LocalVexFinColors.current
    return OutlinedTextFieldDefaults.colors(
        focusedBorderColor = accentColor,
        unfocusedBorderColor = Color(0xFF3E4A5E),
        disabledBorderColor = Color(0xFF28303E),
        focusedContainerColor = Color(0xFF0C1017),
        unfocusedContainerColor = Color(0xFF0D1119),
        disabledContainerColor = Color(0xFF0A0D13),
        focusedTextColor = colors.textPrimary,
        unfocusedTextColor = colors.textPrimary,
        disabledTextColor = colors.textMuted,
        focusedLabelColor = accentColor,
        unfocusedLabelColor = colors.textSecondary,
        focusedPlaceholderColor = colors.textMuted,
        unfocusedPlaceholderColor = colors.textMuted,
        cursorColor = accentColor
    )
}

/**
 * Global VexFin Premium 3D Dark Brushed Steel Card.
 *
 * - Symmetrical 4-corner CNC chamfers (`CutCornerShape`) — zero rounded corners
 * - Pronounced 3D alto-relevo physical skirt + layered bottom-right drop shadows
 * - Top-left studio illumination + brushed-steel grain + prominent 3D titanium corner screws
 * - Automatically guarantees safe corner-screw clearance padding so screws never crowd content
 */
@Composable
fun MetallicSteelCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 10.dp,
    accent: SteelAccent = SteelAccent.NONE,
    @Suppress("UNUSED_PARAMETER") selected: Boolean = false,
    elevated: Boolean = true,
    showScrews: Boolean = true,
    specularTriggerKey: Any? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val layoutDirection = LocalLayoutDirection.current
    val safePadding = if (showScrews) {
        PaddingValues(
            start = contentPadding.calculateStartPadding(layoutDirection).coerceAtLeast(15.dp),
            top = contentPadding.calculateTopPadding().coerceAtLeast(14.dp),
            end = contentPadding.calculateEndPadding(layoutDirection).coerceAtLeast(15.dp),
            bottom = contentPadding.calculateBottomPadding().coerceAtLeast(14.dp)
        )
    } else {
        contentPadding
    }

    BrushedSteelCard3D(
        modifier = modifier,
        chamferSize = cornerRadius.coerceIn(8.dp, 12.dp),
        accent = accent,
        elevated = elevated,
        showScrews = showScrews,
        specularTriggerKey = specularTriggerKey,
        contentPadding = safePadding,
        onClick = onClick,
        content = content
    )
}

/**
 * Global VexFin Premium 3D Chamfered Metallic Button.
 *
 * - Vivid anodized brushed-metal tones (Emerald for Receita/Positive, Crimson for Despesa/Negative,
 *   Amber/Cyan/Gunmetal Steel for other actions)
 * - Pronounced 3D physical extrusion skirt + bottom-right shadow + top-left corner illumination
 * - Tactile press-in depression physics + minimum 48.dp touch target
 */
@Composable
fun MetallicButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: FinancialTone = FinancialTone.NEUTRAL,
    enabled: Boolean = true
) {
    BrushedSteelButton3D(
        text = text,
        onClick = onClick,
        modifier = modifier,
        icon = icon,
        tone = tone,
        enabled = enabled
    )
}

/**
 * Global VexFin Premium 3D Chamfered Filter / Period Chip.
 */
@Composable
fun MetallicFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = LocalVexFinColors.current.incomeGreen
) {
    BrushedSteelChip3D(
        label = label,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        accentColor = accentColor
    )
}

/**
 * Global VexFin Engraved Machined Steel Groove Divider.
 */
@Composable
fun EngravedDivider(modifier: Modifier = Modifier) {
    BrushedSteelDivider3D(modifier = modifier)
}

/**
 * Global VexFin Deep Chamfered Recessed Cavity ("Baixo-Relevo Profundo Chanfrado").
 *
 * - Deep milled obsidian-graphite interior pocket with overhanging upper cast shadow,
 *   symmetrical side wall shadows, dark upper drop ledge, and crisp illuminated bottom lip
 */
@Composable
fun DebossedWellBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 7.dp,
    accent: SteelAccent = SteelAccent.NONE,
    onClick: (() -> Unit)? = null,
    clickableEnabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    RecessedWell3D(
        modifier = modifier,
        chamferSize = cornerRadius.coerceIn(5.dp, 9.dp),
        accent = accent,
        onClick = onClick,
        clickableEnabled = clickableEnabled,
        contentPadding = contentPadding,
        content = content
    )
}

/**
 * Global VexFin 3D Machined Gauge Bar inside a Recessed Milled Channel Track.
 */
@Composable
fun MetallicGaugeBar3D(
    progress: Float,
    barColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 12.dp,
    shimmerTriggerKey: Any? = null
) {
    BrushedSteelGaugeBar3D(
        progress = progress,
        barColor = barColor,
        modifier = modifier,
        height = height,
        shimmerTriggerKey = shimmerTriggerKey
    )
}

/**
 * Unified 3D Brushed-Steel Dialog & Form Shell shared across ALL VexFin forms and inspection modals.
 *
 * Guarantees identical visual architecture everywhere:
 * - Smooth, clearly perceptible entrance motion (`420ms` FastOutSlowInEasing scale + vertical rise + fade)
 * - Identical outer 3D brushed-steel frame (`cornerRadius = 11.dp`, `widthIn(max = 560.dp)`)
 * - Identical recessed debossed header plaque with optional icon/badge, uppercase subtitle, bold title,
 *   and 48.dp accessible Close button
 * - Engraved machined divider separating header, body, and uniform action footer
 */
@Composable
fun VexFinUnifiedDialogShell(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    icon: ImageVector? = null,
    iconTint: Color? = null,
    leadingBadge: (@Composable () -> Unit)? = null,
    titleTone: FinancialTone = FinancialTone.NEUTRAL,
    subtitleColor: Color? = null,
    accent: SteelAccent = SteelAccent.CYAN,
    titleTestTag: String? = null,
    closeTestTag: String? = null,
    closeContentDescription: String = "Fechar diálogo",
    closeEnabled: Boolean = true,
    dialogProperties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    maxBodyHeight: Dp = 500.dp,
    footerContent: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable () -> Unit
) {
    val colors = LocalVexFinColors.current
    val resolvedAccentColor = when (accent) {
        SteelAccent.EMERALD -> colors.incomeGreen
        SteelAccent.CRIMSON -> colors.expenseRedBright
        SteelAccent.AMBER -> colors.warningAmber
        SteelAccent.CYAN -> colors.telemetryCyan
        SteelAccent.NONE -> colors.steelHighlight
    }
    val resolvedSubtitleColor = subtitleColor ?: resolvedAccentColor
    val resolvedIconTint = iconTint ?: resolvedAccentColor

    val slideOffsetPx = with(LocalDensity.current) { 22.dp.toPx() }
    val entranceAlpha = remember { Animatable(0f) }
    val entranceScale = remember { Animatable(0.93f) }
    val entranceTranslationY = remember { Animatable(slideOffsetPx) }

    LaunchedEffect(Unit) {
        val specFloat = tween<Float>(durationMillis = 420, easing = FastOutSlowInEasing)
        launch { entranceAlpha.animateTo(1f, specFloat) }
        launch { entranceScale.animateTo(1f, specFloat) }
        launch { entranceTranslationY.animateTo(0f, specFloat) }
    }

    Dialog(
        onDismissRequest = { if (closeEnabled) onDismiss() },
        properties = dialogProperties
    ) {
        Box(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 18.dp)
                .graphicsLayer {
                    alpha = entranceAlpha.value
                    scaleX = entranceScale.value
                    scaleY = entranceScale.value
                    translationY = entranceTranslationY.value
                },
            contentAlignment = Alignment.Center
        ) {
            MetallicSteelCard(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 560.dp),
                cornerRadius = 11.dp,
                accent = accent,
                contentPadding = PaddingValues(18.dp)
            ) {
                DebossedWellBox(
                    modifier = Modifier.fillMaxWidth(),
                    cornerRadius = 7.dp,
                    accent = accent,
                    contentPadding = PaddingValues(start = 12.dp, top = 8.dp, end = 4.dp, bottom = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.weight(1f)
                        ) {
                            if (leadingBadge != null) {
                                leadingBadge()
                                Spacer(modifier = Modifier.width(10.dp))
                            } else if (icon != null) {
                                Icon(
                                    imageVector = icon,
                                    contentDescription = null,
                                    tint = resolvedIconTint,
                                    modifier = Modifier.size(21.dp)
                                )
                                Spacer(modifier = Modifier.width(10.dp))
                            }
                            androidx.compose.foundation.layout.Column(modifier = Modifier.weight(1f)) {
                                if (!subtitle.isNullOrBlank()) {
                                    EngravedLabel(
                                        text = subtitle,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = resolvedSubtitleColor,
                                        autoSize = true
                                    )
                                }
                                val titleModifier = if (titleTestTag != null) {
                                    Modifier.testTag(titleTestTag)
                                } else {
                                    Modifier
                                }
                                EngravedText(
                                    text = title,
                                    style = MaterialTheme.typography.titleLarge,
                                    tone = titleTone,
                                    autoSize = true,
                                    modifier = titleModifier
                                )
                            }
                        }
                        val closeModifier = Modifier
                            .size(48.dp)
                            .let { base -> if (closeTestTag != null) base.testTag(closeTestTag) else base }
                        IconButton(
                            onClick = { if (closeEnabled) onDismiss() },
                            enabled = closeEnabled,
                            modifier = closeModifier
                        ) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = closeContentDescription,
                                tint = colors.steelHighlight
                            )
                        }
                    }
                }

                Spacer(modifier = Modifier.height(10.dp))
                EngravedDivider()
                Spacer(modifier = Modifier.height(12.dp))

                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxBodyHeight)
                ) {
                    content()
                }

                if (footerContent != null) {
                    Spacer(modifier = Modifier.height(12.dp))
                    EngravedDivider()
                    Spacer(modifier = Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        content = footerContent
                    )
                }
            }
        }
    }
}

