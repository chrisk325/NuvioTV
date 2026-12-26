package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.domain.model.MetaTrailer
import org.junit.Assert.assertEquals
import org.junit.Test

class TrailerCategoriesTest {
    private fun youTube(id: String, type: String?) = MetaTrailer(type = type, ytId = id)

    private fun categories(vararg trailers: MetaTrailer, directFirst: Boolean = false) =
        trailerCategories(trailers.toList(), "Tráiler", directFirst)
            .map { category -> category.name to category.trailers.map { it.playbackKey } }

    @Test
    fun `trailers lead and the other types follow by name`() {
        assertEquals(
            listOf("Tráiler" to listOf("b", "e"), "Clip" to listOf("d"), "Featurette" to listOf("c"), "Teaser" to listOf("a")),
            categories(
                youTube("a", "Teaser"), youTube("b", "Trailer"), youTube("c", "Featurette"),
                youTube("d", "Clip"), youTube("e", "Trailer")
            )
        )
    }

    @Test
    fun `missing types count as trailers and case does not split a type`() {
        assertEquals(
            listOf("Tráiler" to listOf("a", "b", "c"), "Teaser" to listOf("d", "e")),
            categories(
                youTube("a", null), youTube("b", " "), youTube("c", "trailer"),
                youTube("d", "Teaser"), youTube("e", "teaser")
            )
        )
    }

    @Test
    fun `what cannot be played is not counted`() {
        assertEquals(listOf("Tráiler" to listOf("a")), categories(youTube("a", "Trailer"), MetaTrailer(type = "Clip")))
    }

    @Test
    fun `direct videos can lead their type`() {
        val direct = MetaTrailer(type = "Trailer", url = "https://example.com/a.mp4")
        assertEquals(
            listOf("Tráiler" to listOf("https://example.com/a.mp4", "a")),
            categories(youTube("a", "Trailer"), direct, directFirst = true)
        )
    }
}
