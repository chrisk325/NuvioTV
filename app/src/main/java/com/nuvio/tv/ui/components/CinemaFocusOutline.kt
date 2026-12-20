package com.nuvio.tv.ui.components

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.node.CompositionLocalConsumerModifierNode
import androidx.compose.ui.node.LayoutAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.currentValueOf
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import java.util.WeakHashMap
import kotlin.math.abs

private const val OUTLINE_WIDTH_DP = 2.5f
private const val OUTLINE_GAP_DP = 2f

/**
 * In the Cinema layout, draws a white outline around whichever element has focus in this window.
 *
 * Call it once per window: the activity content and each dialog or popup (AmbientDialogEffect and
 * NuvioDialogWindow do this for dialogs). Only the focused element is outlined.
 *
 * The outline is exact: the focused element reports its real shape and where it is drawn, scale
 * included ([FocusOutlineSource]). Cinema cards, LightweightCard, the tv-material wrappers in
 * `ui.components.tv` and anything marked with [cinemaFocusShape] report themselves. The ring is the
 * element's own outline grown outwards by a constant distance, so it follows any shape exactly. It is
 * re-read before each frame the window draws, so it follows focus moves, scrolling and the focus
 * scale while it animates. Nothing runs while the window is idle.
 */
@Composable
fun CinemaFocusOutlineEffect() {
    if (!LocalCinemaStyle.current) return
    val view = LocalView.current
    DisposableEffect(view) {
        val outline = FocusOutlineDrawable.acquire(view)
        onDispose { FocusOutlineDrawable.release(view, outline) }
    }
}

/** Where a focused element is drawn and what shape it has. */
internal class FocusOutlineGeometry {
    /** The drawn bounds in window coordinates, every scale included. */
    var visual: Rect = Rect.Zero
    /** The element's laid-out size, which its shape is created at before it is scaled to [visual]. */
    var layoutSize: Size = Size.Zero
    var shape: Shape = RectangleShape
    var layoutDirection: LayoutDirection = LayoutDirection.Ltr
    var density: Density = Density(1f)
    /** The focused element asked for no outline (a surface that only takes keys, such as a scroll area). */
    var hidden: Boolean = false
    /** Only [shape] is given: the focused element's own focus bounds say where it is (it has no scale). */
    var useFocusBounds: Boolean = false

    fun set(other: FocusOutlineGeometry) {
        hidden = other.hidden
        useFocusBounds = other.useFocusBounds
        visual = other.visual
        layoutSize = other.layoutSize
        shape = other.shape
        layoutDirection = other.layoutDirection
        density = other.density
    }

    fun sameAs(other: FocusOutlineGeometry) =
        hidden == other.hidden && useFocusBounds == other.useFocusBounds && visual == other.visual && layoutSize == other.layoutSize && shape == other.shape &&
            layoutDirection == other.layoutDirection && density.density == other.density.density

    /** Fills [visual] and [layoutSize] from layout coordinates that are inside every scale layer. */
    fun setFrom(coordinates: LayoutCoordinates) {
        val w = coordinates.size.width.toFloat()
        val h = coordinates.size.height.toFloat()
        val topLeft = coordinates.localToWindow(Offset.Zero)
        val bottomRight = coordinates.localToWindow(Offset(w, h))
        visual = Rect(topLeft, bottomRight)
        layoutSize = Size(w, h)
    }
}

/** A focused element that knows its exact outline. Registered while it has focus. */
internal interface FocusOutlineSource {
    /** The window's view the element is in. */
    val ownerView: View?

    /**
     * True for an element drawn as focused inside a focused container that moves its own selection
     * (the home hero's buttons). It is outlined in place of the container, wherever it is.
     */
    val virtual: Boolean get() = false

    /** Fills [out]; false when the element is not laid out. */
    fun geometry(out: FocusOutlineGeometry): Boolean
}

/** The focused elements that can describe themselves. Main thread only. */
internal object FocusOutlineSources {
    private val active = ArrayList<FocusOutlineSource>(2)

    fun add(source: FocusOutlineSource) {
        active.remove(source)
        active.add(source)
    }

    fun remove(source: FocusOutlineSource) {
        active.remove(source)
    }

    /** The latest source in [view] whose geometry is centred on [centerX], [centerY] (window px). */
    fun find(view: View, centerX: Float, centerY: Float, slack: Float, out: FocusOutlineGeometry): Boolean {
        for (i in active.indices.reversed()) {
            val source = active[i]
            out.hidden = false
            out.useFocusBounds = false
            if (source.virtual && source.ownerView === view && source.geometry(out)) return true
        }
        for (i in active.indices.reversed()) {
            val source = active[i]
            if (source.ownerView !== view) continue
            out.hidden = false
            out.useFocusBounds = false
            if (!source.geometry(out)) continue
            if (out.useFocusBounds) {
                // Its box holds extra layout around the focusable, so only containment can be checked.
                if (out.visual.contains(Offset(centerX, centerY))) return true
                continue
            }
            val c = out.visual.center
            if (abs(c.x - centerX) <= slack && abs(c.y - centerY) <= slack) return true
        }
        return false
    }
}

/**
 * Tells the Cinema focus outline the exact shape of the focusable that follows in this chain.
 *
 * Put it straight before the `focusable`/`clickable`, and after any scale or other graphics layer the
 * element draws with, so the outline sees the element as it is drawn.
 */
fun Modifier.cinemaFocusShape(shape: Shape): Modifier = this then CinemaFocusShapeElement(shape)

/**
 * For a component that adds its own layout around the focusable after this modifier (such as the
 * label space of a Material OutlinedTextField): only its [shape] is taken from here, and its position
 * from the focused element's own bounds. Only for elements drawn without a focus scale.
 */
fun Modifier.cinemaFocusShapeAtFocusBounds(shape: Shape): Modifier =
    this then CinemaFocusShapeElement(shape, useFocusBounds = true)

/**
 * The focusable that follows takes keys for a whole area (a scroll area, a key catcher over video)
 * and is not an item: the Cinema focus outline is not drawn while it has focus.
 */
fun Modifier.cinemaFocusOutlineHidden(): Modifier = this then CinemaFocusShapeElement(null, useFocusBounds = false)

/**
 * Marks an element that is drawn as focused while [active], inside a focused container that moves
 * its own selection (the home hero's buttons). While active it is outlined, with [shape], in place of
 * the container. Put it after any scale layer of the element.
 */
fun Modifier.cinemaVirtualFocus(active: Boolean, shape: Shape): Modifier =
    this then CinemaVirtualFocusElement(active, shape)

/**
 * Outlines this container, with [shape], while focus is anywhere inside it: on the container itself
 * or on a child such as the text field it holds. Put it after any scale layer of the container.
 */
fun Modifier.cinemaFocusWithin(shape: Shape): Modifier = this then CinemaFocusWithinElement(shape)

private data class CinemaFocusWithinElement(val shape: Shape) : ModifierNodeElement<CinemaFocusWithinNode>() {
    override fun create() = CinemaFocusWithinNode(shape)
    override fun update(node: CinemaFocusWithinNode) {
        node.shape = shape
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaFocusWithin"
    }
}

private class CinemaFocusWithinNode(var shape: Shape) :
    Modifier.Node(),
    FocusEventModifierNode,
    LayoutAwareModifierNode,
    CompositionLocalConsumerModifierNode,
    FocusOutlineSource {

    override val shouldAutoInvalidate: Boolean = false
    // Wins over the focused child, which is drawn inside this container.
    override val virtual: Boolean get() = true

    private var coordinates: LayoutCoordinates? = null
    private var registered = false

    override var ownerView: View? = null
        private set

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.hasFocus && currentValueOf(LocalCinemaStyle)) {
            ownerView = currentValueOf(LocalView)
            FocusOutlineSources.add(this)
            registered = true
        } else if (registered) {
            FocusOutlineSources.remove(this)
            registered = false
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    override fun geometry(out: FocusOutlineGeometry): Boolean {
        val c = coordinates?.takeIf { it.isAttached } ?: return false
        out.setFrom(c)
        out.hidden = false
        out.shape = shape
        out.layoutDirection = currentValueOf(LocalLayoutDirection)
        out.density = currentValueOf(LocalDensity)
        return true
    }

    override fun onDetach() {
        if (registered) FocusOutlineSources.remove(this)
        registered = false
        coordinates = null
    }
}

private data class CinemaFocusShapeElement(val shape: Shape?, val useFocusBounds: Boolean = false) :
    ModifierNodeElement<CinemaFocusShapeNode>() {
    override fun create() = CinemaFocusShapeNode(shape, useFocusBounds)
    override fun update(node: CinemaFocusShapeNode) {
        node.shape = shape
        node.useFocusBounds = useFocusBounds
    }
    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaFocusShape"
    }
}

private class CinemaFocusShapeNode(var shape: Shape?, var useFocusBounds: Boolean) :
    Modifier.Node(),
    FocusEventModifierNode,
    LayoutAwareModifierNode,
    CompositionLocalConsumerModifierNode,
    FocusOutlineSource {

    override val shouldAutoInvalidate: Boolean = false

    private var coordinates: LayoutCoordinates? = null
    private var registered = false

    override var ownerView: View? = null
        private set

    override fun onFocusEvent(focusState: FocusState) {
        if (focusState.isFocused) {
            if (!currentValueOf(LocalCinemaStyle)) return
            ownerView = currentValueOf(LocalView)
            FocusOutlineSources.add(this)
            registered = true
        } else if (registered) {
            FocusOutlineSources.remove(this)
            registered = false
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    override fun geometry(out: FocusOutlineGeometry): Boolean {
        val c = coordinates?.takeIf { it.isAttached } ?: return false
        out.setFrom(c)
        out.hidden = shape == null
        out.useFocusBounds = useFocusBounds
        out.shape = shape ?: RectangleShape
        out.layoutDirection = currentValueOf(LocalLayoutDirection)
        out.density = currentValueOf(LocalDensity)
        return true
    }

    override fun onDetach() {
        if (registered) FocusOutlineSources.remove(this)
        registered = false
        coordinates = null
    }
}

private data class CinemaVirtualFocusElement(val active: Boolean, val shape: Shape) :
    ModifierNodeElement<CinemaVirtualFocusNode>() {
    override fun create() = CinemaVirtualFocusNode(active, shape)
    override fun update(node: CinemaVirtualFocusNode) = node.update(active, shape)
    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaVirtualFocus"
    }
}

private class CinemaVirtualFocusNode(private var active: Boolean, private var shape: Shape) :
    Modifier.Node(),
    LayoutAwareModifierNode,
    CompositionLocalConsumerModifierNode,
    FocusOutlineSource {

    override val shouldAutoInvalidate: Boolean = false
    override val virtual: Boolean get() = true

    private var coordinates: LayoutCoordinates? = null

    override var ownerView: View? = null
        private set

    fun update(active: Boolean, shape: Shape) {
        this.shape = shape
        if (this.active != active) {
            this.active = active
            sync()
        }
    }

    override fun onAttach() = sync()

    private fun sync() {
        if (!isAttached) return
        if (active && currentValueOf(LocalCinemaStyle)) {
            ownerView = currentValueOf(LocalView)
            FocusOutlineSources.add(this)
        } else {
            FocusOutlineSources.remove(this)
        }
    }

    override fun onPlaced(coordinates: LayoutCoordinates) {
        this.coordinates = coordinates
    }

    override fun geometry(out: FocusOutlineGeometry): Boolean {
        val c = coordinates?.takeIf { it.isAttached } ?: return false
        out.setFrom(c)
        out.hidden = false
        out.shape = shape
        out.layoutDirection = currentValueOf(LocalLayoutDirection)
        out.density = currentValueOf(LocalDensity)
        return true
    }

    override fun onDetach() {
        FocusOutlineSources.remove(this)
        coordinates = null
    }
}

private class FocusOutlineDrawable(private val view: View) :
    Drawable(),
    ViewTreeObserver.OnPreDrawListener,
    ViewTreeObserver.OnWindowFocusChangeListener,
    View.OnLayoutChangeListener {

    var users = 0

    private val density = view.resources.displayMetrics.density
    private val width = OUTLINE_WIDTH_DP * density
    private val gap = OUTLINE_GAP_DP * density

    private val ringPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.MITER
        color = android.graphics.Color.WHITE
        strokeWidth = 2f * (gap + width)
    }
    private val clearStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeJoin = Paint.Join.MITER
        strokeWidth = 2f * gap
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }
    private val clearFill = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
    }

    private val focusedRect = android.graphics.Rect()
    private val location = IntArray(2)
    private val reading = FocusOutlineGeometry()
    private val shown = FocusOutlineGeometry()
    private var outlineOn = false
    private val path = android.graphics.Path()
    private val matrix = Matrix()
    private val layerBounds = RectF()
    private var observer: ViewTreeObserver? = null

    fun attach() {
        setBounds(0, 0, view.width, view.height)
        view.overlay.add(this)
        view.addOnLayoutChangeListener(this)
        observer = view.viewTreeObserver.also {
            it.addOnPreDrawListener(this)
            it.addOnWindowFocusChangeListener(this)
        }
        refresh()
    }

    fun detach() {
        observer?.takeIf { it.isAlive }?.let {
            it.removeOnPreDrawListener(this)
            it.removeOnWindowFocusChangeListener(this)
        }
        observer = null
        view.removeOnLayoutChangeListener(this)
        view.overlay.remove(this)
    }

    override fun onLayoutChange(
        v: View, left: Int, top: Int, right: Int, bottom: Int,
        oldLeft: Int, oldTop: Int, oldRight: Int, oldBottom: Int
    ) {
        setBounds(0, 0, right - left, bottom - top)
        refresh()
    }

    override fun onPreDraw(): Boolean {
        refresh()
        return true
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) = refresh()

    private fun refresh() {
        val nowOn = read()
        if (nowOn == outlineOn && (!nowOn || reading.sameAs(shown))) return
        outlineOn = nowOn
        if (nowOn) {
            shown.set(reading)
            rebuildPath()
        }
        invalidateSelf()
    }

    /** Reads the focused element into [reading], in window coordinates. */
    private fun read(): Boolean {
        // A dialog over this window outlines its own focus; this window must not show a second one.
        if (!view.hasWindowFocus() || !view.hasFocus()) return false
        view.getFocusedRect(focusedRect)
        if (focusedRect.isEmpty) return false
        // With nothing focused inside, the view reports its whole drawing area.
        if (focusedRect.width() >= view.width * 0.95f && focusedRect.height() >= view.height * 0.95f) return false
        view.getLocationInWindow(location)
        val cx = focusedRect.exactCenterX() + location[0]
        val cy = focusedRect.exactCenterY() + location[1]
        // The focus rect leaves out the element's own focus scale, which grows about its centre,
        // so the element is found by its centre.
        val found = FocusOutlineSources.find(view, cx, cy, slack = 2f * density, out = reading)
        if (found && reading.hidden) return false
        if (found && !reading.useFocusBounds) return true
        if (!found) {
            // An element that does not describe itself has no shape of its own: a plain rectangle.
            reading.shape = RectangleShape
            reading.hidden = false
            reading.useFocusBounds = false
            reading.layoutDirection =
                if (view.layoutDirection == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl else LayoutDirection.Ltr
            reading.density = Density(density)
        }
        reading.visual = Rect(
            (focusedRect.left + location[0]).toFloat(), (focusedRect.top + location[1]).toFloat(),
            (focusedRect.right + location[0]).toFloat(), (focusedRect.bottom + location[1]).toFloat()
        )
        reading.layoutSize = reading.visual.size
        return true
    }

    /** The element's outline at its laid-out size, scaled and moved to where it is drawn. */
    private fun rebuildPath() {
        path.reset()
        val g = shown
        if (g.layoutSize.width <= 0f || g.layoutSize.height <= 0f) return
        val outline = g.shape.createOutline(g.layoutSize, g.layoutDirection, g.density)
        val composePath = Path()
        when (outline) {
            is Outline.Rectangle -> composePath.addRect(outline.rect)
            is Outline.Rounded -> composePath.addRoundRect(outline.roundRect)
            is Outline.Generic -> composePath.addPath(outline.path)
        }
        path.set(composePath.asAndroidPath())
        view.getLocationInWindow(location)
        matrix.reset()
        matrix.setScale(g.visual.width / g.layoutSize.width, g.visual.height / g.layoutSize.height)
        matrix.postTranslate(g.visual.left - location[0], g.visual.top - location[1])
        path.transform(matrix)
        path.computeBounds(layerBounds, true)
        val grow = gap + width + 2f
        layerBounds.inset(-grow, -grow)
    }

    override fun draw(canvas: Canvas) {
        if (!outlineOn || path.isEmpty) return
        // The ring is the band between gap and gap + width outside the element's own outline.
        val save = canvas.saveLayer(layerBounds, null)
        canvas.drawPath(path, ringPaint)
        canvas.drawPath(path, clearStroke)
        canvas.drawPath(path, clearFill)
        canvas.restoreToCount(save)
    }

    override fun setAlpha(alpha: Int) {
        ringPaint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        ringPaint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val byView = WeakHashMap<View, FocusOutlineDrawable>()

        fun acquire(view: View): FocusOutlineDrawable =
            byView.getOrPut(view) { FocusOutlineDrawable(view).also { it.attach() } }.also { it.users++ }

        fun release(view: View, outline: FocusOutlineDrawable) {
            outline.users--
            if (outline.users <= 0 && byView[view] === outline) {
                byView.remove(view)
                outline.detach()
            }
        }
    }
}
