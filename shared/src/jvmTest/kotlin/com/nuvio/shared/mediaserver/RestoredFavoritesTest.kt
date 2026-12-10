package com.nuvio.shared.mediaserver

import kotlin.test.Test
import kotlin.test.assertEquals

class RestoredFavoritesTest {
    private fun order(listed: List<String>, previous: List<String>, restored: Set<String>) =
        keepRestoredInPlace(listed.map { it to it }, previous, restored).map { it.first }

    @Test fun `a re-added title goes back after the one before it`() {
        assertEquals(listOf("a", "b", "c", "d"), order(listOf("c", "a", "b", "d"), listOf("a", "b", "c", "d"), setOf("c")))
    }

    @Test fun `a title that was first stays below newer additions`() {
        assertEquals(listOf("new", "a", "b"), order(listOf("a", "new", "b"), listOf("a", "b"), setOf("a")))
    }

    @Test fun `titles the app did not re-add keep the server order`() {
        assertEquals(listOf("c", "a", "b"), order(listOf("c", "a", "b"), listOf("a", "b", "c"), emptySet()))
    }
}
