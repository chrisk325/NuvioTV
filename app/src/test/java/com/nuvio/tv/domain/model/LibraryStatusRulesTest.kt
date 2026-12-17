package com.nuvio.tv.domain.model

import com.nuvio.tv.core.tracking.TrackingListStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryStatusRulesTest {
    @Test
    fun movieWatchedToTheEndIsCompleted() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("tt1", "movie")),
            progress = listOf(progress("tt1", "movie", percent = 100f, at = 50L)),
            watched = emptyList(),
            fullyWatchedSeriesIds = emptySet()
        )

        assertEquals(listOf(LibraryStatusChange("tt1", "movie", TrackingListStatus.COMPLETED, 50L)), changes)
    }

    @Test
    fun movieStartedAgainAfterFinishingIsLeftAlone() {
        val changes = LibraryStatusRules.changes(
            items = listOf(item("tt1", "movie")),
            progress = listOf(
                progress("tt1", "movie", percent = 100f, at = 50L),
                progress("tt1", "movie", percent = 30f, at = 60L)
            ),
            watched = emptyList(),
            fullyWatchedSeriesIds = emptySet()
        )

        assertTrue(changes.isEmpty())
    }

    @Test
    fun showWithAnEpisodeWatchedIsWatchingAndFullyWatchedIsCompleted() {
        val watched = listOf(WatchedItem("tt2", "series", "Show", season = 1, episode = 1, watchedAt = 70L))

        val watching = LibraryStatusRules.changes(listOf(item("tt2", "series")), emptyList(), watched, emptySet())
        val completed = LibraryStatusRules.changes(listOf(item("tt2", "series")), emptyList(), watched, setOf("tt2"))

        assertEquals(TrackingListStatus.WATCHING, watching.single().status)
        assertEquals(TrackingListStatus.COMPLETED, completed.single().status)
    }

    @Test
    fun statusPickedAfterTheLastWatchIsKept() {
        val dropped = item("tt2", "series").copy(status = "dropped", statusUpdatedAt = 100L)
        val watched = listOf(WatchedItem("tt2", "series", "Show", season = 1, episode = 1, watchedAt = 70L))

        assertTrue(LibraryStatusRules.changes(listOf(dropped), emptyList(), watched, emptySet()).isEmpty())
    }

    @Test
    fun unwatchedTitleStartsAsPlanToWatch() {
        assertEquals(
            TrackingListStatus.PLAN_TO_WATCH,
            LibraryStatusRules.initialStatus(item("tt3", "movie"), emptyList(), emptyList(), emptySet())
        )
    }

    private fun item(id: String, type: String) = SavedLibraryItem(
        id = id,
        type = type,
        name = id,
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        addonBaseUrl = null,
        addedAt = 1L
    )

    private fun progress(id: String, type: String, percent: Float, at: Long) = WatchProgress(
        contentId = id,
        contentType = type,
        name = id,
        poster = null,
        backdrop = null,
        logo = null,
        videoId = id,
        season = null,
        episode = null,
        episodeTitle = null,
        position = 1L,
        duration = 100L,
        lastWatched = at,
        progressPercent = percent
    )
}
