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
import androidx.compose.ui.platform.LocalView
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
        if (nowOn == outlineOn && (!nowOn || next == shown)) return
        outlineOn = nowOn
        shown.set(next)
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

    /** The focused element's shape is not known here, so the corners follow its proportions. */
    private fun cornerRadius(r: RectF): Float {
        val w = r.width()
        val h = r.height()
        return when {
            // Round icon buttons and avatars.
            w < 72f * density && h < 72f * density && abs(w - h) < 8f * density -> minOf(w, h) / 2f
            // Pills: buttons and chips.
            h <= 56f * density && w >= h * 1.6f -> h / 2f
            else -> 12f * density
        }
    }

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
