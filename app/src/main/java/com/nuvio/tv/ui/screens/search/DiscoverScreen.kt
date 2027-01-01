package com.nuvio.tv.ui.screens.search

import kotlinx.coroutines.flow.map
import androidx.compose.foundation.lazy.grid.LazyGridState
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.artworkAround
import com.nuvio.tv.ui.components.focusBackdropUrl
import com.nuvio.tv.ui.components.ArtworkPage
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.screens.library.LibraryPoster
import com.nuvio.tv.ui.screens.library.LibraryTop

import com.nuvio.tv.ui.screens.home.HeroBackdropState

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.ui.theme.CinemaDevice
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.DiscoverLocation
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.PosterCardDefaults
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.theme.NuvioColors
import kotlin.math.roundToInt

@Composable
fun DiscoverScreen(
    viewModel: SearchViewModel = hiltViewModel(),
    showBuiltInHeader: Boolean = true,
    /** Room the sidebar takes beside this screen. The poster wall runs on beneath it. */
    startInset: Dp = 0.dp,
    onNavigateToDetail: (String, String, String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val watchedMovieIds by viewModel.watchedMovieIds.collectAsState()
    val watchedSeriesIds by viewModel.watchedSeriesIds.collectAsState()
    // Poster cache: download every Discover poster, not just the visible ones (no-op while the
    // poster cache is disabled).
    com.nuvio.tv.core.cache.PosterCachePrefetchEffect(uiState.discoverResults)
    val lifecycleOwner = LocalLifecycleOwner.current
    val discoverFirstItemFocusRequester = remember { FocusRequester() }
    // Read only through [focusedItemIndex]: read here, every D-pad press would recompose the page.
    var discoverFocusedItemIndex by rememberSaveable { mutableStateOf(0) }
    val focusedItemIndex = remember { { discoverFocusedItemIndex } }
    var restoreDiscoverFocus by rememberSaveable { mutableStateOf(false) }
    var pendingDiscoverRestoreOnResume by rememberSaveable { mutableStateOf(false) }

    val cinema = LocalCinemaStyle.current
    val posterCardStyle = if (cinema) LibraryPoster else remember(uiState.posterCardWidthDp, uiState.posterCardCornerRadiusDp) {
        val computedHeightDp = (uiState.posterCardWidthDp * 1.5f).roundToInt()
        PosterCardStyle(
            width = uiState.posterCardWidthDp.dp,
            height = computedHeightDp.dp,
            cornerRadius = uiState.posterCardCornerRadiusDp.dp,
            focusedBorderWidth = PosterCardDefaults.Style.focusedBorderWidth,
            focusedScale = PosterCardDefaults.Style.focusedScale
        )
    }

    LaunchedEffect(uiState.discoverLocation) {
        if (uiState.discoverLocation != DiscoverLocation.OFF) {
            viewModel.ensureDiscoverLoaded()
        }
    }

    val latestPendingDiscoverRestore by rememberUpdatedState(pendingDiscoverRestoreOnResume)
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && latestPendingDiscoverRestore) {
                restoreDiscoverFocus = true
                pendingDiscoverRestoreOnResume = false
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val filterKey = "${uiState.selectedDiscoverType}|${uiState.selectedDiscoverCatalogKey}|${uiState.selectedDiscoverGenre}"
    // Another selection starts at the top; coming back from a title keeps the place.
    val gridState = key(filterKey) { com.nuvio.tv.ui.components.rememberPosterGridState() }
    ArtworkPage(
        background = {
            // The focused title's picture, blurred, and over it the drifting posters. The filters are
            // glass over both.
            DiscoverFocusBackdrop(uiState.discoverResults, focusedItemIndex)
            if (uiState.discoverLocation != DiscoverLocation.OFF) {
                DiscoverPosterWall(uiState, filterKey, gridState, showsTitle = showBuiltInHeader)
            }
        },
        startInset = startInset,
        livingBackground = uiState.discoverLocation != DiscoverLocation.OFF
    ) {
        if (uiState.discoverLocation == DiscoverLocation.OFF) {
            EmptyScreenState(
                title = stringResource(R.string.discover_disabled_title),
                subtitle = stringResource(R.string.discover_disabled_subtitle),
                icon = CinemaGlyphs.Search
            )
        } else {
            DiscoverSection(
                feed = remember(viewModel) {
                    com.nuvio.tv.ui.screens.detail.CinemaFeed(
                        titles = viewModel.uiState.map { it.discoverResults },
                        more = { viewModel.onEvent(SearchEvent.LoadNextDiscoverResults) }
                    )
                },
                uiState = uiState,
                posterCardStyle = posterCardStyle,
                watchedMovieIds = watchedMovieIds,
                watchedSeriesIds = watchedSeriesIds,
                focusResults = false,
                showBuiltInHeader = showBuiltInHeader,
                firstItemFocusRequester = discoverFirstItemFocusRequester,
                focusedItemIndex = focusedItemIndex,
                shouldRestoreFocusedItem = restoreDiscoverFocus,
                blockFilterFocus = restoreDiscoverFocus || pendingDiscoverRestoreOnResume,
                onRestoreFocusedItemHandled = { restoreDiscoverFocus = false },
                onNavigateToDetail = { itemId, itemType, addonBaseUrl ->
                    pendingDiscoverRestoreOnResume = true
                    onNavigateToDetail(itemId, itemType, addonBaseUrl)
                },
                onDiscoverItemFocused = { index ->
                    discoverFocusedItemIndex = index
                    uiState.discoverResults.getOrNull(index)?.let { item ->
                        viewModel.prefetchMetaOnFocus(item.id, item.rawType)
                    }
                },
                onSelectType = {
                    discoverFocusedItemIndex = 0
                    viewModel.onEvent(SearchEvent.SelectDiscoverType(it))
                },
                onSelectCatalog = {
                    discoverFocusedItemIndex = 0
                    viewModel.onEvent(SearchEvent.SelectDiscoverCatalog(it))
                },
                onSelectGenre = {
                    discoverFocusedItemIndex = 0
                    viewModel.onEvent(SearchEvent.SelectDiscoverGenre(it))
                },
                onLoadMore = { viewModel.onEvent(SearchEvent.LoadNextDiscoverResults) },
                onItemLongPress = { item, addonBaseUrl ->
                    viewModel.posterOptions.show(item, addonBaseUrl)
                },
                gridState = gridState,
                topInset = LibraryTop + DiscoverHeaderDrop
            )
        }

        val posterOptionsState by viewModel.posterOptions.state.collectAsState()
        com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost(
            state = posterOptionsState,
            controller = viewModel.posterOptions,
            onNavigateToDetail = { id, type, addonBaseUrl ->
                pendingDiscoverRestoreOnResume = true
                val clickedItem = uiState.discoverResults.firstOrNull { it.id == id }
                HeroBackdropState.update(clickedItem?.backdropUrl)
                onNavigateToDetail(id, type, addonBaseUrl)
            }
        )
    }
}

/** On its own, so that moving focus recomposes this and not the page around it. */
@Composable
private fun DiscoverFocusBackdrop(items: List<MetaPreview>, focusedItemIndex: () -> Int) {
    val index = focusedItemIndex()
    val title = items.getOrNull(index)
    com.nuvio.tv.ui.components.CinemaFocusBackdrop(
        url = title?.focusBackdropUrl() ?: HeroBackdropState.fallbackArtwork,
        poster = title?.poster,
        nearby = remember(items, index) { items.artworkAround(index) { it.focusBackdropUrl() } }
    )
}

/** The drifting posters behind the pinned header, dissolving into the page above the grid. */
@Composable
private fun DiscoverPosterWall(
    uiState: SearchUiState,
    filterKey: String,
    gridState: LazyGridState,
    showsTitle: Boolean
) {
    val context = LocalContext.current
    val posters = rememberPosterWallPosters(
        selection = filterKey,
        items = uiState.discoverResults,
        isLoading = uiState.discoverLoading
    )
    PosterWall(
        posters = posters,
        lightweight = CinemaDevice.isLowEnd(context),
        pageScrolling = remember(gridState) { { gridState.isScrollInProgress } },
        modifier = Modifier
            .fillMaxWidth()
            .height(if (showsTitle) DiscoverWallWithTitle else DiscoverWall)
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithCache {
                // Dim behind the filters, with only a trace left where the first row of posters begins.
                val fade = posterWallFade(start = 0.1f, end = 1f, strength = 0.8f)
                onDrawWithContent {
                    drawContent()
                    drawRect(fade, blendMode = BlendMode.DstIn)
                }
            }
    )
}

/** How much lower than Library's the header sits, to leave the wall some room of its own. */
private val DiscoverHeaderDrop = 32.dp

/** To just past the top of the first row, which starts at 200 dp, or 248 dp below a title. */
private val DiscoverWall = 240.dp
private val DiscoverWallWithTitle = 288.dp
