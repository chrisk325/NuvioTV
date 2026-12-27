package com.nuvio.tv.ui.screens.home.cinema

import android.view.KeyEvent as AndroidKeyEvent
import com.nuvio.tv.ui.components.cinemaVirtualFocus
import com.nuvio.tv.ui.components.cinemaFocusShape
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL

import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.domain.repository.LibraryRepository
import com.nuvio.tv.domain.repository.WatchProgressRepository
import com.nuvio.tv.ui.components.PillText
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.glass
import com.nuvio.tv.ui.components.rowTitleMotion
import com.nuvio.tv.ui.screens.home.HomeRow
import com.nuvio.tv.ui.components.CinemaShadow
import com.nuvio.tv.ui.components.shadowRoom
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.formatHeroRuntime
import com.nuvio.tv.ui.util.localizedGenreLabel
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext

/** Space under a row's cards, down to the next title. */
internal val CinemaRowGap = 38.5.dp
internal val CinemaRowTitle = cinemaText(15.5f, 17f, FontWeight.Bold)

/** The rows Home adds between and after the catalogues. */
internal enum class CinemaExtraRow(val key: String) {
    BANNER("cinema_banner"),
    MOODS("cinema_moods"),
    LIBRARY("cinema_library"),
    TRAILERS("cinema_trailers"), COLLECTIONS("cinema_collections"),
    GENRES("cinema_genres"),
    RECENT("cinema_recent")
}

private val RankedCatalog = Regex("top|popular|trending|most.?watched|imdb", RegexOption.IGNORE_CASE)

/** What the catalogues become, from the first: two rankings, then a repeating mix. */
private val KindPattern = listOf(
    CinemaRowKind.GROWING, CinemaRowKind.GROWING, CinemaRowKind.FEATURE, CinemaRowKind.GROWING,
    CinemaRowKind.GROWING, CinemaRowKind.DATED, CinemaRowKind.NUMBERED, CinemaRowKind.GROWING
)

internal fun cinemaRowKinds(rows: List<HomeRow>): List<CinemaRowKind> {
    var rankedAtStart = 0
    var step = 0
    return rows.map { row ->
        val catalog = (row as? HomeRow.Catalog)?.row ?: return@map CinemaRowKind.GROWING
        val ranked = RankedCatalog.containsMatchIn(catalog.catalogId) || RankedCatalog.containsMatchIn(catalog.catalogName)
        when {

            ranked && rankedAtStart < 2 -> { rankedAtStart++; CinemaRowKind.NUMBERED }
            else -> KindPattern[step++ % KindPattern.size].let {
                if (it == CinemaRowKind.NUMBERED && !ranked) CinemaRowKind.GROWING else it
            }
        }
    }
}

/** Which extra rows come right after the catalogue at [index], of [count]. */
internal fun cinemaExtrasAfter(index: Int, count: Int): List<CinemaExtraRow> {
    fun at(wanted: Int) = wanted.coerceAtMost(count - 1) == index
    return buildList {
        if (at(5)) { add(CinemaExtraRow.BANNER); add(CinemaExtraRow.MOODS) }
        if (at(7)) { add(CinemaExtraRow.LIBRARY) }
        if (at(8)) {
            add(CinemaExtraRow.TRAILERS)
            add(CinemaExtraRow.COLLECTIONS)
            add(CinemaExtraRow.GENRES)
            add(CinemaExtraRow.RECENT)
        }
    }
}

@Immutable
internal class CinemaRecent(val item: WatchProgress, val detail: String?)

@Immutable
internal class CinemaHomeExtras(
    val library: List<MetaPreview> = emptyList(),
    val recent: List<CinemaRecent> = emptyList()
)

/** The rows Home draws from things the app already keeps: the library and the history. */
@HiltViewModel
internal class CinemaHomeExtrasViewModel @Inject constructor(
    libraryRepository: LibraryRepository,
    watchProgressRepository: WatchProgressRepository
) : ViewModel() {
    val extras: StateFlow<CinemaHomeExtras> = combine(
        libraryRepository.libraryItems.map { entries ->
            entries.sortedByDescending { it.listedAt }.take(ROW_LIMIT).map { it.toMetaPreview() }
        }.distinctUntilChanged(),
        watchProgressRepository.allProgress.map { all ->
            all.asSequence().filter { it.isCompleted() }.sortedByDescending { it.lastWatched }
                .distinctBy { it.contentId }.take(ROW_LIMIT).toList()
        }.distinctUntilChanged()
    ) { library, recent ->
        CinemaHomeExtras(
            library = library,
            recent = recent.map { CinemaRecent(it, it.recentDetail()) }
        )
    }
        .flowOn(Dispatchers.Default)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CinemaHomeExtras())

    private companion object {
        const val ROW_LIMIT = 20

        fun WatchProgress.recentDetail(): String? {
            val place = if (season != null && episode != null) "S$season, E$episode" else null
            val length = (duration / 60_000L).takeIf { it > 0 }?.let { formatHeroRuntime("$it min") }
            return listOfNotNull(place, length).joinToString(" · ").ifBlank { null }
        }
    }
}

/** A genre, or a mood made of genres, with posters of titles on Home to illustrate it. */
@Immutable
internal class CinemaTopic(val name: Int, val genre: String, val type: String, val posters: List<String>)

@Immutable
internal class CinemaTopics(val trailers: List<MetaPreview> = emptyList(), val moods: List<CinemaTopic> = emptyList(), val genres: List<CinemaTopic> = emptyList()) {
    companion object {
        /** What Home worked out last, for Search to browse by. */
        var last by mutableStateOf(CinemaTopics())
    }
}

private val Moods = listOf(
    R.string.cinema_mood_edge to listOf("Thriller", "Crime"),
    R.string.cinema_mood_worlds to listOf("Sci-Fi", "Science Fiction", "Fantasy", "Sci-Fi & Fantasy"),
    R.string.cinema_mood_laugh to listOf("Comedy"),
    R.string.cinema_mood_adventure to listOf("Adventure", "Action & Adventure"),
    R.string.cinema_mood_quiet to listOf("Drama"),
    R.string.cinema_mood_dark to listOf("Horror", "Mystery"),
    R.string.cinema_mood_action to listOf("Action")
)

/** Worked out off the main thread from what the catalogues have loaded so far. */
@Composable
internal fun rememberCinemaTopics(rows: List<HomeRow>): State<CinemaTopics> =
    produceState(CinemaTopics.last, rows) {
        kotlinx.coroutines.delay(300)
        value = withContext(Dispatchers.Default) {
            val byGenre = LinkedHashMap<String, MutableList<MetaPreview>>()
            val trailers = mutableListOf<MetaPreview>()
            val seen = HashSet<String>()
            for (row in rows) {
                val items = (row as? HomeRow.Catalog)?.row?.items ?: continue
                for (item in items) {
                    if (item.poster.isNullOrBlank() || item.poster == PLACEHOLDER_IMAGE_URL || !seen.add(item.id)) continue
                    if (trailers.size < 20 && (item.trailers.isNotEmpty() || item.trailerYtIds.isNotEmpty() || item.trailerUrls.isNotEmpty())) trailers.add(item)
                    item.genres.forEach { byGenre.getOrPut(it) { ArrayList() }.add(item) }
                }
            }
            fun List<MetaPreview>.mainType() = if (count { it.apiType == "series" } * 2 > size) "series" else "movie"
            CinemaTopics(
                trailers = trailers,
                moods = Moods.mapNotNull { (name, genres) ->
                    val genre = genres.firstOrNull { it in byGenre } ?: return@mapNotNull null
                    val items = genres.flatMap { byGenre[it].orEmpty() }.distinctBy { it.id }
                    if (items.size < 4) null
                    else CinemaTopic(name, genre, byGenre.getValue(genre).mainType(), items.take(4).mapNotNull { it.poster })
                },
                genres = byGenre.entries.filter { it.value.size >= 3 }.sortedByDescending { it.value.size }.take(12)
                    .mapIndexed { index, (genre, items) ->
                        CinemaTopic(0, genre, items.mainType(), listOfNotNull(items[index % items.size].poster))
                    }
            )
        }
        CinemaTopics.last = value
    }

/** A row stays still while its focused card is on screen, and moves just enough when it is not. */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
internal fun rememberCinemaRowSpec(): BringIntoViewSpec {
    val margin = with(LocalDensity.current) { CinemaTokens.SideMargin.toPx() }
    return remember(margin) {
        object : BringIntoViewSpec {
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override val scrollAnimationSpec: AnimationSpec<Float> = CinemaTokens.rowFollow
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float) =
                CinemaTokens.rowScrollDistance(offset, size, containerSize, margin)
        }
    }
}

@Composable
internal fun CinemaRowHeader(
    title: String,
    focused: State<Boolean>,
    subtitle: String? = null,
    logo: Boolean = false,
    rise: Dp = 7.5.dp
) {
    Row(
        modifier = Modifier
            .padding(start = CinemaTokens.SideMargin, end = CinemaTokens.SideMargin)
            .rowTitleMotion(focused, if (logo) 5.5.dp else rise)
            .padding(bottom = if (logo) 11.dp else 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (logo) {
            Box(
                Modifier.size(38.dp).background(Color(0xFF060606), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Image(painterResource(R.drawable.cinema_logo_large), null, Modifier.width(29.dp), contentScale = ContentScale.FillWidth)
            }
            Spacer(Modifier.width(8.5.dp))
        }
        Column {
            Text(
                text = title.ifBlank { " " },
                style = CinemaRowTitle,
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (subtitle != null) {
                Text(
                    text = subtitle,
                    style = cinemaText(13.75f, 17f, FontWeight.Normal),
                    color = Color.White.copy(alpha = 0.6f),
                    maxLines = 1,
                    modifier = Modifier.padding(top = 2.dp, bottom = 2.dp)
                )
            }
        }
    }
}

/** What a row needs to keep its place: handed down by Home, which outlives the row. */
internal class CinemaRowAnchor(
    val listState: LazyListState,
    val focusRequester: FocusRequester,
    /** A card to focus as the row appears, or -1. */
    val focusIndex: Int,
    val onItemFocused: (Int) -> Unit
)

/** A titled row of any cards, with the same focus memory as the catalogue rows. */
@OptIn(ExperimentalFoundationApi::class, androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
private fun <T> CinemaCardRow(
    title: String,
    items: List<T>,
    anchor: CinemaRowAnchor,
    key: (T) -> Any,
    subtitle: String? = null,
    rise: Dp = 7.5.dp,
    card: @Composable (index: Int, item: T, onFocus: () -> Unit, requester: FocusRequester) -> Unit
) {
    val focused = remember { mutableStateOf(false) }
    val lastIndex = remember { mutableIntStateOf(0) }
    val requesters = remember { HashMap<Int, FocusRequester>() }
    val latestFocused by rememberUpdatedState(anchor.onItemFocused)
    LaunchedEffect(anchor.focusIndex) {
        val wanted = anchor.focusIndex.takeIf { it in items.indices } ?: return@LaunchedEffect
        anchor.listState.scrollToItem(wanted)
        repeat(6) {
            withFrameNanos { }
            if (runCatching { requesters[wanted]?.requestFocus() }.getOrNull() == true) return@LaunchedEffect
        }
    }
    Column(
        Modifier
            .fillMaxWidth()
            .padding(bottom = CinemaRowGap)
            .onFocusChanged { focused.value = it.hasFocus }
    ) {
        CinemaRowHeader(title, focused, subtitle, rise = rise)
        CompositionLocalProvider(LocalBringIntoViewSpec provides rememberCinemaRowSpec()) {
            LazyRow(
                state = anchor.listState,
                modifier = Modifier
                    .shadowRoom(CinemaShadow.Room)
                    .fillMaxWidth()
                    .focusRequester(anchor.focusRequester)
                    .focusRestorer {
                        val visible = anchor.listState.layoutInfo.visibleItemsInfo
                        val index = lastIndex.intValue.takeIf { last -> visible.any { it.index == last } }
                            ?: visible.firstOrNull()?.index
                        requesters[index] ?: FocusRequester.Default
                    }
                    .focusGroup(),
                contentPadding = PaddingValues(
                    start = CinemaTokens.SideMargin,
                    end = CinemaTokens.SideMargin,
                    bottom = CinemaShadow.Room
                ),
                horizontalArrangement = Arrangement.spacedBy(CinemaTokens.CardGap)
            ) {
                itemsIndexed(items, key = { _, item -> key(item) }, contentType = { _, _ -> "card" }) { index, item ->
                    card(
                        index,
                        item,
                        { lastIndex.intValue = index; latestFocused(index) },
                        requesters.getOrPut(index) { FocusRequester() }
                    )
                }
            }
        }
    }
}

@Composable
internal fun CinemaMediaRow(
    trailers: Boolean,
    items: List<MetaPreview>,
    style: PosterCardStyle,
    anchor: CinemaRowAnchor,
    isWatched: (MetaPreview) -> Boolean,
    onClick: (MetaPreview) -> Unit,
    onHold: (MetaPreview) -> Unit,
    onFocusItem: (MetaPreview) -> Unit
) = CinemaCardRow(
    title = stringResource(if (trailers) R.string.cinema_row_trailers else R.string.nav_library),
    subtitle = if (trailers) null else stringResource(R.string.cinema_row_library_desc),
    items = items,
    anchor = anchor,
    key = { it.apiType + it.id },
    rise = 15.dp
) { _, item, onFocus, requester ->
    CinemaCatalogCard(
        item = item,
        kind = CinemaRowKind.GROWING,
        rank = 0,
        posterStyle = style,
        isWatched = isWatched(item),
        onFocus = { onFocus(); onFocusItem(it) },
        onClick = { onClick(item) },
        onHold = { onHold(item) },
        focusRequester = requester
    )
}

@Composable
internal fun CinemaRecentRow(items: List<CinemaRecent>, anchor: CinemaRowAnchor, onClick: (WatchProgress) -> Unit) =
    CinemaCardRow(
        title = stringResource(R.string.cinema_row_recent),
        items = items,
        anchor = anchor,
        key = { it.item.contentId }
    ) { _, recent, onFocus, requester ->
        CinemaWideCard(
            name = recent.item.name,
            picture = recent.item.backdrop ?: recent.item.poster,
            badge = null,
            detail = recent.detail,
            detailIcon = CinemaIcons.Replay,
            scale = 1.1f,
            onFocus = onFocus,
            onClick = { onClick(recent.item) },
            onHold = null,
            focusRequester = requester
        )
    }

private val Tints = listOf(
    0xFF0B8F6A to 0xFF1B2B52, 0xFFE0762A to 0xFF5A1B52, 0xFF3A57D6 to 0xFF101A44, 0xFFB3372F to 0xFF2A0F1E,
    0xFF8A3FD1 to 0xFF1D1247, 0xFFC9992B to 0xFF4A2309, 0xFF2394B8 to 0xFF0D2A3F, 0xFFD04A86 to 0xFF37123A,
    0xFF5A8F2E to 0xFF14301D, 0xFF6B6F7C to 0xFF1D2028
).map { (from, to) -> Brush.linearGradient(listOf(Color(from).copy(alpha = 0.82f), Color(to).copy(alpha = 0.9f))) }

/** The colour of the [index]th genre card, also worn by the page it opens. */
internal fun cinemaTint(index: Int): Brush = Tints[index.mod(Tints.size)]

private val TileName = cinemaText(15.5f, 19f, FontWeight.SemiBold)

/** Genres: one poster under a wash of colour. */
@Composable
internal fun CinemaGenresRow(
    topics: List<CinemaTopic>,
    style: PosterCardStyle,
    anchor: CinemaRowAnchor,
    onClick: (CinemaTopic) -> Unit
) = CinemaCardRow(stringResource(R.string.cinema_row_genres), topics, anchor, key = { it.genre }) { index, topic, onFocus, requester ->
    CinemaGenreTile(topic, index, style, onFocus, { onClick(topic) }, requester)
}

@Composable
internal fun CinemaGenreTile(
    topic: CinemaTopic,
    index: Int,
    style: PosterCardStyle,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    requester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val name = remember(topic.genre, context) { localizedGenreLabel(context, topic.genre) }
    CinemaTile(name, style, onFocus, onClick, requester, modifier) {
        val (w, h) = rememberPosterPixels(style)
        val picture = topic.posters.firstOrNull()
        CardPicture(remember(picture, w, h) { picture?.let { cardArtRequest(context, it, w, h) } }, null)
        Box(Modifier.fillMaxSize().background(Tints[index % Tints.size]))
        Text(
            text = name,
            style = TileName,
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 8.dp, bottom = 8.dp)
        )
    }
}

private class SmallPoster(val x: Dp, val y: Dp, val w: Dp, val h: Dp)

private val MoodPosters = listOf(
    SmallPoster(24.5.dp, 6.dp, 31.dp, 46.5.dp),
    SmallPoster(76.dp, 8.5.dp, 36.dp, 54.dp),
    SmallPoster(17.dp, 59.dp, 46.dp, 69.5.dp),
    SmallPoster(76.dp, 69.dp, 36.dp, 54.5.dp)
)
private val MoodGround = Brush.horizontalGradient(
    0f to Color(0xFF03081C), 0.45f to Color(0xFF08093A), 1f to Color(0xFF020A22)
)
private val SmallPosterShape = RoundedCornerShape(4.dp)

/** Moods: four small posters on a dark ground. */
@Composable
internal fun CinemaMoodsRow(
    topics: List<CinemaTopic>,
    style: PosterCardStyle,
    anchor: CinemaRowAnchor,
    onClick: (CinemaTopic) -> Unit
) = CinemaCardRow(stringResource(R.string.cinema_row_moods), topics, anchor, key = { it.name }) { _, topic, onFocus, requester ->
    CinemaMoodTile(topic, style, onFocus, { onClick(topic) }, requester)
}

@Composable
internal fun CinemaMoodTile(
    topic: CinemaTopic,
    style: PosterCardStyle,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    requester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val name = stringResource(topic.name)
    CinemaTile(name, style, onFocus, onClick, requester, modifier) {
        Box(Modifier.fillMaxSize().background(MoodGround))
        topic.posters.forEachIndexed { index, url ->
            val spot = MoodPosters.getOrNull(index) ?: return@forEachIndexed
            val request = remember(url, density) {
                with(density) { cardArtRequest(context, url, spot.w.roundToPx(), spot.h.roundToPx()) }
            }
            AsyncImage(
                model = request,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.offset(spot.x, spot.y).size(spot.w, spot.h).clip(SmallPosterShape)
            )
        }
        Text(
            text = name,
            style = TileName,
            color = Color.White,
            maxLines = 2,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 8.dp, bottom = 6.dp)
        )
    }
}

private val BannerButtonText = cinemaText(14f, 18f, FontWeight.SemiBold)
private val BannerGround = Color(0xFF171716)
private val BannerShade = Brush.horizontalGradient(
    0.3f to BannerGround, 0.36f to BannerGround.copy(alpha = 0.85f), 0.48f to Color.Transparent
)
private val BannerShape = RoundedCornerShape(16.dp)

/**
 * One focus target keeps vertical scrolling anchored to the full movie banner.
 */
@Composable
internal fun CinemaMoviesBanner(
    posters: List<String>,
    focusRequester: FocusRequester,
    onFocus: () -> Unit,
    onBrowse: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    val label = stringResource(R.string.cinema_banner_browse)
    val headline = stringResource(R.string.cinema_banner_title)
    Box(
        Modifier
            .fillMaxWidth()
            .padding(start = CinemaTokens.SideMargin, end = CinemaTokens.SideMargin, top = 13.5.dp, bottom = CinemaRowGap)
            .height(195.dp)
            .focusRequester(focusRequester)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    if (it.isFocused) onFocus() else pressed = false
                }
            }
            .onKeyEvent { event ->
                val native = event.nativeKeyEvent
                val down = native.action == AndroidKeyEvent.ACTION_DOWN
                when (native.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER, AndroidKeyEvent.KEYCODE_ENTER, AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (down) {
                            if (native.repeatCount == 0) pressed = true
                        } else if (pressed) {
                            pressed = false
                            onBrowse()
                        }
                        true
                    }
                    else -> false
                }
            }
            .cinemaFocusShape(BannerShape)
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = "$headline $label"
                onClick(label = label) { onBrowse(); true }
            }
            .clip(BannerShape)
            .background(BannerGround)
    ) {
        BannerPosters(posters)
        Box(Modifier.fillMaxSize().background(BannerShade))
        Column(Modifier.padding(start = 35.dp, top = 11.dp).width(300.dp)) {
            Image(painterResource(R.drawable.cinema_logo_large), null, Modifier.height(30.dp), contentScale = ContentScale.FillHeight)
            Text(
                headline,
                style = cinemaText(18.5f, 23f, FontWeight.Bold),
                color = Color.White,
                modifier = Modifier.padding(top = 7.dp).width(260.dp)
            )
            Spacer(Modifier.height(11.dp))
            CinemaPill(focused, pressed, Modifier.width(195.dp)) { ink ->
                PillText(label, BannerButtonText, ink)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                stringResource(R.string.cinema_banner_desc),
                style = cinemaText(11.25f, 15f, FontWeight.Normal),
                color = Color.White.copy(alpha = 0.55f),
                textAlign = TextAlign.Center,
                modifier = Modifier.width(195.dp)
            )
        }
    }
}

/** Two tilted strips of posters, drawn into one layer so the card scrolls as a single picture. */
@Composable
private fun BannerPosters(posters: List<String>) {
    if (posters.size < 5) return
    val context = LocalContext.current
    val density = LocalDensity.current
    Column(
        Modifier
            .fillMaxSize()
            .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
            .offset(x = 280.dp, y = (-95).dp)
            .requiredSize(750.dp, 304.dp)
            .graphicsLayer { rotationZ = -7f },
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        repeat(2) { line ->
            Row(
                Modifier.offset(x = if (line == 1) (-30).dp else 0.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                for (index in 0 until 6) {
                    val url = posters[(line * 6 + index) % posters.size]
                    val request = remember(url, density) {
                        with(density) { cardArtRequest(context, url, 98.dp.roundToPx(), 147.dp.roundToPx()) }
                    }
                    AsyncImage(
                        model = request,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.size(98.dp, 147.dp).clip(RoundedCornerShape(9.dp))
                    )
                }
            }
        }
    }
}

private val PillShape = RoundedCornerShape(16.5.dp)

/**
 * A 33 dp glass button that turns solid and steps up under focus. The ink [content] is given changes
 * while the button does; read it only while drawing, as PillText and PillIcon do.
 */
@Composable
internal fun CinemaPill(
    highlighted: Boolean,
    pressed: Boolean,
    modifier: Modifier = Modifier,
    fill: Color = CinemaTokens.GlassControl,
    /** Set where the pill is highlighted inside a focused container rather than focused itself. */
    virtualFocus: Boolean = false,
    content: @Composable (ink: () -> Color) -> Unit
) {
    val scale = animateFloatAsState(
        if (pressed) CinemaTokens.PRESSED_SCALE else 1f,
        CinemaTokens.cardPress(pressed),
        label = "pillPress"
    )
    val grow = animateFloatAsState(
        if (highlighted && !pressed) 1f else 0f, CinemaTokens.buttonFocus(highlighted),
        label = "pillGrow"
    )
    val light = animateFloatAsState(if (highlighted) 1f else 0f, CinemaTokens.buttonFocus(highlighted), label = "pillFill")
    val ink = remember(light) {
        { androidx.compose.ui.graphics.lerp(Color.White, CinemaTokens.TextOnLight, light.value) }
    }
    Row(
        modifier = Modifier
            // Every width gains the same 4 dp under focus, so a round button steps up more than a long one.
            .graphicsLayer {
                scaleX = scale.value * (1f + 4.dp.toPx() / size.width.coerceAtLeast(1f) * grow.value)
                scaleY = scaleX
            }
            .glass(PillShape, fill = fill, focusAmount = { light.value })
            .then(if (virtualFocus) Modifier.cinemaVirtualFocus(highlighted, PillShape) else Modifier)
            .height(33.dp)
            .then(modifier),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically
    ) { content(ink) }
}

/** Posters for the banner, taken from across the catalogues rather than one row. */
internal fun bannerPosters(rows: List<HomeRow>): List<String> =
    rows.asSequence().filterIsInstance<HomeRow.Catalog>()
        .flatMap { it.row.items.asSequence().take(4) }
        .mapNotNull { it.poster }
        .filter { it.isNotBlank() && it != PLACEHOLDER_IMAGE_URL }
        .distinct().take(12).toList()

/**
 * Where a focused card comes to rest, measured to its middle so the size it is drawn at under focus
 * does not matter. Taller cards sit higher, so the row always has its title and the next row's.
 */
internal fun cinemaRestingCentre(cardHeightDp: Float): Float = when {
    cardHeightDp < 133f -> 260f
    cardHeightDp < 170f -> 275f
    cardHeightDp < 300f -> 258.5f
    else -> 255f
}

@Composable
internal fun CollectionPicture(
    pictures: List<String>,
    request: (String) -> Any,
    modifier: Modifier
) {
    var attempt by remember(pictures) { mutableIntStateOf(0) }
    val url = pictures.getOrNull(attempt)
    if (url == null) {
        Box(modifier.background(CinemaTokens.Page), contentAlignment = Alignment.Center) {
            androidx.tv.material3.Icon(
                com.nuvio.tv.ui.theme.CinemaGlyphs.Stack2, null, Modifier.size(58.dp), tint = Color.White
            )
        }
    } else {
        val model = remember(url, request) { request(url) }
        AsyncImage(
            model = model, contentDescription = null, contentScale = ContentScale.Crop,
            alignment = Alignment.TopCenter, modifier = modifier,
            onError = { if (pictures.getOrNull(attempt) == url) attempt++ }
        )
    }
}

@Composable
internal fun CinemaCollectionsRow(
    rows: List<CatalogRow>,
    style: PosterCardStyle,
    anchor: CinemaRowAnchor,
    onClick: (CatalogRow, Int) -> Unit
) = CinemaCardRow(
    stringResource(R.string.cinema_row_collections),
    rows.distinctBy { Triple(it.addonId, it.catalogId, it.apiType) },
    anchor,
    key = { "${it.addonId}|${it.catalogId}|${it.apiType}" }
) { index, row, onFocus, requester ->
    val context = LocalContext.current
    val pictures = remember(row.items) { collectionPictures(row.items) }
    val (widthPx, heightPx) = rememberPosterPixels(style)
    CinemaTile(row.catalogName, style, onFocus, { onClick(row, index) }, requester, Modifier) {
        val request = remember(context, widthPx, heightPx) {
            { url: String -> cardArtRequest(context, url, widthPx, heightPx) }
        }
        CollectionPicture(pictures, request, Modifier.fillMaxSize())
        Box(Modifier.fillMaxSize().background(cinemaTint(index)))
        Text(row.catalogName, style = TileName, color = Color.White, maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.BottomStart).padding(start = 12.dp, end = 8.dp, bottom = 8.dp))
    }
}
