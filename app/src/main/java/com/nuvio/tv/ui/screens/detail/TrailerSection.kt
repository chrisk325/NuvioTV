package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.ui.components.CinemaShadow
import com.nuvio.tv.ui.components.shadowRoom
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.CinemaTokens
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.build.AppFeaturePolicy
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.CardDepthSurface
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.MetaTrailer
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.CinemaFilterOption
import com.nuvio.tv.ui.components.FilterChoices
import com.nuvio.tv.ui.components.GlassPill
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.PosterCardStyle
import java.util.Locale

private data class TrailerListItem(
    val trailer: MetaTrailer,
    val preview: MetaPreview
)

internal data class TrailerCategory(val name: String, val trailers: List<MetaTrailer>)

/**
 * The playable trailers by type: trailers first, then the other types by name. Those without a type
 * count as [trailerLabel]. Within a type the order they came in is kept.
 */
internal fun trailerCategories(
    trailers: List<MetaTrailer>,
    trailerLabel: String,
    directFirst: Boolean
): List<TrailerCategory> {
    val playable = trailers.filter { it.playbackKey != null }
    val ordered = if (directFirst) {
        playable.sortedByDescending { it.ytId.isNullOrBlank() && !it.url.isNullOrBlank() }
    } else {
        playable
    }
    fun typeOf(trailer: MetaTrailer) =
        trailer.type?.trim()?.takeIf { it.isNotEmpty() && !it.equals("trailer", ignoreCase = true) } ?: trailerLabel
    return ordered
        // Addons do not agree on the case of a type.
        .groupBy { typeOf(it).lowercase(Locale.ROOT) }
        .map { (_, group) -> TrailerCategory(typeOf(group.first()), group) }
        .sortedWith(compareBy({ it.name != trailerLabel }, { it.name.lowercase(Locale.ROOT) }))
}

/** The pill with the shown type; it opens the list of types in a glass menu under it. */
@Composable
private fun TrailerCategoryPicker(
    categories: List<TrailerCategory>,
    selected: TrailerCategory,
    onSelect: (String) -> Unit,
    modifier: Modifier
) {
    var expanded by remember { mutableStateOf(false) }
    var bounds by remember { mutableStateOf(Rect.Zero) }
    GlassPill(
        text = selected.name,
        onClick = { expanded = true },
        modifier = modifier.onGloballyPositioned { bounds = it.boundsInWindow() },
        trailingIcon = CinemaGlyphs.ChevronDown
    )
    if (expanded) {
        FilterChoices(
            title = stringResource(R.string.cinema_detail_trailers),
            options = categories.map {
                CinemaFilterOption(stringResource(R.string.detail_trailer_category_count, it.name, it.trailers.size), it.name)
            },
            selectedValue = selected.name,
            anchor = bounds,
            onDismiss = { expanded = false },
            onSelect = {
                expanded = false
                onSelect(it.value)
            },
            minWidth = 210.dp,
            dropDown = true
        )
    }
}

/** The height of [GlassPill], and the space between it and the cards. */
private val PickerHeight = 38.dp
private val PickerGap = 12.dp

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun TrailerSection(
    cinemaTitle: String? = null,
    cinemaFirst: Boolean = false,
    trailers: List<MetaTrailer>,
    listState: LazyListState,
    fallbackThumbnail: String? = null,
    posterCardCornerRadius: Dp = NuvioTheme.spacing.md,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    sectionFocusRequester: FocusRequester? = null,
    restoreTrailerId: String? = null,
    restoreFocusToken: Int = 0,
    /** Asked for when focus comes to the row, and not read while composing it. */
    lastFocusedTrailerId: () -> String? = { null },
    onLastFocusedTrailerIdChange: (String) -> Unit = {},
    onRestoreFocusHandled: () -> Unit = {},
    onTrailerFocused: (MetaTrailer) -> Unit = {},
    onTrailerClick: (MetaTrailer) -> Unit,
    windowResetKey: String? = null
) {
    if (trailers.isEmpty()) return

    val trailerFallbackTitle = stringResource(R.string.detail_tab_trailer)
    val categories = remember(trailers, trailerFallbackTitle) {
        trailerCategories(
            trailers, trailerFallbackTitle, directFirst = !AppFeaturePolicy.youTubeTrailerPlaybackEnabled
        )
    }
    var chosenCategory by rememberSaveable(windowResetKey) { mutableStateOf<String?>(null) }
    val category = categories.firstOrNull { it.name == chosenCategory } ?: categories.firstOrNull() ?: return
    // With one type there is nothing to choose.
    val showPicker = categories.size > 1
    val trailerItems = remember(category, trailerFallbackTitle, fallbackThumbnail) {
        category.trailers.mapNotNull { trailer ->
            val key = trailer.playbackKey ?: return@mapNotNull null
            val ytId = trailer.ytId?.trim()?.takeIf { it.isNotBlank() }
            val title = trailer.name?.takeIf { it.isNotBlank() }
                ?: trailer.type?.takeIf { it.isNotBlank() }
                ?: trailerFallbackTitle
            val subtitle = buildList {
                trailer.type?.takeIf { it.isNotBlank() }?.let(::add)
                trailer.lang?.takeIf { it.isNotBlank() }?.uppercase()?.let(::add)
            }.joinToString(" • ")

            TrailerListItem(
                trailer = trailer,
                preview = MetaPreview(
                    id = key,
                    type = ContentType.MOVIE,
                    name = title,
                    poster = ytId?.let { "https://img.youtube.com/vi/$it/hqdefault.jpg" }
                        ?: trailer.thumbnail
                        ?: fallbackThumbnail,
                    posterShape = PosterShape.LANDSCAPE,
                    background = null,
                    logo = null,
                    description = null,
                    releaseInfo = subtitle.ifBlank { null },
                    imdbRating = null,
                    genres = emptyList(),
                    trailerYtIds = listOfNotNull(ytId),
                    trailerUrls = listOfNotNull(trailer.url?.takeIf { ytId == null }),
                    trailers = listOf(trailer)
                )
            )
        }
    }

    if (trailerItems.isEmpty()) return

    val trailerIds = remember(trailerItems) { trailerItems.map { it.preview.id } }
    listState.keepDetailRowWindow(
        itemIds = trailerIds,
        lazyKeyAt = { index ->
            trailerItems.getOrNull(index)?.let { previewRowLazyKey(index, it.preview.id, it.preview.name) }
        },
        resetKey = windowResetKey
    )

    val pickerFocusRequester = remember { FocusRequester() }
    val ownRowFocusRequester = remember { FocusRequester() }
    val rowFocusRequester = sectionFocusRequester ?: ownRowFocusRequester
    val firstItemFocusRequester = remember { FocusRequester() }
    val restoreFocusRequester = remember { FocusRequester() }
    val itemFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val lastFocusedRequester: () -> FocusRequester = {
        val last = lastFocusedTrailerId()
        when {
            last == null -> firstItemFocusRequester
            // The last one may be of a type that is not shown now.
            trailerItems.none { it.preview.id == last } -> firstItemFocusRequester
            last == restoreTrailerId -> restoreFocusRequester
            last == trailerItems.firstOrNull()?.preview?.id -> firstItemFocusRequester
            else -> itemFocusRequesters.getOrPut(last) { FocusRequester() }
        }
    }

    LaunchedEffect(trailerItems) {
        val validIds = trailerItems.mapTo(mutableSetOf()) { it.preview.id }
        itemFocusRequesters.keys.retainAll(validIds)
    }

    val suppressRestoreScroll = !restoreTrailerId.isNullOrBlank() && restoreFocusToken > 0
    var restorePending by remember(restoreTrailerId, restoreFocusToken) {
        mutableStateOf(suppressRestoreScroll)
    }
    var placedFocused by remember(restoreTrailerId, restoreFocusToken) { mutableStateOf(false) }
    LaunchedEffect(restoreFocusToken, restoreTrailerId, trailerItems) {
        if (restoreFocusToken <= 0 || restoreTrailerId.isNullOrBlank()) return@LaunchedEffect
        if (trailerItems.none { it.preview.id == restoreTrailerId }) return@LaunchedEffect
        restoreFocusRequester.requestFocusAfterFrames(frames = 0)
    }
    val restoreNoScrollResponder = remember {
        object : BringIntoViewResponder {
            override fun calculateRectForParent(localRect: Rect): Rect = Rect.Zero
            override suspend fun bringChildIntoView(localRect: () -> Rect?) {}
        }
    }
    val restoreItemModifier = if (suppressRestoreScroll) {
        Modifier.bringIntoViewResponder(restoreNoScrollResponder)
    } else {
        Modifier
    }

    val landscapeStyle = remember(posterCardCornerRadius) {
        PosterCardStyle(
            width = 260.dp,
            height = 146.dp,
            cornerRadius = posterCardCornerRadius,
            focusedBorderWidth = NuvioTheme.spacing.xxs,
            focusedScale = 1.02f
        )
    }

    val cinema = cinemaTitle != null
    val page: @Composable (@Composable () -> Unit) -> Unit = { rows ->
        if (cinemaTitle != null) {
            CinemaDetailRow(cinemaTitle, cinemaFirst) {
                if (showPicker) {
                    // The page rests in the same place on the pill as on the cards.
                    Column(
                        Modifier.cinemaRowAnchor(
                            PickerHeight + PickerGap + CinemaDetailSize.TrailerHeight / 2, held = suppressRestoreScroll
                        )
                    ) { rows() }
                } else rows()
            }
        } else Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.sm)
    ) {
            rows()
        }
    }
    page {
        if (showPicker) {
            TrailerCategoryPicker(
                categories = categories,
                selected = category,
                onSelect = { name ->
                    if (name != category.name) {
                        chosenCategory = name
                        listState.requestScrollToItem(0)
                    }
                },
                modifier = Modifier
                    .showWhenLow(LocalCinemaPage.current.takeIf { cinemaFirst })
                    .padding(
                        start = if (cinema) CinemaTokens.SideMargin else NuvioTheme.spacing.xxxl,
                        bottom = PickerGap
                    )
                    .focusRequester(pickerFocusRequester)
                    .focusProperties {
                        if (upFocusRequester != null) up = upFocusRequester
                        down = rowFocusRequester
                    }
            )
        }
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides if (cinema) com.nuvio.tv.ui.screens.home.cinema.rememberCinemaRowSpec()
                else com.nuvio.tv.ui.components.rememberCenteredRowSpec(NuvioTheme.spacing.xxxl, listState)
        ) {
        LazyRow(
            state = listState,
            modifier = Modifier
                // A lazy row cuts off what hangs far below it, which left the focus shadow a hard edge.
                .then(if (cinema) Modifier.shadowRoom(CinemaShadow.Room) else Modifier)
                .fillMaxWidth()
                .focusRequester(rowFocusRequester)
                .focusRestorer {
                    when {
                        restorePending -> restoreFocusRequester
                        else -> lastFocusedRequester()
                    }
                }
                .focusGroup(),
            contentPadding = if (cinema) PaddingValues(
                start = CinemaTokens.SideMargin, end = CinemaTokens.SideMargin, bottom = CinemaShadow.Room
            )
                else PaddingValues(horizontal = NuvioTheme.spacing.xxxl, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(if (cinema) CinemaTokens.CardGap else NuvioTheme.spacing.md)
        ) {
            itemsIndexed(
                items = trailerItems,
                key = { index, item -> previewRowLazyKey(index, item.preview.id, item.preview.name) }
            ) { index, item ->
                val isRestoreTarget = item.preview.id == restoreTrailerId
                val isFirstItem = index == 0
                val focusRequester = when {
                    isRestoreTarget && restoreFocusToken > 0 -> restoreFocusRequester
                    isFirstItem -> firstItemFocusRequester
                    else -> remember(item.preview.id) {
                        itemFocusRequesters.getOrPut(item.preview.id) { FocusRequester() }
                    }
                }

                Column(
                    modifier = restoreItemModifier
                        // Focus search would pass over the pill from the cards further along.
                        .then(
                            if (showPicker) Modifier.focusProperties { up = pickerFocusRequester } else Modifier
                        )
                        .then(
                        if (isRestoreTarget && suppressRestoreScroll) {
                            Modifier.onPlaced {
                                if (placedFocused) return@onPlaced
                                placedFocused = true
                                runCatching { focusRequester.requestFocus() }
                            }
                        } else {
                            Modifier
                        }
                    )
                ) {
                    if (cinema) {
                        CinemaTrailer(
                            item = item.preview,
                            focusRequester = focusRequester,
                            onFocused = {
                                onLastFocusedTrailerIdChange(item.preview.id)
                                onTrailerFocused(item.trailer)
                                if (isRestoreTarget && restoreFocusToken > 0) {
                                    restorePending = false
                                    onRestoreFocusHandled()
                                }
                            },
                            onClick = { onTrailerClick(item.trailer) }
                        )
                    } else GridContentCard(
                        item = item.preview,
                        onClick = { onTrailerClick(item.trailer) },
                        posterCardStyle = landscapeStyle,
                        showLabel = true,
                        imageCrossfade = true,
                        focusRequester = focusRequester,
                        upFocusRequester = if (showPicker) pickerFocusRequester else upFocusRequester,
                        downFocusRequester = downFocusRequester,
                        depthSurface = CardDepthSurface.TRAILERS,
                        onFocused = {
                            onLastFocusedTrailerIdChange(item.preview.id)
                            onTrailerFocused(item.trailer)
                            if (isRestoreTarget && restoreFocusToken > 0) {
                                restorePending = false
                                onRestoreFocusHandled()
                            }
                        }
                    )

                    val subtitle = item.preview.releaseInfo
                    if (!subtitle.isNullOrBlank() && !cinema) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(landscapeStyle.width)
                                .padding(start = NuvioTheme.spacing.xxs, end = NuvioTheme.spacing.xxs, top = NuvioTheme.spacing.xxs)
                        )
                    }
                }
            }
        }
        }
    }
}
