package com.nuvio.shared.usenet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class UsenetFiltersTest {
    private val indexer = UsenetIndexer(id = "i1", name = "geek", apiUrl = "https://api.example.org/", apiKey = "KEY123456", apiPath = "/api")

    @Test
    fun explicitEpisodeNumbering() {
        val request = UsenetSearchRequest(title = "The Show", season = 1, episode = 4, series = true)
        assertTrue(NewznabProtocol.matches(UsenetRelease("The.Show.Season.1.Episode.4.1080p", "u1"), request, idSearch = false))
        assertTrue(NewznabProtocol.matches(UsenetRelease("The.Show.S01.Ep04.720p", "u2"), request, idSearch = false))
        assertFalse(NewznabProtocol.matches(UsenetRelease("The.Show.S01.Ep05.720p", "u3"), request, idSearch = false))
        assertTrue(NewznabProtocol.matches(UsenetRelease("The.Show.S01E03-E05.1080p", "u4"), request, idSearch = false))
    }

    @Test
    fun genericSearchQueriesTheEpisodeByName() {
        val caps = NewznabCapabilities(tvParams = setOf("q", "season", "ep"), searchAvailable = true)
        val url = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(title = "The Show", season = 2, episode = 3, series = true), caps)!!
        assertEquals("search", url.parameters["t"])
        assertEquals("The Show S02E03", url.parameters["q"])
        assertEquals(null, url.parameters["ep"])
        assertEquals("1", url.parameters["extended"])
    }

    @Test
    fun conflictingIdsAndAmbiguousTitles() {
        val movie = UsenetSearchRequest(title = "Scream", year = 2022, imdbId = "tt11245972")
        val releases = listOf(
            UsenetRelease("Scream.2022.1080p.WEB-DL", "a", imdbId = 11245972),
            UsenetRelease("Scream.2022.1080p.BluRay", "b", imdbId = 117571),
            UsenetRelease("Scream.VI.2023.1080p", "c"),
        )
        assertEquals(listOf("a", "c"), NewznabProtocol.filterQueryResults(movie, releases, rejectConflictingIds = true, strictTitleMatching = false).map { it.nzbUrl })
        assertEquals(listOf("a"), NewznabProtocol.filterQueryResults(movie, releases, rejectConflictingIds = true, strictTitleMatching = true).map { it.nzbUrl })
    }

    @Test
    fun languagesFromIndexerAndName() {
        assertEquals(setOf("nl", "en"), NewznabLanguages.parse(listOf("Dutch, English")))
        assertEquals(setOf("pt-br"), NewznabLanguages.parse(listOf("Portuguese (BR)")))
        val dual = UsenetRelease("Movie.2024.1080p.DUAL.AAC-GRP", "u")
        assertTrue("dual" in dual.audioTags)
        assertEquals(setOf("unknown"), UsenetRelease("Movie.2024.1080p-GRP", "u2").subtitleTags)
    }

    @Test
    fun excludingOneLanguageKeepsReleasesWithAnother() {
        val rules = UsenetFilterRules(excluded = listOf("en"))
        assertTrue(rules.allows(setOf("nl", "en"), language = true, originalLanguage = null))
        assertFalse(rules.allows(setOf("en"), language = true, originalLanguage = null))
    }

    @Test
    fun preferredLanguageWinsOverResolutionWhenFirst() {
        val config = UsenetSourceConfiguration(sortPriority = listOf(UsenetCriterion.AUDIO_LANGUAGE))
            .withRules(UsenetCriterion.AUDIO_LANGUAGE, UsenetFilterRules(preferred = listOf("nl")))
        val english = UsenetRelease("Movie.2024.2160p.WEB-DL-GRP", "en", audioLanguages = setOf("en"))
        val dutch = UsenetRelease("Movie.2024.720p.WEB-DL-GRP", "nl", audioLanguages = setOf("nl"))
        assertEquals(listOf("nl", "en"), NewznabProtocol.arrange(listOf(english, dutch), config).map { it.nzbUrl })
    }

    @Test
    fun filterTagsReadEveryTrack() {
        val tags = UsenetRelease("Movie.2024.2160p.WEB-DL.DTS-HD.MA.7.1.Atmos.HDR10+.HEVC-GRP", "u").filterTags
        assertTrue("DTS-HD MA" in tags.getValue(UsenetCriterion.AUDIO))
        assertTrue("Atmos" in tags.getValue(UsenetCriterion.AUDIO))
        assertTrue("7.1" in tags.getValue(UsenetCriterion.CHANNEL))
        assertTrue("HDR10+" in tags.getValue(UsenetCriterion.VISUAL))
        assertTrue("HDR Only" in tags.getValue(UsenetCriterion.VISUAL))
    }

    @Test
    fun resultLabels() {
        val hydra = UsenetIndexerMetadata(name = "altHUB", aggregator = "NZBHydra2", host = "hydra.example.com")
        assertEquals("altHUB", formatUsenetAddonName(DEFAULT_USENET_ADDON_NAME_FORMAT, "Hydra", hydra))
        assertEquals("usenet altHUB", formatUsenetAddonName("usenet {indexer.name}", "Hydra", hydra))
        assertEquals("Hydra", formatUsenetAddonName("{indexer}", "Hydra", hydra))
        assertEquals("Hydra", formatUsenetAddonName("{indexer.tagline}", "Hydra", UsenetIndexerMetadata()))
    }

    @Test
    fun hydraResultsNameTheirIndexer() {
        val xml = """<rss xmlns:newznab="x"><channel><title>NZBHydra2</title>
            <item><title>Movie.2024.1080p.WEB-DL-GRP</title><link>https://hydra.example.com/getnzb/1</link>
            <newznab:attr name="hydraIndexerName" value="altHUB"/><newznab:attr name="language" value="English"/>
            <newznab:attr name="imdb" value="0111161"/></item></channel></rss>"""
        val release = NewznabProtocol.releases(xml, indexer).releases.single()
        assertEquals("altHUB", release.indexerMetadata.name)
        assertEquals("NZBHydra2", release.indexerMetadata.aggregator)
        assertEquals(setOf("en"), release.audioLanguages)
        assertEquals(111161L, release.imdbId)
    }
}
