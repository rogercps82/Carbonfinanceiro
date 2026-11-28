package com.example.ui.components

import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.ui.theme.LocalVexFinColors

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
    @Suppress("UNUSED_PARAMETER") accent: SteelAccent = SteelAccent.NONE,
    @Suppress("UNUSED_PARAMETER") selected: Boolean = false,
    elevated: Boolean = true,
    showScrews: Boolean = true,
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
        elevated = elevated,
        showScrews = showScrews,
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
    @Suppress("UNUSED_PARAMETER") accent: SteelAccent = SteelAccent.NONE,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    RecessedWell3D(
        modifier = modifier,
        chamferSize = cornerRadius.coerceIn(5.dp, 9.dp),
        contentPadding = contentPadding,
        content = content
    )
}
