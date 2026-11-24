package com.example.ui.components

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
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
 * Signature VexFin High-Relief 3D Floating Brushed-Steel Metallic Plaque ("Alto-Relevo").
 *
 * Pronounced physical CNC-machined 3D construction:
 * 1. Deep multi-stage floating cast shadow + physical 5dp extruded underside slab thickness
 * 2. High-contrast directional brushed-steel body gradient + tactile horizontal metal grain
 * 3. Double-step machined chamfer bevel (intense bright top-left specular chrome rim -> deep pitch-black bottom-right undercut)
 * 4. Diagonal studio reflection sheen + lateral rim illumination + optional semantic LED edge strip
 */
@Composable
fun MetallicSteelCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 20.dp,
    accent: SteelAccent = SteelAccent.NONE,
    selected: Boolean = false,
    elevated: Boolean = true,
    contentPadding: PaddingValues = PaddingValues(16.dp),
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalVexFinColors.current
    val grainBrush = rememberBrushedSteelGrainBrush()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()

    val scale by animateFloatAsState(
        targetValue = when {
            isPressed -> 0.982f
            selected -> 1.014f
            else -> 1f
        },
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow, dampingRatio = Spring.DampingRatioMediumBouncy),
        label = "steel_card_scale"
    )

    val shadowDepth by animateDpAsState(
        targetValue = when {
            isPressed -> 3.dp
            selected -> 14.dp
            elevated -> 10.dp
            else -> 6.dp
        },
        animationSpec = spring(stiffness = Spring.StiffnessMedium),
        label = "steel_card_shadow"
    )

    @Suppress("UNUSED_VARIABLE")
    val unusedAccent = accent
    val shape = RoundedCornerShape(cornerRadius)

    // Outer container reserves clean space for the 3D machined steel billet underside without any black backdrop
    Box(
        modifier = modifier.padding(bottom = 6.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .graphicsLayer {
                    scaleX = scale
                    scaleY = scale
                }
                // Pure machined 3D extruded steel billet thickness (ZERO black background rectangles behind the card)
                .drawBehind {
                    val radiusPx = cornerRadius.toPx()
                    val slabHeightPx = if (isPressed) 2.5.dp.toPx() else 5.5.dp.toPx()

                    // Sculpted lower brushed-steel billet wall directly beneath the raised face
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0xFF475366),
                                Color(0xFF2A313E),
                                Color(0xFF1A2029)
                            )
                        ),
                        topLeft = Offset(0.8.dp.toPx(), slabHeightPx),
                        size = Size(size.width - 1.6.dp.toPx(), size.height),
                        cornerRadius = CornerRadius(radiusPx)
                    )
                    // Crisp metallic chamfer edge along the bottom of the extruded billet wall
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0x66A8B8CE),
                                Color(0x383E4A5C),
                                Color(0x66121720)
                            ),
                            start = Offset(0f, size.height),
                            end = Offset(size.width, size.height + slabHeightPx)
                        ),
                        topLeft = Offset(0.8.dp.toPx(), slabHeightPx),
                        size = Size(size.width - 1.6.dp.toPx(), size.height),
                        cornerRadius = CornerRadius(radiusPx),
                        style = Stroke(width = 1.dp.toPx())
                    )
                }
                .shadow(
                    elevation = shadowDepth,
                    shape = shape,
                    clip = false,
                    ambientColor = Color(0x26000000),
                    spotColor = Color(0x42000000)
                )
                .clip(shape)
                .then(
                    if (onClick != null) {
                        Modifier.clickable(
                            interactionSource = interactionSource,
                            indication = ripple(color = colors.steelHighlight),
                            onClick = onClick
                        )
                    } else {
                        Modifier
                    }
                )
                .drawWithContent {
                    val radiusPx = cornerRadius.toPx()

                    // 1. Global dark-titanium brushed-steel plate gradient driven by centralized theme tokens
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                colors.steelLight,
                                colors.steelMid,
                                colors.steelSheenMid,
                                colors.steelCore,
                                colors.steelDark
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width * 0.85f, size.height)
                        ),
                        cornerRadius = CornerRadius(radiusPx)
                    )

                    // 2. Tactile horizontal brushed-steel micro-grain texture (crisp against dark brushed steel)
                    drawRoundRect(
                        brush = grainBrush,
                        cornerRadius = CornerRadius(radiusPx),
                        alpha = 0.84f
                    )

                    // 3. Sculpted diagonal studio reflection sheen across dark machined steel crown
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0x22E4EEFC),
                                Color(0x0EC8D6EB),
                                Color.Transparent,
                                Color(0x0BBDCCE3),
                                Color.Transparent
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width * 0.85f, size.height * 0.9f)
                        ),
                        cornerRadius = CornerRadius(radiusPx)
                    )

                    // 4. Pronounced 3D crown-to-shoulder vertical volume shading
                    drawRoundRect(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color(0x1CFFFFFF),
                                Color.Transparent,
                                Color(0x68010204)
                            )
                        ),
                        cornerRadius = CornerRadius(radiusPx)
                    )

                    // 5. Lateral left-side neutral metallic illumination reinforcing high-relief thickness
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                colors.steelHighlight.copy(alpha = 0.13f),
                                Color.Transparent
                            ),
                            startX = 0f,
                            endX = size.width * 0.28f
                        ),
                        cornerRadius = CornerRadius(radiusPx)
                    )

                    // 6. Render children content above the steel surface
                    drawContent()

                    // 7. THICK OUTER 3D CHAMFER BEVEL (Strictly neutral chrome specular top-left rim -> pitch-black bottom-right undercut)
                    val borderTopColor = if (selected) {
                        Color(0xFFEEF4FF).copy(alpha = 0.92f)
                    } else {
                        Color(0xFFD2DEF0).copy(alpha = 0.84f)
                    }
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                borderTopColor,
                                Color(0xFF556173).copy(alpha = 0.62f),
                                Color(0xFF0A0D12).copy(alpha = 0.96f),
                                Color(0xFF010203).copy(alpha = 0.99f)
                            ),
                            start = Offset(0f, 0f),
                            end = Offset(size.width, size.height)
                        ),
                        cornerRadius = CornerRadius(radiusPx),
                        style = Stroke(width = 3.2.dp.toPx())
                    )

                    // 8. INNER SECONDARY BEVEL STEP (CNC machined billet metal terrace highlight)
                    val innerInset = 3.4.dp.toPx()
                    drawRoundRect(
                        brush = Brush.linearGradient(
                            colors = listOf(
                                Color(0x6CEAF3FF),
                                Color.Transparent,
                                Color(0x70000000)
                            ),
                            start = Offset(innerInset, innerInset),
                            end = Offset(size.width - innerInset, size.height - innerInset)
                        ),
                        topLeft = Offset(innerInset, innerInset),
                        size = Size(size.width - innerInset * 2, size.height - innerInset * 2),
                        cornerRadius = CornerRadius((radiusPx - innerInset).coerceAtLeast(4f)),
                        style = Stroke(width = 1.2.dp.toPx())
                    )

                    // 9. Crisp top neutral chrome specular rim highlight
                    drawLine(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0xCCFFFFFF),
                                Color(0x88E2ECFA),
                                Color.Transparent
                            )
                        ),
                        start = Offset(radiusPx * 0.52f, 2.0.dp.toPx()),
                        end = Offset(size.width - radiusPx * 0.52f, 2.0.dp.toPx()),
                        strokeWidth = 2.0.dp.toPx()
                    )

                    // 10. Crisp left vertical neutral specular rim highlight completing top-left 3D edge lighting
                    drawLine(
                        brush = Brush.verticalGradient(
                            colors = listOf(
                                Color.Transparent,
                                Color(0x88EDF4FF),
                                Color(0x36DCE7F7),
                                Color.Transparent
                            )
                        ),
                        start = Offset(2.0.dp.toPx(), radiusPx * 0.55f),
                        end = Offset(2.0.dp.toPx(), size.height * 0.68f),
                        strokeWidth = 1.4.dp.toPx()
                    )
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
}

/**
 * Tactile high-relief machined metallic switch button with pronounced 3D thickness,
 * specular chrome bevel, 48dp minimum touch target, and spring depression animation.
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
    val colors = LocalVexFinColors.current
    val grainBrush = rememberBrushedSteelGrainBrush()
    val interactionSource = remember { MutableInteractionSource() }
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (isPressed && enabled) 0.96f else 1f,
        animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
        label = "metallic_btn_scale"
    )

    val accentColor = when (tone) {
        FinancialTone.POSITIVE -> colors.incomeGreen
        FinancialTone.NEGATIVE -> colors.expenseRed
        FinancialTone.WARNING -> colors.warningAmber
        FinancialTone.TELEMETRY -> colors.telemetryCyan
        FinancialTone.NEUTRAL -> colors.steelHighlight
    }

    val shape = RoundedCornerShape(14.dp)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minWidth = 48.dp, minHeight = 50.dp)
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
                alpha = if (enabled) 1f else 0.45f
            }
            .drawBehind {
                val r = 14.dp.toPx()
                // Raised machined steel switch underside thickness (no black backdrop box)
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(Color(0xFF3D4758), Color(0xFF1D232E))
                    ),
                    topLeft = Offset(0.5.dp.toPx(), if (isPressed) 1.dp.toPx() else 3.dp.toPx()),
                    size = Size(size.width - 1.dp.toPx(), size.height),
                    cornerRadius = CornerRadius(r)
                )
            }
            .shadow(
                elevation = if (isPressed) 2.dp else 6.dp,
                shape = shape,
                clip = false,
                ambientColor = Color(0x22000000),
                spotColor = Color(0x38000000)
            )
            .clip(shape)
            .clickable(
                enabled = enabled,
                interactionSource = interactionSource,
                indication = ripple(color = accentColor),
                onClick = onClick
            )
            .drawWithContent {
                val radius = 14.dp.toPx()
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            colors.steelLight,
                            colors.steelMid,
                            colors.steelDark
                        )
                    ),
                    cornerRadius = CornerRadius(radius)
                )
                drawRoundRect(
                    brush = grainBrush,
                    cornerRadius = CornerRadius(radius),
                    alpha = 0.58f
                )
                if (tone != FinancialTone.NEUTRAL) {
                    drawRoundRect(
                        brush = Brush.horizontalGradient(
                            colors = listOf(
                                accentColor.copy(alpha = 0.28f),
                                accentColor.copy(alpha = 0.08f),
                                Color.Transparent
                            )
                        ),
                        cornerRadius = CornerRadius(radius)
                    )
                }
                drawContent()
                // Crisp high-relief bevel rim
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            if (tone == FinancialTone.NEUTRAL) Color(0xCCDFE8F7) else accentColor.copy(alpha = 0.90f),
                            Color(0xFF12161D),
                            Color(0xFF050608)
                        )
                    ),
                    cornerRadius = CornerRadius(radius),
                    style = Stroke(width = 1.9.dp.toPx())
                )
                // Specular top switch highlight
                drawLine(
                    brush = Brush.horizontalGradient(
                        listOf(Color.Transparent, Color(0x99FFFFFF), Color.Transparent)
                    ),
                    start = Offset(radius * 0.7f, 1.4.dp.toPx()),
                    end = Offset(size.width - radius * 0.7f, 1.4.dp.toPx()),
                    strokeWidth = 1.2.dp.toPx()
                )
            }
            .padding(horizontal = 16.dp, vertical = 12.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            if (icon != null) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = if (tone == FinancialTone.NEUTRAL) colors.textPrimary else accentColor,
                    modifier = Modifier.size(18.dp)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            EngravedText(
                text = text,
                style = MaterialTheme.typography.labelLarge,
                tone = tone,
                glowEnabled = tone != FinancialTone.NEUTRAL
            )
        }
    }
}

/**
 * Compact metallic pill filter chip with raised bevel and active LED glow.
 */
@Composable
fun MetallicFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    accentColor: Color = LocalVexFinColors.current.incomeGreen
) {
    val colors = LocalVexFinColors.current
    val shape = RoundedCornerShape(12.dp)

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .defaultMinSize(minHeight = 40.dp)
            .shadow(
                elevation = 4.dp,
                shape = shape,
                clip = false,
                ambientColor = Color(0x1E000000),
                spotColor = Color(0x34000000)
            )
            .clip(shape)
            .clickable(onClick = onClick)
            .drawWithContent {
                val r = 12.dp.toPx()
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = if (selected) {
                            listOf(colors.steelLight, colors.steelCore)
                        } else {
                            listOf(colors.steelMid, colors.steelDark)
                        }
                    ),
                    cornerRadius = CornerRadius(r)
                )
                if (selected) {
                    drawRoundRect(
                        color = accentColor.copy(alpha = 0.16f),
                        cornerRadius = CornerRadius(r)
                    )
                }
                drawContent()
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = if (selected) {
                            listOf(accentColor.copy(alpha = 0.92f), Color(0xFF0A0C10))
                        } else {
                            listOf(colors.steelHighlight.copy(alpha = 0.45f), Color(0xFF080A0D))
                        }
                    ),
                    cornerRadius = CornerRadius(r),
                    style = Stroke(width = if (selected) 1.6.dp.toPx() else 1.2.dp.toPx())
                )
            }
            .padding(horizontal = 14.dp, vertical = 9.dp)
    ) {
        EngravedText(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            tone = if (selected) {
                when (accentColor) {
                    colors.expenseRed -> FinancialTone.NEGATIVE
                    colors.warningAmber -> FinancialTone.WARNING
                    colors.telemetryCyan -> FinancialTone.TELEMETRY
                    else -> FinancialTone.POSITIVE
                }
            } else {
                FinancialTone.NEUTRAL
            },
            glowEnabled = selected
        )
    }
}

/**
 * Pronounced recessed metallic groove divider stamped across a steel plate.
 */
@Composable
fun EngravedDivider(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(2.5.dp)
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xEE030406),
                        Color(0x5CE1ECFA)
                    )
                )
            )
    )
}

/**
 * Deeply Recessed / Debossed Metallic Cavity Box ("Caixa em Baixo-Relevo") CNC-carved INTO
 * a brushed-steel plate.
 *
 * Pronounced optical inverse of [MetallicSteelCard] for unmistakable sunken physical depth:
 * - Pitch-dark upper recessed cavity gradient transitioning to softly lit metallic floor
 * - Deep inner top & left overhanging wall shadows (18dp top / 14dp left cast shadows)
 * - Heavy 2.2dp inverted bevel rim: pitch-black top-left groove -> bright chrome specular bottom-right lip
 * - Dedicated bright lower catch-light specular bar + subtle recessed semantic floor glow
 */
@Composable
fun DebossedWellBox(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = 13.dp,
    accent: SteelAccent = SteelAccent.NONE,
    contentPadding: PaddingValues = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = LocalVexFinColors.current
    val wellCarbonBrush = rememberPremiumWellCarbonBrush()
    val shape = RoundedCornerShape(cornerRadius)
    @Suppress("UNUSED_VARIABLE")
    val unusedAccent = accent

    Box(
        propagateMinConstraints = true,
        modifier = modifier
            // Outer machined recessed lip catch-light cast onto the surrounding raised steel card
            .drawBehind {
                val r = cornerRadius.toPx()
                // Bright catch-light rim right below/right of the carved opening
                drawRoundRect(
                    color = Color(0x5CDCE7F7),
                    topLeft = Offset(1.2.dp.toPx(), 1.5.dp.toPx()),
                    size = Size(size.width, size.height),
                    cornerRadius = CornerRadius(r)
                )
                // Dark undercut lip directly above/left of the carved opening
                drawRoundRect(
                    color = Color(0xEB010204),
                    topLeft = Offset((-1.0).dp.toPx(), (-1.2).dp.toPx()),
                    size = Size(size.width, size.height),
                    cornerRadius = CornerRadius(r)
                )
            }
            .clip(shape)
            .drawWithContent {
                val r = cornerRadius.toPx()

                // 1. Deep obsidian cavity base
                drawRoundRect(
                    color = Color(0xFF050609),
                    cornerRadius = CornerRadius(r)
                )

                // 2. Premium 2x2 diagonal twill carbon-fiber weave inside the recessed cavity
                drawRoundRect(
                    brush = wellCarbonBrush,
                    cornerRadius = CornerRadius(r),
                    alpha = 0.96f
                )

                // 3. Subtle concave depth lighting over the carbon-fiber weave (darker top, softly lit floor)
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0x30000000),
                            Color.Transparent,
                            Color(0x1E3A4659)
                        )
                    ),
                    cornerRadius = CornerRadius(r)
                )

                // 4. DEEP inner cast shadow from overhanging upper steel lip (strong 3D recess depth!)
                drawRoundRect(
                    brush = Brush.verticalGradient(
                        colors = listOf(
                            Color(0xFA000000),
                            Color(0xB8020305),
                            Color(0x4504060A),
                            Color.Transparent
                        ),
                        startY = 0f,
                        endY = (size.height * 0.44f).coerceAtMost(20.dp.toPx())
                    ),
                    cornerRadius = CornerRadius(r)
                )

                // 5. DEEP inner cast shadow from overhanging left steel lip
                drawRoundRect(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color(0xEB000000),
                            Color(0x88020305),
                            Color.Transparent
                        ),
                        startX = 0f,
                        endX = (size.width * 0.24f).coerceAtMost(14.dp.toPx())
                    ),
                    cornerRadius = CornerRadius(r)
                )

                // 6. Render engraved values / diagnostics inside the sunken cavity
                drawContent()

                // 7. THICK INVERTED BEVEL RIM: Pitch-black top-left groove -> bright specular bottom-right lip
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xFF010203),
                            Color(0xEB06080C),
                            Color(0x667D8A9E),
                            Color(0xDDE4EEFC)
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, size.height)
                    ),
                    cornerRadius = CornerRadius(r),
                    style = Stroke(width = 2.2.dp.toPx())
                )

                // 8. Secondary inner shadow groove along top-left wall to sharpen the milled pocket edge
                val innerStep = 2.2.dp.toPx()
                drawRoundRect(
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0xAA000000),
                            Color.Transparent,
                            Color(0x38DCE7F7)
                        ),
                        start = Offset(innerStep, innerStep),
                        end = Offset(size.width - innerStep, size.height - innerStep)
                    ),
                    topLeft = Offset(innerStep, innerStep),
                    size = Size(size.width - innerStep * 2, size.height - innerStep * 2),
                    cornerRadius = CornerRadius((r - innerStep).coerceAtLeast(3f)),
                    style = Stroke(width = 1.dp.toPx())
                )

                // 9. Crisp bright neutral specular catch-light along bottom milled lip
                drawLine(
                    brush = Brush.horizontalGradient(
                        colors = listOf(
                            Color.Transparent,
                            colors.steelHighlight.copy(alpha = 0.65f),
                            Color(0xCCEAF3FF),
                            Color.Transparent
                        )
                    ),
                    start = Offset(r * 0.55f, size.height - 1.2.dp.toPx()),
                    end = Offset(size.width - r * 0.55f, size.height - 1.2.dp.toPx()),
                    strokeWidth = 1.4.dp.toPx()
                )
            }
    ) {
        Column(
            modifier = Modifier.padding(contentPadding),
            content = content
        )
    }
}
