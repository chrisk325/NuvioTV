package com.nuvio.tv.ui.screens.home

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.simkl.SimklListStatus
import com.nuvio.tv.data.simkl.simklLibraryStatusDefinitions
import com.nuvio.tv.domain.model.ContinueWatchingSortMode
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.WatchProgress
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
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.time.LocalDate
import java.time.Year

private const val PREMIERE_DAY_MS = 24 * 3_600_000L
internal const val PREMIERE_LEAD_MS = 7 * PREMIERE_DAY_MS
internal const val PREMIERE_WINDOW_MS = 60 * PREMIERE_DAY_MS
internal const val MAX_LIBRARY_PREMIERE_CANDIDATES = 50
private const val PREMIERE_REFRESH_DELAY_MS = 5_000L
private const val PREMIERE_REFRESH_TTL_MS = 15 * 60_000L
private const val PREMIERE_FETCH_CONCURRENCY = 4

private val YEAR_PATTERN = Regex("\\d{4}")
private val simklStatusByListKey = simklLibraryStatusDefinitions.associate { it.key to it.status }

/** The first episode of a never watched library series, as found in its metadata. */
internal data class LibraryPremiereEpisode(
    val videoId: String,
    val title: String?,
    val thumbnail: String?,
    val released: String?
)

/** A never watched library series and its premiere; [premiere] is null when its metadata has no S1E1. */
internal data class LibraryPremiereSeries(
    val contentId: String,
    val contentType: String,
    val name: String,
    val poster: String?,
    val background: String?,
    val logo: String?,
    val premiere: LibraryPremiereEpisode?,
    val checkedAtMs: Long
)

internal fun libraryPremiereCandidates(
    library: List<LibraryEntry>,
    progressContentIds: Set<String>,
    watchedEpisodes: Map<String, Set<Pair<Int, Int>>>,
    siblings: Map<String, Set<String>>,
    isDropped: (String) -> Boolean,
    currentYear: Int,
    limit: Int = MAX_LIBRARY_PREMIERE_CANDIDATES
): List<LibraryEntry> = library.asSequence()
    .filter { entry ->
        (entry.type.equals("series", ignoreCase = true) || entry.type.equals("tv", ignoreCase = true)) &&
            entry.id.isNotBlank() &&
            !ServerItemRef.isServerId(entry.id)
    }
    .filter { entry -> releaseStartYear(entry.releaseInfo)?.let { it >= currentYear - 1 } ?: true }
    .filterNot { entry ->
        val ids = siblings[entry.id].orEmpty() + entry.id
        ids.any { id -> id in progressContentIds || watchedEpisodes[id].orEmpty().isNotEmpty() }
    }
    .filterNot { entry -> isDropped(entry.id) || entry.isPausedOrDropped() }
    .distinctBy { it.id }
    .sortedByDescending { it.listedAt }
    .take(limit)
    .toList()

internal fun releaseStartYear(releaseInfo: String?): Int? =
    releaseInfo?.let { YEAR_PATTERN.find(it)?.value?.toIntOrNull() }

private fun LibraryEntry.isPausedOrDropped(): Boolean {
    val status = listKeys.firstNotNullOfOrNull(simklStatusByListKey::get)
    return status == SimklListStatus.DROPPED || status == SimklListStatus.ON_HOLD
}

/** Whether [series] should be looked up again: never checked, or its premiere is still ahead or recent. */
internal fun needsPremiereCheck(series: LibraryPremiereSeries?, nowMs: Long): Boolean {
    if (series == null) return true
    val premiere = series.premiere ?: return true
    val releasedAt = parseEpisodeReleaseInstant(premiere.released)?.toEpochMilli() ?: return true
    return releasedAt > nowMs - PREMIERE_WINDOW_MS
}

internal fun libraryPremiereCards(
    series: List<LibraryPremiereSeries>,
    nowMs: Long,
    dismissedNextUpKeys: Set<String>,
    showUnairedNextUp: Boolean,
    formatAirDate: (LocalDate) -> String
): List<ContinueWatchingItem.NextUp> = series.mapNotNull { entry ->
    val premiere = entry.premiere ?: return@mapNotNull null
    val releasedAt = parseEpisodeReleaseInstant(premiere.released)?.toEpochMilli() ?: return@mapNotNull null
    val hasAired = releasedAt <= nowMs
    val inWindow = if (hasAired) {
        nowMs - releasedAt <= PREMIERE_WINDOW_MS
    } else {
        showUnairedNextUp && releasedAt - nowMs <= PREMIERE_LEAD_MS
    }
    if (!inWindow) return@mapNotNull null
    if (nextUpDismissKey(entry.contentId, 1, 0) in dismissedNextUpKeys) return@mapNotNull null
    ContinueWatchingItem.NextUp(
        NextUpInfo(
            contentId = entry.contentId,
            contentType = entry.contentType,
            name = entry.name,
            poster = entry.poster,
            backdrop = entry.background,
            logo = entry.logo,
            videoId = premiere.videoId,
            season = 1,
            episode = 1,
            episodeTitle = premiere.title,
            thumbnail = premiere.thumbnail,
            released = premiere.released,
            hasAired = hasAired,
            airDateLabel = if (hasAired) null else parseEpisodeReleaseLocalDate(premiere.released)?.let(formatAirDate),
            lastWatched = 0L,
            sortTimestamp = if (hasAired) releasedAt else 0L,
            releaseTimestamp = releasedAt,
            isReleaseAlert = hasAired,
            isPremiere = true,
            seedSeason = 1,
            seedEpisode = 0
        )
    )
}

internal fun nextLibraryPremiereChangeMs(series: List<LibraryPremiereSeries>, nowMs: Long): Long? =
    series.asSequence()
        .mapNotNull { entry -> entry.premiere?.released?.let(::parseEpisodeReleaseInstant)?.toEpochMilli() }
        .flatMap { releasedAt -> sequenceOf(releasedAt - PREMIERE_LEAD_MS, releasedAt, releasedAt + PREMIERE_WINDOW_MS) }
        .filter { it > nowMs }
        .minOrNull()

/** Adds premiere cards to the Continue Watching rows, for series not already shown there. */
internal fun applyLibraryPremieres(
    state: HomeUiState,
    premieres: List<ContinueWatchingItem.NextUp>,
    sortMode: ContinueWatchingSortMode,
    separateNextUp: Boolean
): HomeUiState {
    if (premieres.isEmpty() || !state.continueWatchingEnabled) return state
    val shown = state.allContinueWatchingItems
    val shownIds = shown.mapTo(HashSet()) { it.contentId() }
    val added = premieres.filter { it.info.contentId !in shownIds }
    if (added.isEmpty()) return state
    val rows = splitContinueWatchingRows(sortContinueWatchingItems(shown + added, sortMode), sortMode, separateNextUp)
    return state.withContinueWatchingRows(rows)
}

/** Remembers the last merge, so an unrelated change to the home state doesn't sort the rows again. */
internal class LibraryPremiereOverlay {
    private var shownMain: List<ContinueWatchingItem>? = null
    private var shownNextUp: List<ContinueWatchingItem>? = null
    private var shownUpcoming: List<ContinueWatchingItem>? = null
    private var premieres: List<ContinueWatchingItem.NextUp>? = null
    private var sortMode: ContinueWatchingSortMode? = null
    private var separateNextUp: Boolean? = null
    private var enabled = false
    private var merged: HomeUiState? = null

    fun apply(
        state: HomeUiState,
        premieres: List<ContinueWatchingItem.NextUp>,
        sortMode: ContinueWatchingSortMode,
        separateNextUp: Boolean
    ): HomeUiState {
        val unchanged = state.continueWatchingItems === shownMain &&
            state.nextUpItems === shownNextUp &&
            state.upcomingItems === shownUpcoming &&
            premieres === this.premieres &&
            sortMode == this.sortMode &&
            separateNextUp == this.separateNextUp &&
            state.continueWatchingEnabled == enabled
        if (!unchanged) {
            shownMain = state.continueWatchingItems
            shownNextUp = state.nextUpItems
            shownUpcoming = state.upcomingItems
            this.premieres = premieres
            this.sortMode = sortMode
            this.separateNextUp = separateNextUp
            enabled = state.continueWatchingEnabled
            merged = applyLibraryPremieres(state, premieres, sortMode, separateNextUp).takeIf { it !== state }
        }
        val rows = merged ?: return state
        return state.copy(
            continueWatchingItems = rows.continueWatchingItems,
            nextUpItems = rows.nextUpItems,
            upcomingItems = rows.upcomingItems
        )
    }
}

/** Never watched library series that may have a premiere to show, newest library additions first. */
internal fun HomeViewModel.libraryPremiereCandidatesFlow(): Flow<List<LibraryEntry>> = combine(
    libraryRepository.libraryItems,
    watchProgressRepository.allProgress
        .map { progress -> progress.mapTo(HashSet()) { it.contentId } }
        .distinctUntilChanged()
) { library, progressContentIds ->
    libraryPremiereCandidates(
        library = library,
        progressContentIds = progressContentIds,
        watchedEpisodes = watchProgressRepository.getWatchedShowEpisodes(),
        siblings = watchProgressRepository.getShowIdSiblings(),
        isDropped = watchProgressRepository::isDroppedShow,
        currentYear = Year.now().value
    )
}.distinctUntilChanged()

@OptIn(ExperimentalCoroutinesApi::class)
internal fun HomeViewModel.libraryPremiereCardsFlow(): Flow<List<ContinueWatchingItem.NextUp>> = combine(
    combine(libraryPremiereCandidatesFlow(), libraryPremiereSeries) { candidates, checked ->
        candidates.mapNotNull { checked[it.id] }
    }.distinctUntilChanged(),
    traktSettingsDataStore.dismissedNextUpKeys,
    layoutPreferenceDataStore.showUnairedNextUp,
    libraryPremiereRecompute
) { series, dismissed, showUnaired, _ ->
    Triple(series, dismissed, showUnaired)
}.transformLatest { (series, dismissed, showUnaired) ->
    fun cards() = libraryPremiereCards(
        series, System.currentTimeMillis(), dismissed, showUnaired, ::formatEpisodeAirDateLabel
    )
    emit(cards())
    while (true) {
        val nowMs = System.currentTimeMillis()
        val nextMs = nextLibraryPremiereChangeMs(series, nowMs) ?: break
        val waitMs = nextMs - nowMs + CW_RELEASE_REFRESH_MARGIN_MS
        if (waitMs > CW_RELEASE_REFRESH_MAX_WAIT_MS) {
            delay(CW_RELEASE_REFRESH_MAX_WAIT_MS)
            continue
        }
        delay(waitMs)
        emit(cards())
    }
}.distinctUntilChanged().flowOn(Dispatchers.Default)

/**
 * Looks up the premieres of never watched library series once Continue Watching first shows, and again for
 * series added to the library later. Only series not checked yet, or whose premiere is ahead or recent, are
 * looked up.
 */
internal fun HomeViewModel.observeLibraryPremiereRefresh() {
    viewModelScope.launch {
        initialCwResolved.first { it }
        delay(PREMIERE_REFRESH_DELAY_MS)
        // Also follows the checked series, so clearing them (cache clear, profile switch) looks them up again.
        combine(libraryPremiereCandidatesFlow(), libraryPremiereSeries) { candidates, checked ->
            candidates.filter { it.id !in checked }
        }.distinctUntilChanged().collectLatest { unchecked ->
            if (unchecked.isEmpty()) return@collectLatest
            if (lastLibraryPremiereRefreshAtMs == 0L) lastLibraryPremiereRefreshAtMs = SystemClock.elapsedRealtime()
            checkLibraryPremieres(unchecked, forceFresh = false)
        }
    }
}

/** On coming back to Home: recomputes the cards, and checks the schedules again when they are due. */
internal fun HomeViewModel.refreshLibraryPremieresIfStale() {
    libraryPremiereRecompute.value++
    val nowMs = SystemClock.elapsedRealtime()
    if (lastLibraryPremiereRefreshAtMs == 0L || nowMs - lastLibraryPremiereRefreshAtMs < PREMIERE_REFRESH_TTL_MS) return
    lastLibraryPremiereRefreshAtMs = nowMs
    viewModelScope.launch {
        val wallNowMs = System.currentTimeMillis()
        val checked = libraryPremiereSeries.value
        val due = libraryPremiereCandidatesFlow().first().filter { entry ->
            val series = checked[entry.id]
            needsPremiereCheck(series, wallNowMs) &&
                (series == null || wallNowMs - series.checkedAtMs >= PREMIERE_REFRESH_TTL_MS)
        }
        if (due.isNotEmpty()) checkLibraryPremieres(due, forceFresh = true)
    }
}

private suspend fun HomeViewModel.checkLibraryPremieres(entries: List<LibraryEntry>, forceFresh: Boolean) {
    val permits = Semaphore(PREMIERE_FETCH_CONCURRENCY)
    val results = coroutineScope {
        entries.map { entry ->
            async(Dispatchers.IO) {
                permits.withPermit {
                    try {
                        checkLibraryPremiere(entry, forceFresh)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (error: Exception) {
                        Log.w(HomeViewModel.TAG, "Premiere check for ${entry.id} failed", error)
                        null
                    }
                }
            }
        }.awaitAll().filterNotNull()
    }
    if (results.isEmpty()) return
    libraryPremiereSeries.update { current -> current + results.associateBy { it.contentId } }
}

private suspend fun HomeViewModel.checkLibraryPremiere(entry: LibraryEntry, forceFresh: Boolean): LibraryPremiereSeries? {
    if (forceFresh) {
        synchronized(cwMetaCache) {
            listOf(entry.type, "series", "tv").distinct().forEach { type -> cwMetaCache.remove("$type:${entry.id}") }
        }
    }
    val meta = resolveCwMeta(
        WatchProgress(
            contentId = entry.id,
            contentType = entry.type,
            name = entry.name,
            poster = entry.poster,
            backdrop = entry.background,
            logo = entry.logo,
            videoId = entry.id,
            season = null,
            episode = null,
            episodeTitle = null,
            position = 0L,
            duration = 0L,
            lastWatched = 0L
        )
    ) ?: return null
    val premiere = meta.videos.firstOrNull { it.season == 1 && it.episode == 1 }
    return LibraryPremiereSeries(
        contentId = entry.id,
        contentType = entry.type,
        name = entry.name.ifBlank { meta.name },
        poster = entry.poster ?: meta.poster,
        background = entry.background ?: meta.backdropUrl,
        logo = entry.logo ?: meta.logo,
        premiere = premiere?.let { video ->
            LibraryPremiereEpisode(
                videoId = video.id,
                title = video.title,
                thumbnail = video.thumbnail,
                released = video.released
            )
        },
        checkedAtMs = System.currentTimeMillis()
    )
}
