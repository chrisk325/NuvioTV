package com.nuvio.tv.ui.screens.home.cinema

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlin.math.abs

/**
 * Home's vertical motion for a page of posters in a grid: the focused row glides to the height
 * Home's catalogues rest at, and the whole page moves with it.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun rememberCinemaGridSpec(
    state: LazyGridState,
    /** How far to go while something above the posters has focus, or null to follow the card. */
    headerDistance: () -> Float? = { null }
): BringIntoViewSpec {
    val density = LocalDensity.current.density
    val latestHeaderDistance by rememberUpdatedState(headerDistance)
    return remember(state, density) {
        object : BringIntoViewSpec {
            @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
            override val scrollAnimationSpec: AnimationSpec<Float> = CinemaTokens.homeScroll

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                val distance = latestHeaderDistance()
                    ?: (offset + size / 2 - cinemaRestingCentre(size / density) * density)
                return when {
                    abs(distance) < 1f -> 0f
                    distance < 0f && !state.canScrollBackward -> 0f
                    else -> distance
                }
            }
        }
    }
}

/** How far a grid whose rows are all alike has scrolled, in pixels. */
internal fun LazyGridState.cinemaScrolled(): Float {
    val layout = layoutInfo
    val first = layout.visibleItemsInfo.firstOrNull() ?: return 0f
    return (first.row * (first.size.height + layout.mainAxisItemSpacing) - first.offset.y).toFloat()
}

/** Takes a grid whose rows are all alike back to its top, with Home's motion. */
internal suspend fun LazyGridState.cinemaScrollToTop() {
    val row = layoutInfo.visibleItemsInfo.firstOrNull()?.row ?: return
    // From far down the list jumps closer first, rather than passing through every row.
    if (row > NEAR_ROWS) animateScrollToItem(0)
    else cinemaScrolled().let { if (it > 0f) animateScrollBy(-it, CinemaTokens.homeScroll) }
}

private const val NEAR_ROWS = 4

/** The place label belongs to the top of the page, as on Home. */
@Composable
internal fun CinemaPlaceFollowsScroll(state: LazyGridState) {
    val place = LocalCinemaPlace.current
    val threshold = with(LocalDensity.current) { 40.dp.toPx() }
    LaunchedEffect(place, state, threshold) {
        snapshotFlow { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > threshold }
            .collect { place.hidden = it }
    }
    DisposableEffect(place) { onDispose { place.hidden = false } }
}
