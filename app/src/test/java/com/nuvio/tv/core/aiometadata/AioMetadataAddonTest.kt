package com.nuvio.tv.core.aiometadata

import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.ui.screens.home.shouldShowOnHome
import okhttp3.OkHttpClient
import okhttp3.Request
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotEquals
import kotlin.test.assertTrue

class AioMetadataAddonTest {

    @Test
    fun `anime movie search follows the earlier anime search until chosen`() {
        val kitsu = AioMetadataSettings(enabled = true, animeSearch = AioAnimeSearchProvider.KITSU)
        assertEquals(AioAnimeSearchProvider.KITSU, kitsu.animeMovieSearchProvider)
        assertEquals(
            AioAnimeSearchProvider.SIMKL,
            kitsu.copy(animeMovieSearch = AioAnimeSearchProvider.SIMKL).animeMovieSearchProvider,
        )
    }

    @Test
    fun `anime search keeps the formats AIOMetadata keeps on every provider`() {
        val settings = AioMetadataSettings(enabled = true)
        assertEquals(setOf("tv", "ova", "ona", "tv special"), AioSearchEngine.animeFormatsFor(settings, movies = false, malNames = true))
        assertEquals(setOf("movie"), AioSearchEngine.animeFormatsFor(settings, movies = true, malNames = true))
    }

    @Test
    fun `renamed catalogs show the user's names and keep their ids`() {
        val base = AioMetadataSettings(enabled = true, showPrefix = false)
        val renamed = base.copy(
            catalogNames = mapOf(
                AioCatalogs.nameKey("tmdb.top", "movie") to "Popular Films",
                AioCatalogs.nameKey(AioCatalogs.SEARCH_ANIME_MOVIE, "anime") to "Anime Films",
                AioCatalogs.nameKey("tmdb.top", "series") to "   ",
            )
        ).normalized()
        assertEquals(2, renamed.catalogNames.size)
        val catalogs = AioMetadataAddon.catalogs(renamed, AioOptionLists())
        val defaults = AioMetadataAddon.catalogs(base, AioOptionLists())
        assertEquals(defaults.map { it.id to it.type }, catalogs.map { it.id to it.type })
        assertEquals("Popular Films", catalogs.single { it.id == "tmdb.top" && it.type == "movie" }.name)
        assertEquals("TMDB Popular", catalogs.single { it.id == "tmdb.top" && it.type == "series" }.name)
        assertEquals("Anime Films", catalogs.single { it.id == AioCatalogs.SEARCH_ANIME_MOVIE }.name)
        assertEquals(defaults, AioMetadataAddon.defaultNamedCatalogs(renamed, AioOptionLists()))
        assertNotEquals(AioMetadataAddon.manifestUrl(base), AioMetadataAddon.manifestUrl(renamed))
    }

    @Test
    fun `anime series and anime movies are searched in their own catalogs`() {
        val on = AioMetadataAddon.catalogs(AioMetadataSettings(enabled = true, animeProvider = AioAnimeProvider.MAL), AioOptionLists())
        val search = on.filter { it.id == AioCatalogs.SEARCH_ANIME || it.id == AioCatalogs.SEARCH_ANIME_MOVIE }
        assertEquals(listOf(AioCatalogs.SEARCH_ANIME, AioCatalogs.SEARCH_ANIME_MOVIE), search.map { it.id })
        assertTrue(search.all { it.type == "anime" })
        val off = AioMetadataAddon.catalogs(AioMetadataSettings(enabled = true, animeProvider = AioAnimeProvider.OFF), AioOptionLists())
        assertTrue(off.none { it.id == AioCatalogs.SEARCH_ANIME || it.id == AioCatalogs.SEARCH_ANIME_MOVIE })
    }

    @Test
    fun `simkl anime search keeps the formats AIOMetadata keeps`() {
        val settings = AioMetadataSettings(enabled = true)
        assertEquals(setOf("movie"), AioSearchEngine.simklAnimeTypes(settings, movies = true))
        assertEquals(setOf("tv", "ova", "ona", "special"), AioSearchEngine.simklAnimeTypes(settings, movies = false))
        assertEquals(
            setOf("tv", "ona"),
            AioSearchEngine.simklAnimeTypes(settings.copy(animeUseImdbIdForCatalogAndSearch = true), movies = false),
        )
    }

    @Test
    fun `simkl results open under the anime provider's id`() {
        val ids = AioSearchEngine.simklIds(
            kotlinx.serialization.json.Json.parseToJsonElement(
                """{"simkl":39687,"mal":"5114","anidb":"6107","imdb":"tt1355642","tmdb":"31911","kitsu":"3936"}"""
            ) as kotlinx.serialization.json.JsonObject
        )
        assertEquals(5114, ids.malId)
        assertEquals(31911, ids.tmdbId)
        val settings = AioMetadataSettings(enabled = true)
        assertEquals("mal:5114", AioSearchEngine.animeItemId(settings.copy(animeProvider = AioAnimeProvider.MAL), "series", ids))
        assertEquals("kitsu:3936", AioSearchEngine.animeItemId(settings.copy(animeProvider = AioAnimeProvider.KITSU), "series", ids))
        assertEquals("tmdb:31911", AioSearchEngine.animeItemId(settings.copy(animeProvider = AioAnimeProvider.TMDB), "movie", ids))
        assertEquals(
            "tt1355642",
            AioSearchEngine.animeItemId(settings.copy(animeUseImdbIdForCatalogAndSearch = true), "series", ids),
        )
        assertEquals(null, AioSearchEngine.animeItemId(settings, "series", AioIds()))
    }

    @Test
    fun `manifest url changes with settings but stays on the built-in host`() {
        val first = AioMetadataAddon.manifestUrl(AioMetadataSettings(enabled = true))
        val second = AioMetadataAddon.manifestUrl(AioMetadataSettings(enabled = true, language = "de-DE"))
        assertTrue(AioMetadataAddon.isBuiltInUrl(first))
        assertTrue(first.substringBefore('?').endsWith("/manifest.json"))
        assertNotEquals(first, second)
        assertEquals(first, AioMetadataAddon.manifestUrl(AioMetadataSettings(enabled = true)))
    }

    @Test
    fun `addon base url keeps the settings query after resource paths`() {
        val settings = AioMetadataSettings(enabled = true)
        val base = AioMetadataAddon.baseUrl(settings)
        assertTrue(AioMetadataAddon.isBuiltInUrl(base))
        assertFalse("/manifest.json" in base)
        // The app's catalog and meta URLs put the path before the base URL's query.
        val path = base.substringBefore('?')
        val query = base.substring(path.length)
        assertTrue(query.startsWith("?cfg="))
        assertTrue(AioMetadataAddon.isBuiltInUrl("$path/meta/series/tt0903747.json$query"))
        assertTrue(AioMetadataAddon.isBuiltInUrl("$path/catalog/movie/tmdb.top/genre=Science%20Fiction&skip=40.json$query"))
    }

    @Test
    fun `managed addon reads like an installed addon`() {
        val settings = AioMetadataSettings(enabled = true)
        val addon = AioMetadataAddon.managedAddon(settings)
        assertEquals(AioMetadataAddon.ID, addon.id)
        assertEquals(AioMetadataAddon.baseUrl(settings), addon.baseUrl)
        assertTrue(addon.enabled)
        assertTrue(addon.catalogs.any { it.id == "tmdb.top" && it.rawType == "movie" })
        assertTrue(addon.catalogs.single { it.id == "tmdb.top" && it.rawType == "movie" }.shouldShowOnHome())
        assertFalse(addon.catalogs.single { it.id == "mal.upcoming" }.shouldShowOnHome())
        assertTrue(addon.resources.any { it.name == "meta" })
        assertNotEquals(addon.baseUrl, AioMetadataAddon.managedAddon(settings.copy(language = "de-DE")).baseUrl)
    }

    @Test
    fun `interceptor answers the manifest without the network`() {
        val client = OkHttpClient.Builder().addInterceptor(AioMetadataInterceptor()).build()
        val url = AioMetadataAddon.manifestUrl(AioMetadataRepository.snapshot())
        client.newCall(Request.Builder().url(url).build()).execute().use { response ->
            assertEquals(200, response.code)
            val body = response.body.string()
            assertTrue("\"id\":\"${AioMetadataAddon.ID}\"" in body.replace(" ", ""))
            assertTrue("\"pageSize\":40" in body.replace(" ", ""))
        }
    }

    @Test
    fun `catalogs off home stay in the manifest and follow the anime switch`() {
        val settings = AioMetadataSettings(enabled = true)
        val catalogs = AioMetadataAddon.catalogs(settings)
        val keys = catalogs.map { "${it.id}:${it.type}" }
        assertTrue("tmdb.top:movie" in keys)
        assertTrue("mal.airing:anime" in keys)
        assertTrue("${AioCatalogs.SEARCH}:movie" in keys)
        // Every catalog is offered to Discover; only the chosen ones go on Home.
        assertFalse(catalogs.single { it.id == "mal.upcoming" }.showInHome)
        assertTrue(catalogs.single { it.id == "tmdb.top" && it.type == "movie" }.showInHome)
        // TVDB catalogs need a TVDB key.
        assertFalse("tvdb.trending:series" in keys)
        assertTrue("tvdb.trending:series" in AioMetadataAddon.catalogs(settings.copy(tvdbApiKey = "k")).map { "${it.id}:${it.type}" })

        val noAnime = AioMetadataAddon.catalogs(settings.copy(animeProvider = AioAnimeProvider.OFF, searchEnabled = false))
        assertTrue(noAnime.none { it.type == "anime" })
        assertTrue(noAnime.none { it.id == AioCatalogs.SEARCH })
    }

    @Test
    fun `meta resource covers anime ids only when anime metadata is on`() {
        val withAnime = AioMetadataAddon.managedAddon(AioMetadataSettings(enabled = true))
        val withoutAnime = AioMetadataAddon.managedAddon(AioMetadataSettings(enabled = true, animeProvider = AioAnimeProvider.OFF))
        assertTrue(withAnime.coversMeta("series", "kitsu:1"))
        assertTrue(withAnime.coversMeta("movie", "tt0111161"))
        assertFalse(withoutAnime.coversMeta("series", "mal:1"))
    }

    @Test
    fun `percent decoding handles utf8 and plus`() {
        assertEquals("Sci-Fi & Fantasy", "Sci-Fi%20%26%20Fantasy".aioPercentDecode())
        assertEquals("a b", "a+b".aioPercentDecode())
        assertEquals("Pokémon", "Pok%C3%A9mon".aioPercentDecode())
        assertEquals("Pokémon", "Pokémon".aioPercentEncode().aioPercentDecode())
    }

    @Test
    fun `tmdb genres map both ways`() {
        assertEquals(878, AioTmdbGenres.idForName("movie", "science fiction"))
        assertEquals("Sci-Fi & Fantasy", AioTmdbGenres.nameForId("series", 10765))
    }

    @Test
    fun `streaming services and custom lists become catalogs`() {
        val settings = AioMetadataSettings(
            enabled = true,
            showPrefix = true,
            streamingServices = listOf("nfx"),
            customLists = listOf(AioCustomList(id = "abc", source = AioListSource.TMDB, reference = "8136", name = "Picks", type = "movie")),
        )
        val catalogs = AioMetadataAddon.catalogs(settings)
        val netflixMovies = catalogs.single { it.id == "streaming.nfx" && it.type == "movie" }
        assertEquals("AIOMetadata - Netflix (Movies)", netflixMovies.name)
        assertTrue(catalogs.any { it.id == "streaming.nfx" && it.type == "series" })
        assertEquals(listOf("movie"), catalogs.filter { it.id == "list.abc" }.map { it.type })
        assertTrue(catalogs.filter { it.id == "streaming.nfx" || it.id == "list.abc" }.all { it.showInHome })

        val discoverOnly = AioMetadataAddon.catalogs(
            settings.copy(
                discoverOnlyStreaming = setOf("nfx"),
                customLists = settings.customLists.map { it.copy(showInHome = false) },
            ),
        ).filter { it.id == "streaming.nfx" || it.id == "list.abc" }
        assertEquals(3, discoverOnly.size)
        assertTrue(discoverOnly.none { it.showInHome })
    }

    @Test
    fun `discover parameters follow AIOMetadata`() = kotlinx.coroutines.test.runTest {
        val settings = AioMetadataSettings(enabled = true, language = "en-GB", ageRating = AioAgeRating.PG13)
        val topRated = AioCatalogEngine.discoverParameters(settings, "movie", "tmdb.top_rated", genre = null, page = 2)
        assertEquals("vote_average.desc", topRated["sort_by"])
        assertEquals("500", topRated["vote_count.gte"])
        assertEquals("99,10755", topRated["without_genres"])
        assertEquals("G|PG|PG-13", topRated["certification"])
        assertEquals("2", topRated["page"])

        val year = AioCatalogEngine.discoverParameters(settings, "series", "tmdb.year", genre = "1999", page = 1)
        assertEquals("1999", year["first_air_date_year"])
        assertEquals("TV-Y|TV-Y7|TV-G|TV-PG|TV-14", year["certification"])

        val popularSeries = AioCatalogEngine.discoverParameters(settings, "series", "tmdb.top", genre = null, page = 1)
        assertEquals("primary_release_date.desc", popularSeries["sort_by"])
        assertEquals("GB", popularSeries["watch_region"])

        val airing = AioCatalogEngine.discoverParameters(settings, "series", "tmdb.airing_today", genre = "de", page = 1)
        assertEquals("DE", airing["with_origin_country"])
        assertEquals("2|3|4", airing["with_type"])
        assertFalse(airing.containsKey("vote_count.gte"))
    }

    @Test
    fun `age rating filter matches AIOMetadata`() {
        assertTrue(AioCatalogEngine.passesAgeRating("PG-13", "movie", AioAgeRating.PG13))
        assertFalse(AioCatalogEngine.passesAgeRating("R", "movie", AioAgeRating.PG13))
        assertFalse(AioCatalogEngine.passesAgeRating("TV-MA", "series", AioAgeRating.PG13))
        assertTrue(AioCatalogEngine.passesAgeRating("TV-14", "series", AioAgeRating.PG13))
        // MAL hands MPAA ratings to series.
        assertFalse(AioCatalogEngine.passesAgeRating("R", "series", AioAgeRating.PG13))
        assertTrue(AioCatalogEngine.passesAgeRating(null, "movie", AioAgeRating.G))
        assertTrue(AioCatalogEngine.passesAgeRating("NR", "movie", AioAgeRating.G))
        assertEquals(null, AioCatalogEngine.certificationFilter(AioAgeRating.NC17, "movie"))
    }

    @Test
    fun `url patterns resolve like AIOMetadata`() {
        val settings = AioMetadataSettings(rpdbApiKey = "t0-key", posterRatingProvider = AioPosterRatingProvider.RPDB)
        val withImdb = AioIds(id = "tt1", imdbId = "tt1", tmdbId = 5)
        assertEquals(
            "https://api.ratingposterdb.com/t0-key/imdb/poster-default/tt1.jpg?fallback=true",
            AioArt.resolveCustomArtUrl(AioArt.RPDB_DEFAULT_PATTERN, withImdb, "movie", settings, AioArt.PatternExtra()),
        )
        // Without an IMDb id the rating poster falls back to the TMDB id.
        assertEquals(
            "https://api.ratingposterdb.com/t0-key/tmdb/poster-default/series-5.jpg?fallback=true",
            AioArt.resolveCustomArtUrl(AioArt.RPDB_DEFAULT_PATTERN, AioIds(tmdbId = 5), "series", settings, AioArt.PatternExtra()),
        )
        // A missing required placeholder gives no URL; optional ones and alternatives resolve.
        assertEquals(null, AioArt.resolvePattern("https://x/{mal_id}.jpg", withImdb, "movie", settings, AioArt.PatternExtra()))
        assertEquals("https://x/.jpg", AioArt.resolvePattern("https://x/{mal_id?}.jpg", withImdb, "movie", settings, AioArt.PatternExtra()))
        assertEquals("https://x/5.jpg", AioArt.resolvePattern("https://x/{mal_id|tmdb_id}.jpg", withImdb, "movie", settings, AioArt.PatternExtra()))
        // t0- RPDB keys drop the lang parameter.
        assertEquals(
            "https://api.ratingposterdb.com/t0-key/imdb/poster-default/tt1.jpg",
            AioArt.resolvePattern("https://api.ratingposterdb.com/{rpdb_key}/imdb/poster-default/{imdb_id}.jpg?lang=en", withImdb, "movie", settings, AioArt.PatternExtra()),
        )
    }

    @Test
    fun `release info and descriptions match AIOMetadata`() {
        assertEquals("2021-", AioMetaEngine.buildReleaseInfo("2021-03-01", "2023-01-01", ongoing = true))
        assertEquals("2021", AioMetaEngine.buildReleaseInfo("2021-03-01", "2021-09-01", ongoing = false))
        assertEquals("2021-2023", AioMetaEngine.buildReleaseInfo("2021-03-01", "2023-01-01", ongoing = false))
        val settings = AioMetadataSettings(displayAgeRating = true, showMetaProviderAttribution = true)
        assertEquals("[PG-13] Plot\n\n[Meta provided by TMDB]", AioMetaEngine.describe(settings, "Plot", "TMDB", "PG-13"))
        assertEquals("R", AioMetaEngine.malRatingToCertification("R - 17+ (violence & profanity)"))
        assertEquals("NC-17", AioMetaEngine.malRatingToCertification("Rx - Hentai"))
    }

    @Test
    fun `digital release filter`() {
        val old = kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("movie"))
            put("released", kotlinx.serialization.json.JsonPrimitive("2001-01-01T00:00:00.000Z"))
        }
        val future = kotlinx.serialization.json.buildJsonObject {
            put("type", kotlinx.serialization.json.JsonPrimitive("movie"))
            put("released", kotlinx.serialization.json.JsonPrimitive("2999-01-01T00:00:00.000Z"))
        }
        assertTrue(AioCatalogEngine.isReleasedDigitally(old))
        assertFalse(AioCatalogEngine.isReleasedDigitally(future))
    }

    @Test
    fun `media server titles get the id AIOMetadata looks them up by`() {
        val ids = com.nuvio.tv.core.tracking.TrackingExternalIds(imdb = "tt0903747", tmdb = 1396, tvdb = "81189")
        assertEquals("tt0903747", ids.metadataLookupId())
        assertEquals("tmdb:1396", ids.copy(imdb = null).metadataLookupId())
        assertEquals("tvdb:81189", ids.copy(imdb = null, tmdb = null).metadataLookupId())
        assertEquals(null, com.nuvio.tv.core.tracking.TrackingExternalIds().metadataLookupId())
        // Not an IMDb id: skipped for the next one.
        assertEquals("tmdb:1396", ids.copy(imdb = "12345").metadataLookupId())
    }

    private fun Addon.coversMeta(type: String, id: String): Boolean {
        val meta = resources.firstOrNull { it.name == "meta" } ?: return false
        if (type !in meta.types.ifEmpty { rawTypes }) return false
        val prefixes = meta.idPrefixes?.takeIf { it.isNotEmpty() } ?: idPrefixes
        return prefixes.isEmpty() || prefixes.any { id.startsWith(it) }
    }
}
