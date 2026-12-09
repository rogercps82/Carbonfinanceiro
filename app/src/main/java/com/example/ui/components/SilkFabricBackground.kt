package com.example.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/**
 * Graphite satin-silk backdrop with visible soft folds and a lifted mid-tone surface.
 * The brighter fabric gives dark brushed-steel panels enough contrast to show their
 * ambient and contact shadows without changing the panels themselves.
 */
@Composable
fun SilkFabricBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit = {}
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color(0xFF252A31))
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val w = size.width
            val h = size.height
            if (w <= 1f || h <= 1f) return@Canvas

            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0xFF343A44),
                        Color(0xFF2B3039),
                        Color(0xFF252A32),
                        Color(0xFF303640)
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(w, h)
                )
            )

            val folds = listOf(
                Triple(0.02f, 0.24f, 0.46f),
                Triple(0.31f, 0.53f, 0.76f),
                Triple(0.62f, 0.79f, 1.02f)
            )
            folds.forEachIndexed { index, fold ->
                val path = Path().apply {
                    moveTo(w * fold.first, 0f)
                    cubicTo(
                        w * (fold.first + 0.18f), h * 0.22f,
                        w * (fold.second - 0.16f), h * 0.62f,
                        w * fold.second, h
                    )
                    lineTo(w * fold.third, h)
                    cubicTo(
                        w * (fold.second + 0.08f), h * 0.66f,
                        w * (fold.first + 0.34f), h * 0.25f,
                        w * (fold.first + 0.20f), 0f
                    )
                    close()
                }
                val highlight = if (index == 1) 0x42E5E9F0 else 0x30CDD3DE
                drawPath(
                    path = path,
                    brush = Brush.linearGradient(
                        colors = listOf(
                            Color(0x10000000),
                            Color(highlight),
                            Color(0x18202732),
                            Color(0x38202732)
                        ),
                        start = Offset(w * fold.first, 0f),
                        end = Offset(w * fold.third, h)
                    )
                )
            }

            val seamOne = Path().apply {
                moveTo(w * 0.16f, 0f)
                cubicTo(w * 0.35f, h * 0.28f, w * 0.25f, h * 0.68f, w * 0.47f, h)
            }
            val seamTwo = Path().apply {
                moveTo(w * 0.57f, 0f)
                cubicTo(w * 0.76f, h * 0.30f, w * 0.61f, h * 0.70f, w * 0.84f, h)
            }
            drawPath(seamOne, color = Color(0x48E8EDF5), style = Stroke(width = 1.25f))
            drawPath(seamTwo, color = Color(0x30D9E0EA), style = Stroke(width = 0.9f))

            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0x304B5564),
                        Color(0x183E4754),
                        Color(0x00000000)
                    ),
                    center = Offset(w * 0.50f, h * 0.48f),
                    radius = maxOf(w, h) * 0.76f
                )
            )

            drawRect(
                brush = Brush.radialGradient(
                    colors = listOf(
                        Color(0x00000000),
                        Color(0x10090C12),
                        Color(0x38202731)
                    ),
                    center = Offset(w * 0.50f, h * 0.48f),
                    radius = maxOf(w, h) * 0.92f
                )
            )
        }
        content()
    }
}

@Composable
fun VexFinSilkSplash(
    modifier: Modifier = Modifier
) {
    var visible by remember { mutableStateOf(true) }
    LaunchedEffect(Unit) {
        delay(1250)
        visible = false
    }

    AnimatedVisibility(
        visible = visible,
        modifier = modifier.fillMaxSize(),
        enter = fadeIn(tween(220)) + scaleIn(initialScale = 0.96f, animationSpec = tween(420)),
        exit = fadeOut(tween(320))
    ) {
        SilkFabricBackground {
            Column(
                modifier = Modifier
                    .align(Alignment.Center)
                    .padding(horizontal = 28.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(
                    text = "VEXFIN",
                    color = Color(0xFFE8EAF0),
                    fontSize = 34.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 8.sp
                )
                Spacer(modifier = Modifier.height(12.dp))
                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(1.dp)
                ) {
                    drawLine(
                        brush = Brush.horizontalGradient(
                            listOf(
                                Color.Transparent,
                                Color(0xFF8F98A8),
                                Color(0xFFE8EAF0),
                                Color(0xFF8F98A8),
                                Color.Transparent
                            )
                        ),
                        start = Offset(0f, 0f),
                        end = Offset(size.width, 0f),
                        strokeWidth = 1.dp.toPx()
                    )
                }
                Spacer(modifier = Modifier.height(10.dp))
                Text(
                    text = "GESTÃO FINANCEIRA",
                    color = Color(0xFFB9BEC8),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                    letterSpacing = 3.sp
                )
            }
        }
    }
}
