package com.nuvio.tv.core.aiometadata

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class AioCatalogParityTest {
    /** AIOMetadata's baseCatalogs and animeCatalogs (configure/src/data/catalogs.ts), in its order. */
    private val official = listOf(
        "tmdb.top:movie", "tmdb.top:series", "tmdb.trending:movie", "tmdb.trending:series",
        "tmdb.top_rated:movie", "tmdb.top_rated:series", "tmdb.airing_today:series",
        "tmdb.year:movie", "tmdb.year:series", "tmdb.language:movie", "tmdb.language:series",
        "tvdb.trending:movie", "tvdb.trending:series", "tvdb.genres:movie", "tvdb.genres:series",
        "tvdb.collections:movie", "tvmaze.schedule:series",
        "lumiere.popular:movie", "lumiere.popular:series", "lumiere.trending:movie", "lumiere.trending:series",
        "mal.airing:anime", "mal.upcoming:anime", "mal.schedule:anime", "mal.seasons:anime",
        "mal.80sDecade:anime", "mal.90sDecade:anime", "mal.00sDecade:anime", "mal.10sDecade:anime",
        "mal.20sDecade:anime", "mal.genres:anime", "mal.studios:anime", "mal.top_movies:anime",
        "mal.top_series:anime", "mal.most_favorites:anime", "mal.most_popular:anime", "mal.top_anime:anime",
        "mal.season_top:anime", "mal.season_top_new:anime",
    )

    @Test
    fun catalogsMatchAioMetadataInOrder() {
        assertEquals(official, AioCatalogs.all.map { it.key })
    }

    @Test
    fun catalogsNeedingAKeyAreHiddenWithoutIt() {
        val settings = AioMetadataSettings(enabled = true)
        val ids = AioMetadataAddon.defaultNamedCatalogs(settings, AioOptionLists()).map { it.id }
        assertFalse("tvdb.collections" in ids)
        assertFalse("lumiere.popular" in ids)

        val withKeys = settings.copy(tvdbApiKey = "key", lumiereApiBase = "http://lumiere:8000")
        val keyedIds = AioMetadataAddon.defaultNamedCatalogs(withKeys, AioOptionLists()).map { it.id }
        assertTrue("tvdb.collections" in keyedIds)
        assertTrue("lumiere.trending" in keyedIds)
        assertTrue("tvdbc:" in AioMetadataAddon.metaIdPrefixes(withKeys))
    }

    @Test
    fun lumiereGenreLabelsFollowAioMetadata() {
        assertEquals("Sci-Fi", AioLumiere.genreLabel("sci-fi"))
        assertEquals("TV-Movie", AioLumiere.genreLabel("tv-movie"))
        assertEquals("sci-fi", AioLumiere.genreLabel("sci-fi").lowercase())
    }
}
