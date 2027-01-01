package com.nuvio.tv.ui.glass

import kotlin.math.floor
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** A picture with premultiplied pixels: alpha in the highest byte, then blue, green, and red in the lowest. */
internal class GlassPixels(val width: Int, val height: Int, val pixels: IntArray)

/**
 * A blurred picture with a transparent [margin] on every side for its edges to fade out into.
 * [scale] is how many of its pixels go into one of the picture it was made from.
 */
internal class BakedGlassPixels(
    val width: Int,
    val height: Int,
    val pixels: IntArray,
    val scale: Float,
    val margin: Int,
)

/** An opaque copy of [source], its colours [saturation] times as rich: what [GlassColors] does on the GPU. */
internal fun richGlassPixels(source: GlassPixels, saturation: Float): GlassPixels {
    val from = source.pixels
    val to = IntArray(from.size)
    // In 512ths. At most 2 for the glass times 2 for the user's own choice, so nothing overflows.
    val own = (512f * saturation).roundToInt()
    val grey = 512 - own
    val redShare = (0.213f * grey).roundToInt()
    val blueShare = (0.072f * grey).roundToInt()
    val greenShare = grey - redShare - blueShare
    for (index in from.indices) {
        val pixel = from[index]
        val red = pixel and 0xFF
        val green = (pixel ushr 8) and 0xFF
        val blue = (pixel ushr 16) and 0xFF
        val luma = redShare * red + greenShare * green + blueShare * blue
        val r = ((own * red + luma) shr 9).coerceIn(0, 255)
        val g = ((own * green + luma) shr 9).coerceIn(0, 255)
        val b = ((own * blue + luma) shr 9).coerceIn(0, 255)
        to[index] = (0xFF shl 24) or (b shl 16) or (g shl 8) or r
    }
    return GlassPixels(source.width, source.height, to)
}

/** [source] under a Gaussian blur of [sigma]. A strong blur leaves no detail, so it is made, and kept, smaller. */
internal fun bakeGlass(source: GlassPixels, sigma: Float): BakedGlassPixels {
    val shrink = (sigma / 2.5f).toInt().coerceIn(1, 4)
    val radii = boxRadii(sigma / shrink)
    val margin = radii.sum() + 1
    val width = (source.width + shrink - 1) / shrink + 2 * margin
    val height = (source.height + shrink - 1) / shrink + 2 * margin
    var pixels = IntArray(width * height)
    shrinkInto(source, shrink, pixels, width, margin)
    var spare = IntArray(width * height)
    for (radius in radii) {
        // Each pass turns the picture over, so two of them blur both ways and put it upright again.
        blurLines(pixels, spare, width, height, radius)
        blurLines(spare, pixels, height, width, radius)
    }
    return BakedGlassPixels(width, height, pixels, 1f / shrink, margin)
}

/** The radii of three box blurs that together come close to a Gaussian one of [sigma]. */
internal fun boxRadii(sigma: Float): IntArray {
    val variance = 12f * sigma * sigma
    var small = floor(sqrt(variance / 3f + 1f)).toInt()
    if (small % 2 == 0) small--
    val smallCount = ((variance - 3 * small * small - 12 * small - 9) / (-4f * small - 4f)).roundToInt()
    return IntArray(3) { index -> ((if (index < smallCount) small else small + 2) - 1) / 2 }
}

private fun shrinkInto(source: GlassPixels, shrink: Int, target: IntArray, targetWidth: Int, margin: Int) {
    var row = margin
    for (top in 0 until source.height step shrink) {
        val bottom = minOf(top + shrink, source.height)
        var out = row * targetWidth + margin
        for (left in 0 until source.width step shrink) {
            val right = minOf(left + shrink, source.width)
            var a = 0
            var b = 0
            var g = 0
            var r = 0
            for (y in top until bottom) {
                val line = y * source.width
                for (x in left until right) {
                    val pixel = source.pixels[line + x]
                    a += pixel ushr 24
                    b += (pixel ushr 16) and 0xFF
                    g += (pixel ushr 8) and 0xFF
                    r += pixel and 0xFF
                }
            }
            val count = (bottom - top) * (right - left)
            target[out++] = ((a / count) shl 24) or ((b / count) shl 16) or ((g / count) shl 8) or (r / count)
        }
        row++
    }
}

/** Averages each row of [from] over [radius] to both sides, and writes it into a column of [to]. */
private fun blurLines(from: IntArray, to: IntArray, width: Int, height: Int, radius: Int) {
    val weight = 65536 / (2 * radius + 1)
    for (y in 0 until height) {
        val line = y * width
        var a = 0
        var b = 0
        var g = 0
        var r = 0
        for (x in 0 until minOf(radius, width)) {
            val pixel = from[line + x]
            a += pixel ushr 24
            b += (pixel ushr 16) and 0xFF
            g += (pixel ushr 8) and 0xFF
            r += pixel and 0xFF
        }
        var out = y
        for (x in 0 until width) {
            val entering = x + radius
            if (entering < width) {
                val pixel = from[line + entering]
                a += pixel ushr 24
                b += (pixel ushr 16) and 0xFF
                g += (pixel ushr 8) and 0xFF
                r += pixel and 0xFF
            }
            val leaving = x - radius - 1
            if (leaving >= 0) {
                val pixel = from[line + leaving]
                a -= pixel ushr 24
                b -= (pixel ushr 16) and 0xFF
                g -= (pixel ushr 8) and 0xFF
                r -= pixel and 0xFF
            }
            to[out] = (((a * weight + 32768) ushr 16) shl 24) or
                (((b * weight + 32768) ushr 16) shl 16) or
                (((g * weight + 32768) ushr 16) shl 8) or
                ((r * weight + 32768) ushr 16)
            out += height
        }
    }
}
