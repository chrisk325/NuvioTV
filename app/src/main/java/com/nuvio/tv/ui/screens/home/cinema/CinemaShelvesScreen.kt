package com.nuvio.tv.ui.screens.home.cinema

import com.nuvio.tv.ui.components.rememberRowsListState
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import com.nuvio.tv.ui.util.dpadRepeatThrottle
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.CatalogRowSection
import com.nuvio.tv.ui.components.LoadingIndicator
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsHost
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsController
import com.nuvio.tv.ui.components.posteroptions.PosterOptionsViewModel
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.CinemaTokens

/** Home's poster size, for pages that have no settings of their own. */
internal val CinemaShelfPosters = PosterCardStyle(
    width = 130.dp,
    height = 195.dp,
    cornerRadius = 12.dp,
    focusedBorderWidth = 0.dp,
    focusedScale = 1f
)

private val HeaderHeight = 215.dp
private val HeaderName = cinemaText(32f, 39f, FontWeight.Bold)

/** Where the middle of the first shelf's posters rests while the header is up. */
private const val FIRST_SHELF_CENTRE = 337f

/** A genre, a mood or an add-on: a wide header with its name, then shelves of posters. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CinemaShelvesScreen(
    posterCardStyle: PosterCardStyle,
    onNavigateToDetail: (id: String, type: String, addonBaseUrl: String) -> Unit,
    onNavigateToCatalogSeeAll: (catalogId: String, addonId: String, type: String) -> Unit,
    onBackPress: () -> Unit,
    viewModel: CinemaShelvesViewModel = hiltViewModel(),
    posterOptions: PosterOptionsViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    CinemaShelvesContent(state, posterCardStyle, onNavigateToDetail, onBackPress, posterOptions.controller, viewModel::load)
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun CinemaShelvesContent(
    state: CinemaShelvesState,
    posterCardStyle: PosterCardStyle,
    onNavigateToDetail: (String, String, String) -> Unit,
    onBackPress: () -> Unit,
    posterOptions: PosterOptionsController,
    onRetry: (() -> Unit)? = null,
    isItemWatched: (MetaPreview) -> Boolean = { false },
    onNearEnd: (() -> Unit)? = null
) {
    val options by posterOptions.state.collectAsStateWithLifecycle()
    val density = LocalDensity.current
    val listState = rememberRowsListState()
    var focusedRow by rememberSaveable { mutableIntStateOf(0) }
    var focusedItem by rememberSaveable { mutableIntStateOf(0) }
    // Coming back from a title puts focus on the card it was opened from.
    var restoring by remember { mutableStateOf(true) }
    val entry = remember { FocusRequester() }
    val page = if (state.isAddon) CinemaTokens.Page else Color.Black

    BackHandler { onBackPress() }

    val spec = remember(density) {
        object : BringIntoViewSpec {
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override val scrollAnimationSpec = CinemaTokens.homeFollow
            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val centre = if (focusedRow == 0) FIRST_SHELF_CENTRE else cinemaRestingCentre(size / density.density)
                val distance = offset + size / 2 - centre * density.density
                return when {
                    kotlin.math.abs(distance) < 1f -> 0f
                    distance < 0f && !listState.canScrollBackward -> 0f
                    else -> distance
                }
            }
        }
    }

    Box(Modifier.fillMaxSize().background(page)) {
        val shown = animateFloatAsState(if (state.rows.isNotEmpty()) 1f else 0f, tween(350), label = "shelvesIn")
        CompositionLocalProvider(LocalBringIntoViewSpec provides spec) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize().dpadRepeatThrottle().graphicsLayer { alpha = shown.value },
                contentPadding = PaddingValues(bottom = 120.dp)
            ) {
                item(key = "header", contentType = "header") {
                    ShelvesHeader(state, page)
                }
                itemsIndexed(
                    state.rows,
                    key = { index, row -> "${row.addonBaseUrl.hashCode()}:${row.apiType}:${row.catalogId}:${if (onNearEnd != null) index else 0}" },
                    contentType = { _, _ -> "shelf" }
                ) { index, row ->
                    val numbered = index == 0
                    val items = remember(row) { if (numbered) row.copy(items = row.items.take(10)) else row }
                    val restoreHere = restoring && index == focusedRow.coerceAtMost(state.rows.lastIndex)
                    CatalogRowSection(
                        catalogRow = items,
                        cinemaKind = if (numbered) CinemaRowKind.NUMBERED else CinemaRowKind.GROWING,
                        posterCardStyle = posterCardStyle,
                        showSeeAll = false,
                        isItemWatched = isItemWatched,
                        showAddonName = false,
                        modifier = Modifier.padding(bottom = CinemaRowGap).onFocusChanged { if (it.hasFocus) focusedRow = index },
                        focusedItemIndex = if (restoreHere) focusedItem.coerceIn(0, items.items.lastIndex) else -1,
                        initialScrollIndex = if (restoreHere) focusedItem.coerceIn(0, items.items.lastIndex) else 0,
                        onItemFocused = {
                            focusedItem = it
                            restoring = false
                            if (index == state.rows.lastIndex && it >= items.items.size - 6) onNearEnd?.invoke()
                        },
                        onItemLongPress = { item, source -> posterOptions.show(item, source) },
                        onItemClick = onNavigateToDetail
                    )
                }
            }
        }

        if (state.rows.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (state.loading) {
                    LoadingIndicator()
                } else {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(state.title, style = cinemaText(17f, 22f, FontWeight.Bold), color = Color.White)
                        Text(
                            stringResource(R.string.cinema_shelves_empty),
                            style = cinemaText(12.5f, 17f),
                            color = Color.White.copy(alpha = 0.6f),
                            textAlign = TextAlign.Center,
                            modifier = Modifier.padding(top = 6.dp, bottom = 17.dp)
                        )
                        if (onRetry != null) {
                            LaunchedEffect(Unit) { runCatching { entry.requestFocusAfterFrames() } }
                            com.nuvio.tv.ui.screens.stream.SourcePill(
                                onClick = onRetry,
                                inset = 18.dp,
                                modifier = Modifier.focusRequester(entry)
                            ) { ink ->
                                com.nuvio.tv.ui.components.PillText(
                                    stringResource(R.string.cinema_search_retry),
                                    style = cinemaText(12f, 16f, FontWeight.SemiBold),
                                    ink = ink
                                )
                            }
                        }
                    }
                }
            }
        }
        PosterOptionsHost(
            state = options,
            controller = posterOptions,
            onNavigateToDetail = { id, type, source -> onNavigateToDetail(id, type, source) }
        )
    }
}

@Composable
private fun ShelvesHeader(state: CinemaShelvesState, page: Color) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val pictures = remember(state.rows.firstOrNull()) {
        collectionPictures(state.rows.firstOrNull()?.items.orEmpty(), wide = true)
    }
    val wash = cinemaTint(state.colour)
    val fade = remember(page) { Brush.verticalGradient(0.35f to Color.Transparent, 1f to page) }
    Box(Modifier.fillMaxWidth().height(HeaderHeight)) {
        val request = remember(context, density) {
            { url: String ->
                with(density) {
                    coil3.request.ImageRequest.Builder(context).data(url)
                        .size(960.dp.roundToPx() / 2, HeaderHeight.roundToPx()).build()
                }
            }
        }
        CollectionPicture(
            pictures = pictures,
            request = request,
            modifier = Modifier.fillMaxSize().drawWithContent {
                drawContent()
                drawRect(wash, alpha = 0.8f)
                drawRect(fade)
            }
        )
        Column(
            Modifier.align(Alignment.TopCenter).padding(top = if (state.logo.isNullOrBlank()) 83.dp else 55.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            state.logo?.takeIf { it.isNotBlank() }?.let {
                AsyncImage(it, null, Modifier.padding(bottom = 6.dp).size(42.dp), contentScale = ContentScale.Fit)
            }
            Text(
                state.title,
                style = HeaderName,
                color = Color.White,
                textAlign = TextAlign.Center,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(horizontal = CinemaTokens.SideMargin)
            )
        }
    }
}
