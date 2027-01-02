package com.nuvio.tv.ui.glass

import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.CompositingStrategy
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.toSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** How a pane blurs what is behind it. */
@Immutable
internal data class GlassBlur(
    val radius: Dp,
    val colors: GlassColors = GlassColors.Plain,
    /** Lies under everything, for where there is nothing behind the glass. */
    val base: Color = Color.Unspecified
)

/**
 * What glass looks through to: everything marked with [glassSource]. That is drawn once, for the screen and for the
 * glass, and the glass follows it without being drawn again itself.
 */
@Stable
internal class GlassSource(
    /** Blurred once, and no more than that, for all panes that ask for this very blur. */
    val shared: SharedBlur? = null
) {
    /** Most often one. There are two while one page goes over into another. */
    internal val areas = mutableStateListOf<GlassSourceNode>()

    internal val panes = ArrayList<GlassPaneNode>(4)

    /** Set while none of the panes can be seen. They aren't drawn then, nor drawn again as they move. */
    var hidden by mutableStateOf(false)

    internal val isReady: Boolean get() = areas.any { it.layer != null }

    /** An area moved, or there are others. */
    internal fun changed() {
        for (index in panes.indices) panes[index].onMoved()
    }
}

/** A small copy of all of a source, blurred. Only the GPU works on it, and only after the source has changed. */
@Stable
internal class SharedBlur(
    val blur: GlassBlur,
    private val blurring: GraphicsLayer,
    /** What [blurring] came to. Drawn from here, a pane that moves doesn't have it blurred once more. */
    private val blurred: GraphicsLayer
) {
    private var area: GraphicsLayer? = null
    private var copied = Size.Zero
    private var copiedDensity = 0f
    private var copiedFor: GlassTuning? = null
    private var copiedTimes = 0

    /** Has the copy show what is in [layer]. Not to be called while another layer is being recorded. */
    fun DrawScope.copy(layer: GraphicsLayer, timesDrawn: Int) {
        val whole = layer.size.toSize()
        if (whole.minDimension < 1f) return
        val tuning = GlassTuning.current
        if (area !== layer || copied != whole || copiedDensity != density || copiedFor != tuning ||
            copiedTimes != timesDrawn
        ) {
            val blur = blur.tuned(tuning)
            area = layer
            copied = whole
            copiedDensity = density
            copiedFor = tuning
            copiedTimes = timesDrawn
            val sigma = glassBlurSigma(blur.radius.toPx())
            val capture = GlassCapture.of(whole, glassShrink(sigma))
            blurring.renderEffect = if (glassCanBlur) glassBlurEffect(sigma / capture.shrink, blur.colors) else null
            blurring.record(capture.pixels) {
                if (blur.base.isSpecified) drawRect(blur.base)
                scale(capture.scaleX, capture.scaleY, Offset.Zero) { drawLayer(layer) }
            }
            blurred.compositingStrategy = CompositingStrategy.Offscreen
            blurred.record(capture.pixels) { drawLayer(blurring) }
        }
    }

    /** Draws the copy where the source lies. */
    fun DrawScope.draw() {
        if (blurred.size.width <= 0 || blurred.size.height <= 0) return
        scale(copied.width / blurred.size.width, copied.height / blurred.size.height, Offset.Zero) {
            drawLayer(blurred)
        }
    }
}

/** A part of the screen as it is when shrunk by [shrink], rounded to whole [pixels]. */
internal class GlassCapture(val shrink: Int, val pixels: IntSize, val scaleX: Float, val scaleY: Float) {
    companion object {
        fun of(size: Size, shrink: Int): GlassCapture {
            val width = (size.width / shrink).roundToInt().coerceAtLeast(1)
            val height = (size.height / shrink).roundToInt().coerceAtLeast(1)
            return GlassCapture(shrink, IntSize(width, height), width / size.width, height / size.height)
        }
    }
}

/** With a [shared] blur for a page with several panes on it that all look alike. */
@Composable
internal fun rememberGlassSource(shared: GlassBlur? = null): GlassSource {
    if (shared == null || !glassCanBlur) return remember { GlassSource() }
    val blurring = rememberGraphicsLayer()
    val blurred = rememberGraphicsLayer()
    return remember(shared, blurring, blurred) { GlassSource(SharedBlur(shared, blurring, blurred)) }
}

/** What is in here shows through the glass over [source]. The glass itself must not be. */
internal fun Modifier.glassSource(source: GlassSource): Modifier =
    if (glassCanBlur) this then GlassSourceElement(source) else this

private data class GlassSourceElement(val source: GlassSource) : ModifierNodeElement<GlassSourceNode>() {
    override fun create() = GlassSourceNode(source)

    override fun update(node: GlassSourceNode) = node.change(source)

    override fun InspectorInfo.inspectableProperties() {
        name = "glassSource"
    }
}

internal class GlassSourceNode(private var source: GlassSource) :
    Modifier.Node(),
    DrawModifierNode,
    GlobalPositionAwareModifierNode,
    CompositionLocalConsumerModifierNode {

    var layer: GraphicsLayer? by mutableStateOf(null)
        private set

    private var coordinates: LayoutCoordinates? = null
    private var timesDrawn by mutableIntStateOf(0)

    fun change(next: GlassSource) {
        if (next === source) return
        source.areas -= this
        source.changed()
        source = next
        source.areas += this
        source.changed()
    }

    override fun onAttach() {
        source.areas += this
        // A window that was stopped loses its layers and doesn't always get all of them back: start with a new one.
        val lifecycle = currentValueOf(LocalLifecycleOwner).lifecycle
        coroutineScope.launch {
            lifecycle.currentStateFlow.collect { if (it <= Lifecycle.State.CREATED) releaseLayer() }
        }
    }

    override fun onDetach() {
        source.areas -= this
        source.changed()
        coordinates = null
        releaseLayer()
    }

    private fun releaseLayer() {
        val released = layer ?: return
        layer = null
        requireGraphicsContext().releaseGraphicsLayer(released)
        if (isAttached) invalidateDraw()
    }

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
        source.changed()
    }

    /** Where the top left of [pane] lies in here; unspecified as long as one of them isn't on the screen. */
    fun placeOf(pane: LayoutCoordinates): Offset {
        val own = coordinates
        if (own == null || !own.isAttached || !pane.isAttached) return Offset.Unspecified
        if (own.findRootCoordinates() === pane.findRootCoordinates()) return own.localPositionOf(pane, Offset.Zero)
        val from = own.positionOnScreen()
        val to = pane.positionOnScreen()
        return if (from.isSpecified && to.isSpecified) to - from else Offset.Unspecified
    }

    /**
     * Another number each time that [pane] has to take in by itself what is new in here; most often it needn't, as what
     * it is drawn from is the very layer that has changed. That doesn't reach another window though, such as that of a
     * dialog, and the first release with render effects doesn't always notice it either.
     */
    fun timesToFollow(pane: LayoutCoordinates): Int {
        val own = coordinates?.takeIf { it.isAttached } ?: return 0
        val needed = Build.VERSION.SDK_INT == Build.VERSION_CODES.S ||
            own.findRootCoordinates() !== pane.findRootCoordinates()
        return if (needed) timesDrawn else 0
    }

    override fun ContentDrawScope.draw() {
        if (size.minDimension < 1f) {
            drawContent()
            return
        }
        // Not observed: it is this that changes it.
        val recorded = Snapshot.withoutReadObservation { layer?.takeUnless { it.isReleased } }
            ?: requireGraphicsContext().createGraphicsLayer().also { layer = it }
        recorded.record { this@draw.drawContent() }
        drawLayer(recorded)
        Snapshot.withoutReadObservation { timesDrawn++ }
    }
}

/** Where [pane] lies on a source of this size, with [margin] around it and without what is past its edges. */
internal fun glassCaptureBounds(place: Offset, pane: Size, margin: Float, source: Size): Rect {
    val left = (place.x - margin).coerceIn(0f, source.width)
    val top = (place.y - margin).coerceIn(0f, source.height)
    return Rect(
        left,
        top,
        (place.x + pane.width + margin).coerceIn(left, source.width),
        (place.y + pane.height + margin).coerceIn(top, source.height)
    )
}
