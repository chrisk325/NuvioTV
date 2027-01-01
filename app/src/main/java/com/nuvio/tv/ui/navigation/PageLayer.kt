package com.nuvio.tv.ui.navigation

import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.Transition
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer

/**
 * Paints the page once into a layer while it takes part in a page [transition], which then only
 * moves and fades that picture. Otherwise the GPU paints all of it anew for every frame, also of a
 * page that just stands still under the one coming in. A page that does change meanwhile is painted
 * again where it changed, and at rest there is no layer, so nothing looks different.
 *
 * @param enabled read for each frame; false while something else animates the page from within.
 */
internal fun Modifier.paintedOnceIn(
    transition: Transition<EnterExitState>,
    enabled: () -> Boolean = { true }
): Modifier = graphicsLayer {
    val moving = transition.isRunning || transition.currentState != transition.targetState
    if (moving && enabled()) compositingStrategy = CompositingStrategy.Offscreen
}
