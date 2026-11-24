package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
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
    outline = SteelHighlightEdge.copy(alpha = 0.35f),
    outlineVariant = SteelDark,
    surfaceContainerLowest = ObsidianVoid,
    surfaceContainerLow = GraphiteDeep,
    surfaceContainer = GraphiteSurface,
    surfaceContainerHigh = SteelCore,
    surfaceContainerHighest = SteelMid
)

val VexFinShapes = Shapes(
    extraSmall = RoundedCornerShape(8.dp),
    small = RoundedCornerShape(12.dp),
    medium = RoundedCornerShape(18.dp),
    large = RoundedCornerShape(22.dp),
    extraLarge = RoundedCornerShape(28.dp)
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
