package com.nuvio.tv.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.layout.LazyLayoutCacheWindow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable

/**
 * Cache windows for the app's scrolling lists.
 *
 * Out of the box a LazyColumn / LazyRow / LazyVerticalGrid only prefetches the single next item,
 * and only once a scroll in that direction has already started. On a TV that means a D-pad press
 * that brings a new poster row (or a new grid line) on screen composes most of it inside the very
 * frame it has to appear in, and a row scrolled just out of view is disposed and has to be
 * composed again from scratch when the user goes back.
 *
 * A [LazyLayoutCacheWindow] instead keeps a band of content composed around the viewport: items
 * ahead of it are prepared in idle frame time (pausable composition, so a heavy row never blocks a
 * frame), which also starts their poster loads before they are visible, and items just behind it
 * stay composed so reversing direction is free. Nothing about layout or drawing changes: items in
 * the window are not placed or drawn until they scroll into view.
 *
 * Every list must get its own state (and with it its own strategy): a prefetch strategy holds
 * per-list bookkeeping, so sharing one between lists makes them cancel each other's prefetches.
 */
@OptIn(ExperimentalFoundationApi::class)
object NuvioLazyCaching {

    /** Vertical list of rows (home, details, folders): about one more row prepared ahead. */
    internal val RowsListWindow: LazyLayoutCacheWindow =
        LazyLayoutCacheWindow(aheadFraction = 0.6f, behindFraction = 0.4f)

    /**
     * The rows of the Modern and Cinema home. They share the screen with the hero, so a viewport is
     * little more than one row tall, and the row peeking in at the bottom fills [RowsListWindow] by
     * itself: the row after it was only composed while it was already being scrolled to. This one
     * reaches past the peeking row, so the next press always finds its row ready.
     */
    internal val HomeRowsWindow: LazyLayoutCacheWindow =
        LazyLayoutCacheWindow(aheadFraction = 1.5f, behindFraction = 1f)

    /**
     * The rows of a title's page. There are only a few, so they are all made in the idle time after it has opened,
     * with their pictures: scrolling then finds everything there, and nothing is made while it moves.
     */
    internal val DetailRowsWindow: LazyLayoutCacheWindow =
        LazyLayoutCacheWindow(aheadFraction = 3f, behindFraction = 2f)

    /** Horizontal poster / card rows: about half a screen of cards prepared ahead. */
    internal val CardRowWindow: LazyLayoutCacheWindow =
        LazyLayoutCacheWindow(aheadFraction = 0.5f, behindFraction = 0.25f)

    /** Poster grids (catalog See All, Discover, Library, Grid home). */
    internal val GridWindow: LazyLayoutCacheWindow =
        LazyLayoutCacheWindow(aheadFraction = 0.6f, behindFraction = 0.3f)

    /** Plain vertical lists: settings, panels, pickers. Many short rows, so a part of a screen is plenty. */
    internal val PlainListWindow: LazyLayoutCacheWindow =
        LazyLayoutCacheWindow(aheadFraction = 0.4f, behindFraction = 0.25f)

    /** A new state for a horizontal card row, for rows whose states live in a map. */
    fun cardRowState(
        firstVisibleItemIndex: Int = 0,
        firstVisibleItemScrollOffset: Int = 0,
    ): LazyListState = LazyListState(
        cacheWindow = CardRowWindow,
        firstVisibleItemIndex = firstVisibleItemIndex,
        firstVisibleItemScrollOffset = firstVisibleItemScrollOffset,
    )
}

/** [rememberLazyListState] for a vertical list of rows, with [NuvioLazyCaching.RowsListWindow]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberRowsListState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
): LazyListState = rememberLazyListState(
    cacheWindow = NuvioLazyCaching.RowsListWindow,
    initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = initialFirstVisibleItemScrollOffset,
)

/** [rememberLazyListState] for the rows below Home's hero, with [NuvioLazyCaching.HomeRowsWindow]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberHomeRowsListState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
): LazyListState = rememberLazyListState(
    cacheWindow = NuvioLazyCaching.HomeRowsWindow,
    initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = initialFirstVisibleItemScrollOffset,
)

/** [rememberLazyListState] for the rows of a title's page, with [NuvioLazyCaching.DetailRowsWindow]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberDetailRowsListState(): LazyListState = rememberLazyListState(cacheWindow = NuvioLazyCaching.DetailRowsWindow)

/** [rememberLazyListState] for a list of plain rows, with [NuvioLazyCaching.PlainListWindow]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberPlainListState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
): LazyListState = rememberLazyListState(
    cacheWindow = NuvioLazyCaching.PlainListWindow,
    initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = initialFirstVisibleItemScrollOffset,
)

/** [rememberLazyListState] for a horizontal card row, with [NuvioLazyCaching.CardRowWindow]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberCardRowState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
): LazyListState = rememberLazyListState(
    cacheWindow = NuvioLazyCaching.CardRowWindow,
    initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = initialFirstVisibleItemScrollOffset,
)

/** [rememberLazyGridState] for a poster grid, with [NuvioLazyCaching.GridWindow]. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberPosterGridState(
    initialFirstVisibleItemIndex: Int = 0,
    initialFirstVisibleItemScrollOffset: Int = 0,
): LazyGridState = rememberLazyGridState(
    cacheWindow = NuvioLazyCaching.GridWindow,
    initialFirstVisibleItemIndex = initialFirstVisibleItemIndex,
    initialFirstVisibleItemScrollOffset = initialFirstVisibleItemScrollOffset,
)

/**
 * Lazy-list keys that stay with their row instead of with its position: the first row with a
 * given key keeps it as is, later duplicates get a numbered suffix so keys stay unique.
 *
 * Keys that include the position change for every row below an insertion or removal (a catalog
 * loading in, an empty one dropping out, Continue Watching appearing), and the lazy list then
 * throws all of those rows away and composes them again, posters and all, in one frame.
 */
fun uniqueRowKeys(baseKeys: List<String>): List<String> {
    val seen = HashMap<String, Int>(baseKeys.size)
    return baseKeys.map { key ->
        val count = seen[key] ?: 0
        seen[key] = count + 1
        if (count == 0) key else "${key}_dup$count"
    }
}
