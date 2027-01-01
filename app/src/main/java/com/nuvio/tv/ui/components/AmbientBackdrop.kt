package com.nuvio.tv.ui.components

import android.graphics.Bitmap
import android.os.Build
import android.util.LruCache
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import coil3.BitmapImage
import coil3.Image
import coil3.ImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.toBitmap
import com.nuvio.tv.ui.glass.PageGlassOf
import com.nuvio.tv.ui.glass.PictureBlur
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The blurred picture is this small; it holds no detail, so scaling it up to the screen shows none missing. */
private const val AMBIENT_WIDTH = 240
private const val AMBIENT_HEIGHT = 135
private const val AMBIENT_BLUR_RADIUS = 18

/** The light blur the sharp artwork passes through on its way into the full one. */
private const val AMBIENT_EDGE_BLUR_RADIUS = 5

/** Above 1 the light blur is laid over the sharp artwork before it takes on the page's colours. */
private const val AMBIENT_EDGE_LEAD = 1.8f

/** The width the artwork is shrunk to before it is blurred. */
private const val AMBIENT_SOURCE_WIDTH = 480

/** The average brightness every page is brought to: light, yet white text still reads on it. */
private const val AMBIENT_MIN_LUMA = 0.36f
private const val AMBIENT_MAX_LUMA = 0.46f
private const val AMBIENT_MAX_GAIN = 2f

/** How much of the picture's own contrast is kept, and how far a bright spot may pass the average. */
private const val AMBIENT_CONTRAST = 0.6f
private const val AMBIENT_HIGHLIGHT_ROOM = 0.12f

/** How fast a fade that is still running is brought to its end when the next artwork is ready. */
internal const val AMBIENT_FINISH_MS = 100

/** The new picture is fully in by this share of the fade; only then does the old one leave. */
private const val AMBIENT_FADE_IN_SHARE = 0.7f

private const val AMBIENT_CACHE_ENTRIES = 36

/** How many loads may go on for titles that focus has left: a step back finds them ready. */
private const val AMBIENT_LOADS_LEFT_ALONE = 3

/**
 * Where the sharp artwork sits on the page, as fractions of the page. It touches the top edge and
 * the page's end edge.
 */
@Immutable
internal data class AmbientFrame(
    val left: Float,
    val width: Float,
    val height: Float,
    val pageAspect: Float,
    val fullScreen: Boolean,
    val rtl: Boolean
)

/** One title's blurred page. [masked] is [plain] with a soft-edged opening for the sharp artwork. */
@Immutable
internal class AmbientArt(val frame: AmbientFrame, val plain: ImageBitmap, val masked: ImageBitmap)

private data class ImageRequestKey(val url: String, val memoryCacheKey: String?)

/** The last blurred page Home showed, which Live TV and Settings use as their background as it is. */
internal object HomeAmbient {
    @Volatile
    var last: AmbientArt? = null
        private set

    private val cache = LruCache<Pair<String, AmbientFrame>, AmbientArt>(AMBIENT_CACHE_ENTRIES)

    fun keep(art: AmbientArt) {
        last = art
    }

    /** For home layouts without a blurred page. */
    fun clear() {
        last = null
    }

    // Loads outlive the focus that asked for them: moving on to a title whose artwork is already on
    // its way joins that load instead of starting it again. Used on the main thread only.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    // Never on all cores at once: scrolling needs them too.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val baking = Dispatchers.Default.limitedParallelism(2)
    // The same address asked for at another size is a load of its own.
    private val loading = HashMap<Pair<ImageRequestKey, AmbientFrame>, Load>()
    // Loads nobody waits for any more, the one left longest first.
    private val leftAlone = LinkedHashSet<Load>()

    private class Load(val art: Deferred<AmbientArt?>) {
        var waiting = 0
    }

    /**
     * Only the last few titles left behind may still finish. Skimming along a row used to leave a
     * full-size download, decode and blur running for each title passed: the one it stopped on
     * waited behind all of them, with the old hero on screen, while their bitmaps used up the memory.
     */
    private fun giveUpOldLoads() {
        while (leftAlone.size > AMBIENT_LOADS_LEFT_ALONE) {
            val oldest = leftAlone.first()
            leftAlone.remove(oldest)
            oldest.art.cancel()
        }
    }

    fun has(url: String, frame: AmbientFrame): Boolean = cache.get(url to frame) != null

    /**
     * Loads the sharp artwork of [request] into the memory cache and makes its blurred page from
     * that same picture, so the two are ready together. Null if there is no blurred page to show.
     */
    suspend fun load(loader: ImageLoader, request: ImageRequest, frame: AmbientFrame): AmbientArt? {
        val key = request.data.toString() to frame
        val loadKey = ImageRequestKey(key.first, request.memoryCacheKey) to frame
        // One that is being cancelled is of no use to a title that is come back to.
        val load = loading[loadKey]?.takeIf { !it.art.isCancelled } ?: Load(scope.async(start = CoroutineStart.LAZY) {
            val image = (loader.execute(request) as? SuccessResult)?.image
            // Handed to the GPU now, between frames, and not in the first frame of its fade.
            (image as? BitmapImage)?.bitmap?.prepareToDraw()
            cache.get(key) ?: image?.let {
                withContext(baking) {
                    runCatching { bakeAmbient(it.toAmbientSource(), frame) }.getOrNull()
                }
            }?.also {
                it.plain.prepareToDraw()
                it.masked.prepareToDraw()
                cache.put(key, it)
            }
        }).also { started ->
            giveUpOldLoads()
            loading[loadKey] = started
            started.art.invokeOnCompletion {
                // On whichever thread it ended.
                scope.launch {
                    if (loading[loadKey] === started) loading.remove(loadKey)
                    leftAlone.remove(started)
                }
            }
        }
        load.waiting++
        leftAlone.remove(load)
        try {
            return load.art.await()
        } finally {
            load.waiting--
            // Given up on only once another load wants the room: the title that is shown first as a
            // small copy leaves the sharp one for a moment, and comes straight back for it.
            if (load.waiting == 0 && !load.art.isCompleted) leftAlone += load
        }
    }
}

/** A small copy of the picture whose pixels can be read, which those of a hardware bitmap cannot. */
private fun Image.toAmbientSource(): Bitmap {
    val full = (this as? BitmapImage)?.bitmap ?: toBitmap()
    val readable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && full.config == Bitmap.Config.HARDWARE) {
        checkNotNull(full.copy(Bitmap.Config.ARGB_8888, false))
    } else {
        full
    }
    if (readable.width <= AMBIENT_SOURCE_WIDTH) return readable
    val height = (readable.height * AMBIENT_SOURCE_WIDTH / readable.width.toFloat()).roundToInt().coerceAtLeast(1)
    return Bitmap.createScaledBitmap(readable, AMBIENT_SOURCE_WIDTH, height, true)
}

/** The blurred page of the artwork Home shows. What changes during a fade is read while drawing only. */
@Stable
internal class AmbientBackdropState(val frame: AmbientFrame, initial: AmbientArt?) {
    private var current by mutableStateOf(initial)
    private var incoming by mutableStateOf<AmbientArt?>(null)
    private val fade = Animatable(0f)

    /** True once a blurred page covers the whole screen, so nothing needs painting beneath it. */
    val covers: Boolean by derivedStateOf { current != null }

    /** True from the moment the first blurred page starts to appear. */
    val appears: Boolean by derivedStateOf { current != null || incoming != null }

    /** Whether the blurred page of [request] is ready already. */
    fun isReady(request: ImageRequest): Boolean = HomeAmbient.has(request.data.toString(), frame)

    /** Gets the artwork of [request] ready, sharp and blurred, and returns the blurred page. */
    suspend fun prepare(loader: ImageLoader, request: ImageRequest): AmbientArt? =
        HomeAmbient.load(loader, request, frame)

    /** Brings a fade that was interrupted to its end, quickly but without a jump. */
    suspend fun finishFade() {
        val art = incoming ?: return
        fade.animateTo(1f, tween(AMBIENT_FINISH_MS))
        current = art
        incoming = null
    }

    /** Fades to [art]. If this is cancelled, [finishFade] has to run before the next fade. */
    suspend fun fadeTo(art: AmbientArt, millis: Int) {
        HomeAmbient.keep(art)
        if (art === current) return
        fade.snapTo(0f)
        incoming = art
        fade.animateTo(1f, tween(millis))
        current = art
        incoming = null
    }

    /** Draws the page, and the fade to the next one without the dip a plain crossfade has. */
    fun draw(scope: DrawScope, picture: (AmbientArt) -> ImageBitmap, startInsetPx: Int = 0) {
        val next = incoming
        val progress = if (next != null) fade.value else 0f
        current?.let { art ->
            val alpha = if (progress <= AMBIENT_FADE_IN_SHARE) 1f
            else (1f - progress) / (1f - AMBIENT_FADE_IN_SHARE)
            scope.drawPage(picture(art), alpha, startInsetPx, frame.rtl)
        }
        next?.let { art ->
            scope.drawPage(picture(art), progress / AMBIENT_FADE_IN_SHARE, startInsetPx, frame.rtl)
        }
    }
}

private fun DrawScope.drawPage(image: ImageBitmap, alpha: Float, startInsetPx: Int = 0, rtl: Boolean = false) {
    val shown = alpha.coerceIn(0f, 1f)
    if (shown <= 0f) return
    val width = ceil(size.width).toInt()
    val height = ceil(size.height).toInt()
    drawImage(image, dstSize = IntSize(width, height), alpha = shown, filterQuality = FilterQuality.Low)
    if (startInsetPx > 0) {
        // Beneath the sidebar the page runs on in the colours of its edge.
        drawImage(
            image = image,
            srcOffset = IntOffset(if (rtl) image.width - 1 else 0, 0),
            srcSize = IntSize(1, image.height),
            dstOffset = IntOffset(if (rtl) width else -startInsetPx, 0),
            dstSize = IntSize(startInsetPx, height),
            alpha = shown,
            filterQuality = FilterQuality.Low
        )
    }
}

@Composable
internal fun rememberAmbientBackdropState(frame: AmbientFrame): AmbientBackdropState =
    remember(frame) { AmbientBackdropState(frame, HomeAmbient.last?.takeIf { it.frame == frame }) }

/**
 * The blurred page right behind the sharp artwork, so that artwork still loading or fading never
 * leaves a dark hole. Nothing is drawn while [hidden], when a trailer plays beneath the page.
 */
@Composable
internal fun AmbientUnderlay(state: AmbientBackdropState, hidden: () -> Boolean) {
    // A layer of its own: a fade records only this again, not the page around it.
    Box(
        Modifier.fillMaxSize().graphicsLayer { }.drawBehind {
            if (hidden()) return@drawBehind
            val frame = state.frame
            clipRect(
                left = (size.width * frame.left).coerceAtLeast(0f),
                right = (size.width * (frame.left + frame.width)).coerceAtMost(size.width),
                bottom = size.height * frame.height
            ) {
                state.draw(this, AmbientArt::plain)
            }
        }
    )
}

/** The blurred page itself, opening softly onto the sharp artwork or trailer beneath it. */
@Composable
internal fun AmbientOverlay(state: AmbientBackdropState, startInset: Dp) {
    Box(
        Modifier.fillMaxSize().graphicsLayer { }.drawBehind {
            state.draw(this, AmbientArt::masked, startInset.roundToPx())
        }
    )
}

/** [art] as a page's still background: one small texture, drawn once. */
@Composable
internal fun AmbientStill(art: AmbientArt, modifier: Modifier = Modifier) {
    PageGlassOf(art, fadeMillis = 0) { { drawPage(art.plain, 1f) } }
    Box(modifier.fillMaxSize().graphicsLayer { }.drawBehind { drawPage(art.plain, 1f) })
}

/** True on a page over [AmbientStill], whose panels let the picture through. */
internal val LocalAmbientPage = staticCompositionLocalOf { false }

/** [original], or on a page over the blurred artwork a light tint of [overArtwork]. */
@Composable
@ReadOnlyComposable
internal fun ambientFill(original: Color, overArtwork: Color = AmbientPanelFill): Color =
    if (LocalAmbientPage.current) overArtwork else original

internal val AmbientPanelFill = Color.Black.copy(alpha = 0.10f)
internal val AmbientRowFill = Color.Black.copy(alpha = 0.14f)
internal val AmbientFocusFill = Color.White.copy(alpha = 0.22f)

/** Position [t] on a picture that is mirrored past its edges, which 0 and 1 are. */
internal fun mirrored(t: Float): Float {
    val wrapped = abs(t) % 2f
    return if (wrapped > 1f) 2f - wrapped else wrapped
}

/** Eases with no visible start or end, unlike a plain smoothstep, whose ends show as faint lines. */
private fun smootherStep(t: Float): Float {
    val x = t.coerceIn(0f, 1f)
    return x * x * x * (x * (x * 6f - 15f) + 10f)
}

/**
 * How clear the sharp artwork is at [across] (0 at its fading side edge) and [down] (0 at the top):
 * 1 where it is untouched, 0 where only the blurred page shows. 0 everywhere outside the artwork,
 * and [marginX] and [marginY] inside it.
 */
internal fun ambientClarity(across: Float, down: Float, marginX: Float, marginY: Float, fullScreen: Boolean): Float {
    if (fullScreen) {
        return smootherStep((across - 0.08f) / 0.6f) * smootherStep((0.98f - down) / 0.48f)
    }
    val sideStart = maxOf(marginX, 0.04f)
    val bottomEnd = 1f - marginY
    return smootherStep((across - sideStart) / (0.5f - sideStart)) *
        smootherStep((bottomEnd - down) / (bottomEnd - 0.58f))
}

/** [from] turned into [to] by [share], both opaque, with [alpha]. */
private fun mixPixel(from: Int, to: Int, share: Float, alpha: Float): Int {
    fun channel(shift: Int): Int {
        val start = from shr shift and 0xFF
        val end = to shr shift and 0xFF
        return (start + (end - start) * share + 0.5f).toInt().coerceIn(0, 255) shl shift
    }
    return ((alpha * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24) or channel(16) or channel(8) or channel(0)
}

/**
 * Builds the blurred page of [source]. The artwork is laid where the sharp one is and mirrored past
 * its edges before blurring, so the colours on both sides of the seam are the same.
 *
 * Around the opening the page is not a plain fade of the full blur, which would lie over the artwork
 * like fog: it starts as a light blur in the artwork's own colours and deepens into the page.
 */
private fun bakeAmbient(source: Bitmap, frame: AmbientFrame): AmbientArt {
    val sourceWidth = source.width
    val sourceHeight = source.height
    val from = IntArray(sourceWidth * sourceHeight)
    source.getPixels(from, 0, sourceWidth, 0, 0, sourceWidth, sourceHeight)

    // The part of the artwork that is on screen: cropped to fill, from its top end corner.
    val aspect = frame.width * frame.pageAspect / frame.height
    val cropWidth = min(sourceWidth.toFloat(), sourceHeight * aspect)
    val cropHeight = min(sourceHeight.toFloat(), sourceWidth / aspect)
    val cropLeft = if (frame.rtl) 0f else sourceWidth - cropWidth

    val across = FloatArray(AMBIENT_WIDTH) { ((it + 0.5f) / AMBIENT_WIDTH - frame.left) / frame.width }
    val down = FloatArray(AMBIENT_HEIGHT) { (it + 0.5f) / AMBIENT_HEIGHT / frame.height }
    val sourceX = IntArray(AMBIENT_WIDTH) {
        (cropLeft + mirrored(across[it]) * cropWidth).toInt().coerceIn(0, sourceWidth - 1)
    }
    val pixels = IntArray(AMBIENT_WIDTH * AMBIENT_HEIGHT)
    for (y in 0 until AMBIENT_HEIGHT) {
        val row = (mirrored(down[y]) * cropHeight).toInt().coerceIn(0, sourceHeight - 1) * sourceWidth
        for (x in 0 until AMBIENT_WIDTH) pixels[y * AMBIENT_WIDTH + x] = from[row + sourceX[x]]
    }
    val edge = pixels.copyOf()
    PictureBlur.soften(edge, AMBIENT_WIDTH, AMBIENT_HEIGHT, AMBIENT_EDGE_BLUR_RADIUS)
    PictureBlur.soften(pixels, AMBIENT_WIDTH, AMBIENT_HEIGHT, AMBIENT_BLUR_RADIUS)
    lightenAmbient(pixels)
    val plain = pixels.toImageBitmap()

    val marginX = 1.5f / AMBIENT_WIDTH / frame.width
    val marginY = 1.5f / AMBIENT_HEIGHT / frame.height
    for (y in 0 until AMBIENT_HEIGHT) {
        for (x in 0 until AMBIENT_WIDTH) {
            val fromSide = if (frame.rtl) 1f - across[x] else across[x]
            val clarity = ambientClarity(fromSide, down[y], marginX, marginY, frame.fullScreen)
            val index = y * AMBIENT_WIDTH + x
            pixels[index] = mixPixel(
                from = edge[index],
                to = pixels[index],
                share = 1f - clarity,
                alpha = 1f - clarity.pow(AMBIENT_EDGE_LEAD)
            )
        }
    }
    return AmbientArt(frame, plain, pixels.toImageBitmap())
}

private fun IntArray.toImageBitmap(): ImageBitmap =
    Bitmap.createBitmap(this, AMBIENT_WIDTH, AMBIENT_HEIGHT, Bitmap.Config.ARGB_8888)
        // Hands the texture to the GPU ahead of the first frame of the fade.
        .apply { prepareToDraw() }
        .asImageBitmap()

private fun luma(pixel: Int): Float =
    (0.299f * (pixel shr 16 and 0xFF) + 0.587f * (pixel shr 8 and 0xFF) + 0.114f * (pixel and 0xFF)) / 255f

/** Brings opaque [pixels] to a light, even brightness and keeps their colours. */
internal fun lightenAmbient(pixels: IntArray) {
    if (pixels.isEmpty()) return
    var sum = 0.0
    for (pixel in pixels) sum += luma(pixel)
    val mean = (sum / pixels.size).toFloat()
    val target = mean.coerceIn(AMBIENT_MIN_LUMA, AMBIENT_MAX_LUMA)
    val gain = if (mean > 0f) min(target / mean, AMBIENT_MAX_GAIN) else 1f
    for (index in pixels.indices) {
        val pixel = pixels[index]
        val light = luma(pixel) * gain
        val wanted = min(
            target + (light - mean * gain) * AMBIENT_CONTRAST,
            AMBIENT_MAX_LUMA + AMBIENT_HIGHLIGHT_ROOM
        )
        val lift = (wanted - light) * 255f
        val red = ((pixel shr 16 and 0xFF) * gain + lift).toInt().coerceIn(0, 255)
        val green = ((pixel shr 8 and 0xFF) * gain + lift).toInt().coerceIn(0, 255)
        val blue = ((pixel and 0xFF) * gain + lift).toInt().coerceIn(0, 255)
        pixels[index] = (0xFF shl 24) or (red shl 16) or (green shl 8) or blue
    }
}
