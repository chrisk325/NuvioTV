package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscoverPageMergeTest {

    @Test
    fun `adds only new titles, in order, and splits at the limit`() {
        val page = mergeDiscoverPage(
            existing = titles("a", "b"),
            incoming = titles("b", "c", "c", "d"),
            visibleLimit = 3,
            hideUnreleased = false
        )

        assertEquals(listOf("a", "b", "c"), page.visible.map { it.id })
        assertEquals(listOf("d"), page.pending.map { it.id })
        assertTrue(page.hasNewTitles)
    }

    @Test
    fun `a page that repeats known titles has nothing new`() {
        val page = mergeDiscoverPage(titles("a", "b"), titles("b", "a"), visibleLimit = 100, hideUnreleased = false)

        assertEquals(listOf("a", "b"), page.visible.map { it.id })
        assertTrue(page.pending.isEmpty())
        assertFalse(page.hasNewTitles)
    }

    private fun titles(vararg ids: String) = ids.map { id ->
        MetaPreview(
            id = id,
            type = ContentType.MOVIE,
            name = id,
            poster = null,
            posterShape = PosterShape.POSTER,
            background = null,
            logo = null,
            description = null,
            releaseInfo = null,
            imdbRating = null,
            genres = emptyList()
        )
    }
}
