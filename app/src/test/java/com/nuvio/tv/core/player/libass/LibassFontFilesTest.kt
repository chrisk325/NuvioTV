package com.nuvio.tv.core.player.libass

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibassFontFilesTest {

    @Test
    fun fontTypes_muxersUse_areFonts() {
        listOf(
            "font/ttf",
            "font/otf",
            "font/collection",
            "font/sfnt",
            "application/x-truetype-font",
            "application/vnd.ms-opentype",
            "application/x-font-ttf",
            "application/x-font-otf",
            "application/x-font-opentype",
            "application/font-sfnt",
            "APPLICATION/X-TRUETYPE-FONT"
        ).forEach { assertTrue(it, LibassFontFiles.isFont("Font.bin", it)) }
    }

    @Test
    fun genericType_isAFontByItsExtension() {
        assertTrue(LibassFontFiles.isFont("Gandhi Sans.TTC", "application/octet-stream"))
        assertTrue(LibassFontFiles.isFont("a.otf", null))
        assertFalse(LibassFontFiles.isFont("cover.jpg", "image/jpeg"))
        assertFalse(LibassFontFiles.isFont(null, "application/octet-stream"))
        assertFalse(LibassFontFiles.isFont("noextension", null))
    }
}

class VideoFrameTimesTest {

    @Test
    fun disabled_recordsNothing() {
        val times = VideoFrameTimes()
        times.add(1_000)
        assertNull(times.after(0))
    }

    @Test
    fun after_givesTheNextFrameRead_inPresentationOrder() {
        val times = VideoFrameTimes().apply { enabled = true }
        // Decode order, as B-frames come.
        listOf(0L, 125_000L, 41_708L, 83_416L).forEach(times::add)
        assertEquals(41_708L, times.after(0))
        assertEquals(83_416L, times.after(41_708))
        assertNull(times.after(125_000))
    }

    @Test
    fun trim_forgetsFramesBefore() {
        val times = VideoFrameTimes().apply { enabled = true }
        listOf(0L, 41_708L, 83_416L).forEach(times::add)
        times.trim(41_708)
        assertEquals(41_708L, times.after(Long.MIN_VALUE))
    }
}
