package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * AIOMetadata's "trailer addon" option: a title's trailers come from a Stremio addon that answers
 * stream (or meta) requests with trailers. A title it doesn't know keeps the provider's trailer.
 */
internal object AioTrailerAddon {
    private const val MANIFEST_FILE = "manifest.json"
    private const val TIMEOUT_MS = 6_000L
    private val youtubeId = Regex("^[A-Za-z0-9_-]{11}$")
    private val httpUrl = Regex("^https?://", RegexOption.IGNORE_CASE)

    private data class Trailer(val title: String, val ytId: String?, val url: String?, val thumbnail: String?, val description: String?)

    fun manifestUrl(settings: AioMetadataSettings): String? {
        if (settings.trailerProvider != AioTrailerProvider.ADDON) return null
        val url = settings.trailerAddonUrl.trim()
        return url.takeIf { httpUrl.containsMatchIn(it) && it.endsWith("/$MANIFEST_FILE") }
    }

    suspend fun apply(settings: AioMetadataSettings, meta: JsonObject): JsonObject {
        val manifestUrl = manifestUrl(settings) ?: return meta
        val imdbId = listOf(meta.str("imdb_id"), meta.str("id")?.let { Regex("^tt\\d+").find(it)?.value })
            .firstOrNull { it != null && it.matches(Regex("^tt\\d+$")) } ?: return meta
        val type = if (meta.str("type") == "movie") "movie" else "series"
        val trailers = try {
            withTimeoutOrNull(TIMEOUT_MS * 2) { trailersFor(manifestUrl, type, imdbId) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn("AIOMetadata", "trailer addon failed: ${InAppLogger.throwableSummary(error)}")
            null
        }
        if (trailers.isNullOrEmpty()) return meta
        val fields = meta.toMutableMap()
        fields["trailerStreams"] = JsonArray(
            trailers.map { trailer ->
                buildJsonObject {
                    put("title", trailer.title)
                    trailer.ytId?.let { put("ytId", it) }
                    trailer.url?.let { put("url", it) }
                    trailer.thumbnail?.let { put("thumbnail", it) }
                    trailer.description?.let { put("description", it) }
                }
            },
        )
        val youtube = trailers.filter { it.ytId != null }
        if (youtube.isNotEmpty()) {
            fields["trailers"] = JsonArray(
                youtube.map { trailer ->
                    buildJsonObject {
                        put("source", trailer.ytId)
                        put("type", "Trailer")
                        put("name", trailer.title)
                    }
                },
            )
        }
        return JsonObject(fields)
    }

    private suspend fun trailersFor(manifestUrl: String, type: String, imdbId: String): List<Trailer> {
        val manifest = AioHttp.getOrNull(manifestUrl) as? JsonObject ?: return emptyList()
        val offersStreams = manifest.arr("resources")?.any { entry ->
            val name = (entry as? JsonPrimitive)?.content ?: (entry as? JsonObject)?.str("name")
            name == "stream"
        } == true
        val resource = if (offersStreams) "stream" else "meta"
        val base = manifestUrl.dropLast(MANIFEST_FILE.length)
        val answer = AioHttp.getOrNull("$base$resource/$type/$imdbId.json") as? JsonObject ?: return emptyList()
        return if (offersStreams) fromEntries(answer.arr("streams")) else fromMeta(answer.obj("meta"))
    }

    private fun fromEntries(entries: JsonArray?): List<Trailer> = entries?.objects().orEmpty().mapNotNull { entry ->
        toTrailer(
            title = entry.str("title") ?: entry.str("name"),
            ytId = entry.str("ytId"),
            url = entry.str("url"),
            thumbnail = entry.str("thumbnail")?.takeIf { httpUrl.containsMatchIn(it) && it.length <= 2048 },
            description = entry.str("description")?.take(1000),
        )
    }

    private fun fromMeta(meta: JsonObject?): List<Trailer> {
        if (meta == null) return emptyList()
        val trailers = fromEntries(meta.arr("trailerStreams")).toMutableList()
        meta.arr("links")?.objects()?.forEach { link ->
            toTrailer(link.str("title") ?: link.str("provider") ?: link.str("name"), null, link.str("trailers"))?.let(trailers::add)
        }
        if (trailers.isNotEmpty()) return trailers
        return meta.arr("trailers")?.objects().orEmpty().mapNotNull { entry ->
            toTrailer(entry.str("title") ?: entry.str("name"), entry.str("source") ?: entry.str("ytId"), null)
        }
    }

    private fun toTrailer(title: String?, ytId: String?, url: String?, thumbnail: String? = null, description: String? = null): Trailer? {
        val name = title?.trim()?.takeIf { it.isNotEmpty() } ?: "Trailer"
        val id = ytId?.trim()
        if (id != null && youtubeId.matches(id)) return Trailer(name, id, null, thumbnail, description)
        val link = url?.trim()
        if (link != null && httpUrl.containsMatchIn(link) && link.length <= 2048) return Trailer(name, null, link, thumbnail, description)
        return null
    }
}
