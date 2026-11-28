package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Core Executive Obsidian & Graphite Canvas Hierarchy
val ObsidianVoid = Color(0xFF0A0C10)
val CarbonBase = Color(0xFF0D1015)
val CarbonWeaveLight = Color(0xFF171B22)
val CarbonWeaveMid = Color(0xFF11151B)
val CarbonWeaveDark = Color(0xFF0B0D12)

// Recessed Wells & Secondary Graphite Surfaces (Subtle functional debossing, never pitch-black)
val GraphiteDeep = Color(0xFF11141A)
val GraphiteSurface = Color(0xFF161A22)
val GraphiteElevated = Color(0xFF1E232D)

// Executive Brushed-Graphite Card & Control Surfaces (Uniform, flat, refined)
val SteelHighlightEdge = Color(0xFF3A4352)
val SteelLight = Color(0xFF232934)
val SteelSheenMid = Color(0xFF1C212B)
val SteelMid = Color(0xFF181C24)
val SteelCore = Color(0xFF151921)
val SteelDark = Color(0xFF12161D)
val SteelUndercut = Color(0xFF090B0E)
val SteelGrainLight = Color(0xFFFFFFFF)
val SteelGrainDark = Color(0xFF000000)

// Financial Semantic Signals (Sober, High-Contrast Executive Palette — Zero Neon)
// Executive Emerald Green for income and positive results
val TechEmerald = Color(0xFF34C77B)
val TechEmeraldBright = Color(0xFF5AD996)
val TechEmeraldDim = Color(0xFF143324)
val TechEmeraldGlow = Color(0x2434C77B)

// Executive Crimson Red for expenses and negative results
val PrecisionCrimson = Color(0xFFE55360)
val PrecisionCrimsonBright = Color(0xFFF27B85)
val PrecisionCrimsonDim = Color(0xFF3A181D)
val PrecisionCrimsonGlow = Color(0x24E55360)

// Executive Secondary & Technical Signals (Pending / Reimbursement / Neutral Reference)
val TitaniumAmber = Color(0xFFDDA94B)
val TitaniumAmberDim = Color(0xFF362A14)
val TelemetryCyan = Color(0xFF5EA8DC)
val TelemetryCyanDim = Color(0xFF162C3D)

// High-Contrast Executive Typography (Crisp White & Legible Cool-Slate Grays)
val SilverPrimary = Color(0xFFF4F6FA)
val SilverSecondary = Color(0xFFB5BFCE)
val SilverMuted = Color(0xFF8894A8)
val EngravedShadowDark = Color(0x6606080C)
val EngravedCatchLight = Color(0x14DCE5F2)

@Immutable
data class VexFinExtendedColors(
    val obsidianVoid: Color = ObsidianVoid,
    val carbonBase: Color = CarbonBase,
    val graphiteDeep: Color = GraphiteDeep,
    val graphiteSurface: Color = GraphiteSurface,
    val graphiteElevated: Color = GraphiteElevated,
    val steelHighlight: Color = SteelHighlightEdge,
    val steelLight: Color = SteelLight,
    val steelSheenMid: Color = SteelSheenMid,
    val steelMid: Color = SteelMid,
    val steelCore: Color = SteelCore,
    val steelDark: Color = SteelDark,
    val steelUndercut: Color = SteelUndercut,
    val incomeGreen: Color = TechEmerald,
    val incomeGreenBright: Color = TechEmeraldBright,
    val incomeGreenDim: Color = TechEmeraldDim,
    val expenseRed: Color = PrecisionCrimson,
    val expenseRedBright: Color = PrecisionCrimsonBright,
    val expenseRedDim: Color = PrecisionCrimsonDim,
    val warningAmber: Color = TitaniumAmber,
    val warningAmberDim: Color = TitaniumAmberDim,
    val telemetryCyan: Color = TelemetryCyan,
    val telemetryCyanDim: Color = TelemetryCyanDim,
    val textPrimary: Color = SilverPrimary,
    val textSecondary: Color = SilverSecondary,
    val textMuted: Color = SilverMuted,
    val engravedDarkShadow: Color = EngravedShadowDark,
    val engravedLightLip: Color = EngravedCatchLight,
    // Executive structural borders
    val cardBorder: Color = Color(0xFF2B323F),
    val cardBorderElevated: Color = Color(0xFF394252),
    val wellBackground: Color = Color(0xFF10141B),
    val wellBorder: Color = Color(0xFF242B37),
    val buttonSurface: Color = Color(0xFF202631),
    val buttonSurfacePressed: Color = Color(0xFF161A22),
    val buttonBorder: Color = Color(0xFF353E4E)
)

val LocalVexFinColors = staticCompositionLocalOf { VexFinExtendedColors() }
