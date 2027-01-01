package com.nuvio.tv.ui.components

import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class GlassBakeTest {

    private val grey = (0xFF shl 24) or (0x80 shl 16) or (0x80 shl 8) or 0x80

    private fun picture(width: Int = 64, height: Int = 36, pixel: (x: Int, y: Int) -> Int = { _, _ -> grey }) =
        GlassPixels(width, height, IntArray(width * height) { pixel(it % width, it / width) })

    @Test
    fun anEvenPictureKeepsItsColourAndFadesOutAtItsEdges() {
        for (sigma in listOf(0.5f, 1.9f, 6f, 13f)) {
            val baked = bakeGlass(picture(160, 90), sigma)
            assertEquals(baked.width * baked.height, baked.pixels.size)
            assertEquals(grey, baked.pixels[baked.height / 2 * baked.width + baked.width / 2])
            assertEquals(0, baked.pixels.first())
            assertEquals(0, baked.pixels.last())
        }
    }

    @Test
    fun aStrongBlurIsKeptSmall() {
        assertEquals(1f, bakeGlass(picture(), 1.9f).scale, 0f)
        assertEquals(0.25f, bakeGlass(picture(), 12f).scale, 0f)
    }

    @Test
    fun aSpotSpreadsTheSameBothWays() {
        val spot = picture(41, 41) { x, y -> if (x == 20 && y == 20) grey or 0xFF else 0xFF shl 24 }
        val baked = bakeGlass(spot, 1.9f)
        fun red(x: Int, y: Int) = baked.pixels[(y + baked.margin) * baked.width + x + baked.margin] and 0xFF
        assertTrue(red(20, 20) > red(22, 20))
        assertEquals(red(18, 20), red(22, 20))
        assertEquals(red(20, 18), red(20, 22))
        // The passes round one after the other.
        assertTrue(abs(red(22, 20) - red(20, 22)) <= 1)
    }

    @Test
    fun vibrancyLeavesGreyAlone() {
        assertEquals(grey, vibrantGlassPixels(picture()).pixels[0])
    }
}
