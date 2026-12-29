package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.ColorInfo
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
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

    private fun scale(mode: PlayerZoomMode, frame: Float, picture: Float? = null) =
        playerZoomScale(mode, frame, picture, tv)

    private fun assertScale(x: Float, y: Float, actual: AspectScale) {
        assertEquals(x, actual.scaleX, 0.001f)
        assertEquals(y, actual.scaleY, 0.001f)
    }

    @Test
    fun modes_forAWidePictureInsideBars() {
        val bars = scope / tv
        assertScale(1f, 1f, scale(PlayerZoomMode.OFF, tv, scope))
        assertScale(bars, bars, scale(PlayerZoomMode.REMOVE_BLACK_BARS, tv, scope))
        assertScale(1f, bars, scale(PlayerZoomMode.STRETCH, tv, scope))
        assertScale(bars, bars, scale(PlayerZoomMode.FILL, tv, scope))
        assertScale(bars * 1.15f, bars * 1.15f, scale(PlayerZoomMode.ZOOM, tv, scope))
    }

    @Test
    fun modes_forFourByThree() {
        val sides = tv / (4f / 3f)
        assertScale(1f, 1f, scale(PlayerZoomMode.REMOVE_BLACK_BARS, 4f / 3f))
        assertScale(sides, 1f, scale(PlayerZoomMode.STRETCH, 4f / 3f))
        assertScale(sides, sides, scale(PlayerZoomMode.FILL, 4f / 3f))
        assertScale(sides * 1.15f, sides * 1.15f, scale(PlayerZoomMode.ZOOM, 4f / 3f))
    }

    @Test
    fun mpvBars_giveTheSamePictureInEveryMode() {
        val picture = 2f
        // Fit leaves the 4:3 frame at full height; Fill makes it 4/3 as tall as the screen.
        for (mode in listOf(PlayerZoomMode.REMOVE_BLACK_BARS, PlayerZoomMode.STRETCH, PlayerZoomMode.FILL)) {
            val shown = scale(mode, 4f / 3f)
            val pictureHeight = shown.scaleY * (4f / 3f) / picture
            assertEquals(picture, mpvPictureAspect(4f / 3f, tv, shown, 1f / pictureHeight), 0.001f)
        }
    }

    @Test
    fun tenBitVideo_isNotDrawnByTheGpu() {
        fun misread(mime: String, codecs: String?, transfer: Int? = null) = Format.Builder()
            .setSampleMimeType(mime)
            .setCodecs(codecs)
            .setColorInfo(transfer?.let { ColorInfo.Builder().setColorTransfer(it).build() })
            .build()
            .gpuMayMisreadFrames()

        assertTrue(misread(MimeTypes.VIDEO_DOLBY_VISION, "dvhe.08.06"))
        assertTrue(misread(MimeTypes.VIDEO_H265, "hvc1.2.4.L153.B0"))
        assertTrue(misread(MimeTypes.VIDEO_H265, null, C.COLOR_TRANSFER_ST2084))
        assertTrue(misread(MimeTypes.VIDEO_AV1, "av01.0.12M.10"))
        assertTrue(misread(MimeTypes.VIDEO_VP9, "vp09.02.51.10"))
        assertFalse(misread(MimeTypes.VIDEO_H264, "avc1.640028"))
        assertFalse(misread(MimeTypes.VIDEO_H265, "hvc1.1.6.L120.90"))
        assertFalse(misread(MimeTypes.VIDEO_AV1, "av01.0.08M.08"))
    }

    @Test
    fun greenGarbage_isNotReadAsAPicture() {
        val stripes = IntArray(6400) { if (it % 5 == 0) 0xFF98F098.toInt() else 0xFF60B870.toInt() }
        assertTrue(LetterboxDetector.isMisread(stripes))
        assertFalse(LetterboxDetector.isMisread(IntArray(6400) { 0xFF000000.toInt() }))
        assertFalse(LetterboxDetector.isMisread(IntArray(6400) { if (it < 1000) 0xFF000000.toInt() else 0xFF60B870.toInt() }))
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
