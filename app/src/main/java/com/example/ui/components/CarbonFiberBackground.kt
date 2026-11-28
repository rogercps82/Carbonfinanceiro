package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush

/**
 * Shared horizontal brushed dark-steel grain shader used across cards, buttons, and navigation.
 */
@Composable
fun rememberBrushedSteelGrainBrush(): ShaderBrush = rememberDarkBrushedSteelShader()

/**
 * Global 3D automotive 2x2 diagonal twill carbon-fiber backdrop shared across every screen in VexFin.
 * Renders crisp light-gray metallic warp strands, dark-gray graphite weft strands, and deep black
 * recessed weave valleys so dark brushed-steel cards and their cast shadows stand out in sharp 3D relief.
 */
@Composable
fun CarbonFiberBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val weaveShader = rememberCarbon3DWeaveShader()

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF1D222B))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(brush = weaveShader, alpha = 1.0f)
            // Controlled top-left studio illumination across the 2x2 twill carbon weave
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
 * Subtle studio top-edge depth veil for the initial SAÚDE FINANCEIRA screen,
 * keeping the 2x2 diagonal twill carbon fiber crisp and unobstructed underneath.
 */
@Composable
fun FinancialHealthBackgroundArt(
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier.fillMaxSize()) {
        drawRect(
            brush = Brush.verticalGradient(
                0.00f to Color(0x201E2634),
                0.28f to Color(0x0A151B25),
                0.52f to Color.Transparent
            )
        )
    }
}
