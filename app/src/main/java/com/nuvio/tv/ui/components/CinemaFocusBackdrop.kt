package com.nuvio.tv.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.os.SystemClock
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.transformations
import coil3.toBitmap
import coil3.transform.Transformation
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.glass.PageGlassOf
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.glass.BlurTransformation
import com.nuvio.tv.ui.util.smallArtworkUrl
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.roundToInt

/** The picture a focused title lends the page behind it: its backdrop, else its art. */
fun MetaPreview.focusBackdropUrl(): String? =
    listOf(background, landscapePoster, poster).firstOrNull { !it.isNullOrBlank() }

/** Decoded small: a blur this wide keeps no detail, so a small bitmap is all it needs. */
private const val DECODE_WIDTH = 480
private const val DECODE_HEIGHT = 270

/** Titles passed faster than this are being scrolled through; the page waits until focus rests. */
private const val SCROLL_THROUGH_MS = 180L

/** How long the title's artwork may take before its poster, already on screen, colours the page. */
private const val POSTER_AFTER_MS = 200L

/** How long focus rests before the pictures of the titles around it are made ready, and how many. */
private const val NEARBY_AFTER_MS = 200L
private const val NEARBY_EACH_SIDE = 8
private const val NEARBY_AT_ONCE = 2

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

/** Fills the area with the middle of [image], as ContentScale.Crop does. */
private fun DrawScope.drawFilling(image: ImageBitmap) {
    val scale = maxOf(size.width / image.width, size.height / image.height)
    val width = (size.width / scale).roundToInt().coerceIn(1, image.width)
    val height = (size.height / scale).roundToInt().coerceIn(1, image.height)
    drawImage(
        image = image,
        srcOffset = IntOffset((image.width - width) / 2, (image.height - height) / 2),
        srcSize = IntSize(width, height),
        dstSize = IntSize(size.width.roundToInt(), size.height.roundToInt())
    )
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

/** No memory cache key of its own: the one Coil makes holds the size, without which it never matches. */
private fun pageBackdropRequest(context: Context, address: String): ImageRequest =
    ImageRequest.Builder(context)
        .data(address)
        .size(DECODE_WIDTH, DECODE_HEIGHT)
        .transformations(BlurTransformation(radius = 24, downscale = 2), PageToneTransformation())
        .build()

/** Gets the blurred picture of [url] into memory, from a small copy where there is one. */
private suspend fun loadPageBackdrop(context: Context, url: String): ImageRequest? {
    for (address in listOfNotNull(smallArtworkUrl(url), url)) {
        val request = pageBackdropRequest(context, address)
        if (context.imageLoader.execute(request) is SuccessResult) return request
    }
    return null
}

/** The pictures of the titles around [index], the nearest first, for [CinemaFocusBackdrop]. */
internal fun <T> List<T>.artworkAround(index: Int, picture: (T) -> String?): List<String> =
    (1..NEARBY_EACH_SIDE)
        .flatMap { step -> listOfNotNull(getOrNull(index + step), getOrNull(index - step)) }
        .mapNotNull { item -> picture(item)?.takeIf { it.isNotBlank() } }
        .distinct()

/**
 * A page's backdrop: the focused title's picture, lightly blurred and evened out, filling the
 * screen behind a page. It follows focus at once, unless titles are being scrolled through, and
 * crossfades between them. The page keeps the picture it has until the next one is loaded; if that
 * takes a while, the title's [poster] is used in the meantime. [nearby] are the pictures of titles
 * focus may move to next, which are made ready ahead of time.
 */
@Composable
fun CinemaFocusBackdrop(
    url: String?,
    modifier: Modifier = Modifier,
    fadeMillis: Int = 650,
    poster: String? = null,
    nearby: List<String> = emptyList()
) {
    val context = LocalContext.current
    var shown by remember { mutableStateOf(url?.let { pageBackdropRequest(context, smallArtworkUrl(it) ?: it) }) }
    val changedAt = remember { longArrayOf(0L) }
    val latestPoster by rememberUpdatedState(poster)
    LaunchedEffect(url) {
        val now = SystemClock.uptimeMillis()
        val first = changedAt[0] == 0L
        val scrollingThrough = now - changedAt[0] < SCROLL_THROUGH_MS
        changedAt[0] = now
        if (scrollingThrough) delay(SCROLL_THROUGH_MS)
        if (url == null) {
            shown = null
            return@LaunchedEffect
        }
        coroutineScope {
            val artwork = async { loadPageBackdrop(context, url) }
            val standIn = latestPoster?.takeIf { !first && it.isNotBlank() && it != url }
            if (standIn != null && withTimeoutOrNull(POSTER_AFTER_MS) { artwork.join() } == null) {
                val picture = loadPageBackdrop(context, standIn)
                if (picture != null && !artwork.isCompleted) shown = picture
            }
            artwork.await()?.let { shown = it }
        }
    }
    LaunchedEffect(nearby) {
        if (nearby.isEmpty()) return@LaunchedEffect
        delay(NEARBY_AFTER_MS)
        val gate = Semaphore(NEARBY_AT_ONCE)
        nearby.forEach { picture ->
            launch { gate.withPermit { loadPageBackdrop(context, picture) } }
        }
    }
    val base = if (LocalCinemaStyle.current) CinemaTokens.Page else NuvioTheme.colors.Background
    PageGlassOf(shown, base, fadeMillis = fadeMillis) {
        // In memory already, as it is made ready before it is shown.
        val image = shown?.let { request -> (context.imageLoader.execute(request) as? SuccessResult)?.image }
        if (shown != null && image == null) return@PageGlassOf null
        val picture = image?.toBitmap()?.let { bitmap ->
            if (bitmap.config == Bitmap.Config.HARDWARE) bitmap.copy(Bitmap.Config.ARGB_8888, false) else bitmap
        }?.asImageBitmap()
        return@PageGlassOf {
            drawRect(base)
            if (picture != null) drawFilling(picture)
            drawBackdropShade()
        }
    }
    Box(modifier.fillMaxSize()) {
        Crossfade(targetState = shown, animationSpec = tween(fadeMillis), label = "cinemaFocusBackdrop") { request ->
            if (request != null) {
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
