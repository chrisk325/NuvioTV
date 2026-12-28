package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class AioCatalogPagesTest {
    private fun tmdbPage(page: Int): List<JsonObject> =
        List(AioCatalogEngine.TMDB_PAGE_SIZE) { index -> buildJsonObject { put("id", (page - 1) * AioCatalogEngine.TMDB_PAGE_SIZE + index) } }

    private fun List<JsonObject>.ids(): List<Int?> = map { it.int("id") }

    @Test
    fun `a catalog page is two provider pages in order`() = runTest {
        assertEquals((0 until 40).toList(), AioCatalogEngine.tmdbPages(skip = 0) { tmdbPage(it) }.ids())
        assertEquals((40 until 80).toList(), AioCatalogEngine.tmdbPages(skip = 40) { tmdbPage(it) }.ids())
    }

    @Test
    fun `a page shortened by filters skips no titles of the next one`() = runTest {
        // 38 of the first 40 titles were left, so the row asks from 38 on.
        assertEquals((20 until 60).toList(), AioCatalogEngine.tmdbPages(skip = 38) { tmdbPage(it) }.ids())
    }

    @Test
    fun `only the first provider page has to succeed`() = runTest {
        val titles = AioCatalogEngine.tmdbPages(skip = 0) { page -> if (page == 2) error("down") else tmdbPage(page) }
        assertEquals((0 until 20).toList(), titles.ids())
        assertFailsWith<IllegalStateException> {
            AioCatalogEngine.tmdbPages(skip = 0) { page -> if (page == 1) error("down") else tmdbPage(page) }
        }
    }

    @Test
    fun `nothing is asked past the last page TMDB serves`() = runTest {
        val asked = mutableListOf<Int>()
        AioCatalogEngine.tmdbPages(skip = 9_980) { page -> tmdbPage(page).also { asked += page } }
        AioCatalogEngine.tmdbPages(skip = 10_000) { page -> tmdbPage(page).also { asked += page } }
        assertEquals(listOf(500), asked)
    }
}
