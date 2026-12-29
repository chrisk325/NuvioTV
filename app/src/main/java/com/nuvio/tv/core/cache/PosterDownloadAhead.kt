package com.nuvio.tv.core.cache

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import com.nuvio.tv.domain.model.isPlaceholder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.withContext

/** How many posters past the last one on screen a row being scrolled downloads ahead of time. */
private const val ROW_DOWNLOAD_AHEAD_COUNT = 16

/** The same for a row that has not been scrolled yet, which may well be left as it is. */
private const val ROW_IDLE_DOWNLOAD_AHEAD_COUNT = 4

/** How many catalog rows below the last visible one get their posters early. */
private const val ROWS_AHEAD = 4

/** How long the rows have to stay put before the ones below them get their posters. */
private const val ROWS_SETTLE_MS = 250L

/** How many of a row's posters that is: enough to fill a TV's row. */
internal const val UPCOMING_ROW_POSTERS = 8

/**
 * Whether posters downloaded ahead end up where the cards read them: cards that do not use the
 * poster cache read the app's own disk cache, which is only filled while the poster cache is off.
 */
private fun canDownloadAhead(cardsUsePosterCache: Boolean): Boolean =
    cardsUsePosterCache || !CacheSettingsRepository.isEnabled(CacheType.Posters)

/**
 * Downloads the posters further along a row, so they are there by the time it is scrolled to them.
 * Only downloads: decoded, that many posters would push the ones on screen out of memory.
 *
 * [items] is the row's list; [targetOf] gives the image a card shows for one of them.
 */
@Composable
internal fun <T> RowPosterDownloadEffect(
    listState: LazyListState,
    items: List<T>,
    cardsUsePosterCache: Boolean = LocalUsePosterCache.current,
    targetOf: (T) -> ImageCacheTarget?,
) {
    val context = LocalContext.current
    val currentTargetOf by rememberUpdatedState(targetOf)
    LaunchedEffect(context, listState, items, cardsUsePosterCache) {
        snapshotFlow {
            val lastVisible = listState.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1
            lastVisible to (listState.firstVisibleItemIndex > 0)
        }
            .distinctUntilChanged()
            .collect { (lastVisible, scrolled) ->
                if (lastVisible < 0 || !canDownloadAhead(cardsUsePosterCache)) return@collect
                val count = if (scrolled) ROW_DOWNLOAD_AHEAD_COUNT else ROW_IDLE_DOWNLOAD_AHEAD_COUNT
                withContext(Dispatchers.Default) {
                    val upcoming = (lastVisible + 1..minOf(items.lastIndex, lastVisible + count))
                        .mapNotNull { index -> currentTargetOf(items[index])?.takeUnless { it.imageUrl.isPlaceholder() } }
                    ImageCache.prefetchAhead(CacheType.Posters, context, upcoming)
                }
            }
    }
}

/**
 * Downloads the first posters of the catalog rows below the screen, without decoding them, once the
 * rows have come to rest: rows that only pass by ask for nothing, and scrolling keeps the CPU.
 *
 * [rows] are Home's rows in order, [lastVisibleRow] the index in it of the last one on screen (read
 * as snapshot state), and [targetsOf] the images of a row's first cards, at most as many as asked.
 */
@Composable
internal fun <T> UpcomingRowsPosterDownloadEffect(
    rows: List<T>,
    cardsUsePosterCache: Boolean = LocalUsePosterCache.current,
    lastVisibleRow: () -> Int,
    targetsOf: (row: T, count: Int) -> List<ImageCacheTarget>,
) {
    val context = LocalContext.current
    val currentLastVisibleRow by rememberUpdatedState(lastVisibleRow)
    val currentTargetsOf by rememberUpdatedState(targetsOf)
    LaunchedEffect(context, rows, cardsUsePosterCache) {
        snapshotFlow { currentLastVisibleRow() }
            .distinctUntilChanged()
            .collectLatest { last ->
                if (!canDownloadAhead(cardsUsePosterCache)) return@collectLatest
                delay(ROWS_SETTLE_MS)
                withContext(Dispatchers.Default) {
                    val upcoming = (last.coerceAtLeast(-1) + 1..rows.lastIndex).asSequence()
                        .map { index ->
                            currentTargetsOf(rows[index], UPCOMING_ROW_POSTERS).filterNot { it.imageUrl.isPlaceholder() }
                        }
                        .filter { it.isNotEmpty() }
                        .take(ROWS_AHEAD)
                        .flatten()
                        .toList()
                    ImageCache.prefetchAhead(CacheType.Posters, context, upcoming)
                }
            }
    }
}
