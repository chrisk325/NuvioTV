package com.nuvio.tv.ui.screens.stream

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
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
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.core.party.PartySource
import com.nuvio.tv.core.party.matches
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.detail.softBackdropRequest
import com.nuvio.tv.ui.screens.home.cinema.TitleArt
import com.nuvio.tv.ui.screens.player.CinemaMenuRow
import com.nuvio.tv.ui.screens.player.CinemaPlayerMenu
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private val PageShade =
    Brush.verticalGradient(listOf(Color.Black.copy(alpha = 0.18f), Color.Black.copy(alpha = 0.45f)))
private val SourceListTop = 122.dp
private val PosterWidth = 192.dp
private val PosterHeight = 288.dp
private val PosterShape = RoundedCornerShape(12.dp)
private val ContentStart = 288.dp
private val HomeSourceFocusCentre = 260.dp
private val SourceRowHeight = 52.dp

private enum class SourceMenu { ROOT, QUALITY, LANGUAGE, SORT }

/**
 * Where a title can be played from. It shows what [StreamScreen] has found and reports choices back;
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
    onAddonOrder: () -> Unit = {}
) {
    var height by rememberSaveable { mutableStateOf<Int?>(null) }
    var language by rememberSaveable { mutableStateOf<String?>(null) }
    var sort by rememberSaveable { mutableStateOf(CinemaSourceSort.ADDON_ORDER) }
    // The list underneath may be in a sort remembered from the other layout; the default here is the add-ons' order.
    LaunchedEffect(Unit) { if (sort == CinemaSourceSort.ADDON_ORDER) onAddonOrder() }
    var menu by remember { mutableStateOf<SourceMenu?>(null) }
    var menuRight by remember { mutableFloatStateOf(0f) }
    var menuFrom by remember { mutableStateOf(SourceMenu.QUALITY) }
    val filterRight = remember { floatArrayOf(0f) }
    var current by remember { mutableStateOf<CinemaSource?>(null) }
    // Until a key is pressed the page keeps the best result under focus as better ones arrive.
    var steered by rememberSaveable { mutableStateOf(false) }

    val known = remember { HashMap<Stream, CinemaSource>() }
    var sources by remember { mutableStateOf(emptyList<CinemaSource>()) }
    var sourcesOf by remember { mutableStateOf<List<Stream>?>(null) }
    LaunchedEffect(state.filteredStreams) {
        val streams = state.filteredStreams
        sources = withContext(Dispatchers.Default) { synchronized(known) { cinemaSources(streams, known) } }
        sourcesOf = streams
    }
    // The add-on order is the order results arrive in, so it needs no more of them than the default.
    val narrowed = height != null || language != null ||
        (sort != CinemaSourceSort.RECOMMENDED && sort != CinemaSourceSort.ADDON_ORDER)
    val shown = remember(sources, height, language, sort) { sources.pick(height, language, sort) }
    // Results come a page at a time; a filter or a sort has to see all of them.
    LaunchedEffect(narrowed, state.filteredStreams.size) { if (narrowed) onMoreNeeded() }

    val shared = remember(sharedStream) {
        sharedStream?.let { cinemaSources(listOf(it.stream), HashMap()).first() }
    }
    val listState = rememberLazyListState()
    val density = LocalDensity.current
    val defaultBringIntoViewSpec = LocalBringIntoViewSpec.current
    val sourceFocusRequesters = remember { HashMap<String, FocusRequester>() }
    val sourceMoveScope = rememberCoroutineScope()
    var focusedSourceIndex by remember { mutableIntStateOf(0) }
    var pendingSourceIndex by remember { mutableStateOf<Int?>(null) }
    var sourceMoveJob by remember { mutableStateOf<Job?>(null) }
    val firstRow = remember { FocusRequester() }
    val restoredRow = remember { FocusRequester() }
    val allTab = remember { FocusRequester() }
    val filterPill = remember { FocusRequester() }
    var restoreKey by remember { mutableStateOf<String?>(null) }
    val sharedRows = if (shared != null) 1 else 0
    val sourceCount = shown.size + sharedRows

    val focusSource: (Int) -> Unit = { target ->
        if (target in 0 until sourceCount) {
                val key = if (sharedRows == 1 && target == 0) "\u0000shared" else shown[target - sharedRows].key
                val requester = sourceFocusRequesters.getOrPut(key) { FocusRequester() }
                val targetIsVisible = listState.layoutInfo.visibleItemsInfo.any { it.index == target }
                if (targetIsVisible) {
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
                    // A lazy row outside composition needs one scroll to mount
                    // it. Coalesce held-key repeats to the newest destination
                    // instead of restarting this animation on every repeat.
                    pendingSourceIndex = target
                    if (sourceMoveJob?.isActive != true) {
                        sourceMoveJob = sourceMoveScope.launch {
                            while (true) {
                                val destination = pendingSourceIndex ?: break
                                val destinationKey = if (sharedRows == 1 && destination == 0) {
                                    "\u0000shared"
                                } else {
                                    shown.getOrNull(destination - sharedRows)?.key ?: break
                                }
                                val destinationRequester = sourceFocusRequesters.getOrPut(destinationKey) { FocusRequester() }
                                val focusCentreInListPx = with(density) {
                                    (HomeSourceFocusCentre - SourceListTop).toPx()
                                }
                                val scrollOffsetPx = with(density) {
                                    (SourceRowHeight / 2).roundToPx() - focusCentreInListPx.roundToInt()
                                }
                                listState.scrollToItem(destination, scrollOffset = scrollOffsetPx)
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

    val moveSourceFocus: (Int, Boolean) -> Unit = { direction, held ->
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
    LaunchedEffect(shown, shared, shouldRestore) {
        if (shouldRestore) {
            if (sourcesOf == null || shown.isEmpty()) return@LaunchedEffect
            val wanted = state.filteredStreams.getOrNull(restoreIndex)
            val index = shown.indexOfFirst { it.stream === wanted }.coerceAtLeast(0)
            val key = shown[index].key
            restoreKey = key
            listState.scrollToItem((index + sharedRows - 2).coerceAtLeast(0))
            snapshotFlow { listState.layoutInfo.visibleItemsInfo.any { it.key == key } }.first { it }
            runCatching { restoredRow.requestFocusAfterFrames() }
            steered = true
            onRestored()
        } else if (!steered && (shown.isNotEmpty() || shared != null)) {
            listState.scrollToItem(0)
            runCatching { firstRow.requestFocusAfterFrames() }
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

    // The menu has to stop holding focus before the pill can take it back.
    val closeMenu = {
        menu = null
        sourceMoveScope.launch { filterPill.requestFocusAfterFrames(frames = 1) }
        Unit
    }
    BackHandler(enabled = menu != null) { if (menu == SourceMenu.ROOT) closeMenu() else menu = SourceMenu.ROOT }

    Box(
        Modifier
            .fillMaxSize()
            .background(CinemaTokens.Page)
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == KeyEvent.ACTION_DOWN && native.keyCode != KeyEvent.KEYCODE_BACK) steered = true
                false
            }
    ) {
        val context = LocalContext.current
        val art = state.backdrop ?: state.poster
        AsyncImage(
            model = remember(art) { softBackdropRequest(context, art) },
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        Box(Modifier.fillMaxSize().background(PageShade))
        if (onDownload != null) {
            Text(
                "Hold OK on a source to download",
                style = SourceText.Detail,
                color = Color.White.copy(alpha = 0.5f),
                modifier = Modifier.align(Alignment.BottomStart).padding(start = CinemaTokens.SideMargin, bottom = 14.dp)
            )
        }

        Column(
            Modifier
                .padding(start = CinemaTokens.SideMargin, top = 36.dp)
                .width(PosterWidth)
                .fillMaxHeight()
        ) {
            val poster = state.poster
            if (poster.isNullOrBlank()) {
                TitleArt(state.title, state.logo, maxWidth = 190.dp, maxHeight = 85.dp, fontSize = 26f)
            } else {
                AsyncImage(
                    model = poster,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.size(PosterWidth, PosterHeight).clip(PosterShape)
                )
            }
            Spacer(Modifier.height(12.dp))
            SourceTitleLines(state, resumeText)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = 0.15f)))
            Spacer(Modifier.height(8.dp))
            SourceFacts(current, waiting, tabs)
        }

        Text(
            stringResource(R.string.cinema_sources_title),
            style = SourceText.Heading,
            color = Color.White,
            maxLines = 1,
            modifier = Modifier.padding(start = ContentStart, top = 38.dp)
        )

        // One row: the add-ons scroll, Filter stays at the end.
        Row(
            Modifier
                .padding(start = ContentStart - 18.dp, end = CinemaTokens.SideMargin, top = 74.dp)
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
                        Icon(
                            CinemaIcons.Replay, stringResource(R.string.cinema_sources_refresh),
                            tint = ink, modifier = Modifier.size(13.dp)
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
                        Text(stringResource(R.string.stream_filter_all), style = SourceText.Pill, color = ink)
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
                        Text(tab.name, style = SourceText.Pill, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
            SourcePill(
                onClick = {
                    menuRight = filterRight[0]
                    menuFrom = SourceMenu.QUALITY
                    menu = SourceMenu.ROOT
                },
                selected = narrowed,
                modifier = Modifier
                    .focusRequester(filterPill)
                    .onGloballyPositioned { filterRight[0] = it.boundsInRoot().right }
            ) { ink ->
                Icon(CinemaIcons.Filter, null, tint = ink, modifier = Modifier.padding(end = 6.dp).size(13.dp))
                Text(stringResource(R.string.cinema_sources_filter), style = SourceText.Pill, color = ink, maxLines = 1)
            }
        }

        val focusCentreInListPx = with(density) {
            (HomeSourceFocusCentre - SourceListTop).toPx()
        }
        val spec = remember(defaultBringIntoViewSpec, focusCentreInListPx) {
            object : BringIntoViewSpec {
                @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
                override val scrollAnimationSpec = defaultBringIntoViewSpec.scrollAnimationSpec
                override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
                    offset + size / 2f - focusCentreInListPx
            }
        }
        CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .padding(start = ContentStart - 20.dp, top = SourceListTop)
                    .fillMaxSize()
                    .focusGroup(),
                contentPadding = PaddingValues(start = 20.dp, end = CinemaTokens.SideMargin, top = 9.dp, bottom = 27.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                if (shared != null && sharedStream != null) {
                    item(key = "\u0000shared", contentType = "source") {
                        SourceRow(
                            source = shared,
                            note = stringResource(R.string.party_shared_by, sharedStream.hostName),
                            onFocus = { current = it },
                            onClick = { onSharedSelected(sharedStream.stream) },
                            onSide = step,
                            onVertical = moveSourceFocus,
                            modifier = Modifier
                                .focusRequester(sourceFocusRequesters.getOrPut("\u0000shared") { FocusRequester() })
                                .onFocusChanged { if (it.hasFocus) focusedSourceIndex = 0 }
                                .focusRequester(firstRow)
                        )
                    }
                }
                itemsIndexed(shown, key = { _, source -> source.key }, contentType = { _, _ -> "source" }) { index, source ->
                    if (index >= shown.size - 20) LaunchedEffect(shown.size) { onMoreNeeded() }
                    SourceRow(
                        source = source,
                        note = if (partySource?.matches(source.stream) == true) stringResource(R.string.party_source) else null,
                        onFocus = { current = it },
                        onClick = { onSelected(source.stream) },
                        onLongPress = onDownload?.let { d -> { d(source.stream) } },
                        onSide = step,
                        onVertical = moveSourceFocus,
                        modifier = Modifier
                            .focusRequester(sourceFocusRequesters.getOrPut(source.key) { FocusRequester() })
                            .onFocusChanged { if (it.hasFocus) focusedSourceIndex = index + sharedRows }
                            .then(if (index == 0 && shared == null) Modifier.focusRequester(firstRow) else Modifier)
                            .then(if (source.key == restoreKey) Modifier.focusRequester(restoredRow) else Modifier)
                    )
                }
                if (waiting) {
                    items(if (shown.isEmpty()) 6 else 1, key = { "\u0000ghost$it" }, contentType = { "ghost" }) {
                        SourceGhostRow(it)
                    }
                } else if (shown.isEmpty() && shared == null && sourcesOf === state.filteredStreams) {
                    item(key = "\u0000empty") {
                        val filtered = height != null || language != null
                        LaunchedEffect(Unit) { current = null }
                        NoSources(
                            text = when {
                                filtered -> stringResource(R.string.cinema_sources_no_match)
                                state.error != null -> state.error.toString()
                                else -> stringResource(R.string.stream_no_streams_hint)
                            },
                            action = stringResource(
                                if (filtered) R.string.cinema_sources_clear else R.string.cinema_search_retry
                            ),
                            onClick = {
                                if (filtered) {
                                    height = null
                                    language = null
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
            when (which) {
                SourceMenu.ROOT -> listOf(SourceMenu.QUALITY, SourceMenu.LANGUAGE, SourceMenu.SORT).map { page ->
                    val value = when (page) {
                        SourceMenu.QUALITY -> height?.let { heightName(it) } ?: all
                        SourceMenu.LANGUAGE -> language?.let { languageName(it) } ?: all
                        else -> sortName(sort)
                    }
                    CinemaMenuRow.Open(page.name, menuName(page), value) {
                        menuFrom = page
                        menu = page
                    }
                }
                SourceMenu.QUALITY -> {
                    val options = remember(sources) { sources.map { it.height }.distinct().sortedDescending() }
                    listOf(CinemaMenuRow.Choice("all", all, height == null) { height = null; startOver(); closeMenu() }) +
                        options.map { option ->
                            CinemaMenuRow.Choice("$option", heightName(option), height == option) {
                                height = option
                                startOver()
                                closeMenu()
                            }
                        }
                }
                SourceMenu.LANGUAGE -> {
                    val options = remember(sources) {
                        sources.flatMap { it.languages }.groupingBy { it }.eachCount().entries
                            .sortedByDescending { it.value }.map { it.key }
                    }
                    listOf(CinemaMenuRow.Choice("all", all, language == null) { language = null; startOver(); closeMenu() }) +
                        options.map { option ->
                            CinemaMenuRow.Choice(option, languageName(option), language == option) {
                                language = option
                                startOver()
                                closeMenu()
                            }
                        }
                }
                SourceMenu.SORT -> CinemaSourceSort.entries.map { option ->
                    CinemaMenuRow.Choice(option.name, sortName(option), sort == option) {
                        sort = option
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
        tween(if (menu != null) 220 else 140),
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
        modifier = Modifier
            .padding(top = 118.dp)
            .offset { IntOffset((right - width).roundToInt(), 0) }
            .graphicsLayer {
                alpha = open.value
                val scale = 0.94f + 0.06f * open.value
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.8f, 0f)
            }
    )
}

@Composable
private fun menuName(menu: SourceMenu): String = stringResource(
    when (menu) {
        SourceMenu.ROOT -> R.string.cinema_sources_filter
        SourceMenu.QUALITY -> R.string.cinema_sources_quality
        SourceMenu.LANGUAGE -> R.string.cinema_player_language
        SourceMenu.SORT -> R.string.cinema_sources_sort
    }
)

@Composable
private fun sortName(sort: CinemaSourceSort): String = stringResource(
    when (sort) {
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
