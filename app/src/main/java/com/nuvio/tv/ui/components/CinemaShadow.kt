package com.nuvio.tv.ui.components

import android.graphics.Bitmap
import android.graphics.NinePatch
import android.graphics.Paint
import android.graphics.RectF
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * False where cards lie flat on the page. Over light, blurred artwork their shadows show as dark
 * boxes, cut off at the edges of the row.
 */
internal val LocalCardShadows = staticCompositionLocalOf { true }

/**
 * The two shadows of a Cinema card: a small one at rest and a long, low one while it is selected.
 *
 * Each is a single small bitmap, made once and stretched behind every card, so a card costs one
 * textured draw and looks the same on every version of Android.
 */
internal object CinemaShadow {
    /** Space a row leaves under its cards, so the long shadow is not cut off at the row's edge. */
    val Room = 50.dp

    private const val REST_ALPHA = 0.40f
    private const val LIFT_ALPHA = 0.30f

    /** [hollow] is the same without its middle, which the card lies over as long as it is not much larger than that. */
    private class Patch(
        val nine: NinePatch,
        val hollow: NinePatch,
        val marginX: Float,
        val marginY: Float,
        val drop: Float
    )

    private var density = 0f
    private var rest: Patch? = null
    private var lifted: Patch? = null
    private var wideRest: Patch? = null
    private var wideLifted: Patch? = null
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val bounds = android.graphics.Rect()

    /** Draws behind a card of this scope's size, drawn at [scale] around its middle. */
    fun DrawScope.drawCardShadow(scale: Float, lift: Float, resting: Boolean = true) {
        prepare(this.density)
        val amount = lift.coerceIn(0f, 1f)
        val wide = size.width > size.height
        if (resting && amount < 1f) (if (wide) wideRest else rest)?.let { draw(it, scale, 1f - amount) }
        if (amount > 0f) (if (wide) wideLifted else lifted)?.let { draw(it, scale, amount) }
    }

    private fun DrawScope.draw(patch: Patch, scale: Float, alpha: Float) {
        val growX = size.width * (scale - 1f) / 2f
        val growY = size.height * (scale - 1f) / 2f
        bounds.set(
            (-growX - patch.marginX).roundToInt(),
            (-growY - patch.marginY + patch.drop).roundToInt(),
            (size.width + growX + patch.marginX).roundToInt(),
            (size.height + growY + patch.marginY + patch.drop).roundToInt()
        )
        paint.alpha = (alpha * 255f).roundToInt()
        // The cards are opaque, and every pixel under them would be blended for nothing.
        val hidden = growX + 1f < patch.marginX && growY + patch.drop + 1f < patch.marginY
        (if (hidden) patch.hollow else patch.nine).draw(drawContext.canvas.nativeCanvas, bounds, paint)
    }

    private fun prepare(current: Float) {
        if (density == current) return
        density = current
        // Reference values are in 1920-wide units. Convert to dp, then use half the
        // blur radius as the Gaussian standard deviation for the cached edge profile.
        fun shadow(radius: Float, drop: Float, opacity: Float): Patch {
            val sigma = radius * current / 4f
            return patch(sigma, sigma, drop * current / 2f, opacity)
        }
        rest = shadow(24f, 4f, REST_ALPHA)
        lifted = shadow(50f, 40f, LIFT_ALPHA)
        wideRest = shadow(12f, 4f, 0.18f)
        wideLifted = shadow(45f, 40f, LIFT_ALPHA)
    }

    private fun patch(sigmaX: Float, sigmaY: Float, drop: Float, alpha: Float): Patch {
        val marginX = ceil(sigmaX * 3.5f).toInt()
        val marginY = ceil(sigmaY * 3.5f).toInt()
        val columns = profile(marginX, sigmaX)
        val rows = profile(marginY, sigmaY)
        val pixels = IntArray(columns.size * rows.size)
        for (y in rows.indices) for (x in columns.indices) {
            pixels[y * columns.size + x] = (columns[x] * rows[y] * alpha * 255f).roundToInt() shl 24
        }
        val bitmap = Bitmap.createBitmap(pixels, columns.size, rows.size, Bitmap.Config.ARGB_8888)
        return Patch(
            NinePatch(bitmap, chunk(columns.size / 2, rows.size / 2, hollow = false), null),
            NinePatch(bitmap, chunk(columns.size / 2, rows.size / 2, hollow = true), null),
            marginX.toFloat(),
            marginY.toFloat(),
            drop
        )
    }

    /** How much of the shadow there is across its width: nothing, up over the edge, full, and back. */
    private fun profile(margin: Int, sigma: Float): FloatArray {
        val side = margin * 2
        return FloatArray(side * 2 + 1) { index ->
            val fromEnd = minOf(index, side * 2 - index)
            normal((fromEnd + 0.5f - margin) / sigma)
        }
    }

    /** The share of a bell curve that lies below [x]. */
    private fun normal(x: Float): Float {
        val t = 1f / (1f + 0.2316419f * abs(x))
        val tail = exp(-x * x / 2f) / sqrt(2f * PI.toFloat()) *
            t * (0.31938153f + t * (-0.35656378f + t * (1.7814779f + t * (-1.8212559f + t * 1.3302744f))))
        return if (x >= 0f) 1f - tail else tail
    }

    /** Android's nine-patch description: one stretchable pixel in the middle, both ways. */
    private fun chunk(x: Int, y: Int, hollow: Boolean): ByteArray =
        ByteBuffer.allocate(84).order(ByteOrder.nativeOrder()).apply {
            put(1); put(2); put(2); put(9)
            repeat(7) { putInt(0) }
            putInt(x); putInt(x + 1)
            putInt(y); putInt(y + 1)
            // What is known of the colour of each part: nothing, or that there is none, so that it is left out.
            repeat(9) { part -> putInt(if (hollow && part == 4) 0 else 1) }
        }.array()
}

/** Gives a row [room] more height to draw shadows in without taking that room from the page. */
internal fun Modifier.shadowRoom(room: Dp): Modifier = layout { measurable, constraints ->
    val extra = room.roundToPx()
    // The LazyRow adds matching bottom padding. Measure that padding outside
    // the parent's height budget so short rows still fit their full controls.
    val placeable = measurable.measure(constraints.offset(vertical = extra))
    layout(placeable.width, (placeable.height - extra).coerceAtLeast(0)) { placeable.place(0, 0) }
}
