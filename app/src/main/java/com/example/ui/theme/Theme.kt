package com.example.ui.theme

import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

private val VexFinDarkColorScheme = darkColorScheme(
    primary = TechEmerald,
    onPrimary = ObsidianVoid,
    primaryContainer = TechEmeraldDim,
    onPrimaryContainer = TechEmeraldBright,
    secondary = SteelLight,
    onSecondary = SilverPrimary,
    secondaryContainer = GraphiteElevated,
    onSecondaryContainer = SilverPrimary,
    tertiary = TelemetryCyan,
    onTertiary = ObsidianVoid,
    tertiaryContainer = TelemetryCyanDim,
    onTertiaryContainer = SilverPrimary,
    error = PrecisionCrimson,
    onError = ObsidianVoid,
    errorContainer = PrecisionCrimsonDim,
    onErrorContainer = PrecisionCrimsonBright,
    background = CarbonBase,
    onBackground = SilverPrimary,
    surface = GraphiteDeep,
    onSurface = SilverPrimary,
    surfaceVariant = SteelCore,
    onSurfaceVariant = SilverSecondary,
    outline = Color(0xFF2E3644),
    outlineVariant = Color(0xFF202631),
    surfaceContainerLowest = ObsidianVoid,
    surfaceContainerLow = GraphiteDeep,
    surfaceContainer = GraphiteSurface,
    surfaceContainerHigh = SteelMid,
    surfaceContainerHighest = SteelLight
)

// Symmetrical 4-corner CNC chamfer geometry across all components
val VexFinShapes = Shapes(
    extraSmall = CutCornerShape(4.dp),
    small = CutCornerShape(6.dp),
    medium = CutCornerShape(8.dp),
    large = CutCornerShape(10.dp),
    extraLarge = CutCornerShape(12.dp)
)

@Composable
fun VexFinTheme(
    content: @Composable () -> Unit
) {
    CompositionLocalProvider(LocalVexFinColors provides VexFinExtendedColors()) {
        MaterialTheme(
            colorScheme = VexFinDarkColorScheme,
            typography = VexFinTypography,
            shapes = VexFinShapes,
            content = content
        )
    }
}

// Preserved alias for compatibility
@Composable
fun MyApplicationTheme(
    content: @Composable () -> Unit
) = VexFinTheme(content = content)
