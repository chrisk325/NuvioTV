package com.nuvio.shared

import com.nuvio.shared.home.CinemaExtraRow
import com.nuvio.shared.home.CinemaHome
import com.nuvio.shared.home.CinemaRowKind.DATED
import com.nuvio.shared.home.CinemaRowKind.FEATURE
import com.nuvio.shared.home.CinemaRowKind.GROWING
import com.nuvio.shared.home.CinemaRowKind.NUMBERED
import com.nuvio.shared.model.ContentType
import com.nuvio.shared.model.MetaPreview
import com.nuvio.shared.model.PosterShape
import com.nuvio.shared.settings.AppSettings
import com.nuvio.shared.storage.InMemoryStore
import kotlin.test.Test
import kotlin.test.assertEquals

/** What the Cinema home makes of the catalogues. */
class CinemaHomeTest {
    private fun title(id: String, vararg genres: String, trailer: Boolean = false) = MetaPreview(
        id = id, type = ContentType.fromString("movie"), name = id, poster = "https://img/$id.jpg",
        posterShape = PosterShape.POSTER, background = null, logo = null, description = null, releaseInfo = null,
        imdbRating = null, genres = genres.toList(), trailerYtIds = if (trailer) listOf("yt") else emptyList()
    )

    @Test
    fun cinemaIsTheDefaultLayoutAndAChoiceIsKept() {
        val settings = AppSettings(InMemoryStore())
        assertEquals(AppSettings.LAYOUT_CINEMA, settings.homeLayout)
        settings.homeLayout = AppSettings.LAYOUT_MODERN
        assertEquals(AppSettings.LAYOUT_MODERN, settings.homeLayout)
    }

    @Test
    fun twoRankingsThenTheMix() {
        assertEquals(
            listOf(NUMBERED, NUMBERED, GROWING, GROWING, FEATURE, GROWING, GROWING, DATED, NUMBERED, GROWING),
            CinemaHome.kinds(List(10) { true })
        )
        // Nothing is numbered unless its catalogue is a ranking.
        assertEquals(
            listOf(GROWING, GROWING, FEATURE, GROWING, GROWING, DATED, GROWING, GROWING),
            CinemaHome.kinds(List(8) { false })
        )
    }

    @Test
    fun everyExtraRowAppearsOnceHoweverFewCatalogues() {
        for (count in listOf(1, 3, 6, 9, 30)) {
            val all = (0 until count).flatMap { CinemaHome.extrasAfter(it, count) }
            assertEquals(CinemaExtraRow.entries.toList(), all, "with $count catalogues")
        }
    }

    @Test
    fun topicsComeFromLoadedTitles() {
        val rows = listOf(
            listOf(title("a", "Thriller", trailer = true), title("b", "Crime"), title("c", "Crime", "Drama")),
            listOf(title("a", "Thriller"), title("d", "Crime", "Drama"))
        )
        val topics = CinemaHome.topics(rows)
        assertEquals(listOf("a"), topics.trailers.map { it.id })
        assertEquals(listOf("Edge of Your Seat"), topics.moods.map { it.title })
        assertEquals("Thriller", topics.moods.single().genre)
        assertEquals(4, topics.moods.single().posters.size)
        assertEquals(listOf("Crime"), topics.genres.map { it.genre })
        assertEquals(4, CinemaHome.bannerPosters(rows).size)
    }
}
