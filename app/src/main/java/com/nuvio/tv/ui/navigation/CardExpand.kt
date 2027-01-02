package com.nuvio.tv.ui.navigation

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.RectF
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.PixelCopy
import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlin.math.roundToInt
import coil3.imageLoader
import coil3.request.ImageRequest
import coil3.toBitmap
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import com.nuvio.tv.data.mediaserver.ServerCatalog
import com.nuvio.tv.ui.components.CinemaCardRest
import com.nuvio.tv.ui.components.CinemaMenuAnchor
import com.nuvio.tv.ui.screens.detail.CinemaShelf
import com.nuvio.tv.ui.screens.detail.FrameRadius
import com.nuvio.tv.ui.screens.detail.FrameSide
import com.nuvio.tv.ui.screens.detail.FrameTop
import com.nuvio.tv.ui.theme.CinemaTokens

private const val SOURCE = "cinema.source"
private const val BOUNDS = "cinema.bounds"
private const val HERO = "cinema.hero"

/** After a row's glide has ended, and before the page is built and takes the focus from the card. */
private const val CARD_SETTLED_MS = 400L

/**
 * [hero] is a title opened from the home hero: its "card" is the hero's own full-screen picture,
 * so the page settles out of it into its frame instead of growing out of a poster.
 */
internal data class CardPath(
    val source: String,
    val detail: String,
    val bounds: Rect,
    val hero: Boolean = false,
    /** How far what was pressed is rounded, in pixels. Null for a poster, which is as all cards are. */
    val corner: Float? = null
) {
    fun connects(from: NavBackStackEntry, to: NavBackStackEntry) =
        (source == from.id && detail == to.id) || (detail == from.id && source == to.id)
}

internal class CardExpand(
    /** The same for the streams page, which opens out of a Play button, over the same pages. */
    val streams: CardExpand? = null
) {
    var path by mutableStateOf<CardPath?>(null)

    /** The card's overall colour; the card grows in it until the title's artwork is ready. */
    var tint by mutableStateOf<Color?>(null)

    /** A picture of the focused card, keyed by the screen it sits on. */
    var poster by mutableStateOf<Pair<String, ImageBitmap>?>(null)

    /** The title page [art] belongs to; paging on to another title must not close into it. */
    var artFor: String? = null

    /** The title's full-size artwork, when it was already loaded while the card had focus. */
    var art by mutableStateOf<ImageBitmap?>(null)

    /** Home's hero was showing the title [artFor] as it was opened, so its page has words from the start. */
    var known by mutableStateOf(false)

    /** How far the card has grown into its page, 0 to 1. Null with no page open. */
    var grown by mutableStateOf<State<Float>?>(null)

    /** The page is on its way back into its card. */
    var closing by mutableStateOf(false)
}

/** How solid the page colour is behind a card that is [t] of the way to its page. */
internal fun pageColourAt(t: Float): Float = (t * 1.2f).coerceIn(0f, 1f)

/** The card is home but for less than a pixel or two. */
private const val HOME_AT = 0.005f

/**
 * For the page [entry] that titles open from. It stands still under the moving card, yet all of it
 * (artwork, its blurred copy, rows of cards, text) used to be painted anew for every frame, which is
 * more than the GPU of a cheap TV gets done in one. It is painted once, into a layer, and only that
 * is put on screen while the card moves. A page that does change is painted again as before.
 */
internal fun Modifier.underCard(expand: CardExpand, entry: String): Modifier {
    val page = underMoving(expand, entry)
    return if (expand.streams == null) page else page.underMoving(expand.streams, entry)
}

private fun Modifier.underMoving(expand: CardExpand, entry: String): Modifier = graphicsLayer {
    if (expand.path?.source != entry) return@graphicsLayer
    val t = expand.grown?.value ?: return@graphicsLayer
    when {
        // From the start of the wait, so that the layer is there before anything moves.
        expand.closing -> if (t > HOME_AT) compositingStrategy = CompositingStrategy.Offscreen
        t >= 1f -> Unit
        // Nothing of it can be seen any more.
        pageColourAt(t) >= 1f -> alpha = 0f
        else -> compositingStrategy = CompositingStrategy.Offscreen
    }
}

/**
 * The home hero's picture as it is on screen, shading included, so a title opened from the hero
 * can start as exactly what was there and blend into its page.
 */
internal object HeroExpand {
    class Shown(val url: String, val picture: ImageBitmap, val bounds: Rect)

    private var shown: Shown? = null

    /** The title the hero is opening, its backdrop and when. */
    private var launch: Triple<String, String, Long>? = null

    fun show(url: String?, picture: ImageBitmap?, bounds: Rect?) {
        shown = if (url != null && picture != null && bounds != null && !bounds.isEmpty) Shown(url, picture, bounds) else null
    }

    fun clear() {
        shown = null
    }

    /** Called by the hero just before it opens [id], whose backdrop is [url]. */
    fun launch(id: String, url: String?) {
        launch = url?.let { Triple(id, it, SystemClock.uptimeMillis()) }
    }

    /** The picture the title [id] opens out of, when the hero opened it a moment ago. */
    fun take(id: String?): Shown? {
        val (launched, url, at) = launch ?: return null
        launch = null
        val picture = shown ?: return null
        if (launched != id || SystemClock.uptimeMillis() - at > 1_500 || picture.url != url) return null
        return picture
    }
}

/** Called by the title page once its artwork can be seen. */
internal val LocalArtworkReady = staticCompositionLocalOf<(() -> Unit)?> { null }

/**
 * The same for the page that stands in while a title loads, when Home's hero was already showing
 * that title: what is known of it is shown at once instead of waiting for the rest.
 */
internal val LocalKnownArtworkReady = staticCompositionLocalOf<(() -> Unit)?> { null }

/** Average the card's pixels off the screen, so no card has to know its image. */
internal fun cardPicture(view: View, rect: Rect, onPicture: (ImageBitmap, Color) -> Unit) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    var context = view.context
    while (context !is Activity && context is ContextWrapper) context = context.baseContext
    val window = (context as? Activity)?.window ?: return
    val source = android.graphics.Rect(rect.left.toInt(), rect.top.toInt(), rect.right.toInt(), rect.bottom.toInt())
    if (!source.intersect(0, 0, window.decorView.width, window.decorView.height)) return
    val bitmap = Bitmap.createBitmap(source.width(), source.height(), Bitmap.Config.ARGB_8888)
    runCatching {
        PixelCopy.request(window, source, bitmap, { result ->
            if (result == PixelCopy.SUCCESS) onPicture(bitmap.asImageBitmap(), Color(average(bitmap)))
        }, Handler(Looper.getMainLooper()))
    }
}

private fun average(bitmap: Bitmap): Int {
    var r = 0
    var g = 0
    var b = 0
    for (y in 0 until 12) for (x in 0 until 8) {
        val p = bitmap.getPixel((x * 2 + 1) * bitmap.width / 16, (y * 2 + 1) * bitmap.height / 24)
        r += p shr 16 and 255
        g += p shr 8 and 255
        b += p and 255
    }
    return android.graphics.Color.rgb(r / 96, g / 96, b / 96)
}

/** Capture before focus moves. Each detail entry owns its return path, even through playback. */
@Composable
internal fun rememberCardExpand(
    navController: NavHostController,
    enabled: Boolean,
    streams: CardExpand? = null,
    /** Titles also open out of cards that are not Cinema's own, as on the page of a person or a network. */
    fromAnyCard: Boolean = false
): CardExpand {
    val expand = remember(navController, enabled, streams) { CardExpand(streams) }
    val view = LocalView.current
    DisposableEffect(expand) {
        var lastId: String? = null
        var previous: CardPath? = null
        val listener = NavController.OnDestinationChangedListener { controller, destination, args ->
            val entry = controller.currentBackStackEntry ?: return@OnDestinationChangedListener
            if (entry.id == lastId) return@OnDestinationChangedListener
            val from = lastId
            lastId = entry.id
            val pagedFrom = previous?.takeIf {
                CinemaShelf.paging && from == it.detail && controller.previousBackStackEntry?.id == it.source
            }
            val returning = previous?.takeIf { it.source == entry.id }
            previous = null
            expand.path = returning
            // The card lands flat and lifts again once it is home.
            if (returning != null) CinemaCardRest.until = SystemClock.uptimeMillis() + 350
            if (!enabled || destination.route != Screen.Detail.route) return@OnDestinationChangedListener
            val saved = entry.savedStateHandle
            val pushing = from != null && controller.previousBackStackEntry?.id == from
            var anchor: CinemaMenuAnchor.Card? = null
            if (pushing && !CinemaShelf.paging && args?.getString("playOnLoad") != "true" &&
                !ServerCatalog.isCollection(args?.getString("itemId"), args?.getString("itemType"))
            ) {
                val pressed = CinemaMenuAnchor.current()?.takeIf { it.hasFocus }
                    ?: if (fromAnyCard) CinemaMenuAnchor.heldIn(view.activityRoot()) else null
                val card = pressed?.windowBounds()?.takeUnless { it.isEmpty }
                if (card != null) anchor = pressed
                // The hero holds focus itself, so no card does while it opens a title.
                val hero = if (card == null) HeroExpand.take(args?.getString("itemId")) else null
                val reuse = HeroReuse.take(args?.getString("itemId")).takeIf { card != null }
                (card ?: hero?.bounds)?.let { rect ->
                        saved[SOURCE] = from
                        saved[BOUNDS] = RectF(rect.left, rect.top, rect.right, rect.bottom)
                        saved[HERO] = hero != null
                        expand.tint = null
                        expand.poster = null
                        expand.artFor = entry.id
                        expand.known = reuse != null
                        if (hero != null) {
                            // What is already on screen, minus the words: nothing to load or capture.
                            expand.art = hero.picture
                            return@let
                        }
                        val on = from.orEmpty()
                        cardPicture(view, rect) { picture, tint ->
                            expand.poster = on to picture
                            expand.tint = tint
                        }
                        // The hero's picture is decoded, so the card grows with it from the first frame.
                        expand.art = reuse?.art
                        if (reuse?.artUrl != null) {
                            reuse.load(view.context) { picture ->
                                if (expand.artFor == entry.id) expand.art = picture
                            }
                            return@let
                        }
                        CinemaShelf.backdropOf(args?.getString("itemId"))?.let { url ->
                            val context = view.context
                            val screen = context.resources.displayMetrics
                            context.imageLoader.enqueue(
                                ImageRequest.Builder(context)
                                    .data(url)
                                    .size(screen.widthPixels, screen.heightPixels)
                                    .target(onSuccess = { expand.art = it.toBitmap().asImageBitmap() })
                                    .build()
                            )
                        }
                    }
            }
            // Paging replaces the detail entry while the same shelf remains underneath.
            if (pagedFrom != null) {
                saved[SOURCE] = pagedFrom.source
                saved[HERO] = pagedFrom.hero
                val bounds = pagedFrom.bounds
                saved[BOUNDS] = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
            }
            val source = saved.get<String>(SOURCE) ?: return@OnDestinationChangedListener
            val rect = saved.get<RectF>(BOUNDS) ?: return@OnDestinationChangedListener
            previous = CardPath(
                source, entry.id, Rect(rect.left, rect.top, rect.right, rect.bottom), saved.get<Boolean>(HERO) == true
            )
            if (pushing && source == from) expand.path = previous
            val opened = previous
            val pressed = anchor
            if (pressed != null && opened != null) view.postDelayed({
                // A row still gliding as its card was pressed has stopped by now, further on than the
                // card was measured. The page closes to where the card has ended up.
                val now = pressed.takeIf { it.hasFocus }?.windowBounds()?.takeUnless { it.isEmpty }
                if (now != null && lastId == entry.id && previous === opened) {
                    val moved = opened.bounds.translate(now.center - opened.bounds.center)
                    if ((moved.topLeft - opened.bounds.topLeft).getDistance() > 1f) {
                        val settled = opened.copy(bounds = moved)
                        saved[BOUNDS] = RectF(moved.left, moved.top, moved.right, moved.bottom)
                        previous = settled
                        if (expand.path === opened) expand.path = settled
                    }
                }
            }, CARD_SETTLED_MS)
        }
        if (enabled) navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    return expand
}

internal val LocalNeighbourOffset = staticCompositionLocalOf<State<Float>?> { null }

/** The title's words and shading, which arrive after the artwork has grown into place. */
internal val LocalCardInfo = staticCompositionLocalOf<State<Float>?> { null }

internal val LocalCardLeaving = androidx.compose.runtime.compositionLocalOf { false }
internal val LocalCardFrame = staticCompositionLocalOf<androidx.compose.runtime.MutableState<State<Float>?>?> { null }

/**
 * Crop the growing artwork to the interpolated card without stretching a portrait into landscape.
 * All four corners share one radius so the GPU can clip it itself; a shape with differing corners
 * is clipped by path, which this class of TV cannot do at full screen every frame. The lower
 * corners slide off the bottom edge as the card grows.
 */
internal class CardCrop(val width: Float, val top: Float, val bottom: Float, val radius: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val x = (size.width - width) / 2f
        return Outline.Rounded(
            RoundRect(x, top, size.width - x, bottom, CornerRadius(radius))
        )
    }
}

/**
 * How the page is drawn when it is [t] of the way from [card] to a page of [page]: scaled by [scale]
 * and cropped to [width] by the rows from [top] to [bottom], all in the page's own pixels. At 0 that
 * is exactly the card, whatever its shape.
 */
internal class CardFit(t: Float, card: Rect, page: Size, side: Float, inset: Float) {
    private val span = page.width - 2f * side
    private val tall = (page.height - inset).coerceAtLeast(1f)
    private val shown = lerp(card.width, span, t)
    val scale = maxOf(lerp(card.height / tall, 1f, t), shown / span.coerceAtLeast(1f))
    val width = shown / scale

    /** What a card wider than the page leaves over, taken off evenly above and below its middle. */
    private val spare = ((tall - lerp(card.height, tall, t) / scale) / 2f).coerceAtLeast(0f)
    val top = inset + spare
    val bottom = page.height - spare
}

/**
 * A card growing into its page: it eases in, does most of the way at speed and settles without the
 * long tail of a spring, whose last pixels crept along while the page was being built.
 */
internal val openGlide: FiniteAnimationSpec<Float> =
    PacedSpec(tween(440, easing = CubicBezierEasing(0.3f, 0f, 0.1f, 1f)))
private val heroGlide: FiniteAnimationSpec<Float> = PacedSpec(CinemaTokens.cardOpen)

/** Between these the closing artwork turns into the card, which it is well before it has landed. */
private const val LANDING_FROM = 0.6f
private const val LANDING_BY = 0.1f
internal const val LANDED = 0.015f

/** The screen underneath is rebuilt on the first frame of closing, so the card waits that out. */
internal val closeSpring: FiniteAnimationSpec<Float> = PacedSpec(CinemaTokens.cardClose, waitNanos = 120_000_000L)

@Composable
internal fun AnimatedContentScope.CardTransition(
    expand: CardExpand,
    path: CardPath?,
    tint: Color?,
    art: ImageBitmap?,
    poster: ImageBitmap?,
    known: Boolean = false,
    content: @Composable () -> Unit
) {
    var ready by rememberSaveable { mutableStateOf(false) }
    // Never leave the card over a page whose artwork does not load.
    LaunchedEffect(Unit) {
        delay(3_000)
        ready = true
    }
    // The same picture is under the cover, so it can go at once; fading it paints the screen twice.
    // From the hero the cover is its shaded picture, not the page's own, so the two blend.
    val hero = path?.hero == true
    val cover = animateFloatAsState(
        if (ready) 0f else 1f, if (art != null && !hero) snap() else tween(if (hero) 320 else 150), label = "titleCover"
    )
    val markReady = remember { { ready = true } }
    // Fixed for the visit: a static local that changes would compose the whole page again.
    val markKnownReady = remember { markReady.takeIf { known } }
    // The placeholder's shimmer runs only while the cover can be seen, so a loaded page draws nothing extra.
    val shimmer = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(ready) {
        if (ready) return@LaunchedEffect
        while (true) {
            shimmer.snapTo(0f)
            shimmer.animateTo(1f, tween(1400, easing = LinearEasing))
        }
    }
    val coverBrushes = remember(tint) { placeholderColours(tint ?: CinemaTokens.Page) }
    // Keep the content at the same composition position when another route covers the title.
    val progress = transition.animateFloat(
        transitionSpec = {
            when {
                targetState != EnterExitState.Visible -> closeSpring
                hero -> heroGlide
                else -> openGlide
            }
        },
        label = "titleCard"
    ) { if (path == null || it == EnterExitState.Visible) 1f else 0f }
    val info = transition.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) tween(200, 200, LinearEasing)
            else tween(120, easing = LinearEasing)
        },
        label = "titleInfo"
    ) { if (path == null || it == EnterExitState.Visible) 1f else 0f }
    val offset = transition.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) tween(300, 600, CinemaTokens.easeOut)
            else tween(150, easing = CinemaTokens.easeOut)
        }, label = "neighbourOffset"
    ) { state ->
        when {
            path == null || state == EnterExitState.Visible -> 0f
            state == EnterExitState.PreEnter -> 40f
            else -> 100f
        }
    }
    // The page is heavy to build, so nothing is built while the card is moving.
    var composed by rememberSaveable { mutableStateOf(path == null) }
    LaunchedEffect(Unit) {
        val settled = if (hero) 0.98f else 0.999f
        snapshotFlow { progress.value }.first { it > settled }
        composed = true
    }
    // The words fade in once the page exists, not before it is there to be seen.
    val appeared = animateFloatAsState(if (composed) 1f else 0f, tween(120, easing = LinearEasing), label = "titleAppear")
    val words = remember(info, appeared) { derivedStateOf { info.value * appeared.value } }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val posterBrush = remember(poster) {
        poster?.let {
            it.asAndroidBitmap().prepareToDraw()
            androidx.compose.ui.graphics.ShaderBrush(
                android.graphics.BitmapShader(
                    it.asAndroidBitmap(), android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP
                )
            )
        }
    }
    // Known from the first frame of closing, before anything has moved.
    val leaving = path != null && transition.targetState != EnterExitState.Visible
    if (path != null) {
        // The page underneath follows the card, see [underCard].
        SideEffect {
            expand.grown = progress
            expand.closing = leaving
        }
    }
    DisposableEffect(expand, progress) {
        onDispose {
            if (expand.grown === progress) {
                expand.grown = null
                expand.closing = false
            }
        }
    }
    // The card's own picture comes up in the artwork as that shrinks into it, so what lands is the card.
    val landing = if (leaving && !hero && art != null) poster else null
    val backdrop = if (path == null) Modifier else Modifier
        .onGloballyPositioned { origin = it.positionInWindow() }
        .drawBehind {
            // Only while the card is moving: at rest the trailer plays underneath and must show through.
            val t = progress.value
            if (t >= 1f) return@drawBehind
            drawRect(CinemaTokens.Page, alpha = pageColourAt(t))
            // The card stays where it was under the growing artwork and goes in the last fifth.
            if (landing != null) return@drawBehind
            val brush = posterBrush ?: return@drawBehind
            val alpha = 1f - (5f * t - 4f).coerceIn(0f, 1f)
            val card = path.bounds
            translate(card.left - origin.x, card.top - origin.y) {
                drawRoundRect(brush, Offset.Zero, card.size, CornerRadius(CinemaTokens.CardRadius.toPx()), alpha = alpha)
            }
        }
    val frame = remember { mutableStateOf<State<Float>?>(null) }
    val artwork = if (path == null) Modifier else Modifier.graphicsLayer {
        val t = progress.value.coerceIn(0f, 1f)
        if (t < 1f && size.width > 0f && size.height > 0f) {
            val card = path.bounds
            // Scale by height and crop around the artwork's centre. The outer strips
            // remain visible briefly as the neighbouring cards slide away.
            val rest = (1f - (frame.value?.value ?: if (composed) 1f else 0f)).coerceIn(0f, 1f)
            val inset = FrameTop.toPx() * rest
            val fit = CardFit(t, card, size, FrameSide.toPx() * rest, inset)
            val scale = fit.scale
            // Let the side previews emerge continuously at the end of the
            // expansion and tuck back in before returning to the poster.
            val reveal = ((t - 0.8f) * 5f).coerceIn(0f, 1f)
            val mask = 1f - reveal * reveal * (3f - 2f * reveal)
            scaleX = scale
            scaleY = scale
            translationX = (card.center.x - origin.x - size.width / 2) * (1f - t)
            translationY = (card.center.y - origin.y - size.height / 2) * (1f - t) + inset * (t - scale) / 2
            // The hero's picture has square corners: it rounds off only as it settles into the frame.
            val from = if (path.hero) 0f else CinemaTokens.CardRadius.toPx()
            val radius = lerp(from, FrameRadius.toPx() * rest, t) * mask / scale
            shape = CardCrop(
                width = lerp(size.width, fit.width, mask),
                top = fit.top * mask,
                bottom = lerp(size.height, fit.bottom, mask) + radius * t,
                radius = radius
            )
            clip = true
            // Over the hero it is the same picture, so it can be there almost at once without a dip.
            // Closing, it stays solid and turns into the card instead, then uncovers the real one as it lands.
            alpha = if (landing != null) (t / LANDED).coerceAtMost(1f) else (t * if (path.hero) 5f else 2f).coerceAtMost(1f)
            // Fade each draw on its own instead of through a screen-sized buffer.
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
    }
    val arrived = animateFloatAsState(if (art != null) 1f else 0f, tween(200), label = "titleArt")
    // Cropped exactly as the page crops it, so the hand-over cannot be seen.
    val screen = androidx.compose.ui.platform.LocalContext.current.resources.displayMetrics
    val artBrush = remember(art) {
        art?.let {
            // Handed to the GPU between two frames, and not in the middle of the one that first shows it.
            it.asAndroidBitmap().prepareToDraw()
            val fill = maxOf(screen.widthPixels / it.width.toFloat(), screen.heightPixels / it.height.toFloat())
            val shader = android.graphics.BitmapShader(
                it.asAndroidBitmap(), android.graphics.Shader.TileMode.CLAMP, android.graphics.Shader.TileMode.CLAMP
            )
            shader.setLocalMatrix(android.graphics.Matrix().apply {
                setScale(fill, fill)
                postTranslate(screen.widthPixels - it.width * fill, 0f)
            })
            androidx.compose.ui.graphics.ShaderBrush(shader)
        }
    }
    val cardCover = if (path == null) Modifier else Modifier.drawWithContent {
        val shown = cover.value
        // The page is hidden until the card is nearly there and the titles either side show.
        val t = progress.value
        // Closing: the page gives way to its bare artwork, one picture instead of a stack of layers.
        val swap = if (leaving && artBrush != null) ((0.95f - t) / 0.15f).coerceIn(0f, 1f) else 0f
        val over = maxOf(shown, swap)
        if ((shown < 1f || t > 0.8f) && swap < 1f) drawContent()
        if (over <= 0f) return@drawWithContent
        // The cover is the card itself, so it keeps to the card's frame.
        val rest = (1f - (frame.value?.value ?: if (composed) 1f else 0f)).coerceIn(0f, 1f)
        val side = FrameSide.toPx() * rest
        val round = CornerRadius(FrameRadius.toPx() * rest)
        val at = Offset(side, FrameTop.toPx() * rest)
        val extent = Size(size.width - 2f * side, size.height + round.y - at.y)
        val brush = artBrush
        // The colour is only painted while something of it can still be seen through the artwork.
        if (brush == null || arrived.value < 1f) drawPlaceholderCard(coverBrushes, at, extent, round, shown, shimmer.value)
        if (brush == null) return@drawWithContent
        drawRoundRect(brush, at, extent, round, alpha = over * arrived.value)
        val turned = ((LANDING_FROM - t) / (LANDING_FROM - LANDING_BY)).coerceIn(0f, 1f)
        if (landing == null || turned <= 0f) return@drawWithContent
        val fit = CardFit(t.coerceIn(0f, 1f), path.bounds, size, side, at.y)
        drawImage(
            landing,
            dstOffset = IntOffset(((size.width - fit.width) / 2f).roundToInt(), fit.top.roundToInt()),
            dstSize = IntSize(fit.width.roundToInt(), (fit.bottom - fit.top).roundToInt()),
            alpha = turned * turned * (3f - 2f * turned)
        )
    }.graphicsLayer {
        // The page is a stack of full-screen pictures. While the placeholder sweeps over it, and while
        // it shrinks, it stands still itself and is painted once instead of for every frame.
        if (cover.value > 0f || leaving) compositingStrategy = CompositingStrategy.Offscreen
    }
    CompositionLocalProvider(
        LocalCardLeaving provides leaving, LocalNeighbourOffset provides offset, LocalCardFrame provides frame, LocalCardInfo provides words,
        LocalArtworkReady provides markReady, LocalKnownArtworkReady provides markKnownReady) {
        Box(Modifier.fillMaxSize().then(backdrop)) {
            Box(Modifier.fillMaxSize().then(artwork).then(cardCover)) { if (composed) content() }
        }
    }
}

/** The two ends of the placeholder's gradient, made from the card's colour. */
private fun placeholderColours(base: Color): Pair<Color, Color> =
    androidx.compose.ui.graphics.lerp(base, Color.White, 0.14f) to
        androidx.compose.ui.graphics.lerp(base, Color.Black, 0.6f)

/**
 * The card while the page has nothing to show yet: a gradient from its colour, with the shapes of
 * the title, details and buttons under a shimmer that sweeps across them; [phase] runs 0 to 1.
 */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawPlaceholderCard(
    colours: Pair<Color, Color>,
    at: Offset,
    extent: Size,
    round: CornerRadius,
    alpha: Float,
    phase: Float
) {
    if (alpha <= 0f) return
    val rtl = layoutDirection == LayoutDirection.Rtl
    val (light, dark) = colours
    // Light from the top corner on the artwork side, dark under the words.
    val far = if (rtl) at.x else at.x + extent.width
    val near = if (rtl) at.x + extent.width else at.x
    drawRoundRect(
        androidx.compose.ui.graphics.Brush.linearGradient(
            listOf(light, dark),
            start = Offset(far, at.y),
            end = Offset(near, at.y + extent.height)
        ),
        at, extent, round, alpha = alpha
    )
    val w = extent.width
    val h = size.height - at.y
    // A wide band of light crossing the shapes on a slant.
    val band = w * 0.35f
    val sweep = lerp(-band, w + band, phase)
    val x0 = if (rtl) at.x + w - sweep else at.x + sweep
    val shine = androidx.compose.ui.graphics.Brush.linearGradient(
        listOf(Color.White.copy(alpha = 0.07f), Color.White.copy(alpha = 0.2f), Color.White.copy(alpha = 0.07f)),
        start = Offset(x0 - band / 2f, at.y),
        end = Offset(x0 + band / 2f, at.y + h * 0.25f)
    )
    fun block(left: Float, top: Float, width: Float, height: Float, pill: Boolean = true) {
        val x = if (rtl) at.x + w - (left + width) * w else at.x + left * w
        val bh = height * h
        drawRoundRect(
            shine,
            Offset(x, at.y + top * h),
            Size(width * w, bh),
            CornerRadius(if (pill) bh / 2f else 4.dp.toPx()),
            alpha = alpha
        )
    }
    val left = 0.055f
    block(left, 0.40f, 0.24f, 0.075f, pill = false) // title
    block(left, 0.52f, 0.22f, 0.028f) // kind and genres
    block(left, 0.57f, 0.32f, 0.03f) // ratings
    block(left, 0.635f, 0.09f, 0.03f) // tagline
    block(left, 0.685f, 0.46f, 0.026f) // overview
    block(left, 0.725f, 0.40f, 0.026f)
    block(left, 0.775f, 0.17f, 0.026f) // date and runtime
    block(left, 0.84f, 0.115f, 0.06f) // play
    block(left + 0.13f, 0.84f, 0.085f, 0.06f) // trailer
    val dot = 0.06f * h / w
    for (i in 0 until 3) block(left + 0.23f + i * (dot + 0.012f), 0.84f, dot, 0.06f) // round buttons
    block(0.74f, 0.83f, 0.2f, 0.026f) // cast
    block(0.74f, 0.87f, 0.15f, 0.026f)
}
