package com.nuvio.shared

import com.nuvio.shared.tracking.parseTraktComments
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class TraktCommentsTest {
    private val comments = parseTraktComments(
        """[
          {"id":1,"comment":"Great  film","spoiler":false,"review":true,"likes":4,"created_at":"2024-01-02T03:04:05.000Z",
           "user_stats":{"rating":9},"user":{"username":"sam","name":""}},
          {"id":2,"comment":"He [spoiler]dies\nat the end[/spoiler].","spoiler":false,"user":{"username":"a","name":"Alex"},"user_stats":{"rating":null}},
          {"id":3,"comment":"  ","user":{"username":"b"}},
          {"id":4,"comment":"All of it","spoiler":true}
        ]"""
    )

    @Test
    fun emptyCommentsAreLeftOut() = assertEquals(listOf(1L, 2L, 4L), comments.map { it.id })

    @Test
    fun readsAuthorScoreAndLikes() {
        val first = comments[0]
        assertEquals("sam", first.author)
        assertEquals("Great film", first.text)
        assertEquals(9, first.rating)
        assertEquals(4, first.likes)
        assertTrue(first.isReview)
        assertFalse(first.isSpoiler)
    }

    @Test
    fun aSpoilerPassageHidesTheComment() {
        assertTrue(comments[1].isSpoiler)
        assertEquals("He dies\nat the end.", comments[1].text)
        assertEquals(0, comments[1].rating)
        assertTrue(comments[2].isSpoiler)
        assertEquals("Trakt user", comments[2].author)
    }
}
