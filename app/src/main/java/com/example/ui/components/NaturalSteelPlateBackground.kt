package com.example.ui.components

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import com.example.R

/**
 * Full-bleed natural brushed graphite steel plate backdrop shared across VexFin screens,
 * spanning edge-to-edge including the status bar, top header, and lower content area.
 *
 * Balances luminance and subtle cool-graphite neutrality (zero green/olive cast) so the natural
 * brushed steel grain and metallic sheen stand out clearly while keeping 3D cards in sharp relief.
 */
@Composable
fun NaturalSteelPlateBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {}
) {
    val graphiteSteelFilter = remember {
        val scale = 0.78f
        val rL = 0.2126f * scale
        val gL = 0.7152f * scale
        val bL = 0.0722f * scale
        val offset = 4f
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    rL * 0.96f, gL * 0.96f, bL * 0.96f, 0f, offset,
                    rL * 0.98f, gL * 0.98f, bL * 0.98f, 0f, offset,
                    rL * 1.05f, gL * 1.05f, bL * 1.05f, 0f, offset + 2f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF343941))
            .testTag("home_natural_steel_background")
    ) {
        Image(
            painter = painterResource(id = R.drawable.img_home_natural_steel_1795883835824),
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = graphiteSteelFilter,
            modifier = Modifier.fillMaxSize()
        )

        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) return@Canvas

            // Uniform graphite studio balance from top to bottom (no dark fade at the bottom):
            // gently balances upper-left glare for header legibility while keeping bottom brightness even.
            drawRect(
                brush = Brush.verticalGradient(
                    0.00f to Color(0x221B1E24),
                    0.26f to Color(0x141D2128),
                    0.65f to Color(0x081F242B),
                    1.00f to Color(0x001F242B)
                )
            )

            // Gentle, even metallic studio luster across the sheet with no dark bottom corner
            drawRect(
                brush = Brush.linearGradient(
                    0.00f to Color.Transparent,
                    0.42f to Color(0x10E8EEF7),
                    0.78f to Color(0x0AE8EEF7),
                    1.00f to Color(0x0EE8EEF7),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
            )

            // Subtle machined outer plate perimeter bevel in graphite silver
            drawLine(
                color = Color(0x24E2E8F2),
                start = Offset(0f, 0.5.dp.toPx()),
                end = Offset(w, 0.5.dp.toPx()),
                strokeWidth = 1.dp.toPx()
            )
            drawLine(
                color = Color(0x1CE2E8F2),
                start = Offset(0.5.dp.toPx(), 0f),
                end = Offset(0.5.dp.toPx(), h),
                strokeWidth = 1.dp.toPx()
            )
            drawLine(
                color = Color(0x38080A0D),
                start = Offset(w - 0.5.dp.toPx(), 0f),
                end = Offset(w - 0.5.dp.toPx(), h),
                strokeWidth = 1.dp.toPx()
            )
        }

        content()
    }
}
