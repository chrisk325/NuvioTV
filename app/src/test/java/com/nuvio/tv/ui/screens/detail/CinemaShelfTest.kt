package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CinemaShelfTest {
    private fun title(id: String, source: String? = null) = MetaPreview(
        id = id, type = ContentType.MOVIE, name = id, poster = null, posterShape = PosterShape.POSTER,
        background = null, logo = null, description = null, releaseInfo = null, imdbRating = null,
        genres = emptyList(), sourceAddonBaseUrl = source
    )

    private fun row(vararg ids: String) = ids.map { title(it) }

    private fun CinemaNeighbours?.ids() =
        this?.let { listOf(it.beforePrevious?.id, it.previous?.id, it.next?.id, it.afterNext?.id) }

    @Test
    fun `titles beside the opened one, two each way`() {
        CinemaShelf.set(row("a", "b", "c", "d", "e"), null)
        assertEquals(listOf("a", "b", "d", "e"), CinemaShelf.around("mid", "c").ids())
    }

    @Test
    fun `the first and last titles have a card on one side only`() {
        CinemaShelf.set(row("a", "b", "c", "d"), null)
        assertEquals(listOf(null, null, "b", "c"), CinemaShelf.around("first", "a").ids())
        assertEquals(listOf("b", "c", null, null), CinemaShelf.around("last", "d").ids())
    }

    @Test
    fun `two titles have each other and one has no neighbours`() {
        CinemaShelf.set(row("a", "b"), null)
        assertEquals(listOf(null, null, "b", null), CinemaShelf.around("two", "a").ids())
        CinemaShelf.set(row("a"), null)
        assertNull(CinemaShelf.around("one", "a"))
    }

    @Test
    fun `repeats and placeholders are left out`() {
        CinemaShelf.set(row("a", "b", "a", "__placeholder_1", "c", "d"), null)
        assertEquals(listOf(null, "a", "c", "d"), CinemaShelf.around("repeats", "b").ids())
    }

    @Test
    fun `a page keeps its row when a page over it brings another`() {
        CinemaShelf.set(row("a", "b", "c"), null)
        CinemaShelf.around("under", "b")
        CinemaShelf.set(row("x", "y", "z"), null)
        assertEquals("a", CinemaShelf.around("under", "b")?.previous?.id)
        assertEquals("x", CinemaShelf.around("over", "y")?.previous?.id)
        assertNull(CinemaShelf.around("elsewhere", "b"))
    }

    @Test
    fun `a page follows its row as it loads`() {
        CinemaShelf.set(row("a", "b"), null)
        assertNull(CinemaShelf.around("grows", "b")?.next)
        val grown = CinemaShelf.grow("grows", "b", row("a", "b", "c", "d"))
        assertEquals(listOf(null, "a", "c", "d"), grown.ids())
        // It is the row the next page gets too, and one that lost the title changes nothing.
        CinemaShelf.turnTo("grows", title("c"))
        assertEquals(listOf("a", "b", "d", null), CinemaShelf.around("next", "c").ids())
        assertEquals(grown, CinemaShelf.grow("grows", "b", row("x", "y")))
    }

    @Test
    fun `more is asked for near the end of a row, once for each length`() = runBlocking {
        var asked = 0
        val live = flowOf(row("a", "b"), row("a", "b"), row("a", "b", "c"))
        CinemaShelf.set(row("a", "b"), null, CinemaFeed(live) { asked++ })
        CinemaShelf.around("asks", "a")
        var last: CinemaNeighbours? = null
        CinemaShelf.follow("asks", "a") { last = it }
        assertEquals(2, asked)
        assertEquals("c", last?.afterNext?.id)
    }

    @Test
    fun `a title's own add-on wins over the row's`() {
        val shelf = CinemaTitles(listOf(title("a", "https://own"), title("b", "")), "https://row")
        assertEquals("https://own", shelf.sourceOf(shelf.titles[0]))
        assertEquals("https://row", shelf.sourceOf(shelf.titles[1]))
    }
}
