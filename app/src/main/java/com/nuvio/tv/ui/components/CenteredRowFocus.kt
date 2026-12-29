package com.nuvio.tv.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.gestures.LocalBringIntoViewSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

/**
 * [NuvioScrollDefaults.centeredRowSpec] for a horizontal row whose content padding at each end is
 * [edgePadding], built on the bring-into-view spec in effect here. [state] is the row's own.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun rememberCenteredRowSpec(edgePadding: Dp, state: LazyListState): BringIntoViewSpec {
    val base = LocalBringIntoViewSpec.current
    val edgePaddingPx = with(LocalDensity.current) { edgePadding.toPx() }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    return remember(base, edgePaddingPx, isRtl, state) {
        NuvioScrollDefaults.centeredRowSpec(base, edgePaddingPx, isRtl, state)
    }
}

/**
 * Wrap a horizontal card row in this so focus stays on the middle card while the row scrolls,
 * and moves out to the first or last card once the row reaches its start or end.
 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun CenteredRowFocus(edgePadding: Dp, state: LazyListState, content: @Composable () -> Unit) {
    CompositionLocalProvider(
        LocalBringIntoViewSpec provides rememberCenteredRowSpec(edgePadding, state),
        content = content
    )
}
