package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.domain.model.LibraryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class HomeLibraryPremieresTest {

    private val now = Instant.parse("2026-12-02T12:00:00Z").toEpochMilli()

    @Test
    fun `premieres show from a week before until the window ends`() {
        val cards = cards(
            series("tt-soon", "2026-12-06"),
            series("tt-far", "2026-12-20"),
            series("tt-aired", "2026-11-20"),
            series("tt-old", "2026-09-01"),
            series("tt-no-premiere", "2026-11-30", episode = 2)
        )

        assertEquals(listOf("tt-soon", "tt-aired"), cards.map { it.info.contentId })
        val soon = cards.first()
        assertTrue(soon.info.isPremiere)
        assertFalse(soon.info.hasAired)
        assertEquals("label", soon.info.airDateLabel)
        assertEquals(1, soon.info.seedSeason)
        assertEquals(0, soon.info.seedEpisode)
        val aired = cards.last()
        assertTrue(aired.info.hasAired)
        assertTrue(aired.info.isReleaseAlert)
    }

    @Test
    fun `unaired premieres follow the unaired setting and dismissed premieres stay hidden`() {
        val hidden = libraryPremiereCards(
            series = listOf(series("tt-soon", "2026-12-06"), series("tt-aired", "2026-11-20")),
            nowMs = now,
            dismissedNextUpKeys = setOf(nextUpDismissKey("tt-aired", 1, 0)),
            showUnairedNextUp = false,
            formatAirDate = { "label" }
        )

        assertTrue(hidden.isEmpty())
    }

    @Test
    fun `premieres join the row only for series it does not show`() {
        val premiere = cards(series("tt-premiere", "2026-11-20")).single()
        val duplicate = cards(series("tt-shown", "2026-11-21")).single()
        val shown = nextUpCard("tt-shown", sortTimestamp = now - 1_000L)
        val state = HomeUiState(continueWatchingItems = listOf(shown))

        val result = applyLibraryPremieres(state, listOf(premiere, duplicate), ContinueWatchingSortMode.DEFAULT, false)

        assertEquals(listOf(shown, premiere), result.continueWatchingItems)
    }

    @Test
    fun `premieres stay out when Continue Watching is off`() {
        val premiere = cards(series("tt-premiere", "2026-11-20")).single()
        val state = HomeUiState(continueWatchingEnabled = false)

        assertEquals(state, applyLibraryPremieres(state, listOf(premiere), ContinueWatchingSortMode.DEFAULT, false))
    }

    @Test
    fun `the next change is the nearest lead start, release or window end`() {
        val lead = 7 * 24 * 3_600_000L
        val window = 60 * 24 * 3_600_000L
        val soon = Instant.parse("2026-12-06T00:00:00Z").toEpochMilli()
        val far = Instant.parse("2026-12-20T00:00:00Z").toEpochMilli()

        assertEquals(soon, nextLibraryPremiereChangeMs(listOf(series("tt-soon", "2026-12-06")), now))
        assertEquals(far - lead, nextLibraryPremiereChangeMs(listOf(series("tt-far", "2026-12-20")), now))
        val aired = Instant.parse("2026-11-20T00:00:00Z").toEpochMilli()
        assertEquals(aired + window, nextLibraryPremiereChangeMs(listOf(series("tt-aired", "2026-11-20")), now))
        assertEquals(null, nextLibraryPremiereChangeMs(listOf(series("tt-old", "2026-09-01")), now))
    }

    @Test
    fun `the overlay merges again only when the row or the premieres change`() {
        val overlay = LibraryPremiereOverlay()
        val premieres = cards(series("tt-premiere", "2026-11-20"))
        val shown = listOf<ContinueWatchingItem>(nextUpCard("tt-shown", sortTimestamp = now - 1_000L))
        val state = HomeUiState(continueWatchingItems = shown)

        val first = overlay.apply(state, premieres, ContinueWatchingSortMode.DEFAULT, false)
        val catalogsChanged = overlay.apply(state.copy(isLoading = !state.isLoading), premieres, ContinueWatchingSortMode.DEFAULT, false)
        val rowChanged = overlay.apply(state.copy(continueWatchingItems = emptyList()), premieres, ContinueWatchingSortMode.DEFAULT, false)

        assertTrue(first.continueWatchingItems === catalogsChanged.continueWatchingItems)
        assertEquals(premieres, rowChanged.continueWatchingItems)
    }

    @Test
    fun `only never watched recent series from the library are candidates`() {
        val candidates = libraryPremiereCandidates(
            library = listOf(
                libraryEntry("tt-new"),
                libraryEntry("tt-announced", releaseInfo = "2027"),
                libraryEntry("tt-last-year", releaseInfo = "2025-"),
                libraryEntry("tt-old", releaseInfo = "2019-2023"),
                libraryEntry("tt-in-progress"),
                libraryEntry("tt-watched-sibling"),
                libraryEntry("tt-dropped"),
                libraryEntry("tt-simkl-dropped", listKeys = setOf("simkl:status:dropped")),
                libraryEntry("tt-movie", type = "movie"),
                libraryEntry("srv1:connection:item")
            ),
            progressContentIds = setOf("tt-in-progress"),
            watchedEpisodes = mapOf("tmdb:7" to setOf(1 to 1)),
            siblings = mapOf("tt-watched-sibling" to setOf("tmdb:7")),
            isDropped = { it == "tt-dropped" },
            currentYear = 2026
        )

        assertEquals(listOf("tt-new", "tt-announced", "tt-last-year"), candidates.map { it.id })
    }

    @Test
    fun `the newest library additions win when there are more candidates than the limit`() {
        val candidates = libraryPremiereCandidates(
            library = listOf(
                libraryEntry("tt-first", listedAt = 10),
                libraryEntry("tt-third", listedAt = 30),
                libraryEntry("tt-second", listedAt = 20)
            ),
            progressContentIds = emptySet(),
            watchedEpisodes = emptyMap(),
            siblings = emptyMap(),
            isDropped = { false },
            currentYear = 2026,
            limit = 2
        )

        assertEquals(listOf("tt-third", "tt-second"), candidates.map { it.id })
    }

    @Test
    fun `release start year is read from the first year in the release info`() {
        assertEquals(2019, releaseStartYear("2019-2023"))
        assertEquals(2026, releaseStartYear("2026"))
        assertNull(releaseStartYear(null))
        assertNull(releaseStartYear("TBA"))
    }

    @Test
    fun `a series is checked again until its premiere is older than the window`() {
        assertTrue(needsPremiereCheck(null, now))
        assertTrue(needsPremiereCheck(series("tt-show", "2026-12-09", episode = 2), now))
        assertTrue(needsPremiereCheck(series("tt-show", "2026-12-09"), now))
        assertTrue(needsPremiereCheck(series("tt-show", "2026-11-01"), now))
        assertFalse(needsPremiereCheck(series("tt-show", "2026-09-01"), now))
    }

    private fun libraryEntry(
        id: String,
        type: String = "series",
        releaseInfo: String? = null,
        listedAt: Long = 0L,
        listKeys: Set<String> = emptySet()
    ) = LibraryEntry(
        id = id,
        type = type,
        name = id,
        poster = null,
        background = null,
        logo = null,
        description = null,
        releaseInfo = releaseInfo,
        imdbRating = null,
        genres = emptyList(),
        addonBaseUrl = null,
        listKeys = listKeys,
        listedAt = listedAt
    )

    private fun cards(vararg series: LibraryPremiereSeries) = libraryPremiereCards(
        series = series.toList(),
        nowMs = now,
        dismissedNextUpKeys = emptySet(),
        showUnairedNextUp = true,
        formatAirDate = { "label" }
    )

    private fun series(id: String, released: String, episode: Int = 1) = LibraryPremiereSeries(
        contentId = id,
        contentType = "series",
        name = id,
        poster = null,
        background = null,
        logo = null,
        premiere = if (episode == 1) LibraryPremiereEpisode(videoId = "$id:1:1", title = null, thumbnail = null, released = released) else null,
        checkedAtMs = now
    )

    private fun nextUpCard(id: String, sortTimestamp: Long) = ContinueWatchingItem.NextUp(
        NextUpInfo(
            contentId = id,
            contentType = "series",
            name = id,
            poster = null,
            backdrop = null,
            logo = null,
            videoId = "$id:1:3",
            season = 1,
            episode = 3,
            episodeTitle = null,
            thumbnail = null,
            lastWatched = sortTimestamp,
            sortTimestamp = sortTimestamp
        )
    )
}
