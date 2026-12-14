package com.nuvio.tv.reshaped.livetv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveTvSportsMatchTest {

    private fun channel(name: String) = LiveTvChannel(id = name, name = name, streamUrl = "http://x/$name")

    private fun competitor(name: String, short: String, home: Boolean) =
        LiveTvSportsCompetitor(name = name, shortName = short, logoUrl = null, score = null, isHome = home, isWinner = false)

    private val event = LiveTvSportsEvent(
        id = "1",
        league = liveTvSportsLeagues.first(),
        name = "Arsenal at Chelsea",
        startMillis = 0L,
        state = LiveTvSportsState.Upcoming,
        statusDetail = "",
        competitors = listOf(competitor("Arsenal", "Arsenal", false), competitor("Chelsea", "Chelsea", true)),
        broadcasts = listOf("Sky Sports"),
    )

    @Test
    fun `noise words are dropped from channel names`() {
        assertEquals("sky sports main event", normalizeSportsName("SKY SPORTS | Main-Event FHD"))
    }

    @Test
    fun `match channels rank before broadcaster channels`() {
        val channels = listOf("UK: Sky Sports Main Event HD", "EPL 03: Arsenal vs Chelsea", "BBC One", "Sky Sports")
            .map(::channel)
            .map { it to normalizeSportsName(it.name) }
        val matched = matchSportsChannels(event, channels).map { it.name }
        assertEquals(listOf("EPL 03: Arsenal vs Chelsea", "Sky Sports", "UK: Sky Sports Main Event HD"), matched)
    }

    @Test
    fun `nothing matches without teams or broadcasters`() {
        val bare = event.copy(competitors = emptyList(), broadcasts = emptyList())
        assertTrue(matchSportsChannels(bare, listOf(channel("Sky Sports") to "sky sports")).isEmpty())
    }

    @Test
    fun `vod items filter by category and name`() {
        val items = listOf(
            LiveTvVodItem("a", "1", LiveTvVodKind.Movies, "The Matrix", categoryId = "10"),
            LiveTvVodItem("b", "2", LiveTvVodKind.Movies, "Matrix Reloaded", categoryId = "20"),
            LiveTvVodItem("c", "3", LiveTvVodKind.Movies, "Heat", categoryId = "10"),
        )
        assertEquals(listOf("a", "c"), filterLiveTvVodItems(items, "10", "").map { it.id })
        assertEquals(listOf("a", "b"), filterLiveTvVodItems(items, null, "matrix").map { it.id })
        assertEquals(listOf("a"), filterLiveTvVodItems(items, "10", " matrix ").map { it.id })
    }
}
