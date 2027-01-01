package com.nuvio.tv.ui.glass

import android.graphics.Bitmap
import coil3.size.Size
import coil3.transform.Transformation

/*
 * Blurs for pictures that stay as they are: artwork behind a page, the thumbnail of an episode not seen yet, a still of
 * the screen. Each is worked out once, off the main thread, and is then an ordinary picture that costs one draw.
 */
internal object PictureBlur {
    private const val OPAQUE = 0xFF shl 24

    /**
     * Blurs opaque [pixels] of a [width] x [height] picture. What lies [radius] pixels away still counts a little and
     * what is nearer counts for more, evenly, which looks like a Gaussian blur and takes as long for any radius.
     */
    fun soften(pixels: IntArray, width: Int, height: Int, radius: Int) {
        require(width > 0 && height > 0 && pixels.size >= width * height) { "Bad image size ${width}x$height" }
        if (radius <= 0) return
        val turned = IntArray(width * height)
        // Each pass leaves the picture on its side, so that both of them read along a row.
        softenRows(pixels, turned, width, height, radius)
        softenRows(turned, pixels, height, width, radius)
    }

    /** Three even averages in each direction: a smoother blur for the large, flat panels of a still. */
    fun softenEvenly(pixels: IntArray, width: Int, height: Int, radius: Int) {
        if (radius <= 0) return
        val turned = IntArray(width * height)
        repeat(3) {
            averageRows(pixels, turned, width, height, radius)
            averageRows(turned, pixels, height, width, radius)
        }
    }

    private fun softenRows(source: IntArray, target: IntArray, length: Int, rows: Int, radius: Int) {
        val near = radius + 1
        // Multiplying by this and dropping the lower bits divides exactly, for as large as the sums get.
        val weight = (radius + 1).toLong() * (radius + 1)
        val share = ((1L shl SHARE_BITS) + weight - 1) / weight
        val row = IntArray(length + 2 * near + 1)
        for (y in 0 until rows) {
            readRow(source, y * length, length, near, row)
            var red = 0; var green = 0; var blue = 0
            var redIn = 0; var greenIn = 0; var blueIn = 0
            var redOut = 0; var greenOut = 0; var blueOut = 0
            for (offset in -radius..near) {
                val pixel = row[near + offset]
                val r = pixel shr 16 and 0xFF
                val g = pixel shr 8 and 0xFF
                val b = pixel and 0xFF
                val counts = near - if (offset < 0) -offset else offset
                red += r * counts; green += g * counts; blue += b * counts
                if (offset > 0) {
                    redIn += r; greenIn += g; blueIn += b
                } else {
                    redOut += r; greenOut += g; blueOut += b
                }
            }
            var to = y
            for (x in 0 until length) {
                target[to] = OPAQUE or
                    ((red * share ushr SHARE_BITS).toInt() shl 16) or
                    ((green * share ushr SHARE_BITS).toInt() shl 8) or
                    (blue * share ushr SHARE_BITS).toInt()
                to += rows
                red += redIn - redOut; green += greenIn - greenOut; blue += blueIn - blueOut
                val at = near + x
                // One pixel further: this one turns from coming nearer to going away.
                val next = row[at + 1]
                val r = next shr 16 and 0xFF
                val g = next shr 8 and 0xFF
                val b = next and 0xFF
                val coming = row[at + near + 1]
                val gone = row[at - radius]
                redIn += (coming shr 16 and 0xFF) - r
                greenIn += (coming shr 8 and 0xFF) - g
                blueIn += (coming and 0xFF) - b
                redOut += r - (gone shr 16 and 0xFF)
                greenOut += g - (gone shr 8 and 0xFF)
                blueOut += b - (gone and 0xFF)
            }
        }
    }

    private fun averageRows(source: IntArray, target: IntArray, length: Int, rows: Int, radius: Int) {
        val near = radius + 1
        val count = 2L * radius + 1
        val share = ((1L shl SHARE_BITS) + count - 1) / count
        val row = IntArray(length + 2 * near + 1)
        for (y in 0 until rows) {
            readRow(source, y * length, length, near, row)
            var red = 0; var green = 0; var blue = 0
            for (offset in -radius..radius) {
                val pixel = row[near + offset]
                red += pixel shr 16 and 0xFF
                green += pixel shr 8 and 0xFF
                blue += pixel and 0xFF
            }
            var to = y
            for (x in 0 until length) {
                target[to] = OPAQUE or
                    ((red * share ushr SHARE_BITS).toInt() shl 16) or
                    ((green * share ushr SHARE_BITS).toInt() shl 8) or
                    (blue * share ushr SHARE_BITS).toInt()
                to += rows
                val coming = row[near + x + near]
                val gone = row[near + x - radius]
                red += (coming shr 16 and 0xFF) - (gone shr 16 and 0xFF)
                green += (coming shr 8 and 0xFF) - (gone shr 8 and 0xFF)
                blue += (coming and 0xFF) - (gone and 0xFF)
            }
        }
    }

    /** One row of [source] with its first and last pixel repeated past the ends, where the blur reaches as well. */
    private fun readRow(source: IntArray, start: Int, length: Int, margin: Int, row: IntArray) {
        row.fill(source[start], 0, margin)
        source.copyInto(row, margin, start, start + length)
        row.fill(source[start + length - 1], margin + length, row.size)
    }

    private const val SHARE_BITS = 40
}

/**
 * Has Coil hand out a picture blurred. It is shrunk by [downscale] first and stays that small: a blur this strong has no
 * fine detail left to lose, and the work and memory drop by about the square of it. [radius] is in pixels of the picture
 * as it was loaded.
 */
internal class BlurTransformation(
    private val radius: Int = 25,
    private val downscale: Int = DEFAULT_DOWNSCALE
) : Transformation() {

    override val cacheKey: String = "stack_blur_v2_r${radius}_d$downscale"

    override suspend fun transform(input: Bitmap, size: Size): Bitmap {
        val factor = downscale.coerceAtLeast(1)
        val width = (input.width / factor).coerceAtLeast(1)
        val height = (input.height / factor).coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(input, width, height, true)
        val pixels = IntArray(width * height)
        small.getPixels(pixels, 0, width, 0, 0, width, height)
        if (small !== input) small.recycle()
        PictureBlur.soften(pixels, width, height, scaledBlurRadius(radius, factor))
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    companion object {
        /** For thumbnails that are decoded at the size they are shown at. */
        const val DEFAULT_DOWNSCALE = 4

        internal fun scaledBlurRadius(radius: Int, downscale: Int): Int {
            val factor = downscale.coerceAtLeast(1)
            return ((radius.coerceIn(1, 250) + factor / 2) / factor).coerceAtLeast(1)
        }
    }
}
