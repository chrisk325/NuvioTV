package com.nuvio.tv.data.thememusic

import android.util.Log
import android.util.LruCache
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.trailer.normalizeTmdbMediaType
import com.squareup.moshi.Moshi
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * Finds a short piece of theme music for a title: a show's opening from Plex's theme archive, else
 * (and for every movie) the preview clip of its soundtrack's main theme from the iTunes store.
 */
@Singleton
class ThemeMusicService @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService,
    private val okHttpClient: OkHttpClient,
    moshi: Moshi
) {
    private val searchAdapter = moshi.adapter(ITunesSearchResponse::class.java)

    /** Finished lookups by title; an empty value records that a title has no theme. */
    private val cache = LruCache<String, String>(CACHE_ENTRIES)

    /** The url of the title's theme, or null when it has none or it could not be looked up. */
    suspend fun findThemeUrl(tmdbId: Int, type: String, title: String, year: Int?): String? {
        val mediaType = normalizeTmdbMediaType(type) ?: return null
        val key = "$mediaType:$tmdbId"
        cache.get(key)?.let { return it.ifEmpty { null } }
        return withContext(Dispatchers.IO) {
            try {
                val isMovie = mediaType == "movie"
                val url = (if (isMovie) null else showTheme(tmdbId))
                    ?: soundtrackPreview(tmdbId, title, year, isMovie)
                cache.put(key, url.orEmpty())
                url
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // Not cached, so the title is tried again on the next visit.
                Log.w(TAG, "Theme lookup failed for $key: ${e.message}")
                null
            }
        }
    }

    private suspend fun showTheme(tmdbId: Int): String? = try {
        val tvdbId = tmdbApi.getTvExternalIds(tmdbId, tmdbService.apiKey()).body()?.tvdbId?.takeIf { it > 0 }
        tvdbId?.let { "$SHOW_THEMES_URL/$it.mp3" }?.takeIf { exists(it) }
    } catch (e: IOException) {
        Log.w(TAG, "Show theme lookup failed: ${e.message}")
        null
    }

    private suspend fun exists(url: String): Boolean = runInterruptible {
        okHttpClient.newCall(Request.Builder().url(url).head().build()).execute().use { it.isSuccessful }
    }

    private suspend fun soundtrackPreview(tmdbId: Int, title: String, year: Int?, isMovie: Boolean): String? {
        // Albums are listed under the English title, which the page may not be showing.
        val englishTitle = englishTitle(tmdbId, isMovie) ?: title
        val url = ITUNES_SEARCH_URL.toHttpUrl().newBuilder()
            .addQueryParameter("term", "$englishTitle soundtrack")
            .addQueryParameter("media", "music")
            .addQueryParameter("entity", "song")
            .addQueryParameter("country", "US")
            .addQueryParameter("limit", "100")
            .build()
        val tracks = runInterruptible {
            okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
                if (!response.isSuccessful) throw IOException("Soundtrack search returned ${response.code}")
                response.body?.string()?.let(searchAdapter::fromJson)?.results.orEmpty()
            }
        }
        return pickThemeTrack(tracks, englishTitle, year, isMovie)?.previewUrl
    }

    private suspend fun englishTitle(tmdbId: Int, isMovie: Boolean): String? = try {
        val details = if (isMovie) {
            tmdbApi.getMovieDetails(tmdbId, tmdbService.apiKey(), "en-US")
        } else {
            tmdbApi.getTvDetails(tmdbId, tmdbService.apiKey(), "en-US")
        }.body()
        (details?.title ?: details?.name)?.takeIf { it.isNotBlank() }
    } catch (e: IOException) {
        null
    }

    private companion object {
        const val TAG = "ThemeMusicService"
        const val CACHE_ENTRIES = 200

        const val SHOW_THEMES_URL = "https://tvthemes.plexapp.com"
        const val ITUNES_SEARCH_URL = "https://itunes.apple.com/search"
    }
}
