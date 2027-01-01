package com.nuvio.tv.ui.screens.stream

import android.os.SystemClock
import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.border
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.imageLoader
import coil3.request.SuccessResult
import coil3.request.crossfade
import com.nuvio.tv.R
import com.nuvio.tv.core.streams.StreamBadgeSettings
import com.nuvio.tv.core.party.PartySource
import com.nuvio.tv.core.party.matches
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.PillIcon
import com.nuvio.tv.ui.components.PillText
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.rememberRowsListState
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.detail.softBackdropRequest
import com.nuvio.tv.ui.screens.home.cinema.TitleArt
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import androidx.compose.ui.text.font.FontWeight
import com.nuvio.tv.ui.screens.player.CinemaMenuRow
import com.nuvio.tv.ui.screens.player.CinemaPlayerMenu
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

// Just enough for white text to read on a bright backdrop; a little more behind the left panel.
private val ArtworkShade = Brush.horizontalGradient(
    0f to Color.Black.copy(alpha = 0.42f),
    0.38f to Color.Black.copy(alpha = 0.28f),
    1f to Color.Black.copy(alpha = 0.22f)
)
private val SourceListTop = 146.dp
/** What the row of the search bar, Sort and Filters takes. */
private val ControlsHeight = 38.dp
private val PosterWidth = 150.dp
private val PosterHeight = 225.dp
/** The left panel: logo, poster, the title's lines and the focused result's details. */
private val PanelWidth = 250.dp
private val PosterShape = RoundedCornerShape(12.dp)
private val ContentStart = 330.dp
private val HomeSourceFocusCentre = 300.dp
private val SourceRowHeight = 80.dp
/** The pace of a held Up or Down. */
private const val HELD_MOVE_MS = 110L

/** [ROOT] is the Filters page; [SORT] opens on its own from the Sort pill. */
private enum class SourceMenu { ROOT, RESOLUTION, HDR, VIDEO, AUDIO, SOURCE, LANGUAGE, SIZE, SORT }

/**
 * The blurred artwork the title's page has behind its rows, and the very same picture: coming from
 * there it is in memory already. It is flattened with its shade into one layer, which is painted
 * once and then only put on screen, however much the results in front of it move.
 */
@Composable
internal fun CinemaStreamBackdrop(art: String?) {
    val context = LocalContext.current
    // Artwork that changes while the page is open replaces the picture once it has loaded.
    var shown by remember { mutableStateOf(art) }
    LaunchedEffect(art) {
        if (art.isNullOrBlank() || art == shown) return@LaunchedEffect
        val loaded = context.imageLoader.execute(softBackdropRequest(context, art, light = true))
        if (loaded is SuccessResult) shown = art
    }
    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .drawWithContent {
                drawRect(CinemaTokens.Page)
                drawContent()
                drawRect(ArtworkShade)
            }
    ) {
        Crossfade(shown, animationSpec = tween(500), label = "sourceBackdrop") { url ->
            AsyncImage(
                // Fades in only when it has to be fetched; from memory it is there in the first frame.
                model = remember(url) {
                    softBackdropRequest(context, url, light = true).newBuilder().crossfade(250).build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

/**
 * Where a title can be played from, in front of [CinemaStreamBackdrop]. It shows what [StreamScreen] has found and reports choices back;
 * finding, ranking and starting a stream all stay there. Quality, language and sort only change what
 * this page lists.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CinemaStreamPage(
    state: StreamScreenUiState,
    resumeText: String?,
    sharedStream: SharedStream?,
    partySource: PartySource?,
    restoreIndex: Int,
    shouldRestore: Boolean,
    onRestored: () -> Unit,
    onAddonSelected: (String?) -> Unit,
    onRefresh: () -> Unit,
    onRetry: () -> Unit,
    onMoreNeeded: () -> Unit,
    onSharedSelected: (Stream) -> Unit,
    onSelected: (Stream) -> Unit,
    onDownload: ((Stream) -> Unit)? = null,
    onAddonOrder: () -> Unit = {},
    display: StreamBadgeSettings = StreamBadgeSettings(),
    smartDevice: SmartDeviceProfile? = null
) {
    val pageContext = LocalContext.current
    var language by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    val smartStore = remember { SmartStreamSettingsStore.get(pageContext) }
    val smart by smartStore.state.collectAsStateWithLifecycle()
    // The sort and filters start from the Smart Streams settings, and are kept there for the next
    // title when that is on. With smart sorting off, the list is just what the add-ons sent.
    var pickedFilters by rememberSaveable(stateSaver = SmartStreamFilters.Saver) {
        mutableStateOf(smartStore.state.value.filters)
    }
    val filters = if (smart.smartSorting) pickedFilters else SmartStreamFilters.Off
    val setFilters: (SmartStreamFilters) -> Unit = { picked ->
        pickedFilters = picked
        smartStore.update { if (it.rememberChoices) it.copy(filters = picked) else it }
    }
    var pickedSort by rememberSaveable { mutableStateOf(smartStore.state.value.sort) }
    val sort = if (smart.smartSorting) pickedSort else CinemaSourceSort.ADDON_ORDER
    val systemDevice = remember { SmartDeviceProfile.of(pageContext) }
    val device = smartDevice ?: systemDevice
    val showBest = smart.smartSorting && display.showBestMatchCard
    // Without the search bar, Sort and Filters, the add-ons and the results move up into their place.
    val controls = smart.smartSorting || display.showStreamSearch
    val controlsHeight = if (controls) 0.dp else ControlsHeight
    val listTop = SourceListTop - controlsHeight
    // The list underneath may be in a sort remembered from the other layout; the default here is the add-ons' order.
    LaunchedEffect(Unit) { if (sort == CinemaSourceSort.ADDON_ORDER) onAddonOrder() }
    var menu by remember { mutableStateOf<SourceMenu?>(null) }
    var menuRight by remember { mutableFloatStateOf(0f) }
    var menuFrom by remember { mutableStateOf(SourceMenu.RESOLUTION) }
    // Right edges of the Sort and Filters pills, which their menus line up with.
    val filterRight = remember { floatArrayOf(0f, 0f) }
    var current by remember { mutableStateOf<CinemaSource?>(null) }
    // Until a key is pressed the page keeps the best result under focus as better ones arrive.
    var steered by rememberSaveable { mutableStateOf(false) }

    val known = remember { HashMap<Stream, CinemaSource>() }
    var sources by remember { mutableStateOf(emptyList<CinemaSource>()) }
    var sourcesOf by remember { mutableStateOf<List<Stream>?>(null) }
    LaunchedEffect(state.filteredStreams) {
        val streams = state.filteredStreams
        sources = withContext(Dispatchers.Default) {
            synchronized(known) { cinemaSources(streams, known) }
                // Read each result's facts here, so filtering, sorting and drawing need not do it on the main thread.
                .also { list -> list.forEach { it.prepare() } }
        }
        sourcesOf = streams
    }
    // The add-on order is the order results arrive in, so it needs no more of them than the default.
    val narrowed = language != null || filters.narrows || query.isNotBlank() ||
        (sort != CinemaSourceSort.RECOMMENDED && sort != CinemaSourceSort.ADDON_ORDER)
    val shown = remember(sources, language, sort, filters, device, query, smart.resolutionLimit) {
        sources.filter { it.stream.matchesSearch(query) && filters.matches(it.info) }
            .pick(null, language, sort) {
                SmartStreamRanking.score(it.info, device, state.isEpisode, smart.resolutionLimit)
            }
    }
    // Results come a page at a time; a filter or a sort has to see all of them.
    LaunchedEffect(narrowed, state.filteredStreams.size) { if (narrowed) onMoreNeeded() }

    val shared = remember(sharedStream) {
        sharedStream?.let { cinemaSources(listOf(it.stream), HashMap()).first() }
    }
    // Best match: of every add-on's results, the one that suits this TV best, shown large above the list.
    var best by remember { mutableStateOf<CinemaSource?>(null) }
    LaunchedEffect(state.allStreams, device, state.isEpisode, showBest, smart.resolutionLimit) {
        if (!showBest) {
            best = null
            return@LaunchedEffect
        }
        val all = state.allStreams
        val episode = state.isEpisode
        best = withContext(Dispatchers.Default) {
            SmartStreamRanking.best(all, device, episode, smart.resolutionLimit)?.let { stream ->
                synchronized(known) { cinemaSources(listOf(stream), known).first() }.also { it.prepare() }
            }
        }
    }
    // Keeps the cards just outside the screen composed, so a press only has to move the list.
    val listState = rememberRowsListState()
    val density = LocalDensity.current
    val sourceFocusRequesters = remember { HashMap<String, FocusRequester>() }
    val sourceMoveScope = rememberCoroutineScope()
    var focusedSourceIndex by remember { mutableIntStateOf(0) }
    var listFocused by remember { mutableStateOf(false) }
    var pendingSourceIndex by remember { mutableStateOf<Int?>(null) }
    var sourceMoveJob by remember { mutableStateOf<Job?>(null) }
    val firstRow = remember { FocusRequester() }
    val restoredRow = remember { FocusRequester() }
    val allTab = remember { FocusRequester() }
    val filterPill = remember { FocusRequester() }
    val sortPill = remember { FocusRequester() }
    var restoreKey by remember { mutableStateOf<String?>(null) }
    // Rows above the results: what the party host shares, then Best match.
    val leadKeys = listOfNotNull(
        if (shared != null && sharedStream != null) "\u0000shared" else null,
        if (best != null) "\u0000best" else null
    )
    val leadRows = leadKeys.size
    val sourceCount = shown.size + leadRows

    val onScreen: (Int) -> Boolean = { index -> listState.layoutInfo.visibleItemsInfo.any { it.index == index } }
    val focusSource: (Int) -> Unit = { target ->
        if (target in 0 until sourceCount) {
                val key = leadKeys.getOrNull(target) ?: shown[target - leadRows].key
                val requester = sourceFocusRequesters.getOrPut(key) { FocusRequester() }
                if (onScreen(target)) {
                    // Let Compose move focus immediately. The Home-style
                    // BringIntoViewSpec owns the scroll animation; starting a
                    // second animateScrollToItem here made held-D-pad repeats
                    // cancel and restart each other.
                    sourceMoveJob?.cancel()
                    sourceMoveJob = null
                    pendingSourceIndex = null
                    if (runCatching { requester.requestFocus() }.getOrDefault(false)) {
                        focusedSourceIndex = target
                    }
                } else {
                    // The row has to be on screen before it can take focus. The scroll
                    // under way usually brings it; otherwise glide there, never jump.
                    // Repeats are coalesced to the newest destination.
                    pendingSourceIndex = target
                    if (sourceMoveJob?.isActive != true) {
                        sourceMoveJob = sourceMoveScope.launch {
                            while (true) {
                                val destination = pendingSourceIndex ?: break
                                val destinationKey = leadKeys.getOrNull(destination)
                                    ?: shown.getOrNull(destination - leadRows)?.key ?: break
                                val destinationRequester = sourceFocusRequesters.getOrPut(destinationKey) { FocusRequester() }
                                if (!onScreen(destination) && listState.isScrollInProgress) {
                                    snapshotFlow { !listState.isScrollInProgress || onScreen(destination) }.first { it }
                                    if (pendingSourceIndex != destination) continue
                                }
                                val focusCentreInListPx = with(density) {
                                    (HomeSourceFocusCentre - listTop).toPx()
                                }
                                val scrollOffsetPx = with(density) {
                                    (SourceRowHeight / 2).roundToPx() - focusCentreInListPx.roundToInt()
                                }
                                if (!onScreen(destination)) {
                                    // Another scroll taking over ends this one, not the whole move.
                                    runCatching { listState.animateScrollToItem(destination, scrollOffsetPx) }
                                    ensureActive()
                                }
                                if (pendingSourceIndex == destination) {
                                    if (destinationRequester.requestFocusAfterFrames(frames = 1)) {
                                        focusedSourceIndex = destination
                                    }
                                    if (pendingSourceIndex == destination) pendingSourceIndex = null
                                }
                            }
                            sourceMoveJob = null
                        }
                    }
                }
        }
    }

    val tabs = remember(state.sourceChips, state.availableAddons) {
        val chips = state.sourceChips.map { it.name }
        (state.sourceChips + state.availableAddons.filter { it !in chips }
            .map { SourceChipItem(it, SourceChipStatus.SUCCESS) }).distinctBy { it.name }
    }
    val tabState = rememberLazyListState()
    val selectedTab = remember { FocusRequester() }
    // Refresh and All come before the add-ons.
    val selectedTabItem = state.selectedAddonFilter?.let { name -> tabs.indexOfFirst { it.name == name } + 2 } ?: 1
    val showSelectedTab: suspend () -> Unit = {
        val layout = tabState.layoutInfo
        val whole = layout.visibleItemsInfo.any {
            it.index == selectedTabItem && it.offset >= 0 && it.offset + it.size <= layout.viewportEndOffset
        }
        if (!whole) tabState.animateScrollToItem((selectedTabItem - 1).coerceAtLeast(0))
    }
    LaunchedEffect(selectedTabItem) { showSelectedTab() }

    val lastMoveAt = remember { longArrayOf(0L) }
    val moveSourceFocus: (Int, Boolean) -> Unit = move@{ direction, held ->
        // A held key repeats faster than the list can glide; an even pace keeps the scroll smooth.
        val now = SystemClock.uptimeMillis()
        if (held && now - lastMoveAt[0] < HELD_MOVE_MS) return@move
        lastMoveAt[0] = now
        val from = pendingSourceIndex ?: focusedSourceIndex
        if (direction < 0 && from <= 0) {
            // A held key stops at the first result; a fresh press goes on to the tabs.
            if (!held) sourceMoveScope.launch {
                showSelectedTab()
                selectedTab.requestFocusAfterFrames(frames = 1)
            }
        } else if (sourceCount > 0 && !(held && pendingSourceIndex != null)) {
            // A held key waits for the row it already moved to, so no row is jumped over.
            val target = (from + direction).coerceIn(0, sourceCount - 1)
            if (target != from) focusSource(target)
        }
    }

    LaunchedEffect(Unit) {
        if (state.filteredStreams.isEmpty() && shared == null && !shouldRestore) {
            runCatching { allTab.requestFocusAfterFrames() }
        }
    }
    LaunchedEffect(shown, shared, best != null, shouldRestore) {
        if (shouldRestore) {
            if (sourcesOf == null || shown.isEmpty()) return@LaunchedEffect
            val wanted = state.filteredStreams.getOrNull(restoreIndex)
            val index = shown.indexOfFirst { it.stream === wanted }.coerceAtLeast(0)
            val key = shown[index].key
            restoreKey = key
            listState.scrollToItem((index + leadRows - 2).coerceAtLeast(0))
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
            runCatching { restoredRow.requestFocusAfterFrames() }
            steered = true
            onRestored()
        } else if (!steered && (shown.isNotEmpty() || shared != null || best != null)) {
            listState.scrollToItem(0)
            runCatching { firstRow.requestFocusAfterFrames() }
        } else if (focusedSourceIndex == 0 && pendingSourceIndex == null && sourceCount > 0) {
            // Not moved down yet: the list holds on to its first row, so a Best match arriving after
            // it would land above the screen. Focus stays put when it is on the tabs or the search bar.
            listState.scrollToItem(0)
            if (listFocused) runCatching { firstRow.requestFocusAfterFrames() }
        }
    }

    val startOver = {
        focusedSourceIndex = 0
        pendingSourceIndex = null
        sourceMoveScope.launch { listState.scrollToItem(0) }
        Unit
    }

    // Another add-on's list, or a cleared filter, starts at its top.
    var toTop by remember { mutableStateOf(false) }
    LaunchedEffect(shown, toTop) {
        if (!toTop || sourcesOf !== state.filteredStreams) return@LaunchedEffect
        listState.scrollToItem(0)
        focusedSourceIndex = 0
        pendingSourceIndex = null
        runCatching {
            if (shown.isNotEmpty()) firstRow.requestFocusAfterFrames() else allTab.requestFocusAfterFrames()
        }
        toTop = false
    }

    val counts = remember(state.allStreams) { state.allStreams.groupingBy { it.addonGroupName }.eachCount() }
    val logos = remember(state.allStreams) {
        state.allStreams.filter { !it.addonLogo.isNullOrBlank() }.associate { it.addonGroupName to it.addonLogo }
    }
    val waiting = state.isLoading || tabs.any { it.status == SourceChipStatus.LOADING }

    val step: (Int) -> Unit = { by ->
        val stops = listOf<String?>(null) + tabs.map { it.name }.filter { it in state.availableAddons }
        val from = stops.indexOf(state.selectedAddonFilter).coerceAtLeast(0)
        val to = (from + by).coerceIn(stops.indices)
        if (to != from) {
            onAddonSelected(stops[to])
            toTop = true
        }
    }

    // The cards get callbacks that never change, so results still arriving do not recompose every card.
    val latestStep by rememberUpdatedState(step)
    val latestMove by rememberUpdatedState(moveSourceFocus)
    val latestOnSelected by rememberUpdatedState(onSelected)
    val rowStep: (Int) -> Unit = remember { { by -> latestStep(by) } }
    val rowMove: (Int, Boolean) -> Unit = remember { { direction, held -> latestMove(direction, held) } }
    val rowFocus: (CinemaSource) -> Unit = remember { { current = it } }

    // The menu has to stop holding focus before the pill can take it back.
    val closeMenu = {
        val owner = if (menu == SourceMenu.SORT) sortPill else filterPill
        menu = null
        sourceMoveScope.launch { owner.requestFocusAfterFrames(frames = 1) }
        Unit
    }
    BackHandler(enabled = menu != null) {
        if (menu == SourceMenu.ROOT || menu == SourceMenu.SORT) closeMenu() else menu = SourceMenu.ROOT
    }

    Box(
        Modifier
            .fillMaxSize()
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == KeyEvent.ACTION_DOWN && native.keyCode != KeyEvent.KEYCODE_BACK) steered = true
                false
            }
    ) {
        if (onDownload != null) {
            Text(
                stringResource(R.string.cinema_sources_download_hint),
                style = SourceText.Detail,
                color = Color.White.copy(alpha = 0.5f),
                modifier = Modifier.align(Alignment.BottomStart).padding(start = CinemaTokens.SideMargin, bottom = 14.dp)
            )
        }

        // Left panel: the title's logo, its poster, its lines, then the focused result's details.
        Column(
            Modifier
                .padding(start = CinemaTokens.SideMargin, top = 28.dp, bottom = 34.dp)
                .width(PanelWidth)
                .fillMaxHeight()
        ) {
            TitleArt(state.title, state.logo, maxWidth = PanelWidth, maxHeight = 70.dp, fontSize = 24f)
            Spacer(Modifier.height(14.dp))
            val poster = state.poster
            if (!poster.isNullOrBlank()) {
                AsyncImage(
                    model = poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier
                        .size(PosterWidth, PosterHeight)
                        .clip(PosterShape)
                        .border(1.dp, Color.White.copy(alpha = 0.14f), PosterShape)
                )
                Spacer(Modifier.height(14.dp))
            }
            // The logo already names the title.
            SourceTitleLines(state, resumeText, showTitle = false)
            Spacer(Modifier.height(10.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.15f)))
            Spacer(Modifier.height(10.dp))
            SourceFacts({ current }, waiting, tabs)
        }

        // Heading, with how many results are listed.
        Row(
            Modifier
                .padding(start = ContentStart, end = CinemaTokens.SideMargin, top = 28.dp)
                .fillMaxWidth(),
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                stringResource(R.string.cinema_sources_title),
                style = SourceText.Heading,
                color = Color.White,
                maxLines = 1
            )
            Spacer(Modifier.weight(1f))
            if (shown.isNotEmpty()) {
                Text(
                    pluralStringResource(R.plurals.cinema_sources_count, shown.size, shown.size),
                    style = SourceText.Fact,
                    color = Color.White.copy(alpha = 0.6f),
                    maxLines = 1
                )
            }
        }

        // The search bar stays above the results, with Sort and Filters beside it.
        if (controls) Row(
            Modifier
                .padding(start = ContentStart, end = CinemaTokens.SideMargin, top = 62.dp)
                .fillMaxWidth()
                .focusGroup(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (!display.showStreamSearch) Spacer(Modifier.weight(1f))
            else SourceSearchBar(
                query = query,
                onQuery = {
                    query = it
                    startOver()
                },
                modifier = Modifier.weight(1f)
            )
            if (smart.smartSorting) {
                Spacer(Modifier.width(10.dp))
                SourcePill(
                    onClick = {
                        menuRight = filterRight[0]
                        menuFrom = SourceMenu.SORT
                        menu = SourceMenu.SORT
                    },
                    selected = sort != CinemaSourceSort.ADDON_ORDER,
                    inset = 16.dp,
                    modifier = Modifier
                        .widthIn(min = 132.dp)
                        .focusRequester(sortPill)
                        .onGloballyPositioned { filterRight[0] = it.boundsInRoot().right }
                ) { ink ->
                    PillIcon(CinemaIcons.Sort, ink, Modifier.padding(end = 7.dp).size(15.dp))
                    PillText(
                        stringResource(R.string.cinema_sources_sort),
                        style = ControlPillText,
                        ink = ink,
                        alpha = 0.7f,
                        maxLines = 1
                    )
                    PillText(
                        sortName(sort),
                        style = ControlPillText,
                        ink = ink,
                        maxLines = 1,
                        modifier = Modifier.padding(start = 6.dp)
                    )
                }
                Spacer(Modifier.width(10.dp))
                SourcePill(
                    onClick = {
                        menuRight = filterRight[1]
                        menuFrom = SourceMenu.RESOLUTION
                        menu = SourceMenu.ROOT
                    },
                    selected = filters.narrows || language != null,
                    inset = 16.dp,
                    modifier = Modifier
                        .widthIn(min = 120.dp)
                        .focusRequester(filterPill)
                        .onGloballyPositioned { filterRight[1] = it.boundsInRoot().right }
                ) { ink ->
                    PillIcon(CinemaIcons.Filter, ink, Modifier.padding(end = 7.dp).size(15.dp))
                    PillText(stringResource(R.string.cinema_sources_filters), ControlPillText, ink, maxLines = 1)
                    val active = filters.activeCount + (if (language != null) 1 else 0)
                    if (active > 0) SourceCount(active.toString(), ink)
                }
            }
        }

        // The add-ons, one tab each.
        Row(
            Modifier
                .padding(start = ContentStart - 18.dp, end = CinemaTokens.SideMargin, top = 100.dp - controlsHeight)
                .fillMaxWidth()
                .focusGroup()
                // Down goes back to the result that was left, not whichever is nearest the pill.
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (native.keyCode != KeyEvent.KEYCODE_DPAD_DOWN || sourceCount == 0 || menu != null) false
                    else {
                        if (native.action == KeyEvent.ACTION_DOWN && native.repeatCount == 0) {
                            focusSource(focusedSourceIndex.coerceIn(0, sourceCount - 1))
                        }
                        true
                    }
                },
            verticalAlignment = Alignment.CenterVertically
        ) {
            LazyRow(
                state = tabState,
                modifier = Modifier
                    .weight(1f)
                    .fadeEnd { tabState.canScrollForward }
                    .focusRestorer(selectedTab)
                    .focusGroup(),
                contentPadding = PaddingValues(start = 18.dp, end = 12.dp, top = 5.dp, bottom = 5.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                item(key = "\u0000refresh") {
                    SourcePill(onClick = onRefresh, inset = 10.dp) { ink ->
                        PillIcon(
                            CinemaIcons.Replay, ink, Modifier.size(13.dp), stringResource(R.string.cinema_sources_refresh)
                        )
                    }
                }
                item(key = "\u0000all") {
                    SourcePill(
                        onClick = {
                            onAddonSelected(null)
                            startOver()
                        },
                        selected = state.selectedAddonFilter == null,
                        modifier = Modifier
                            .focusRequester(allTab)
                            .then(if (state.selectedAddonFilter == null) Modifier.focusRequester(selectedTab) else Modifier)
                    ) { ink ->
                        PillText(stringResource(R.string.stream_filter_all), SourceText.Pill, ink)
                        if (state.allStreams.isNotEmpty()) SourceCount(state.allStreams.size.toString(), ink)
                    }
                }
                itemsIndexed(tabs, key = { _, tab -> "tab:${tab.name}" }) { _, tab ->
                    SourcePill(
                        onClick = {
                            if (tab.name in state.availableAddons) {
                                onAddonSelected(tab.name)
                                startOver()
                            }
                        },
                        selected = state.selectedAddonFilter == tab.name,
                        modifier = if (state.selectedAddonFilter == tab.name) Modifier.focusRequester(selectedTab) else Modifier
                    ) { ink ->
                        logos[tab.name]?.let { logo ->
                            AsyncImage(
                                model = logo,
                                contentDescription = null,
                                contentScale = ContentScale.Fit,
                                modifier = Modifier.padding(end = 6.dp).size(15.dp)
                            )
                        }
                        PillText(tab.name, SourceText.Pill, ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val count = counts[tab.name]
                        when {
                            count != null -> SourceCount(count.toString(), ink)
                            tab.status == SourceChipStatus.LOADING ->
                                SourceSpinner(ink, Modifier.padding(start = 7.dp).size(11.dp))
                            tab.status == SourceChipStatus.ERROR ->
                                SourceCount(stringResource(R.string.cinema_sources_failed), ink)
                            else -> SourceCount(stringResource(R.string.cinema_sources_none), ink)
                        }
                    }
                }
            }
        }

        val focusCentreInListPx = with(density) {
            (HomeSourceFocusCentre - listTop).toPx()
        }
        val spec = remember(listState, focusCentreInListPx) {
            object : BringIntoViewSpec {
                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override val scrollAnimationSpec: AnimationSpec<Float> = CinemaTokens.homeFollow
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                    val distance = offset + size / 2f - focusCentreInListPx
                    return when {
                        abs(distance) < 1f -> 0f
                        distance < 0f && !listState.canScrollBackward -> 0f
                        distance > 0f && !listState.canScrollForward -> 0f
                        else -> distance
                    }
                }
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .padding(start = ContentStart - 20.dp, top = listTop)
                    .fillMaxSize()
                    .onFocusChanged { listFocused = it.hasFocus }
                    .focusGroup(),
                contentPadding = PaddingValues(start = 20.dp, end = CinemaTokens.SideMargin, top = 9.dp, bottom = 27.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (shared != null && sharedStream != null) {
                    item(key = "\u0000shared", contentType = "source") {
                        SourceRow(
                            source = shared,
                            note = stringResource(R.string.party_shared_by, sharedStream.hostName),
                            onFocus = rowFocus,
                            onClick = { onSharedSelected(sharedStream.stream) },
                            onSide = rowStep,
                            onVertical = rowMove,
                            showEdge = display.showQualityEdge,
                            modifier = Modifier
                                .focusRequester(sourceFocusRequesters.getOrPut("\u0000shared") { FocusRequester() })
                                .onFocusChanged { if (it.hasFocus) focusedSourceIndex = 0 }
                                .focusRequester(firstRow)
                        )
                    }
                }
                best?.let { pick ->
                    item(key = "\u0000best", contentType = "best") {
                        BestMatchSourceCard(
                            source = pick,
                            artwork = state.backdrop ?: state.poster,
                            onFocus = rowFocus,
                            onClick = { latestOnSelected(pick.stream) },
                            onLongPress = onDownload?.let { d -> { d(pick.stream) } },
                            onSide = rowStep,
                            onVertical = rowMove,
                            modifier = Modifier
                                .padding(bottom = 6.dp)
                                .focusRequester(sourceFocusRequesters.getOrPut("\u0000best") { FocusRequester() })
                                .onFocusChanged { if (it.hasFocus) focusedSourceIndex = leadKeys.indexOf("\u0000best") }
                                .then(if (leadKeys.firstOrNull() == "\u0000best") Modifier.focusRequester(firstRow) else Modifier)
                        )
                    }
                }
                itemsIndexed(shown, key = { _, source -> source.key }, contentType = { _, _ -> "source" }) { index, source ->
                    if (index >= shown.size - 20) LaunchedEffect(shown.size) { onMoreNeeded() }
                    SourceRow(
                        source = source,
                        note = when {
                            partySource?.matches(source.stream) == true -> stringResource(R.string.party_source)
                            best?.stream === source.stream -> stringResource(R.string.cinema_sources_best_match)
                            else -> null
                        },
                        onFocus = rowFocus,
                        onClick = { latestOnSelected(source.stream) },
                        onLongPress = onDownload?.let { d -> { d(source.stream) } },
                        onSide = rowStep,
                        onVertical = rowMove,
                        showEdge = display.showQualityEdge,
                        modifier = Modifier
                            .focusRequester(sourceFocusRequesters.getOrPut(source.key) { FocusRequester() })
                            .onFocusChanged { if (it.hasFocus) focusedSourceIndex = index + leadRows }
                            .then(if (index == 0 && leadRows == 0) Modifier.focusRequester(firstRow) else Modifier)
                            .then(if (source.key == restoreKey) Modifier.focusRequester(restoredRow) else Modifier)
                    )
                }
                if (waiting) {
                    items(if (shown.isEmpty()) 6 else 1, key = { "\u0000ghost$it" }, contentType = { "ghost" }) {
                        SourceGhostRow(it)
                    }
                } else if (shown.isEmpty() && shared == null && sourcesOf === state.filteredStreams) {
                    item(key = "\u0000empty") {
                        // Results came, but none is left once filtered.
                        val filtered = sources.isNotEmpty()
                        val searching = query.isNotBlank() && filtered
                        LaunchedEffect(Unit) { current = null }
                        NoSources(
                            text = when {
                                searching -> stringResource(R.string.cinema_sources_search_none)
                                filtered -> stringResource(R.string.cinema_sources_no_match)
                                state.error != null -> state.error.toString()
                                else -> stringResource(R.string.stream_no_streams_hint)
                            },
                            action = stringResource(
                                when {
                                    searching -> R.string.cinema_sources_search_clear
                                    filtered -> R.string.cinema_sources_clear
                                    else -> R.string.cinema_search_retry
                                }
                            ),
                            onClick = {
                                if (searching) {
                                    query = ""
                                    toTop = true
                                } else if (filtered) {
                                    language = null
                                    // Keep cams out, unless they are all there is.
                                    val allLow = sources.all { it.info.isLowQuality }
                                    setFilters(SmartStreamFilters(hideLowQuality = !allLow))
                                    toTop = true
                                } else {
                                    onRetry()
                                }
                            }
                        )
                    }
                }
            }
        }

        SourceMenuPanel(menu, menuRight, menuFrom) { which ->
            val all = stringResource(R.string.stream_filter_all)
            val any = stringResource(R.string.cinema_filter_any)
            val backToFilters = { menu = SourceMenu.ROOT }
            when (which) {
                SourceMenu.ROOT -> {
                    val names = SourceMenu.entries.associateWith { menuName(it) }
                    val sizeValue = filters.maxSizeGb?.let { stringResource(R.string.cinema_filter_under_gb, it) } ?: any
                    val instantLabel = stringResource(R.string.cinema_filter_instant_only)
                    val lowLabel = stringResource(R.string.cinema_filter_hide_low_quality)
                    val clearLabel = stringResource(R.string.cinema_filter_clear_all)
                    val languageValue = language?.let { languageName(it) } ?: all
                    buildList<CinemaMenuRow> {
                        listOf(
                            SourceMenu.RESOLUTION to summary(filters.resolutions.sortedByDescending { it.lines }.map { it.label }, any),
                            SourceMenu.HDR to summary(filters.hdr.map { it.label }, any),
                            SourceMenu.VIDEO to summary(filters.codecs.map { it.label }, any),
                            SourceMenu.AUDIO to summary(filters.audio.map { it.label }, any),
                            SourceMenu.SOURCE to summary(filters.sources.sortedByDescending { it.rank }.map { it.label }, any),
                            SourceMenu.LANGUAGE to languageValue,
                            SourceMenu.SIZE to sizeValue,
                        ).forEach { (page, value) ->
                            add(CinemaMenuRow.Open(page.name, names.getValue(page), value) {
                                menuFrom = page
                                menu = page
                            })
                        }
                        add(CinemaMenuRow.Divider("toggles"))
                        add(CinemaMenuRow.Choice("instant", instantLabel, filters.instantOnly) {
                            setFilters(filters.copy(instantOnly = !filters.instantOnly))
                            startOver()
                        })
                        add(CinemaMenuRow.Choice("lowq", lowLabel, filters.hideLowQuality) {
                            setFilters(filters.copy(hideLowQuality = !filters.hideLowQuality))
                            startOver()
                        })
                        if (filters.activeCount > 0 || language != null) {
                            add(CinemaMenuRow.Choice("clear", clearLabel) {
                                setFilters(SmartStreamFilters())
                                language = null
                                startOver()
                                closeMenu()
                            })
                        }
                    }
                }
                SourceMenu.RESOLUTION -> multiChoice(
                    SmartResolution.entries.reversed(), filters.resolutions, any, { it.label },
                    onClear = { setFilters(filters.copy(resolutions = emptySet())); startOver() },
                    onToggle = { setFilters(filters.copy(resolutions = filters.resolutions.toggle(it))); startOver() }
                )
                SourceMenu.HDR -> multiChoice(
                    SmartHdrFilter.entries, filters.hdr, any, { it.label },
                    onClear = { setFilters(filters.copy(hdr = emptySet())); startOver() },
                    onToggle = { setFilters(filters.copy(hdr = filters.hdr.toggle(it))); startOver() }
                )
                SourceMenu.VIDEO -> multiChoice(
                    listOf(SmartCodec.HEVC, SmartCodec.H264, SmartCodec.AV1), filters.codecs, any, { it.label },
                    onClear = { setFilters(filters.copy(codecs = emptySet())); startOver() },
                    onToggle = { setFilters(filters.copy(codecs = filters.codecs.toggle(it))); startOver() }
                )
                SourceMenu.AUDIO -> multiChoice(
                    SmartAudio.entries, filters.audio, any, { it.label },
                    onClear = { setFilters(filters.copy(audio = emptySet())); startOver() },
                    onToggle = { setFilters(filters.copy(audio = filters.audio.toggle(it))); startOver() }
                )
                SourceMenu.SOURCE -> multiChoice(
                    listOf(SmartSource.REMUX, SmartSource.BLURAY, SmartSource.WEBDL, SmartSource.WEBRIP),
                    filters.sources, any, { it.label },
                    onClear = { setFilters(filters.copy(sources = emptySet())); startOver() },
                    onToggle = { setFilters(filters.copy(sources = filters.sources.toggle(it))); startOver() }
                )
                SourceMenu.LANGUAGE -> {
                    val options = remember(sources) {
                        sources.flatMap { it.languages }.groupingBy { it }.eachCount().entries
                            .sortedByDescending { it.value }.map { it.key }
                    }
                    listOf(CinemaMenuRow.Choice("all", all, language == null) { language = null; startOver(); backToFilters() }) +
                        options.map { option ->
                            CinemaMenuRow.Choice(option, languageName(option), language == option) {
                                language = option
                                startOver()
                                backToFilters()
                            }
                        }
                }
                SourceMenu.SIZE -> {
                    val labels = SmartStreamFilters.SizeChoicesGb.associateWith { stringResource(R.string.cinema_filter_under_gb, it) }
                    (listOf<Int?>(null) + SmartStreamFilters.SizeChoicesGb).map { gb ->
                        CinemaMenuRow.Choice("size:$gb", gb?.let { labels.getValue(it) } ?: any, filters.maxSizeGb == gb) {
                            setFilters(filters.copy(maxSizeGb = gb))
                            startOver()
                            backToFilters()
                        }
                    }
                }
                SourceMenu.SORT -> CinemaSourceSort.entries.map { option ->
                    CinemaMenuRow.Choice(option.name, sortName(option), sort == option) {
                        pickedSort = option
                        smartStore.update { if (it.rememberChoices) it.copy(sort = option) else it }
                        // The list underneath may be in a sort remembered from the other layout.
                        if (option == CinemaSourceSort.ADDON_ORDER) onAddonOrder()
                        startOver()
                        closeMenu()
                    }
                }
            }
        }
    }
}

private val ControlPillText = cinemaText(13f, 17f, FontWeight.SemiBold)

private fun summary(labels: List<String>, none: String): String =
    if (labels.isEmpty()) none else labels.joinToString(", ")

/** A page of a filter where any number can be ticked, with Any on top to clear them. */
private fun <T> multiChoice(
    options: List<T>,
    selected: Set<T>,
    any: String,
    label: (T) -> String,
    onClear: () -> Unit,
    onToggle: (T) -> Unit
): List<CinemaMenuRow> =
    listOf<CinemaMenuRow>(CinemaMenuRow.Choice("any", any, selected.isEmpty(), onClick = onClear)) +
        options.map { option ->
            CinemaMenuRow.Choice(option.toString(), label(option), option in selected) { onToggle(option) }
        }

@Composable
private fun SourceMenuPanel(
    menu: SourceMenu?,
    right: Float,
    from: SourceMenu,
    rows: @Composable (SourceMenu) -> List<CinemaMenuRow>
) {
    var last by remember { mutableStateOf<SourceMenu?>(null) }
    LaunchedEffect(menu) { if (menu != null) last = menu }
    val which = menu ?: last ?: return
    val open = animateFloatAsState(
        if (menu != null && last != null) 1f else 0f,
        tween(if (menu != null) 80 else 180),
        label = "sourceMenu",
        finishedListener = { if (it == 0f) last = null }
    )
    val width = with(LocalDensity.current) { 226.dp.toPx() }
    CinemaPlayerMenu(
        title = menuName(which),
        startKey = if (which == SourceMenu.ROOT) from.name else null,
        page = which,
        rows = rows(which),
        open = menu != null,
        width = 226.dp,
        growsFrom = TransformOrigin(0.8f, 0f),
        modifier = Modifier
            .padding(top = 100.dp)
            .offset { IntOffset((right - width).roundToInt(), 0) }
            .graphicsLayer { alpha = open.value }
    )
}

@Composable
private fun menuName(menu: SourceMenu): String = stringResource(
    when (menu) {
        SourceMenu.ROOT -> R.string.cinema_sources_filters
        SourceMenu.RESOLUTION -> R.string.cinema_filter_resolution
        SourceMenu.HDR -> R.string.cinema_filter_hdr
        SourceMenu.VIDEO -> R.string.cinema_filter_video
        SourceMenu.AUDIO -> R.string.cinema_filter_audio
        SourceMenu.SOURCE -> R.string.cinema_filter_source
        SourceMenu.LANGUAGE -> R.string.cinema_player_language
        SourceMenu.SIZE -> R.string.cinema_filter_file_size
        SourceMenu.SORT -> R.string.cinema_sources_sort
    }
)

@Composable
internal fun sortName(sort: CinemaSourceSort): String = stringResource(
    when (sort) {
        CinemaSourceSort.BEST_MATCH -> R.string.cinema_sources_best_match
        CinemaSourceSort.RECOMMENDED -> R.string.cinema_sources_recommended
        CinemaSourceSort.ADDON_ORDER -> R.string.cinema_sources_addon_order
        CinemaSourceSort.QUALITY -> R.string.cinema_sources_quality
        CinemaSourceSort.LARGEST -> R.string.cinema_sources_largest
        CinemaSourceSort.SMALLEST -> R.string.cinema_sources_smallest
    }
)

/** Fades the last 36 dp while there is more to scroll to. */
private fun Modifier.fadeEnd(more: () -> Boolean): Modifier = this
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        if (more()) {
            val from = size.width - 36.dp.toPx()
            drawRect(
                Brush.horizontalGradient(listOf(Color.Black, Color.Transparent), startX = from, endX = size.width),
                topLeft = Offset(from, 0f),
                size = Size(size.width - from, size.height),
                blendMode = BlendMode.DstIn
            )
        }
    }
