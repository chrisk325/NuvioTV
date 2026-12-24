package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.screens.home.cinema.CinemaCatalogCard
import com.nuvio.tv.ui.screens.home.cinema.CinemaRowGap
import com.nuvio.tv.ui.screens.home.cinema.CinemaRowKind
import com.nuvio.tv.ui.screens.home.cinema.cinemaScrollToTop
import com.nuvio.tv.ui.screens.detail.CinemaShelf

import com.nuvio.tv.ui.components.cinemaFill
import com.nuvio.tv.ui.components.CinemaFilterOption as DiscoverOption
import com.nuvio.tv.ui.components.CinemaFilterPicker
import com.nuvio.tv.ui.components.FilterChoices
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.screens.home.HeroBackdropState

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.filled.Search
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.zIndex
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.foundation.lazy.grid.LazyGridState
import com.nuvio.tv.ui.theme.CinemaDevice
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import com.nuvio.tv.ui.util.contentTextDirection
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.tv.material3.Border
import com.nuvio.tv.ui.components.tv.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import androidx.compose.ui.res.stringResource
import kotlin.math.floor
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.EmptyScreenState
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.LocalCardDepthStyle
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.nuvioCardDepth
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.ui.util.dpadVerticalFastScroll
import com.nuvio.tv.ui.util.formatAddonTypeLabel
import com.nuvio.tv.ui.util.localizedContentType
import com.nuvio.tv.ui.util.localizedGenreLabel

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun DiscoverSection(
    uiState: SearchUiState,
    posterCardStyle: PosterCardStyle,
    watchedMovieIds: Set<String> = emptySet(),
    watchedSeriesIds: Set<String> = emptySet(),
    focusResults: Boolean,
    showBuiltInHeader: Boolean = true,
    firstItemFocusRequester: FocusRequester,
    /** Read outside composition, so moving focus does not recompose the grid. */
    focusedItemIndex: () -> Int,
    shouldRestoreFocusedItem: Boolean,
    blockFilterFocus: Boolean = false,
    onRestoreFocusedItemHandled: () -> Unit,
    onNavigateToDetail: (String, String, String) -> Unit,
    onDiscoverItemFocused: (Int) -> Unit,
    onSelectType: (String) -> Unit,
    onSelectCatalog: (String) -> Unit,
    onSelectGenre: (String?) -> Unit,
    onLoadMore: () -> Unit,
    /** The posters as they go on loading while one of them is open. */
    feed: com.nuvio.tv.ui.screens.detail.CinemaFeed? = null,
    onItemLongPress: (MetaPreview, String) -> Unit = { _, _ -> },
    gridState: LazyGridState,
    /** Room above the filters, which stay in place while the posters scroll. */
    topInset: Dp,
    modifier: Modifier = Modifier
) {
    val selectedCatalog = uiState.discoverCatalogs.firstOrNull { it.key == uiState.selectedDiscoverCatalogKey }
    val filteredCatalogs = uiState.discoverCatalogs.filter { it.type == uiState.selectedDiscoverType }
    val severalAddons = filteredCatalogs.distinctBy { it.addonId }.size > 1
    val genres = selectedCatalog?.genres.orEmpty()
    var expandedPicker by remember { mutableStateOf<String?>(null) }
    val filterFocusRequester = remember { FocusRequester() }
    val gridFocusRequester = remember { FocusRequester() }
    var gridHasFocus by remember { mutableStateOf(false) }

    androidx.activity.compose.BackHandler(enabled = gridHasFocus) {
        try { filterFocusRequester.requestFocus() } catch (_: Exception) {}
    }

    val localContext = LocalContext.current
    fun localizedTypeLabel(type: String): String = localizedContentType(localContext, type)

    val availableTypes = remember(uiState.discoverCatalogs) {
        uiState.discoverCatalogs.map { it.type }.distinct()
    }
    val selectedTypeLabel = localizedTypeLabel(uiState.selectedDiscoverType)
    val selectedCatalogLabel = selectedCatalog?.catalogName ?: stringResource(R.string.discover_select_catalog)
    val cinema = LocalCinemaStyle.current
    val selectedGenreLabel = uiState.selectedDiscoverGenre?.let { localizedGenreLabel(it) } ?: stringResource(R.string.discover_genre_default)

    val header: @Composable () -> Unit = {
        // Without the built-in header the navigation already names the screen.
        if (showBuiltInHeader) {
            Text(
                text = stringResource(R.string.discover_title),
                maxLines = 1,
                style = MaterialTheme.typography.headlineLarge.copy(fontWeight = FontWeight.Bold),
                color = NuvioTheme.colors.TextPrimary
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            DiscoverDropdownPicker(
                modifier = Modifier.widthIn(max = 200.dp)
                    .focusRequester(filterFocusRequester),
                title = stringResource(R.string.discover_filter_type),
                symbol = CinemaGlyphs.Film,
                value = selectedTypeLabel,
                selectedValue = uiState.selectedDiscoverType,
                expanded = expandedPicker == "type",
                options = availableTypes.map { type ->
                    val label = localizedTypeLabel(type)
                    DiscoverOption(label, type)
                },
                onExpandedChange = { shouldExpand ->
                    expandedPicker = if (shouldExpand) "type" else null
                },
                onSelect = { option ->
                    onSelectType(option.value)
                    expandedPicker = null
                },
                blockFocus = blockFilterFocus
            )

            DiscoverDropdownPicker(
                // The catalog gets all the room the other two leave, so its name shows in full.
                modifier = Modifier.weight(1f, fill = false),
                title = stringResource(R.string.discover_filter_catalog),
                symbol = CinemaGlyphs.Layers,
                value = selectedCatalogLabel,
                selectedValue = uiState.selectedDiscoverCatalogKey,
                expanded = expandedPicker == "catalog",
                options = filteredCatalogs.map { catalog ->
                    // Names of different addons' catalogs can be alike, so then each says whose it is.
                    DiscoverOption(catalog.catalogName, catalog.key, catalog.addonName.takeIf { severalAddons })
                },
                minMenuWidth = 320.dp,
                onExpandedChange = { shouldExpand ->
                    expandedPicker = if (shouldExpand) "catalog" else null
                },
                onSelect = { option ->
                    onSelectCatalog(option.value)
                    expandedPicker = null
                },
                blockFocus = blockFilterFocus
            )

            DiscoverDropdownPicker(
                modifier = Modifier.widthIn(max = 240.dp),
                title = stringResource(R.string.discover_filter_genre),
                symbol = CinemaGlyphs.Grid,
                value = selectedGenreLabel,
                selectedValue = uiState.selectedDiscoverGenre ?: "__default__",
                expanded = expandedPicker == "genre",
                options = buildList {
                    add(DiscoverOption(stringResource(R.string.discover_genre_default), "__default__"))
                    addAll(genres.map { DiscoverOption(localizedGenreLabel(it), it) })
                },
                onExpandedChange = { shouldExpand ->
                    expandedPicker = if (shouldExpand) "genre" else null
                },
                onSelect = { option ->
                    onSelectGenre(option.value.takeUnless { it == "__default__" })
                    expandedPicker = null
                },
                blockFocus = blockFilterFocus
            )
        }
    }
    val content: @Composable (Dp) -> Unit = { gridTop ->
        when {
            uiState.discoverLoading && uiState.discoverResults.isEmpty() -> {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 28.dp, bottom = 28.dp),
                    contentAlignment = Alignment.Center
                ) {
                    LoadingIndicator()
                }
            }

            uiState.discoverResults.isNotEmpty() -> {
                Box(modifier = Modifier.focusRequester(gridFocusRequester).onFocusChanged { gridHasFocus = it.hasFocus }) {
                DiscoverGrid(
                    gridState = gridState,
                    topPadding = gridTop,
                    items = uiState.discoverResults,
                    posterCardStyle = posterCardStyle,
                    watchedMovieIds = watchedMovieIds,
                    watchedSeriesIds = watchedSeriesIds,
                    focusResults = focusResults,
                    firstItemFocusRequester = firstItemFocusRequester,
                    focusedItemIndex = focusedItemIndex,
                    shouldRestoreFocusedItem = shouldRestoreFocusedItem,
                    onRestoreFocusedItemHandled = onRestoreFocusedItemHandled,
                    onItemFocused = onDiscoverItemFocused,
                    pendingCount = uiState.pendingDiscoverResults.size,
                    canLoadMore = uiState.discoverHasMore,
                    isLoadingMore = uiState.discoverLoadingMore,
                    onLoadMore = onLoadMore,
                    onItemClick = { _, item ->
                        CinemaShelf.set(uiState.discoverResults, selectedCatalog?.addonBaseUrl, feed)
                        HeroBackdropState.update(item.backdropUrl)
                        onNavigateToDetail(
                            item.id,
                            item.apiType,
                            selectedCatalog?.addonBaseUrl ?: ""
                        )
                    },
                    onItemLongPress = { item ->
                        onItemLongPress(item, selectedCatalog?.addonBaseUrl ?: "")
                    }
                )
                }
            }

            uiState.discoverInitialized && selectedCatalog == null -> {
                EmptyScreenState(
                    title = stringResource(R.string.discover_empty_no_catalog_title),
                    subtitle = stringResource(R.string.discover_empty_no_catalog_subtitle),
                    icon = CinemaGlyphs.Search
                )
            }

            uiState.discoverInitialized && !uiState.discoverLoading && selectedCatalog != null -> {
                EmptyScreenState(
                    title = stringResource(R.string.discover_empty_no_content_title),
                    subtitle = stringResource(R.string.discover_empty_no_content_subtitle),
                    icon = CinemaGlyphs.Search
                )
            }
        }
    }

    if (!cinema) {
        Column(
            modifier = modifier
                .fillMaxWidth()
                .padding(top = topInset)
                .padding(horizontal = NuvioTheme.spacing.xxxl),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            header()
            content(0.dp)
        }
        return
    }

    // The filters stay pinned over the top of the grid, whose rows dissolve before reaching them.
    val showsGrid = uiState.discoverResults.isNotEmpty()
    val density = LocalDensity.current
    var headerHeightPx by rememberSaveable {
        mutableIntStateOf(with(density) { (if (showBuiltInHeader) 99.dp else 51.dp).roundToPx() })
    }
    val belowHeader = topInset + with(density) { headerHeightPx.toDp() } + NuvioTheme.spacing.md
    var headerFocused by remember { mutableStateOf(false) }
    LaunchedEffect(headerFocused, gridState) {
        if (headerFocused) gridState.cinemaScrollToTop()
    }
    Box(modifier.fillMaxSize().padding(horizontal = CinemaTokens.SideMargin)) {
        Column(
            modifier = Modifier
                .zIndex(1f)
                .fillMaxWidth()
                .padding(top = topInset)
                .onSizeChanged { headerHeightPx = it.height }
                .onFocusChanged { headerFocused = it.hasFocus }
                // The grid reaches up behind the filters, so focus search does not count it as below them.
                .focusProperties { if (showsGrid) down = gridFocusRequester },
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
        ) {
            header()
        }
        if (showsGrid) {
            content(belowHeader + CinemaGridTop)
        } else {
            Box(Modifier.fillMaxWidth().padding(top = belowHeader)) { content(0.dp) }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
private fun DiscoverDropdownPicker(
    modifier: Modifier = Modifier,
    title: String,
    symbol: androidx.compose.ui.graphics.vector.ImageVector,
    value: String,
    selectedValue: String?,
    expanded: Boolean,
    options: List<DiscoverOption>,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (DiscoverOption) -> Unit,
    blockFocus: Boolean = false,
    minMenuWidth: Dp = 200.dp
) {
    var isFocused by remember { mutableStateOf(false) }
    val cinema = LocalCinemaStyle.current
    if (cinema) {
        CinemaFilterPicker(
            title, symbol, value, selectedValue, expanded, options,
            onExpandedChange, onSelect, blockFocus, modifier,
            wrapValue = true, overArtwork = true, minMenuWidth = minMenuWidth
        )
        return
    }
    val chevronRotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        animationSpec = spring(dampingRatio = 0.76f, stiffness = 520f),
        label = "discoverChevronMotion"
    )
    val focusScale by animateFloatAsState(
        targetValue = if (isFocused) 1.035f else 1f,
        animationSpec = spring(dampingRatio = 0.78f, stiffness = 500f),
        label = "discoverPickerFocus"
    )
    var bounds by remember { mutableStateOf(Rect.Zero) }
    Box(modifier = modifier.onGloballyPositioned { bounds = it.boundsInWindow() }) {
        Card(
            onClick = { if (options.isNotEmpty()) onExpandedChange(true) },
            modifier = Modifier
                .graphicsLayer {
                    scaleX = focusScale
                    scaleY = focusScale
                }
                .onFocusChanged { state ->
                    isFocused = state.isFocused
                }
                .then(
                    if (blockFocus) Modifier.focusProperties { canFocus = false }
                    else Modifier
                ),
            shape = CardDefaults.shape(shape = RoundedCornerShape(14.dp)),
            colors = CardDefaults.colors(
                containerColor = cinemaFill(NuvioTheme.colors.BackgroundCard),
                focusedContainerColor = NuvioTheme.colors.FocusBackground
            ),
            border = CardDefaults.border(
                border = Border(
                    border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border),
                    shape = RoundedCornerShape(14.dp)
                ),
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = RoundedCornerShape(14.dp)
                )
            ),
            scale = CardDefaults.scale(
                focusedScale = 1.0f,
                pressedScale = 1.0f
            )
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xxs)
            ) {
                Text(
                    text = title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.labelSmall,
                    color = NuvioTheme.colors.TextTertiary
                )
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = value,
                        modifier = Modifier.weight(1f, fill = false).padding(end = 8.dp),
                        style = MaterialTheme.typography.titleMedium.copy(
                            textDirection = value.contentTextDirection()
                        ),
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Icon(
                        imageVector = CinemaGlyphs.ChevronDown,
                        contentDescription = if (expanded) stringResource(R.string.cd_collapse, title) else stringResource(R.string.cd_expand, title),
                        modifier = Modifier.size(20.dp).graphicsLayer { rotationZ = chevronRotation },
                        tint = if (isFocused) NuvioTheme.colors.FocusRing else NuvioTheme.colors.TextSecondary
                    )
                }
            }
        }

        // The menu is its own window with real focus on its rows, unlike a popup drawn in place.
        if (expanded && options.isNotEmpty()) {
            FilterChoices(title, options, selectedValue, bounds, { onExpandedChange(false) }, onSelect, minMenuWidth)
        }
    }
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
internal fun DiscoverGrid(
    gridState: LazyGridState,
    /** Where the first row starts, below whatever lies over the grid. */
    topPadding: Dp,
    items: List<MetaPreview>,
    posterCardStyle: PosterCardStyle,
    watchedMovieIds: Set<String> = emptySet(),
    watchedSeriesIds: Set<String> = emptySet(),
    focusResults: Boolean,
    firstItemFocusRequester: FocusRequester,
    /** Read outside composition, so moving focus does not recompose the grid. */
    focusedItemIndex: () -> Int,
    shouldRestoreFocusedItem: Boolean,
    onRestoreFocusedItemHandled: () -> Unit,
    onItemFocused: (Int) -> Unit,
    pendingCount: Int,
    canLoadMore: Boolean,
    isLoadingMore: Boolean,
    onLoadMore: () -> Unit,
    onItemClick: (Int, MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit = {}
) {
    val restoreFocusRequester = remember { FocusRequester() }
    var pendingFocusOnNewItemIndex by remember { mutableStateOf<Int?>(null) }

    var localRestoreFocusedItemIndex by remember { mutableStateOf(-1) }
    var localShouldRestoreFocusedItem by remember { mutableStateOf(false) }
    val effectiveShouldRestoreFocusedItem = shouldRestoreFocusedItem || localShouldRestoreFocusedItem
    // The item focus is to return to, or -1 while there is nothing to restore.
    val restoreItemIndex = when {
        localShouldRestoreFocusedItem -> localRestoreFocusedItemIndex
        shouldRestoreFocusedItem -> focusedItemIndex()
        else -> -1
    }
    val actionType = when {
        pendingCount > 0 -> DiscoverGridAction.ShowMore
        isLoadingMore -> DiscoverGridAction.Loading
        canLoadMore -> DiscoverGridAction.LoadMore
        else -> DiscoverGridAction.None
    }
    val totalCells = items.size + if (actionType != DiscoverGridAction.None) 1 else 0
    val hasActionCell = actionType != DiscoverGridAction.None

    val globalLandscape = com.nuvio.tv.ui.components.LocalLandscapePosterMode.current
    val cinema = LocalCinemaStyle.current
    val cinemaLandscape = cinema && com.nuvio.tv.ui.components.LocalCinemaLandscapePosters.current
    val adaptiveStyle = remember(posterCardStyle) {
        val cardWidth = posterCardStyle.width
        posterCardStyle.copy(
            width = cardWidth,
            height = cardWidth * 1.5f
        )
    }

    LaunchedEffect(effectiveShouldRestoreFocusedItem, restoreItemIndex, totalCells) {
        if (!effectiveShouldRestoreFocusedItem) return@LaunchedEffect
        if (restoreItemIndex !in 0 until totalCells) {
            if (localShouldRestoreFocusedItem) {
                localShouldRestoreFocusedItem = false
                localRestoreFocusedItemIndex = -1
            } else {
                onRestoreFocusedItemHandled()
            }
            return@LaunchedEffect
        }
        try {
            restoreFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
        repeat(2) { withFrameNanos { } }
        try {
            restoreFocusRequester.requestFocus()
        } catch (_: Exception) {
        }
        if (localShouldRestoreFocusedItem) {
            localShouldRestoreFocusedItem = false
            localRestoreFocusedItemIndex = -1
        } else {
            onRestoreFocusedItemHandled()
        }
    }

    LaunchedEffect(items.size, pendingFocusOnNewItemIndex) {
        val targetIndex = pendingFocusOnNewItemIndex ?: return@LaunchedEffect
        if (items.size <= targetIndex) return@LaunchedEffect
        pendingFocusOnNewItemIndex = null
        localRestoreFocusedItemIndex = targetIndex
        localShouldRestoreFocusedItem = true
    }

    // Infinite scroll: load more well before the user reaches the end. Results already fetched
    // but not yet shown can be revealed even while the next page is still loading.
    val shouldAutoLoad = items.isNotEmpty() && (pendingCount > 0 || (canLoadMore && !isLoadingMore))
    val latestOnLoadMore by rememberUpdatedState(onLoadMore)
    LaunchedEffect(gridState, items.size, shouldAutoLoad) {
        if (!shouldAutoLoad) return@LaunchedEffect
        // Followed from here: read in composition, each row scrolled past would recompose the grid.
        snapshotFlow { gridState.firstVisibleItemIndex }.collect {
            val visibleItems = gridState.layoutInfo.visibleItemsInfo
            val lastVisible = visibleItems.lastOrNull()?.index ?: return@collect
            val aheadThreshold = maxOf(DISCOVER_LOAD_MORE_MIN_AHEAD, visibleItems.size * DISCOVER_LOAD_MORE_SCREENS_AHEAD)
            if (lastVisible >= items.size - 1 - aheadThreshold) {
                latestOnLoadMore()
            }
        }
    }

    // Per-item FocusRequesters for focusRestorer on the grid.
    // The focused item's one is made on demand, as focusRestorer can ask for it
    // even before the grid items are composed (first return from navigation).
    val itemFocusRequesters = remember { mutableMapOf<Int, FocusRequester>() }

    // Column the user was navigating in at the moment fast-scroll engaged.
    // Captured on drag-start (see onFastScrollingChanged below) because the
    // originally-focused card will have scrolled out of visibleItemsInfo by
    // the time landing runs — looking it up at landing time is unreliable
    // and was causing focus to jump to a different column after long drags.
    var fastScrollStartColumn by remember { mutableStateOf<Int?>(null) }

    val context = LocalContext.current
    val lowEnd = remember(context) { CinemaDevice.isLowEnd(context) }

    val baseScroll = LocalBringIntoViewSpec.current
    val rowsToTop = remember(gridState, baseScroll, cinema) {
        @Suppress("DEPRECATION")
        RowsToTopSpec(gridState, baseScroll, if (cinema) CinemaTokens.homeScroll else baseScroll.scrollAnimationSpec)
    }
    // Cinema's grid reaches up behind the pinned filters, so its rows end below them.
    val rowsEnd = if (cinema) (topPadding - CinemaGridTop).coerceAtLeast(0.dp) else 0.dp
    CompositionLocalProvider(LocalBringIntoViewSpec provides rowsToTop) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
    // Cinema's cards are sized to fill the row, whatever width the screen has.
    val wantedWidth = if (cinemaLandscape) com.nuvio.tv.ui.screens.home.cinema.CinemaCardSize.LandscapeWidth else adaptiveStyle.width
    val (columns, fittedWidth) = com.nuvio.tv.ui.screens.home.cinema.fitCinemaCards(maxWidth, wantedWidth)
    val cardStyle = remember(adaptiveStyle, cinema, cinemaLandscape, fittedWidth) {
        if (cinema && !cinemaLandscape) adaptiveStyle.copy(width = fittedWidth, height = fittedWidth * 1.5f)
        else adaptiveStyle
    }
    LazyVerticalGrid(
        state = gridState,
        columns = if (cinema) GridCells.Fixed(columns) else GridCells.Adaptive(
            minSize = if (globalLandscape) posterCardStyle.height else adaptiveStyle.width
        ),
        modifier = Modifier
            .then(
                when {
                    !lowEnd -> Modifier.fadingTopEdge(gridState, rowsEnd)
                    cinema -> Modifier.cutAbove(rowsEnd)
                    else -> Modifier
                }
            )
            .fillMaxSize()
            .focusRestorer { itemFocusRequesters.getOrPut(focusedItemIndex()) { FocusRequester() } }
            .then(if (cinema) Modifier.dpadRepeatThrottle() else Modifier.dpadVerticalFastScroll(
                scrollableState = gridState,
                onFastScrollingChanged = { active ->
                    // Only snapshot on drag-start. The modifier fires
                    // active=false BEFORE it calls resolveVerticalLanding,
                    // so clearing here would wipe the column right before
                    // landing reads it. Next drag-start will overwrite.
                    if (active) {
                        fastScrollStartColumn = gridState.layoutInfo
                            .visibleItemsInfo
                            .firstOrNull { it.index == focusedItemIndex() }
                            ?.column
                    }
                },
                resolveVerticalLanding = { sign ->
                    // Keep the user on the column they were navigating in
                    // so fast-scroll feels like a single vertical strip,
                    // not a teleport to an arbitrary cell in the viewport.
                    // Exclude the action (Load More / Loading) cell up front
                    // — it lives at index == items.size and when items.size
                    // % columns == 0 it lands at column 0 of a brand-new
                    // tail row, which would otherwise hijack every column-0
                    // landing and bounce focus to the last content cell.
                    val contentVisible = gridState.layoutInfo.visibleItemsInfo
                        .filter { it.index < items.size }
                    if (contentVisible.isEmpty()) {
                        null
                    } else {
                        val col = fastScrollStartColumn
                        val sameColumn = if (col != null) {
                            contentVisible.filter { it.column == col }
                        } else {
                            emptyList()
                        }
                        val target = when {
                            sameColumn.isNotEmpty() && sign > 0 -> sameColumn.last()
                            sameColumn.isNotEmpty() && sign < 0 -> sameColumn.first()
                            sign > 0 -> contentVisible.last()
                            else -> contentVisible.first()
                        }
                        val requester = itemFocusRequesters[target.index]
                        runCatching { requester?.requestFocus() }
                        null // Discover uses imperative requestFocus for now
                    }
                }
            )),
        contentPadding = PaddingValues(
            top = topPadding,
            // The page ends as Home's does, under its last row.
            bottom = if (cinema) CinemaRowGap + 5.dp else NuvioTheme.spacing.xxl
        ),
        horizontalArrangement = Arrangement.spacedBy(if (cinema) CinemaTokens.CardGap else 10.dp),
        verticalArrangement = Arrangement.spacedBy(if (cinema) 24.5.dp else NuvioTheme.spacing.lg)
    ) {
        itemsIndexed(
            items = items,
            key = { index, item -> item.id.ifEmpty { "discover_$index" } },
            contentType = { _, _ -> "content_card" }
        ) { index, item ->
            val itemFocusReq = remember(index) { itemFocusRequesters.getOrPut(index) { FocusRequester() } }
            val focusReq = when {
                index == restoreItemIndex -> restoreFocusRequester
                focusResults && index == 0 -> firstItemFocusRequester
                else -> itemFocusReq
            }
            val series = item.apiType.equals("series", true) || item.apiType.equals("tv", true)
            val watched = item.id in (if (series) watchedSeriesIds else watchedMovieIds)
            // Landscape posters on: wide cards with the landscape art, as on the title page.
            if (cinemaLandscape) com.nuvio.tv.ui.screens.detail.CinemaDetailTitleCard(
                item = item,
                landscape = true,
                isWatched = watched,
                onFocus = { onItemFocused(index) },
                onClick = { onItemClick(index, item) },
                onHold = { onItemLongPress(item) },
                focusRequester = focusReq,
                landscapeWidth = fittedWidth
            ) else if (cinema) CinemaCatalogCard(
                item = item,
                kind = CinemaRowKind.GROWING,
                rank = 0,
                posterStyle = cardStyle,
                isWatched = watched,
                onClick = { onItemClick(index, item) },
                onHold = { onItemLongPress(item) },
                onFocus = { onItemFocused(index) },
                focusRequester = focusReq
            ) else GridContentCard(
                item = item,
                onClick = { onItemClick(index, item) },
                onLongPress = { onItemLongPress(item) },
                posterCardStyle = adaptiveStyle,
                isWatched = watched,
                modifier = Modifier
                    .padding(top = 3.dp)
                    .width(adaptiveStyle.width),
                focusRequester = focusReq,
                onFocused = {
                    onItemFocused(index)
                }
            )
        }

        if (hasActionCell) {
            item(
                key = "discover_action",
                contentType = "action_card"
            ) {
                val actionIndex = items.size
                val focusReq = when {
                    actionIndex == restoreItemIndex -> restoreFocusRequester
                    focusResults && items.isEmpty() -> firstItemFocusRequester
                    else -> null
                }
                DiscoverActionCard(
                    actionType = actionType,
                    posterCardStyle = cardStyle,
                    modifier = Modifier
                        .padding(top = 3.dp)
                        .width(cardStyle.width),
                    focusRequester = focusReq,
                    onFocused = { onItemFocused(actionIndex) },
                    onClick = {
                        when (actionType) {
                            DiscoverGridAction.ShowMore -> {
                                pendingFocusOnNewItemIndex = items.size
                                onLoadMore()
                            }
                            DiscoverGridAction.LoadMore -> {
                                pendingFocusOnNewItemIndex = items.size
                                onLoadMore()
                            }
                            DiscoverGridAction.Loading -> Unit
                            DiscoverGridAction.None -> Unit
                        }
                    }
                )
            }
        }
    }
    }
    }
}

/** Lets this element reach past its parent's sides, without moving anything around it. */
internal fun Modifier.bleed(start: Dp = 0.dp, end: Dp = 0.dp): Modifier = layout { measurable, constraints ->
    val before = start.roundToPx()
    val width = constraints.maxWidth + before + end.roundToPx()
    val placeable = measurable.measure(constraints.copy(minWidth = width, maxWidth = width))
    layout(constraints.maxWidth, placeable.height) { placeable.placeRelative(-before, 0) }
}

/**
 * Brings the focused row to where the first row rests, below the header, so the row before it is
 * all the way out of sight instead of leaving its lower part above the focused one.
 */
@OptIn(ExperimentalFoundationApi::class)
private class RowsToTopSpec(
    private val state: LazyGridState,
    private val base: BringIntoViewSpec,
    @Suppress("OVERRIDE_DEPRECATION")
    override val scrollAnimationSpec: AnimationSpec<Float>
) : BringIntoViewSpec {

    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val layout = state.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull()
            ?: return base.calculateScrollDistance(offset, size, containerSize)
        // Worked out from the row the card's middle is in: the card itself grows while it takes
        // focus, and a row that is still out of sight is not among the visible items.
        val pitch = row.size.height + layout.mainAxisItemSpacing
        if (pitch <= 0) return 0f
        val middle = offset + size / 2f + layout.viewportStartOffset
        return row.offset.y + floor((middle - row.offset.y) / pitch) * pitch
    }
}

/** Hides rows above [top], where a pinned header lies over the grid. The sides stay open for focus. */
private fun Modifier.cutAbove(top: Dp): Modifier = drawWithContent {
    val room = GridEdgeRoom.toPx()
    clipRect(left = -room, top = top.toPx(), right = size.width + room) {
        this@drawWithContent.drawContent()
    }
}

/**
 * While rows move, the one leaving dissolves below the header, which ends at [top]. A row at rest
 * is left untouched.
 */
private fun Modifier.fadingTopEdge(state: LazyGridState, top: Dp): Modifier = this
    // The layer clips to its bounds, so it is widened to leave room for a focused card's edge.
    .bleed(start = GridEdgeRoom, end = GridEdgeRoom)
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .cutAbove(top)
    .drawWithContent {
        drawContent()
        val startY = top.toPx()
        val layout = state.layoutInfo
        val row = layout.visibleItemsInfo.firstOrNull() ?: return@drawWithContent
        val pitch = row.size.height + layout.mainAxisItemSpacing
        val past = state.firstVisibleItemScrollOffset
        // Where the row that is leaving ends. Only that row is faded, never the one after it.
        val end = pitch - past - layout.mainAxisItemSpacing - layout.viewportStartOffset + 2.dp.toPx()
        val strength = (past / GridFadeTravel.toPx()).coerceIn(0f, 1f)
        if (strength > 0f && end > startY) {
            val height = minOf(GridTopFade.toPx(), end - startY)
            // The less of the row is left, the fainter all of it gets, so it is gone before it stops.
            val left = height / GridTopFade.toPx()
            fun kept(shown: Float) = Color.Black.copy(alpha = 1f - strength * (1f - shown * left))
            drawRect(
                brush = Brush.verticalGradient(
                    0f to kept(0f),
                    0.25f to kept(0.16f),
                    0.5f to kept(0.5f),
                    0.75f to kept(0.84f),
                    1f to kept(1f),
                    startY = startY,
                    endY = startY + height
                ),
                topLeft = Offset(0f, startY),
                size = Size(size.width, height),
                blendMode = BlendMode.DstIn
            )
        }
    }
    .padding(horizontal = GridEdgeRoom)

private val GridEdgeRoom = 28.dp
private val GridTopFade = 96.dp
private val GridFadeTravel = 32.dp

/** Room above the first row in Cinema: a focused poster grows about 16 dp past its top. */
private val CinemaGridTop = 20.dp

private sealed class DiscoverGridAction {
    object None : DiscoverGridAction()
    object ShowMore : DiscoverGridAction()
    object LoadMore : DiscoverGridAction()
    object Loading : DiscoverGridAction()
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun DiscoverActionCard(
    actionType: DiscoverGridAction,
    posterCardStyle: PosterCardStyle,
    modifier: Modifier = Modifier,
    focusRequester: FocusRequester? = null,
    onFocused: () -> Unit = {},
    onClick: () -> Unit
) {
    val cardShape = RoundedCornerShape(posterCardStyle.cornerRadius)
    val title = when (actionType) {
        DiscoverGridAction.ShowMore -> stringResource(R.string.discover_load_more)
        DiscoverGridAction.LoadMore -> stringResource(R.string.discover_load_more)
        DiscoverGridAction.Loading -> stringResource(R.string.discover_loading)
        DiscoverGridAction.None -> ""
    }
    val cardDepthStyle = LocalCardDepthStyle.current
    // Wide like the cards around it, in Cinema's landscape grid as well.
    val globalLandscape = com.nuvio.tv.ui.components.LocalLandscapePosterMode.current ||
        (LocalCinemaStyle.current && com.nuvio.tv.ui.components.LocalCinemaLandscapePosters.current)

    Column(
        modifier = modifier.then(if (globalLandscape) Modifier.fillMaxWidth() else Modifier.width(posterCardStyle.width))
    ) {
        Card(
            onClick = onClick,
            modifier = Modifier
                .then(
                    if (globalLandscape) Modifier.fillMaxWidth().aspectRatio(com.nuvio.tv.domain.model.PosterShape.LANDSCAPE.aspectRatio())
                    else Modifier.width(posterCardStyle.width).height(posterCardStyle.height)
                )
                .focusProperties { canFocus = actionType != DiscoverGridAction.Loading }
                .onPreviewKeyEvent { event ->
                    actionType != DiscoverGridAction.None &&
                        event.nativeKeyEvent.action == AndroidKeyEvent.ACTION_DOWN &&
                        event.nativeKeyEvent.keyCode == AndroidKeyEvent.KEYCODE_DPAD_RIGHT
                }
                .onFocusChanged { state -> if (state.isFocused) onFocused() }
                .then(
                    if (focusRequester != null) Modifier.focusRequester(focusRequester)
                    else Modifier
                ),
            shape = CardDefaults.shape(shape = cardShape),
            colors = CardDefaults.colors(
                containerColor = cinemaFill(NuvioTheme.colors.BackgroundCard),
                focusedContainerColor = NuvioTheme.colors.FocusBackground
            ),
            border = CardDefaults.border(
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(posterCardStyle.focusedBorderWidth),
                    shape = cardShape
                )
            ),
            scale = CardDefaults.scale(focusedScale = posterCardStyle.focusedScale)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .clip(cardShape)
                    .nuvioCardDepth(
                        shape = cardShape,
                        surface = CardDepthSurface.POSTERS,
                        style = cardDepthStyle
                    ),
                contentAlignment = Alignment.Center
            ) {
                if (actionType == DiscoverGridAction.Loading) {
                    LoadingIndicator()
                } else {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        color = NuvioTheme.colors.TextPrimary,
                        textAlign = TextAlign.Center
                    )
                }
            }
        }
        // Reserve space for label to match GridContentCard height
        Spacer(
            modifier = Modifier
                .then(if (globalLandscape) Modifier.fillMaxWidth() else Modifier.width(posterCardStyle.width))
                .padding(top = NuvioTheme.spacing.sm)
                .height(MaterialTheme.typography.titleMedium.lineHeight.value.dp)
        )
    }
}

/** Load more Discover results while at least this many posters are still below the viewport. */
private const val DISCOVER_LOAD_MORE_MIN_AHEAD = 36

/** ...or while fewer than this many screenfuls of posters are left below, whichever is larger. */
private const val DISCOVER_LOAD_MORE_SCREENS_AHEAD = 3
