package com.nuvio.shared

import com.nuvio.shared.model.ContentType
import com.nuvio.shared.model.MetaPreview
import com.nuvio.shared.model.PosterShape
import com.nuvio.shared.search.TitleSearch
import com.nuvio.shared.settings.AppSettings
import com.nuvio.shared.storage.InMemoryStore
import com.nuvio.shared.data.StremioClient
import com.nuvio.shared.repository.AddonRepository
import com.nuvio.shared.repository.CatalogRepository
import com.nuvio.shared.repository.SearchRepository
import com.nuvio.shared.tmdb.TmdbService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TitleSearchTest {
    private fun title(id: String, name: String, type: String = "movie") = MetaPreview(
        id = id, type = ContentType.fromString(type), name = name, poster = null, posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = null, imdbRating = null, genres = emptyList()
    )

    @Test
    fun closestNamesFirstAndEachTitleOnce() {
        val rows = listOf(
            listOf(title("1", "Bigfoot"), title("2", "The Big Short"), title("3", "Ambiguous")),
            listOf(title("2", "The Big Short"), title("4", "Big"), title("1", "Big Little Lies", "series"))
        )
        assertEquals(
            listOf("Big", "Bigfoot", "Big Little Lies", "The Big Short", "Ambiguous"),
            TitleSearch.hits(rows, "big ").map { it.name }
        )
        assertTrue(TitleSearch.isShow(rows[1][2]))
    }

    @Test
    fun suggestionsMixCatalogsAndForgiveTyposOnlyFromTmdb() {
        assertEquals(
            listOf("Dune", "Dune: Part Two", "Dune Drifter", "The Dunes"),
            TitleSearch.suggestions(listOf(listOf("Dune: Part Two", "The Dunes"), listOf("Dune Drifter", "Arrival")), listOf("dune: part two", "Dune"), "dune")
        )
        assertEquals(listOf("The Wolf of Wall Street"), TitleSearch.suggestions(listOf(listOf("The Wolf of Wall Street", "Wolf")), emptyList(), "wolf wall"))
        assertEquals(listOf("Avengers: Endgame"), TitleSearch.suggestions(listOf(listOf("Avenfer")), listOf("Avengers: Endgame"), "avenfers"))
        assertEquals(emptyList(), TitleSearch.suggestions(emptyList(), emptyList(), "zz"))
    }

    @Test
    fun tmdbIsAskedLooselyWhenNothingMatches() = runTest {
        val asked = mutableListOf<String>()
        val tmdb = TmdbService(HttpClient(MockEngine { request ->
            val query = request.url.parameters["query"].orEmpty()
            asked += query
            respond(if (query == "avenfers") """{"results":[]}""" else
                """{"results":[{"media_type":"person","name":"Aven"},{"title":"Avengers: Endgame","popularity":90.5},{"title":"Avenue 5","popularity":5}]}""")
        }), "key")
        assertEquals(listOf("Avengers: Endgame"), tmdb.titleSuggestions("avenfers", "en-US"))
        assertTrue(asked.size > 1)
    }

    @Test
    fun recentSearchesReplaceTheirBeginnings() {
        val settings = AppSettings(InMemoryStore())
        listOf("fr", "Fri", "dune", "frieren").forEach(settings::rememberSearch)
        assertEquals(listOf("frieren", "dune"), settings.recentSearches)
        settings.forgetSearch("DUNE")
        assertEquals(listOf("frieren"), settings.recentSearches)
        repeat(12) { settings.rememberSearch("${'a' + it}") }
        assertEquals(8, settings.recentSearches.size)
        settings.forgetAllSearches()
        assertEquals(emptyList(), settings.recentSearches)
    }

    @Test
    fun searchFlowEndsEvenWhenAddonsFail() = runTest {
        val client = StremioClient(Fixtures.mockClient(mapOf("${Fixtures.CINEMETA}/manifest.json" to Fixtures.cinemetaManifest)))
        val addons = AddonRepository(client, InMemoryStore()).also { it.refreshAll() }.currentAddons
        val updates = SearchRepository(CatalogRepository(client)).searchFlow(addons, "dune").toList()
        assertEquals(listOf(true), updates.map { it.isDone })
        assertTrue(updates.single().rows.isEmpty())
    }
}
