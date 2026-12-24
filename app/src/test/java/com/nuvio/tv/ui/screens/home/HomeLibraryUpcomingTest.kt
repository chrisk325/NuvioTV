package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.domain.model.LibraryEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.Instant

class HomeLibraryUpcomingTest {

    private val now = Instant.parse("2026-12-02T12:00:00Z").toEpochMilli()

    @Test
    fun `any unreleased library title gets a card however far away it is`() {
        val cards = cards(
            title("tt-show", "series", LibraryUpcomingRelease("tt-show:4:1", "2027-06-01", season = 4, episode = 1)),
            title("tt-movie", "movie", LibraryUpcomingRelease("tt-movie", "2027-03-01")),
            title("tt-nothing", "series"),
            title("tt-aired", "series", LibraryUpcomingRelease("tt-aired:1:1", "2026-11-01", season = 1, episode = 1))
        )

        assertEquals(listOf("tt-show", "tt-movie"), cards.map { it.info.contentId })
        assertEquals(4, cards.first().info.seasonOrNull)
        assertNull(cards.last().info.seasonOrNull)
    }

    @Test
    fun `library cards join only the upcoming row, soonest first, without repeating a title`() {
        val near = cards(title("tt-near", "movie", LibraryUpcomingRelease("tt-near", "2026-12-10"))).single()
        val far = cards(title("tt-far", "movie", LibraryUpcomingRelease("tt-far", "2027-12-10"))).single()
        val state = HomeUiState(upcomingItems = listOf(far))

        val result = applyLibraryUpcoming(state, listOf(far, near), ContinueWatchingSortMode.SPLIT_UPCOMING)

        assertEquals(listOf("tt-near", "tt-far"), result.upcomingItems.map { it.contentId() })
        assertEquals(state, applyLibraryUpcoming(state, listOf(near), ContinueWatchingSortMode.DEFAULT))
    }

    @Test
    fun `dropped titles and old or watched movies are not candidates`() {
        val candidates = libraryUpcomingCandidates(
            library = listOf(
                entry("tt-show", "series", "2010-"),
                entry("tt-movie", "movie", "2027"),
                entry("tt-old", "movie", "1999"),
                entry("tt-watched", "movie", "2026"),
                entry("tt-dropped", "series", null)
            ),
            watchedMovieIds = setOf("tt-watched"),
            isDropped = { it == "tt-dropped" },
            currentYear = 2026
        )

        assertEquals(listOf("tt-show", "tt-movie"), candidates.map { it.id })
    }

    private fun cards(vararg titles: LibraryUpcomingTitle) =
        libraryUpcomingCards(titles.toList(), now, emptySet()) { "label" }

    private fun title(id: String, type: String, vararg releases: LibraryUpcomingRelease) =
        LibraryUpcomingTitle(id, type, id, releases = releases.toList(), checkedAtMs = now)

    private fun entry(id: String, type: String, releaseInfo: String?) = LibraryEntry(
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
        addonBaseUrl = null
    )
}
