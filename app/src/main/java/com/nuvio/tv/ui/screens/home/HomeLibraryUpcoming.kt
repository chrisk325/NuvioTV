package com.nuvio.tv.ui.screens.home

import android.util.Log
import androidx.lifecycle.viewModelScope
import com.google.gson.Gson
import com.google.gson.annotations.SerializedName
import com.nuvio.tv.core.aiometadata.AioMetadataEngine
import com.nuvio.tv.core.cache.ImageCache
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.poster.CustomPosterScreen
import com.nuvio.tv.core.poster.patternForScreen
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.core.tracking.TrackingListStatus
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.ui.components.brokenImageUrls
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.time.LocalDate
import java.time.Year

private const val UPCOMING_START_DELAY_MS = 8_000L
private const val UPCOMING_RECHECK_MS = 12 * 3_600_000L
private const val UPCOMING_FAILURE_RETRY_MS = 15 * 60_000L
private const val UPCOMING_FETCH_TIMEOUT_MS = 30_000L
private const val UPCOMING_FETCH_BATCH = 4
private const val UPCOMING_MAX_RELEASES = 12

/** Raised when titles looked up by an older version are missing something; those are looked up again. */
private const val UPCOMING_LOOKUP_VERSION = 2

private val UPCOMING_SERIES_TYPES = setOf("series", "tv", "show", "tvshow", "anime")

/** An unreleased episode of a library show, or an unreleased library movie (season and episode 0). */
internal data class LibraryUpcomingRelease(
    @SerializedName("videoId") val videoId: String,
    @SerializedName("released") val released: String,
    @SerializedName("season") val season: Int = 0,
    @SerializedName("episode") val episode: Int = 0,
    @SerializedName("title") val title: String? = null,
    @SerializedName("thumbnail") val thumbnail: String? = null,
    @SerializedName("overview") val overview: String? = null
)

/** A library title and what is still to be released of it, soonest first; empty when nothing is announced. */
internal data class LibraryUpcomingTitle(
    @SerializedName("contentId") val contentId: String,
    @SerializedName("contentType") val contentType: String,
    @SerializedName("name") val name: String,
    @SerializedName("poster") val poster: String? = null,
    @SerializedName("background") val background: String? = null,
    @SerializedName("landscapePoster") val landscapePoster: String? = null,
    @SerializedName("logo") val logo: String? = null,
    @SerializedName("releases") val releases: List<LibraryUpcomingRelease> = emptyList(),
    @SerializedName("checkedAtMs") val checkedAtMs: Long,
    @SerializedName("lookupVersion") val lookupVersion: Int = 0
)

private fun LibraryEntry.isUpcomingSeries(): Boolean = type.trim().lowercase() in UPCOMING_SERIES_TYPES

private fun LibraryEntry.isUpcomingMovie(): Boolean = type.trim().equals("movie", ignoreCase = true)

private fun releaseMs(released: String?): Long? = parseEpisodeReleaseInstant(released)?.toEpochMilli()

/** Library titles that may have something to be released, whether or not any of them was ever watched. */
internal fun libraryUpcomingCandidates(
    library: List<LibraryEntry>,
    watchedMovieIds: Set<String>,
    isDropped: (String) -> Boolean,
    currentYear: Int
): List<LibraryEntry> = library
    .filter { entry ->
        entry.id.isNotBlank() &&
            !ServerItemRef.isServerId(entry.id) &&
            entry.libraryStatus != TrackingListStatus.DROPPED &&
            entry.listKeys.none { it.endsWith(":status:dropped") }
    }
    .filter { entry ->
        when {
            entry.isUpcomingSeries() -> true
            entry.isUpcomingMovie() ->
                entry.id !in watchedMovieIds &&
                    (releaseStartYear(entry.releaseInfo)?.let { it >= currentYear - 1 } ?: true)
            else -> false
        }
    }
    .distinctBy { it.id }
    .filterNot { isDropped(it.id) }
    .sortedByDescending { it.listedAt }

/** What is still to be released of [entry], soonest first. */
internal fun upcomingReleasesOf(entry: LibraryEntry, meta: Meta, nowMs: Long): List<LibraryUpcomingRelease> {
    fun isAhead(released: String?): Boolean = releaseMs(released)?.let { it > nowMs } == true

    if (entry.isUpcomingMovie()) {
        val released = listOf(meta.released, entry.releaseInfo)
            .firstOrNull { releaseMs(it) != null }
            ?.takeIf { isAhead(it) }
            ?: return emptyList()
        return listOf(LibraryUpcomingRelease(videoId = entry.id, released = released))
    }

    // Providers repeat the title's background for an episode without a picture of its own.
    fun Video.ownThumbnail(): String? = thumbnail?.takeUnless { it.isBlank() || it == meta.background }

    fun listedEpisode(season: Int, episode: Int): Video? =
        meta.videos.firstOrNull { it.season == season && it.episode == episode }

    val episodes = meta.videos.mapNotNull { video ->
        val season = video.season?.takeIf { it > 0 } ?: return@mapNotNull null
        val episode = video.episode ?: return@mapNotNull null
        val released = video.released?.takeIf { isAhead(it) } ?: return@mapNotNull null
        LibraryUpcomingRelease(
            videoId = video.id,
            released = released,
            season = season,
            episode = episode,
            title = video.title.takeIf { it.isNotBlank() },
            thumbnail = video.ownThumbnail(),
            overview = video.overview
        )
    }
    if (episodes.isNotEmpty()) {
        return episodes
            .sortedWith(
                compareBy<LibraryUpcomingRelease> { releaseMs(it.released) }
                    .thenBy { it.season }
                    .thenBy { it.episode }
            )
            .take(UPCOMING_MAX_RELEASES)
    }
    meta.nextEpisodeToAir?.takeIf { it.season > 0 && isAhead(it.airDate) }?.let { next ->
        // The addon may list the episode without its date.
        val listed = listedEpisode(next.season, next.episode)
        return listOf(
            LibraryUpcomingRelease(
                videoId = "${entry.id}:${next.season}:${next.episode}",
                released = next.airDate,
                season = next.season,
                episode = next.episode,
                title = next.title,
                thumbnail = listed?.ownThumbnail(),
                overview = listed?.overview
            )
        )
    }
    // An announced show without an episode list yet: its first air date is its first episode's.
    val firstAired = meta.released?.takeIf { isAhead(it) } ?: return emptyList()
    return listOf(
        LibraryUpcomingRelease(
            videoId = "${entry.id}:1:1",
            released = firstAired,
            season = 1,
            episode = 1,
            thumbnail = listedEpisode(1, 1)?.ownThumbnail()
        )
    )
}

/** One card per library title for the next thing to be released of it. */
internal fun libraryUpcomingCards(
    titles: List<LibraryUpcomingTitle>,
    nowMs: Long,
    dismissedNextUpKeys: Set<String>,
    formatAirDate: (LocalDate) -> String
): List<ContinueWatchingItem.NextUp> = titles.mapNotNull { title ->
    if (nextUpDismissKey(title.contentId, null, null) in dismissedNextUpKeys) return@mapNotNull null
    val release = title.releases.firstOrNull { (releaseMs(it.released) ?: 0L) > nowMs } ?: return@mapNotNull null
    ContinueWatchingItem.NextUp(
        info = NextUpInfo(
            contentId = title.contentId,
            contentType = title.contentType,
            name = title.name,
            poster = title.poster,
            backdrop = title.background,
            logo = title.logo,
            videoId = release.videoId,
            season = release.season,
            episode = release.episode,
            episodeTitle = release.title,
            episodeDescription = release.overview,
            thumbnail = release.thumbnail,
            released = release.released,
            hasAired = false,
            airDateLabel = parseEpisodeReleaseLocalDate(release.released)?.let(formatAirDate),
            lastWatched = 0L,
            sortTimestamp = 0L,
            releaseTimestamp = releaseMs(release.released),
            isPremiere = release.season == 1 && release.episode == 1
        ),
        customLandscapePoster = title.landscapePoster
    )
}

/**
 * Adds [cards] to the Upcoming row, soonest first. A show in the other rows still gets its upcoming episode here,
 * unless it is shuffled; a title already in the row, or a movie in another row, isn't repeated.
 */
internal fun applyLibraryUpcoming(
    state: HomeUiState,
    cards: List<ContinueWatchingItem.NextUp>,
    sortMode: ContinueWatchingSortMode
): HomeUiState {
    if (cards.isEmpty() || !state.continueWatchingEnabled || sortMode != ContinueWatchingSortMode.SPLIT_UPCOMING) {
        return state
    }
    val shownIds = state.upcomingItems.mapTo(HashSet()) { it.contentId() }
    state.primaryContinueWatchingItems.forEach { item ->
        val isMovie = when (item) {
            is ContinueWatchingItem.InProgress -> !isSeriesType(item.progress.contentType)
            is ContinueWatchingItem.NextUp -> item.info.isMovie
        }
        if (item.shufflePlayback || isMovie) shownIds += item.contentId()
    }
    val added = cards.filter { shownIds.add(it.info.contentId) }
    if (added.isEmpty()) return state
    return state.copy(upcomingItems = (state.upcomingItems + added).sortedBySoonestRelease())
}

/** Remembers the last merge, so an unrelated change to the home state doesn't build the row again. */
internal class LibraryUpcomingOverlay {
    private var source: HomeUiState? = null
    private var cards: List<ContinueWatchingItem.NextUp>? = null
    private var sortMode: ContinueWatchingSortMode? = null
    private var upcoming: List<ContinueWatchingItem> = emptyList()

    fun apply(
        state: HomeUiState,
        cards: List<ContinueWatchingItem.NextUp>,
        sortMode: ContinueWatchingSortMode
    ): HomeUiState {
        val last = source
        val unchanged = last != null &&
            last.continueWatchingItems === state.continueWatchingItems &&
            last.nextUpItems === state.nextUpItems &&
            last.upcomingItems === state.upcomingItems &&
            last.continueWatchingEnabled == state.continueWatchingEnabled &&
            this.cards === cards &&
            this.sortMode == sortMode
        if (!unchanged) {
            source = state
            this.cards = cards
            this.sortMode = sortMode
            upcoming = applyLibraryUpcoming(state, cards, sortMode).upcomingItems
        }
        return if (upcoming === state.upcomingItems) state else state.copy(upcomingItems = upcoming)
    }
}

private fun HomeViewModel.libraryUpcomingCandidatesFlow(): Flow<List<LibraryEntry>> = combine(
    libraryRepository.libraryItems,
    watchProgressRepository.observeWatchedMovieIds().onStart { emit(emptySet()) },
    layoutPreferenceDataStore.showUnairedNextUp,
    layoutPreferenceDataStore.continueWatchingSortMode
) { library, watchedMovieIds, showUnaired, sortMode ->
    if (!showUnaired || sortMode != ContinueWatchingSortMode.SPLIT_UPCOMING) {
        emptyList()
    } else {
        libraryUpcomingCandidates(
            library = library,
            watchedMovieIds = watchedMovieIds,
            isDropped = watchProgressRepository::isDroppedShow,
            currentYear = Year.now().value
        )
    }
}.distinctUntilChanged().flowOn(Dispatchers.Default)

@OptIn(ExperimentalCoroutinesApi::class)
internal fun HomeViewModel.libraryUpcomingCardsFlow(): Flow<List<ContinueWatchingItem.NextUp>> = combine(
    libraryUpcomingCandidatesFlow(),
    libraryUpcomingTitles,
    traktSettingsDataStore.dismissedNextUpKeys,
    libraryPremiereRecompute
) { candidates, checked, dismissed, _ ->
    candidates.mapNotNull { checked[it.id] } to dismissed
}.transformLatest { (titles, dismissed) ->
    while (true) {
        val nowMs = System.currentTimeMillis()
        emit(libraryUpcomingCards(titles, nowMs, dismissed, ::formatEpisodeAirDateLabel))
        val nextMs = titles.asSequence()
            .flatMap { it.releases.asSequence() }
            .mapNotNull { releaseMs(it.released) }
            .filter { it > nowMs }
            .minOrNull()
            ?: break
        delay((nextMs - nowMs + CW_RELEASE_REFRESH_MARGIN_MS).coerceAtMost(CW_RELEASE_REFRESH_MAX_WAIT_MS))
    }
}.onStart { emit(emptyList()) }.distinctUntilChanged().flowOn(Dispatchers.Default)

/** Looks up what is still to be released of library titles once Continue Watching shows, and when they are due. */
internal fun HomeViewModel.observeLibraryUpcoming() {
    viewModelScope.launch {
        combine(profileManager.activeProfileId, libraryUpcomingReset) { profileId, _ -> profileId }.collectLatest { profileId ->
            libraryUpcomingTitles.value = emptyMap()
            libraryUpcomingTitles.value = withContext(Dispatchers.IO) { loadLibraryUpcoming(profileId) }
            initialCwResolved.first { it }
            delay(UPCOMING_START_DELAY_MS)
            val failedAtMs = HashMap<String, Long>()
            // Also follows coming back to Home, so titles are checked again when they are due.
            combine(libraryUpcomingCandidatesFlow(), libraryPremiereRecompute) { candidates, _ -> candidates }
                .collectLatest { candidates -> checkLibraryUpcoming(profileId, candidates, failedAtMs) }
        }
    }
}

/**
 * Follows the Upcoming row's cache being cleared in the settings: deletes the artwork it shows, then looks
 * its titles up again past the metadata cache, so new episode thumbnails are picked up.
 */
internal suspend fun HomeViewModel.reloadUpcomingRow() {
    val state = uiState.value
    val posterPattern = patternForScreen(
        state.customPosterUrlPattern,
        CustomPosterScreen.CONTINUE_WATCHING,
        state.customPosterEnabledScreens
    )
    val shown = (state.upcomingItems + state.upcomingItems.withCustomPosterUrls(posterPattern))
        .filterIsInstance<ContinueWatchingItem.NextUp>()
    val titles = libraryUpcomingTitles.value.values.filter { it.releases.isNotEmpty() }
    val imageUrls = buildSet<String?> {
        shown.forEach { item ->
            add(item.info.thumbnail)
            add(item.info.poster)
            add(item.info.backdrop)
            add(item.info.logo)
            add(item.customLandscapePoster)
            add(item.originalPoster)
        }
        titles.forEach { title ->
            add(title.poster)
            add(title.background)
            add(title.landscapePoster)
            add(title.logo)
            title.releases.forEach { add(it.thumbnail) }
        }
    }.filterNotNull().filter { it.isNotBlank() }

    // The built-in AIOMetadata addon keeps its providers' responses itself.
    AioMetadataEngine.clearCaches()
    metaRepository.refetchMeta(
        shown.mapTo(HashSet()) { it.info.contentId } + titles.map { it.contentId }
    )
    brokenImageUrls.removeAll(imageUrls.toSet())
    ImageCache.remove(imageUrls, appContext)
    clearAllCwInMemoryCaches()
    libraryUpcomingReset.update { it + 1 }
}

private suspend fun HomeViewModel.checkLibraryUpcoming(
    profileId: Int,
    candidates: List<LibraryEntry>,
    failedAtMs: MutableMap<String, Long>
) {
    val nowMs = System.currentTimeMillis()
    val checked = libraryUpcomingTitles.value
    val due = candidates.filter { entry ->
        val lastCheck = checked[entry.id]?.takeIf { it.lookupVersion == UPCOMING_LOOKUP_VERSION }?.checkedAtMs
        val lastFailure = failedAtMs[entry.id]
        (lastCheck == null || nowMs - lastCheck >= UPCOMING_RECHECK_MS) &&
            (lastFailure == null || nowMs - lastFailure >= UPCOMING_FAILURE_RETRY_MS)
    }
    if (due.isEmpty()) return
    val candidateIds = candidates.mapTo(HashSet()) { it.id }
    due.chunked(UPCOMING_FETCH_BATCH).forEach { batch ->
        val results = coroutineScope {
            batch.map { entry -> async(Dispatchers.IO) { entry to lookUpLibraryUpcoming(entry) } }.awaitAll()
        }
        results.forEach { (entry, title) ->
            if (title == null) failedAtMs[entry.id] = nowMs else failedAtMs.remove(entry.id)
        }
        val found = results.mapNotNull { it.second }
        if (found.isEmpty()) return@forEach
        libraryUpcomingTitles.update { current ->
            current.filterKeys { it in candidateIds } + found.associateBy { it.contentId }
        }
        val titles = libraryUpcomingTitles.value.values.toList()
        withContext(Dispatchers.IO) { saveLibraryUpcoming(profileId, titles) }
    }
}

private suspend fun HomeViewModel.lookUpLibraryUpcoming(entry: LibraryEntry): LibraryUpcomingTitle? {
    val result = try {
        withTimeoutOrNull(UPCOMING_FETCH_TIMEOUT_MS) {
            metaRepository.getMetaFromAllAddons(type = entry.type, id = entry.id)
                .first { it !is NetworkResult.Loading }
        }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Exception) {
        Log.w(HomeViewModel.TAG, "Upcoming lookup for ${entry.id} failed", error)
        null
    }
    val meta = (result as? NetworkResult.Success)?.data ?: return null
    val nowMs = System.currentTimeMillis()
    val title = LibraryUpcomingTitle(
        contentId = entry.id,
        contentType = entry.type,
        name = entry.name.ifBlank { meta.name },
        checkedAtMs = nowMs,
        lookupVersion = UPCOMING_LOOKUP_VERSION
    )
    val releases = upcomingReleasesOf(entry, meta, nowMs)
    if (releases.isEmpty()) return title
    return title.copy(
        poster = entry.poster ?: meta.poster,
        background = entry.background ?: meta.backdropUrl,
        landscapePoster = (entry.landscapePoster ?: meta.landscapePoster)?.takeIf { it.isNotBlank() },
        logo = entry.logo ?: meta.logo,
        releases = releases
    )
}

private fun HomeViewModel.libraryUpcomingFile(profileId: Int): File =
    cwEnrichmentCache.libraryUpcomingFile(profileId)

private fun HomeViewModel.loadLibraryUpcoming(profileId: Int): Map<String, LibraryUpcomingTitle> = try {
    val file = libraryUpcomingFile(profileId)
    if (!file.exists()) {
        emptyMap()
    } else {
        Gson().fromJson(file.readText(), Array<LibraryUpcomingTitle>::class.java)
            .orEmpty()
            .associateBy { it.contentId }
    }
} catch (error: Exception) {
    Log.w(HomeViewModel.TAG, "Failed to read library upcoming cache", error)
    emptyMap()
}

private fun HomeViewModel.saveLibraryUpcoming(profileId: Int, titles: List<LibraryUpcomingTitle>) {
    try {
        val file = libraryUpcomingFile(profileId)
        val temp = File(file.path + ".tmp")
        temp.writeText(Gson().toJson(titles.toTypedArray()))
        if (!temp.renameTo(file)) temp.delete()
    } catch (error: Exception) {
        Log.w(HomeViewModel.TAG, "Failed to write library upcoming cache", error)
    }
}
