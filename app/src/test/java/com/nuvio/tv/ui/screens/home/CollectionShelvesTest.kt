package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.screens.home.cinema.collectionPictures
import com.nuvio.tv.ui.screens.home.cinema.collectionShelves
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CollectionShelvesTest {
    private val item = MetaPreview(
        id = "1", type = ContentType.MOVIE, name = "One",
        poster = PLACEHOLDER_IMAGE_URL, posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = null,
        imdbRating = null, genres = emptyList()
    )

    @Test
    fun alternativesSkipPlaceholdersAndDuplicates() {
        val items = listOf(item, item.copy(poster = " ", background = "wide"),
            item.copy(poster = "poster", rawPosterUrl = "original", landscapePoster = "wide"))
        assertEquals(listOf("poster", "original", "wide"), collectionPictures(items))
        assertEquals(listOf("wide", "poster", "original"), collectionPictures(items, wide = true))
        assertTrue(collectionPictures(listOf(item)).isEmpty())
    }

    @Test
    fun onlyTheLastShelfShowsPageLoading() {
        for (count in listOf(1, 10, 11, 30, 31, 53)) {
            val row = CatalogRow("id", "addon", "url", "catalog", "Movies", ContentType.MOVIE,
                items = List(count) { item.copy(id = it.toString()) }, isLoading = true)
            val shelves = collectionShelves(row)
            assertEquals(listOf(shelves.last()), shelves.filter { it.isLoading })
            assertEquals(row.items, shelves.flatMap { it.items })
        }
    }

    @Test
    fun everyTitleSurvivesTheNumberedShelfAndPagination() {
        val row = CatalogRow("id", "addon", "url", "catalog", "Collection", ContentType.MOVIE,
            items = List(53) { item.copy(id = it.toString()) })
        val rows = collectionShelves(row)
        assertEquals(listOf(10, 20, 20, 3), rows.map { it.items.size })
        assertEquals(row.items, rows.flatMap { it.items })
        assertTrue(rows.all { it.catalogId == row.catalogId && it.addonId == row.addonId })
        assertTrue(collectionShelves(row.copy(items = emptyList())).isEmpty())
    }
}
