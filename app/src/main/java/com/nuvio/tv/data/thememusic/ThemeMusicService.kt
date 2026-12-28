package com.nuvio.tv.data.thememusic

import android.util.Log
import android.util.LruCache
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.trailer.InAppYouTubeExtractor
import com.nuvio.tv.data.trailer.normalizeTmdbMediaType
import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass
import com.squareup.moshi.Moshi
import java.io.IOException
import java.net.HttpURLConnection.HTTP_NOT_FOUND
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request

/** Where a theme comes from, in the order they are tried. */
enum class ThemeMusicSource(internal val lookupTimeoutMs: Long) {
    /** The full theme picked by the ThemerrDB community, played from YouTube. */
    THEMERR(lookupTimeoutMs = 10_000L),

    /** The theme of the film's series, for when the film has none of its own or it cannot be played. */
    THEMERR_COLLECTION(lookupTimeoutMs = 10_000L),

    /** A short preview clip of the soundtrack's main theme from the iTunes store. */
    ITUNES(lookupTimeoutMs = 6_000L)
}

data class ThemeMusic(val url: String, val source: ThemeMusicSource)

@JsonClass(generateAdapter = true)
internal data class ThemerrEntry(
    @Json(name = "youtube_theme_url") val youtubeThemeUrl: String? = null
)

/** The year in [releaseInfo], which tells soundtracks of the same name apart. */
internal fun themeMusicYear(releaseInfo: String?): Int? =
    releaseInfo?.let { Regex("""\b(19|20)\d{2}\b""").find(it)?.value?.toInt() }

/** Finds the theme music of a movie or show. */
@Singleton
class ThemeMusicService @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val tmdbService: TmdbService,
    private val okHttpClient: OkHttpClient,
    private val youTubeExtractor: InAppYouTubeExtractor,
    moshi: Moshi
) {
    /** How long the answer of one source holds; [url] is null when it has no theme. */
    private class Lookup(val url: String?, validFor: Duration) {
        private val expiry = TimeSource.Monotonic.markNow() + validFor
        val expired: Boolean get() = expiry.hasPassedNow()
    }

    private val searchAdapter = moshi.adapter(ITunesSearchResponse::class.java)
    private val themerrAdapter = moshi.adapter(ThemerrEntry::class.java)
    private val cache = LruCache<String, Lookup>(CACHE_ENTRIES)

    /** Lookups outlive who asked, so a page picks up the one its card started when it was pressed. */
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = ConcurrentHashMap<String, Deferred<Lookup?>>()

    /**
     * The title's theme from the first source not in [failed] that has one, or null when none does.
     * ThemerrDB is always asked first, and the others only if it has no theme that plays. Those are
     * asked together, so that one without a theme does not hold up the next.
     */
    suspend fun find(
        tmdbId: Int,
        type: String,
        title: String,
        year: Int?,
        failed: Set<ThemeMusicSource> = emptySet()
    ): ThemeMusic? {
        val isMovie = (normalizeTmdbMediaType(type) ?: return null) == "movie"
        failed.forEach { cache.put(key(it, tmdbId, isMovie), Lookup(null, FAILURE_PAUSE)) }
        val (first, others) = (ThemeMusicSource.entries - failed).partition { it == ThemeMusicSource.THEMERR }
        for (sources in listOf(first, others)) {
            val answers = sources.map { it to ask(it, tmdbId, title, year, isMovie) }
            for ((source, answer) in answers) {
                answer.await()?.url?.let { return ThemeMusic(it, source) }
            }
        }
        return null
    }

    private fun key(source: ThemeMusicSource, tmdbId: Int, isMovie: Boolean) = "$isMovie:$tmdbId:$source"

    /** The answer kept from before, or that of a lookup shared by all who ask while it runs. */
    private fun ask(
        source: ThemeMusicSource,
        tmdbId: Int,
        title: String,
        year: Int?,
        isMovie: Boolean
    ): Deferred<Lookup?> {
        val key = key(source, tmdbId, isMovie)
        cache.get(key)?.takeUnless { it.expired }?.let { return CompletableDeferred(it) }
        val lookup = running.computeIfAbsent(key) {
            scope.async(start = CoroutineStart.LAZY) {
                try {
                    lookUp(source, tmdbId, title, year, isMovie)?.also { cache.put(key, it) }
                } finally {
                    running.remove(key)
                }
            }
        }
        lookup.start()
        return lookup
    }

    /** Null when the source could not be asked, so the title is tried again on the next visit. */
    private suspend fun lookUp(
        source: ThemeMusicSource,
        tmdbId: Int,
        title: String,
        year: Int?,
        isMovie: Boolean
    ): Lookup? = try {
        withTimeoutOrNull(source.lookupTimeoutMs) {
            when (source) {
                ThemeMusicSource.THEMERR ->
                    fullTheme { themerrVideo(if (isMovie) "movies" else "tv_shows", tmdbId) }
                ThemeMusicSource.THEMERR_COLLECTION ->
                    fullTheme { if (isMovie) collectionVideo(tmdbId) else null }
                ThemeMusicSource.ITUNES -> Lookup(soundtrackPreview(tmdbId, title, year, isMovie), SETTLED)
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // An interrupted request fails with an IOException, also when the caller was cancelled.
        currentCoroutineContext().ensureActive()
        Log.w(TAG, "$source theme lookup failed for $tmdbId: ${e.message}")
        null
    }

    private suspend fun fullTheme(findVideo: suspend () -> String?): Lookup {
        if (!AppFeaturePolicy.youTubeTrailerPlaybackEnabled) return Lookup(null, SETTLED)
        val youtubeUrl = findVideo() ?: return Lookup(null, SETTLED)
        val audioUrl = youTubeExtractor.extractAudioUrl(youtubeUrl)
        return Lookup(audioUrl, if (audioUrl == null) FAILURE_PAUSE else STREAM_LIFETIME)
    }

    private suspend fun collectionVideo(tmdbId: Int): String? =
        movieCollectionId(tmdbId)?.let { themerrVideo("movie_collections", it) }

    /** The YouTube link of a ThemerrDB entry, or null when the title is not listed. */
    private suspend fun themerrVideo(category: String, tmdbId: Int): String? =
        get("$THEMERR_DB_URL/$category/themoviedb/$tmdbId.json".toHttpUrl())
            ?.let(themerrAdapter::fromJson)?.youtubeThemeUrl?.takeIf { it.isNotBlank() }

    /** The collection a movie belongs to, or null when it stands alone. */
    private suspend fun movieCollectionId(tmdbId: Int): Int? {
        val movie = tmdbApi.getMovieDetails(tmdbId, tmdbService.apiKey(), "en-US").body()
            ?: throw IOException("TMDB has no details for movie $tmdbId")
        return movie.belongsToCollection?.id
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
        val tracks = get(url)?.let(searchAdapter::fromJson)?.results.orEmpty()
        return pickThemeTrack(tracks, englishTitle, year, isMovie)?.previewUrl
    }

    /** The body at [url], or null when there is nothing there. */
    private suspend fun get(url: HttpUrl): String? = runInterruptible {
        okHttpClient.newCall(Request.Builder().url(url).build()).execute().use { response ->
            when {
                response.isSuccessful -> response.body?.string()
                response.code == HTTP_NOT_FOUND -> null
                else -> throw IOException("${url.host} returned ${response.code}")
            }
        }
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

        const val THEMERR_DB_URL = "https://themerr.lizardbyte.dev/ThemerrDB"
        const val ITUNES_SEARCH_URL = "https://itunes.apple.com/search"

        val SETTLED = 24.hours
        /** YouTube's audio links stop working after about six hours. */
        val STREAM_LIFETIME = 3.hours
        /** Whatever kept a theme from playing may pass, so it is tried again after a while. */
        val FAILURE_PAUSE = 10.minutes
    }
}
