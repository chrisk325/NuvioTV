package com.nuvio.tv.ui.components

import android.graphics.Bitmap
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntSize
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.transformations
import coil3.transform.Transformation
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.util.BlurTransformation
import kotlinx.coroutines.delay
import kotlin.math.abs
import kotlin.math.ceil

/** The picture a focused title lends the page behind it: its backdrop, else its art. */
fun MetaPreview.focusBackdropUrl(): String? =
    listOf(background, landscapePoster, poster).firstOrNull { !it.isNullOrBlank() }

/** Decoded small: a blur this wide keeps no detail, so a small bitmap is all it needs. */
private const val DECODE_WIDTH = 480
private const val DECODE_HEIGHT = 270

/** How long focus must rest on a title before the page takes its picture. */
private const val SETTLE_MS = 280L

/** How much smaller than the screen the shading is painted. It is all soft gradients. */
private const val SHADE_DOWNSCALE = 8f

/** The brightness every picture is brought to: light enough for glass, dark enough for white text. */
private const val MIN_LUMA = 0.22f
private const val MAX_LUMA = 0.38f

/** How far a picture of brightness [luma] has to go towards white (above 0) or black (below 0). */
internal fun pageToneShift(luma: Float): Float = when {
    luma < MIN_LUMA -> (MIN_LUMA - luma) / (1f - luma)
    luma > MAX_LUMA -> -(1f - MAX_LUMA / luma)
    else -> 0f
}

/** Evens out the brightness of the pictures, so that a white poster does not swallow the text over it. */
private class PageToneTransformation : Transformation() {
    override val cacheKey: String = "page_tone_v1"

    override suspend fun transform(input: Bitmap, size: coil3.size.Size): Bitmap {
        val width = input.width
        val height = input.height
        val pixels = IntArray(width * height)
        input.getPixels(pixels, 0, width, 0, 0, width, height)
        var sum = 0.0
        for (pixel in pixels) {
            sum += 0.299 * (pixel shr 16 and 0xFF) + 0.587 * (pixel shr 8 and 0xFF) + 0.114 * (pixel and 0xFF)
        }
        val shift = pageToneShift((sum / (pixels.size * 255.0)).toFloat())
        if (shift == 0f) return input
        val target = if (shift > 0f) 255f else 0f
        val amount = abs(shift)
        val tone = IntArray(256) { (it + (target - it) * amount).toInt().coerceIn(0, 255) }
        for (index in pixels.indices) {
            val pixel = pixels[index]
            pixels[index] = (pixel and (0xFF shl 24)) or
                (tone[pixel shr 16 and 0xFF] shl 16) or
                (tone[pixel shr 8 and 0xFF] shl 8) or
                tone[pixel and 0xFF]
        }
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }
}

private fun DrawScope.drawBackdropShade() {
    drawRect(Color.Black.copy(alpha = 0.12f))
    drawRect(
        Brush.verticalGradient(
            0f to Color.Black.copy(alpha = 0.15f),
            0.5f to Color.Transparent,
            1f to Color.Black.copy(alpha = 0.35f)
        )
    )
    drawRect(
        Brush.radialGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = 0.25f)),
            center = center,
            radius = size.maxDimension * 0.75f
        )
    )
}

/**
 * A page's backdrop: the focused title's picture, lightly blurred and evened out, filling the
 * screen behind a page. It changes only once focus rests, and crossfades between titles.
 */
@Composable
fun CinemaFocusBackdrop(url: String?, modifier: Modifier = Modifier, fadeMillis: Int = 650) {
    var shown by remember { mutableStateOf(url) }
    LaunchedEffect(url) {
        if (url != shown) {
            delay(SETTLE_MS)
            shown = url
        }
    }
    val context = LocalContext.current
    Box(modifier.fillMaxSize()) {
        Crossfade(targetState = shown, animationSpec = tween(fadeMillis), label = "cinemaFocusBackdrop") { picture ->
            if (picture != null) {
                val request = remember(picture) {
                    ImageRequest.Builder(context)
                        .data(picture)
                        .size(DECODE_WIDTH, DECODE_HEIGHT)
                        .memoryCacheKey("page_backdrop_$picture")
                        .transformations(BlurTransformation(radius = 24, downscale = 2), PageToneTransformation())
                        .build()
                }
                AsyncImage(
                    model = request,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
        // Darker towards the edges and the bottom, so cards and text stay easy to read.
        Box(
            Modifier.fillMaxSize().drawWithCache {
                // Painted together once, small, then drawn as one picture: three full-screen
                // blends in every frame are more than a weak TV's GPU keeps up with.
                val shade = ImageBitmap(
                    ceil(size.width / SHADE_DOWNSCALE).toInt().coerceAtLeast(1),
                    ceil(size.height / SHADE_DOWNSCALE).toInt().coerceAtLeast(1)
                )
                CanvasDrawScope().draw(
                    this,
                    layoutDirection,
                    Canvas(shade),
                    Size(shade.width.toFloat(), shade.height.toFloat())
                ) { drawBackdropShade() }
                val area = IntSize(ceil(size.width).toInt(), ceil(size.height).toInt())
                onDrawBehind { drawImage(shade, dstSize = area) }
            }
        )
    }
}
