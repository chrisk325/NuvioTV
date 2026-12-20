package com.nuvio.tv.ui.components

import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewTreeObserver
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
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
 * Call it once per window: the activity content and each dialog or popup (AmbientDialogEffect does
 * this for dialogs). The focused element is read from the window's Compose view, so every focusable
 * gets the outline without changes of its own, and only one element is ever outlined. The outline is
 * drawn in the view's overlay, above all content, and its bounds are re-read before each frame the
 * window draws, so it follows focus moves, scrolling and the focus lift. Nothing runs while idle.
 */
@Composable
fun CinemaFocusOutlineEffect() {
    if (!LocalCinemaStyle.current) return
    val view = LocalView.current
    DisposableEffect(view) {
        val outline = FocusOutline.acquire(view)
        onDispose { FocusOutline.release(view, outline) }
    }
}

/**
 * The shape of the focused element, for elements that know it (Cinema cards set it while focused),
 * so the outline follows it exactly: round cast photos get a round outline. Main thread only.
 */
internal object CinemaFocusShapeHint {
    private var owner: Any? = null
    var shape: Shape? = null
        private set
    /** Where the element is in its window, to tell it apart from focus in another window. */
    var windowBounds: (() -> androidx.compose.ui.geometry.Rect?)? = null
        private set

    fun set(owner: Any, shape: Shape, windowBounds: () -> androidx.compose.ui.geometry.Rect?) {
        this.owner = owner
        this.shape = shape
        this.windowBounds = windowBounds
    }

    fun clear(owner: Any) {
        if (this.owner === owner) {
            this.owner = null
            shape = null
            windowBounds = null
        }
    }
}

private class FocusOutline(private val view: View) :
    Drawable(),
    ViewTreeObserver.OnPreDrawListener,
    ViewTreeObserver.OnWindowFocusChangeListener,
    View.OnLayoutChangeListener {

    var users = 0

    private val density = view.resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        color = android.graphics.Color.WHITE
        strokeWidth = OUTLINE_WIDTH_DP * density
    }
    private val focused = Rect()
    private val shown = RectF()
    private val next = RectF()
    private var outlineOn = false
    private var shownShape: Shape? = null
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
        val nowOn = readFocusedBounds()
        val shape = if (nowOn) hintedShape() else null
        if (nowOn == outlineOn && (!nowOn || (next == shown && shape == shownShape))) return
        outlineOn = nowOn
        shown.set(next)
        shownShape = shape
        invalidateSelf()
    }

    private fun readFocusedBounds(): Boolean {
        // A dialog over this window outlines its own focus; this window must not show a second one.
        if (!view.hasWindowFocus() || !view.hasFocus()) return false
        view.getFocusedRect(focused)
        if (focused.isEmpty) return false
        // With nothing focused inside, the view reports its whole drawing area.
        if (focused.width() >= view.width * 0.95f && focused.height() >= view.height * 0.95f) return false
        next.set(focused)
        return true
    }

    private val location = IntArray(2)

    /** The hinted shape, only when it belongs to the element this window has focused. */
    private fun hintedShape(): Shape? {
        val shape = CinemaFocusShapeHint.shape ?: return null
        val bounds = CinemaFocusShapeHint.windowBounds?.invoke() ?: return null
        view.getLocationInWindow(location)
        val slack = 4f * density
        val cx = next.centerX() + location[0]
        val cy = next.centerY() + location[1]
        return shape.takeIf { abs(bounds.center.x - cx) < slack && abs(bounds.center.y - cy) < slack }
    }

    override fun draw(canvas: Canvas) {
        if (!outlineOn) return
        val inflate = OUTLINE_GAP_DP * density + paint.strokeWidth / 2f
        val radius = cornerRadius(shown) + inflate
        canvas.drawRoundRect(
            shown.left - inflate, shown.top - inflate,
            shown.right + inflate, shown.bottom + inflate,
            radius, radius, paint
        )
    }

    private fun cornerRadius(r: RectF): Float {
        val w = r.width()
        val h = r.height()
        shownShape?.let { shape ->
            when (val outline = shape.createOutline(Size(w, h), view.layoutDirectionCompose(), Density(density))) {
                is Outline.Rounded -> return outline.roundRect.topLeftCornerRadius.x
                is Outline.Rectangle -> return 0f
                is Outline.Generic -> Unit
            }
        }
        // Shape not known: the corners follow the element's proportions.
        return when {
            // Round icon buttons and avatars.
            w < 72f * density && h < 72f * density && abs(w - h) < 8f * density -> minOf(w, h) / 2f
            // Pills: buttons and chips.
            h <= 56f * density && w >= h * 1.6f -> h / 2f
            else -> 12f * density
        }
    }

    private fun View.layoutDirectionCompose() =
        if (layoutDirection == View.LAYOUT_DIRECTION_RTL) LayoutDirection.Rtl else LayoutDirection.Ltr

    override fun setAlpha(alpha: Int) {
        paint.alpha = alpha
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        paint.colorFilter = colorFilter
    }

    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT

    companion object {
        private val byView = WeakHashMap<View, FocusOutline>()

        fun acquire(view: View): FocusOutline =
            byView.getOrPut(view) { FocusOutline(view).also { it.attach() } }.also { it.users++ }

        fun release(view: View, outline: FocusOutline) {
            outline.users--
            if (outline.users <= 0 && byView[view] === outline) {
                byView.remove(view)
                outline.detach()
            }
        }
    }
}
