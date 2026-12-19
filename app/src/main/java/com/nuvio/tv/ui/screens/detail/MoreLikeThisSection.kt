package com.nuvio.tv.ui.screens.detail

import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.relocation.BringIntoViewResponder
import androidx.compose.foundation.relocation.bringIntoViewResponder
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.foundation.focusGroup
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.CinemaTokens
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.runtime.CompositionLocalProvider
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.ui.components.GridContentCard
import com.nuvio.tv.ui.components.LocalLandscapePosterMode
import com.nuvio.tv.ui.components.PosterCardStyle

@OptIn(ExperimentalComposeUiApi::class, ExperimentalFoundationApi::class)
@Composable
fun MoreLikeThisSection(
    cinemaTitle: String? = null,
    cinemaFirst: Boolean = false,
    items: List<MetaPreview>,
    listState: LazyListState,
    sourceLabel: String? = null,
    posterCardCornerRadius: Dp = NuvioTheme.spacing.md,
    cardSize: DetailRowCardSize = DetailRowCardSize.Default,
    upFocusRequester: FocusRequester? = null,
    downFocusRequester: FocusRequester? = null,
    sectionFocusRequester: FocusRequester? = null,
    restoreItemId: String? = null,
    restoreFocusToken: Int = 0,
    blockDefaultRestore: Boolean = false,
    lastFocusedItemId: String? = null,
    onLastFocusedItemIdChange: (String) -> Unit = {},
    onRestoreFocusHandled: () -> Unit = {},
    onItemFocused: (MetaPreview) -> Unit = {},
    onItemClick: (MetaPreview) -> Unit,
    onItemLongPress: (MetaPreview) -> Unit = {},
    isItemWatched: (MetaPreview) -> Boolean = { false },
    windowResetKey: String? = null
) {
    if (items.isEmpty()) return

    val itemIds = remember(items) { items.map { it.id } }
    listState.keepDetailRowWindow(
        itemIds = itemIds,
        lazyKeyAt = { index ->
            items.getOrNull(index)?.let { previewRowLazyKey(index, it.id, it.name) }
        },
        resetKey = windowResetKey
    )

    val firstItemFocusRequester = remember { FocusRequester() }
    val restoreFocusRequester = remember { FocusRequester() }
    val itemFocusRequesters = remember { mutableMapOf<String, FocusRequester>() }
    val lastFocusedRequester = remember(lastFocusedItemId, items, restoreItemId) {
        when {
            lastFocusedItemId == null -> firstItemFocusRequester
            lastFocusedItemId == restoreItemId -> restoreFocusRequester
            lastFocusedItemId == items.firstOrNull()?.id -> firstItemFocusRequester
            else -> itemFocusRequesters.getOrPut(lastFocusedItemId) { FocusRequester() }
        }
    }

    LaunchedEffect(items) {
        val validIds = items.mapTo(mutableSetOf()) { it.id }
        itemFocusRequesters.keys.retainAll(validIds)
    }

    val suppressRestoreScroll = !restoreItemId.isNullOrBlank()
    var restorePending by remember(restoreItemId) { mutableStateOf(suppressRestoreScroll) }
    var placedFocused by remember(restoreItemId) { mutableStateOf(false) }
    LaunchedEffect(restoreItemId) {
        if (restoreItemId.isNullOrBlank()) return@LaunchedEffect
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

    // Rows that picked up addon posters are portrait throughout; source art stays landscape.
    val usePortraitCards = items.first().posterShape == PosterShape.POSTER
    val focusedBorderWidth = NuvioTheme.spacing.xxs
    // Global landscape mode sizes non-landscape items by the style's height, so it carries the row width there.
    val globalLandscape = LocalLandscapePosterMode.current
    val cardStyle = remember(posterCardCornerRadius, usePortraitCards, focusedBorderWidth, cardSize, globalLandscape) {
        if (usePortraitCards) {
            PosterCardStyle(
                width = cardSize.portraitWidth,
                height = if (globalLandscape) cardSize.landscapeWidth else cardSize.portraitHeight,
                cornerRadius = posterCardCornerRadius,
                focusedBorderWidth = focusedBorderWidth,
                focusedScale = 1.02f
            )
        } else {
            PosterCardStyle(
                width = cardSize.landscapeWidth,
                height = if (globalLandscape) cardSize.landscapeWidth else cardSize.landscapeHeight,
                cornerRadius = posterCardCornerRadius,
                focusedBorderWidth = focusedBorderWidth,
                focusedScale = 1.02f
            )
        }
    }
    // Portrait cards turn landscape in global landscape mode and take the style's height as width.
    val cardWidth = if (usePortraitCards && globalLandscape) cardStyle.height else cardStyle.width

    val cinema = cinemaTitle != null
    val cinemaKind = com.nuvio.tv.ui.screens.home.cinema.CinemaRowKind.GROWING
    val page: @Composable (@Composable () -> Unit) -> Unit = { rows ->
        if (cinemaTitle != null) {
            CinemaDetailRow(cinemaTitle, cinemaFirst) { rows() }
        } else Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = NuvioTheme.spacing.sm, bottom = NuvioTheme.spacing.sm)
    ) {
            rows()
        }
    }
    page {
        CompositionLocalProvider(
            LocalBringIntoViewSpec provides if (cinema) com.nuvio.tv.ui.screens.home.cinema.rememberCinemaRowSpec()
                else com.nuvio.tv.ui.components.rememberCenteredRowSpec(NuvioTheme.spacing.xxxl)
        ) {
        LazyRow(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .then(if (sectionFocusRequester != null) Modifier.focusRequester(sectionFocusRequester) else Modifier)
                .focusRestorer {
                    when {
                        restorePending -> restoreFocusRequester
                        blockDefaultRestore -> FocusRequester.Cancel
                        else -> lastFocusedRequester
                    }
                }
                .focusGroup(),
            contentPadding = if (cinema) PaddingValues(horizontal = CinemaTokens.SideMargin)
                else PaddingValues(horizontal = NuvioTheme.spacing.xxxl, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(if (cinema) CinemaTokens.CardGap else NuvioTheme.spacing.md)
        ) {
            itemsIndexed(
                items = items,
                key = { index, item -> previewRowLazyKey(index, item.id, item.name) }
            ) { index, item ->
                val isRestoreTarget = item.id == restoreItemId
                val isFirstItem = index == 0
                val focusRequester = when {
                    isRestoreTarget -> restoreFocusRequester
                    isFirstItem -> firstItemFocusRequester
                    else -> remember(item.id) { itemFocusRequesters.getOrPut(item.id) { FocusRequester() } }
                }

                Column(
                    modifier = restoreItemModifier.then(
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
                        com.nuvio.tv.ui.screens.home.cinema.CinemaCatalogCard(
                            item = remember(item, cinemaKind) {
                                item.asPoster()
                            },
                            kind = cinemaKind,
                            rank = 0,
                            posterStyle = CinemaDetailPoster,
                            isWatched = isItemWatched(item),
                            onFocus = {
                                onLastFocusedItemIdChange(item.id)
                                onItemFocused(item)
                                if (isRestoreTarget && !restoreItemId.isNullOrBlank()) {
                                    restorePending = false
                                    onRestoreFocusHandled()
                                }
                            },
                            onClick = {
                                CinemaShelf.set(items, null)
                                onItemClick(item)
                            },
                            onHold = { onItemLongPress(item) },
                            focusRequester = focusRequester
                        )
                    } else GridContentCard(
                        item = item,
                        onClick = { onItemClick(item) },
                        onLongPress = { onItemLongPress(item) },
                        posterCardStyle = cardStyle,
                        showLabel = true,
                        imageCrossfade = true,
                        isWatched = isItemWatched(item),
                        focusRequester = focusRequester,
                        upFocusRequester = upFocusRequester,
                        downFocusRequester = downFocusRequester,
                        onFocused = {
                            onLastFocusedItemIdChange(item.id)
                            onItemFocused(item)
                            if (isRestoreTarget && !restoreItemId.isNullOrBlank()) {
                                restorePending = false
                                onRestoreFocusHandled()
                            }
                        }
                    )
                    val year = item.releaseInfo
                    if (!year.isNullOrBlank() && !cinema) {
                        Text(
                            text = year,
                            style = MaterialTheme.typography.bodySmall,
                            color = NuvioTheme.colors.TextTertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .width(cardWidth)
                                .padding(start = NuvioTheme.spacing.xxs, end = NuvioTheme.spacing.xxs, top = NuvioTheme.spacing.xxs)
                        )
                    }
                }
            }
        }
        }

        sourceLabel
            ?.takeIf { it.isNotBlank() && !cinema }
            ?.let { label ->
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = androidx.compose.ui.text.style.TextAlign.End,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(end = 10.dp, top = NuvioTheme.spacing.xxs, bottom = NuvioTheme.spacing.xxs)
                )
            }
    }
}
