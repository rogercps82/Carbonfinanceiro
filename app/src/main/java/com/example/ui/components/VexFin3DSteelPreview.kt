package com.example.ui.components

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.shape.CutCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.unit.sp
import com.example.ui.theme.LocalVexFinColors

// =================================================================================================
// VEXFIN PREMIUM 3D — DARK BRUSHED STEEL CHAMFERED SYSTEM (PREVIEW FOR VISUAL APPROVAL)
//
// Core architectural principles:
// 1. Symmetrical 4-corner CNC chamfered geometry (CutCornerShape) on cards, wells, buttons, chips —
//    ZERO rounded corners, ZERO thick chunky borders, ZERO diagonal tilt
// 2. Strictly vertical overhead lighting axis (offsetX = 0f) so left and right chamfers are 100%
//    mirror-identical and every button/card sits laser-straight
// 3. Pronounced 3D Alto-Relevo via centered vertical physical metallic extrusion skirt + grounded
//    vertical shadow + crisp 1.2.dp top specular catch-light edge + sleek 1.dp machined rim
// 4. Industrial CNC-machined corner screws inset cleanly on every brushed-steel card
// 5. Vivid brushed anodized-metal colors on Receita (Emerald) & Despesa (Crimson) 3D switchgear
// 6. Deep realistic Baixo-Relevo cavities with dark obsidian-graphite milled floor, deep 18.dp
//    overhanging top cast shadow, symmetrical side wall shadows, and sharp bright bottom lip
// =================================================================================================

/**
 * Symmetrical 4-corner CNC precision chamfer shape — identical on all four corners so cards,
 * recessed wells, buttons, chips, and badges remain 100% level horizontally and vertically.
 */
fun symmetricalChamferShape(chamfer: Dp): Shape = CutCornerShape(chamfer.coerceIn(2.dp, 14.dp))

/**
 * Builds the exact symmetrical 4-corner chamfered octagon polygon matching [symmetricalChamferShape].
 * Uses mathematically exact miter offset `c - inset * 0.41421356f` (sqrt(2) - 1) so every edge
 * and 45-degree chamfer maintains identical parallel thickness with zero corner pinching.
 */
internal fun buildSymmetricalChamferPath(
    width: Float,
    height: Float,
    chamferPx: Float,
    insetPx: Float = 0f,
    offsetX: Float = 0f,
    offsetY: Float = 0f
): Path {
    val left = insetPx + offsetX
    val top = insetPx + offsetY
    val right = (width - insetPx) + offsetX
    val bottom = (height - insetPx) + offsetY
    val w = (right - left).coerceAtLeast(1f)
    val h = (bottom - top).coerceAtLeast(1f)
    val adjustedChamfer = (chamferPx - insetPx * 0.41421356f).coerceIn(0f, minOf(w, h) * 0.42f)

    return Path().apply {
        moveTo(left + adjustedChamfer, top)
        lineTo(right - adjustedChamfer, top)
        lineTo(right, top + adjustedChamfer)
        lineTo(right, bottom - adjustedChamfer)
        lineTo(right - adjustedChamfer, bottom)
        lineTo(left + adjustedChamfer, bottom)
        lineTo(left, bottom - adjustedChamfer)
        lineTo(left, top + adjustedChamfer)
        close()
    }
}

/**
 * Builds the upper specular catch-light path along the left-top chamfer, top horizontal edge,
 * and right-top chamfer (100% symmetrical left-to-right).
 */
private fun buildTopEdgeHighlightPath(
    width: Float,
    chamferPx: Float,
    insetPx: Float
): Path {
    val left = insetPx
    val top = insetPx
    val right = width - insetPx
    val c = (chamferPx - insetPx * 0.41421356f).coerceAtLeast(1f)
    return Path().apply {
        moveTo(left, top + c)
        lineTo(left + c, top)
        lineTo(right - c, top)
        lineTo(right, top + c)
    }
}

/**
 * Builds the lower catch-light / edge path along the left-bottom chamfer, bottom horizontal edge,
 * and right-bottom chamfer (100% symmetrical left-to-right).
 */
private fun buildBottomEdgePath(
    width: Float,
    height: Float,
    chamferPx: Float,
    insetPx: Float
): Path {
    val left = insetPx
    val right = width - insetPx
    val bottom = height - insetPx
    val c = (chamferPx - insetPx * 0.41421356f).coerceAtLeast(1f)
    return Path().apply {
        moveTo(left, bottom - c)
        lineTo(left + c, bottom)
        lineTo(right - c, bottom)
        lineTo(right, bottom - c)
    }
}

/**
 * Builds the top-left directional specular catch-light path along the left vertical edge,
 * top-left 45° chamfer, and top horizontal edge — concentrating light in the top-left corner.
 */
internal fun buildTopLeftHighlightPath(
    width: Float,
    height: Float,
    chamferPx: Float,
    insetPx: Float
): Path {
    val left = insetPx
    val top = insetPx
    val right = width - insetPx
    val bottom = height - insetPx
    val c = (chamferPx - insetPx * 0.41421356f).coerceAtLeast(1f)
    return Path().apply {
        moveTo(left, bottom - c)
        lineTo(left, top + c)
        lineTo(left + c, top)
        lineTo(right - c, top)
    }
}

/**
 * Builds the bottom-right directional catch-light path along the bottom horizontal edge,
 * bottom-right 45° chamfer, and right vertical edge — catching top-left light on inner milled lips.
 */
internal fun buildBottomRightCatchLightPath(
    width: Float,
    height: Float,
    chamferPx: Float,
    insetPx: Float
): Path {
    val left = insetPx
    val top = insetPx
    val right = width - insetPx
    val bottom = height - insetPx
    val c = (chamferPx - insetPx * 0.41421356f).coerceAtLeast(1f)
    return Path().apply {
        moveTo(left + c, bottom)
        lineTo(right - c, bottom)
        lineTo(right, bottom - c)
        lineTo(right, top + c)
    }
}

/**
 * Draws a prominent, unmistakable 3D ALTO-RELEVO CNC-machined titanium corner screw with:
 * - Bottom-right cast drop shadow so BOTH top and bottom screws pop clearly off the steel card
 * - Dark machined seat collar for crisp contrast against brighter upper steel gradients
 * - Domed 3D metallic head catching top-left studio illumination
 * - Precision recessed cross-slot drive with metallic rim catch-light
 */
internal fun DrawScope.drawMachinedCornerScrew(center: Offset, headRadius: Float) {
    val collarRadius = headRadius + 0.85.dp.toPx()

    // 1. Soft smoky bottom-right cast drop shadow (smooth radial falloff, zero harsh black edges)
    val shadowRadius = collarRadius + 2.2.dp.toPx()
    val shadowCenter = center + Offset(1.4.dp.toPx(), 1.8.dp.toPx())
    drawCircle(
        brush = Brush.radialGradient(
            0.00f to Color(0x78030508),
            0.48f to Color(0x3C030508),
            1.00f to Color.Transparent,
            center = shadowCenter,
            radius = shadowRadius
        ),
        radius = shadowRadius,
        center = shadowCenter
    )

    // 2. Crisp dark machined base collar (ensures strong visibility even on lit top corners)
    drawCircle(
        color = Color(0xFF0A0D13),
        radius = collarRadius,
        center = center
    )

    // 3. Raised 3D domed brushed-titanium screw head lit from top-left
    val lightOrigin = Offset(
        x = center.x - headRadius * 0.38f,
        y = center.y - headRadius * 0.38f
    )
    drawCircle(
        brush = Brush.radialGradient(
            0.00f to Color(0xFFDDE7F6), // bright top-left metallic dome catch-light
            0.34f to Color(0xFF8F9FB8), // satin brushed titanium
            0.72f to Color(0xFF424D60), // curved steel slope
            1.00f to Color(0xFF1E2430), // shaded bottom-right rim
            center = lightOrigin,
            radius = headRadius * 1.55f
        ),
        radius = headRadius,
        center = center
    )

    // 4. Crisp outer bevel highlight on top-left -> shaded bottom-right rim
    drawCircle(
        brush = Brush.linearGradient(
            colors = listOf(Color(0xD8F2F7FF), Color(0x407E8EA6), Color(0xCC0A0D14)),
            start = Offset(center.x - headRadius, center.y - headRadius),
            end = Offset(center.x + headRadius, center.y + headRadius)
        ),
        radius = headRadius,
        center = center,
        style = Stroke(width = 0.75.dp.toPx())
    )

    // 5. Recessed diagonal machined slot groove with crisp edge glint
    val slotHalf = headRadius * 0.56f
    val diag = slotHalf * 0.707f
    drawLine(
        color = Color(0xF0070A0F),
        start = Offset(center.x - diag, center.y - diag),
        end = Offset(center.x + diag, center.y + diag),
        strokeWidth = 1.05.dp.toPx(),
        cap = StrokeCap.Round
    )
    drawLine(
        color = Color(0x99E8F2FF),
        start = Offset(center.x - diag + 0.6.dp.toPx(), center.y - diag + 0.6.dp.toPx()),
        end = Offset(center.x + diag + 0.6.dp.toPx(), center.y + diag + 0.6.dp.toPx()),
        strokeWidth = 0.55.dp.toPx(),
        cap = StrokeCap.Round
    )
}

/**
 * High-definition horizontal brushed dark-steel texture shader for authentic machined metal grain.
 */
@Composable
internal fun rememberDarkBrushedSteelShader(): ShaderBrush {
    return remember {
        val width = 256
        val height = 128
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        val paint = Paint()

        var seed = 73856093L
        for (y in 0 until height) {
            seed = (seed * 16807L) % 2147483647L
            val v = (seed % 100).toInt()
            paint.color = when {
                v > 88 -> 0x1AFFFFFF // fine brushed specular filament
                v > 68 -> 0x0DE2EAF5 // satin brushed streak
                v < 16 -> 0x22000000 // micro-carved steel groove
                v < 36 -> 0x10000000 // subtle horizontal grain shadow
                else -> 0x04000000
            }
            canvas.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), paint)

            if (v % 4 == 0) {
                seed = (seed * 16807L) % 2147483647L
                val x0 = (seed % (width / 2)).toFloat()
                val len = 42f + (seed % 96).toFloat()
                paint.color = if (v > 48) 0x12E8F0FA else 0x16000000
                canvas.drawLine(x0, y.toFloat(), (x0 + len).coerceAtMost(width.toFloat()), y.toFloat(), paint)
            }
        }

        ShaderBrush(BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
    }
}

/**
 * Authentic automotive 2x2 diagonal twill 3D carbon-fiber shader.
 *
 * Uses true 2-over / 2-under diagonal twill topology (`(col - row).mod(4)`) with elongated 2:1
 * curved carbon-fiber tows and pixel-accurate cylindrical shading + dive-under ambient occlusion:
 * - Crisp light metallic gray specular crowns on lit warp strands (#748094)
 * - Rich dark graphite gray crowns on perpendicular weft strands (#424B5B -> #252B36)
 * - Deep jet-black recessed weave valleys and tuck-under intersections (#07090D)
 * Produces sleek 45° diagonal automotive carbon bands (never a boxy knit/checkerboard).
 */
@Composable
internal fun rememberCarbon3DWeaveShader(): ShaderBrush {
    return remember {
        val cell = 6
        val tile = cell * 4 // 24x24px seamless 4x4 2x2-twill repeat
        val bitmap = Bitmap.createBitmap(tile, tile, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(tile * tile)

        fun lerpChannel(a: Int, b: Int, t: Float): Int =
            (a + ((b - a) * t)).toInt().coerceIn(0, 255)

        fun packRgb(r: Int, g: Int, b: Int): Int =
            (0xFF shl 24) or (r shl 16) or (g shl 8) or b

        for (py in 0 until tile) {
            val row = py / cell
            val ly = ((py % cell) + 0.5f) / cell.toFloat()
            for (px in 0 until tile) {
                val col = px / cell
                val lx = ((px % cell) + 0.5f) / cell.toFloat()

                // True 2x2 diagonal twill weave index:
                // 0 = horizontal tow left half,  1 = horizontal tow right half
                // 3 = vertical tow top half,     2 = vertical tow bottom half
                val twill = ((col - row) % 4 + 4) % 4
                val isHorizontalTow = twill == 0 || twill == 1

                val u: Float // 0..1 along the 2-cell tow length (tuck -> crest -> tuck)
                val v: Float // 0..1 across the 1-cell tow width (seam -> ridge -> seam)
                if (isHorizontalTow) {
                    u = if (twill == 0) lx * 0.5f else 0.5f + lx * 0.5f
                    v = ly
                } else {
                    u = if (twill == 3) ly * 0.5f else 0.5f + ly * 0.5f
                    v = lx
                }

                // 3D cylindrical arch along the 2-cell tow length (sharp black shadow at dive-under ends)
                val sinU = kotlin.math.sin(Math.PI * u).toFloat().coerceIn(0f, 1f)
                val arch = kotlin.math.sqrt(sinU) * sinU // smooth glossy arch with crisp tuck-under AO

                // Transverse rounded ribbon cross-section with crisp black gap at seam edges
                val sinV = kotlin.math.sin(Math.PI * v).toFloat().coerceIn(0f, 1f)
                val ribbon = kotlin.math.sqrt(sinV)

                // Directional top-left studio specular sheen shifted slightly toward the lit shoulder
                val du = (u - 0.42f) * 2.9f
                val specular = kotlin.math.exp(-(du * du).toDouble()).toFloat() * (0.72f + 0.28f * (1f - v))

                // Subtle parallel micro-filament fiber texture running along the tow direction
                val filament = 1f + 0.055f * kotlin.math.sin(v * Math.PI * 5.0).toFloat()

                // Combine height/specular into final tone for lit warp (light gray) vs shaded weft (dark gray)
                val intensity = (arch * ribbon * filament).coerceIn(0f, 1f)
                val litFactor = (intensity * 0.74f + specular * intensity * 0.36f).coerceIn(0f, 1f)

                val color = if (isHorizontalTow) {
                    // Light-gray metallic warp strands: black valley (#080A0E) -> dark gray (#3A4352) -> light gray (#748094)
                    if (litFactor < 0.48f) {
                        val t = litFactor / 0.48f
                        packRgb(
                            lerpChannel(8, 56, t),
                            lerpChannel(10, 64, t),
                            lerpChannel(14, 78, t)
                        )
                    } else {
                        val t = (litFactor - 0.48f) / 0.52f
                        packRgb(
                            lerpChannel(56, 118, t),
                            lerpChannel(64, 130, t),
                            lerpChannel(78, 150, t)
                        )
                    }
                } else {
                    // Dark-gray graphite weft strands: black valley (#06080B) -> dark charcoal (#222833) -> slate gray (#485264)
                    if (litFactor < 0.50f) {
                        val t = litFactor / 0.50f
                        packRgb(
                            lerpChannel(6, 34, t),
                            lerpChannel(8, 40, t),
                            lerpChannel(11, 51, t)
                        )
                    } else {
                        val t = (litFactor - 0.50f) / 0.50f
                        packRgb(
                            lerpChannel(34, 72, t),
                            lerpChannel(40, 82, t),
                            lerpChannel(51, 100, t)
                        )
                    }
                }
                pixels[py * tile + px] = color
            }
        }

        bitmap.setPixels(pixels, 0, tile, 0, 0, tile, tile)
        ShaderBrush(BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT))
    }
}

/**
 * Isolated 3D carbon-fiber backdrop in crisp light-gray, dark-gray, and black weave tones
 * so the texture is clearly legible and dark card drop shadows stand out cleanly.
 */
@Composable
fun Carbon3DPreviewBackdrop(
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    val weaveShader = rememberCarbon3DWeaveShader()
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF1D222B))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(brush = weaveShader, alpha = 1.0f)
            // Subtle top-left studio illumination across the carbon weave (never crushes into black)
            drawRect(
                brush = Brush.linearGradient(
                    0.00f to Color(0x1EEAF1FC),
                    0.38f to Color.Transparent,
                    0.82f to Color(0x1C080A0F),
                    1.00f to Color(0x3005070B),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height)
                )
            )
        }
        content()
    }
}

/**
 * Pure-Compose Gaussian smoky shadow renderer using finely stepped concentric translucent paths.
 * Guaranteed 100% hardware-accelerated consistency across all Android GPUs, emulators, and API levels
 * without relying on [android.graphics.BlurMaskFilter].
 */
internal inline fun DrawScope.drawSmokyLayeredShadow(
    steps: Int = 10,
    peakLayerAlpha: Float,
    shadowColor: Color = Color(0xFF020306),
    pathAtStep: (t: Float) -> Path
) {
    val count = steps.coerceAtLeast(2)
    for (i in (count - 1) downTo 0) {
        val t = i.toFloat() / (count - 1).toFloat() // 1.0 = outermost smoke, 0.0 = inner core
        val gaussianWeight = kotlin.math.exp(-2.85 * t * t).toFloat()
        val alpha = (peakLayerAlpha * gaussianWeight).coerceIn(0f, 1f)
        if (alpha > 0.004f) {
            drawPath(
                path = pathAtStep(t),
                color = shadowColor.copy(alpha = alpha)
            )
        }
    }
}

/**
 * Draws a physical 3D metallic extrusion skirt + extended smoky atmospheric drop shadow beneath a
 * symmetrical chamfered plate (top-left studio key light -> bottom + right shadow).
 */
internal fun DrawScope.drawCenteredChamferExtrusionAndShadow(
    width: Float,
    height: Float,
    chamferPx: Float,
    skirtOffsetXPx: Float = 0f,
    skirtHeightPx: Float,
    skirtColorLeftRight: Color,
    skirtColorCenter: Color,
    shadowOffsetXPx: Float = 0f,
    shadowDepthPx: Float,
    ambientAlpha: Float,
    contactAlpha: Float
) {
    // 1. Multi-ring Gaussian smoky shadow plume drifting outward down & right with zero clipping
    val maxSpreadPx = (shadowDepthPx * 0.92f).coerceIn(2.6.dp.toPx(), 5.6.dp.toPx())
    val peakLayerAlpha = (ambientAlpha * 0.27f).coerceIn(0.03f, 0.21f)
    drawSmokyLayeredShadow(
        steps = 10,
        peakLayerAlpha = peakLayerAlpha
    ) { t ->
        val spreadCurve = t * 0.65f + t * t * 0.35f
        val expandPx = maxSpreadPx * spreadCurve
        buildSymmetricalChamferPath(
            width = width,
            height = height,
            chamferPx = chamferPx,
            insetPx = -expandPx,
            offsetX = skirtOffsetXPx + shadowOffsetXPx * (0.38f + 1.05f * t),
            offsetY = skirtHeightPx + shadowDepthPx * (0.35f + 1.02f * t)
        )
    }

    // 2. Soft grounding contact shadow right under the physical metallic skirt
    if (contactAlpha > 0.005f) {
        val contactPath = buildSymmetricalChamferPath(
            width = width,
            height = height,
            chamferPx = chamferPx,
            insetPx = 0f,
            offsetX = skirtOffsetXPx + shadowOffsetXPx * 0.26f,
            offsetY = skirtHeightPx + shadowDepthPx * 0.24f
        )
        drawPath(
            path = contactPath,
            color = Color(0xFF020306).copy(alpha = contactAlpha.coerceIn(0f, 1f))
        )
    }

    // 3. Solid 3D physical lower/right extrusion skirt
    if (skirtHeightPx > 0.5f || skirtOffsetXPx > 0.5f) {
        val skirtPath = buildSymmetricalChamferPath(
            width = width,
            height = height,
            chamferPx = chamferPx,
            insetPx = 0f,
            offsetX = skirtOffsetXPx,
            offsetY = skirtHeightPx
        )
        drawPath(
            path = skirtPath,
            brush = Brush.linearGradient(
                0.00f to skirtColorCenter,
                0.68f to skirtColorCenter,
                1.00f to skirtColorLeftRight,
                start = Offset(0f, 0f),
                end = Offset(width, height)
            )
        )
        drawPath(
            path = skirtPath,
            color = Color(0x4805070B),
            style = Stroke(width = 0.85.dp.toPx(), join = StrokeJoin.Miter)
        )
    }
}

/**
 * 1. RECONSTRUCTED HIGH-RELIEF CHAMFERED CARD ("Card em Alto-Relevo Chanfrado + Parafusos")
 *
 * - Symmetrical 4-corner CNC chamfers (`CutCornerShape`), ZERO rounded corners, ZERO thick border
 * - Pronounced 3D elevation via centered vertical metallic thickness skirt + grounded shadow +
 *   overhead brushed-steel gradient + crisp 1.2.dp top specular catch-light + thin 1.dp machined rim
 * - Industrial CNC-machined titanium corner screws inset cleanly at all 4 chamfer corners
 */
@Composable
fun BrushedSteelCard3D(
    modifier: Modifier = Modifier,
    chamferSize: Dp = 10.dp,
    accent: SteelAccent = SteelAccent.NONE,
    elevated: Boolean = true,
    showScrews: Boolean = true,
    specularTriggerKey: Any? = null,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val brushedShader = rememberDarkBrushedSteelShader()
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val activePressed = isPressed && onClick != null

    val clampedChamfer = chamferSize.coerceIn(7.dp, 13.dp)
    val shape = symmetricalChamferShape(clampedChamfer)

    val skirtYDp by animateDpAsState(
        targetValue = when {
            activePressed -> 1.2.dp
            elevated -> 3.6.dp
            else -> 2.0.dp
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "card3d_skirt_y"
    )
    val skirtXDp by animateDpAsState(
        targetValue = when {
            activePressed -> 0.8.dp
            elevated -> 2.2.dp
            else -> 1.2.dp
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "card3d_skirt_x"
    )
    val pressDropDp by animateDpAsState(
        targetValue = if (activePressed) 1.5.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "card3d_press_y"
    )
    val pressFraction by animateFloatAsState(
        targetValue = if (activePressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "card3d_press_frac"
    )

    var lastTriggerKey by remember { mutableStateOf(specularTriggerKey) }
    val sheenSweep = remember { Animatable(0f) }
    LaunchedEffect(specularTriggerKey) {
        if (specularTriggerKey != null && lastTriggerKey != null && specularTriggerKey != lastTriggerKey) {
            lastTriggerKey = specularTriggerKey
            sheenSweep.snapTo(0f)
            sheenSweep.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 880, easing = FastOutSlowInEasing)
            )
            sheenSweep.snapTo(0f)
        } else if (lastTriggerKey == null && specularTriggerKey != null) {
            lastTriggerKey = specularTriggerKey
        }
    }

    // Reserve clean room on right + bottom so the physical 3D steel edge & extended drop shadow
    // cast visibly onto the brushed graphite steel backdrop without ever getting clipped
    Box(
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 2.dp, end = 12.dp, bottom = 16.dp)
            .drawBehind {
                drawCenteredChamferExtrusionAndShadow(
                    width = size.width,
                    height = size.height,
                    chamferPx = clampedChamfer.toPx(),
                    skirtOffsetXPx = skirtXDp.toPx(),
                    skirtHeightPx = skirtYDp.toPx(),
                    skirtColorLeftRight = Color(0xFF0A0E14),
                    skirtColorCenter = Color(0xFF151B26),
                    shadowOffsetXPx = if (activePressed) 1.2.dp.toPx() else 4.2.dp.toPx(),
                    shadowDepthPx = if (activePressed) 2.2.dp.toPx() else 6.4.dp.toPx(),
                    ambientAlpha = if (activePressed) 0.30f else 0.54f,
                    contactAlpha = if (activePressed) 0.10f else 0.16f
                )
            }
            .graphicsLayer {
                translationX = 0.8.dp.toPx() * pressFraction
                translationY = pressDropDp.toPx()
                val scale = 1f - 0.008f * pressFraction
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        interactionSource = interactionSource,
                        indication = ripple(color = Color(0x45DCE6F5)),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onClick()
                        }
                    )
                } else {
                    Modifier
                }
            )
            .drawWithContent {
                val cPx = clampedChamfer.toPx()
                val outerPath = buildSymmetricalChamferPath(size.width, size.height, cPx)
                val strokeHalf = 0.55.dp.toPx()
                val rimPath = buildSymmetricalChamferPath(size.width, size.height, cPx, insetPx = strokeHalf)

                // LAYER 1: Elevated Dark Brushed Steel body (top-left -> bottom-right studio light)
                drawPath(
                    path = outerPath,
                    brush = Brush.linearGradient(
                        0.00f to Color(0xFF384253),
                        0.28f to Color(0xFF2B3342),
                        0.72f to Color(0xFF212835),
                        1.00f to Color(0xFF1B212C),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    )
                )

                // LAYER 2: Horizontal brushed dark-steel grain
                drawPath(path = outerPath, brush = brushedShader, alpha = 0.68f)

                // LAYER 3: Controlled top-left metallic studio sheen
                drawPath(
                    path = outerPath,
                    brush = Brush.linearGradient(
                        0.00f to Color(0x26EFF6FF),
                        0.28f to Color(0x0AD8E3F2),
                        0.58f to Color.Transparent,
                        1.00f to Color(0x2605070B),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    )
                )

                // Optional anodized chamfered alert/status seal (crisp machined inlay, zero neon/halo)
                when (accent) {
                    SteelAccent.CRIMSON -> {
                        clipPath(outerPath) {
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(Color(0x26A82234), Color.Transparent),
                                    startY = 0f,
                                    endY = 24.dp.toPx().coerceAtMost(size.height * 0.35f)
                                )
                            )
                        }
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.2.dp.toPx()),
                            color = Color(0xFFD14A59).copy(alpha = 0.85f),
                            style = Stroke(width = 1.65.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.AMBER -> {
                        clipPath(outerPath) {
                            drawRect(
                                brush = Brush.verticalGradient(
                                    colors = listOf(Color(0x1CA86D14), Color.Transparent),
                                    startY = 0f,
                                    endY = 22.dp.toPx().coerceAtMost(size.height * 0.32f)
                                )
                            )
                        }
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.2.dp.toPx()),
                            color = Color(0xFFD69A32).copy(alpha = 0.78f),
                            style = Stroke(width = 1.45.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.EMERALD -> {
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.2.dp.toPx()),
                            color = Color(0xFF2FA86E).copy(alpha = 0.36f),
                            style = Stroke(width = 0.9.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.CYAN -> {
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.2.dp.toPx()),
                            color = Color(0xFF42A8CC).copy(alpha = 0.34f),
                            style = Stroke(width = 0.9.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.NONE -> Unit
                }

                // Discreet single-sweep metallic specular reflection upon competence/period shift
                val sweep = sheenSweep.value
                if (sweep > 0.01f && sweep < 0.99f) {
                    val bandHalf = (size.width * 0.16f).coerceIn(22.dp.toPx(), 64.dp.toPx())
                    val centerX = (size.width + bandHalf * 2.5f) * sweep - bandHalf * 1.25f
                    clipPath(outerPath) {
                        drawRect(
                            brush = Brush.linearGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color(0x1EEEF5FF),
                                    Color.Transparent
                                ),
                                start = Offset(centerX - bandHalf, 0f),
                                end = Offset(centerX + bandHalf, size.height * 0.45f)
                            )
                        )
                    }
                }

                // LAYER 4: Crisp top-left specular catch-light along left + top chamfered edges
                drawPath(
                    path = buildTopLeftHighlightPath(size.width, size.height, cPx, insetPx = 1.dp.toPx()),
                    brush = Brush.linearGradient(
                        0.00f to Color(0xA8F0F6FF),
                        0.52f to Color(0x52DCE8F8),
                        1.00f to Color(0x1ADCE7F7),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    ),
                    style = Stroke(width = 1.3.dp.toPx(), join = StrokeJoin.Miter)
                )

                // LAYER 5: Subtle bottom physical edge shadow inside the rim
                drawPath(
                    path = buildBottomEdgePath(size.width, size.height, cPx, insetPx = 1.dp.toPx()),
                    color = Color(0x7A07090E),
                    style = Stroke(width = 1.1.dp.toPx(), join = StrokeJoin.Miter)
                )

                // LAYER 6: Sleek 1.1.dp machined metallic perimeter rim (lit top-left -> shaded bottom-right)
                drawPath(
                    path = rimPath,
                    brush = Brush.linearGradient(
                        0.00f to Color(0xFF8B9BB5),
                        0.38f to Color(0xFF49566B),
                        0.78f to Color(0xFF272F3D),
                        1.00f to Color(0xFF161C26),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    ),
                    style = Stroke(width = 1.1.dp.toPx(), join = StrokeJoin.Miter)
                )

                // LAYER 7: Prominent 3D alto-relevo CNC-machined corner screws at all 4 corners
                if (showScrews && size.width >= 96.dp.toPx() && size.height >= 48.dp.toPx()) {
                    val isCompactCard = size.width < 220.dp.toPx()
                    val screwRadius = if (isCompactCard) 2.9.dp.toPx() else 3.4.dp.toPx()
                    val screwInset = (cPx * 0.72f + 1.8.dp.toPx()).coerceIn(8.2.dp.toPx(), 10.6.dp.toPx())
                    drawMachinedCornerScrew(Offset(screwInset, screwInset), screwRadius)
                    drawMachinedCornerScrew(Offset(size.width - screwInset, screwInset), screwRadius)
                    drawMachinedCornerScrew(Offset(screwInset, size.height - screwInset), screwRadius)
                    drawMachinedCornerScrew(Offset(size.width - screwInset, size.height - screwInset), screwRadius)
                }

                // LAYER 8: Card content
                drawContent()
            }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(contentPadding),
            content = content
        )
    }
}

/**
 * 2. RECONSTRUCTED DEEP RECESSED FIELD ("Campo em Baixo-Relevo Profundo Chanfrado")
 *
 * - Physically milled deep into the brushed-steel card — symmetrical 4-corner chamfers matching
 *   the card silhouette, ZERO rounded curves and ZERO thick border frame
 * - Pronounced, unmistakable 3D recessed depth built from:
 *   * Deep obsidian-graphite metallic floor (#0A0D13 -> #121823) contrasting sharply with card
 *   * Multi-stage overhanging top drop-ledge + 18.dp soft vertical cast shadow
 *   * Symmetrical 11.dp left & right inner wall cast shadows (100% level, zero tilt)
 *   * Sharp illuminated bottom metallic catch-light lip (#7A8BA6) catching overhead light
 *   * Sleek 1.dp inverted cavity perimeter seam
 */
@Composable
fun RecessedWell3D(
    modifier: Modifier = Modifier,
    chamferSize: Dp = 7.dp,
    accent: SteelAccent = SteelAccent.NONE,
    onClick: (() -> Unit)? = null,
    clickableEnabled: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val brushedShader = rememberDarkBrushedSteelShader()
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val activePressed = isPressed && onClick != null && clickableEnabled
    val pressFraction by animateFloatAsState(
        targetValue = if (activePressed) 1f else 0f,
        animationSpec = spring(dampingRatio = 0.80f, stiffness = Spring.StiffnessMediumLow),
        label = "well3d_press"
    )
    val clampedChamfer = chamferSize.coerceIn(5.dp, 10.dp)
    val shape = symmetricalChamferShape(clampedChamfer)

    Box(
        propagateMinConstraints = true,
        modifier = modifier
            .then(if (onClick != null) Modifier.defaultMinSize(minHeight = 48.dp) else Modifier)
            .graphicsLayer {
                if (pressFraction > 0.001f) {
                    translationX = 0.8.dp.toPx() * pressFraction
                    translationY = 1.6.dp.toPx() * pressFraction
                    val scale = 1f - 0.008f * pressFraction
                    scaleX = scale
                    scaleY = scale
                }
            }
            .clip(shape)
            .then(
                if (onClick != null) {
                    Modifier.clickable(
                        enabled = clickableEnabled,
                        interactionSource = interactionSource,
                        indication = ripple(color = Color(0x3CDCE6F5)),
                        onClick = {
                            haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            onClick()
                        }
                    )
                } else {
                    Modifier
                }
            )
            .drawWithContent {
                val cPx = clampedChamfer.toPx()
                val outerPath = buildSymmetricalChamferPath(size.width, size.height, cPx)
                val strokeHalf = 0.55.dp.toPx()
                val rimPath = buildSymmetricalChamferPath(size.width, size.height, cPx, insetPx = strokeHalf)

                // LAYER 1: Deep milled obsidian-graphite floor (strong tonal contrast vs raised card)
                drawPath(
                    path = outerPath,
                    brush = Brush.linearGradient(
                        0.00f to Color(0xFF080B10),
                        0.42f to Color(0xFF0D1119),
                        0.82f to Color(0xFF121823),
                        1.00f to Color(0xFF171E2C),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    )
                )

                // Subtle fine grain on deep recessed floor so it remains genuinely metallic
                drawPath(path = outerPath, brush = brushedShader, alpha = 0.22f)

                // Optional anodized cavity tint for negative/alert seals (preserving deep contrast)
                when (accent) {
                    SteelAccent.CRIMSON -> {
                        drawPath(
                            path = outerPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(Color(0x21A82234), Color.Transparent),
                                startY = 0f,
                                endY = 20.dp.toPx().coerceAtMost(size.height * 0.45f)
                            )
                        )
                    }
                    SteelAccent.AMBER -> {
                        drawPath(
                            path = outerPath,
                            brush = Brush.verticalGradient(
                                colors = listOf(Color(0x18A66E12), Color.Transparent),
                                startY = 0f,
                                endY = 18.dp.toPx().coerceAtMost(size.height * 0.42f)
                            )
                        )
                    }
                    else -> Unit
                }

                // LAYER 2: Deep overhanging top cast shadow aligned with top-left studio key light
                drawPath(
                    path = outerPath,
                    brush = Brush.verticalGradient(
                        0.00f to Color(0xF2020306),
                        0.30f to Color(0x9404060A),
                        0.66f to Color(0x2E06080D),
                        1.00f to Color.Transparent,
                        startY = 0f,
                        endY = 16.dp.toPx().coerceAtMost(size.height * 0.60f)
                    )
                )

                if (pressFraction > 0.01f) {
                    drawPath(
                        path = outerPath,
                        color = Color(0xFF000000).copy(alpha = 0.16f * pressFraction)
                    )
                }

                // LAYER 3: Directional inner wall cast shadows (deeper on left under top-left light, subtle ambient on right)
                val leftShadowW = 12.dp.toPx().coerceAtMost(size.width * 0.22f)
                val rightShadowW = 6.dp.toPx().coerceAtMost(size.width * 0.12f)
                drawPath(
                    path = outerPath,
                    brush = Brush.horizontalGradient(
                        0.00f to Color(0xB8030407),
                        0.46f to Color(0x4005070B),
                        1.00f to Color.Transparent,
                        startX = 0f,
                        endX = leftShadowW
                    )
                )
                drawPath(
                    path = outerPath,
                    brush = Brush.horizontalGradient(
                        0.00f to Color.Transparent,
                        1.00f to Color(0x32030407),
                        startX = size.width - rightShadowW,
                        endX = size.width
                    )
                )

                // LAYER 4: Crisp dark top-left physical step-down ledge
                drawPath(
                    path = buildTopLeftHighlightPath(size.width, size.height, cPx, insetPx = 1.1.dp.toPx()),
                    color = Color(0xEC020305),
                    style = Stroke(width = 1.8.dp.toPx(), join = StrokeJoin.Miter)
                )

                // LAYER 5: Soft bounce light inside the illuminated lower-right cavity wall
                drawPath(
                    path = outerPath,
                    brush = Brush.linearGradient(
                        0.00f to Color.Transparent,
                        0.68f to Color.Transparent,
                        1.00f to Color(0x1ECBD9F0),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    )
                )

                // LAYER 6: Sharp illuminated bottom-right metallic catch-light lip (top-left light cue)
                drawPath(
                    path = buildBottomRightCatchLightPath(size.width, size.height, cPx, insetPx = 0.85.dp.toPx()),
                    brush = Brush.linearGradient(
                        0.00f to Color(0x4A7587A3),
                        0.55f to Color(0x988294B2),
                        1.00f to Color(0xD48FA2C2),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    ),
                    style = Stroke(width = 1.3.dp.toPx(), join = StrokeJoin.Miter)
                )

                // LAYER 7: Sleek 1.05.dp inverted milled perimeter seam (dark top-left -> illuminated bottom-right)
                drawPath(
                    path = rimPath,
                    brush = Brush.linearGradient(
                        0.00f to Color(0xF2030407),
                        0.38f to Color(0xFF151C27),
                        0.76f to Color(0xFF435066),
                        1.00f to Color(0xFF6E809C),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    ),
                    style = Stroke(width = 1.05.dp.toPx(), join = StrokeJoin.Miter)
                )

                // Upper anodized chamfer inlay seal for CRIMSON / AMBER / subtle EMERALD / CYAN
                when (accent) {
                    SteelAccent.CRIMSON -> {
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.05.dp.toPx()),
                            color = Color(0xFFD14A59).copy(alpha = 0.82f),
                            style = Stroke(width = 1.4.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.AMBER -> {
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.05.dp.toPx()),
                            color = Color(0xFFD69A32).copy(alpha = 0.74f),
                            style = Stroke(width = 1.25.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.EMERALD -> {
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.05.dp.toPx()),
                            color = Color(0xFF2FA86E).copy(alpha = 0.30f),
                            style = Stroke(width = 0.8.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.CYAN -> {
                        drawPath(
                            path = buildTopEdgeHighlightPath(size.width, cPx, insetPx = 1.05.dp.toPx()),
                            color = Color(0xFF42A8CC).copy(alpha = 0.28f),
                            style = Stroke(width = 0.8.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }
                    SteelAccent.NONE -> Unit
                }

                // LAYER 8: Recessed content
                drawContent()
            }
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}

private data class Button3DPalette(
    val faceTop: Color,
    val faceMid: Color,
    val faceBottom: Color,
    val pressedTop: Color,
    val pressedBottom: Color,
    val skirtEdge: Color,
    val skirtCenter: Color,
    val topHighlight: Color,
    val rimTop: Color,
    val rimMid: Color,
    val rimBottom: Color,
    val contentColor: Color,
    val rippleColor: Color
)

/**
 * 3. RECONSTRUCTED HIGH-RELIEF CHAMFERED BUTTON ("Botão 3D Chanfrado, Alto-Relevo Real e Cores Vivas")
 *
 * - Symmetrical 4-corner CNC chamfers (`CutCornerShape(7.dp)`), ZERO rounded corners, ZERO thick border
 * - 100% laser-straight alignment via strictly vertical overhead lighting (`offsetX = 0f`)
 * - Unmistakable, pronounced physical 3D keycap elevation:
 *   * Real 4.dp vertical physical metallic extrusion skirt beneath the button face + grounded shadow
 *   * Vivid brushed anodized metal colors for Receita (Emerald) and Despesa (Crimson), plus high-contrast
 *     machined gunmetal steel for Transferência / Neutral
 *   * Razor-sharp 1.3.dp top specular highlight + sleek 1.dp machined rim
 *   * Tactile physical press: keycap physically depresses 3.2.dp straight downward, collapsing skirt & shadow
 * - Preserves full 48.dp minimum accessible touch target and single-line centered label
 */
@Composable
fun BrushedSteelButton3D(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    tone: FinancialTone = FinancialTone.NEUTRAL,
    enabled: Boolean = true
) {
    val brushedShader = rememberDarkBrushedSteelShader()
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val activePressed = isPressed && enabled

    val palette = remember(tone) {
        when (tone) {
            FinancialTone.POSITIVE -> Button3DPalette(
                faceTop = Color(0xFF22A866),
                faceMid = Color(0xFF18844E),
                faceBottom = Color(0xFF116139),
                pressedTop = Color(0xFF13683E),
                pressedBottom = Color(0xFF197D4B),
                skirtEdge = Color(0xFF072B19),
                skirtCenter = Color(0xFF0B3E24),
                topHighlight = Color(0xCC80FFBF),
                rimTop = Color(0xFF66F5AE),
                rimMid = Color(0xFF1F9258),
                rimBottom = Color(0xFF0B3D24),
                contentColor = Color(0xFFF4FFF9),
                rippleColor = Color(0x6680FFBF)
            )
            FinancialTone.NEGATIVE -> Button3DPalette(
                faceTop = Color(0xFFDD3549),
                faceMid = Color(0xFFB72436),
                faceBottom = Color(0xFF8B1827),
                pressedTop = Color(0xFF931B2A),
                pressedBottom = Color(0xFFB02334),
                skirtEdge = Color(0xFF420911),
                skirtCenter = Color(0xFF5D0F1A),
                topHighlight = Color(0xCCFF9AA6),
                rimTop = Color(0xFFFF7D8D),
                rimMid = Color(0xFFC22B3D),
                rimBottom = Color(0xFF590D17),
                contentColor = Color(0xFFFFF5F6),
                rippleColor = Color(0x66FF9AA6)
            )
            FinancialTone.TELEMETRY -> Button3DPalette(
                faceTop = Color(0xFF1F8DB5),
                faceMid = Color(0xFF166D8E),
                faceBottom = Color(0xFF0E4F68),
                pressedTop = Color(0xFF10546E),
                pressedBottom = Color(0xFF166988),
                skirtEdge = Color(0xFF062533),
                skirtCenter = Color(0xFF09364A),
                topHighlight = Color(0xCC85E6FF),
                rimTop = Color(0xFF6CD9FA),
                rimMid = Color(0xFF1D7CA0),
                rimBottom = Color(0xFF09364A),
                contentColor = Color(0xFFF2FCFF),
                rippleColor = Color(0x6685E6FF)
            )
            FinancialTone.WARNING -> Button3DPalette(
                faceTop = Color(0xFFCA851B),
                faceMid = Color(0xFFA36811),
                faceBottom = Color(0xFF7B4C0A),
                pressedTop = Color(0xFF82510B),
                pressedBottom = Color(0xFF9E6410),
                skirtEdge = Color(0xFF3B2304),
                skirtCenter = Color(0xFF543306),
                topHighlight = Color(0xCCFFD78A),
                rimTop = Color(0xFFFFC966),
                rimMid = Color(0xFFB07215),
                rimBottom = Color(0xFF4D2E05),
                contentColor = Color(0xFFFFFBF2),
                rippleColor = Color(0x66FFD78A)
            )
            FinancialTone.NEUTRAL -> Button3DPalette(
                faceTop = Color(0xFF465165),
                faceMid = Color(0xFF333C4D),
                faceBottom = Color(0xFF242B38),
                pressedTop = Color(0xFF212733),
                pressedBottom = Color(0xFF2A3240),
                skirtEdge = Color(0xFF0E121A),
                skirtCenter = Color(0xFF171D28),
                topHighlight = Color(0xB8B5C6E0),
                rimTop = Color(0xFF8C9DB8),
                rimMid = Color(0xFF49556B),
                rimBottom = Color(0xFF171C26),
                contentColor = Color(0xFFF3F6FC),
                rippleColor = Color(0x55DCE7F7)
            )
        }
    }

    val skirtYDp by animateDpAsState(
        targetValue = when {
            !enabled -> 1.dp
            activePressed -> 0.5.dp
            else -> 3.8.dp
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "btn3d_skirt_y"
    )
    val skirtXDp by animateDpAsState(
        targetValue = when {
            !enabled -> 0.5.dp
            activePressed -> 0.3.dp
            else -> 2.0.dp
        },
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "btn3d_skirt_x"
    )
    val pressTranslateY by animateDpAsState(
        targetValue = if (activePressed) 3.0.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "btn3d_press_y"
    )
    val pressTranslateX by animateDpAsState(
        targetValue = if (activePressed) 1.5.dp else 0.dp,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = Spring.StiffnessMediumLow),
        label = "btn3d_press_x"
    )

    val chamfer = 7.dp
    val shape = symmetricalChamferShape(chamfer)

    // Reserve clean room on right + bottom for the directional 3D extrusion & bottom-right shadow
    Box(
        propagateMinConstraints = true,
        modifier = modifier
            .padding(end = 5.dp, bottom = 7.dp)
            .graphicsLayer {
                alpha = if (enabled) 1f else 0.46f
            }
            .drawBehind {
                if (enabled) {
                    drawCenteredChamferExtrusionAndShadow(
                        width = size.width,
                        height = size.height,
                        chamferPx = chamfer.toPx(),
                        skirtOffsetXPx = skirtXDp.toPx(),
                        skirtHeightPx = skirtYDp.toPx(),
                        skirtColorLeftRight = palette.skirtEdge,
                        skirtColorCenter = palette.skirtCenter,
                        shadowOffsetXPx = if (activePressed) 0.9.dp.toPx() else 2.8.dp.toPx(),
                        shadowDepthPx = if (activePressed) 1.4.dp.toPx() else 4.0.dp.toPx(),
                        ambientAlpha = if (activePressed) 0.26f else 0.54f,
                        contactAlpha = if (activePressed) 0.10f else 0.15f
                    )
                }
            }
    ) {
        Box(
            contentAlignment = Alignment.Center,
            modifier = Modifier
                .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                .graphicsLayer {
                    translationX = pressTranslateX.toPx()
                    translationY = pressTranslateY.toPx()
                }
                .clip(shape)
                .clickable(
                    enabled = enabled,
                    interactionSource = interactionSource,
                    indication = ripple(color = palette.rippleColor),
                    onClick = {
                        haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                        onClick()
                    }
                )
                .drawWithContent {
                    val cPx = chamfer.toPx()
                    val outerPath = buildSymmetricalChamferPath(size.width, size.height, cPx)
                    val strokeHalf = 0.55.dp.toPx()
                    val rimPath = buildSymmetricalChamferPath(size.width, size.height, cPx, insetPx = strokeHalf)

                    // LAYER 1: Vivid brushed anodized-metal face with top-left -> bottom-right studio light
                    drawPath(
                        path = outerPath,
                        brush = if (activePressed) {
                            Brush.linearGradient(
                                colors = listOf(palette.pressedTop, palette.pressedBottom),
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height)
                            )
                        } else {
                            Brush.linearGradient(
                                0.00f to palette.faceTop,
                                0.42f to palette.faceMid,
                                1.00f to palette.faceBottom,
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height)
                            )
                        }
                    )

                    // LAYER 2: Horizontal brushed-metal micro-grain
                    drawPath(path = outerPath, brush = brushedShader, alpha = 0.48f)

                    // LAYER 3: Controlled directional top-left corner studio illumination
                    if (!activePressed) {
                        drawPath(
                            path = outerPath,
                            brush = Brush.radialGradient(
                                0.00f to Color(0x3DFFFFFF),
                                0.42f to Color(0x12FFFFFF),
                                0.78f to Color.Transparent,
                                center = Offset(size.width * 0.08f, size.height * 0.06f),
                                radius = maxOf(size.width, size.height) * 0.78f
                            )
                        )
                        // Soft shading toward bottom-right corner
                        drawPath(
                            path = outerPath,
                            brush = Brush.linearGradient(
                                0.00f to Color.Transparent,
                                0.60f to Color.Transparent,
                                1.00f to Color(0x2E000000),
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height)
                            )
                        )
                    } else {
                        drawPath(
                            path = outerPath,
                            brush = Brush.linearGradient(
                                colors = listOf(Color(0x6E000000), Color.Transparent),
                                start = Offset(0f, 0f),
                                end = Offset(size.width * 0.35f, size.height * 0.65f)
                            )
                        )
                    }

                    // LAYER 4: Razor-sharp top-left corner & edge catch-light highlight (thin, zero thick border!)
                    if (!activePressed && enabled) {
                        drawPath(
                            path = buildTopLeftHighlightPath(size.width, size.height, cPx, insetPx = 1.dp.toPx()),
                            brush = Brush.linearGradient(
                                0.00f to palette.topHighlight,
                                0.48f to palette.topHighlight.copy(alpha = 0.65f),
                                1.00f to palette.topHighlight.copy(alpha = 0.14f),
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height)
                            ),
                            style = Stroke(width = 1.35.dp.toPx(), join = StrokeJoin.Miter)
                        )
                    }

                    // LAYER 5: Sleek 1.dp machined metallic perimeter rim (lit top-left -> shaded bottom-right)
                    drawPath(
                        path = rimPath,
                        brush = if (activePressed) {
                            Brush.linearGradient(
                                colors = listOf(palette.rimBottom, palette.rimMid, palette.rimTop),
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height)
                            )
                        } else {
                            Brush.linearGradient(
                                0.00f to palette.rimTop,
                                0.48f to palette.rimMid,
                                1.00f to palette.rimBottom,
                                start = Offset(0f, 0f),
                                end = Offset(size.width, size.height)
                            )
                        },
                        style = Stroke(width = 1.05.dp.toPx(), join = StrokeJoin.Miter)
                    )

                    // LAYER 6: Centered icon & bold label
                    drawContent()
                }
                .padding(horizontal = 12.dp, vertical = 11.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.Center
            ) {
                if (icon != null) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = palette.contentColor,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Button3DCrispLabel(
                    text = text,
                    color = palette.contentColor
                )
            }
        }
    }
}

@Composable
private fun Button3DCrispLabel(
    text: String,
    color: Color
) {
    val style = MaterialTheme.typography.labelLarge
    val baseSp = if (style.fontSize.isSpecified) style.fontSize else 14.sp
    var scaledSp by remember(text, baseSp) { mutableStateOf(baseSp) }

    Text(
        text = text,
        color = color,
        style = style.copy(fontSize = scaledSp, fontWeight = FontWeight.Bold),
        maxLines = 1,
        softWrap = false,
        overflow = TextOverflow.Ellipsis,
        textAlign = TextAlign.Center,
        onTextLayout = { result ->
            if (result.didOverflowWidth && scaledSp.value > 10.5f) {
                scaledSp = (scaledSp.value * 0.92f).coerceAtLeast(10.5f).sp
            }
        }
    )
}

/**
 * Symmetrical 3D Chamfered Dark Brushed Steel selector chip matching [BrushedSteelButton3D].
 * - Symmetrical 4-corner `CutCornerShape(5.dp)` with sleek 1.dp machined rim (zero thick border)
 * - Normal state: clearly raised brushed-steel key with top-left illumination & bottom-right shadow
 * - Selected / Pressed state: deeply recessed machined slot with crisp bottom accent bar
 * - Preserves full 48.dp accessible touch target via [minimumInteractiveComponentSize]
 */
@Composable
fun BrushedSteelChip3D(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = LocalVexFinColors.current.incomeGreen
) {
    val colors = LocalVexFinColors.current
    val brushedShader = rememberDarkBrushedSteelShader()
    val haptic = LocalHapticFeedback.current
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val chamfer = 5.dp
    val shape = symmetricalChamferShape(chamfer)
    val sunken = selected || isPressed

    val sinkFraction by animateFloatAsState(
        targetValue = if (sunken) 1f else 0f,
        animationSpec = tween(durationMillis = 380, easing = FastOutSlowInEasing),
        label = "chip3d_sink"
    )
    val accentBarProgress by animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(durationMillis = 440, easing = FastOutSlowInEasing),
        label = "chip3d_accent_bar"
    )

    val targetLabelColor = when {
        selected -> when (accentColor) {
            colors.expenseRed -> colors.expenseRedBright
            colors.warningAmber -> colors.warningAmber
            colors.telemetryCyan -> colors.telemetryCyan
            colors.incomeGreen -> colors.incomeGreenBright
            else -> colors.textPrimary
        }
        else -> colors.textSecondary
    }
    val labelColor by animateColorAsState(
        targetValue = targetLabelColor,
        animationSpec = tween(durationMillis = 360, easing = FastOutSlowInEasing),
        label = "chip3d_label_color"
    )

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .padding(end = 3.5.dp, bottom = 4.5.dp)
            .defaultMinSize(minWidth = 48.dp, minHeight = 40.dp)
            .drawBehind {
                val liftFactor = (1f - sinkFraction).coerceIn(0f, 1f)
                if (liftFactor > 0.02f) {
                    drawCenteredChamferExtrusionAndShadow(
                        width = size.width,
                        height = size.height,
                        chamferPx = chamfer.toPx(),
                        skirtOffsetXPx = 1.3.dp.toPx() * liftFactor,
                        skirtHeightPx = 2.4.dp.toPx() * liftFactor,
                        skirtColorLeftRight = Color(0xFF0E1219),
                        skirtColorCenter = Color(0xFF171D28),
                        shadowOffsetXPx = 2.0.dp.toPx() * liftFactor,
                        shadowDepthPx = 2.9.dp.toPx() * liftFactor,
                        ambientAlpha = 0.44f * liftFactor,
                        contactAlpha = 0.12f * liftFactor
                    )
                }
            }
            .graphicsLayer {
                translationX = 1.0.dp.toPx() * sinkFraction
                translationY = 2.0.dp.toPx() * sinkFraction
                val scale = 1f - 0.012f * sinkFraction
                scaleX = scale
                scaleY = scale
            }
            .clip(shape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(color = accentColor.copy(alpha = 0.30f)),
                onClick = {
                    haptic.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                    onClick()
                }
            )
            .drawWithContent {
                val cPx = chamfer.toPx()
                val outerPath = buildSymmetricalChamferPath(size.width, size.height, cPx)
                val strokeHalf = 0.5.dp.toPx()
                val rimPath = buildSymmetricalChamferPath(size.width, size.height, cPx, insetPx = strokeHalf)

                // Raised face -> smoothly transitions to recessed dark cavity
                drawPath(
                    path = outerPath,
                    brush = Brush.linearGradient(
                        colors = listOf(Color(0xFF3E485B), Color(0xFF2A3240), Color(0xFF1E242F)),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    ),
                    alpha = (1f - sinkFraction).coerceIn(0f, 1f)
                )
                if (sinkFraction > 0.01f) {
                    drawPath(
                        path = outerPath,
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0xFF0B0E15), Color(0xFF131823)),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        alpha = sinkFraction
                    )
                }

                drawPath(path = outerPath, brush = brushedShader, alpha = 0.46f)

                if (sinkFraction > 0.05f) {
                    drawPath(
                        path = outerPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(Color(0x9904060A), Color.Transparent),
                            startY = 0f,
                            endY = 9.dp.toPx()
                        ),
                        alpha = sinkFraction
                    )
                }
                if (sinkFraction < 0.95f) {
                    drawPath(
                        path = buildTopLeftHighlightPath(size.width, size.height, cPx, insetPx = 0.9.dp.toPx()),
                        brush = Brush.linearGradient(
                            colors = listOf(Color(0x8CE6F0FC), Color(0x1ADCE7F7)),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        alpha = 1f - sinkFraction,
                        style = Stroke(width = 1.05.dp.toPx(), join = StrokeJoin.Miter)
                    )
                }

                if (accentBarProgress > 0.02f) {
                    drawPath(path = outerPath, color = accentColor.copy(alpha = 0.12f * accentBarProgress))
                    val totalSpan = (size.width - (cPx + 2.dp.toPx()) * 2f).coerceAtLeast(4f)
                    val halfSpan = (totalSpan * 0.5f) * accentBarProgress
                    val midX = size.width * 0.5f
                    drawLine(
                        color = accentColor.copy(alpha = 0.92f * accentBarProgress),
                        start = Offset(midX - halfSpan, size.height - 2.dp.toPx()),
                        end = Offset(midX + halfSpan, size.height - 2.dp.toPx()),
                        strokeWidth = 2.dp.toPx()
                    )
                }

                // Sleek 1.dp symmetrical perimeter rim (top-left lit -> bottom-right shaded)
                if (sinkFraction < 0.99f) {
                    drawPath(
                        path = rimPath,
                        brush = Brush.linearGradient(
                            0.00f to Color(0xFF7D8DA6),
                            0.45f to Color(0xFF3B4557),
                            1.00f to Color(0xFF151A23),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        alpha = 1f - sinkFraction,
                        style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Miter)
                    )
                }
                if (sinkFraction > 0.01f) {
                    drawPath(
                        path = rimPath,
                        brush = Brush.linearGradient(
                            0.00f to Color(0xE005070B),
                            0.55f to Color(0xFF222936),
                            1.00f to Color(0xFF5D6C84),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        alpha = sinkFraction,
                        style = Stroke(width = 1.dp.toPx(), join = StrokeJoin.Miter)
                    )
                }

                drawContent()
            }
            .padding(horizontal = 13.dp, vertical = 9.dp)
    ) {
        EngravedLabel(
            text = label,
            style = MaterialTheme.typography.labelMedium.copy(fontWeight = FontWeight.Bold),
            color = labelColor,
            maxLines = 1,
            textAlign = TextAlign.Center,
            autoSize = true,
            minAutoSizeSp = 10.sp
        )
    }
}

/**
 * 3D Machined Brushed-Steel Gauge Bar inside a Recessed Milled Channel Track (zero neon).
 * Used for Financial Health Score & Credit Card Limit Utilization with smooth perceptible fill
 * and an optional one-shot subtle metallic specular glint sweep.
 */
@Composable
fun BrushedSteelGaugeBar3D(
    progress: Float,
    barColor: Color,
    modifier: Modifier = Modifier,
    height: Dp = 12.dp,
    shimmerTriggerKey: Any? = null
) {
    val (hasEnteredViewport, viewportModifier) = rememberViewportEntry()
    val clampedTarget = if (hasEnteredViewport) progress.coerceIn(0f, 1f) else 0f
    val animatedFill by animateFloatAsState(
        targetValue = clampedTarget,
        animationSpec = tween(durationMillis = 1050, easing = FastOutSlowInEasing),
        label = "gauge3d_fill"
    )
    val animatedTint by animateColorAsState(
        targetValue = barColor,
        animationSpec = tween(durationMillis = 600, easing = FastOutSlowInEasing),
        label = "gauge3d_tint"
    )
    val sheenSweep = remember { Animatable(0f) }

    LaunchedEffect(hasEnteredViewport, shimmerTriggerKey) {
        if (hasEnteredViewport && shimmerTriggerKey != null) {
            sheenSweep.snapTo(0f)
            sheenSweep.animateTo(
                targetValue = 1f,
                animationSpec = tween(durationMillis = 950, easing = FastOutSlowInEasing)
            )
            sheenSweep.snapTo(0f)
        }
    }

    Canvas(
        modifier = modifier
            .then(viewportModifier)
            .fillMaxWidth()
            .height(height)
    ) {
        val trackCorner = CornerRadius(4.dp.toPx(), 4.dp.toPx())

        // 1. Recessed milled channel floor
        drawRoundRect(
            brush = Brush.verticalGradient(
                colors = listOf(Color(0xFF0A0D14), Color(0xFF161C28)),
                startY = 0f,
                endY = size.height
            ),
            size = size,
            cornerRadius = trackCorner
        )
        // Inner milled top cast shadow & bottom metallic catch-light
        drawLine(
            color = Color(0xAA020306),
            start = Offset(2.dp.toPx(), 0.7.dp.toPx()),
            end = Offset(size.width - 2.dp.toPx(), 0.7.dp.toPx()),
            strokeWidth = 1.dp.toPx()
        )
        drawLine(
            color = Color(0x2E8FA2C2),
            start = Offset(2.dp.toPx(), size.height - 0.5.dp.toPx()),
            end = Offset(size.width - 2.dp.toPx(), size.height - 0.5.dp.toPx()),
            strokeWidth = 0.75.dp.toPx()
        )

        // Subtle machined scale ticks (25% / 50% / 75%)
        for (tick in 1..3) {
            val tx = size.width * (tick / 4f)
            drawLine(
                color = Color(0x2A8894A8),
                start = Offset(tx, 1.5.dp.toPx()),
                end = Offset(tx, size.height - 1.5.dp.toPx()),
                strokeWidth = 0.75.dp.toPx()
            )
        }

        if (animatedFill > 0.005f) {
            val barW = (size.width * animatedFill).coerceAtLeast(8.dp.toPx())
            val insetY = 1.3.dp.toPx()
            val barH = (size.height - insetY * 2f).coerceAtLeast(3f)
            val bevelH = (barH * 0.30f).coerceAtLeast(1.6.dp.toPx())
            val barCorner = CornerRadius(3.dp.toPx(), 3.dp.toPx())
            val topTint = Color(
                red = (animatedTint.red + (1f - animatedTint.red) * 0.28f).coerceIn(0f, 1f),
                green = (animatedTint.green + (1f - animatedTint.green) * 0.28f).coerceIn(0f, 1f),
                blue = (animatedTint.blue + (1f - animatedTint.blue) * 0.28f).coerceIn(0f, 1f),
                alpha = 1f
            )
            val deepTint = Color(
                red = (animatedTint.red * 0.66f).coerceIn(0f, 1f),
                green = (animatedTint.green * 0.66f).coerceIn(0f, 1f),
                blue = (animatedTint.blue * 0.66f).coerceIn(0f, 1f),
                alpha = 1f
            )

            // Grounded shadow beneath 3D brushed ingot
            drawRoundRect(
                color = Color(0x66020408),
                topLeft = Offset(1.dp.toPx(), insetY + 1.3.dp.toPx()),
                size = Size(barW, barH),
                cornerRadius = barCorner
            )

            // Raised brushed-metal bar body
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(topTint, animatedTint, deepTint),
                    startY = insetY,
                    endY = insetY + barH
                ),
                topLeft = Offset(0f, insetY),
                size = Size(barW, barH),
                cornerRadius = barCorner
            )

            // Upper machined chamfer highlight edge
            drawRoundRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color(0x52FFFFFF), Color.Transparent),
                    startY = insetY,
                    endY = insetY + bevelH
                ),
                topLeft = Offset(0f, insetY),
                size = Size(barW, bevelH),
                cornerRadius = CornerRadius(2.dp.toPx(), 2.dp.toPx())
            )

            // Subtle crisp metallic reflection sweep (non-neon) when triggered
            val sweep = sheenSweep.value
            if (sweep > 0.01f && sweep < 0.99f && barW > 12f) {
                val bandHalf = (barW * 0.24f).coerceIn(10.dp.toPx(), 34.dp.toPx())
                val center = (barW + bandHalf * 2f) * sweep - bandHalf
                val bandLeft = (center - bandHalf).coerceIn(0f, barW)
                val bandRight = (center + bandHalf).coerceIn(0f, barW)
                if (bandRight - bandLeft > 1.5f) {
                    val barClipPath = Path().apply {
                        addRoundRect(
                            androidx.compose.ui.geometry.RoundRect(
                                left = 0f,
                                top = insetY,
                                right = barW,
                                bottom = insetY + barH,
                                cornerRadius = barCorner
                            )
                        )
                    }
                    clipPath(barClipPath) {
                        drawRect(
                            brush = Brush.horizontalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    Color(0x36F0F6FF),
                                    Color.Transparent
                                ),
                                startX = bandLeft,
                                endX = bandRight
                            ),
                            topLeft = Offset(bandLeft, insetY),
                            size = Size(bandRight - bandLeft, barH)
                        )
                    }
                }
            }
        }
    }
}

/**
 * Recessed machined horizontal seam divider across a dark brushed-steel card.
 */
@Composable
fun BrushedSteelDivider3D(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.dp)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xCC06080C),
                        Color(0x48A4B3C8)
                    )
                )
            )
    )
}
