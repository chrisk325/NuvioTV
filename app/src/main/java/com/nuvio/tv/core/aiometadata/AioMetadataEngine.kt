package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * The on-device AIOMetadata engine behind the built-in addon. Catalogs, search and metadata
 * are built from TMDB, TVDB, TVmaze, IMDb (Cinemeta), MyAnimeList (Jikan), Kitsu, AniList,
 * Fanart.tv and the ARM id mapper, called straight from the device: there is no server.
 */
internal object AioMetadataEngine {
    private const val TAG = "AIOMetadata"

    fun clearCaches() {
        AioHttp.clear()
    }

    suspend fun catalog(settings: AioMetadataSettings, type: String, catalogId: String, extras: Map<String, String>): JsonObject {
        val metas = try {
            AioCatalogEngine.catalog(settings, type, catalogId, extras)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn(TAG, "catalog $type/$catalogId failed: ${InAppLogger.throwableSummary(error)}")
            throw error
        }
        return buildJsonObject { put("metas", JsonArray(metas)) }
    }

    suspend fun meta(settings: AioMetadataSettings, type: String, id: String): JsonObject {
        val meta = try {
            AioMetaEngine.meta(settings, type, id) ?: error("Nothing found for $id")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn(TAG, "meta $type/$id failed: ${InAppLogger.throwableSummary(error)}")
            throw error
        }
        // Projections AIOMetadata applies when it serves a meta: anime episode types and dates, then trailers.
        val projected = AioTrailerAddon.apply(settings, AioAnimeProjection.apply(settings, meta))
        val clean = JsonObject(projected.filterKeys { !it.startsWith("_") })
        return buildJsonObject { put("meta", clean) }
    }
}

/** TMDB's English genre names, used until the localized lists are fetched. */
internal object AioTmdbGenres {
    private val movie = listOf(
        28 to "Action", 12 to "Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime",
        99 to "Documentary", 18 to "Drama", 10751 to "Family", 14 to "Fantasy", 36 to "History",
        27 to "Horror", 10402 to "Music", 9648 to "Mystery", 10749 to "Romance", 878 to "Science Fiction",
        10770 to "TV Movie", 53 to "Thriller", 10752 to "War", 37 to "Western",
    )
    private val series = listOf(
        10759 to "Action & Adventure", 16 to "Animation", 35 to "Comedy", 80 to "Crime", 99 to "Documentary",
        18 to "Drama", 10751 to "Family", 10762 to "Kids", 9648 to "Mystery", 10763 to "News",
        10764 to "Reality", 10765 to "Sci-Fi & Fantasy", 10766 to "Soap", 10767 to "Talk",
        10768 to "War & Politics", 37 to "Western",
    )

    fun forType(type: String): List<Pair<Int, String>> = if (type == "movie") movie else series

    fun idForName(type: String, name: String): Int? =
        forType(type).firstOrNull { it.second.equals(name, ignoreCase = true) }?.first

    fun nameForId(type: String, id: Int): String? = forType(type).firstOrNull { it.first == id }?.second
}
