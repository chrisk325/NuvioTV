package com.nuvio.tv.reshaped.livetv

import android.util.Log
import androidx.compose.runtime.Immutable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * On Demand: the movies and series an Xtream Codes account carries beside its live channels
 * (player_api.php get_vod_* and get_series*), as the phone app shows them. Lists are read with the
 * same streaming reader as channel lists, so a panel with 50 000 titles never becomes a JSON tree.
 */

enum class LiveTvVodKind { Movies, Series }

@Immutable
data class LiveTvVodCategory(val id: String, val name: String)

@Immutable
data class LiveTvVodItem(
    val id: String,
    val remoteId: String,
    val kind: LiveTvVodKind,
    val name: String,
    val posterUrl: String? = null,
    val categoryId: String? = null,
    val rating: Double? = null,
    val plot: String? = null,
    val year: String? = null,
    val extension: String? = null,
)

@Immutable
data class LiveTvVodEpisode(
    val id: String,
    val season: Int,
    val episodeNumber: Int,
    val title: String,
    val plot: String? = null,
    val imageUrl: String? = null,
    val durationText: String? = null,
    val streamUrl: String,
    val extension: String,
)

@Immutable
data class LiveTvVodCatalog(
    val categories: List<LiveTvVodCategory> = emptyList(),
    val items: List<LiveTvVodItem> = emptyList(),
)

/** What the player needs to open an On Demand title (seekable, unlike a channel). */
@Immutable
data class LiveTvVodPlayback(
    val id: String,
    val title: String,
    val streamUrl: String,
    val headers: Map<String, String>,
    val posterUrl: String?,
    val year: String? = null,
    val seasonNumber: Int? = null,
    val episodeNumber: Int? = null,
    val episodeTitle: String? = null,
    val episodeThumbnail: String? = null,
)

@Immutable
data class LiveTvVodCatalogState(
    val isLoading: Boolean = false,
    val hasLoaded: Boolean = false,
    val errorMessage: String? = null,
    val catalog: LiveTvVodCatalog = LiveTvVodCatalog(),
)

@Immutable
data class LiveTvVodEpisodesState(
    val isLoading: Boolean = true,
    val errorMessage: String? = null,
    val episodes: List<LiveTvVodEpisode> = emptyList(),
)

@Immutable
data class LiveTvOnDemandUiState(
    /** The Xtream source the lists are of. */
    val sourceId: String? = null,
    val movies: LiveTvVodCatalogState = LiveTvVodCatalogState(),
    val series: LiveTvVodCatalogState = LiveTvVodCatalogState(),
    val episodes: Map<String, LiveTvVodEpisodesState> = emptyMap(),
) {
    fun catalog(kind: LiveTvVodKind): LiveTvVodCatalogState = when (kind) {
        LiveTvVodKind.Movies -> movies
        LiveTvVodKind.Series -> series
    }
}

/** The sources that can serve On Demand: Xtream Codes accounts. */
fun LiveTvUiState.vodSources(): List<LiveTvSource> =
    sources.filter { it.type == LiveTvSourceType.Xtream && it.xtream.isConfigured }

object LiveTvOnDemandRepository {
    private const val TAG = "LiveTvOnDemand"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val _uiState = MutableStateFlow(LiveTvOnDemandUiState())
    val uiState: StateFlow<LiveTvOnDemandUiState> = _uiState.asStateFlow()

    private var signature: String? = null
    private val catalogJobs = mutableMapOf<LiveTvVodKind, Job>()
    private var current: LiveTvSource? = null

    /** Lists [source]'s titles from now on: another account (or changed login) starts afresh. */
    fun select(source: LiveTvSource) {
        val settings = source.xtream.normalized()
        val next = "${source.id}|${settings.serverUrl}|${settings.username}|${settings.password}|${source.userAgent}"
        current = source
        if (signature == next) return
        signature = next
        catalogJobs.values.forEach(Job::cancel)
        catalogJobs.clear()
        _uiState.value = LiveTvOnDemandUiState(sourceId = source.id)
    }

    fun ensureLoaded(kind: LiveTvVodKind) {
        val source = current ?: return
        val state = _uiState.value.catalog(kind)
        if (state.hasLoaded || state.isLoading) return
        load(kind, source)
    }

    fun refresh(kind: LiveTvVodKind) {
        val source = current ?: return
        // Pressing reload again while a big list is still coming would only start it over.
        if (_uiState.value.catalog(kind).isLoading && catalogJobs[kind]?.isActive == true) return
        load(kind, source)
    }

    private fun load(kind: LiveTvVodKind, source: LiveTvSource) {
        catalogJobs[kind]?.cancel()
        updateCatalog(kind) { it.copy(isLoading = true, errorMessage = null) }
        val sourceId = source.id
        lateinit var job: Job
        job = scope.launch(start = CoroutineStart.LAZY) {
            var catalog: LiveTvVodCatalog? = null
            var failure: String? = null
            try {
                catalog = withContext(Dispatchers.IO) { fetchCatalogRetrying(source, kind) }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                Log.w(TAG, "Could not read the ${kind.name.lowercase()}", error)
                failure = error.message ?: error.toString()
            }
            // A load replaced meanwhile (reload, another account) must not overwrite the newer one.
            if (catalogJobs[kind] !== job || _uiState.value.sourceId != sourceId) return@launch
            val loaded = catalog
            val message = failure
            updateCatalog(kind) { state ->
                if (loaded != null) {
                    LiveTvVodCatalogState(isLoading = false, hasLoaded = true, catalog = loaded)
                } else {
                    // A failed reload keeps the titles it had.
                    state.copy(isLoading = false, hasLoaded = true, errorMessage = message)
                }
            }
        }
        catalogJobs[kind] = job
        job.start()
    }

    /** Big panels often drop the connection partway through a long title list: a second try usually gets it. */
    private suspend fun fetchCatalogRetrying(source: LiveTvSource, kind: LiveTvVodKind): LiveTvVodCatalog {
        var attempt = 0
        while (true) {
            try {
                return fetchCatalog(source, kind)
            } catch (error: java.io.IOException) {
                currentCoroutineContext().ensureActive()
                // A refused login or missing page will not change on a second try.
                if (++attempt >= CATALOG_ATTEMPTS || error.message.orEmpty().startsWith("HTTP 4")) throw error
                Log.w(TAG, "Retrying the ${kind.name.lowercase()} after: ${error.message}")
                delay(1_500L * attempt)
            }
        }
    }

    private const val CATALOG_ATTEMPTS = 3

    fun ensureEpisodes(seriesId: String) {
        val source = current ?: return
        val existing = _uiState.value.episodes[seriesId]
        if (existing != null && (existing.isLoading || existing.errorMessage == null)) return
        putEpisodes(seriesId, LiveTvVodEpisodesState(isLoading = true))
        val sourceId = source.id
        scope.launch {
            val result = try {
                val episodes = withContext(Dispatchers.IO) { fetchEpisodes(source, seriesId) }
                LiveTvVodEpisodesState(isLoading = false, episodes = episodes)
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (error: Throwable) {
                Log.w(TAG, "Could not read series $seriesId", error)
                LiveTvVodEpisodesState(isLoading = false, errorMessage = error.message ?: error.toString())
            }
            // Another account picked meanwhile: its lists are not this one's.
            if (_uiState.value.sourceId == sourceId) putEpisodes(seriesId, result)
        }
    }

    fun moviePlayback(item: LiveTvVodItem): LiveTvVodPlayback? {
        val source = current ?: return null
        val settings = source.xtream.normalized()
        val extension = item.extension ?: "mp4"
        return LiveTvVodPlayback(
            id = item.id,
            title = item.name,
            streamUrl = "${settings.serverUrl}/movie/${settings.username.urlEncoded()}/${settings.password.urlEncoded()}/" +
                "${item.remoteId.urlEncoded()}.${extension.urlEncoded()}",
            headers = withLiveTvUserAgent(LIVE_TV_STREAM_HEADERS, source.userAgent),
            posterUrl = item.posterUrl,
            year = item.year,
        )
    }

    fun episodePlayback(series: LiveTvVodItem, episode: LiveTvVodEpisode): LiveTvVodPlayback =
        LiveTvVodPlayback(
            id = "${series.id}:${episode.id}",
            title = series.name,
            streamUrl = episode.streamUrl,
            headers = withLiveTvUserAgent(LIVE_TV_STREAM_HEADERS, current?.userAgent.orEmpty()),
            posterUrl = series.posterUrl,
            year = series.year,
            seasonNumber = episode.season,
            episodeNumber = episode.episodeNumber,
            episodeTitle = episode.title,
            episodeThumbnail = episode.imageUrl,
        )

    private fun putEpisodes(seriesId: String, state: LiveTvVodEpisodesState) {
        _uiState.value = _uiState.value.let { it.copy(episodes = it.episodes + (seriesId to state)) }
    }

    private fun updateCatalog(kind: LiveTvVodKind, transform: (LiveTvVodCatalogState) -> LiveTvVodCatalogState) {
        val state = _uiState.value
        _uiState.value = when (kind) {
            LiveTvVodKind.Movies -> state.copy(movies = transform(state.movies))
            LiveTvVodKind.Series -> state.copy(series = transform(state.series))
        }
    }

    // region Xtream

    private fun apiUrl(settings: LiveTvXtreamSettings, action: String, extra: String = ""): String =
        "${settings.serverUrl}/player_api.php?username=${settings.username.urlEncoded()}" +
            "&password=${settings.password.urlEncoded()}&action=${action.urlEncoded()}$extra"

    private suspend fun fetchCatalog(source: LiveTvSource, kind: LiveTvVodKind): LiveTvVodCatalog {
        val settings = source.xtream.normalized()
        val headers = withLiveTvUserAgent(LIVE_TV_PLAYLIST_HEADERS, source.userAgent)
        val (categoryAction, listAction) = when (kind) {
            LiveTvVodKind.Movies -> "get_vod_categories" to "get_vod_streams"
            LiveTvVodKind.Series -> "get_series_categories" to "get_series"
        }
        // A panel failing the categories still lists its titles, all under "All".
        val categories = try {
            LiveTvHttp.stream(apiUrl(settings, categoryAction), headers) { input ->
                readObjects(input) { fields ->
                    val id = fields["category_id"] ?: return@readObjects null
                    LiveTvVodCategory(id = id, name = fields["category_name"] ?: id)
                }
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Exception) {
            Log.w(TAG, "Could not read the categories", error)
            emptyList()
        }
        val prefix = "xtream-${kind.name.lowercase()}:"
        val seen = HashSet<String>()
        val items = LiveTvHttp.stream(apiUrl(settings, listAction), headers, LiveTvHttp.LIST_READ_TIMEOUT_S) { input ->
            readObjects(input) { fields ->
                val name = fields["name"] ?: fields["title"] ?: return@readObjects null
                val remoteId = when (kind) {
                    LiveTvVodKind.Movies -> fields["stream_id"]
                    LiveTvVodKind.Series -> fields["series_id"]
                } ?: return@readObjects null
                if (!seen.add(remoteId)) return@readObjects null
                LiveTvVodItem(
                    id = prefix + remoteId,
                    remoteId = remoteId,
                    kind = kind,
                    name = name,
                    posterUrl = (fields["stream_icon"] ?: fields["cover"])?.takeIf { it.isHttpUrl() },
                    categoryId = fields["category_id"],
                    rating = fields["rating"]?.toDoubleOrNull()?.takeIf { it > 0.0 },
                    plot = fields["plot"],
                    year = (fields["year"] ?: fields["releaseDate"] ?: fields["release_date"])
                        ?.take(4)?.takeIf { year -> year.length == 4 && year.all(Char::isDigit) },
                    extension = fields["container_extension"]?.trim()?.trimStart('.')?.ifBlank { null },
                )
            }
        }
        val used = items.mapNotNullTo(HashSet()) { it.categoryId }
        return LiveTvVodCatalog(categories = categories.filter { it.id in used }, items = items)
    }

    private suspend fun fetchEpisodes(source: LiveTvSource, seriesId: String): List<LiveTvVodEpisode> {
        val settings = source.xtream.normalized()
        val headers = withLiveTvUserAgent(LIVE_TV_PLAYLIST_HEADERS, source.userAgent)
        val text = LiveTvHttp.text(apiUrl(settings, "get_series_info", "&series_id=${seriesId.urlEncoded()}"), headers)
        val root = runCatching { JSONObject(text) }.getOrNull() ?: return emptyList()
        // Panels send the seasons as {"1": [...], "2": [...]} or, some, as a plain array.
        val groups: List<Pair<String?, Any?>> = when (val episodes = root.opt("episodes")) {
            is JSONObject -> episodes.keys().asSequence().map { it to episodes.opt(it) }.toList()
            is JSONArray -> List(episodes.length()) { null to episodes.opt(it) }
            else -> emptyList()
        }
        return groups.flatMap { (seasonKey, value) ->
            val list = when (value) {
                is JSONArray -> List(value.length()) { value.opt(it) }
                else -> listOf(value)
            }
            list.mapNotNull { element ->
                val item = element as? JSONObject ?: return@mapNotNull null
                val id = item.text("id") ?: return@mapNotNull null
                val info = item.optJSONObject("info")
                val number = item.text("episode_num")?.toIntOrNull() ?: 0
                val extension = item.text("container_extension")?.trimStart('.')?.ifBlank { null } ?: "mp4"
                LiveTvVodEpisode(
                    id = id,
                    season = item.text("season")?.toIntOrNull() ?: seasonKey?.toIntOrNull() ?: 1,
                    episodeNumber = number,
                    title = item.text("title") ?: "Episode $number",
                    plot = info?.text("plot"),
                    imageUrl = info?.text("movie_image")?.takeIf { it.isHttpUrl() },
                    durationText = info?.text("duration"),
                    streamUrl = item.text("direct_source")?.takeIf { it.isHttpUrl() }
                        ?: "${settings.serverUrl}/series/${settings.username.urlEncoded()}/${settings.password.urlEncoded()}/" +
                        "${id.urlEncoded()}.${extension.urlEncoded()}",
                    extension = extension,
                )
            }
        }.sortedWith(compareBy({ it.season }, { it.episodeNumber }))
    }

    private fun JSONObject.text(name: String): String? =
        if (isNull(name)) null else opt(name)?.toString()?.trim()?.takeIf { it.isNotEmpty() && it != "null" }

    // endregion
}

/** The titles of [categoryId] (all when null) whose name has [query]. */
fun filterLiveTvVodItems(items: List<LiveTvVodItem>, categoryId: String?, query: String): List<LiveTvVodItem> {
    val needle = query.trim()
    if (categoryId == null && needle.isEmpty()) return items
    return items.filter { item ->
        (categoryId == null || item.categoryId == categoryId) &&
            (needle.isEmpty() || item.name.contains(needle, ignoreCase = true))
    }
}
