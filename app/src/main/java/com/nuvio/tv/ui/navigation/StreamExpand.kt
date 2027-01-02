package com.nuvio.tv.ui.navigation

import android.app.Activity
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.View
import androidx.compose.animation.AnimatedContentScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.animateFloat
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.util.lerp
import androidx.navigation.NavController
import androidx.navigation.NavHostController
import com.nuvio.tv.ui.components.CinemaCardRest
import com.nuvio.tv.ui.components.CinemaMenuAnchor
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.math.roundToInt

private const val SOURCE = "stream.source"
private const val BOUNDS = "stream.bounds"
private const val CORNER = "stream.corner"

private val StreamRoutes = setOf(Screen.Stream.route)

/** Between these the streams page turns into what was pressed, or comes out of it. */
private const val FACE_GONE = 0.45f
private const val FACE_WHOLE = 0.08f

/** An element rounded by this share of its height, and this much wider than high, is a button. */
private const val PILL_ROUNDNESS = 0.4f
private const val PILL_ASPECT = 1.6f

/**
 * The way of the streams page out of the Play or Resume button, the episode or the card that was
 * pressed, and back into it: what [rememberCardExpand] is for a title and its poster, with the same
 * geometry and timing.
 */
@Composable
internal fun rememberStreamExpand(
    navController: NavHostController,
    enabled: Boolean,
    /** The pages that open this way. */
    routes: Set<String> = StreamRoutes
): CardExpand {
    val expand = remember(navController, enabled) { CardExpand() }
    val view = LocalView.current
    DisposableEffect(expand) {
        var lastId: String? = null
        var previous: CardPath? = null
        val listener = NavController.OnDestinationChangedListener { controller, destination, _ ->
            val entry = controller.currentBackStackEntry ?: return@OnDestinationChangedListener
            if (entry.id == lastId) return@OnDestinationChangedListener
            val from = lastId
            lastId = entry.id
            val returning = previous?.takeIf { it.source == entry.id }
            previous = null
            // None while a stream plays: the page then stays as it is under the player.
            expand.path = returning
            if (returning != null) CinemaCardRest.until = SystemClock.uptimeMillis() + 350
            if (!enabled || destination.route !in routes) return@OnDestinationChangedListener
            val saved = entry.savedStateHandle
            val below = controller.previousBackStackEntry
            val pushing = from != null && below?.id == from &&
                below?.destination?.route?.startsWith("player/") != true
            if (pushing) {
                // Called before focus moves, so what was pressed still has it.
                val pressed = CinemaMenuAnchor.heldIn(view.activityRoot())
                val bounds = pressed?.windowBounds()?.takeUnless { it.isEmpty }
                expand.poster = null
                expand.tint = null
                expand.artFor = entry.id
                if (pressed != null && bounds != null) {
                    val corner = pressed.cornerRadius()
                    saved[SOURCE] = from
                    saved[BOUNDS] = RectF(bounds.left, bounds.top, bounds.right, bounds.bottom)
                    saved[CORNER] = corner
                    cardPicture(view, bounds) { picture, _ ->
                        if (expand.artFor != entry.id) return@cardPicture
                        val isButton = corner >= bounds.height * PILL_ROUNDNESS &&
                            bounds.width >= bounds.height * PILL_ASPECT
                        if (isButton) {
                            val (face, fill) = buttonFace(picture.asAndroidBitmap(), corner)
                            expand.tint = fill
                            expand.poster = from.orEmpty() to face
                        } else {
                            expand.poster = from.orEmpty() to picture
                        }
                    }
                }
            }
            val source = saved.get<String>(SOURCE) ?: return@OnDestinationChangedListener
            val rect = saved.get<RectF>(BOUNDS) ?: return@OnDestinationChangedListener
            previous = CardPath(
                source, entry.id, Rect(rect.left, rect.top, rect.right, rect.bottom),
                corner = saved.get<Float>(CORNER)
            )
            if (pushing && source == from) expand.path = previous
        }
        if (enabled) navController.addOnDestinationChangedListener(listener)
        onDispose { navController.removeOnDestinationChangedListener(listener) }
    }
    return expand
}

internal fun View.activityRoot(): View? {
    var context = context
    while (context !is Activity && context is ContextWrapper) context = context.baseContext
    return (context as? Activity)?.window?.peekDecorView()
}

/**
 * A button's picture on the button's own colour, without the page that showed at its corners, and
 * that colour: the growing page is filled with it, so only the label is seen to stay behind.
 */
private fun buttonFace(picture: Bitmap, corner: Float): Pair<ImageBitmap, Color> {
    val width = picture.width.toFloat()
    val height = picture.height.toFloat()
    // Inside the focus border, before the label.
    val fill = picture.getPixel((width * 0.06f).toInt().coerceIn(0, picture.width - 1), picture.height / 2)
    val face = Bitmap.createBitmap(picture.width, picture.height, Bitmap.Config.ARGB_8888)
    val inset = height * 0.08f
    val radius = (corner - inset).coerceAtLeast(0f)
    Canvas(face).apply {
        drawColor(fill)
        drawRoundRect(
            RectF(inset, inset, width - inset, height - inset), radius, radius,
            Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = BitmapShader(picture, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP)
            }
        )
    }
    face.prepareToDraw()
    return face.asImageBitmap() to Color(fill)
}

/**
 * The streams page on its way out of what was pressed, the way [CardTransition] moves a title's page.
 * The page is painted once into a layer, and only that is scaled and cropped. [content] is told when
 * it has arrived, as it is too heavy to be built while it moves.
 */
@Composable
internal fun AnimatedContentScope.StreamTransition(
    expand: CardExpand,
    path: CardPath?,
    content: @Composable (settled: () -> Boolean) -> Unit
) {
    val progress = transition.animateFloat(
        transitionSpec = { if (targetState == EnterExitState.Visible) openGlide else closeSpring },
        label = "streamCard"
    ) { if (path == null || it == EnterExitState.Visible) 1f else 0f }
    val leaving = path != null && transition.targetState != EnterExitState.Visible
    if (path != null) {
        // The page underneath follows, see [underCard].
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
    val face = expand.poster?.takeIf { path != null && it.first == path.source && expand.artFor == path.detail }?.second
    val fill = expand.tint
    val currentPath by rememberUpdatedState(path)
    val settled = remember(transition, progress) {
        {
            if (currentPath == null) transition.currentState == EnterExitState.Visible
            else transition.targetState == EnterExitState.Visible && progress.value > 0.999f
        }
    }
    var origin by remember { mutableStateOf(Offset.Zero) }
    val behind = if (path == null) Modifier else Modifier
        .onGloballyPositioned { origin = it.positionInWindow() }
        .drawBehind {
            val t = progress.value
            if (t < 1f) drawRect(CinemaTokens.Page, alpha = pageColourAt(t))
        }
    val card = if (path == null) Modifier else Modifier
        .graphicsLayer {
            val t = progress.value.coerceIn(0f, 1f)
            if (t >= 1f || size.width <= 0f || size.height <= 0f) return@graphicsLayer
            val from = path.bounds
            val fit = CardFit(t, from, size, side = 0f, inset = 0f)
            scaleX = fit.scale
            scaleY = fit.scale
            translationX = (from.center.x - origin.x - size.width / 2f) * (1f - t)
            translationY = (from.center.y - origin.y - size.height / 2f) * (1f - t)
            shape = CardCrop(
                width = fit.width,
                top = fit.top,
                bottom = fit.bottom,
                radius = lerp(path.corner ?: 0f, 0f, t) / fit.scale
            )
            clip = true
            // With its picture on it the page is the button from the start, and uncovers the real one as it lands.
            alpha = (if (face != null) t / LANDED else t * 2f).coerceAtMost(1f)
            compositingStrategy = CompositingStrategy.ModulateAlpha
        }
        .drawWithContent {
            drawContent()
            val t = progress.value.coerceIn(0f, 1f)
            if (face != null && t < FACE_GONE) drawFace(face, fill, CardFit(t, path.bounds, size, 0f, 0f), t)
        }
    Box(Modifier.fillMaxSize().then(behind)) {
        Box(
            Modifier.fillMaxSize().then(card).graphicsLayer {
                if (progress.value < 1f || transition.targetState == EnterExitState.PostExit) {
                    compositingStrategy = CompositingStrategy.Offscreen
                }
            }
        ) { content(settled) }
    }
}

/** What was pressed, over the part of the page that shows when it is [t] of the way. */
private fun DrawScope.drawFace(face: ImageBitmap, fill: Color?, fit: CardFit, t: Float) {
    val share = ((FACE_GONE - t) / (FACE_GONE - FACE_WHOLE)).coerceIn(0f, 1f)
    val alpha = share * share * (3f - 2f * share)
    if (alpha <= 0f) return
    val left = (size.width - fit.width) / 2f
    val height = fit.bottom - fit.top
    // A card's picture becomes the page, as a poster's does. A label keeps its shape on its button's colour.
    val shown = if (fill == null) height else fit.width * face.height / face.width
    if (fill != null) drawRect(fill, Offset(left, fit.top), Size(fit.width, height), alpha = alpha)
    drawImage(
        face,
        dstOffset = IntOffset(left.roundToInt(), (fit.top + (height - shown) / 2f).roundToInt()),
        dstSize = IntSize(fit.width.roundToInt(), shown.roundToInt()),
        alpha = alpha,
        filterQuality = FilterQuality.Low
    )
}
