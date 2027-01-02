package com.nuvio.tv.ui.screens.detail

import androidx.compose.ui.unit.sp
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.draw.drawBehind
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.request.crossfade
import coil3.request.transformations
import coil3.transform.Transformation
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.LightweightBoxCard
import com.nuvio.tv.ui.screens.home.cinema.CardPicture
import com.nuvio.tv.ui.screens.home.cinema.CinemaRowGap
import com.nuvio.tv.ui.screens.home.cinema.CinemaRowHeader
import com.nuvio.tv.ui.screens.home.cinema.TitleArt
import com.nuvio.tv.ui.screens.home.cinema.cardArtRequest
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.glass.PictureBlur
import com.nuvio.tv.ui.util.localizedGenreLabel
import com.nuvio.tv.ui.util.smallArtworkUrl
import kotlinx.coroutines.flow.collectLatest

/** How far the page is from its resting card: shared by everything on it that moves along. */
@Stable
internal class CinemaPageMotion(
    /** 0 while the page is a card between its neighbours, 1 once it fills the screen. */
    val wide: State<Float>,
    /** 0 with the artwork showing, 1 once the rows have come up over it. */
    val low: State<Float>,
    /** How far a neighbour has slid in: -1 previous, 1 next. */
    val paging: State<Float>,
    framed: State<Boolean>
) {
    /**
     * While the page is a card its buttons do not look focused. Read for itself: were there another motion for
     * it, all of the page would be composed again at the press that opens the card.
     */
    val framed: Boolean by framed

    /** The blurred artwork behind the rows has been loaded. */
    var rowsPicture by mutableStateOf(false)

    /** That artwork hides all that is under it, which then needn't be painted. */
    val rowsCover: Boolean get() = rowsPicture && low.value >= 1f

    /** The blurred artwork round the card, which the loaded page takes over from the loading one. */
    var surround: ImageRequest? = null
}

internal val LocalCinemaPage = staticCompositionLocalOf<CinemaPageMotion?> { null }

/** The settle used by the page as it widens and as its neighbours slide. */
internal val CinemaPageEasing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
internal const val CINEMA_PAGE_MS = 250

/** A neighbour sliding to the middle: away at once, no sudden first step, and a long soft landing. */
internal val CinemaSlide = tween<Float>(500, easing = CubicBezierEasing(0.32f, 0.72f, 0f, 1f))

internal val FrameSide = 60.dp
internal val FrameTop = 20.dp
internal val FrameRadius = 18.dp
/** The space between two cards. */
private val FrameGap = 20.dp

/**
 * From the middle of one card to the middle of the next, on a screen [width] pixels wide. It follows the
 * screen, so the same strip of the cards either side shows whatever its size.
 */
internal fun Density.framePitch(width: Float): Float = width - 2f * FrameSide.toPx() + FrameGap.toPx()

/** The heights the page is laid out on, for a 540 dp tall screen. */
internal object CinemaDetailSize {
    /** What the screen shows of the first row while the artwork is up. */
    val HeroShort = 50.dp
    val ButtonsBottom = 31.5.dp
    /** The hero's action buttons: pills and round buttons share this height. */
    val Button = 44.dp
    val ButtonIcon = 20.dp
    val PlayIcon = 16.dp
    val ButtonGap = 14.dp
    val PillPadding = 24.dp
    val SeasonRow = 30.dp
    // Episodes are as wide as the landscape posters, with room for a longer description.
    val EpisodeWidth = 320.dp
    val EpisodeHeight = 180.dp
    val EpisodeTextHeight = 140.dp
    val TrailerWidth = 205.dp
    val TrailerHeight = 139.dp
    val Person = 130.dp
    /** Where the middle of a row's pictures rests, from the top of the screen. */
    const val CENTRE = 0.5f
    val SeasonsAnchor = 151.dp
    val EpisodesAnchor = 172.dp
}

/** A rounded card that opens out to the whole screen. Its lower corners are always off screen. */
private class FrameShape(private val wide: State<Float>) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        with(density) {
            val rest = 1f - wide.value
            val radius = FrameRadius.toPx() * rest
            Outline.Rounded(
                RoundRect(
                    left = FrameSide.toPx() * rest,
                    top = FrameTop.toPx() * rest,
                    right = size.width - FrameSide.toPx() * rest,
                    bottom = size.height + radius,
                    cornerRadius = CornerRadius(radius)
                )
            )
        }
}

/** Clips the artwork to the page's card, [step] cards along from the middle. */
@Composable
internal fun Modifier.cinemaFrame(motion: CinemaPageMotion, step: Int = 0): Modifier {
    val shape = remember(motion.wide) { FrameShape(motion.wide) }
    val neighbourOffset = com.nuvio.tv.ui.navigation.LocalNeighbourOffset.current
    return graphicsLayer {
        val wide = motion.wide.value
        val resting = step * (framePitch(size.width) + (neighbourOffset?.value ?: 0f).dp.toPx())
        translationX = resting - motion.paging.value * framePitch(size.width) + step * 50.dp.toPx() * wide
        // Reading the value here makes the outline follow it frame by frame.
        this.shape = shape
        clip = wide < 1f
    }
}

/** Artwork slides inside its card at under half the card's own speed, by where the card sits on screen. */
internal fun Modifier.cinemaParallax(motion: CinemaPageMotion, step: Int = 0): Modifier = drawWithContent {
    // The reference moves the picture by the card's offset in screens times half the card's width.
    val shift = (motion.paging.value - step) * framePitch(size.width) * (840f / 1920f)
    translate(left = shift) { this@drawWithContent.drawContent() }
}

/** How much a card is dimmed while another one has the middle of the screen. */
private const val ASIDE_DIM = 0.3f

/**
 * What lies over a card's picture. In the middle it has the shade the words sit on; to the side it is
 * dimmed instead, and a slide moves it from one to the other, so a card that lands as the page
 * already looks like it. [strength] is the shade's own, for a page that fades it.
 */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCinemaCardShade(
    scrim: ImageBitmap,
    motion: CinemaPageMotion,
    step: Int,
    strength: Float = 1f
) {
    val aside = kotlin.math.abs(motion.paging.value - step).coerceIn(0f, 1f)
    drawStretched(scrim, strength * (1f - aside))
    if (aside > 0f) drawRect(CinemaTokens.Page, alpha = ASIDE_DIM * aside)
    drawCinemaCardEdge(motion.wide.value)
}

/** A title's picture on its card. */
@Composable
private fun CinemaCardArt(url: String?, widthPx: Int, heightPx: Int, modifier: Modifier, onShown: (() -> Unit)? = null) {
    if (url.isNullOrBlank()) return
    val context = LocalContext.current
    // The request the page itself makes, so a card that lands finds its picture already decoded.
    val request = remember(url, widthPx, heightPx) { detailsBackdropRequest(context, url, widthPx, heightPx) }
    AsyncImage(
        model = request,
        imageLoader = com.nuvio.tv.core.cache.rememberBackgroundImageLoader(),
        contentDescription = null,
        contentScale = ContentScale.Crop,
        alignment = Alignment.TopEnd,
        onSuccess = { onShown?.invoke() },
        onError = { onShown?.invoke() },
        modifier = modifier
    )
}

/**
 * The titles either side, showing at the edges of the screen, and the ones beyond them, which come
 * into view at the edge as a neighbour slides to the middle.
 */
@Composable
internal fun CinemaNeighbourCards(
    neighbours: CinemaNeighbours?,
    motion: CinemaPageMotion,
    scrim: ImageBitmap,
    widthPx: Int,
    heightPx: Int
) {
    if (neighbours == null) return
    val gone by remember(motion) { androidx.compose.runtime.derivedStateOf { motion.wide.value >= 1f } }
    if (gone) return
    // The page and the cards that can be seen load first.
    var beyond by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(300)
        beyond = true
    }
    // The space round the cards takes on the colours of the title sliding in.
    for ((step, title) in listOf(-1 to neighbours.previous, 1 to neighbours.next)) {
        if (title != null) CinemaBlurredArrival(title, step, motion)
    }
    val cards = listOf(
        -2 to neighbours.beforePrevious.takeIf { beyond },
        2 to neighbours.afterNext.takeIf { beyond },
        -1 to neighbours.previous,
        1 to neighbours.next
    )
    for ((step, title) in cards) {
        if (title == null) continue
        androidx.compose.runtime.key(step) {
            Box(
                Modifier
                    .fillMaxSize()
                    .cinemaFrame(motion, step)
                    .drawWithContent {
                        drawRect(CinemaTokens.Background)
                        drawContent()
                        drawCinemaCardShade(scrim, motion, step)
                    }
            ) {
                CinemaCardArt(
                    title.backdropUrl, widthPx, heightPx,
                    Modifier.fillMaxSize().cinemaParallax(motion, step)
                )
            }
        }
    }
}

/** The surround of the title [step] along, blending in over the page's own as it slides to the middle. */
@Composable
private fun CinemaBlurredArrival(title: MetaPreview, step: Int, motion: CinemaPageMotion) {
    val context = LocalContext.current
    val picture = title.backdropUrl?.takeIf { it.isNotBlank() } ?: return
    val request = remember(picture) { softBackdropRequest(context, picture) }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize().graphicsLayer {
            alpha = (motion.paging.value * step).coerceIn(0f, 1f)
            compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
        }
    )
}

/**
 * The shade text sits on: darkest at the lower left. Baked small and stretched, so it is one
 * blended draw instead of two full-screen gradients.
 */
private const val SCRIM_STRENGTH = 0.7f

internal fun cinemaScrim(rtl: Boolean): ImageBitmap {
    val slot = if (rtl) 1 else 0
    return bakedScrims[slot] ?: bakeCinemaScrim(rtl).also { bakedScrims[slot] = it }
}

/** The shade is the same on every page, so it is made once, ahead of the first page that opens. */
private val bakedScrims = arrayOfNulls<ImageBitmap>(2)

private fun bakeCinemaScrim(rtl: Boolean): ImageBitmap {
    val w = 192
    val h = 108
    fun ramp(at: Float, vararg stops: Pair<Float, Float>): Float {
        if (at <= stops.first().first) return stops.first().second
        for (i in 1 until stops.size) {
            val (x1, y1) = stops[i]
            if (at <= x1) {
                val (x0, y0) = stops[i - 1]
                return y0 + (y1 - y0) * (at - x0) / (x1 - x0)
            }
        }
        return stops.last().second
    }
    val pixels = IntArray(w * h)
    for (y in 0 until h) {
        val v = (y + 0.5f) / h
        val below = ramp(
            v, 0.64f to 0f, 0.71f to 0.03f, 0.78f to 0.14f, 0.84f to 0.27f,
            0.91f to 0.41f, 0.95f to 0.54f, 1f to 0.68f
        )
        for (x in 0 until w) {
            val u = ((if (rtl) w - 1 - x else x) + 0.5f) / w
            val side = ramp((u * 0.41f - (v - 0.6f) * 0.1f) / 0.1781f, 0f to 0.14f, 1f to 0f)
            val away = (0.667f - u) / 0.5625f
            val corner = ramp(
                kotlin.math.sqrt(v * v + away * away) / 1.88f,
                0f to 0f, 0.19f to 0.04f, 0.36f to 0.15f, 0.51f to 0.3f, 0.53f to 0.33f,
                0.65f to 0.49f, 0.77f to 0.67f, 0.89f to 0.85f, 1f to 1f
            )
            // Held well short of black, so the artwork still shows in full behind the title.
            val alpha = SCRIM_STRENGTH * (1f - (1f - below) * (1f - side) * (1f - corner))
            pixels[y * w + x] = (alpha * 255f + 0.5f).toInt().coerceIn(0, 255) shl 24
        }
    }
    return Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888).asImageBitmap()
}

/** The card's outline while the page is one; [wide] is 1 when it fills the screen. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.cinemaCardPath(wide: Float): androidx.compose.ui.graphics.Path {
    val rest = (1f - wide).coerceIn(0f, 1f)
    val side = FrameSide.toPx() * rest
    val radius = CornerRadius(FrameRadius.toPx() * rest)
    return androidx.compose.ui.graphics.Path().apply {
        addRoundRect(
            androidx.compose.ui.geometry.RoundRect(
                side, FrameTop.toPx() * rest, size.width - side, size.height + radius.y, radius
            )
        )
    }
}

/** The page's own colour everywhere but the card, so a trailer underneath shows only inside it. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawAroundCinemaCard(wide: Float) {
    clipPath(cinemaCardPath(wide), androidx.compose.ui.graphics.ClipOp.Difference) { drawRect(CinemaTokens.Page) }
}

/**
 * Fills the space round the card with a heavily blurred, darkened copy of its artwork instead of
 * the flat page colour. While [cutCard] is true the card itself is left clear, so a trailer
 * playing underneath still shows through it.
 */
@Composable
internal fun CinemaBlurredSurround(artworkUrl: String?, motion: CinemaPageMotion, cutCard: () -> Boolean) {
    if (artworkUrl.isNullOrBlank()) return
    val gone by remember(motion) { androidx.compose.runtime.derivedStateOf { motion.wide.value >= 1f } }
    if (gone) return
    val context = LocalContext.current
    val request = remember(artworkUrl) { softBackdropRequest(context, artworkUrl) }
    // Artwork that changes as the details come in replaces the picture here once it has loaded.
    var shown by remember { mutableStateOf(motion.surround ?: request) }
    androidx.compose.runtime.LaunchedEffect(request, motion) {
        if (shown != request && context.imageLoader.execute(request) is SuccessResult) shown = request
        motion.surround = shown
    }
    AsyncImage(
        model = shown,
        contentDescription = null,
        contentScale = ContentScale.Crop,
        modifier = Modifier.fillMaxSize().drawWithContent {
            val wide = motion.wide.value
            if (wide >= 1f) return@drawWithContent
            if (cutCard()) {
                clipPath(cinemaCardPath(wide), androidx.compose.ui.graphics.ClipOp.Difference) {
                    this@drawWithContent.drawContent()
                }
            } else {
                drawContent()
            }
        }
    )
}

/** The hairline round the top and sides of the page while it is a card; [wide] is 1 when it is not. */
internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawCinemaCardEdge(wide: Float) {
    val rest = 1f - wide
    if (rest <= 0f) return
    val line = 1.dp.toPx()
    val side = FrameSide.toPx() * rest + line / 2f
    val top = FrameTop.toPx() * rest + line / 2f
    val radius = FrameRadius.toPx() * rest
    drawRoundRect(
        color = Color.White,
        topLeft = androidx.compose.ui.geometry.Offset(side, top),
        size = androidx.compose.ui.geometry.Size(size.width - 2f * side, size.height + radius),
        cornerRadius = CornerRadius(radius),
        alpha = 0.28f * rest,
        style = androidx.compose.ui.graphics.drawscope.Stroke(line)
    )
}

internal fun androidx.compose.ui.graphics.drawscope.DrawScope.drawStretched(image: ImageBitmap, alpha: Float) {
    if (alpha <= 0f) return
    drawImage(
        image,
        dstSize = IntSize(size.width.toInt(), size.height.toInt()),
        alpha = alpha,
        filterQuality = FilterQuality.Low
    )
}

/**
 * The artwork as a soft, dark wash behind the rows; made once, at a size that costs nothing to draw.
 * [Light] keeps more of the picture: the title page shows its backdrop through a lighter blur.
 */
private class SoftBackdrop(
    private val w: Int,
    private val h: Int,
    private val blurRadius: Int,
    private val brightness: Float,
    private val vignette: Float,
    name: String,
    private val zoom: Float = 1.25f
) : Transformation() {
    override val cacheKey = name

    companion object {
        val Strong = SoftBackdrop(96, 54, 9, 0.62f, 0.72f, "cinemaSoftBackdrop1")
        /** Behind the detail page's rows: a faint blur that leaves the artwork easy to make out. */
        val Light = SoftBackdrop(480, 270, 2, 0.8f, 0.3f, "cinemaSoftBackdropLight3", zoom = 1f)
    }

    override suspend fun transform(input: Bitmap, size: coil3.size.Size): Bitmap {
        val small = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val scale = maxOf(w / input.width.toFloat(), h / input.height.toFloat()) * zoom
        val dw = input.width * scale
        val dh = input.height * scale
        val left = (w - dw) / 2f
        val top = (h - dh) / 2f
        android.graphics.Canvas(small).drawBitmap(
            input, null, RectF(left, top, left + dw, top + dh), Paint(Paint.FILTER_BITMAP_FLAG)
        )
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        small.recycle()
        PictureBlur.soften(pixels, w, h, blurRadius)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16 and 255).toFloat()
            val g = (p shr 8 and 255).toFloat()
            val b = (p and 255).toFloat()
            val luma = 0.2126f * r + 0.7152f * g + 0.0722f * b
            fun tone(c: Float) = ((luma + (c - luma) * 1.3f) * brightness).toInt().coerceIn(0, 255)
            pixels[i] = (255 shl 24) or (tone(r) shl 16) or (tone(g) shl 8) or tone(b)
        }
        val washed = Bitmap.createBitmap(pixels, w, h, Bitmap.Config.ARGB_8888)
        val output = Bitmap.createBitmap(w * 2, h * 2, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        canvas.drawBitmap(washed, null, RectF(0f, 0f, w * 2f, h * 2f), paint)
        washed.recycle()
        // Light falls from the top middle.
        paint.shader = RadialGradient(
            0f, 0f, w * 2f,
            intArrayOf((0.12f * vignette / 0.72f * 255).toInt() shl 24, (vignette * 255).toInt() shl 24),
            floatArrayOf(0f, 0.55f),
            Shader.TileMode.CLAMP
        )
        canvas.translate(w.toFloat(), 0f)
        canvas.drawRect(-w.toFloat(), 0f, w.toFloat(), h * 2f, paint)
        // It covers all that is under it, and then needs no blending with that.
        output.setHasAlpha(false)
        return output
    }
}

internal fun softBackdropRequest(context: Context, url: String?, light: Boolean = false): ImageRequest =
    ImageRequest.Builder(context)
        // Made small and blurred, so a small copy of the artwork does, and is here far sooner.
        .data(url?.let { smallArtworkUrl(it) ?: it })
        .crossfade(false)
        .size(if (light) 960 else 320, if (light) 540 else 180)
        .allowHardware(false)
        .transformations(if (light) SoftBackdrop.Light else SoftBackdrop.Strong)
        .build()

/**
 * The artwork behind the rows, lightly blurred, which comes up with them over the sharp one. It is there ahead of
 * that, unseen: only its strength changes as the page scrolls.
 */
@Composable
internal fun CinemaRowsBackdrop(artworkUrl: String?, motion: CinemaPageMotion) {
    val context = LocalContext.current
    // A lighter blur, so the backdrop (AIOMetadata's while it is used everywhere) shows through.
    val request = remember(context, artworkUrl) { softBackdropRequest(context, artworkUrl, light = true) }
    var ready by remember { mutableStateOf(false) }
    androidx.compose.runtime.LaunchedEffect(request, motion) {
        // Ready before the rows come up, but after everything seen first.
        kotlinx.coroutines.delay(600)
        val picture = if (artworkUrl.isNullOrBlank()) null else context.imageLoader.execute(request).image
        ready = true
        val bitmap = (picture as? coil3.BitmapImage)?.bitmap ?: return@LaunchedEffect
        // Handed to the GPU now, and again as the card opens, not in the first frame of the scroll.
        androidx.compose.runtime.snapshotFlow { motion.framed }.collectLatest { bitmap.prepareToDraw() }
    }
    val rowsShown by remember(motion) { androidx.compose.runtime.derivedStateOf { motion.low.value > 0f } }
    if (!ready && !rowsShown) return
    var loaded by remember(request) { mutableStateOf(false) }
    androidx.compose.runtime.DisposableEffect(request, motion) { onDispose { motion.rowsPicture = false } }
    AsyncImage(
        model = request,
        contentDescription = null,
        contentScale = ContentScale.FillBounds,
        onSuccess = {
            loaded = true
            motion.rowsPicture = true
        },
        modifier = Modifier
            .fillMaxSize()
            .graphicsLayer {
                alpha = motion.low.value
                // A single picture needs no screen-sized buffer to fade in.
                compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
            }
            .drawBehind { if (!loaded) drawRect(Color(0xFF0B0C0C)) }
    )
}

/** Centres the pictures of the focused row; the hero and anything asking for nothing stay put. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberCinemaDetailSpec(still: State<Boolean>, canScrollBackward: () -> Boolean): BringIntoViewSpec =
    remember(still) {
        object : BringIntoViewSpec {
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override val scrollAnimationSpec = CinemaTokens.productFollow
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                if (still.value || size <= 0.5f) return 0f
                val distance = offset + size / 2f - containerSize * CinemaDetailSize.CENTRE
                return when {
                    kotlin.math.abs(distance) < 1f -> 0f
                    distance < 0f && !canScrollBackward() -> 0f
                    else -> distance
                }
            }
        }
    }

/** Whatever is focused inside, the row rests with the point [anchor] below its top in mid-screen. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun Modifier.cinemaRowAnchor(anchor: Dp, held: Boolean = false): Modifier {
    val px = with(LocalDensity.current) { anchor.toPx() }
    val responder = remember(px, held) {
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect): Rect =
                if (held) Rect.Zero else Rect(localRect.left, px - 10f, localRect.right, px + 10f)

            override suspend fun bringChildIntoView(localRect: () -> Rect?) = Unit
        }
    }
    return bringIntoViewResponder(responder)
}

/** Fades in as the rows come up over the artwork; used by the first row's title and the season list. */
internal fun Modifier.showWhenLow(motion: CinemaPageMotion?): Modifier =
    if (motion == null) this else graphicsLayer {
        alpha = motion.low.value
        // Each thing drawn in it fades for itself, without a buffer for all of them.
        compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
    }

/** A row of the page: its title, then the cards. */
@Composable
internal fun CinemaDetailRow(
    title: String,
    first: Boolean,
    modifier: Modifier = Modifier,
    gap: Dp = CinemaRowGap,
    content: @Composable () -> Unit
) {
    val focused = remember { mutableStateOf(false) }
    Column(
        modifier
            .fillMaxWidth()
            .onFocusChanged { focused.value = it.hasFocus }
            .padding(bottom = gap)
    ) {
        Box(Modifier.showWhenLow(LocalCinemaPage.current.takeIf { first }).padding(bottom = 5.dp)) {
            CinemaRowHeader(title, focused)
        }
        content()
    }
}

/** The page while its title is fetched: the same card, with the [words] already known about it. */
@Composable
internal fun CinemaLoadingPage(
    artworkUrl: String?,
    neighbours: CinemaNeighbours?,
    motion: CinemaPageMotion,
    words: (@Composable () -> Unit)? = null,
    alpha: () -> Float
) {
    val density = LocalDensity.current
    val configuration = androidx.compose.ui.platform.LocalConfiguration.current
    val widthPx = with(density) { configuration.screenWidthDp.dp.roundToPx() }
    val heightPx = with(density) { configuration.screenHeightDp.dp.roundToPx() }
    val scrim = remember { cinemaScrim(false) }
    // Nothing on the page can take focus yet, and Left and Right have to reach it all the same.
    val catcher = remember { androidx.compose.ui.focus.FocusRequester() }
    androidx.compose.runtime.LaunchedEffect(Unit) { catcher.requestFocusAfterFrames() }
    Box(
        Modifier.fillMaxSize().focusRequester(catcher).focusable()
            .graphicsLayer { this.alpha = alpha() }.background(CinemaTokens.Page)
    ) {
        CinemaBlurredSurround(artworkUrl, motion) { false }
        CinemaNeighbourCards(neighbours, motion, scrim, widthPx, heightPx)
        Box(
            Modifier.fillMaxSize().cinemaFrame(motion).drawWithContent {
                drawRect(CinemaTokens.Background)
                drawContent()
                drawCinemaCardShade(scrim, motion, 0)
            }
        ) {
            // With its artwork there the page can be seen, and what is known of the title with it.
            // Under a trailer it stays out of sight and is not waited for.
            val artworkReady = com.nuvio.tv.ui.navigation.LocalKnownArtworkReady.current
            CinemaCardArt(artworkUrl, widthPx, heightPx, Modifier.fillMaxSize().cinemaParallax(motion)) {
                if (alpha() >= 1f) artworkReady?.invoke()
            }
        }
        if (words != null) {
            val cardInfo = com.nuvio.tv.ui.navigation.LocalCardInfo.current
            Box(
                Modifier.fillMaxSize().graphicsLayer {
                    this.alpha = cardInfo?.value ?: 1f
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                }
            ) {
                androidx.compose.runtime.CompositionLocalProvider(LocalCinemaPage provides motion, content = words)
            }
        }
    }
}

/* ---- Over the artwork ---- */

private val MetaStyle = cinemaText(16f, 20f, FontWeight.SemiBold)
private val DetailStyle = cinemaText(15f, 19f, FontWeight.Medium)
private val BadgeStyle = cinemaText(11f, 14f, FontWeight.Bold)
private val Faint = Color.White.copy(alpha = 0.45f)

@Composable
internal fun CinemaFactBadge(text: String, filled: Boolean = false) {
    val shape = RoundedCornerShape(2.5.dp)
    Text(
        text = text,
        style = BadgeStyle,
        maxLines = 1,
        color = if (filled) CinemaTokens.TextOnLight else Color.White.copy(alpha = 0.7f),
        modifier = Modifier
            .then(
                if (filled) Modifier.background(Color.White.copy(alpha = 0.6f), shape)
                else Modifier.border(0.75.dp, Faint, shape)
            )
            .padding(horizontal = 5.dp, vertical = 1.5.dp)
    )
}

/** "TV Show · Drama · Thriller" and the ratings. */
@Composable
internal fun CinemaKindLine(meta: Meta, imdb: Float?, tmdb: Float?, modifier: Modifier = Modifier) {
    val context = LocalContext.current
    val kind = when {
        meta.type == ContentType.MOVIE -> stringResource(R.string.cinema_kind_movie)
        meta.type == ContentType.SERIES || meta.type == ContentType.TV -> stringResource(R.string.cinema_kind_show)
        else -> null
    }
    val text = remember(meta.genres, kind) {
        (listOfNotNull(kind) + meta.genres.take(2).map { localizedGenreLabel(context, it) }).joinToString(" · ")
    }
    Row(modifier, Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        Text(text, style = MetaStyle, color = Color.White, maxLines = 1)
        imdb?.let { CinemaFactBadge("IMDb " + String.format(java.util.Locale.getDefault(), "%.1f", it)) }
        tmdb?.let { CinemaFactBadge("TMDB " + (it * 10).toInt()) }
    }
}

/** "2022 · 46m · Returning" and the age rating. */
@Composable
internal fun CinemaDateLine(parts: List<String>, badges: List<String>, modifier: Modifier = Modifier) {
    if (parts.isEmpty() && badges.isEmpty()) return
    Row(modifier, Arrangement.spacedBy(7.dp), Alignment.CenterVertically) {
        if (parts.isNotEmpty()) {
            Text(
                parts.joinToString(" · "), style = DetailStyle, color = Color.White.copy(alpha = 0.8f), maxLines = 1
            )
        }
        badges.forEach { CinemaFactBadge(it) }
    }
}

@Composable
internal fun CinemaStarring(meta: Meta, modifier: Modifier = Modifier) {
    val names = remember(meta.castMembers, meta.cast) {
        val people = meta.castMembers
            .filterNot { it.character in setOf("Creator", "Director", "Writer") }
            .map { it.name }
        people.ifEmpty { meta.cast }.take(3).joinToString(", ")
    }
    val directors = remember(meta.director) { meta.director.take(2).joinToString(", ") }
    if (names.isBlank() && directors.isBlank()) return
    val label = stringResource(R.string.cinema_detail_starring)
    val directorLabel = stringResource(R.string.cast_role_director)
    val text: AnnotatedString = remember(names, directors, label, directorLabel) {
        buildAnnotatedString {
            fun line(heading: String, people: String) {
                if (people.isBlank()) return
                if (length > 0) append("\n")
                withStyle(SpanStyle(color = Faint)) { append("$heading ") }
                append(people)
            }
            line(label, names)
            line(directorLabel, directors)
        }
    }
    Text(
        text = text,
        style = cinemaText(14.5f, 20f, FontWeight.Medium),
        color = Color.White,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.width(280.dp)
    )
}

/** The title's lettering in the middle of the page top while the rows are up. */
@Composable
internal fun CinemaPageTitle(meta: Meta, modifier: Modifier = Modifier) {
    // Large lettering: the page top is empty while the rows are up.
    Box(modifier.fillMaxWidth().height(140.dp).showWhenLow(LocalCinemaPage.current), Alignment.Center) {
        TitleArt(
            name = meta.name, logo = meta.logo, maxWidth = 640.dp, maxHeight = 140.dp, fontSize = 64f,
            alignment = Alignment.Center
        )
    }
}

/* ---- The last rows ---- */

// Keep the tint inside the clipped content. A platform elevation shadow on
// transparent text would leave a second rectangle behind the highlight.
@Composable
internal fun CinemaTextPanel(
    modifier: Modifier,
    onClick: () -> Unit,
    scale: Float = 1.09f,
    episode: Boolean = false,
    content: @Composable () -> Unit
) {
    val focused = remember { mutableStateOf(false) }
    val lift = rememberFocusMotion(1f, CinemaTokens::cardFocus) { focused.value }
    LightweightBoxCard(
        onClick = onClick,
        shape = RoundedCornerShape(if (episode) 10.dp else 15.dp),
        containerColor = Color.Transparent,
        cinemaScale = scale,
        cinemaCustomShadow = true,
        modifier = modifier.onFocusChanged { focused.value = it.isFocused },
        contentModifier = Modifier.drawBehind {
            drawRect(Color.White, alpha = (if (episode) 0f else 0.2f) + 0.2f * lift.value)
        }
    ) { content() }
}

@Composable
private fun CinemaPanel(
    width: Dp,
    height: Dp,
    scale: Float,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    Box(Modifier.padding(start = CinemaTokens.SideMargin)) {
        CinemaTextPanel(Modifier.size(width, height), onClick, scale, content = content)
    }
}

/** Where the picture comes from: opens the list of sources. */
@Composable
internal fun CinemaHowToWatch(meta: Meta, season: Int?, first: Boolean, onClick: () -> Unit) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val request = remember(meta.backdropUrl, density) {
        with(density) { cardArtRequest(context, meta.backdropUrl, 107.dp.roundToPx(), 59.dp.roundToPx()) }
    }
    CinemaDetailRow(stringResource(R.string.cinema_detail_how_to_watch), first) {
        CinemaPanel(280.dp, 79.dp, 1.07f, onClick) {
            Row(Modifier.fillMaxSize().padding(10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Box(Modifier.size(107.dp, 59.dp)) {
                    CardPicture(
                        request.takeUnless { meta.backdropUrl.isNullOrBlank() }, null,
                        Modifier.graphicsLayer { shape = RoundedCornerShape(7.dp); clip = true }
                    )
                }
                Column {
                    Text(
                        stringResource(R.string.cinema_detail_your_addons),
                        style = cinemaText(13.5f, 17f, FontWeight.SemiBold), color = Color.White, maxLines = 1
                    )
                    Text(
                        stringResource(R.string.cinema_detail_pick_source),
                        style = cinemaText(11f, 15f), color = Color.White.copy(alpha = 0.6f), maxLines = 1
                    )
                    Text(
                        if (season != null && season > 0) stringResource(R.string.episodes_season, season)
                        else stringResource(R.string.cinema_kind_movie),
                        style = cinemaText(11f, 15f), color = Color.White.copy(alpha = 0.6f), maxLines = 1
                    )
                }
            }
        }
    }
}

/** The whole synopsis, then the facts. Ends the page. */
@Composable
internal fun CinemaAbout(
    meta: Meta,
    runtime: String?,
    first: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    Column(modifier.fillMaxWidth()) {
        // The card rests near the top so the facts below it are on screen too.
        Box(Modifier.cinemaRowAnchor(235.dp)) {
            CinemaDetailRow(stringResource(R.string.cinema_detail_about), first, gap = 24.dp) {
                CinemaPanel(280.dp, 146.dp, 1.09f, onClick) {
                    Column(Modifier.fillMaxSize().padding(start = 11.dp, end = 11.dp, top = 9.dp, bottom = 10.dp)) {
                        Text(
                            meta.name, style = cinemaText(15.5f, 19f, FontWeight.SemiBold), color = Color.White,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            remember(meta.genres) {
                                meta.genres.take(3).joinToString(", ") { localizedGenreLabel(context, it) }
                            },
                            style = cinemaText(11.5f, 15f), color = Color.White.copy(alpha = 0.55f), maxLines = 1
                        )
                        Text(
                            meta.description.orEmpty(),
                            style = cinemaText(11.75f, 15f), color = Color.White,
                            maxLines = 5, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(top = 14.dp)
                        )
                    }
                }
            }
        }
        val facts = buildList {
            add(stringResource(R.string.cinema_detail_information) to listOf(
                stringResource(R.string.cinema_detail_status) to
                    metaStatusLabel(meta.status, isSeries = meta.type != ContentType.MOVIE),
                stringResource(R.string.cinema_detail_released) to
                    (meta.released?.let(::cinemaDate) ?: meta.releaseInfo),
                stringResource(R.string.cinema_detail_run_time) to runtime,
                stringResource(R.string.cinema_detail_rated) to meta.ageRating,
                stringResource(R.string.cinema_detail_region) to meta.country?.let(::normalizeCountryLabel)
            ))
            add(stringResource(R.string.cinema_detail_languages) to listOf(
                stringResource(R.string.cinema_detail_original_audio) to meta.language?.let(::languageName),
                stringResource(R.string.cinema_detail_audio) to stringResource(R.string.cinema_detail_audio_value),
                stringResource(R.string.cinema_detail_subtitles) to stringResource(R.string.cinema_detail_subtitles_value)
            ))
            add(stringResource(R.string.cinema_detail_credits) to listOf(
                stringResource(R.string.cast_role_director) to meta.director.take(3).joinToString(", "),
                stringResource(R.string.cast_role_writer) to meta.writer.take(3).joinToString(", "),
                stringResource(R.string.cinema_detail_studio) to
                    (meta.networks + meta.productionCompanies).take(3).joinToString(", ") { it.name }
            ))
            // Only a movie whose figures are known gets this column; the others share the width without it.
            val budget = usdAmount(meta.budget)
            val revenue = usdAmount(meta.revenue)
            if (budget != null || revenue != null) add(stringResource(R.string.cinema_detail_box_office) to listOf(
                stringResource(R.string.cinema_detail_budget) to budget,
                stringResource(R.string.cinema_detail_revenue) to revenue
            ))
        }
        Row(
            Modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.22f))
                .padding(start = 40.dp, end = 40.dp, top = 19.dp, bottom = 40.dp),
            Arrangement.spacedBy(20.dp)
        ) {
            facts.forEach { (heading, lines) ->
                val shown = lines.filter { !it.second.isNullOrBlank() }
                Column(Modifier.weight(1f)) {
                    if (shown.isEmpty()) return@Column
                    Text(
                        heading, style = cinemaText(18f, 22f, FontWeight.Bold),
                        color = Color.White.copy(alpha = 0.6f), modifier = Modifier.padding(bottom = 17.dp)
                    )
                    shown.forEach { (name, value) ->
                        Text(name, style = cinemaText(11.5f, 15f), color = Color.White.copy(alpha = 0.4f))
                        Text(
                            value.orEmpty(), style = cinemaText(11.5f, 15f), color = Color.White.copy(alpha = 0.78f),
                            maxLines = 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(bottom = 14.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun languageName(code: String): String =
    if (code.length in 2..3) {
        java.util.Locale(code).getDisplayLanguage(java.util.Locale.getDefault()).ifBlank { code }
    } else {
        code
    }

/** "$94,000,000", as TMDB writes it; null for an unknown (or zero) amount. */
internal fun usdAmount(amount: Long?): String? =
    amount?.takeIf { it > 0L }?.let { "$" + String.format(java.util.Locale.US, "%,d", it) }

internal fun cinemaDate(iso: String): String? = runCatching {
    val day = java.time.LocalDate.parse(iso.take(10))
    day.format(
        java.time.format.DateTimeFormatter
            .ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
            .withLocale(java.util.Locale.getDefault())
    )
}.getOrNull()

/** The states behind [CinemaPageMotion], kept by the screen so loading and the page share them. */
@Composable
internal fun rememberCinemaPageMotion(framed: Boolean, low: () -> Boolean, paging: Animatable<Float, *>): CinemaPageMotion {
    val wide = animateFloatAsState(
        if (framed) 0f else 1f, tween(CINEMA_PAGE_MS, easing = androidx.compose.animation.core.LinearEasing), label = "pageWide"
    )
    val frame = com.nuvio.tv.ui.navigation.LocalCardFrame.current
    androidx.compose.runtime.DisposableEffect(frame, wide) {
        frame?.value = wide
        onDispose { frame?.value = null }
    }
    // Changes in the middle of a scroll, so it is followed here instead of composing the page.
    val latestLow = androidx.compose.runtime.rememberUpdatedState(low)
    val lowMotion = remember {
        Animatable(if (androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation { low() }) 1f else 0f)
    }
    androidx.compose.runtime.LaunchedEffect(lowMotion) {
        androidx.compose.runtime.snapshotFlow { latestLow.value() }
            .collectLatest { lowMotion.animateTo(if (it) 1f else 0f, tween(400)) }
    }
    val lowState = remember(lowMotion) { lowMotion.asState() }
    val framedState = androidx.compose.runtime.rememberUpdatedState(framed)
    return remember(framedState, wide, lowState, paging) {
        CinemaPageMotion(wide, lowState, paging.asState(), framedState)
    }
}

/** The arrow and words at the top of the card while its trailer plays: Up opens it with controls. */
@androidx.compose.runtime.Composable
internal fun CinemaPressUpHint() {
    val arrow = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    val words = androidx.compose.runtime.remember { androidx.compose.animation.core.Animatable(0f) }
    androidx.compose.runtime.LaunchedEffect(Unit) {
        arrow.animateTo(1f, androidx.compose.animation.core.tween(500))
        words.animateTo(1f, androidx.compose.animation.core.tween(300))
    }
    val grey = androidx.compose.ui.graphics.Color(0xFFD9D9D9)
    androidx.compose.foundation.layout.Column(
        Modifier.fillMaxWidth().padding(top = 32.dp),
        horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally
    ) {
        androidx.compose.foundation.Canvas(
            Modifier.size(26.dp, 12.dp).graphicsLayer { alpha = arrow.value }
        ) {
            val edge = 2.5.dp.toPx()
            val peak = androidx.compose.ui.geometry.Offset(size.width / 2, edge)
            for (x in floatArrayOf(edge, size.width - edge)) drawLine(
                grey, androidx.compose.ui.geometry.Offset(x, size.height - edge), peak, edge,
                androidx.compose.ui.graphics.StrokeCap.Round
            )
        }
        androidx.tv.material3.Text(
            androidx.compose.ui.res.stringResource(com.nuvio.tv.R.string.cinema_press_up_hint),
            color = grey,
            style = androidx.compose.ui.text.TextStyle(
                fontSize = 12.sp,
                shadow = androidx.compose.ui.graphics.Shadow(
                    androidx.compose.ui.graphics.Color(0x80000000), androidx.compose.ui.geometry.Offset(0f, 2f), 5f
                )
            ),
            modifier = Modifier.padding(top = 4.dp).graphicsLayer {
                alpha = words.value
                translationY = 10.dp.toPx() * (1f - words.value)
            }
        )
    }
}
