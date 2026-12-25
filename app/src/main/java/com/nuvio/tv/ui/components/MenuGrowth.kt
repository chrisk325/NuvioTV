package com.nuvio.tv.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties
import com.nuvio.tv.ui.theme.CinemaTokens

/** Opening of a pop-up menu: it peaks about 5% past its size after 0.3 s and rests after 0.5 s. */
internal val MenuOpenSpring = spring<Float>(dampingRatio = 0.7f, stiffness = 240f, visibilityThreshold = 0.001f)
private val MenuCloseTween = tween<Float>(180, easing = CinemaTokens.easeIn)

/**
 * How far open a pop-up menu is. The panel grows out of the corner next to what opened it, runs a
 * little past its size and springs back, while its rows stay where they are and are uncovered by it.
 */
@Stable
internal class MenuGrowth(origin: TransformOrigin = TransformOrigin(0.5f, 0f)) {
    private val progress = Animatable(0f)

    /** 0 closed, 1 at rest; passes 1 on the way in. */
    val value: Float get() = progress.value

    /** The point of the panel that it grows out of. */
    var origin by mutableStateOf(origin)

    /** True from the moment the menu opens until it has finished closing. */
    var shown by mutableStateOf(false)
        private set

    suspend fun open() {
        shown = true
        progress.animateTo(1f, MenuOpenSpring)
    }

    suspend fun close() {
        if (!shown) return
        progress.animateTo(0f, MenuCloseTween)
        shown = false
    }
}

/** Runs a [MenuGrowth] from [open]. */
@Composable
internal fun rememberMenuGrowth(
    open: Boolean = true,
    origin: TransformOrigin = TransformOrigin(0.5f, 0f)
): MenuGrowth {
    val growth = remember { MenuGrowth(origin) }
    LaunchedEffect(open) { if (open) growth.open() else growth.close() }
    return growth
}

/** The part of a menu that is open at [progress]; past 1 it is larger than the menu itself. */
private data class GrowthShape(
    private val progress: Float,
    private val origin: TransformOrigin,
    private val corner: Dp
) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val fraction = START_SIZE + (1f - START_SIZE) * progress
        val width = (size.width * fraction).coerceAtLeast(0f)
        val height = (size.height * fraction).coerceAtLeast(0f)
        // It starts out over the element that opened it and slides clear while it grows.
        val travel = with(density) { TRAVEL.toPx() } * (1f - progress) * (2f * origin.pivotFractionY - 1f)
        val left = (size.width - width) * origin.pivotFractionX
        val top = (size.height - height) * origin.pivotFractionY + travel
        val radius = with(density) { corner.toPx() }.coerceAtMost(minOf(width, height) / 2f)
        return Outline.Rounded(RoundRect(left, top, left + width, top + height, CornerRadius(radius)))
    }

    private companion object {
        const val START_SIZE = 0.2f
        val TRAVEL = 28.dp
    }
}

/**
 * Lets [growth] uncover a menu whose panel is drawn by [panel]. Only the clip and the drawing change
 * from frame to frame, nothing is laid out. [panel] has to fill [MenuBleed] past the bounds as well,
 * which the bounce shows for a moment.
 */
internal fun Modifier.menuGrowth(
    growth: MenuGrowth,
    corner: Dp,
    rim: Color,
    rimWidth: Dp = 0.75.dp,
    panel: DrawScope.() -> Unit
): Modifier = this
    .graphicsLayer {
        alpha = (growth.value * 4f).coerceIn(0f, 1f)
        shape = GrowthShape(growth.value, growth.origin, corner)
        clip = true
    }
    .drawBehind {
        panel()
        val outline = GrowthShape(growth.value, growth.origin, corner).createOutline(size, layoutDirection, this)
        // Clipped to the panel, so only the inner half of the stroke shows.
        drawOutline(outline, rim, style = Stroke(rimWidth.toPx() * 2f))
    }
    .graphicsLayer { alpha = ((growth.value - 0.2f) / 0.6f).coerceIn(0f, 1f) }

/** Fills the panel of [menuGrowth] with one colour. */
internal fun DrawScope.drawMenuFill(color: Color) {
    val bleed = MenuBleed.toPx()
    drawRect(color, Offset(-bleed, -bleed), Size(size.width + 2f * bleed, size.height + 2f * bleed))
}

/** [glassPanel] for a menu that opens with [growth]. */
internal fun Modifier.glassMenuPanel(
    snapshot: State<GlassSnapshot?>,
    corner: Dp,
    growth: MenuGrowth
): Modifier = composed {
    var origin by remember { mutableStateOf(Offset.Zero) }
    val reveal = animateFloatAsState(if (snapshot.value != null) 1f else 0f, tween(160), label = "menuGlass")
    this
        .onGloballyPositioned { origin = it.positionOnScreen() }
        .menuGrowth(growth, corner, rim = CinemaTokens.GlassEdge) {
            val glass = snapshot.value
            if (glass == null || reveal.value < 1f) drawMenuFill(CinemaTokens.GlassPanelFallback)
            if (glass != null) {
                // The still covers the whole screen, so shift it to line up with what is behind.
                drawImage(
                    image = glass.image,
                    dstOffset = IntOffset(-origin.x.toInt(), -origin.y.toInt()),
                    dstSize = IntSize(glass.screenWidth, glass.screenHeight),
                    alpha = reveal.value,
                    filterQuality = FilterQuality.Low
                )
            }
        }
}

/** A centred dialog that is a menu: the same spring, from half its size about its middle. */
internal fun Modifier.menuPopIn(): Modifier = composed {
    val growth = rememberMenuGrowth()
    graphicsLayer {
        alpha = (growth.value * 2f).coerceIn(0f, 1f)
        scaleX = 0.5f + 0.5f * growth.value
        scaleY = scaleX
    }
}

/** How far past its bounds a menu may be drawn while it opens. */
internal val MenuBleed = 44.dp

/**
 * A focusable menu in a window of its own, below the element it is composed in or above it where
 * there is no room. The window is [MenuBleed] larger than the menu on every side, for the bounce.
 */
@Composable
internal fun MenuPopup(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    offset: DpOffset,
    content: @Composable (MenuGrowth) -> Unit
) {
    val growth = rememberMenuGrowth(expanded)
    if (!expanded && !growth.shown) return
    val density = LocalDensity.current
    val currentOffset by rememberUpdatedState(offset)
    val position = remember(growth, density) {
        object : PopupPositionProvider {
            override fun calculatePosition(
                anchorBounds: IntRect,
                windowSize: IntSize,
                layoutDirection: LayoutDirection,
                popupContentSize: IntSize
            ): IntOffset = with(density) {
                val bleed = MenuBleed.roundToPx()
                val width = popupContentSize.width - 2 * bleed
                val height = popupContentSize.height - 2 * bleed
                val ltr = layoutDirection == LayoutDirection.Ltr
                val dx = currentOffset.x.roundToPx() * if (ltr) 1 else -1
                val dy = currentOffset.y.roundToPx()
                val fromLeft = anchorBounds.left + dx
                val fromRight = anchorBounds.right - width + dx
                val maxX = (windowSize.width - width).coerceAtLeast(0)
                val first = if (ltr) fromLeft else fromRight
                val second = if (ltr) fromRight else fromLeft
                val x = when {
                    first in 0..maxX -> first
                    second in 0..maxX -> second
                    else -> first.coerceIn(0, maxX)
                }
                val below = anchorBounds.bottom + dy
                val above = anchorBounds.top - dy - height
                val maxY = (windowSize.height - height).coerceAtLeast(0)
                val opensAbove = below > maxY && above >= 0
                val y = if (opensAbove) above else below.coerceIn(0, maxY)
                growth.origin = TransformOrigin(
                    when (x) {
                        fromLeft -> 0f
                        fromRight -> 1f
                        else -> 0.5f
                    },
                    if (opensAbove) 1f else 0f
                )
                IntOffset(x - bleed, y - bleed)
            }
        }
    }
    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismissRequest,
        // The empty edge around the menu may hang off the screen; the menu itself does not.
        properties = PopupProperties(focusable = true, clippingEnabled = false)
    ) {
        Box(Modifier.padding(MenuBleed)) { content(growth) }
    }
}
