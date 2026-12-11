package com.nuvio.tv.core.aiometadata

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put

class AioProviderSettingsTest {
    @Test
    fun retainKeepsTheRequestedIdKind() {
        assertEquals(AioAnimeIdProvider.MAL, AioAnimeIdProvider.RETAIN.resolveFor("mal:21"))
        assertEquals(AioAnimeIdProvider.KITSU, AioAnimeIdProvider.RETAIN.resolveFor("kitsu:12"))
        assertEquals(AioAnimeIdProvider.IMDB, AioAnimeIdProvider.RETAIN.resolveFor("tt0388629"))
        assertEquals(AioAnimeIdProvider.KITSU, AioAnimeIdProvider.KITSU.resolveFor("mal:21"))
    }

    private fun episode(season: Int, number: Int): JsonObject = buildJsonObject {
        put("seasonNumber", season)
        put("number", number)
    }

    @Test
    fun yearSeasonsAreNumberedInOrder() {
        val episodes = listOf(episode(0, 1), episode(2015, 1), episode(2014, 1), episode(2014, 2))
        val seasons = AioMetaEngine.normalizeTvdbYearSeasons(episodes, AioSeasonNumbering.SEQUENTIAL)
            .map { it["seasonNumber"]!!.jsonPrimitive.content.toInt() }
        assertEquals(listOf(0, 2, 1, 1), seasons)
    }

    @Test
    fun yearSeasonsStayWhenTheShowKeepsYears() {
        val episodes = listOf(episode(2014, 1))
        assertEquals(episodes, AioMetaEngine.normalizeTvdbYearSeasons(episodes, AioSeasonNumbering.YEARS))
    }

    @Test
    fun ordinarySeasonsAreLeftAlone() {
        val episodes = listOf(episode(1, 1), episode(2, 1))
        assertEquals(episodes, AioMetaEngine.normalizeTvdbYearSeasons(episodes, AioSeasonNumbering.SEQUENTIAL))
    }

    @Test
    fun perShowSettingsWin() {
        val settings = AioMetadataSettings(
            tvdbSeasonType = AioTvdbSeasonType.DEFAULT,
            tvdbNormalizeYearSeasons = true,
            tvdbEpisodeOrders = mapOf("81797" to AioTvdbSeasonType.ABSOLUTE),
            tvdbShowSeasonNumbering = mapOf("77075" to AioSeasonNumbering.YEARS),
        )
        assertEquals(AioTvdbSeasonType.ABSOLUTE, settings.episodeOrderFor(81797))
        assertEquals(AioTvdbSeasonType.DEFAULT, settings.episodeOrderFor(1))
        assertEquals(AioSeasonNumbering.YEARS, settings.seasonNumberingFor(77075))
        assertEquals(AioSeasonNumbering.SEQUENTIAL, settings.seasonNumberingFor(1))
        assertEquals(AioSeasonNumbering.YEARS, settings.copy(tvdbNormalizeYearSeasons = false).seasonNumberingFor(1))
    }

    @Test
    fun exportUsesAioMetadataFormat() {
        val settings = AioMetadataSettings(
            tvdbEpisodeOrders = mapOf("81797" to AioTvdbSeasonType.ABSOLUTE),
            tvdbShowSeasonNumbering = mapOf("77075" to AioSeasonNumbering.YEARS),
            tvdbShowNames = mapOf("81797" to "One Piece (1999)"),
        )
        val list = Json.parseToJsonElement(AioTvdbShows.exportJson(settings)) as JsonArray
        val first = list[0] as JsonObject
        val second = list[1] as JsonObject
        assertEquals(JsonPrimitive("77075"), first["tvdbId"])
        assertEquals(JsonPrimitive("years"), first["seasons"])
        assertEquals(JsonPrimitive("81797"), second["tvdbId"])
        assertEquals(JsonPrimitive("absolute"), second["order"])
        assertEquals(JsonPrimitive("One Piece (1999)"), second["name"])
    }
}
