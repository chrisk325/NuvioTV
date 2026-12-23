package com.nuvio.shared.thememusic

import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.asObject
import com.nuvio.shared.data.objects
import com.nuvio.shared.data.str
import com.nuvio.shared.tmdb.TmdbService
import com.nuvio.shared.util.encodeUrlComponent
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.head
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException

/**
 * Finds a short piece of theme music for a title: a show's opening from Plex's theme archive, else
 * (and for every movie) the preview clip of its soundtrack's main theme from the iTunes store.
 * Port of the Android app's ThemeMusicService.
 */
internal class ThemeMusicService(private val http: HttpClient, private val tmdb: TmdbService) {
    /** Finished lookups by title; an empty value records that a title has no theme. */
    private val cache = LinkedHashMap<String, String>()

    suspend fun findThemeUrl(tmdbId: Int, isShow: Boolean, title: String, year: Int?): String? {
        val key = "${if (isShow) "tv" else "movie"}:$tmdbId"
        cache[key]?.let { return it.ifEmpty { null } }
        return try {
            val url = (if (isShow) showTheme(tmdbId) else null) ?: soundtrackPreview(tmdbId, title, year, isShow)
            cache[key] = url.orEmpty()
            if (cache.size > CACHE_ENTRIES) cache.remove(cache.keys.first())
            url
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null // Not cached, so the title is tried again on the next visit.
        }
    }

    private suspend fun showTheme(tmdbId: Int): String? = try {
        tmdb.tvdbId(tmdbId)?.let { "$SHOW_THEMES_URL/$it.mp3" }?.takeIf { http.head(it).status.isSuccess() }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }

    private suspend fun soundtrackPreview(tmdbId: Int, title: String, year: Int?, isShow: Boolean): String? {
        // Albums are listed under the English title, which the page may not be showing.
        val englishTitle = tmdb.englishTitle(tmdbId, isShow) ?: title
        val response = http.get(
            "$ITUNES_SEARCH_URL?term=${encodeUrlComponent("$englishTitle soundtrack")}" +
                "&media=music&entity=song&country=US&limit=100"
        )
        check(response.status.isSuccess()) { "Soundtrack search returned ${response.status.value}" }
        val tracks = AddonJson.parseToJsonElement(response.bodyAsText()).asObject()?.objects("results").orEmpty().map {
            ITunesTrack(it.str("trackName"), it.str("collectionName"), it.str("previewUrl"), it.str("primaryGenreName"), it.str("releaseDate"))
        }
        return pickThemeTrack(tracks, englishTitle, year, isMovie = !isShow)?.previewUrl
    }

    private companion object {
        const val CACHE_ENTRIES = 200
        const val SHOW_THEMES_URL = "https://tvthemes.plexapp.com"
        const val ITUNES_SEARCH_URL = "https://itunes.apple.com/search"
    }
}
