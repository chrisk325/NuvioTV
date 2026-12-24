package com.nuvio.shared.thememusic

import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.asObject
import com.nuvio.shared.data.int
import com.nuvio.shared.data.obj
import com.nuvio.shared.data.objects
import com.nuvio.shared.data.str
import com.nuvio.shared.tmdb.TmdbService
import com.nuvio.shared.trailer.YouTubeExtractor
import com.nuvio.shared.util.currentTimeMillis
import com.nuvio.shared.util.encodeUrlComponent
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withTimeoutOrNull

/** Where a theme comes from, in the order they are tried. */
enum class ThemeMusicSource(internal val lookupTimeoutMs: Long) {
    /** The full theme picked by the ThemerrDB community, played from YouTube. */
    THEMERR(10_000L),

    /** A short preview clip of the soundtrack's main theme from the iTunes store. */
    ITUNES(6_000L)
}

/** A theme to play. [userAgent]: YouTube's links only play for the app they were given to. */
data class ThemeMusic(val url: String, val source: ThemeMusicSource, val userAgent: String? = null)

/** Finds the theme music of a movie or show. Port of the Android app's ThemeMusicService. */
internal class ThemeMusicService(
    private val http: HttpClient,
    private val tmdb: TmdbService,
    private val youtube: YouTubeExtractor,
    private val now: () -> Long = { currentTimeMillis() }
) {
    /** The answer of one source, null when it has no theme, and how long it holds. */
    private class Lookup(val theme: ThemeMusic?, val expiresAt: Long)

    private val cache = LinkedHashMap<String, Lookup>()

    /** The title's theme from the first source not in [failed] that has one, or null when none does. */
    suspend fun find(
        tmdbId: Int,
        isShow: Boolean,
        title: String,
        year: Int?,
        failed: Set<ThemeMusicSource> = emptySet()
    ): ThemeMusic? {
        for (source in ThemeMusicSource.entries) {
            val key = "$isShow:$tmdbId:$source"
            if (source in failed) {
                remember(key, Lookup(null, now() + FAILURE_PAUSE_MS))
                continue
            }
            val lookup = cache[key]?.takeIf { now() < it.expiresAt }
                ?: lookUp(source, tmdbId, isShow, title, year)?.also { remember(key, it) }
            lookup?.theme?.let { return it }
        }
        return null
    }

    private fun remember(key: String, lookup: Lookup) {
        cache[key] = lookup
        if (cache.size > CACHE_ENTRIES) cache.remove(cache.keys.first())
    }

    /** Null when the source could not be asked, so the title is tried again on the next visit. */
    private suspend fun lookUp(source: ThemeMusicSource, tmdbId: Int, isShow: Boolean, title: String, year: Int?): Lookup? = try {
        withTimeoutOrNull(source.lookupTimeoutMs) {
            when (source) {
                ThemeMusicSource.THEMERR -> fullTheme(tmdbId, isShow)
                ThemeMusicSource.ITUNES -> Lookup(
                    soundtrackPreview(tmdbId, title, year, isShow)?.let { ThemeMusic(it, source) }, now() + SETTLED_MS
                )
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        currentCoroutineContext().ensureActive()
        null
    }

    private suspend fun fullTheme(tmdbId: Int, isShow: Boolean): Lookup {
        val link = if (isShow) {
            themerrVideo("tv_shows", tmdbId)
        } else {
            // A new film often has no theme of its own yet, while its series does.
            themerrVideo("movies", tmdbId)
                ?: movieCollectionId(tmdbId)?.let { themerrVideo("movie_collections", it) }
        }
        val videoId = link?.let(YouTubeExtractor::videoId) ?: return Lookup(null, now() + SETTLED_MS)
        val found = youtube.singleUrl(videoId) ?: return Lookup(null, now() + FAILURE_PAUSE_MS)
        // The playlist's sound alone when it is listed apart. Not YouTube's separate audio files, as
        // on Android: those are often WebM, which Apple's player can't open.
        return Lookup(ThemeMusic(found.audioUrl ?: found.url, ThemeMusicSource.THEMERR, found.userAgent), now() + STREAM_LIFETIME_MS)
    }

    /** The YouTube link of a ThemerrDB entry, or null when the title is not listed. */
    private suspend fun themerrVideo(category: String, tmdbId: Int): String? =
        get("$THEMERR_DB_URL/$category/themoviedb/$tmdbId.json")
            ?.let { AddonJson.parseToJsonElement(it).asObject()?.str("youtube_theme_url") }
            ?.takeIf { it.isNotBlank() }

    /** The collection a movie belongs to, or null when it stands alone. */
    private suspend fun movieCollectionId(tmdbId: Int): Int? {
        val movie = checkNotNull(tmdb.raw("movie/$tmdbId?language=en-US")) { "TMDB has no details for movie $tmdbId" }
        return movie.obj("belongs_to_collection")?.int("id")
    }

    private suspend fun soundtrackPreview(tmdbId: Int, title: String, year: Int?, isShow: Boolean): String? {
        // Albums are listed under the English title, which the page may not be showing.
        val englishTitle = tmdb.englishTitle(tmdbId, isShow) ?: title
        val body = get(
            "$ITUNES_SEARCH_URL?term=${encodeUrlComponent("$englishTitle soundtrack")}" +
                "&media=music&entity=song&country=US&limit=100"
        ) ?: return null
        val tracks = AddonJson.parseToJsonElement(body).asObject()?.objects("results").orEmpty().map {
            ITunesTrack(it.str("trackName"), it.str("collectionName"), it.str("previewUrl"), it.str("primaryGenreName"), it.str("releaseDate"))
        }
        return pickThemeTrack(tracks, englishTitle, year, isMovie = !isShow)?.previewUrl
    }

    /** The body at [url], or null when there is nothing there. */
    private suspend fun get(url: String): String? {
        val response = http.get(url)
        if (response.status.value == 404) return null
        check(response.status.isSuccess()) { "Theme lookup returned ${response.status.value}" }
        return response.bodyAsText()
    }

    private companion object {
        const val CACHE_ENTRIES = 200
        const val THEMERR_DB_URL = "https://themerr.lizardbyte.dev/ThemerrDB"
        const val ITUNES_SEARCH_URL = "https://itunes.apple.com/search"
        const val SETTLED_MS = 24 * 3_600_000L
        /** YouTube's links stop working after about six hours. */
        const val STREAM_LIFETIME_MS = 3 * 3_600_000L
        /** Whatever kept a theme from playing may pass, so it is tried again after a while. */
        const val FAILURE_PAUSE_MS = 10 * 60_000L
    }
}
