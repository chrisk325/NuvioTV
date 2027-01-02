package com.nuvio.tv.ui.screens.home

import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.ui.glass.glassSource
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.screens.home.cinema.*
import androidx.compose.ui.platform.LocalConfiguration

import androidx.activity.compose.BackHandler
import com.nuvio.tv.LocalContentFocusRequester
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.ui.graphics.graphicsLayer
import com.nuvio.tv.core.cache.posterCacheTarget
import com.nuvio.tv.core.player.LocalBackgroundTrailerController
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.platform.LocalDensity
import com.nuvio.tv.ui.util.dpadVerticalFastScroll
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import androidx.compose.runtime.saveable.mapSaver
import com.nuvio.tv.ui.util.asStable
import androidx.compose.ui.unit.dp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.Collection
import com.nuvio.tv.domain.model.CollectionFolder
import com.nuvio.tv.domain.model.legacyKey
import com.nuvio.tv.domain.model.stableItemKeys
import com.nuvio.tv.domain.model.stableKey
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.Alignment
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.components.CollectionRowSection
import com.nuvio.tv.ui.components.ContinueWatchingSection
import com.nuvio.tv.ui.components.LocalLandscapePosterMode
import com.nuvio.tv.core.poster.withCustomPosterUrls
import com.nuvio.tv.domain.model.ContinueWatchingCardStyle
import com.nuvio.tv.ui.components.HeroCarousel
import com.nuvio.tv.ui.components.HeroCarouselBackdrop
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.LocalStartupSplashEnabled
import com.nuvio.tv.ui.components.PosterCardStyle
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.MaterialTheme
import com.nuvio.tv.R
import androidx.compose.foundation.background

private class FocusSnapshot(
    var rowIndex: Int,
    var itemIndex: Int,
    var rowKey: String? = null
)

private const val CLASSIC_CATALOG_POSTER_SCALE = 1.35f
private const val CLASSIC_SECONDARY_ROW_POSTER_SCALE = 1.2f
private val CLASSIC_ROW_HEADER_FOCUS_INSET = 85.dp
private val CLASSIC_IMMERSIVE_FADE_DISTANCE = 180.dp
/** How much of the screen below the hero shows the first row. */
private val CINEMA_ROWS_PEEK = 85.dp
/** How far the page moves when the first row takes over from the hero. */
private val CINEMA_HERO_TRAVEL = 277.dp

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
fun ClassicHomeContent(
    /** Draws the Cinema look on the same rows, focus and loading logic. */
    cinema: Boolean = false,
    onHeroPlay: (MetaPreview) -> Unit = {},
    onHeroToggleLibrary: (MetaPreview) -> Unit = {},
    uiState: HomeUiState,
    posterCardStyle: PosterCardStyle,
    focusState: HomeScreenFocusState,
    trailerPreviewUrls: Map<String, String>,
    trailerPreviewAudioUrls: Map<String, String>,
    onNavigateToDetail: (String, String, String) -> Unit,
    onContinueWatchingClick: (ContinueWatchingItem) -> Unit,
    onContinueWatchingPlay: (ContinueWatchingItem) -> Unit = onContinueWatchingClick,
    onContinueWatchingStartFromBeginning: (ContinueWatchingItem) -> Unit = {},
    onContinueWatchingPlayManually: (ContinueWatchingItem) -> Unit = {},
    showContinueWatchingManualPlayOption: Boolean = false,
    onNavigateToCatalogSeeAll: (String, String, String) -> Unit,
    onNavigateToFolderDetail: (String, String) -> Unit = { _, _ -> },
    onRemoveContinueWatching: (String, Int?, Int?, Boolean) -> Unit,
    onMarkContinueWatchingWatched: (ContinueWatchingItem) -> Unit = {},
    isCatalogItemWatched: (MetaPreview) -> Boolean = { false },
    onCatalogItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    onRequestTrailerPreview: (MetaPreview) -> Unit,
    onRequestHeroTrailerPreview: (MetaPreview) -> Unit = {},
    onItemFocus: (MetaPreview) -> Unit = {},
    catalogSeeAllLabel: String? = null,
    onSaveFocusState: (Int, Int, String?, Map<String, String>, Map<String, Int>, Map<String, RowScrollAnchor>, Int, Int) -> Unit,
    onFocusedRowKeyChanged: (String?) -> Unit = {},
    scrollToTopTrigger: Int = 0,
    onRequestLazyCatalogLoad: (String) -> Unit = {},
    /** [name] heads the page: the genre itself, or the mood it stands for. */
    onOpenGenre: (genre: String, name: String, colour: Int) -> Unit = { _, _, _ -> },
    onOpenAddon: (addonBaseUrl: String, name: String) -> Unit = { _, _ -> },
    onOpenAddons: () -> Unit = {},
    onOpenCollection: (String, String, String, Int) -> Unit = { _, _, _, _ -> },
    onOpenMovies: () -> Unit = {}
) {
    val leanHome = cinema && com.nuvio.tv.ui.theme.CinemaDevice.isLowEnd(androidx.compose.ui.platform.LocalContext.current)
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val density = LocalDensity.current
    val classicCatalogPosterCardStyle = remember(posterCardStyle, cinema) {
        if (cinema) posterCardStyle else posterCardStyle.copy(
            width = posterCardStyle.width * CLASSIC_CATALOG_POSTER_SCALE,
            height = posterCardStyle.height * CLASSIC_CATALOG_POSTER_SCALE
        )
    }
    val classicSecondaryPosterCardStyle = remember(posterCardStyle) {
        posterCardStyle.copy(
            width = posterCardStyle.width * CLASSIC_SECONDARY_ROW_POSTER_SCALE,
            height = posterCardStyle.height * CLASSIC_SECONDARY_ROW_POSTER_SCALE
        )
    }
    val classicLandscapeCatalogWidth = classicCatalogPosterCardStyle.height
    val classicLandscapeCatalogHeight = classicLandscapeCatalogWidth / (16f / 9f)
    val globalLandscape = LocalLandscapePosterMode.current
    val cinemaLandscapeCw = cinema && uiState.continueWatchingCardStyle == ContinueWatchingCardStyle.CARD
    val classicContinueWatchingCardWidth = remember(classicCatalogPosterCardStyle, classicSecondaryPosterCardStyle, uiState.continueWatchingCardStyle, globalLandscape) {
        if (cinemaLandscapeCw) CinemaTokens.ContinueWatchingWidth else when (uiState.continueWatchingCardStyle) {
            ContinueWatchingCardStyle.POSTER -> if (globalLandscape) classicLandscapeCatalogWidth else classicCatalogPosterCardStyle.width
            ContinueWatchingCardStyle.WIDE -> if (globalLandscape) classicLandscapeCatalogWidth else classicSecondaryPosterCardStyle.width * 2.5f
            ContinueWatchingCardStyle.CARD -> if (globalLandscape) classicLandscapeCatalogWidth else classicSecondaryPosterCardStyle.width * (16f / 9f)
        }
    }
    val classicContinueWatchingImageHeight = remember(classicCatalogPosterCardStyle, classicSecondaryPosterCardStyle, uiState.continueWatchingCardStyle, globalLandscape) {
        if (cinemaLandscapeCw) CinemaTokens.ContinueWatchingHeight else when (uiState.continueWatchingCardStyle) {
            ContinueWatchingCardStyle.POSTER -> if (globalLandscape) classicLandscapeCatalogHeight else classicCatalogPosterCardStyle.height
            ContinueWatchingCardStyle.WIDE -> if (globalLandscape) classicLandscapeCatalogHeight else classicSecondaryPosterCardStyle.width * 2.5f * 0.4f
            ContinueWatchingCardStyle.CARD -> if (globalLandscape) classicLandscapeCatalogHeight else classicSecondaryPosterCardStyle.width
        }
    }
    // Match catalog poster label style so CW poster titles look the same as catalog ones.
    val classicPosterTitleStyle = if (uiState.continueWatchingCardStyle == ContinueWatchingCardStyle.POSTER) {
        MaterialTheme.typography.titleMedium
    } else {
        null
    }

    // Cache window: rows ahead of the viewport are composed in idle frame time (their nested
    // LazyRows prefetch the cards the previous rows showed), and rows just scrolled past stay
    // composed, so a new row never has to be built inside the frame it appears in.
    val scope = rememberCoroutineScope()
    val columnListState = com.nuvio.tv.ui.components.rememberRowsListState(
        initialFirstVisibleItemIndex = focusState.verticalScrollIndex,
        initialFirstVisibleItemScrollOffset = focusState.verticalScrollOffset
    )
    val verticalBringIntoViewSpec = remember(density, defaultBringIntoViewSpec, columnListState, cinema) {
        val topInsetPx = with(density) { CLASSIC_ROW_HEADER_FOCUS_INSET.toPx() }
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        object : BringIntoViewSpec {
            override val scrollAnimationSpec: AnimationSpec<Float> =
                if (cinema) CinemaTokens.homeFollow else defaultBringIntoViewSpec.scrollAnimationSpec

            override fun calculateScrollDistance(
                offset: Float,
                size: Float,
                containerSize: Float
            ): Float {
                val distance = if (cinema) {
                    if (columnListState.firstVisibleItemIndex == 0 && offset <= 0f && size > containerSize * 0.75f) {
                        offset
                    } else {
                        offset + size / 2 - cinemaRestingCentre(size / density.density) * density.density
                    }
                } else {
                    offset - topInsetPx
                }
                if (kotlin.math.abs(distance) < 1f) return 0f
                if (distance < 0f && !columnListState.canScrollBackward) return 0f
                return distance
            }
        }
    }

    // Scroll to top when triggered from sidebar Home button.
    LaunchedEffect(scrollToTopTrigger) {
        if (scrollToTopTrigger > 0) {
            columnListState.scrollToItem(0, 0)
        }
    }

    LaunchedEffect(focusState.verticalScrollIndex, focusState.verticalScrollOffset) {
        val targetIndex = focusState.verticalScrollIndex
        val targetOffset = focusState.verticalScrollOffset
        if (columnListState.firstVisibleItemIndex == targetIndex &&
            columnListState.firstVisibleItemScrollOffset == targetOffset
        ) {
            return@LaunchedEffect
        }
        if (targetIndex > 0 || targetOffset > 0) {
            columnListState.scrollToItem(
                targetIndex,
                targetOffset
            )
        }
    }

    val currentFocusSnapshot = remember {
        FocusSnapshot(
            rowIndex = focusState.focusedRowIndex,
            itemIndex = focusState.focusedItemIndex,
            rowKey = focusState.focusedRowKey
        )
    }

    // Store scroll state for each row to persist position during recycling
    // Back must restore the precise shelf offset before the title shrinks into its poster.
    val rowStates = rememberSaveable(
        saver = mapSaver<MutableMap<String, LazyListState>>(
            save = { rows -> rows.mapValues { (_, state) ->
                intArrayOf(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset)
            } },
            restore = { rows -> rows.mapValuesTo(mutableMapOf()) { (_, value) ->
                val position = value as IntArray
                com.nuvio.tv.ui.components.NuvioLazyCaching.cardRowState(position[0], position[1])
            } }
        )
    ) { mutableMapOf<String, LazyListState>() }
    val rowFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val rowFocusedItemIndex = remember { mutableMapOf<String, Int>() }
    // Item keys of each row as they were when its focused index was last recorded, so the index
    // can be relocated when a refresh shifts the row instead of pointing at a new card.
    val previousRowItemKeys = remember { mutableMapOf<String, List<String>>() }
    val cwItemFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val upcomingItemFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val nextUpItemFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }
    val cwRowFocusRequester = remember { FocusRequester() }
    val upcomingRowFocusRequester = remember { FocusRequester() }
    val nextUpRowFocusRequester = remember { FocusRequester() }
    // Saveable so the rows come back where they were left after navigating away and
    // returning. The restorer picks the first visible card when the remembered one is
    // off screen, so the scroll has to survive too, not just the index.
    val cwListState = com.nuvio.tv.ui.components.rememberCardRowState()
    val upcomingListState = com.nuvio.tv.ui.components.rememberCardRowState()
    val nextUpListState = com.nuvio.tv.ui.components.rememberCardRowState()
    val lastFocusedCwIndex = rememberSaveable { mutableIntStateOf(-1) }
    val lastFocusedUpcomingIndex = rememberSaveable { mutableIntStateOf(-1) }
    val lastFocusedNextUpIndex = rememberSaveable { mutableIntStateOf(-1) }

    // Improved Back navigation: when focused item is not the first in a row,
    // scroll the row to the start and focus the first item instead of opening the sidebar.
    // Disabled when content doesn't have focus (e.g. sidebar is open).
    val contentHasFocus = remember { mutableStateOf(false) }
    val cwFocusedIndex = remember { mutableIntStateOf(-1) }
    // Observable version of currentFocusSnapshot.rowKey/itemIndex so BackHandler
    // tracks row/item focus via derivedStateOf without recomposing ClassicHomeContent.
    val activeRowKeyState = remember { mutableStateOf<String?>(null) }
    val activeRowItemIndexState = remember { mutableIntStateOf(0) }
    val cwPendingScrollToStart = remember { mutableIntStateOf(0) }
    val upcomingPendingScrollToStart = remember { mutableIntStateOf(0) }
    val nextUpPendingScrollToStart = remember { mutableIntStateOf(0) }
    val backToRowStartEnabled by remember {
        derivedStateOf {
            if (!contentHasFocus.value) return@derivedStateOf false
            val rowKey = activeRowKeyState.value ?: return@derivedStateOf false
            val isCwRow = rowKey == "continue_watching" || rowKey == "next_up_section" || rowKey == "upcoming_section"
            val itemIndex = if (isCwRow) cwFocusedIndex.intValue else activeRowItemIndexState.intValue
            itemIndex > 0
        }
    }
    BackHandler(enabled = backToRowStartEnabled) {
        val rowKey = activeRowKeyState.value ?: return@BackHandler
        val isCw = rowKey == "continue_watching"
        val isNextUp = rowKey == "next_up_section"
        val isUpcoming = rowKey == "upcoming_section"
        if (isCw || isNextUp || isUpcoming) {
            cwFocusedIndex.intValue = 0
            currentFocusSnapshot.itemIndex = 0
            when {
                isCw -> cwPendingScrollToStart.intValue++
                isNextUp -> nextUpPendingScrollToStart.intValue++
                else -> upcomingPendingScrollToStart.intValue++
            }
        } else {
            val listState = rowStates[rowKey]
            rowFocusedItemIndex[rowKey] = 0
            activeRowItemIndexState.intValue = 0
            currentFocusSnapshot.itemIndex = 0
            scope.launch {
                listState?.scrollToItem(0, 0)
                rowFocusRequesters[rowKey]?.let { runCatching { it.requestFocus() } }
            }
        }
    }

    var restoringFocus by remember { mutableStateOf(focusState.hasSavedFocus) }
    val heroFocusRequester = remember { FocusRequester() }
    val shouldRequestInitialFocus = remember(focusState) {
        !focusState.hasSavedFocus &&
            focusState.verticalScrollIndex == 0 &&
            focusState.verticalScrollOffset == 0
    }
    val visibleHomeRows = remember(uiState.homeRows, uiState.catalogRows) {
        if (uiState.homeRows.isNotEmpty()) {
            uiState.homeRows
        } else {
            uiState.catalogRows.filter { it.items.isNotEmpty() }.map { HomeRow.Catalog(it) }
        }
    }
    // Keys follow the row rather than its position: a catalog loading in or an empty one dropping
    // out no longer re-keys, and so rebuilds, every row below it.
    val lazyHomeRowKeys = remember(visibleHomeRows) {
        com.nuvio.tv.ui.components.uniqueRowKeys(
            visibleHomeRows.map { row ->
                when (row) {
                    is HomeRow.Catalog -> row.row.stableKey()
                    is HomeRow.CollectionRow -> "collection_${row.collection.id}"
                    is HomeRow.PlaceholderCatalog -> row.stableCatalogKey
                }
            }
        )
    }
    val visibleRowKeys = remember(visibleHomeRows) {
        visibleHomeRows.mapTo(mutableSetOf()) { row ->
            when (row) {
                is HomeRow.Catalog -> row.row.stableKey()
                is HomeRow.CollectionRow -> "collection_${row.collection.id}"
                is HomeRow.PlaceholderCatalog -> row.stableCatalogKey
            }
        }
    }

    val extraRowKeys = remember { CinemaExtraRow.entries.map { it.key } }
    LaunchedEffect(visibleRowKeys) {
        val kept = visibleRowKeys + extraRowKeys
        rowStates.keys.retainAll(kept)
        rowFocusRequesters.keys.retainAll(kept)
    }
    val cinemaKinds = remember(cinema, visibleHomeRows) {
        if (cinema) cinemaRowKinds(visibleHomeRows) else emptyList()
    }

    DisposableEffect(Unit) {
        onDispose {
            onSaveFocusState(
                columnListState.firstVisibleItemIndex,
                columnListState.firstVisibleItemScrollOffset,
                currentFocusSnapshot.rowKey,
                emptyMap(), // Classic doesn't use ID-based restoration for inner rows yet
                focusState.catalogRowScrollStates + rowStates.mapValues { it.value.firstVisibleItemIndex },
                focusState.catalogRowScrollAnchors + rowStates.mapValues { RowScrollAnchor("", it.value.firstVisibleItemScrollOffset) },
                currentFocusSnapshot.rowIndex,
                currentFocusSnapshot.itemIndex
            )
        }
    }

    val heroVisible = uiState.heroSectionEnabled && uiState.heroItems.isNotEmpty()

    val heroExpected = uiState.heroSectionEnabled
    val heroResolved = !heroExpected || heroVisible
    var heroDeferTimedOut by remember { mutableStateOf(false) }
    LaunchedEffect(shouldRequestInitialFocus, heroExpected) {
        if (!shouldRequestInitialFocus || !heroExpected) return@LaunchedEffect
        delay(2000)
        heroDeferTimedOut = true
    }
    val deferContentFocus = shouldRequestInitialFocus && !heroResolved && !heroDeferTimedOut

    LaunchedEffect(shouldRequestInitialFocus, heroVisible) {
        if (!shouldRequestInitialFocus || !heroVisible) return@LaunchedEffect
        columnListState.scrollToItem(0)
        repeat(8) {
            withFrameNanos { }
            val focused = runCatching { heroFocusRequester.requestFocus(); true }
                .getOrDefault(false)
            if (focused) return@LaunchedEffect
        }
    }

    val shouldRestoreHeroFocus = restoringFocus && heroVisible &&
        focusState.focusedRowKey == "hero_carousel"
    LaunchedEffect(shouldRestoreHeroFocus) {
        if (!shouldRestoreHeroFocus) return@LaunchedEffect
        columnListState.scrollToItem(0)
        repeat(8) {
            withFrameNanos { }
            val focused = runCatching { heroFocusRequester.requestFocus(); true }
                .getOrDefault(false)
            if (focused) {
                restoringFocus = false
                return@LaunchedEffect
            }
        }
    }

    val contentFocusRequester = LocalContentFocusRequester.current

    // Surfaced from [Modifier.dpadVerticalFastScroll] so cards inside the
    // LazyColumn can hide their focus chrome while the list is being dragged
    // by a held DPAD_UP / DPAD_DOWN (see [LocalFastScrollActive] below).
    val isFastScrollingState = remember { mutableStateOf(false) }
    var isFastScrolling by isFastScrollingState

    // Stabilize map references to avoid recomposing every row when a single trailer URL changes.
    val stableTrailerPreviewUrls = remember { androidx.compose.runtime.mutableStateOf(trailerPreviewUrls) }
        .apply { value = trailerPreviewUrls }
    val stableTrailerPreviewAudioUrls = remember { androidx.compose.runtime.mutableStateOf(trailerPreviewAudioUrls) }
        .apply { value = trailerPreviewAudioUrls }
    var focusedArtwork by remember { mutableStateOf<ClassicFocusArtwork?>(null) }
    var activeHeroItem by remember(uiState.heroItems.firstOrNull()?.id) {
        mutableStateOf(uiState.heroItems.firstOrNull())
    }
    val savedHeroIndex = rememberSaveable { mutableIntStateOf(0) }
    val latestOnItemFocus by rememberUpdatedState(onItemFocus)
    val latestOnRequestTrailerPreview by rememberUpdatedState(onRequestTrailerPreview)

    // Track focused catalog item for trailer preview requests (mirrors ModernHomeContent behavior).
    var focusedCatalogItem by remember { mutableStateOf<MetaPreview?>(null) }
    LaunchedEffect(uiState.focusedPosterBackdropTrailerEnabled) {
        if (!uiState.focusedPosterBackdropTrailerEnabled) return@LaunchedEffect
        snapshotFlow { focusedCatalogItem }.collectLatest { item ->
            if (item == null) return@collectLatest
            if (stableTrailerPreviewUrls.value.containsKey(item.id)) return@collectLatest
            delay(150)
            if (focusedCatalogItem?.id != item.id) return@collectLatest
            latestOnRequestTrailerPreview(item)
        }
    }

    // Do not launch metadata requests for every poster passed on a held D-pad, nor publish their
    // results into the page while the rows are still moving.
    val settledItem = remember { mutableStateOf<MetaPreview?>(null) }
    LaunchedEffect(cinema, columnListState) {
        if (cinema) snapshotFlow { settledItem.value }.collectLatest { item ->
            if (item != null) {
                delay(220)
                snapshotFlow { columnListState.isScrollInProgress }.first { !it }
                latestOnItemFocus(item)
            }
        }
    }
    val handleMetaFocus: (MetaPreview) -> Unit = remember(cinema, uiState.classicFocusGradientEnabled, uiState.focusedPosterBackdropExpandEnabled, uiState.focusedPosterBackdropTrailerEnabled, globalLandscape) {
        { item ->
            if (uiState.classicFocusGradientEnabled) {
                focusedArtwork = item.toClassicFocusArtwork(uiState.focusedPosterBackdropExpandEnabled, useLandscape = globalLandscape)
            }
            if (uiState.focusedPosterBackdropTrailerEnabled) {
                focusedCatalogItem = item
            }
            if (cinema) settledItem.value = item else latestOnItemFocus(item)
        }
    }

    val handleHeroFocus: (MetaPreview) -> Unit = remember(uiState.classicFocusGradientEnabled) {
        { item ->
            settledItem.value = null
            currentFocusSnapshot.rowIndex = -2
            currentFocusSnapshot.itemIndex = 0
            currentFocusSnapshot.rowKey = "hero_carousel"
            activeRowKeyState.value = null
            if (uiState.classicFocusGradientEnabled) {
                focusedArtwork = null
            }
            latestOnItemFocus(item)
        }
    }

    LaunchedEffect(uiState.classicFocusGradientEnabled) {
        if (!uiState.classicFocusGradientEnabled) {
            focusedArtwork = null
        }
    }

    if (deferContentFocus) {
        // When the startup splash is active it already shows a spinner,
        // so skip the redundant loading indicator underneath.
        if (!LocalStartupSplashEnabled.current) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
        }
        return
    }

    // Lazy catalog loading: trigger load when rows approach visibility
    val latestOnRequestLazyCatalogLoad = rememberUpdatedState(onRequestLazyCatalogLoad)
    val latestVisibleHomeRows = rememberUpdatedState(visibleHomeRows)
    val latestHomeRowKeys = rememberUpdatedState(lazyHomeRowKeys)
    LaunchedEffect(columnListState) {
        val prefetchAhead = HOME_LAZY_ROWS_AHEAD
        snapshotFlow {
            val info = columnListState.layoutInfo
            val firstVisible = info.visibleItemsInfo.firstOrNull()?.index ?: -1
            val lastVisible = info.visibleItemsInfo.lastOrNull()?.index ?: -1
            firstVisible to lastVisible
        }.collectLatest { (firstVisible, lastVisible) ->
            if (lastVisible < 0) return@collectLatest
            // Debounce: restarts on every new emission during rapid scroll.
            // Only fires when visible indices stabilize for 240ms.
            delay(240)
            val rows = latestVisibleHomeRows.value
            if (cinema) {
                // Other rows sit between the catalogues here, so find them by key, not by position.
                val onScreen = columnListState.layoutInfo.visibleItemsInfo.mapTo(HashSet()) { it.key }
                val shown = rows.indices.filter { latestHomeRowKeys.value.getOrElse(it) { "" } in onScreen }
                val first = shown.firstOrNull() ?: 0
                val last = shown.lastOrNull() ?: 0
                for (rowIdx in first..last + prefetchAhead) {
                    val row = (rows.getOrNull(rowIdx) as? HomeRow.Catalog)?.row ?: continue
                    if (row.isLoading && row.items.firstOrNull()?.id?.startsWith("__placeholder_") == true) {
                        latestOnRequestLazyCatalogLoad.value(row.legacyKey())
                    }
                }
                return@collectLatest
            }
            // Offset for hero + CW sections that precede homeRows in LazyColumn
            val heroOffset = if (uiState.heroSectionEnabled && uiState.heroItems.isNotEmpty()) 1 else 0
            val cwOffset = if (!uiState.continueWatchingEnabled) 0 else listOf(
                uiState.continueWatchingItems,
                uiState.nextUpItems,
                uiState.upcomingItems
            ).count { it.isNotEmpty() }
            val rowsOffset = heroOffset + cwOffset
            for (idx in firstVisible.coerceAtLeast(0)..(lastVisible + prefetchAhead)) {
                val rowIdx = idx - rowsOffset
                val row = rows.getOrNull(rowIdx) ?: continue
                if (row is HomeRow.Catalog && row.row.isLoading &&
                    row.row.items.firstOrNull()?.id?.startsWith("__placeholder_") == true
                ) {
                    val key = row.row.legacyKey()
                    latestOnRequestLazyCatalogLoad.value(key)
                }
            }
        }
    }

    val upcomingRowPositions = remember(lazyHomeRowKeys) {
        lazyHomeRowKeys.withIndex().associate { (index, key) -> key to index }
    }
    val alwaysBackdropWithLogo = com.nuvio.tv.ui.components.LocalAlwaysBackdropWithLogo.current
    com.nuvio.tv.core.cache.UpcomingRowsPosterDownloadEffect(
        rows = remember(visibleHomeRows, cinemaKinds) {
            visibleHomeRows.mapIndexed { index, homeRow -> homeRow to cinemaKinds.getOrNull(index) }
        },
        // The Cinema cards read the app's own image cache.
        cardsUsePosterCache = !cinema && com.nuvio.tv.core.cache.LocalUsePosterCache.current,
        lastVisibleRow = {
            columnListState.layoutInfo.visibleItemsInfo.asReversed()
                .firstNotNullOfOrNull { upcomingRowPositions[it.key] } ?: -1
        }
    ) { (homeRow, kind), count ->
        val items = (homeRow as? HomeRow.Catalog)?.row?.items.orEmpty()
        items.take(count).mapNotNull { item ->
            if (kind != null) cinemaPosterTarget(item, kind)
            else item.posterCacheTarget(globalLandscape, alwaysBackdropWithLogo)
        }
    }

    val isVerticalScrollingState = remember(columnListState) {
        derivedStateOf { columnListState.isScrollInProgress }
    }
    val immersiveFadeDistancePx = remember(density) {
        with(density) { CLASSIC_IMMERSIVE_FADE_DISTANCE.toPx() }
    }
    val immersiveBackdropAlpha = remember(columnListState, immersiveFadeDistancePx) {
        derivedStateOf {
            if (columnListState.firstVisibleItemIndex > 0) {
                0f
            } else {
                1f - (columnListState.firstVisibleItemScrollOffset / immersiveFadeDistancePx)
                    .coerceIn(0f, 1f)
            }
        }
    }
    val catalogFocusBackdropVisible = remember(immersiveBackdropAlpha) {
        derivedStateOf { immersiveBackdropAlpha.value <= 0f }
    }
    val immersiveBackdropVisible = remember(immersiveBackdropAlpha) {
        derivedStateOf { immersiveBackdropAlpha.value > 0f }
    }
    val backgroundColor = if (cinema) CinemaTokens.Page else NuvioTheme.colors.Background
    val cinemaHeroHeight = LocalConfiguration.current.screenHeightDp.dp - CINEMA_ROWS_PEEK
    // 0 with the hero in view, 1 once the first row has taken over. Read only while drawing.
    val cinemaHeroFraction = remember(columnListState, density, cinemaHeroHeight) {
        val travelPx = with(density) { CINEMA_HERO_TRAVEL.toPx() }
        derivedStateOf {
            // Past 1 the picture keeps going until it is off the screen.
            if (columnListState.firstVisibleItemIndex > 0) {
                2f
            } else {
                (columnListState.firstVisibleItemScrollOffset / travelPx).coerceIn(0f, 2f)
            }
        }
    }
    if (cinema) {
        // The place label belongs to the top of the page.
        val place = LocalCinemaPlace.current
        LaunchedEffect(place, heroVisible) {
            snapshotFlow {
                columnListState.firstVisibleItemIndex > 0 ||
                    with(density) { columnListState.firstVisibleItemScrollOffset > 40.dp.toPx() }
            }.collect { place.hidden = it }
        }
        DisposableEffect(place) { onDispose { place.hidden = false } }
    }
    val cinemaExtras = if (cinema) {
        androidx.hilt.navigation.compose.hiltViewModel<CinemaHomeExtrasViewModel>()
            .extras.collectAsStateWithLifecycle().value
    } else {
        null
    }
    val cinemaTopics = if (cinema) rememberCinemaTopics(visibleHomeRows).value else null
    val catalogRowContent: @Composable (Int, HomeRow) -> Unit = { index, homeRow ->
            when (homeRow) {
                is HomeRow.Catalog -> {
                    val catalogRow = homeRow.row
                    val catalogKey = remember(catalogRow) { catalogRow.stableKey() }
                    val currentItemKeys = remember(catalogRow) { catalogRow.stableItemKeys() }
                    rowFocusedItemIndex[catalogKey]?.let { storedIdx ->
                        previousRowItemKeys[catalogKey]
                            ?.getOrNull(storedIdx)
                            ?.let { currentItemKeys.indexOf(it) }
                            ?.takeIf { it >= 0 && it != storedIdx }
                            ?.let { relocatedIdx ->
                                rowFocusedItemIndex[catalogKey] = relocatedIdx
                                androidx.compose.runtime.snapshots.Snapshot.withoutReadObservation {
                                    if (activeRowKeyState.value == catalogKey) {
                                        activeRowItemIndexState.intValue = relocatedIdx
                                        currentFocusSnapshot.itemIndex = relocatedIdx
                                    }
                                }
                            }
                    }
                    previousRowItemKeys[catalogKey] = currentItemKeys
                    // Match by saved row key first, fall back to index
                    val shouldRestoreFocus = restoringFocus &&
                        (currentFocusSnapshot.rowKey == catalogKey || index == focusState.focusedRowIndex)
                    val shouldInitialFocusFirstCatalogRow =
                        shouldRequestInitialFocus &&
                            !heroVisible &&
                            (!uiState.continueWatchingEnabled || uiState.primaryContinueWatchingItems.isEmpty()) &&
                            index == 0
                    val focusedItemIndex = when {
                        shouldRestoreFocus -> focusState.focusedItemIndex
                        shouldInitialFocusFirstCatalogRow -> 0
                        else -> -1
                    }

                    val listState = rowStates.getOrPut(catalogKey) {
                        com.nuvio.tv.ui.components.NuvioLazyCaching.cardRowState(
                            firstVisibleItemIndex = focusState.catalogRowScrollStates[catalogKey] ?: 0,
                            firstVisibleItemScrollOffset = focusState.catalogRowScrollAnchors[catalogKey]?.offset ?: 0
                        )
                    }
                    val rowFocusRequester = rowFocusRequesters.getOrPut(catalogKey) { FocusRequester() }

                    val kind = cinemaKinds.getOrNull(index)
                    val shownRow = remember(catalogRow, kind) {
                        // A ranking stops at ten.
                        if (kind == CinemaRowKind.NUMBERED && catalogRow.items.size > 10) {
                            catalogRow.copy(items = catalogRow.items.take(10))
                        } else {
                            catalogRow
                        }
                    }
                    CatalogRowSection(
                        cinemaKind = kind,
                        feeds = com.nuvio.tv.ui.screens.detail.LocalCinemaFeeds.current.takeIf { kind != CinemaRowKind.NUMBERED },
                        modifier = if (cinema) Modifier.padding(bottom = CinemaRowGap) else Modifier,
                        showSeeAll = if (cinema) catalogRow.hasMore || catalogRow.items.size > shownRow.items.size
                        else catalogRow.hasMore || catalogRow.items.size >= 15,
                        catalogRow = shownRow,
                        posterCardStyle = classicCatalogPosterCardStyle,
                        showPosterLabels = uiState.posterLabelsEnabled,
                        showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                        showAddonName = uiState.catalogAddonNameEnabled,
                        showCatalogTypeSuffix = uiState.catalogTypeSuffixEnabled,
                        focusedPosterBackdropExpandEnabled = uiState.focusedPosterBackdropExpandEnabled,
                        focusedPosterBackdropExpandDelaySeconds = uiState.focusedPosterBackdropExpandDelaySeconds,
                        focusedPosterBackdropTrailerEnabled = uiState.focusedPosterBackdropTrailerEnabled,
                        focusedPosterBackdropTrailerMuted = uiState.focusedPosterBackdropTrailerMuted,
                        trailerPreviewUrls = stableTrailerPreviewUrls.value,
                        trailerPreviewAudioUrls = stableTrailerPreviewAudioUrls.value,
                        onRequestTrailerPreview = onRequestTrailerPreview,
                        onItemFocus = handleMetaFocus,
                        isItemWatched = isCatalogItemWatched,
                        onItemLongPress = onCatalogItemLongPress,
                        seeAllLabel = catalogSeeAllLabel,
                        onItemClick = { id, type, addonBaseUrl ->
                            onNavigateToDetail(id, type, addonBaseUrl)
                        },
                        onSeeAll = {
                            onNavigateToCatalogSeeAll(
                                catalogRow.catalogId,
                                catalogRow.addonId,
                                catalogRow.apiType
                            )
                        },
                        rowFocusRequester = rowFocusRequester,
                        listState = listState,
                        enableRowFocusRestorer = true,
                        focusedItemIndex = focusedItemIndex,
                        restorerFocusedIndex = rowFocusedItemIndex[catalogKey] ?: focusedItemIndex,
                        onItemFocused = { itemIndex ->
                            if (!shouldRestoreFocus || itemIndex == focusedItemIndex) {
                                if (restoringFocus) restoringFocus = false
                                currentFocusSnapshot.rowIndex = index
                                currentFocusSnapshot.itemIndex = itemIndex
                                currentFocusSnapshot.rowKey = catalogKey
                                activeRowKeyState.value = catalogKey
                                activeRowItemIndexState.intValue = itemIndex
                                onFocusedRowKeyChanged(catalogKey)
                                rowFocusedItemIndex[catalogKey] = itemIndex
                            }
                        }
                    )
                }

                is HomeRow.CollectionRow -> {
                    val collectionKey = "collection_${homeRow.collection.id}"
                    // Match by saved row key first, fall back to index
                    val shouldRestoreCollectionFocus = restoringFocus &&
                        (currentFocusSnapshot.rowKey == collectionKey || index == focusState.focusedRowIndex)
                    val collectionFocusedItemIndex = if (shouldRestoreCollectionFocus) {
                        focusState.focusedItemIndex
                    } else {
                        -1
                    }
                    val listState = rowStates.getOrPut(collectionKey) {
                        com.nuvio.tv.ui.components.NuvioLazyCaching.cardRowState(
                            firstVisibleItemIndex = focusState.catalogRowScrollStates[collectionKey] ?: 0,
                            firstVisibleItemScrollOffset = focusState.catalogRowScrollAnchors[collectionKey]?.offset ?: 0
                        )
                    }

                    CollectionRowSection(
                        modifier = if (cinema) Modifier.padding(bottom = CinemaRowGap) else Modifier,
                        collection = homeRow.collection,
                        onFolderClick = onNavigateToFolderDetail,
                        listState = listState,
                        posterCardStyle = if (cinema) posterCardStyle else classicSecondaryPosterCardStyle,
                        focusedItemIndex = collectionFocusedItemIndex,
                        rowFocusRequester = rowFocusRequesters.getOrPut(collectionKey) { FocusRequester() },
                        onItemFocused = { itemIndex ->
                            if (restoringFocus) restoringFocus = false
                            currentFocusSnapshot.rowIndex = index
                            currentFocusSnapshot.itemIndex = itemIndex
                            currentFocusSnapshot.rowKey = collectionKey
                            activeRowKeyState.value = collectionKey
                            activeRowItemIndexState.intValue = itemIndex
                            onFocusedRowKeyChanged(null)
                            rowFocusedItemIndex[collectionKey] = itemIndex
                            if (uiState.classicFocusGradientEnabled) {
                                focusedArtwork = homeRow.collection.folders.getOrNull(itemIndex)
                                    ?.toClassicFocusArtwork(uiState.focusedPosterBackdropExpandEnabled)
                            }
                        }
                    )
                }

                is HomeRow.PlaceholderCatalog -> { }
            }
    }
    val heroPosters = remember(visibleHomeRows) { if (cinema) bannerPosters(visibleHomeRows) else emptyList() }
    val catalogs = remember(visibleHomeRows) { visibleHomeRows.mapNotNull { (it as? HomeRow.Catalog)?.row } }
    val extraRowContent: @Composable (CinemaExtraRow) -> Unit = { extra ->
        val restoring = restoringFocus && focusState.focusedRowKey == extra.key
        val focusHere: (Int) -> Unit = { itemIndex ->
            if (restoringFocus) restoringFocus = false
            currentFocusSnapshot.rowIndex = -3
            currentFocusSnapshot.itemIndex = itemIndex
            currentFocusSnapshot.rowKey = extra.key
            activeRowKeyState.value = extra.key
            activeRowItemIndexState.intValue = itemIndex
            onFocusedRowKeyChanged(null)
        }
        val requester = rowFocusRequesters.getOrPut(extra.key) { FocusRequester() }
        val anchor = CinemaRowAnchor(
            listState = rowStates.getOrPut(extra.key) {
                com.nuvio.tv.ui.components.NuvioLazyCaching.cardRowState(
                    firstVisibleItemIndex = focusState.catalogRowScrollStates[extra.key] ?: 0,
                    firstVisibleItemScrollOffset = focusState.catalogRowScrollAnchors[extra.key]?.offset ?: 0
                )
            },
            focusRequester = requester,
            focusIndex = if (restoring) focusState.focusedItemIndex else -1,
            onItemFocused = focusHere
        )
        when (extra) {
            CinemaExtraRow.BANNER -> {
                LaunchedEffect(restoring) {
                    if (!restoring) return@LaunchedEffect
                    repeat(6) {
                        withFrameNanos { }
                        if (runCatching { requester.requestFocus() }.getOrDefault(false)) return@LaunchedEffect
                    }
                }
                CinemaMoviesBanner(heroPosters, requester, { focusHere(0) }, onOpenMovies)
            }
            CinemaExtraRow.MOODS -> {
                val context = androidx.compose.ui.platform.LocalContext.current
                CinemaMoodsRow(cinemaTopics?.moods.orEmpty(), posterCardStyle, anchor) {
                    onOpenGenre(it.genre, context.getString(it.name), 2)
                }
            }
            CinemaExtraRow.GENRES -> {
                val context = androidx.compose.ui.platform.LocalContext.current
                val genres = cinemaTopics?.genres.orEmpty()
                CinemaGenresRow(genres, posterCardStyle, anchor) {
                    onOpenGenre(it.genre, com.nuvio.tv.ui.util.localizedGenreLabel(context, it.genre), genres.indexOf(it))
                }
            }
            CinemaExtraRow.COLLECTIONS -> CinemaCollectionsRow(catalogs, posterCardStyle, anchor) { row, colour ->
                onOpenCollection(row.catalogId, row.addonId, row.apiType, colour)
            }
            CinemaExtraRow.LIBRARY, CinemaExtraRow.TRAILERS -> CinemaMediaRow(
                trailers = extra == CinemaExtraRow.TRAILERS,
                items = if (extra == CinemaExtraRow.TRAILERS) cinemaTopics?.trailers.orEmpty() else cinemaExtras?.library.orEmpty(),
                style = posterCardStyle,
                anchor = anchor,
                isWatched = isCatalogItemWatched,
                onClick = {
                    com.nuvio.tv.ui.screens.detail.CinemaShelf.set(
                        if (extra == CinemaExtraRow.TRAILERS) cinemaTopics?.trailers.orEmpty() else cinemaExtras?.library.orEmpty(),
                        null
                    )
                    onNavigateToDetail(it.id, it.apiType, it.sourceAddonBaseUrl.orEmpty())
                },
                onHold = { onCatalogItemLongPress(it, it.sourceAddonBaseUrl.orEmpty()) },
                onFocusItem = handleMetaFocus
            )
            CinemaExtraRow.RECENT -> CinemaRecentRow(cinemaExtras?.recent.orEmpty(), anchor) {
                com.nuvio.tv.ui.screens.detail.CinemaShelf.setWatched(cinemaExtras?.recent.orEmpty().map { recent -> recent.item })
                onNavigateToDetail(it.contentId, it.contentType, it.addonBaseUrl.orEmpty())
            }
        }
    }
    val buttonBackdrop = com.nuvio.tv.ui.components.rememberButtonBackdrop(cinema && heroVisible)
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides verticalBringIntoViewSpec,
        LocalFastScrollActive provides isFastScrollingState,
        LocalVerticalRowsScrolling provides isVerticalScrollingState
    ) {
    val trailers = LocalBackgroundTrailerController.current
    val preview = cinema && heroVisible && trailers?.isRenderingFor(CINEMA_PREVIEW_OWNER) == true
    val artOpacity = animateFloatAsState(
        if (preview) 0f else 1f, tween(if (preview) 500 else 0), label = "previewArtwork"
    )
    Box(
        modifier = Modifier.fillMaxSize().drawBehind { drawRect(backgroundColor, alpha = artOpacity.value) }
    ) {
    if (heroVisible && cinema) {
        val latestHeroItems by rememberUpdatedState(uiState.heroItems)
        CinemaHeroBackdrop(
            modifier = Modifier.graphicsLayer { alpha = artOpacity.value }
                .then(if (buttonBackdrop != null && !preview) Modifier.glassSource(buttonBackdrop) else Modifier),
            activeItem = { activeHeroItem },
            nextItem = {
                val heroItems = latestHeroItems
                val index = heroItems.indexOfFirst { it.id == activeHeroItem?.id }
                if (index >= 0 && heroItems.size > 1) heroItems[(index + 1) % heroItems.size] else null
            },
            scrollFraction = cinemaHeroFraction
        )
    } else if (heroVisible) {
        ClassicImmersiveHeroBackdrop(
            activeHeroItemProvider = { activeHeroItem },
            immersiveBackdropVisible = immersiveBackdropVisible
        )
    }
    if (!cinema) Box(
        modifier = Modifier
            .fillMaxSize()
            .drawBehind {
                val coverAlpha = 1f - immersiveBackdropAlpha.value
                if (coverAlpha > 0f && coverAlpha < 1f) {
                    drawRect(color = backgroundColor, alpha = coverAlpha)
                }
            }
    )
    ClassicFocusGradientBackdrop(
        artworkProvider = { focusedArtwork },
        enabled = !leanHome && uiState.classicFocusGradientEnabled,
        visibleProvider = { catalogFocusBackdropVisible.value },
        updatesPausedProvider = { isVerticalScrollingState.value },
        modifier = Modifier.fillMaxSize()
    )
    LazyColumn(
        state = columnListState,
        modifier = Modifier
            .fillMaxSize()
            .onFocusChanged { contentHasFocus.value = it.hasFocus }
            .focusRequester(contentFocusRequester)
            .focusRestorer()
            .then(if (cinema) Modifier.dpadRepeatThrottle() else Modifier.dpadVerticalFastScroll(
                scrollableState = columnListState,
                onFastScrollingChanged = { isFastScrolling = it },
                resolveVerticalLanding = { sign ->
                    // Pick the item currently occupying the leading edge of
                    // the viewport, then map its LazyColumn key back to the
                    // matching FocusRequester. Hero has its own requester;
                    // row items carry requesters in [rowFocusRequesters].
                    // Continue Watching is a full-width section with no direct
                    // requester, so if it ends up at the edge we fall through
                    // to the nearest requester-bearing neighbour instead of
                    // dropping focus.
                    val layoutInfo = columnListState.layoutInfo
                    val visibleItems = layoutInfo.visibleItemsInfo
                    val lastIdx = layoutInfo.totalItemsCount - 1
                    val viewportEnd = layoutInfo.viewportEndOffset
                    val lastItemAtBottom = lastIdx >= 0 &&
                        visibleItems.lastOrNull { it.index == lastIdx }?.let {
                            it.offset + it.size <= viewportEnd
                        } == true
                    val upwardTopItem = if (sign < 0) {
                        visibleItems.firstOrNull()?.takeIf {
                            it.offset > -it.size / 2
                        }
                    } else null
                    val target = when {
                        lastItemAtBottom -> visibleItems.lastOrNull { it.index == lastIdx }
                        upwardTopItem != null -> upwardTopItem
                        else ->
                            visibleItems.firstOrNull { it.offset >= 0 }
                                ?: visibleItems.firstOrNull()
                    }
                    fun requesterForKey(k: String?): FocusRequester? = when {
                        k == null -> null
                        k == "hero_carousel" -> heroFocusRequester
                        rowFocusRequesters.containsKey(k) -> rowFocusRequesters[k]
                        else -> {
                            val baseKey = k.substringBeforeLast('_')
                            rowFocusRequesters[baseKey]
                        }
                    }
                    val requester = if (target == null) null
                    else requesterForKey(target.key as? String)
                        ?: visibleItems.firstNotNullOfOrNull { requesterForKey(it.key as? String) }

                    requester?.let { req ->
                        scope.launch {
                            repeat(6) {
                                val ok = runCatching { req.requestFocus(FocusDirection.Enter) }
                                    .getOrDefault(false)
                                if (ok) return@launch
                                withFrameNanos { }
                            }
                        }
                    }
                    null // Classic uses imperative requestFocus
                },
            )),
        contentPadding = PaddingValues(
            top = if (heroVisible) NuvioTheme.spacing.none else if (cinema) 80.dp else NuvioTheme.spacing.xl,
            bottom = if (cinema) 5.dp else NuvioTheme.spacing.xl
        ),
        // Cinema rows end with their own gap.
        verticalArrangement = Arrangement.spacedBy(if (cinema) NuvioTheme.spacing.none else NuvioTheme.spacing.xxl)
    ) {
        if (heroVisible) {
            item(key = "hero_carousel", contentType = "hero") {
                if (cinema) {
                    CompositionLocalProvider(com.nuvio.tv.ui.components.LocalButtonBackdrop provides buttonBackdrop?.takeUnless { preview || isVerticalScrollingState.value }) {
                    CinemaHero(
                        items = uiState.heroItems.asStable(),
                        height = cinemaHeroHeight,
                        initialActiveIndex = savedHeroIndex.intValue,
                        showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                        isInLibrary = { item ->
                            uiState.posterLibraryMembership[homeItemStatusKey(item.id, item.apiType)] == true
                        },
                        scrollFraction = cinemaHeroFraction,
                        tmdbTrailersEnabled = uiState.tmdbTrailersEnabled,
                        trailerPreviewUrls = stableTrailerPreviewUrls.value,
                        trailerPreviewAudioUrls = stableTrailerPreviewAudioUrls.value,
                        onRequestTrailerPreview = onRequestHeroTrailerPreview,
                        onPlay = onHeroPlay,
                        onToggleLibrary = onHeroToggleLibrary,
                        onOpenDetails = { item ->
                            // Left and Right on the page go through the hero's titles, and the page
                            // blends out of the hero's picture instead of fading in after it.
                            com.nuvio.tv.ui.screens.detail.CinemaShelf.set(uiState.heroItems, null)
                            com.nuvio.tv.ui.navigation.HeroExpand.launch(item.id, item.backdropUrl)
                            onNavigateToDetail(item.id, item.apiType, "")
                        },
                        onItemFocus = handleHeroFocus,
                        onActiveItemChanged = { item ->
                            activeHeroItem = item
                            val idx = uiState.heroItems.indexOfFirst { it.id == item.id }
                            if (idx >= 0) savedHeroIndex.intValue = idx
                        },
                        onFocusChanged = {},
                        focusRequester = heroFocusRequester
                    )
                    }
                } else HeroCarousel(
                    items = uiState.heroItems.asStable(),
                    focusRequester = if (shouldRequestInitialFocus || shouldRestoreHeroFocus) heroFocusRequester else null,
                    showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                    mdbListShowOnHero = uiState.mdbListShowOnHero,
                    mdbListRatingOrder = uiState.mdbListRatingOrder,
                    descriptionAutoScrollEnabled = uiState.heroDescriptionAutoScrollEnabled,
                    onActiveItemChanged = { item ->
                        activeHeroItem = item
                        val idx = uiState.heroItems.indexOfFirst { it.id == item.id }
                        if (idx >= 0) savedHeroIndex.intValue = idx
                    },
                    showBackdrop = false,
                    onItemFocus = handleHeroFocus,
                    initialActiveIndex = savedHeroIndex.intValue,
                    onItemClick = { item ->
                        com.nuvio.tv.ui.screens.detail.CinemaShelf.set(uiState.heroItems, null)
                        onNavigateToDetail(
                            item.id,
                            item.apiType,
                            ""
                        )
                    }
                )
            }
        }

        if (uiState.continueWatchingEnabled && uiState.continueWatchingItems.isNotEmpty()) {
            item(key = "continue_watching", contentType = "continue_watching") {
                LaunchedEffect(cwPendingScrollToStart.intValue) {
                    if (cwPendingScrollToStart.intValue > 0) {
                        cwListState.scrollToItem(0, 0)
                        cwRowFocusRequester.let { runCatching { it.requestFocus() } }
                        cwPendingScrollToStart.intValue = 0
                    }
                }
                ContinueWatchingSection(
                    modifier = if (cinema) Modifier.padding(bottom = CinemaRowGap) else Modifier,
                    items = remember(
                        uiState.continueWatchingItems,
                        uiState.customPosterUrlPattern,
                        uiState.customPosterEnabledScreens,
                    ) {
                        uiState.continueWatchingItems.withCustomPosterUrls(
                            com.nuvio.tv.core.poster.patternForScreen(uiState.customPosterUrlPattern, com.nuvio.tv.core.poster.CustomPosterScreen.CONTINUE_WATCHING, uiState.customPosterEnabledScreens)
                        )
                    },
                    onItemClick = { item ->
                        onContinueWatchingClick(item)
                    },
                    onPlayItem = onContinueWatchingPlay,
                    onStartFromBeginning = onContinueWatchingStartFromBeginning,
                    showManualPlayOption = showContinueWatchingManualPlayOption,
                    onPlayManually = onContinueWatchingPlayManually,
                    onDetailsClick = { item ->
                        com.nuvio.tv.ui.screens.detail.CinemaShelf.setWatching(uiState.continueWatchingItems)
                        onNavigateToDetail(
                            when (item) {
                                is ContinueWatchingItem.InProgress -> item.progress.contentId
                                is ContinueWatchingItem.NextUp -> item.info.contentId
                            },
                            when (item) {
                                is ContinueWatchingItem.InProgress -> item.progress.contentType
                                is ContinueWatchingItem.NextUp -> item.info.contentType
                            },
                            ""
                        )
                    },
                    onMarkWatched = onMarkContinueWatchingWatched,
                    onRemoveItem = { item ->
                        val contentId = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.contentId
                            is ContinueWatchingItem.NextUp -> item.info.contentId
                        }
                        val season = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.season
                            is ContinueWatchingItem.NextUp -> item.info.seedSeason
                        }
                        val episode = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.episode
                            is ContinueWatchingItem.NextUp -> item.info.seedEpisode
                        }
                        val isNextUp = item is ContinueWatchingItem.NextUp
                        onRemoveContinueWatching(contentId, season, episode, isNextUp)
                    },
                    focusedItemIndex = when {
                        focusState.hasSavedFocus && focusState.focusedRowIndex == -1 -> focusState.focusedItemIndex
                        shouldRequestInitialFocus && !heroVisible -> 0
                        else -> -1
                    },
                    onItemFocused = { itemIndex ->
                        currentFocusSnapshot.rowIndex = -1
                        currentFocusSnapshot.itemIndex = itemIndex
                        currentFocusSnapshot.rowKey = "continue_watching"
                        activeRowKeyState.value = "continue_watching"
                        cwFocusedIndex.intValue = itemIndex
                        onFocusedRowKeyChanged(null)
                        if (uiState.classicFocusGradientEnabled) {
                            focusedArtwork = uiState.continueWatchingItems.getOrNull(itemIndex)
                                ?.toClassicFocusArtwork(uiState.focusedPosterBackdropExpandEnabled)
                        }
                    },
                    blurUnwatchedEpisodes = uiState.blurUnwatchedEpisodes,
                    useEpisodeThumbnails = uiState.useEpisodeThumbnailsInCw,
                    focusRequesters = cwItemFocusRequesters,
                    rowFocusRequester = cwRowFocusRequester,
                    lastFocusedIndexState = lastFocusedCwIndex,
                    cardWidth = classicContinueWatchingCardWidth,
                    imageHeight = classicContinueWatchingImageHeight,
                    cardStyle = uiState.continueWatchingCardStyle,
                    cornerRadius = posterCardStyle.cornerRadius,
                    posterTitleOverride = classicPosterTitleStyle,
                    listState = cwListState
                )
            }
        }

        if (uiState.continueWatchingEnabled && uiState.nextUpItems.isNotEmpty()) {
            item(key = "next_up_section", contentType = "next_up_section") {
                LaunchedEffect(nextUpPendingScrollToStart.intValue) {
                    if (nextUpPendingScrollToStart.intValue > 0) {
                        nextUpListState.scrollToItem(0, 0)
                        nextUpRowFocusRequester.let { runCatching { it.requestFocus() } }
                        nextUpPendingScrollToStart.intValue = 0
                    }
                }
                ContinueWatchingSection(
                    items = remember(
                        uiState.nextUpItems,
                        uiState.customPosterUrlPattern,
                        uiState.customPosterEnabledScreens,
                    ) {
                        uiState.nextUpItems.withCustomPosterUrls(
                            com.nuvio.tv.core.poster.patternForScreen(uiState.customPosterUrlPattern, com.nuvio.tv.core.poster.CustomPosterScreen.CONTINUE_WATCHING, uiState.customPosterEnabledScreens)
                        )
                    },
                    title = stringResource(R.string.next_up_section_title),
                    onItemClick = { item ->
                        onContinueWatchingClick(item)
                    },
                    onStartFromBeginning = onContinueWatchingStartFromBeginning,
                    showManualPlayOption = showContinueWatchingManualPlayOption,
                    onPlayManually = onContinueWatchingPlayManually,
                    onDetailsClick = { item ->
                        com.nuvio.tv.ui.screens.detail.CinemaShelf.setWatching(uiState.nextUpItems)
                        onNavigateToDetail(
                            when (item) {
                                is ContinueWatchingItem.InProgress -> item.progress.contentId
                                is ContinueWatchingItem.NextUp -> item.info.contentId
                            },
                            when (item) {
                                is ContinueWatchingItem.InProgress -> item.progress.contentType
                                is ContinueWatchingItem.NextUp -> item.info.contentType
                            },
                            ""
                        )
                    },
                    onMarkWatched = onMarkContinueWatchingWatched,
                    onRemoveItem = { item ->
                        val contentId = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.contentId
                            is ContinueWatchingItem.NextUp -> item.info.contentId
                        }
                        val season = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.season
                            is ContinueWatchingItem.NextUp -> item.info.seedSeason
                        }
                        val episode = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.episode
                            is ContinueWatchingItem.NextUp -> item.info.seedEpisode
                        }
                        val isNextUp = item is ContinueWatchingItem.NextUp
                        onRemoveContinueWatching(contentId, season, episode, isNextUp)
                    },
                    focusedItemIndex = if (
                        shouldRequestInitialFocus && !heroVisible && uiState.continueWatchingItems.isEmpty()
                    ) 0 else -1,
                    blurUnwatchedEpisodes = uiState.blurUnwatchedEpisodes,
                    useEpisodeThumbnails = uiState.useEpisodeThumbnailsInCw,
                    focusRequesters = nextUpItemFocusRequesters,
                    rowFocusRequester = nextUpRowFocusRequester,
                    lastFocusedIndexState = lastFocusedNextUpIndex,
                    onItemFocused = { itemIndex ->
                        currentFocusSnapshot.rowIndex = -1
                        currentFocusSnapshot.itemIndex = itemIndex
                        currentFocusSnapshot.rowKey = "next_up_section"
                        activeRowKeyState.value = "next_up_section"
                        cwFocusedIndex.intValue = itemIndex
                        onFocusedRowKeyChanged(null)
                        if (uiState.classicFocusGradientEnabled) {
                            focusedArtwork = uiState.nextUpItems.getOrNull(itemIndex)
                                ?.toClassicFocusArtwork(uiState.focusedPosterBackdropExpandEnabled)
                        }
                    },
                    cardWidth = classicContinueWatchingCardWidth,
                    imageHeight = classicContinueWatchingImageHeight,
                    cardStyle = uiState.continueWatchingCardStyle,
                    cornerRadius = posterCardStyle.cornerRadius,
                    posterTitleOverride = classicPosterTitleStyle,
                    listState = nextUpListState
                )
            }
        }

        if (uiState.continueWatchingEnabled && uiState.upcomingItems.isNotEmpty()) {
            item(key = "upcoming_section", contentType = "upcoming_section") {
                LaunchedEffect(upcomingPendingScrollToStart.intValue) {
                    if (upcomingPendingScrollToStart.intValue > 0) {
                        upcomingListState.scrollToItem(0, 0)
                        upcomingRowFocusRequester.let { runCatching { it.requestFocus() } }
                        upcomingPendingScrollToStart.intValue = 0
                    }
                }
                ContinueWatchingSection(
                    modifier = if (cinema) Modifier.padding(bottom = CinemaRowGap) else Modifier,
                    items = remember(
                        uiState.upcomingItems,
                        uiState.customPosterUrlPattern,
                        uiState.customPosterEnabledScreens,
                    ) {
                        uiState.upcomingItems.withCustomPosterUrls(
                            com.nuvio.tv.core.poster.patternForScreen(uiState.customPosterUrlPattern, com.nuvio.tv.core.poster.CustomPosterScreen.CONTINUE_WATCHING, uiState.customPosterEnabledScreens)
                        )
                    },
                    title = stringResource(R.string.upcoming_section_title),
                    onItemClick = { item ->
                        onContinueWatchingClick(item)
                    },
                    onPlayItem = onContinueWatchingPlay,
                    onStartFromBeginning = onContinueWatchingStartFromBeginning,
                    showManualPlayOption = showContinueWatchingManualPlayOption,
                    onPlayManually = onContinueWatchingPlayManually,
                    onDetailsClick = { item ->
                        com.nuvio.tv.ui.screens.detail.CinemaShelf.setWatching(uiState.upcomingItems)
                        onNavigateToDetail(
                            when (item) {
                                is ContinueWatchingItem.InProgress -> item.progress.contentId
                                is ContinueWatchingItem.NextUp -> item.info.contentId
                            },
                            when (item) {
                                is ContinueWatchingItem.InProgress -> item.progress.contentType
                                is ContinueWatchingItem.NextUp -> item.info.contentType
                            },
                            ""
                        )
                    },
                    onMarkWatched = onMarkContinueWatchingWatched,
                    onRemoveItem = { item ->
                        val contentId = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.contentId
                            is ContinueWatchingItem.NextUp -> item.info.contentId
                        }
                        val season = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.season
                            is ContinueWatchingItem.NextUp -> item.info.seedSeason
                        }
                        val episode = when (item) {
                            is ContinueWatchingItem.InProgress -> item.progress.episode
                            is ContinueWatchingItem.NextUp -> item.info.seedEpisode
                        }
                        val isNextUp = item is ContinueWatchingItem.NextUp
                        onRemoveContinueWatching(contentId, season, episode, isNextUp)
                    },
                    blurUnwatchedEpisodes = uiState.blurUnwatchedEpisodes,
                    useEpisodeThumbnails = uiState.useEpisodeThumbnailsInCw,
                    isUpcomingRow = true,
                    focusRequesters = upcomingItemFocusRequesters,
                    rowFocusRequester = upcomingRowFocusRequester,
                    lastFocusedIndexState = lastFocusedUpcomingIndex,
                    onItemFocused = { itemIndex ->
                        currentFocusSnapshot.rowIndex = -1
                        currentFocusSnapshot.itemIndex = itemIndex
                        currentFocusSnapshot.rowKey = "upcoming_section"
                        activeRowKeyState.value = "upcoming_section"
                        cwFocusedIndex.intValue = itemIndex
                        onFocusedRowKeyChanged(null)
                        if (uiState.classicFocusGradientEnabled) {
                            focusedArtwork = uiState.upcomingItems.getOrNull(itemIndex)
                                ?.toClassicFocusArtwork(uiState.focusedPosterBackdropExpandEnabled)
                        }
                    },
                    cardWidth = classicContinueWatchingCardWidth,
                    imageHeight = classicContinueWatchingImageHeight,
                    cardStyle = uiState.continueWatchingCardStyle,
                    cornerRadius = posterCardStyle.cornerRadius,
                    posterTitleOverride = classicPosterTitleStyle,
                    listState = upcomingListState
                )
            }
        }

        if (!cinema) {
            itemsIndexed(
                items = visibleHomeRows,
                key = { index, item ->
                    lazyHomeRowKeys.getOrNull(index) ?: when (item) {
                        is HomeRow.Catalog -> "${item.row.stableKey()}_$index"
                        is HomeRow.CollectionRow -> "collection_${item.collection.id}"
                        is HomeRow.PlaceholderCatalog -> "${item.stableCatalogKey}_$index"
                    }
                },
                contentType = { _, item ->
                    when (item) {
                        is HomeRow.Catalog -> "catalog_row"
                        is HomeRow.CollectionRow -> "collection_row"
                        is HomeRow.PlaceholderCatalog -> "catalog_row"
                    }
                }
            ) { index, homeRow ->
                when (homeRow) {
                    is HomeRow.Catalog -> {
                        val catalogRow = homeRow.row
                        val catalogKey = remember(catalogRow) { catalogRow.stableKey() }
                        val currentItemKeys = remember(catalogRow) { catalogRow.stableItemKeys() }
                        rowFocusedItemIndex[catalogKey]?.let { storedIdx ->
                            previousRowItemKeys[catalogKey]
                                ?.getOrNull(storedIdx)
                                ?.let { currentItemKeys.indexOf(it) }
                                ?.takeIf { it >= 0 && it != storedIdx }
                                ?.let { rowFocusedItemIndex[catalogKey] = it }
                        }
                        previousRowItemKeys[catalogKey] = currentItemKeys
                        // Match by saved row key first, fall back to index
                        val shouldRestoreFocus = restoringFocus &&
                            (currentFocusSnapshot.rowKey == catalogKey || index == focusState.focusedRowIndex)
                        val shouldInitialFocusFirstCatalogRow =
                            shouldRequestInitialFocus &&
                                !heroVisible &&
                                (!uiState.continueWatchingEnabled || uiState.primaryContinueWatchingItems.isEmpty()) &&
                                index == 0
                        val focusedItemIndex = when {
                            shouldRestoreFocus -> focusState.focusedItemIndex
                            shouldInitialFocusFirstCatalogRow -> 0
                            else -> -1
                        }

                        val listState = rowStates.getOrPut(catalogKey) {
                            com.nuvio.tv.ui.components.NuvioLazyCaching.cardRowState(
                                firstVisibleItemIndex = focusState.catalogRowScrollStates[catalogKey] ?: 0,
                                firstVisibleItemScrollOffset = focusState.catalogRowScrollAnchors[catalogKey]?.offset ?: 0
                            )
                        }
                        val rowFocusRequester = rowFocusRequesters.getOrPut(catalogKey) { FocusRequester() }

                        CatalogRowSection(
                            catalogRow = catalogRow,
                            posterCardStyle = classicCatalogPosterCardStyle,
                            showPosterLabels = uiState.posterLabelsEnabled,
                            showImdbRatings = uiState.homeImdbRatingsVisibility.showRatings,
                            showAddonName = uiState.catalogAddonNameEnabled,
                            showCatalogTypeSuffix = uiState.catalogTypeSuffixEnabled,
                            focusedPosterBackdropExpandEnabled = uiState.focusedPosterBackdropExpandEnabled,
                            focusedPosterBackdropExpandDelaySeconds = uiState.focusedPosterBackdropExpandDelaySeconds,
                            focusedPosterBackdropTrailerEnabled = uiState.focusedPosterBackdropTrailerEnabled,
                            focusedPosterBackdropTrailerMuted = uiState.focusedPosterBackdropTrailerMuted,
                            trailerPreviewUrls = stableTrailerPreviewUrls.value,
                            trailerPreviewAudioUrls = stableTrailerPreviewAudioUrls.value,
                            onRequestTrailerPreview = onRequestTrailerPreview,
                            onItemFocus = handleMetaFocus,
                            isItemWatched = isCatalogItemWatched,
                            onItemLongPress = onCatalogItemLongPress,
                            seeAllLabel = catalogSeeAllLabel,
                            onItemClick = { id, type, addonBaseUrl ->
                                onNavigateToDetail(id, type, addonBaseUrl)
                            },
                            onSeeAll = {
                                onNavigateToCatalogSeeAll(
                                    catalogRow.catalogId,
                                    catalogRow.addonId,
                                    catalogRow.apiType
                                )
                            },
                            rowFocusRequester = rowFocusRequester,
                            listState = listState,
                            enableRowFocusRestorer = true,
                            focusedItemIndex = focusedItemIndex,
                            restorerFocusedIndex = rowFocusedItemIndex[catalogKey] ?: focusedItemIndex,
                            onItemFocused = { itemIndex ->
                                if (!shouldRestoreFocus || itemIndex == focusedItemIndex) {
                                    if (restoringFocus) restoringFocus = false
                                    currentFocusSnapshot.rowIndex = index
                                    currentFocusSnapshot.itemIndex = itemIndex
                                    currentFocusSnapshot.rowKey = catalogKey
                                    activeRowKeyState.value = catalogKey
                                    activeRowItemIndexState.intValue = itemIndex
                                    onFocusedRowKeyChanged(catalogKey)
                                    rowFocusedItemIndex[catalogKey] = itemIndex
                                }
                            }
                        )
                    }

                    is HomeRow.CollectionRow -> {
                        val collectionKey = "collection_${homeRow.collection.id}"
                        // Match by saved row key first, fall back to index
                        val shouldRestoreCollectionFocus = restoringFocus &&
                            (currentFocusSnapshot.rowKey == collectionKey || index == focusState.focusedRowIndex)
                        val collectionFocusedItemIndex = if (shouldRestoreCollectionFocus) {
                            focusState.focusedItemIndex
                        } else {
                            -1
                        }
                        val listState = rowStates.getOrPut(collectionKey) {
                            com.nuvio.tv.ui.components.NuvioLazyCaching.cardRowState(
                                firstVisibleItemIndex = focusState.catalogRowScrollStates[collectionKey] ?: 0,
                                firstVisibleItemScrollOffset = focusState.catalogRowScrollAnchors[collectionKey]?.offset ?: 0
                            )
                        }

                        CollectionRowSection(
                            collection = homeRow.collection,
                            onFolderClick = onNavigateToFolderDetail,
                            listState = listState,
                            posterCardStyle = classicSecondaryPosterCardStyle,
                            focusedItemIndex = collectionFocusedItemIndex,
                            rowFocusRequester = rowFocusRequesters.getOrPut(collectionKey) { FocusRequester() },
                            onItemFocused = { itemIndex ->
                                if (restoringFocus) restoringFocus = false
                                currentFocusSnapshot.rowIndex = index
                                currentFocusSnapshot.itemIndex = itemIndex
                                currentFocusSnapshot.rowKey = collectionKey
                                activeRowKeyState.value = collectionKey
                                activeRowItemIndexState.intValue = itemIndex
                                onFocusedRowKeyChanged(null)
                                rowFocusedItemIndex[collectionKey] = itemIndex
                                if (uiState.classicFocusGradientEnabled) {
                                    focusedArtwork = homeRow.collection.folders.getOrNull(itemIndex)
                                        ?.toClassicFocusArtwork(uiState.focusedPosterBackdropExpandEnabled)
                                }
                            }
                        )
                    }

                    is HomeRow.PlaceholderCatalog -> { }
                }
            }
        } else {
            visibleHomeRows.forEachIndexed { index, homeRow ->
                item(key = lazyHomeRowKeys[index], contentType = homeRow.listType()) {
                    catalogRowContent(index, homeRow)
                }
                for (extra in cinemaExtrasAfter(index, visibleHomeRows.size)) {
                    if (extra.isEmpty(cinemaExtras, cinemaTopics)) continue
                    item(key = extra.key, contentType = extra.key) { extraRowContent(extra) }
                }
            }
        }
    }
    }
    } // CompositionLocalProvider
}

@Composable
private fun ClassicImmersiveHeroBackdrop(
    activeHeroItemProvider: () -> MetaPreview?,
    immersiveBackdropVisible: androidx.compose.runtime.State<Boolean>
) {
    val item = activeHeroItemProvider() ?: return
    Box(
        modifier = Modifier
            .fillMaxSize()
            .drawWithContent {
                if (immersiveBackdropVisible.value) {
                    drawContent()
                }
            }
    ) {
        HeroCarouselBackdrop(
            item = item,
            fullPage = true,
            modifier = Modifier.fillMaxSize()
        )
    }
}

internal fun MetaPreview.toClassicFocusArtwork(useBackdrop: Boolean, useLandscape: Boolean = false): ClassicFocusArtwork {
    return ClassicFocusArtwork(
        imageUrl = if (useLandscape) {
            landscapePoster ?: background ?: poster
        } else if (useBackdrop) {
            background ?: landscapePoster ?: poster
        } else {
            poster ?: landscapePoster ?: background
        },
        seed = "$id|$name|$apiType"
    )
}

private fun ContinueWatchingItem.toClassicFocusArtwork(useBackdrop: Boolean): ClassicFocusArtwork {
    return when (this) {
        is ContinueWatchingItem.InProgress -> ClassicFocusArtwork(
            imageUrl = if (useBackdrop) {
                episodeThumbnail ?: progress.backdrop ?: progress.poster
            } else {
                progress.poster ?: episodeThumbnail ?: progress.backdrop
            },
            seed = "${progress.contentId}|${progress.name}|${progress.contentType}"
        )
        is ContinueWatchingItem.NextUp -> ClassicFocusArtwork(
            imageUrl = if (useBackdrop) {
                info.backdrop ?: info.thumbnail ?: info.poster
            } else {
                info.poster ?: info.thumbnail ?: info.backdrop
            },
            seed = "${info.contentId}|${info.name}|${info.contentType}"
        )
    }
}

private fun CollectionFolder.toClassicFocusArtwork(useBackdrop: Boolean): ClassicFocusArtwork {
    return ClassicFocusArtwork(
        imageUrl = if (useBackdrop) {
            heroBackdropUrl ?: coverImageUrl
        } else {
            coverImageUrl ?: heroBackdropUrl
        },
        seed = "$id|$title"
    )
}

private fun HomeRow.listType(): String = when (this) {
    is HomeRow.CollectionRow -> "collection_row"
    else -> "catalog_row"
}

private fun CinemaExtraRow.isEmpty(extras: CinemaHomeExtras?, topics: CinemaTopics?): Boolean = when (this) {
    CinemaExtraRow.TRAILERS -> topics?.trailers.isNullOrEmpty()
    CinemaExtraRow.COLLECTIONS, CinemaExtraRow.BANNER -> false
    CinemaExtraRow.MOODS -> topics?.moods.isNullOrEmpty()
    CinemaExtraRow.GENRES -> topics?.genres.isNullOrEmpty()
    CinemaExtraRow.LIBRARY -> extras?.library.isNullOrEmpty()
    CinemaExtraRow.RECENT -> extras?.recent.isNullOrEmpty()
}
