package com.example.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

// Core Obsidian & Carbon Fiber Surface Hierarchy
val ObsidianVoid = Color(0xFF060709)
val CarbonBase = Color(0xFF0A0C10)
val CarbonWeaveLight = Color(0xFF171B22)
val CarbonWeaveMid = Color(0xFF101319)
val CarbonWeaveDark = Color(0xFF07080B)

// Graphite Secondary Panels (Deep Stealth Charcoal)
val GraphiteDeep = Color(0xFF101318)
val GraphiteSurface = Color(0xFF161A21)
val GraphiteElevated = Color(0xFF1E232C)

// Brushed Steel Metallic Plate Stops (Global Dark Titanium / Gunmetal Brushed Steel)
val SteelHighlightEdge = Color(0xFF8E9AAF)
val SteelLight = Color(0xFF272C35)
val SteelSheenMid = Color(0xFF21262F)
val SteelMid = Color(0xFF1B1F27)
val SteelCore = Color(0xFF14181F)
val SteelDark = Color(0xFF0E1116)
val SteelUndercut = Color(0xFF050608)
val SteelGrainLight = Color(0xFFFFFFFF)
val SteelGrainDark = Color(0xFF000000)

// Financial Semantic Signals (High-Contrast Tech Precision)
val TechEmerald = Color(0xFF00E676)
val TechEmeraldBright = Color(0xFF4CFF9F)
val TechEmeraldDim = Color(0xFF0D4A2C)
val TechEmeraldGlow = Color(0x5500E676)

val PrecisionCrimson = Color(0xFFFF4557)
val PrecisionCrimsonBright = Color(0xFFFF7A87)
val PrecisionCrimsonDim = Color(0xFF521720)
val PrecisionCrimsonGlow = Color(0x55FF4557)

// Secondary Indicators (Planned / Pending / Reimbursement / ADX)
val TitaniumAmber = Color(0xFFF5B041)
val TitaniumAmberDim = Color(0xFF4A3512)
val TelemetryCyan = Color(0xFF38BDF8)
val TelemetryCyanDim = Color(0xFF10374D)

// Engraved Typography Colors
val SilverPrimary = Color(0xFFE9EEF5)
val SilverSecondary = Color(0xFFA6B1C0)
val SilverMuted = Color(0xFF727D8E)
val EngravedShadowDark = Color(0xE6050608)
val EngravedCatchLight = Color(0x40D7E2F0)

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
    val engravedLightLip: Color = EngravedCatchLight
)

val LocalVexFinColors = staticCompositionLocalOf { VexFinExtendedColors() }
