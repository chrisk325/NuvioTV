package com.nuvio.tv.ui.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ArtworkSizeTest {
    @Test
    fun `finds the small copy of a background`() {
        assertEquals("https://image.tmdb.org/t/p/w780/a.jpg", smallArtworkUrl("https://image.tmdb.org/t/p/original/a.jpg"))
        assertEquals(
            "https://images.metahub.space/background/small/tt0203259/img",
            smallArtworkUrl("https://images.metahub.space/background/medium/tt0203259/img")
        )
        assertEquals(
            "https://artworks.thetvdb.com/banners/v4/series/433637/backgrounds/69c4578d3ec16_t.jpg",
            smallArtworkUrl("https://artworks.thetvdb.com/banners/v4/series/433637/backgrounds/69c4578d3ec16.jpg")
        )
    }

    @Test
    fun `leaves small copies and other pictures alone`() {
        assertNull(smallArtworkUrl("https://artworks.thetvdb.com/banners/fanart/original/75692-1_t.jpg"))
        assertNull(smallArtworkUrl("https://artworks.thetvdb.com/banners/v4/series/1/posters/a.jpg"))
        assertNull(smallArtworkUrl("https://example.com/a.jpg"))
    }

    @Test
    fun `takes the first IMDb id for a metahub background`() {
        assertEquals(
            "https://images.metahub.space/background/medium/tt0203259/img",
            metahubBackground(listOf(null, "tmdb:2734", "tt0203259:28:8"))
        )
        assertNull(metahubBackground(listOf("tvdb:75692", null)))
    }
}
