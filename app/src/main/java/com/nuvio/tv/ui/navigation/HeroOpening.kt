package com.nuvio.tv.ui.navigation

import android.content.Context
import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.lerp
import coil3.BitmapImage
import coil3.Image
import coil3.imageLoader
import coil3.toBitmap
import com.nuvio.tv.core.cache.CacheType
import com.nuvio.tv.core.cache.ImageCache
import com.nuvio.tv.ui.screens.detail.FrameRadius
import com.nuvio.tv.ui.screens.detail.FrameSide
import com.nuvio.tv.ui.screens.detail.FrameTop
import com.nuvio.tv.ui.screens.detail.detailsBackdropRequest
import com.nuvio.tv.ui.screens.detail.drawStretched
import com.nuvio.tv.ui.screens.detail.softBackdropRequest
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.smallArtworkUrl
import kotlin.math.ceil
import kotlin.math.roundToInt

/** As long as a trailer takes to grow from the hero to the whole screen, and on the same curve. */
private const val HERO_OPEN_MS = 450
internal val HeroOpenSpec: FiniteAnimationSpec<Float> = tween(HERO_OPEN_MS, easing = FastOutSlowInEasing)

/** How far [t] is on its way from [from] to [to], as 0 to 1. */
private fun ramp(t: Float, from: Float, to: Float): Float = ((t - from) / (to - from)).coerceIn(0f, 1f)

/** The bitmap behind this picture. One held by the GPU is used as it is, as it cannot be copied. */
internal fun Image.shownBitmap(): ImageBitmap = ((this as? BitmapImage)?.bitmap ?: toBitmap()).asImageBitmap()

/**
 * A title opened from the poster whose artwork Home's hero is showing. The artwork does not leave
 * the screen: it grows from the hero's corner to the page, the words and posters round it fade
 * away, and the page's own words come in over it.
 */
@Stable
internal class HeroOpening(
    /** The hero's own picture, already decoded. Null if it still shows the title before. */
    val art: ImageBitmap?,
    /** The full artwork, which the page shows. */
    val artUrl: String?,
    /** Where the hero's artwork is, in the window. */
    val bounds: Rect,
    val rtl: Boolean
) {
    /** The picture is a trailer that plays on into the page, underneath everything. */
    var trailer = false

    /** The page's blurred surround of the artwork. */
    var surround by mutableStateOf<ImageBitmap?>(null)

    /** The page's own progress, so that what is left of Home moves along with it. */
    var motion by mutableStateOf<State<Float>?>(null)

    private fun heroFill(width: Int, height: Int) = maxOf(bounds.width / width, bounds.height / height)

    /** How much larger than in the hero the artwork is at [t] on a page of [page]. */
    fun growth(t: Float, page: Size): Float {
        val full = if (art == null || trailer) {
            page.width / bounds.width
        } else {
            maxOf(page.width / art.width, page.height / art.height) / heroFill(art.width, art.height)
        }
        return lerp(1f, full, t)
    }

    /** The page as it takes over at [t]: the artwork in its frame, the blurred surround and the shade. */
    fun DrawScope.drawPage(t: Float, alpha: Float, origin: Offset, picture: Picture?, pictureAlpha: Float, scrim: ImageBitmap) {
        // A trailer grows by itself beneath the page, with nothing over it.
        if (trailer) return
        val over = alpha * ramp(t, 0.3f, 0.85f)
        if (over <= 0f) return
        val hero = bounds.translate(-origin)
        val radius = FrameRadius.toPx()
        val frame = Rect(
            left = lerp(hero.left, FrameSide.toPx(), t),
            top = lerp(hero.top, FrameTop.toPx(), t),
            right = lerp(hero.right, size.width - FrameSide.toPx(), t),
            bottom = lerp(hero.bottom, size.height + radius, t)
        )
        // Only round the frame: beneath the artwork it would show through as that fades in.
        val covered = picture != null && pictureAlpha >= 1f
        if (covered) {
            clipRect(
                frame.left + radius, frame.top + radius, frame.right - radius, frame.bottom - radius, ClipOp.Difference
            ) { drawSurround(over) }
        } else {
            drawSurround(over)
        }
        if (picture != null) {
            val image = picture.image
            val pageFill = maxOf(size.width / image.width, size.height / image.height)
            val fill = lerp(heroFill(image.width, image.height), pageFill, t)
            // Held by its top corner on the end side, as both the hero and the page hold it.
            val x = if (rtl) lerp(hero.left, 0f, t) else lerp(hero.right, size.width, t) - image.width * fill
            val y = lerp(hero.top, 0f, t)
            withTransform({
                translate(x, y)
                scale(fill, fill, Offset.Zero)
            }) {
                drawRoundRect(
                    brush = picture.brush,
                    topLeft = Offset((frame.left - x) / fill, (frame.top - y) / fill),
                    size = Size(frame.width / fill, frame.height / fill),
                    cornerRadius = CornerRadius(radius * t / fill),
                    alpha = over * pictureAlpha
                )
            }
        }
        clipRect(frame.left, frame.top, frame.right, frame.bottom) { drawStretched(scrim, over * t) }
    }

    private fun DrawScope.drawSurround(alpha: Float) {
        val image = surround
        if (image == null) {
            drawRect(CinemaTokens.Page, alpha = alpha)
            return
        }
        val fill = maxOf(size.width / image.width, size.height / image.height)
        val width = ceil(image.width * fill).toInt()
        val height = ceil(image.height * fill).toInt()
        drawImage(
            image,
            dstOffset = IntOffset(((size.width - width) / 2f).roundToInt(), ((size.height - height) / 2f).roundToInt()),
            dstSize = IntSize(width, height),
            alpha = alpha,
            filterQuality = FilterQuality.Low
        )
    }

    /** Artwork with the brush that paints it, made once for all frames. */
    class Picture(val image: ImageBitmap) {
        val brush: Brush = ShaderBrush(ImageShader(image))
    }
}

/** Hands the hero's picture from Home to the page that opens from it. Used on the main thread only. */
internal object HeroOpenings {
    /** What the hero is showing: the picture, its address and where it is. */
    class Shown(val art: ImageBitmap?, val url: String?, val bounds: Rect)

    /** Set by the hero on screen. */
    var hero: (() -> Shown?)? = null

    private class Armed(val id: String, val opening: HeroOpening, val at: Long)

    private var armed: Armed? = null

    /** The opening under way, which Home follows for as long as it can be seen. */
    var current by mutableStateOf<HeroOpening?>(null)
        private set

    /** Called just before [id] is opened, whose artwork is [url]; [pictures] is all that may stand for it. */
    fun arm(id: String, url: String?, pictures: List<String>, rtl: Boolean) {
        armed = null
        val shown = hero?.invoke()?.takeUnless { it.bounds.isEmpty } ?: return
        // A press can be quicker than the hero, which then still has the title before.
        val own = shown.url != null && pictures.any { it == shown.url || smallArtworkUrl(it) == shown.url }
        val art = shown.art?.takeIf { own }
        armed = Armed(id, HeroOpening(art, url, shown.bounds, rtl), SystemClock.uptimeMillis())
    }

    fun disarm() {
        armed = null
    }

    fun take(id: String?): HeroOpening? {
        val waiting = armed ?: return null
        armed = null
        return waiting.opening.takeIf { waiting.id == id && SystemClock.uptimeMillis() - waiting.at < 1_500 }
    }

    /** Starts [opening], or ends one that was cut short. */
    fun start(opening: HeroOpening?) {
        current = opening
    }

    fun finish(opening: HeroOpening) {
        if (current === opening) current = null
    }

    /**
     * Loads what the page of [opening] needs the way the page asks for it, so that it is all in
     * memory when the page is built. [onArt] gets the full-size artwork.
     */
    fun load(context: Context, opening: HeroOpening, onArt: (ImageBitmap) -> Unit) {
        val url = opening.artUrl?.takeIf { it.isNotBlank() } ?: return
        val configuration = context.resources.configuration
        val density = context.resources.displayMetrics.density
        ImageCache.loaderFor(CacheType.Backgrounds, context).enqueue(
            detailsBackdropRequest(
                context,
                url,
                (configuration.screenWidthDp * density).roundToInt(),
                (configuration.screenHeightDp * density).roundToInt()
            ).newBuilder().target(onSuccess = { onArt(it.shownBitmap()) }).build()
        )
        context.imageLoader.enqueue(
            softBackdropRequest(context, url).newBuilder()
                .target(onSuccess = { opening.surround = it.shownBitmap() })
                .build()
        )
    }
}

/** Home's artwork and its blurred page, which grow along with the artwork of the page that opens. */
internal fun Modifier.heroOpeningArtwork(): Modifier = graphicsLayer {
    val opening = HeroOpenings.current ?: return@graphicsLayer
    val t = opening.motion?.value ?: return@graphicsLayer
    // Beside the sidebar's strip this layer is narrower than the page.
    val growth = opening.growth(t, Size(maxOf(size.width, opening.bounds.right), size.height))
    scaleX = growth
    scaleY = growth
    transformOrigin = TransformOrigin(if (opening.rtl) 0f else 1f, 0f)
    if (opening.trailer) {
        alpha = 1f - ramp(t, 0.3f, 0.85f)
        compositingStrategy = CompositingStrategy.ModulateAlpha
    }
}

/** What Home has over its artwork, which makes way first. */
internal fun Modifier.heroOpeningWords(): Modifier = graphicsLayer {
    val t = HeroOpenings.current?.motion?.value ?: return@graphicsLayer
    alpha = 1f - ramp(t, 0f, 0.45f)
    // Each part fades on its own instead of through a screen-sized buffer.
    compositingStrategy = CompositingStrategy.ModulateAlpha
}
