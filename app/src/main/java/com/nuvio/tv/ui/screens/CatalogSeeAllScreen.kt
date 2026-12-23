@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens

import com.nuvio.tv.domain.model.catalogRowLegacyKey
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.platform.LocalLifecycleOwner
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.LocalCardDepthStyle
import com.nuvio.tv.ui.components.nuvioCardDepth
import com.nuvio.tv.ui.components.PosterCardDefaults
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.screens.home.HomeEvent
import com.nuvio.tv.ui.screens.home.HomeViewModel
import com.nuvio.tv.ui.screens.home.cinemaFeeds
import com.nuvio.tv.ui.screens.home.requestAioArtworkForWholeRow
import com.nuvio.tv.ui.screens.search.SearchEvent
import com.nuvio.tv.ui.screens.search.SearchViewModel
import com.nuvio.tv.ui.screens.search.cinemaFeeds
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.legacyKey
import com.nuvio.tv.domain.model.stableItemKeys
import com.nuvio.tv.domain.model.stableKey
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** Stable focus key for a catalog poster (survives list reloads; not a grid index). */
private fun catalogItemFocusKey(item: MetaPreview): String = "${item.apiType}:${item.id}"

@Composable
fun CatalogSeeAllScreen(
    catalogId: String,
    addonId: String,
    type: String,
    collectionColour: Int = -1,
    searchViewModel: SearchViewModel? = null,
    serverCatalog: ServerCatalogViewModel? = null,
    viewModel: HomeViewModel = hiltViewModel(),
    posterOptionsViewModel: com.nuvio.tv.ui.components.posteroptions.PosterOptionsViewModel = hiltViewModel(),
    onNavigateToDetail: (String, String, String) -> Unit,
    onBackPress: () -> Unit
) {
    val posterOptionsController = searchViewModel?.posterOptions ?: posterOptionsViewModel.controller
    val uiState by viewModel.uiState.collectAsState()
    val fullCatalogRows by viewModel.fullCatalogRows.collectAsState()
    val computedHeightDp = (uiState.posterCardWidthDp * 1.5f).roundToInt()
    val posterCardStyle = PosterCardStyle(
        width = uiState.posterCardWidthDp.dp,
        height = computedHeightDp.dp,
        cornerRadius = uiState.posterCardCornerRadiusDp.dp,
        focusedBorderWidth = PosterCardDefaults.Style.focusedBorderWidth,
        focusedScale = PosterCardDefaults.Style.focusedScale
    )

    BackHandler { onBackPress() }

    val isSearchMode = searchViewModel != null
    val catalogKey = catalogRowLegacyKey(addonId, type, catalogId)

    // In search mode, get the catalog row from SearchViewModel's existing results.
    // Otherwise fall back to HomeViewModel's fullCatalogRows (home screen catalogs).
    val searchUiState = searchViewModel?.uiState?.collectAsState()
    val searchWatchedMovieIds = searchViewModel?.watchedMovieIds?.collectAsState()
    val searchWatchedSeriesIds = searchViewModel?.watchedSeriesIds?.collectAsState()
    val searchCatalogRow = searchUiState?.value?.catalogRows?.find {
        it.legacyKey() == catalogKey
    }
    val homeCatalogRow = fullCatalogRows.find {
        it.legacyKey() == catalogKey
    }
    val serverRow = serverCatalog?.row?.collectAsState()
    val serverFailed = serverCatalog?.failed?.collectAsState()
    val catalogRow = when {
        serverCatalog != null -> serverRow?.value
        isSearchMode -> searchCatalogRow
        else -> homeCatalogRow
    }

    LaunchedEffect(catalogKey, isSearchMode, catalogRow != null) {
        if (!isSearchMode && serverCatalog == null && catalogRow == null) {
            viewModel.requestLazyCatalogLoad(catalogKey)
        }
    }

    // A grid shows every title it loads: AIOMetadata's artwork is looked up for all of them.
    LaunchedEffect(catalogKey, catalogRow?.items?.size) {
        val row = catalogRow ?: return@LaunchedEffect
        when {
            serverCatalog != null -> Unit // its view model follows every title it loads
            isSearchMode -> searchViewModel.requestAioArtwork(row.items)
            else -> viewModel.requestAioArtworkForWholeRow(row)
        }
    }

    // The page has one catalog: whichever shelf or poster is opened, the titles after it are this one's.
    val feeds = remember(viewModel, searchViewModel, serverCatalog) {
        if (serverCatalog != null) {
            val feed = com.nuvio.tv.ui.screens.detail.CinemaFeed(
                serverCatalog.row.map { it?.items.orEmpty() }, serverCatalog::loadMore
            )
            com.nuvio.tv.ui.screens.detail.CinemaFeeds { _, _, _ -> feed }
        } else {
            searchViewModel?.cinemaFeeds() ?: viewModel.cinemaFeeds()
        }
    }

    // The Cinema look shows a catalog as its own page of shelves.
    if (com.nuvio.tv.ui.theme.LocalCinemaStyle.current) {
        val shelves = remember(catalogRow) {
            catalogRow?.let { com.nuvio.tv.ui.screens.home.cinema.collectionShelves(it) }.orEmpty()
        }
        val state = com.nuvio.tv.ui.screens.home.cinema.CinemaShelvesState(
            title = catalogRow?.catalogName ?: stringResource(R.string.catalog_see_all_title_fallback),
            colour = collectionColour.takeIf { it >= 0 } ?: (catalogRow?.legacyKey() ?: catalogKey).hashCode(),
            rows = shelves,
            loading = catalogRow?.isLoading ?: (serverFailed?.value != true)
        )
        androidx.compose.runtime.CompositionLocalProvider(com.nuvio.tv.ui.screens.detail.LocalCinemaFeeds provides feeds) {
        com.nuvio.tv.ui.screens.home.cinema.CinemaShelvesContent(
            state = state,
            posterCardStyle = com.nuvio.tv.ui.screens.home.cinema.CinemaShelfPosters,
            onNavigateToDetail = onNavigateToDetail,
            onBackPress = onBackPress,
            posterOptions = posterOptionsController,
            isItemWatched = { item ->
                when {
                    searchViewModel == null ->
                        uiState.movieWatchedStatus[com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)] == true
                    item.apiType.equals("series", true) || item.apiType.equals("tv", true) ->
                        searchWatchedSeriesIds?.value?.contains(item.id) == true
                    else -> searchWatchedMovieIds?.value?.contains(item.id) == true
                }
            },
            onNearEnd = {
                val row = catalogRow
                if (row != null && row.hasMore && !row.isLoading) {
                    when {
                        serverCatalog != null -> serverCatalog.loadMore()
                        searchViewModel != null -> searchViewModel.onEvent(
                            SearchEvent.LoadMoreCatalog(row.catalogId, row.addonId, row.apiType)
                        )
                        else -> viewModel.onEvent(HomeEvent.OnLoadMoreCatalog(row.catalogId, row.addonId, row.apiType))
                    }
                }
            }
        )
        }
        return
    }

    val gridState = com.nuvio.tv.ui.components.rememberPosterGridState()
    val restoreFocusRequester = remember { FocusRequester() }
    // Persist the focused catalog item by stable id (not grid index) so return-from-Details
    // can re-focus the same poster even if the row reloads or the first cell steals focus.
    var focusedItemKey by rememberSaveable(catalogKey) { mutableStateOf<String?>(null) }
    var shouldRestoreFocus by rememberSaveable(catalogKey) { mutableStateOf(true) }
    val lifecycleOwner = LocalLifecycleOwner.current

    val focusedItemIndex = remember(catalogRow?.items, focusedItemKey) {
        val items = catalogRow?.items.orEmpty()
        if (items.isEmpty()) return@remember 0
        val key = focusedItemKey
        if (key.isNullOrBlank()) return@remember 0
        items.indexOfFirst { catalogItemFocusKey(it) == key }.takeIf { it >= 0 } ?: 0
    }

    // Load more when scrolling near the bottom
    LaunchedEffect(gridState, catalogRow?.items?.size) {
        snapshotFlow {
            val visibleItems = gridState.layoutInfo.visibleItemsInfo
            val lastVisible = visibleItems.lastOrNull()?.index ?: 0
            val total = gridState.layoutInfo.totalItemsCount
            // Stay several screens ahead so a fast scroll never reaches the end before the next page lands.
            val aheadThreshold = maxOf(CATALOG_LOAD_MORE_MIN_AHEAD, visibleItems.size * CATALOG_LOAD_MORE_SCREENS_AHEAD)
            Triple(lastVisible, total, aheadThreshold)
        }
            .distinctUntilChanged()
            .collect { (lastVisible, total, aheadThreshold) ->
                if (total > 0 && lastVisible >= total - 1 - aheadThreshold) {
                    val row = catalogRow
                    if (row != null && row.hasMore && !row.isLoading) {
                        if (serverCatalog != null) {
                            serverCatalog.loadMore()
                        } else if (isSearchMode) {
                            searchViewModel.onEvent(
                                SearchEvent.LoadMoreCatalog(row.catalogId, row.addonId, row.apiType)
                            )
                        } else {
                            viewModel.onEvent(
                                HomeEvent.OnLoadMoreCatalog(row.catalogId, row.addonId, row.apiType)
                            )
                        }
                    }
                }
            }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                shouldRestoreFocus = true
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    LaunchedEffect(shouldRestoreFocus, catalogRow?.items?.size, focusedItemKey) {
        if (!shouldRestoreFocus) return@LaunchedEffect
        val items = catalogRow?.items.orEmpty()
        if (items.isEmpty()) return@LaunchedEffect

        val targetIndex = focusedItemIndex.coerceIn(0, items.lastIndex)
        val isTargetVisible = gridState.layoutInfo.visibleItemsInfo.any { it.index == targetIndex }
        if (!isTargetVisible) {
            gridState.animateScrollToItem(targetIndex)
        }
        repeat(2) { withFrameNanos { } }
        try {
            restoreFocusRequester.requestFocus()
            shouldRestoreFocus = false
        } catch (_: IllegalStateException) {
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(vertical = NuvioTheme.spacing.xl)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = NuvioTheme.spacing.xxxl),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = catalogRow?.catalogName ?: stringResource(R.string.catalog_see_all_title_fallback),
                style = MaterialTheme.typography.headlineLarge,
                color = NuvioTheme.colors.TextPrimary,
                modifier = Modifier.weight(1f, fill = false)
            )
            // The built-in AIOMetadata catalogs can be fetched again past every cache.
            val isBuiltInAio = !isSearchMode && serverCatalog == null &&
                catalogRow?.addonBaseUrl?.let { com.nuvio.tv.core.aiometadata.AioMetadataAddon.isBuiltInUrl(it) } == true
            if (isBuiltInAio) {
                val refreshingKeys by com.nuvio.tv.core.aiometadata.AioCatalogRefresh.refreshing.collectAsState()
                val refreshKey = com.nuvio.tv.core.aiometadata.AioCatalogs.nameKey(catalogId, type)
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.md))
                com.nuvio.tv.ui.components.RefreshFilterChip(
                    onClick = {
                        if (refreshKey !in refreshingKeys) {
                            com.nuvio.tv.core.aiometadata.AioCatalogRefresh.refresh(type, catalogId)
                        }
                    },
                    isLoading = refreshKey in refreshingKeys
                )
            }
        }

        if (uiState.catalogAddonNameEnabled) {
            catalogRow?.addonName?.let { addonName ->
                Text(
                    modifier = Modifier.padding(horizontal = NuvioTheme.spacing.xxxl),
                    text = stringResource(R.string.catalog_see_all_from, addonName),
                    style = MaterialTheme.typography.bodyMedium,
                    color = NuvioTheme.colors.TextSecondary
                )
            }
        }

        Spacer(modifier = Modifier.height(NuvioTheme.spacing.xl))

        val hasItems = catalogRow?.items?.isNotEmpty() == true
        val isCatalogLoading = if (catalogRow == null) serverFailed?.value != true else catalogRow.isLoading

        if (hasItems) {
            val seeAllItemKeys = remember(catalogRow?.items) {
                catalogRow?.stableItemKeys().orEmpty()
            }
            Box(modifier = Modifier.fillMaxSize()) {
                LazyVerticalGrid(
                    state = gridState,
                    columns = GridCells.Adaptive(
                        minSize = if (com.nuvio.tv.ui.components.LocalLandscapePosterMode.current) posterCardStyle.height else posterCardStyle.width
                    ),
                    modifier = Modifier.dpadRepeatThrottle(),
                    contentPadding = PaddingValues(
                        start = NuvioTheme.spacing.xxxl,
                        end = NuvioTheme.spacing.xl,
                        top = NuvioTheme.spacing.md,
                        bottom = NuvioTheme.spacing.xxl
                    ),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                    verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)
                ) {
                    itemsIndexed(
                        items = catalogRow.items,
                        key = { index, _ -> seeAllItemKeys.getOrElse(index) { "${catalogRow.stableKey()}_$index" } }
                    ) { index, item ->
                        val isWatched = if (isSearchMode) {
                            val isSeries = item.apiType.equals("series", ignoreCase = true) || item.apiType.equals("tv", ignoreCase = true)
                            if (isSeries) item.id in (searchWatchedSeriesIds?.value ?: emptySet())
                            else item.id in (searchWatchedMovieIds?.value ?: emptySet())
                        } else {
                            uiState.movieWatchedStatus[
                                com.nuvio.tv.ui.screens.home.homeItemStatusKey(item.id, item.apiType)
                            ] == true
                        }
                        val itemFocusKey = catalogItemFocusKey(item)
                        GridContentCard(
                            item = item,
                            posterCardStyle = posterCardStyle,
                            showLabel = uiState.posterLabelsEnabled,
                            isWatched = isWatched,
                            focusRequester = if (index == focusedItemIndex) restoreFocusRequester else null,
                            onFocused = {
                                // While restoring after Details/resume, ignore transient focus on the
                                // first/leftmost cell so it cannot overwrite the saved poster key.
                                if (shouldRestoreFocus &&
                                    focusedItemKey != null &&
                                    itemFocusKey != focusedItemKey
                                ) {
                                    return@GridContentCard
                                }
                                focusedItemKey = itemFocusKey
                            },
                            onClick = {
                                focusedItemKey = itemFocusKey
                                com.nuvio.tv.ui.screens.detail.CinemaShelf.set(
                                    catalogRow.items, catalogRow.addonBaseUrl,
                                    feeds.of(catalogRow.catalogId, catalogRow.addonId, catalogRow.apiType)
                                )
                                onNavigateToDetail(
                                    item.id,
                                    item.apiType,
                                    catalogRow.addonBaseUrl
                                )
                            },
                            onLongPress = {
                                focusedItemKey = itemFocusKey
                                posterOptionsController.show(item, catalogRow.addonBaseUrl)
                            }
                        )
                    }

                    if (catalogRow.isLoading) {
                        item(key = "loading_more") {
                            val cardShape = remember(posterCardStyle.cornerRadius) {
                                androidx.compose.foundation.shape.RoundedCornerShape(posterCardStyle.cornerRadius)
                            }
                            val cardDepthStyle = com.nuvio.tv.ui.components.LocalCardDepthStyle.current
                            val globalLandscape = com.nuvio.tv.ui.components.LocalLandscapePosterMode.current
                            Column(
                                modifier = Modifier
                                    .then(if (globalLandscape) Modifier.fillMaxWidth() else Modifier.width(posterCardStyle.width))
                            ) {
                                com.nuvio.tv.ui.components.tv.Card(
                                    onClick = {},
                                    modifier = Modifier
                                        .then(
                                            if (globalLandscape) Modifier.fillMaxWidth().aspectRatio(com.nuvio.tv.domain.model.PosterShape.LANDSCAPE.aspectRatio())
                                            else Modifier.width(posterCardStyle.width).height(posterCardStyle.height)
                                        )
                                        .then(Modifier.focusProperties { canFocus = false }),
                                    shape = androidx.tv.material3.CardDefaults.shape(shape = cardShape),
                                    colors = androidx.tv.material3.CardDefaults.colors(
                                        containerColor = NuvioTheme.colors.BackgroundCard,
                                        focusedContainerColor = NuvioTheme.colors.BackgroundCard
                                    )
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .clip(cardShape)
                                            .then(
                                                Modifier.nuvioCardDepth(
                                                    shape = cardShape,
                                                    surface = com.nuvio.tv.domain.model.CardDepthSurface.POSTERS,
                                                    style = cardDepthStyle
                                                )
                                            ),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        LoadingIndicator()
                                    }
                                }
                                Spacer(
                                    modifier = Modifier
                                        .then(if (globalLandscape) Modifier.fillMaxWidth() else Modifier.width(posterCardStyle.width))
                                        .padding(top = NuvioTheme.spacing.sm)
                                        .height(MaterialTheme.typography.titleMedium.lineHeight.value.dp)
                                )
                            }
                        }
                    }
                }
            }
        } else if (isCatalogLoading) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center
            ) {
                LoadingIndicator()
            }
        } else {
            EmptyScreenState(
                title = stringResource(R.string.catalog_see_all_empty_title),
                subtitle = stringResource(R.string.catalog_see_all_empty_subtitle),
                icon = Icons.Default.GridView
            )
        }

        val posterOptionsState by posterOptionsController.state.collectAsState()
        com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost(
            state = posterOptionsState,
            controller = posterOptionsController,
            onNavigateToDetail = { id, type2, addonBaseUrl ->
                onNavigateToDetail(id, type2, addonBaseUrl)
            }
        )
    }
}

/** Start fetching the next page while at least this many posters are still below the viewport. */
private const val CATALOG_LOAD_MORE_MIN_AHEAD = 36

/** ...or while fewer than this many screenfuls of posters are left below, whichever is larger. */
private const val CATALOG_LOAD_MORE_SCREENS_AHEAD = 3
