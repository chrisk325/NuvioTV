package com.nuvio.tv.ui.screens.player

import com.nuvio.tv.core.player.LetterboxDetector
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BlackBarZoomTest {
    private val tv = 16f / 9f
    private val scope = 2.39f

    @Test
    fun bakedInBars_zoomLikeATrailer() {
        val bar = 0.13f
        val picture = letterboxPictureAspect(tv, bar)
        assertEquals(LetterboxDetector.zoomFor(bar), blackBarZoomScale(tv, picture, tv), 0.001f)
    }

    @Test
    fun wideFrame_zoomsUntilItFillsTheHeight() {
        assertEquals(scope / tv, blackBarZoomScale(scope, null, tv), 0.001f)
    }

    @Test
    fun wideFrameWithBars_removesBoth() {
        assertEquals(scope / tv, blackBarZoomScale(2f, scope, tv), 0.001f)
    }

    @Test
    fun videoWithoutTopAndBottomBars_isNotZoomed() {
        assertEquals(1f, blackBarZoomScale(tv, null, tv), 0.001f)
        assertEquals(1f, blackBarZoomScale(1920f / 1076f, null, tv), 0f)
        assertEquals(1f, blackBarZoomScale(4f / 3f, null, tv), 0.001f)
        assertEquals(1f, blackBarZoomScale(null, null, tv), 0f)
        assertEquals(1f, blackBarZoomScale(tv, scope, 0f), 0f)
    }

    @Test
    fun letterboxedFourByThree_fillsTheScreen() {
        assertEquals(4f / 3f, blackBarZoomScale(4f / 3f, tv, tv), 0.001f)
    }

    @Test
    fun fullFrameLogos_doNotEndTheSearch() {
        val finder = BlackBarFinder()
        repeat(30) { finder.onSample(0f) }
        assertEquals(0f, finder.bar, 0f)

        repeat(4) { finder.onSample(0.135f) }
        assertEquals(0.135f, finder.bar, 0.001f)
        assertFalse(finder.isSettled)
    }

    @Test
    fun barsSeenAgain_areSettled() {
        val finder = BlackBarFinder()
        repeat(10) { finder.onSample(0.135f) }
        assertTrue(finder.isSettled)

        repeat(20) { finder.onSample(0f) }
        assertEquals(0.135f, finder.bar, 0.001f)
    }

    @Test
    fun darkSceneTakenForBars_isUndoneAndSearchedAgain() {
        val finder = BlackBarFinder()
        repeat(4) { finder.onSample(0.1f) }
        assertEquals(0.1f, finder.bar, 0.001f)

        repeat(6) { finder.onSample(0f) }
        assertEquals(0f, finder.bar, 0f)
        assertFalse(finder.isSettled)

        repeat(4) { finder.onSample(0.135f) }
        assertEquals(0.135f, finder.bar, 0.001f)
    }

    @Test
    fun blackFrames_doNotCount() {
        val finder = BlackBarFinder()
        repeat(3) { finder.onSample(0.135f) }
        repeat(5) { finder.onSample(null) }
        finder.onSample(0.135f)
        assertEquals(0.135f, finder.bar, 0.001f)
    }
}
