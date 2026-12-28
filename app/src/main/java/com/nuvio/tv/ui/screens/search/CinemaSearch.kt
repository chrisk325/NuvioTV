package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.ui.components.rememberCardRowState
import com.nuvio.tv.ui.components.rememberRowsListState
import com.nuvio.tv.ui.screens.detail.CinemaFeed
import com.nuvio.tv.ui.screens.detail.CinemaShelf
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import com.nuvio.tv.ui.components.ArtworkPage
import com.nuvio.tv.ui.components.artworkAround
import com.nuvio.tv.ui.components.focusBackdropUrl
import com.nuvio.tv.ui.components.glass
import androidx.compose.foundation.Canvas
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.ui.geometry.CornerRadius
import android.view.KeyEvent as AndroidKeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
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
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.DpSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import com.nuvio.tv.ui.components.CinemaShadow
import com.nuvio.tv.ui.components.shadowRoom
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.LightweightBoxCard
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.screens.home.cinema.CardPicture
import com.nuvio.tv.ui.screens.home.cinema.CinemaCatalogCard
import com.nuvio.tv.ui.screens.home.cinema.CinemaGenreTile
import com.nuvio.tv.ui.screens.home.cinema.CinemaMoodTile
import com.nuvio.tv.ui.screens.home.cinema.CinemaRowKind
import com.nuvio.tv.ui.screens.home.cinema.CinemaTopic
import com.nuvio.tv.ui.screens.home.cinema.CinemaTopics
import com.nuvio.tv.ui.screens.home.cinema.cardArtRequest
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.screens.home.cinema.kindAndGenre
import com.nuvio.tv.ui.screens.home.cinema.rememberCinemaRowSpec
import com.nuvio.tv.ui.screens.home.cinema.rememberHoldKeys
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.isRtlLayout

/** Every size is half the pixel it has on a 1920 x 1080 screen. */
private object SearchSize {
    val KeysWidth = 256.dp
    val KeyWidth = 37.dp
    val KeyHeight = 38.dp
    val Pill = 33.dp

    // Where each part starts, and how far apart the rows are.
    const val BROWSE_TOP = 148.5f
    const val BROWSE_ROW = 249.5f
    const val PILLS_TOP = 132.5f
    const val PILLS_ROW = 56.5f
    const val FILTERS_ROW = 71f
    const val RESULT_ROW = 100f
}

private val Grey = Color(0xFF8D8F8E)
private val QueryEmpty = Color(0xFF6A6C6B)
private val QueryTyped = Color(0xFF959796)
private val Plate = Color(0xFF3F4040)
private val PlateFocused = Color(0xFF58595A)
private val Chosen = Color(0xFF4A4C4B)
private val Lit = Color(0xFFE8E8E8)
private val Hairline = Color(0xFF515352)
private val keyboardMotion = CinemaTokens.searchKeyboard

private val SearchPoster = PosterCardStyle(
    width = 130.dp,
    height = 195.dp,
    cornerRadius = 11.dp,
    focusedBorderWidth = 0.dp,
    focusedScale = 1f
)

/** Results fill the page width in [SEARCH_COLUMNS] columns of 16:9 cards. */
private const val SEARCH_COLUMNS = 3
private const val RESULT_ROW_GAP = 20f

private fun searchResultSize(screenWidth: Dp): DpSize {
    val width = (screenWidth - CinemaTokens.SideMargin * 2 - CinemaTokens.CardGap * (SEARCH_COLUMNS - 1)) / SEARCH_COLUMNS
    return DpSize(width, width * 9f / 16f)
}

private val Letters = ('a'..'z').map(Char::toString)
private val Digits = "1234567890-&'.!?:,@#$%+=".map(Char::toString)

private enum class SearchFilter(val label: Int) {
    TOP(R.string.cinema_search_top), MOVIES(R.string.cinema_search_movies), SHOWS(R.string.cinema_search_shows)
}

@Immutable
private class Hit(val item: MetaPreview, val source: String) {
    val key = "${item.apiType}:${item.id}"
}

private fun MetaPreview.isShow() = apiType.equals("series", ignoreCase = true) || apiType.equals("tv", ignoreCase = true)

/** Every title the add-ons found, once, the closest names first. */
private fun hitsOf(rows: List<CatalogRow>, query: String): List<Hit> {
    val seen = HashSet<String>()
    val wanted = query.lowercase()
    fun rank(name: String): Int {
        val lower = name.lowercase()
        return when {
            lower == wanted -> 0
            lower.startsWith(wanted) -> 1
            " $wanted" in lower -> 2
            else -> 3
        }
    }
    return rows.flatMap { row -> row.items.map { Hit(it, row.addonBaseUrl) } }
        .filter { !it.item.id.startsWith("__placeholder_") && seen.add(it.key) }
        .sortedBy { rank(it.item.name) }
}

private fun Hit.sourced() = item.copy(sourceAddonBaseUrl = item.sourceAddonBaseUrl?.takeIf { it.isNotBlank() } ?: source)

private fun SearchFilter.takes(item: MetaPreview) = when (this) {
    SearchFilter.TOP -> true
    SearchFilter.MOVIES -> !item.isShow()
    SearchFilter.SHOWS -> item.isShow()
}

/** What the search goes on to find comes after what was [shown], so nothing beside an open title moves. */
private fun feedOf(shown: List<Hit>, query: String, filter: SearchFilter, actions: CinemaSearchActions): CinemaFeed {
    val before = shown.map(Hit::sourced)
    val keys = shown.mapTo(HashSet()) { it.key }
    return CinemaFeed(
        titles = actions.live.map { it.catalogRows }.distinctUntilChanged().map { rows ->
            before + hitsOf(rows, query).filter { it.key !in keys && filter.takes(it.item) }.map(Hit::sourced)
        },
        more = {
            actions.live.value.catalogRows
                .filter { row -> row.hasMore && !row.isLoading && row.items.any(filter::takes) }
                .forEach(actions.onLoadMore)
        }
    )
}

/** The actions of the search page; what they do belongs to the screen. */
internal class CinemaSearchActions(
    /** The search as it goes on while a title is open over the page. */
    val live: StateFlow<SearchUiState>,
    val onQuery: (String) -> Unit,
    val onClear: () -> Unit,
    val onPick: (String) -> Unit,
    val onEnterResults: () -> Unit,
    val onVoice: (() -> Unit)?,
    val onCancelVoice: () -> Unit,
    val onFocus: (MetaPreview) -> Unit,
    val onOpen: (MetaPreview, String) -> Unit,
    val onHold: (MetaPreview, String) -> Unit,
    val onLoadMore: (CatalogRow) -> Unit,
    val onRetry: () -> Unit,
    val onTopic: (CinemaTopic, String) -> Unit,
    val onForget: (String) -> Unit,
    val onForgetAll: () -> Unit
)

/**
 * Search: letters on the left, what they find on the right. The results slide over the letters as
 * soon as focus moves to them, and back.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CinemaSearchPage(
    state: SearchUiState,
    topics: CinemaTopics,
    isWatched: (MetaPreview) -> Boolean,
    listening: Boolean,
    voiceLevel: () -> Float,
    heard: String,
    actions: CinemaSearchActions
) {
    val act by rememberUpdatedState(actions)
    val query = state.query
    // Keys can come faster than the page redraws, so typing builds on the last letter sent.
    val sent = remember { arrayOf(query) }
    LaunchedEffect(query) { sent[0] = query }
    fun send(text: String) {
        sent[0] = text
        if (text.isEmpty()) act.onClear() else act.onQuery(text)
    }
    val trimmed = query.trim()
    val searching = trimmed.length >= MIN_SEARCH_QUERY_LENGTH
    val hits = remember(state.catalogRows, trimmed) { if (searching) hitsOf(state.catalogRows, trimmed) else emptyList() }
    var filter by rememberSaveable { mutableStateOf(SearchFilter.TOP) }
    var filteredQuery by rememberSaveable { mutableStateOf(trimmed) }
    if (filteredQuery != trimmed) {
        filteredQuery = trimmed
        filter = SearchFilter.TOP
    }
    val shown = remember(hits, filter) {
        when (filter) {
            SearchFilter.TOP -> hits
            SearchFilter.MOVIES -> hits.filter { !it.item.isShow() }
            SearchFilter.SHOWS -> hits.filter { it.item.isShow() }
        }
    }

    val lines = remember(shown) { shown.chunked(SEARCH_COLUMNS) }

    var keysShown by rememberSaveable { mutableStateOf(true) }
    var returnTo by rememberSaveable { mutableStateOf<String?>(null) }
    var digits by rememberSaveable { mutableStateOf(false) }
    var typing by remember { mutableStateOf(false) }
    val requesters = remember { HashMap<String, FocusRequester>() }
    fun requester(key: String) = requesters.getOrPut(key) { FocusRequester() }
    fun focus(key: String?) = key != null && requesters[key]?.let { runCatching { it.requestFocus() }.getOrDefault(false) } == true
    var lastKey by remember { mutableStateOf("key:a") }
    fun backToKeys() = focus(lastKey) || focus("key:a") || focus("key:1") || focus("key:abc")

    // The first thing to the right of the letters.
    val entry = when {
        searching -> shown.firstOrNull()?.let { "hit:${it.key}" } ?: "filter:${filter.name}"
        topics.genres.isNotEmpty() -> "genre:${topics.genres.first().genre}"
        topics.moods.isNotEmpty() -> "mood:${topics.moods.first().name}"
        else -> state.recentSearches.firstOrNull()?.let { "recent:$it" }
    }
    fun enterResults(): Boolean {
        if (searching) act.onEnterResults()
        return focus(entry)
    }

    LaunchedEffect(Unit) {
        val wanted = returnTo
        returnTo = null
        repeat(12) {
            withFrameNanos { }
            if (wanted != null && focus(wanted)) return@LaunchedEffect
            if (it >= 2 && wanted == null && backToKeys()) return@LaunchedEffect
        }
        if (wanted != null) backToKeys()
    }

    BackHandler(enabled = !keysShown) { backToKeys() }
    BackHandler(enabled = listening) { act.onCancelVoice() }

    val away = animateFloatAsState(if (keysShown) 0f else 1f, keyboardMotion, label = "searchKeys")
    val direction = if (isRtlLayout()) -1 else 1
    val listState = rememberRowsListState()
    val density = LocalDensity.current
    val place = com.nuvio.tv.ui.screens.home.cinema.LocalCinemaPlace.current
    LaunchedEffect(place) {
        androidx.compose.runtime.snapshotFlow {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 40
        }.collect { place.hidden = it }
    }
    androidx.compose.runtime.DisposableEffect(place) { onDispose { place.hidden = false } }
    val scrollTo = remember { mutableFloatStateOf(-1f) }
    // Tops of the list's items, so the page can be taken to an exact place.
    val firstHeights = if (searching) {
        floatArrayOf(SearchSize.PILLS_TOP, SearchSize.PILLS_ROW, SearchSize.FILTERS_ROW)
    } else {
        floatArrayOf(SearchSize.BROWSE_TOP)
    }
    val screenWidth = LocalConfiguration.current.screenWidthDp.dp
    val resultSize = remember(screenWidth) { searchResultSize(screenWidth) }
    val resultRow = resultSize.height.value + RESULT_ROW_GAP
    val rowHeight = if (searching) resultRow else SearchSize.BROWSE_ROW
    FollowFocusedRow({ scrollTo.floatValue }, searching) { target ->
        val index = listState.firstVisibleItemIndex
        var top = 0f
        repeat(index) { top += firstHeights.getOrElse(it) { rowHeight } }
        val distance = with(density) { (target - top).dp.toPx() } - listState.firstVisibleItemScrollOffset
        if (distance != 0f) listState.animateScrollBy(distance, CinemaTokens.homeScroll)
    }

    // The last result focus rested on lends the page its picture, until the search is cleared.
    var backdropItem by remember { mutableStateOf<MetaPreview?>(null) }
    LaunchedEffect(searching) { if (!searching) backdropItem = null }

    ArtworkPage(
        background = {
            com.nuvio.tv.ui.components.CinemaFocusBackdrop(
                url = backdropItem?.focusBackdropUrl(),
                poster = backdropItem?.poster,
                nearby = remember(shown, backdropItem) {
                    val index = shown.indexOfFirst { it.item.id == backdropItem?.id }
                    if (index < 0) emptyList() else shown.artworkAround(index) { it.item.focusBackdropUrl() }
                }
            )
        },
        modifier = Modifier
            .onPreviewKeyEvent { event ->
                // A real keyboard types straight into the search.
                val native = event.nativeKeyEvent
                if (typing || native.action != AndroidKeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                if (native.keyCode == AndroidKeyEvent.KEYCODE_DEL) {
                    if (query.isEmpty()) return@onPreviewKeyEvent false
                    backToKeys()
                    send(sent[0].dropLast(1))
                    return@onPreviewKeyEvent true
                }
                val typed = native.unicodeChar
                if (typed <= 32 || native.isCtrlPressed || native.isMetaPressed) {
                    if (native.keyCode != AndroidKeyEvent.KEYCODE_SPACE || query.isEmpty()) return@onPreviewKeyEvent false
                }
                backToKeys()
                send(sent[0] + typed.toChar())
                true
            }
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationX = direction * SearchSize.KeysWidth.toPx() * (1f - away.value)
                }
                .onFocusChanged { if (it.hasFocus) keysShown = false }
        ) {
            val still = remember {
                object : BringIntoViewSpec {
                    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) = 0f
                }
            }
            CompositionLocalProvider(LocalBringIntoViewSpec provides still) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize().focusGroup(),
                    contentPadding = PaddingValues(bottom = 240.dp)
                ) {
                    if (searching) {
                        results(
                            state, trimmed, filter, shown, lines, isWatched, ::requester,
                            cardSize = resultSize,
                            onFilter = { filter = it },
                            onRow = { row -> scrollTo.floatValue = if (row < 1) 0f else 130f + (row - 1) * resultRow },
                            toKeys = ::backToKeys,
                            focus = ::focus,
                            onOpen = {
                                returnTo = "hit:${it.key}"
                                CinemaShelf.set(shown.map(Hit::sourced), it.source, feedOf(shown, trimmed, filter, act))
                                act.onOpen(it.item, it.source)
                            },
                            onBackdrop = { backdropItem = it },
                            act = { act }
                        )
                    } else {
                        browse(
                            topics, state.recentSearches, ::requester,
                            onRow = { row -> scrollTo.floatValue = if (row < 1) 0f else row * SearchSize.BROWSE_ROW - 39.5f },
                            away = { away.value },
                            toKeys = ::backToKeys,
                            onTopic = { key, topic, name -> returnTo = key; act.onTopic(topic, name) },
                            act = { act }
                        )
                    }
                }
            }
        }

        // The query and the letters travel with the page.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                translationY = if (listState.firstVisibleItemIndex == 0) {
                    -listState.firstVisibleItemScrollOffset.toFloat()
                } else {
                    -size.height
                }
            }
        ) {
            QueryLine(
                query = query,
                listening = listening,
                voiceLevel = voiceLevel,
                heard = heard,
                typing = typing,
                onQuery = { send(it) },
                onDone = { typing = false; backToKeys() }
            )
            Column(
                Modifier
                    .offset(x = 36.5.dp, y = 132.dp)
                    .width(223.dp)
                    .graphicsLayer {
                        translationX = -direction * 270.dp.toPx() * away.value
                        alpha = (1f - 2f * away.value).coerceAtLeast(0f)
                    }
                    .onFocusChanged {
                        if (it.hasFocus) {
                            keysShown = true
                            scrollTo.floatValue = 0f
                        }
                    }
                    .focusGroup()
            ) {
                Keys(
                    digits = digits,
                    listening = listening,
                    voiceLevel = voiceLevel,
                    requester = ::requester,
                    onFocused = { lastKey = it },
                    toResults = ::enterResults,
                    onDigits = { digits = it },
                    onVoice = act.onVoice,
                    onSystemKeyboard = { typing = true },
                    onType = { send(sent[0] + it) },
                    onDelete = { send(sent[0].dropLast(1)) },
                    onClear = { send("") }
                )
            }
        }
    }
}

/**
 * Takes the page to the focused row. A composable of its own, so that moving a row down recomposes
 * this and not the page with every result on it, in the frame the scroll starts.
 */
@Composable
private fun FollowFocusedRow(target: () -> Float, searching: Boolean, scroll: suspend (Float) -> Unit) {
    val to = target()
    LaunchedEffect(to, searching) { if (to >= 0f) scroll(to) }
}

@Composable
private fun QueryLine(
    query: String,
    listening: Boolean,
    voiceLevel: () -> Float,
    heard: String,
    typing: Boolean,
    onQuery: (String) -> Unit,
    onDone: () -> Unit
) {
    val style = cinemaText(28f, 34f, FontWeight.Bold)
    val ink = if (query.isEmpty()) QueryEmpty else QueryTyped
    Row(
        Modifier.offset(x = 42.dp, y = 75.dp).height(34.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(15.dp)
    ) {
        if (listening) VoiceWave(voiceLevel) else Icon(CinemaIcons.Lens, null, Modifier.size(31.dp), tint = QueryEmpty)
        if (typing) {
            // The TV's own keyboard, for other languages.
            val requester = remember { FocusRequester() }
            val keyboard = LocalSoftwareKeyboardController.current
            var value by remember { mutableStateOf(TextFieldValue(query, TextRange(query.length))) }
            var entered by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                withFrameNanos { }
                runCatching { requester.requestFocus() }
                keyboard?.show()
            }
            BackHandler { keyboard?.hide(); onDone() }
            BasicTextField(
                value = value,
                onValueChange = { next ->
                    val changed = next.text != value.text
                    value = next
                    if (changed) onQuery(next.text)
                },
                singleLine = true,
                textStyle = style.copy(color = QueryTyped),
                cursorBrush = SolidColor(Color.White),
                keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions { keyboard?.hide(); onDone() },
                modifier = Modifier
                    .width(820.dp)
                    .focusRequester(requester)
                    .onFocusChanged {
                        if (it.isFocused) entered = true else if (entered) onDone()
                    }
            )
        } else {
            Text(
                text = when {
                    listening && heard.isNotEmpty() -> heard
                    listening -> stringResource(R.string.cinema_search_listening)
                    query.isEmpty() -> stringResource(R.string.cinema_search_prompt)
                    else -> query
                },
                style = style,
                color = if (listening && heard.isNotEmpty()) QueryTyped else ink,
                maxLines = 1
            )
        }
    }
}

/** Five bars that follow the voice, and breathe while it is quiet. */
@Composable
private fun VoiceWave(level: () -> Float) {
    val beat = rememberInfiniteTransition(label = "voiceWave").animateFloat(
        initialValue = 0f,
        targetValue = (2 * Math.PI).toFloat(),
        animationSpec = infiniteRepeatable(tween(900, easing = LinearEasing)),
        label = "voiceWaveBeat"
    )
    val loud = animateFloatAsState(level(), tween(90), label = "voiceWaveLevel")
    Canvas(Modifier.size(31.dp)) {
        val bar = size.width / 9f
        for (i in 0 until 5) {
            val swing = 0.5f + 0.5f * kotlin.math.sin(beat.value + i * 1.25f)
            val tall = size.height * (0.16f + 0.10f * swing + 0.70f * loud.value * (0.45f + 0.55f * swing))
            drawRoundRect(
                color = Color.White,
                topLeft = Offset(i * 2 * bar, (size.height - tall) / 2f),
                size = Size(bar, tall),
                cornerRadius = CornerRadius(bar / 2f)
            )
        }
    }
}

/** Runs [action] on this key and swallows the key when it moved focus. */
private fun Modifier.onMove(key: Int, action: () -> Boolean): Modifier = onKeyEvent {
    it.nativeKeyEvent.action == AndroidKeyEvent.ACTION_DOWN && it.nativeKeyEvent.keyCode == key && action()
}

@Composable
private fun startKey() =
    if (isRtlLayout()) AndroidKeyEvent.KEYCODE_DPAD_RIGHT else AndroidKeyEvent.KEYCODE_DPAD_LEFT

@Composable
private fun endKey() =
    if (isRtlLayout()) AndroidKeyEvent.KEYCODE_DPAD_LEFT else AndroidKeyEvent.KEYCODE_DPAD_RIGHT

/** Compact controls use their own rounded outline instead of a poster-sized shadow. */
private fun Modifier.searchShadow(shape: RoundedCornerShape, fill: Color, platter: Boolean = false): Modifier {
    if (fill.alpha == 0f) return this
    if (android.os.Build.VERSION.SDK_INT < 28) return graphicsLayer {
        this.shape = shape
        shadowElevation = (if (platter) 8.dp else 4.dp).toPx()
        clip = false
    }
    return drawWithCache {
        val radius = shape.topStart.toPx(size, this).coerceAtMost(size.height / 2f)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.BLACK
            setShadowLayer((if (platter) 24.dp else 8.dp).toPx(), 0f, 2.dp.toPx(), 0x66000000)
        }
        onDrawBehind {
            drawContext.canvas.nativeCanvas.drawRoundRect(0f, 0f, size.width, size.height, radius, radius, paint)
        }
    }
}

@Composable
private fun Plate(
    requester: FocusRequester,
    onClick: () -> Unit,
    shape: RoundedCornerShape,
    rest: Color,
    focusedColor: Color,
    modifier: Modifier = Modifier,
    scale: Float = 1f,
    onFocus: () -> Unit = {},
    label: String? = null,
    content: @Composable BoxScope.(focused: Boolean) -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val fill = if (focused) focusedColor else rest
    LightweightBoxCard(
        onClick = onClick,
        shape = shape,
        containerColor = fill,
        cinemaCustomShadow = true,
        cinemaScale = scale,
        modifier = modifier
            .searchShadow(shape, fill)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    if (it.isFocused) onFocus()
                }
            }
            .focusRequester(requester)
            .semantics { if (label != null) contentDescription = label }
    ) { content(focused) }
}

private val KeyShape = RoundedCornerShape(8.dp)
private val KeyText = cinemaText(22.5f, 27f)
private val TabText = cinemaText(13f, 16f, FontWeight.SemiBold)
private val WordText = cinemaText(14f, 17f)

@Composable
private fun Keys(
    digits: Boolean,
    listening: Boolean,
    voiceLevel: () -> Float,
    requester: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
    toResults: () -> Boolean,
    onDigits: (Boolean) -> Unit,
    onVoice: (() -> Unit)?,
    onSystemKeyboard: () -> Unit,
    onType: (String) -> Unit,
    onDelete: () -> Unit,
    onClear: () -> Unit
) {
    val end = endKey()
    Row(
        Modifier
            .padding(start = 4.5.dp, bottom = 9.dp)
            .size(215.dp, 34.dp)
            .background(Color.Black.copy(alpha = 0.12f), RoundedCornerShape(17.dp))
            .padding(4.dp)
    ) {
        val last = Modifier.onMove(end, toResults)
        KeyTab("key:abc", requester, onFocused, { onDigits(false) }, chosen = !digits, text = "abc")
        KeyTab("key:123", requester, onFocused, { onDigits(true) }, chosen = digits, text = "123")
        if (onVoice != null) {
            KeyTab(
                "key:voice", requester, onFocused, onVoice,
                chosen = listening, icon = CinemaIcons.Mic, label = stringResource(R.string.cd_voice_search),
                glow = if (listening) voiceLevel else null
            )
        }
        KeyTab(
            "key:system", requester, onFocused, onSystemKeyboard,
            chosen = false, icon = CinemaIcons.Keyboard, label = stringResource(R.string.cinema_search_keyboard),
            modifier = last
        )
    }
    (if (digits) Digits else Letters).chunked(6).forEach { line ->
        Row {
            line.forEachIndexed { column, letter ->
                val key = "key:$letter"
                Plate(
                    requester = requester(key),
                    onClick = { onType(letter) },
                    shape = KeyShape,
                    rest = Color.Transparent,
                    focusedColor = Color.White,
                    onFocus = { onFocused(key) },
                    modifier = Modifier
                        .then(if (column == line.lastIndex) Modifier.onMove(end, toResults) else Modifier)
                        .size(SearchSize.KeyWidth, SearchSize.KeyHeight)
                ) { focused ->
                    Text(
                        letter,
                        style = KeyText,
                        color = if (focused) CinemaTokens.TextOnLight else Grey,
                        modifier = Modifier.align(Alignment.Center)
                    )
                }
            }
        }
    }
    Row(
        Modifier.width(223.dp).padding(start = 9.dp, end = 7.dp, top = 5.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        WordKey("key:space", stringResource(R.string.cinema_search_space), requester, onFocused, { onType(" ") })
        Plate(
            requester = requester("key:delete"),
            onClick = onDelete,
            shape = KeyShape,
            rest = Color.Transparent,
            focusedColor = Color.White,
            onFocus = { onFocused("key:delete") },
            label = stringResource(R.string.cinema_search_delete),
            modifier = Modifier.size(39.dp, 28.dp)
        ) { focused ->
            Icon(
                CinemaIcons.Delete, null, Modifier.align(Alignment.Center).size(25.dp),
                tint = if (focused) CinemaTokens.TextOnLight else Grey
            )
        }
        WordKey(
            "key:clear", stringResource(R.string.cinema_search_clear), requester, onFocused, onClear,
            Modifier.onMove(end, toResults)
        )
    }
}

@Composable
private fun RowScope.KeyTab(
    key: String,
    requester: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
    onClick: () -> Unit,
    chosen: Boolean,
    text: String? = null,
    icon: ImageVector? = null,
    label: String? = null,
    glow: (() -> Float)? = null,
    modifier: Modifier = Modifier
) {
    Plate(
        requester = requester(key),
        onClick = onClick,
        shape = RoundedCornerShape(13.dp),
        rest = if (chosen) Chosen else Color.Transparent,
        focusedColor = if (glow != null) Color.White else Lit,
        onFocus = { onFocused(key) },
        label = label,
        modifier = modifier.weight(1f).fillMaxHeight()
    ) { focused ->
        val ink = if (focused) CinemaTokens.TextOnLight else if (chosen) Color.White else Color(0xFFA0A2A1)
        if (icon != null) {
            Icon(
                icon, null,
                Modifier.align(Alignment.Center).size(17.dp).graphicsLayer {
                    scaleX = 1f + 0.35f * (glow?.invoke() ?: 0f)
                    scaleY = scaleX
                },
                tint = ink
            )
        } else {
            Text(text.orEmpty(), style = TabText, color = ink, modifier = Modifier.align(Alignment.Center))
        }
    }
}

@Composable
private fun WordKey(
    key: String,
    text: String,
    requester: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Plate(
        requester = requester(key),
        onClick = onClick,
        shape = KeyShape,
        rest = Color.Transparent,
        focusedColor = Color.White,
        onFocus = { onFocused(key) },
        modifier = modifier.height(28.dp)
    ) { focused ->
        Text(
            text,
            style = WordText,
            color = if (focused) CinemaTokens.TextOnLight else Grey,
            maxLines = 1,
            modifier = Modifier.align(Alignment.Center).padding(horizontal = 7.dp)
        )
    }
}

/* ---- Nothing typed yet ---- */

private fun LazyListScope.browse(
    topics: CinemaTopics,
    recent: List<String>,
    requester: (String) -> FocusRequester,
    onRow: (Int) -> Unit,
    away: () -> Float,
    toKeys: () -> Boolean,
    onTopic: (key: String, topic: CinemaTopic, name: String) -> Unit,
    act: () -> CinemaSearchActions
) {
    item(key = "browse_top", contentType = "top") {
        Box(
            Modifier.fillMaxWidth().height(SearchSize.BROWSE_TOP.dp).drawBehind {
                val width = (624.dp + 256.dp * away()).toPx()
                val margin = 40.dp.toPx()
                val left = if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) size.width - margin - width else margin
                drawRect(Hairline, Offset(left, 132.dp.toPx()), Size(width, 1.dp.toPx()))
            }
        )
    }
    var row = 0
    if (topics.genres.isNotEmpty()) {
        val index = row++
        item(key = "browse_genres", contentType = "tiles") {
            BrowseRow(stringResource(R.string.cinema_search_browse), SearchSize.BROWSE_ROW.dp, { onRow(index) }) {
                itemsIndexed(topics.genres, key = { _, topic -> topic.genre }) { position, topic ->
                    val key = "genre:${topic.genre}"
                    CinemaGenreTile(
                        topic, position, SearchPoster,
                        onFocus = {},
                        onClick = { onTopic(key, topic, topic.genre) },
                        requester = requester(key),
                        modifier = if (position == 0) Modifier.onMove(startKey(), toKeys) else Modifier
                    )
                }
            }
        }
    }
    if (topics.moods.isNotEmpty()) {
        val index = row++
        item(key = "browse_moods", contentType = "tiles") {
            BrowseRow(stringResource(R.string.cinema_row_moods), SearchSize.BROWSE_ROW.dp, { onRow(index) }) {
                itemsIndexed(topics.moods, key = { _, topic -> topic.name }) { position, topic ->
                    val key = "mood:${topic.name}"
                    CinemaMoodTile(
                        topic, SearchPoster,
                        onFocus = {},
                        onClick = { onTopic(key, topic, topic.genre) },
                        requester = requester(key),
                        modifier = if (position == 0) Modifier.onMove(startKey(), toKeys) else Modifier
                    )
                }
            }
        }
    }
    if (recent.isNotEmpty()) {
        val index = row
        item(key = "browse_recent", contentType = "recent") {
            BrowseRow(stringResource(R.string.search_recent_title), 90.dp, { onRow(index) }, gap = 10.dp) {
                itemsIndexed(recent, key = { _, text -> text }) { position, text ->
                    Pill(
                        text = buildAnnotatedString { append(text) },
                        requester = requester("recent:$text"),
                        onClick = { act().onPick(text) },
                        onHold = { act().onForget(text) },
                        modifier = if (position == 0) Modifier.onMove(startKey(), toKeys) else Modifier
                    )
                }
                item(key = "\u0000clear") {
                    Pill(
                        text = stringResource(R.string.search_recent_clear).let { buildAnnotatedString { append(it) } },
                        requester = requester("recent:\u0000clear"),
                        onClick = { toKeys(); act().onForgetAll() },
                        icon = null
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun BrowseRow(
    title: String,
    height: Dp,
    onFocused: () -> Unit,
    gap: Dp = CinemaTokens.CardGap,
    content: LazyListScope.() -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    Column(
        Modifier.fillMaxWidth().height(height).onFocusChanged {
            if (focused != it.hasFocus) {
                focused = it.hasFocus
                if (focused) onFocused()
            }
        }
    ) {
        Text(
            title,
            style = cinemaText(15.5f, 17f, FontWeight.Bold),
            color = if (focused) Color.White else Color.White.copy(alpha = 0.55f),
            maxLines = 1,
            modifier = Modifier.padding(start = CinemaTokens.SideMargin, bottom = 8.5.dp)
        )
        SearchRow(gap, content)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun SearchRow(gap: Dp = CinemaTokens.CardGap, content: LazyListScope.() -> Unit) {
    CompositionLocalProvider(LocalBringIntoViewSpec provides rememberCinemaRowSpec()) {
        LazyRow(
            state = rememberCardRowState(),
            modifier = Modifier.fillMaxWidth().shadowRoom(CinemaShadow.Room).focusGroup(),
            contentPadding = PaddingValues(start = CinemaTokens.SideMargin, end = CinemaTokens.SideMargin, bottom = CinemaShadow.Room),
            horizontalArrangement = Arrangement.spacedBy(gap),
            content = content
        )
    }
}

/* ---- What was found ---- */

private fun LazyListScope.results(
    state: SearchUiState,
    query: String,
    filter: SearchFilter,
    shown: List<Hit>,
    /** [shown] in lines of the grid. */
    lines: List<List<Hit>>,
    isWatched: (MetaPreview) -> Boolean,
    requester: (String) -> FocusRequester,
    cardSize: DpSize,
    onFilter: (SearchFilter) -> Unit,
    onRow: (Int) -> Unit,
    toKeys: () -> Boolean,
    focus: (String?) -> Boolean,
    onOpen: (Hit) -> Unit,
    onBackdrop: (MetaPreview) -> Unit,
    act: () -> CinemaSearchActions
) {
    val toFilter = { focus("filter:${filter.name}") }
    val toFirst = { focus(shown.firstOrNull()?.let { "hit:${it.key}" }) }
    item(key = "results_top", contentType = "top") { Spacer(Modifier.height(SearchSize.PILLS_TOP.dp)) }
    item(key = "pills", contentType = "pills") {
        val suggestions = state.suggestions.take(8)
        Box(Modifier.fillMaxWidth().height(SearchSize.PILLS_ROW.dp).onFocusChanged { if (it.hasFocus) onRow(0) }) {
            SearchRow(10.dp) {
                itemsIndexed(suggestions, key = { index, text -> "$index$text" }) { index, text ->
                    Pill(
                        text = remember(text, query) { lit(text, query) },
                        requester = requester("pill:$index"),
                        onClick = { act().onPick(text) },
                        modifier = Modifier
                            .then(if (index == 0) Modifier.onMove(startKey(), toKeys) else Modifier)
                            .onMove(AndroidKeyEvent.KEYCODE_DPAD_DOWN, toFilter)
                    )
                }
            }
        }
    }
    item(key = "filters", contentType = "filters") {
        Filters(
            filter, requester, onFilter,
            Modifier
                .onFocusChanged { if (it.hasFocus) onRow(0) }
                .onMove(AndroidKeyEvent.KEYCODE_DPAD_DOWN, toFirst)
                .onMove(AndroidKeyEvent.KEYCODE_DPAD_UP) { focus("pill:0") },
            toKeys
        )
    }
    when {
        // Every tab is a grid of large landscape cards across the whole page.
        shown.isNotEmpty() ->
            itemsIndexed(lines, key = { _, line -> "${filter.name}:${line.first().key}" }, contentType = { _, _ -> "results" }) { row, line ->
                Row(
                    Modifier
                        .padding(start = CinemaTokens.SideMargin, bottom = RESULT_ROW_GAP.dp)
                        .onFocusChanged { if (it.hasFocus) onRow(row) },
                    horizontalArrangement = Arrangement.spacedBy(CinemaTokens.CardGap)
                ) {
                    line.forEachIndexed { column, hit ->
                        val index = row * SEARCH_COLUMNS + column
                        LandscapeResult(
                            hit.item,
                            requester("hit:${hit.key}"),
                            size = cardSize,
                            isWatched = isWatched(hit.item),
                            onFocus = {
                                onBackdrop(hit.item)
                                act().onFocus(hit.item)
                                if (filter != SearchFilter.TOP && index >= shown.size - 6) {
                                    state.catalogRows
                                        .filter { r -> r.hasMore && !r.isLoading && r.items.any { item -> item.isShow() == hit.item.isShow() } }
                                        .forEach(act().onLoadMore)
                                }
                            },
                            onClick = { onOpen(hit) },
                            onHold = { act().onHold(hit.item, hit.source) },
                            modifier = Modifier
                                .then(if (column == 0) Modifier.onMove(startKey(), toKeys) else Modifier)
                                .then(if (row == 0) Modifier.onMove(AndroidKeyEvent.KEYCODE_DPAD_UP, toFilter) else Modifier)
                        )
                    }
                }
            }

        state.isSearching || state.submittedQuery.trim() != query -> items(2, key = { "blank$it" }) {
            Row(
                Modifier.padding(start = CinemaTokens.SideMargin, bottom = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(CinemaTokens.CardGap)
            ) {
                repeat(SEARCH_COLUMNS) {
                    Box(
                        Modifier.size(cardSize.width, cardSize.height)
                            .background(Plate.copy(alpha = 0.6f), RoundedCornerShape(18.dp))
                    )
                }
            }
        }

        else -> item(key = "none", contentType = "none") {
            Column(
                Modifier.fillMaxWidth().padding(horizontal = CinemaTokens.SideMargin),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                Text(
                    state.error ?: stringResource(R.string.search_no_results_title),
                    style = cinemaText(14.5f, 18f),
                    color = Color.White
                )
                if (state.error != null) {
                    Pill(
                        text = stringResource(R.string.cinema_search_retry).let { buildAnnotatedString { append(it) } },
                        requester = requester("retry"),
                        onClick = { act().onRetry() },
                        icon = null,
                        modifier = Modifier.onMove(startKey(), toKeys)
                    )
                }
            }
        }
    }
}

/** The part of a suggestion that was typed stands out. */
private fun lit(text: String, query: String) = buildAnnotatedString {
    append(text)
    val at = text.indexOf(query, ignoreCase = true)
    if (at >= 0) addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = Color.Unspecified), at, at + query.length)
}

private val PillText = cinemaText(17f, 21f)

@Composable
private fun Pill(
    text: androidx.compose.ui.text.AnnotatedString,
    requester: FocusRequester,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onHold: (() -> Unit)? = null,
    icon: ImageVector? = CinemaIcons.Lens
) {
    Plate(
        requester = requester,
        onClick = onClick,
        shape = RoundedCornerShape(SearchSize.Pill / 2),
        rest = Plate,
        focusedColor = Lit,
        scale = 1.06f,
        modifier = modifier.then(rememberHoldKeys(onHold)).widthIn(max = 480.dp).height(SearchSize.Pill)
    ) { focused ->
        Row(
            Modifier.align(Alignment.Center).padding(start = 9.dp, end = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(9.dp)
        ) {
            val strong = if (focused) Color.Black else Color.White
            if (icon != null) Icon(icon, null, Modifier.size(16.dp), tint = strong)
            val span = text.spanStyles.firstOrNull()
            Text(
                text = remember(text, focused) {
                    if (span == null) text else buildAnnotatedString {
                        append(text.text)
                        addStyle(SpanStyle(fontWeight = FontWeight.SemiBold, color = strong), span.start, span.end)
                    }
                },
                style = PillText,
                overflow = TextOverflow.Ellipsis,
                color = if (span == null) strong else if (focused) Color(0xFF555555) else Color(0xFF8F9190),
                maxLines = 1
            )
        }
    }
}

@Composable
private fun Filters(
    filter: SearchFilter,
    requester: (String) -> FocusRequester,
    onFilter: (SearchFilter) -> Unit,
    modifier: Modifier,
    toKeys: () -> Boolean
) {
    Row(
        Modifier.fillMaxWidth().height(SearchSize.FILTERS_ROW.dp).padding(horizontal = CinemaTokens.SideMargin),
        horizontalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        val rule = Modifier.padding(top = 19.dp).weight(1f).height(1.dp).background(Hairline)
        Box(rule)
        Box(modifier.height(39.dp)) {
            // Behind the tabs, not around them: glass clips what it holds, and a focused tab grows.
            Box(Modifier.matchParentSize().glass(RoundedCornerShape(19.5.dp), CinemaTokens.GlassFill))
            Row(
                Modifier
                    .fillMaxHeight()
                    .padding(3.dp)
                    .focusGroup()
            ) {
                SearchFilter.entries.forEachIndexed { index, entry ->
                    Plate(
                        requester = requester("filter:${entry.name}"),
                        onClick = {},
                        shape = RoundedCornerShape(16.5.dp),
                        rest = if (entry == filter) Chosen else Color.Transparent,
                        focusedColor = Lit,
                        onFocus = { onFilter(entry) },
                        modifier = Modifier
                            .then(if (index == 0) Modifier.onMove(startKey(), toKeys) else Modifier)
                            .fillMaxHeight()
                    ) { focused ->
                        Text(
                            stringResource(entry.label),
                            style = cinemaText(13.5f, 17f, FontWeight.Bold),
                            color = if (focused) CinemaTokens.TextOnLight else Color.White,
                            maxLines = 1,
                            modifier = Modifier.align(Alignment.Center).padding(horizontal = 15.dp)
                        )
                    }
                }
            }
        }
        Box(rule)
    }
}

private val ResultShape = RoundedCornerShape(18.dp)
private val ResultTitle = cinemaText(14f, 18f)
private val ResultLine = cinemaText(11.25f, 16f)

/**
 * One result as a landscape card: AIOMetadata's landscape poster when it has one (it carries the
 * title's lettering, so nothing is written over it), otherwise the background with the name.
 */
@Composable
private fun LandscapeResult(
    item: MetaPreview,
    requester: FocusRequester,
    size: DpSize,
    isWatched: Boolean,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val dedicated = item.landscapePoster?.takeIf { it.isNotBlank() && it != item.background }
    val picture = (dedicated ?: item.background ?: item.landscapePoster ?: item.poster)?.takeIf { it.isNotBlank() }
    val request = remember(picture, dedicated, size, density) {
        picture?.let {
            with(density) {
                val w = size.width.roundToPx()
                val h = size.height.roundToPx()
                if (dedicated != null) cardArtRequest(context, it, w, h)
                else cardArtRequest(context, it, w, h, shadeFrom = 0.45f, shadeTo = 0.8f)
            }
        }
    }
    Plate(
        requester = requester,
        onClick = onClick,
        shape = ResultShape,
        rest = Plate,
        focusedColor = PlateFocused,
        scale = 1.03f,
        onFocus = onFocus,
        modifier = modifier.then(rememberHoldKeys(onHold)).size(size.width, size.height)
    ) {
        CardPicture(request, item.name)
        if (isWatched) {
            com.nuvio.tv.ui.components.WatchedMarker(
                Modifier.align(Alignment.TopEnd).padding(10.dp), size = 19.dp, iconSize = 17.dp
            )
        }
        if (dedicated == null) {
            Column(Modifier.align(Alignment.BottomStart).padding(start = 14.dp, end = 14.dp, bottom = 12.dp)) {
                Text(item.name, style = ResultTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = remember(item, context) {
                        listOfNotNull(
                            kindAndGenre(context, item, 1),
                            item.releaseInfo?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }
                        ).joinToString(" · ")
                    },
                    style = ResultLine,
                    color = Color.White.copy(alpha = 0.7f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun ResultCard(
    item: MetaPreview,
    requester: FocusRequester,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onHold: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    Plate(
        requester = requester,
        onClick = onClick,
        shape = ResultShape,
        rest = Plate,
        focusedColor = PlateFocused,
        scale = 1.07f,
        onFocus = onFocus,
        modifier = modifier.then(rememberHoldKeys(onHold)).size(280.dp, 80.dp)
    ) {
        Row(
            Modifier.fillMaxSize().padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            val request = remember(item.poster, density) {
                item.poster?.takeIf { it.isNotBlank() }?.let {
                    with(density) { cardArtRequest(context, it, 43.dp.roundToPx(), 64.dp.roundToPx()) }
                }
            }
            Box(Modifier.size(40.dp, 60.dp).clip(RoundedCornerShape(5.dp))) { CardPicture(request, null) }
            Column(Modifier.weight(1f)) {
                Text(item.name, style = ResultTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    text = remember(item, context) {
                        listOfNotNull(
                            kindAndGenre(context, item, 1),
                            item.releaseInfo?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }
                        ).joinToString(" · ")
                    },
                    style = ResultLine,
                    color = Color(0xFF8F9190),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
