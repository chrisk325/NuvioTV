package com.nuvio.shared.tracking

import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.asObject
import com.nuvio.shared.data.int
import com.nuvio.shared.data.long
import com.nuvio.shared.data.nonBlank
import com.nuvio.shared.data.obj
import com.nuvio.shared.data.objects
import com.nuvio.shared.data.str
import com.nuvio.shared.model.ContentType
import com.nuvio.shared.model.Meta
import com.nuvio.shared.model.MetaPreview
import com.nuvio.shared.model.PosterShape
import com.nuvio.shared.model.Video
import com.nuvio.shared.model.WatchProgress
import com.nuvio.shared.storage.KeyValueStore
import com.nuvio.shared.util.currentTimeMillis
import com.nuvio.shared.util.parseReleaseEpochMs
import io.ktor.client.HttpClient
import io.ktor.client.request.HttpRequestBuilder
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType as HttpContentType
import io.ktor.http.content.TextContent
import io.ktor.http.isSuccess
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

class TrackerException(message: String) : Exception(message)

/**
 * Trakt: device-code sign-in, scrobbling, watched history, playback progress and watchlist.
 * Port of the Android TraktApi usage (same endpoints, api version 2).
 */
class TraktService(
    private val http: HttpClient,
    private val store: KeyValueStore,
    private val clientId: String,
    private val clientSecret: String
) {
    val isConfigured: Boolean get() = clientId.isNotBlank() && clientSecret.isNotBlank()
    val isConnected: Boolean get() = store.readToken(TOKEN_KEY) != null
    val username: String? get() = store.readToken(TOKEN_KEY)?.username

    // --- Auth -------------------------------------------------------------------------------

    @Throws(Exception::class)
    suspend fun startSignIn(): DeviceSignIn {
        val body = postJson("oauth/device/code", """{"client_id":"$clientId"}""", auth = false)
            ?: throw TrackerException("Trakt sign-in failed")
        return DeviceSignIn(
            providerId = "trakt",
            userCode = body.nonBlank("user_code") ?: throw TrackerException("Trakt returned no code"),
            verificationUrl = body.nonBlank("verification_url") ?: "https://trakt.tv/activate",
            deviceCode = body.nonBlank("device_code") ?: throw TrackerException("Trakt returned no device code"),
            intervalSeconds = body.int("interval") ?: 5
        )
    }

    /** True once approved (token stored); false while still pending. */
    @Throws(Exception::class)
    suspend fun pollSignIn(signIn: DeviceSignIn): Boolean {
        val response = http.post("$API/oauth/device/token") {
            traktHeaders(auth = false)
            setBody(json("""{"code":"${signIn.deviceCode}","client_id":"$clientId","client_secret":"$clientSecret"}"""))
        }
        when (response.status.value) {
            200 -> Unit
            400 -> return false // pending
            404 -> throw TrackerException("Invalid code")
            409 -> throw TrackerException("Code already used")
            410 -> throw TrackerException("Code expired, start again")
            418 -> throw TrackerException("Sign-in was denied")
            429 -> return false // polling too fast
            else -> return false
        }
        storeToken(AddonJson.parseToJsonElement(response.bodyAsText()).asObject() ?: return false)
        runCatching { fetchUsername() }
        return true
    }

    fun signOut() {
        store.writeToken(TOKEN_KEY, null)
    }

    private fun storeToken(body: JsonObject, username: String? = null) {
        val access = body.nonBlank("access_token") ?: return
        val created = body.long("created_at") ?: (currentTimeMillis() / 1000)
        val expires = body.long("expires_in") ?: 0
        store.writeToken(
            TOKEN_KEY,
            StoredToken(access, body.nonBlank("refresh_token"), (created + expires) * 1000, username ?: this.username)
        )
    }

    private suspend fun fetchUsername() {
        val body = get("users/settings")?.asObject() ?: return
        val name = body.obj("user")?.nonBlank("username") ?: return
        store.readToken(TOKEN_KEY)?.let { store.writeToken(TOKEN_KEY, it.copy(username = name)) }
    }

    private suspend fun accessToken(): String? {
        val token = store.readToken(TOKEN_KEY) ?: return null
        if (!token.isExpired || token.refreshToken == null) return token.accessToken
        val body = postJson(
            "oauth/token",
            """{"refresh_token":"${token.refreshToken}","client_id":"$clientId","client_secret":"$clientSecret",""" +
                """"redirect_uri":"urn:ietf:wg:oauth:2.0:oob","grant_type":"refresh_token"}""",
            auth = false
        ) ?: return token.accessToken
        storeToken(body, token.username)
        return store.readToken(TOKEN_KEY)?.accessToken
    }

    // --- Scrobble / history -----------------------------------------------------------------

    suspend fun scrobble(media: TrackedMedia, action: ScrobbleAction, progressPercent: Double) {
        if (!isConnected) return
        val body = mediaBody(media) ?: return
        val payload = JsonObject(body + ("progress" to kotlinx.serialization.json.JsonPrimitive(progressPercent.coerceIn(0.0, 100.0))))
        postJson("scrobble/${action.path}", payload.toString())
    }

    suspend fun markWatched(media: TrackedMedia) {
        if (!isConnected) return
        val ids = ids(media) ?: return
        val payload = if (media.isEpisode) buildJsonObject {
            putJsonArray("shows") {
                add(buildJsonObject {
                    put("ids", ids)
                    putJsonArray("seasons") {
                        add(buildJsonObject {
                            put("number", media.season ?: 0)
                            putJsonArray("episodes") { add(buildJsonObject { put("number", media.episode ?: 0) }) }
                        })
                    }
                })
            }
        } else buildJsonObject {
            putJsonArray("movies") { add(buildJsonObject { put("ids", ids) }) }
        }
        postJson("sync/history", payload.toString())
    }

    /** Marks (or with [remove], unmarks) many episodes of one show in a single request. */
    suspend fun markEpisodesWatched(show: TrackedMedia, episodes: List<Pair<Int, Int>>, remove: Boolean = false) {
        if (episodes.isEmpty()) return
        val ids = ids(show) ?: return
        val payload = buildJsonObject {
            putJsonArray("shows") {
                add(buildJsonObject {
                    put("ids", ids)
                    putJsonArray("seasons") {
                        episodes.groupBy({ it.first }, { it.second }).forEach { (season, numbers) ->
                            add(buildJsonObject {
                                put("number", season)
                                putJsonArray("episodes") { numbers.distinct().forEach { add(buildJsonObject { put("number", it) }) } }
                            })
                        }
                    }
                })
            }
        }
        if (!isConnected) return
        postJson(if (remove) "sync/history/remove" else "sync/history", payload.toString())
    }

    /**
     * Watched movies and episodes plus fully watched shows: a show counts as fully watched when
     * its watched regular-season episodes reach Trakt's aired_episodes (sync/watched/shows?extended=full).
     */
    @Throws(Exception::class)
    suspend fun watchedState(): TrackerWatched {
        val keys = mutableListOf<String>()
        val completed = mutableSetOf<String>()
        (get("sync/watched/movies") as? JsonArray)?.forEach { entry ->
            entry.asObject()?.obj("movie")?.obj("ids")?.nonBlank("imdb")?.let { keys += "movie:$it" }
        }
        val lastWatched = mutableListOf<WatchProgress>()
        (get("sync/watched/shows?extended=full") as? JsonArray)?.forEach { entry ->
            val o = entry.asObject() ?: return@forEach
            val show = o.obj("show") ?: return@forEach
            val ids = show.obj("ids")
            val imdb = ids?.nonBlank("imdb")
            var watchedRegular = 0
            var furthest: Pair<Int, Int>? = null
            o.objects("seasons").forEach { season ->
                val s = season.int("number") ?: return@forEach
                season.objects("episodes").forEach { ep ->
                    val e = ep.int("number") ?: return@forEach
                    if (imdb != null) keys += "$imdb:$s:$e"
                    if (s > 0) {
                        watchedRegular++
                        val current = furthest
                        if (current == null || s > current.first || (s == current.first && e > current.second)) furthest = s to e
                    }
                }
            }
            val reached = furthest
            if (imdb != null && reached != null) {
                lastWatched += WatchProgress(
                    contentId = imdb, contentType = "series", videoId = "$imdb:${reached.first}:${reached.second}",
                    name = show.str("title") ?: imdb, poster = poster(imdb), background = background(imdb),
                    season = reached.first, episode = reached.second,
                    positionMs = 0, durationMs = 0,
                    updatedAtMs = parseReleaseEpochMs(o.str("last_watched_at")) ?: 0L
                )
            }
            val aired = show.int("aired_episodes") ?: 0
            if (aired > 0 && watchedRegular >= aired) {
                imdb?.let { completed += "series:$it" }
                ids?.int("tmdb")?.let { completed += "series:tmdb:$it" }
            }
        }
        return TrackerWatched(keys, completed, lastWatched)
    }

    /** Watched keys in WatchedRepository format: "movie:tt…" and "tt…:s:e". */
    @Throws(Exception::class)
    suspend fun watchedKeys(): List<String> {
        val keys = mutableListOf<String>()
        (get("sync/watched/movies") as? JsonArray)?.forEach { entry ->
            entry.asObject()?.obj("movie")?.obj("ids")?.nonBlank("imdb")?.let { keys += "movie:$it" }
        }
        (get("sync/watched/shows") as? JsonArray)?.forEach { entry ->
            val o = entry.asObject() ?: return@forEach
            val imdb = o.obj("show")?.obj("ids")?.nonBlank("imdb") ?: return@forEach
            o.objects("seasons").forEach { season ->
                val s = season.int("number") ?: return@forEach
                season.objects("episodes").forEach { ep -> ep.int("number")?.let { keys += "$imdb:$s:$it" } }
            }
        }
        return keys
    }

    /**
     * Up next: for the [limit] most recently watched shows, the next episode from Trakt's own
     * watched progress (shows/{id}/progress/watched, specials excluded). Shows with nothing aired
     * left have no next_episode and are skipped. No position (durationMs 0).
     */
    @Throws(Exception::class)
    suspend fun upNext(limit: Int = 15): List<WatchProgress> {
        val shows = (get("sync/watched/shows?extended=noseasons") as? JsonArray).orEmpty()
            .mapNotNull { it.asObject() }
            .sortedByDescending { parseReleaseEpochMs(it.str("last_watched_at")) ?: 0L }
            .take(limit)
        return shows.mapNotNull { entry ->
            val show = entry.obj("show") ?: return@mapNotNull null
            val ids = show.obj("ids") ?: return@mapNotNull null
            val imdb = ids.nonBlank("imdb") ?: return@mapNotNull null
            val traktId = ids.int("trakt")?.toString() ?: ids.nonBlank("slug") ?: return@mapNotNull null
            val progress = runCatching {
                get("shows/$traktId/progress/watched?hidden=false&specials=false&count_specials=false&extended=full")?.asObject()
            }.getOrNull() ?: return@mapNotNull null
            val next = progress.obj("next_episode") ?: return@mapNotNull null
            val season = next.int("season") ?: return@mapNotNull null
            val number = next.int("number") ?: return@mapNotNull null
            WatchProgress(
                contentId = imdb, contentType = "series", videoId = "$imdb:$season:$number",
                name = show.str("title") ?: imdb, poster = poster(imdb), background = background(imdb),
                season = season, episode = number, episodeTitle = next.str("title"),
                positionMs = 0, durationMs = 0,
                updatedAtMs = parseReleaseEpochMs(entry.str("last_watched_at")) ?: 0L,
                releasedAtMs = parseReleaseEpochMs(next.str("first_aired"))
            )
        }
    }

    /** In-progress items from Trakt (sync/playback) mapped to local progress entries. */
    @Throws(Exception::class)
    suspend fun playbackProgress(): List<WatchProgress> {
        val items = get("sync/playback") as? JsonArray ?: return emptyList()
        return items.mapNotNull { element ->
            val o = element.asObject() ?: return@mapNotNull null
            val percent = o.str("progress")?.toDoubleOrNull() ?: return@mapNotNull null
            val updated = parseReleaseEpochMs(o.str("paused_at")) ?: currentTimeMillis()
            // Trakt has no runtime here; assume 100 "units" so the fraction is right.
            val duration = 6_000_000L
            when (o.str("type")) {
                "movie" -> {
                    val movie = o.obj("movie") ?: return@mapNotNull null
                    val imdb = movie.obj("ids")?.nonBlank("imdb") ?: return@mapNotNull null
                    WatchProgress(
                        contentId = imdb, contentType = "movie", videoId = imdb,
                        name = movie.str("title") ?: imdb, poster = poster(imdb), background = background(imdb),
                        positionMs = (duration * percent / 100).toLong(), durationMs = duration, updatedAtMs = updated
                    )
                }
                "episode" -> {
                    val show = o.obj("show") ?: return@mapNotNull null
                    val ep = o.obj("episode") ?: return@mapNotNull null
                    val imdb = show.obj("ids")?.nonBlank("imdb") ?: return@mapNotNull null
                    val s = ep.int("season") ?: return@mapNotNull null
                    val e = ep.int("number") ?: return@mapNotNull null
                    WatchProgress(
                        contentId = imdb, contentType = "series", videoId = "$imdb:$s:$e",
                        name = show.str("title") ?: imdb, poster = poster(imdb), background = background(imdb),
                        season = s, episode = e, episodeTitle = ep.str("title"),
                        positionMs = (duration * percent / 100).toLong(), durationMs = duration, updatedAtMs = updated
                    )
                }
                else -> null
            }
        }
    }

    // --- Watchlist --------------------------------------------------------------------------

    @Throws(Exception::class)
    suspend fun watchlist(): List<MetaPreview> {
        val items = get("sync/watchlist?sort_by=added&sort_how=desc") as? JsonArray ?: return emptyList()
        return items.mapNotNull { element ->
            val o = element.asObject() ?: return@mapNotNull null
            val isMovie = o.str("type") == "movie"
            val item = o.obj(if (isMovie) "movie" else "show") ?: return@mapNotNull null
            val imdb = item.obj("ids")?.nonBlank("imdb") ?: return@mapNotNull null
            MetaPreview(
                id = imdb,
                type = if (isMovie) ContentType.MOVIE else ContentType.SERIES,
                name = item.str("title") ?: imdb,
                poster = poster(imdb),
                posterShape = PosterShape.POSTER,
                background = background(imdb),
                logo = null,
                description = null,
                releaseInfo = item.int("year")?.toString(),
                imdbRating = null,
                genres = emptyList(),
                imdbId = imdb
            )
        }
    }

    suspend fun setShowInWatchlist(imdbId: String, isShow: Boolean, inWatchlist: Boolean) {
        val payload = buildJsonObject {
            putJsonArray(if (isShow) "shows" else "movies") {
                add(buildJsonObject { putJsonObject("ids") { put("imdb", imdbId) } })
            }
        }
        postJson(if (inWatchlist) "sync/watchlist" else "sync/watchlist/remove", payload.toString())
    }

    // --- HTTP -------------------------------------------------------------------------------

    private fun ids(media: TrackedMedia): JsonObject? {
        if (media.imdbId == null && media.tmdbId == null) return null
        return buildJsonObject {
            media.imdbId?.let { put("imdb", it) }
            media.tmdbId?.let { put("tmdb", it) }
        }
    }

    private fun mediaBody(media: TrackedMedia): Map<String, kotlinx.serialization.json.JsonElement>? {
        val ids = ids(media) ?: return null
        return if (media.isEpisode) mapOf(
            "show" to buildJsonObject { put("ids", ids); put("title", media.title) },
            "episode" to buildJsonObject { put("season", media.season ?: 0); put("number", media.episode ?: 0) }
        ) else mapOf("movie" to buildJsonObject { put("ids", ids); put("title", media.title); media.year?.let { put("year", it) } })
    }

    private suspend fun HttpRequestBuilder.traktHeaders(auth: Boolean = true) {
        header("trakt-api-version", "2")
        header("trakt-api-key", clientId)
        if (auth) accessToken()?.let { header("Authorization", "Bearer $it") }
    }

    /**
     * A public Trakt list's movies or shows (Nuvio collection source), one page of 100, with
     * whether more pages follow. Needs only the app's client id, not a signed-in account.
     */
    @Throws(Exception::class)
    suspend fun publicListPage(listId: Long, isShow: Boolean, page: Int, sortBy: String, sortHow: String): Pair<List<MetaPreview>, Boolean> {
        if (clientId.isBlank()) return emptyList<MetaPreview>() to false
        val type = if (isShow) "shows" else "movies"
        val response = http.get("$API/lists/$listId/items/$type?extended=full&page=$page&limit=$PUBLIC_LIST_PAGE&sort_by=$sortBy&sort_how=$sortHow") {
            traktHeaders(auth = false)
        }
        if (!response.status.isSuccess()) throw IllegalStateException("Trakt list $listId: HTTP ${response.status.value}")
        val pageCount = response.headers["X-Pagination-Page-Count"]?.toIntOrNull() ?: page
        val items = (AddonJson.parseToJsonElement(response.bodyAsText()) as? JsonArray).orEmpty().mapNotNull { element ->
            val media = (element as? JsonObject)?.obj(if (isShow) "show" else "movie") ?: return@mapNotNull null
            val title = media.nonBlank("title") ?: return@mapNotNull null
            val ids = media.obj("ids")
            val imdb = ids?.nonBlank("imdb")
            val tmdb = ids?.int("tmdb")
            val id = imdb ?: tmdb?.let { "tmdb:$it" } ?: return@mapNotNull null
            MetaPreview(
                id = id,
                type = if (isShow) ContentType.SERIES else ContentType.MOVIE,
                name = title,
                poster = imdb?.let(::poster),
                posterShape = PosterShape.POSTER,
                background = imdb?.let { "https://images.metahub.space/background/medium/$it/img" },
                logo = null,
                description = media.str("overview"),
                releaseInfo = media.int("year")?.toString(),
                imdbRating = null,
                genres = emptyList(),
                imdbId = imdb
            )
        }.distinctBy { it.id }
        return items to (page < pageCount && items.isNotEmpty())
    }

    private class CachedComments(val page: TraktCommentsPage, val at: Long)
    private val commentsCache = LinkedHashMap<String, CachedComments>()

    /** Whether [meta] has an id Trakt knows and is a movie or a show. */
    fun hasComments(meta: Meta): Boolean = commentsType(meta) != null && commentsId(meta) != null

    /**
     * One page of the most liked Trakt comments of a title, or of one [episode] of it. Kept for
     * ten minutes; [refresh] asks again. Throws when Trakt doesn't answer properly.
     */
    @Throws(Exception::class)
    suspend fun comments(meta: Meta, episode: Video?, page: Int, refresh: Boolean): TraktCommentsPage {
        val none = TraktCommentsPage(emptyList(), page, 0)
        val type = commentsType(meta) ?: return none
        val id = commentsId(meta) ?: return none
        val part = if (episode?.season != null && episode.episode != null) "/seasons/${episode.season}/episodes/${episode.episode}" else ""
        val key = "$type/$id$part?$page"
        val now = currentTimeMillis()
        if (!refresh) commentsCache[key]?.takeIf { now - it.at < COMMENTS_KEPT_MS }?.let { return it.page }

        val pathId = if (id.startsWith("tmdb:")) traktIdOf(id.removePrefix("tmdb:"), type) ?: return none else id
        val response = http.get("$API/${type}s/$pathId$part/comments/likes?page=$page&limit=$COMMENTS_PAGE") { traktHeaders() }
        if (response.status.value == 401) signOut()
        val result = when {
            response.status.value == 404 -> none
            !response.status.isSuccess() -> throw TrackerException("Trakt comments: HTTP ${response.status.value}")
            else -> TraktCommentsPage(
                items = parseTraktComments(response.bodyAsText()),
                page = page,
                pageCount = response.headers["X-Pagination-Page-Count"]?.toIntOrNull() ?: page
            )
        }
        commentsCache[key] = CachedComments(result, now)
        if (commentsCache.size > COMMENTS_CACHED) commentsCache.remove(commentsCache.keys.first())
        return result
    }

    private fun commentsType(meta: Meta): String? = when (meta.apiType.trim().lowercase()) {
        "movie" -> "movie"
        "series", "show", "tv" -> "show"
        else -> null
    }

    /** An IMDb or Trakt id as Trakt's paths take it, or "tmdb:…", which has to be looked up. */
    private fun commentsId(meta: Meta): String? {
        meta.imdbId?.takeIf { it.startsWith("tt") }?.let { return it }
        val parts = meta.id.split(':')
        return when {
            parts[0].startsWith("tt") -> parts[0]
            parts[0] == "trakt" -> parts.getOrNull(1)?.takeIf { it.toLongOrNull() != null }
            parts[0] == "tmdb" -> parts.drop(1).firstOrNull { it.toLongOrNull() != null }?.let { "tmdb:$it" }
            else -> null
        }
    }

    private suspend fun traktIdOf(tmdbId: String, type: String): String? {
        val response = http.get("$API/search/tmdb/$tmdbId?type=$type") { traktHeaders() }
        if (response.status.value == 404) return null
        if (!response.status.isSuccess()) throw TrackerException("Trakt search: HTTP ${response.status.value}")
        return (AddonJson.parseToJsonElement(response.bodyAsText()) as? JsonArray).orEmpty()
            .firstNotNullOfOrNull { (it as? JsonObject)?.obj(type)?.obj("ids") }
            ?.let { it.nonBlank("imdb") ?: it.long("trakt")?.toString() ?: it.nonBlank("slug") }
    }

    private suspend fun get(path: String): kotlinx.serialization.json.JsonElement? {
        if (!isConfigured) return null
        val response = http.get("$API/$path") { traktHeaders() }
        return parse(response)
    }

    private suspend fun postJson(path: String, body: String, auth: Boolean = true): JsonObject? {
        if (!isConfigured) return null
        val response = http.post("$API/$path") {
            traktHeaders(auth)
            setBody(json(body))
        }
        return parse(response)?.asObject()
    }

    private suspend fun parse(response: HttpResponse): kotlinx.serialization.json.JsonElement? {
        if (response.status.value == 401) signOut()
        if (!response.status.isSuccess()) return null
        return runCatching { AddonJson.parseToJsonElement(response.bodyAsText()) }.getOrNull()
    }

    private fun json(text: String) = TextContent(text, HttpContentType.Application.Json)

    companion object {
        private const val API = "https://api.trakt.tv"
        private const val PUBLIC_LIST_PAGE = 100
        private const val COMMENTS_PAGE = 100
        private const val COMMENTS_CACHED = 40
        private const val COMMENTS_KEPT_MS = 10 * 60_000L
        private const val TOKEN_KEY = "trakt.token"

        fun poster(imdb: String) = "https://images.metahub.space/poster/medium/$imdb/img"
        fun background(imdb: String) = "https://images.metahub.space/background/medium/$imdb/img"
    }
}

