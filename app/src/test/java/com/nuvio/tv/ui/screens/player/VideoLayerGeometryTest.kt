package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class VideoLayerGeometryTest {

    /** Where layer pixel [x] lands on screen: setGeometry puts the layer origin at destination.left. */
    private fun VideoLayerGeometry.screenX(x: Int): Float =
        destination.left + x * destination.width.toFloat() / crop.width

    private fun VideoLayerGeometry.screenY(y: Int): Float =
        destination.top + y * destination.height.toFloat() / crop.height

    @Test
    fun unzoomedFillsTheView() {
        val geometry = videoLayerGeometry(1280, 720, AspectScale(1f, 1f))!!
        assertEquals(LayerRect(0, 0, 1280, 720), geometry.crop)
        assertEquals(LayerRect(0, 0, 1280, 720), geometry.destination)
    }

    @Test
    fun zoomKeepsTheVisiblePictureInsideTheView() {
        val geometry = videoLayerGeometry(1280, 720, AspectScale(1.33f, 1.33f))!!
        // The zoom keeps its scale...
        assertEquals(1.33f, geometry.destination.width.toFloat() / geometry.crop.width, 0.01f)
        assertEquals(1.33f, geometry.destination.height.toFloat() / geometry.crop.height, 0.01f)
        // ...and what shows of it stays on the screen, to within a pixel, and covers it.
        val left = geometry.screenX(geometry.crop.left)
        val right = geometry.screenX(geometry.crop.right)
        val top = geometry.screenY(geometry.crop.top)
        val bottom = geometry.screenY(geometry.crop.bottom)
        assertTrue("left=$left", left >= -0.5f && left <= 1.5f)
        assertTrue("right=$right", right <= 1280.5f && right >= 1278.5f)
        assertTrue("top=$top", top >= -0.5f && top <= 1.5f)
        assertTrue("bottom=$bottom", bottom <= 720.5f && bottom >= 718.5f)
        // The crop is centred.
        assertEquals(geometry.crop.left, 1280 - geometry.crop.right)
        assertEquals(geometry.crop.top, 720 - geometry.crop.bottom)
    }

    @Test
    fun aPictureNarrowerThanTheViewIsCentredUncropped() {
        // A 4:3 picture fitted on a 16:9 view and zoomed 1.15 is still narrower than the view.
        val geometry = videoLayerGeometry(1920, 1080, AspectScale(0.75f * 1.15f, 1.15f))!!
        assertEquals(0, geometry.crop.left)
        assertEquals(1920, geometry.crop.right)
        val left = geometry.screenX(0)
        val right = geometry.screenX(1920)
        assertEquals(1920f - right, left, 1f)
        assertTrue(left > 0f)
        // Vertically it overflows, so it is cropped to the view.
        assertTrue(geometry.crop.top > 0)
        assertTrue(geometry.screenY(geometry.crop.top) >= -0.5f)
        assertTrue(geometry.screenY(geometry.crop.bottom) <= 1080.5f)
    }

    @Test
    fun noGeometryWithoutASize() {
        assertNull(videoLayerGeometry(0, 720, AspectScale(1f, 1f)))
        assertNull(videoLayerGeometry(1280, 720, AspectScale(0f, 1f)))
    }
}
