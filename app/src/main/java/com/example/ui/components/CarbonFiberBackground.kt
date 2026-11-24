package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapShader
import android.graphics.Canvas as AndroidCanvas
import android.graphics.ColorMatrix as AndroidColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Shader
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint as ComposePaint
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.example.R
import kotlin.math.max
import kotlin.math.pow

/**
 * In-memory cache for the cropped photorealistic luxury clear-coated 3K carbon fiber textures so
 * all screens and recessed cavities share the exact same GPU-friendly bitmap with zero disk re-reads.
 */
private object LuxuryCarbonTextureCache {
    @Volatile
    private var fullBackdrop: Bitmap? = null

    @Volatile
    private var recessedWellTile: Bitmap? = null

    fun getFullBackdrop(context: Context): Bitmap {
        fullBackdrop?.takeIf { !it.isRecycled }?.let { return it }
        synchronized(this) {
            fullBackdrop?.takeIf { !it.isRecycled }?.let { return it }
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val source = BitmapFactory.decodeResource(
                context.resources,
                R.drawable.img_carbon_sleek_bg_1795466823700,
                opts
            )
            // Crop cleanly to the uniform, glare-free dark clear-coated 3K carbon composite region
            val x = (source.width * 0.24f).toInt().coerceIn(0, source.width - 1)
            val y = (source.height * 0.44f).toInt().coerceIn(0, source.height - 1)
            val cropW = (source.width * 0.72f).toInt().coerceAtMost(source.width - x).coerceAtLeast(1)
            val cropH = (source.height * 0.54f).toInt().coerceAtMost(source.height - y).coerceAtLeast(1)

            val cropped = Bitmap.createBitmap(source, x, y, cropW, cropH)
            if (cropped != source) {
                source.recycle()
            }
            fullBackdrop = cropped
            return cropped
        }
    }

    fun getRecessedWellBitmap(context: Context): Bitmap {
        recessedWellTile?.takeIf { !it.isRecycled }?.let { return it }
        synchronized(this) {
            recessedWellTile?.takeIf { !it.isRecycled }?.let { return it }
            val base = getFullBackdrop(context)
            // Create a deeper, slightly tighter-contrast satin clearcoat carbon surface for recessed wells
            val targetW = base.width.coerceAtMost(720)
            val targetH = ((targetW.toFloat() / base.width.toFloat()) * base.height).toInt().coerceAtLeast(1)
            val wellBmp = Bitmap.createBitmap(targetW, targetH, Bitmap.Config.ARGB_8888)
            val canvas = AndroidCanvas(wellBmp)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
                colorFilter = ColorMatrixColorFilter(
                    AndroidColorMatrix(
                        floatArrayOf(
                            0.84f, 0f, 0f, 0f, -5f,
                            0f, 0.86f, 0f, 0f, -4f,
                            0f, 0f, 0.90f, 0f, -3f,
                            0f, 0f, 0f, 1f, 0f
                        )
                    )
                )
            }
            val srcRect = android.graphics.Rect(0, 0, base.width, base.height)
            val dstRect = android.graphics.Rect(0, 0, targetW, targetH)
            canvas.drawBitmap(base, srcRect, dstRect, paint)
            recessedWellTile = wellBmp
            return wellBmp
        }
    }
}

/**
 * Photorealistic luxury clear-coated 3K carbon-fiber shader brush backed by the cached composite panel.
 */
@Composable
fun rememberCarbonFiberBrush(): ShaderBrush {
    val context = LocalContext.current
    return remember(context) {
        val bitmap = LuxuryCarbonTextureCache.getFullBackdrop(context)
        val shader = BitmapShader(bitmap, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR)
        ShaderBrush(shader)
    }
}

/**
 * Sleek clear-coated automotive 3K micro-carbon shader brush tuned specifically for recessed
 * [DebossedWellBox] information and value cavities — crisp, rigid, and deeply recessed.
 */
@Composable
fun rememberPremiumWellCarbonBrush(): ShaderBrush {
    val context = LocalContext.current
    return remember(context) {
        val bitmap = LuxuryCarbonTextureCache.getRecessedWellBitmap(context)
        val shader = BitmapShader(bitmap, Shader.TileMode.MIRROR, Shader.TileMode.MIRROR).apply {
            setLocalMatrix(Matrix().apply { setScale(0.92f, 0.92f) })
        }
        ShaderBrush(shader)
    }
}

/**
 * Generates a tileable horizontal brushed-steel micro-grain texture for 3D floating metal cards.
 */
@Composable
fun rememberBrushedSteelGrainBrush(): ShaderBrush {
    return remember {
        val width = 128
        val height = 64
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = AndroidCanvas(bitmap)
        val paint = Paint()

        // Deterministic fine brushed horizontal striations (no runtime randomness)
        var seed = 48271L
        for (y in 0 until height) {
            seed = (seed * 16807L) % 2147483647L
            val intensity = (seed % 100).toInt()
            paint.color = when {
                intensity > 82 -> 0x16FFFFFF // crisp brushed highlight line
                intensity > 60 -> 0x0BFFFFFF // subtle steel sheen line
                intensity < 20 -> 0x18000000 // micro groove line
                else -> 0x06000000
            }
            canvas.drawLine(0f, y.toFloat(), width.toFloat(), y.toFloat(), paint)
        }

        val shader = BitmapShader(bitmap, Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
        ShaderBrush(shader)
    }
}

/**
 * Global full-screen luxury clear-coated automotive 3K carbon-fiber background shared across every
 * screen in the app. Edge-to-edge rigid glossy-satin composite panel with subtle studio sheen and
 * zero coarse grid/fabric appearance.
 */
@Composable
fun CarbonFiberBackground(
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    val context = LocalContext.current
    val carbonImage = remember(context) {
        LuxuryCarbonTextureCache.getFullBackdrop(context).asImageBitmap()
    }
    // Subtle satin clearcoat contrast polish preserving deep luxury gunmetal carbon tones
    val clearcoatFilter = remember {
        ColorFilter.colorMatrix(
            ColorMatrix(
                floatArrayOf(
                    1.08f, 0f, 0f, 0f, -6f,
                    0f, 1.09f, 0f, 0f, -5f,
                    0f, 0f, 1.12f, 0f, -4f,
                    0f, 0f, 0f, 1f, 0f
                )
            )
        )
    }

    Box(modifier = modifier.fillMaxSize()) {
        // 1. Edge-to-edge photorealistic clear-coated 3K supercar carbon composite
        Image(
            bitmap = carbonImage,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            colorFilter = clearcoatFilter,
            modifier = Modifier.fillMaxSize()
        )

        // 2. Subtle smooth satin epoxy clearcoat diagonal sheen (no black backdrop wash)
        Canvas(modifier = Modifier.fillMaxSize()) {
            drawRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        Color(0x14DCE8FA),
                        Color.Transparent,
                        Color(0x09C2D2E8),
                        Color.Transparent
                    ),
                    start = Offset(0f, 0f),
                    end = Offset(size.width, size.height * 0.85f)
                )
            )
        }

        content()
    }
}

/**
 * Extracts a true-alpha transparent [ImageBitmap] from the dark-backed fintech artwork by
 * converting black pixels into 100% transparent alpha and recovering pure luminous emerald RGB.
 * Ensures zero black background ever covers the global [CarbonFiberBackground], even inside
 * animated Navigation Compose layers.
 */
@Composable
private fun rememberTransparentFintechArtBitmap(): ImageBitmap? {
    val context = LocalContext.current
    return remember(context) {
        val boundsOpts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeResource(context.resources, R.drawable.img_financial_health_bg_1795454319749, boundsOpts)
        val maxDim = max(boundsOpts.outWidth, boundsOpts.outHeight).coerceAtLeast(1)
        var sample = 1
        while (maxDim / (sample * 2) >= 720) {
            sample *= 2
        }

        val decodeOpts = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        val decoded = BitmapFactory.decodeResource(
            context.resources,
            R.drawable.img_financial_health_bg_1795454319749,
            decodeOpts
        ) ?: return@remember null

        val w = decoded.width
        val h = decoded.height
        val pixels = IntArray(w * h)
        decoded.getPixels(pixels, 0, w, 0, 0, w, h)

        for (i in pixels.indices) {
            val px = pixels[i]
            val r = (px ushr 16) and 0xFF
            val g = (px ushr 8) and 0xFF
            val b = px and 0xFF
            val peak = max(r, max(g, b))

            if (peak <= 16) {
                pixels[i] = 0x00000000
            } else {
                val norm = ((peak - 16f) / 138f).coerceIn(0f, 1f)
                val alphaF = norm.pow(0.84f)
                val alpha = (alphaF * 255f).toInt().coerceIn(0, 255)
                // Recover un-darkened emerald light chroma so semi-transparent glow edges stay pure
                val lift = 1f / alphaF.coerceAtLeast(0.32f)
                val outR = (r * lift).toInt().coerceIn(0, 255)
                val outG = (g * lift).toInt().coerceIn(0, 255)
                val outB = (b * lift).toInt().coerceIn(0, 255)
                pixels[i] = (alpha shl 24) or (outR shl 16) or (outG shl 8) or outB
            }
        }

        val output = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, w, 0, 0, w, h)
        if (decoded != output) {
            decoded.recycle()
        }
        output.asImageBitmap()
    }
}

/**
 * Frameless, borderless atmospheric fintech artwork overlay for the initial SAÚDE FINANCEIRA screen.
 *
 * - ZERO black background and ZERO dark scrims: uses a true transparent-alpha emerald light bitmap
 *   layered directly over the global [CarbonFiberBackground]
 * - Smooth progressive vertical opacity gradient dissolving directly into the carbon-fiber weave
 * - Responsive upper-to-central span with no borders, frames, or seams
 */
@Composable
fun FinancialHealthBackgroundArt(
    modifier: Modifier = Modifier
) {
    val transparentArt = rememberTransparentFintechArtBitmap() ?: return
    val layerPaint = remember { ComposePaint() }

    BoxWithConstraints(
        modifier = modifier.fillMaxSize()
    ) {
        // Responsive upper-to-central span adapting seamlessly across phones, foldables, and tablets
        val backdropHeight = (maxHeight * 0.68f).coerceIn(420.dp, 680.dp)

        // Frameless luminous emerald curves dissolving via progressive opacity straight onto carbon fiber
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(backdropHeight)
                .align(Alignment.TopCenter)
        ) {
            Image(
                bitmap = transparentArt,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = Alignment.Center,
                modifier = Modifier
                    .fillMaxSize()
                    .drawWithContent {
                        val bounds = Rect(Offset.Zero, size)
                        drawContext.canvas.saveLayer(bounds, layerPaint)
                        drawContent()
                        // Smooth progressive vertical opacity fade directly into pure carbon fiber
                        drawRect(
                            brush = Brush.verticalGradient(
                                0.00f to Color.White.copy(alpha = 0.90f),
                                0.34f to Color.White.copy(alpha = 0.80f),
                                0.62f to Color.White.copy(alpha = 0.44f),
                                0.84f to Color.White.copy(alpha = 0.12f),
                                1.00f to Color.Transparent
                            ),
                            blendMode = BlendMode.DstIn
                        )
                        drawContext.canvas.restore()
                    }
            )
        }
    }
}

