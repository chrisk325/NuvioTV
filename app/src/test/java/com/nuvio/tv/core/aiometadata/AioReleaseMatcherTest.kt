package com.nuvio.tv.core.aiometadata

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AioReleaseMatcherTest {
    @Test
    fun movieWithYearAndQuality() {
        val parsed = AioReleaseMatcher.parse("Dune.Part.Two.2024.2160p.WEB-DL.DDP5.1.Atmos.x265.mkv")!!
        assertEquals("Dune Part Two", parsed.title)
        assertEquals(2024, parsed.year)
        assertFalse(parsed.isSeries)
    }

    @Test
    fun episodeName() {
        val parsed = AioReleaseMatcher.parse("The.Last.of.Us.S02E03.1080p.WEB.h264-GROUP.mkv")!!
        assertEquals("The Last of Us", parsed.title)
        assertTrue(parsed.isSeries)
        assertEquals(2, parsed.season)
    }

    @Test
    fun seasonPackWithBracketedGroup() {
        val parsed = AioReleaseMatcher.parse("[Group] Frieren Season 1 [1080p]")!!
        assertEquals("Frieren", parsed.title)
        assertTrue(parsed.isSeries)
        assertEquals(1, parsed.season)
    }

    @Test
    fun yearInParentheses() {
        val parsed = AioReleaseMatcher.parse("Blade Runner 2049 (2017) 1080p BluRay")!!
        assertEquals("Blade Runner 2049", parsed.title)
        assertEquals(2017, parsed.year)
    }
}
