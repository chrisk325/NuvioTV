package com.nuvio.shared.xray

import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.asArray
import com.nuvio.shared.data.asObject
import com.nuvio.shared.data.int
import com.nuvio.shared.data.nonBlank
import com.nuvio.shared.model.Meta
import com.nuvio.shared.model.MetaCastMember
import com.nuvio.shared.model.Video
import com.nuvio.shared.tmdb.TmdbService
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException

/** The people of one film or episode from TMDB. */
internal class TmdbScenePeople(
    private val http: HttpClient,
    private val tmdb: TmdbService,
    private val meta: Meta,
    private val video: Video?,
    private val language: () -> String
) : ScenePeople {
    private val isShow = meta.isSeriesLike

    override suspend fun ids(): SceneIds {
        val id = meta.id
        val imdb = listOfNotNull(meta.imdbId, id, video?.id).map { it.substringBefore(':') }.firstOrNull { it.startsWith("tt") }
        var ids = SceneIds(imdbId = imdb, tmdbId = id.numberAfter("tmdb:"), tvdbId = id.numberAfter("tvdb:"))
        if (ids.imdbId == null && ids.tmdbId == null && ids.tvdbId == null) ids = animeIds(id) ?: return ids
        if (ids.tmdbId != null) return ids
        val tmdbId = ids.imdbId?.let { tmdb.findByImdb(it, isShow) } ?: ids.tvdbId?.let { tmdb.findByTvdb(it, isShow) }
        return ids.copy(tmdbId = tmdbId)
    }

    override suspend fun cast(ids: SceneIds): List<MetaCastMember> =
        ids.tmdbId?.let { tmdb.sceneCast(it, isShow, video?.season, video?.episode, language()) }.orEmpty()

    override suspend fun find(name: String): MetaCastMember? = tmdb.findPerson(name, language())

    /** Anime add-ons number titles their own way: the arm service knows the others. */
    private suspend fun animeIds(id: String): SceneIds? {
        val (prefix, source) = ANIME_SOURCES.firstOrNull { id.startsWith(it.first) } ?: return null
        val number = id.numberAfter(prefix) ?: return null
        return try {
            val response = http.get("https://arm.haglund.dev/api/v2/ids?source=$source&id=$number")
            if (!response.status.isSuccess()) return null
            val json = AddonJson.parseToJsonElement(response.bodyAsText())
            val found = json.asObject() ?: json.asArray()?.firstOrNull().asObject() ?: return null
            SceneIds(found.nonBlank("imdb"), found.int("themoviedb"), found.int("thetvdb"))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun String.numberAfter(prefix: String): Int? =
        if (startsWith(prefix)) removePrefix(prefix).substringBefore(':').toIntOrNull() else null

    private companion object {
        val ANIME_SOURCES = listOf("kitsu:" to "kitsu", "mal:" to "myanimelist", "anilist:" to "anilist", "anidb:" to "anidb")
    }
}
