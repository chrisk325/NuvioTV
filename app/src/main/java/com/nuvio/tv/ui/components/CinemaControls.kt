package com.nuvio.tv.ui.components

import androidx.compose.foundation.background
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** The faint edge every small glass control carries while it does not have focus. */
fun cinemaGlassBorder(shape: Shape): Border =
    Border(border = BorderStroke(0.75.dp, CinemaTokens.GlassEdge), shape = shape)

/**
 * How far the parts of a page have come in, kept outside them: text that is on the page while its
 * title loads carries on where it is when the loaded page takes over, and does not come in twice.
 */
@Stable
internal class CinemaEntrance(private val scope: CoroutineScope) {
    private val parts = HashMap<String, Animatable<Float, AnimationVector1D>>()
    private val started = HashSet<String>()

    fun progress(part: String): Animatable<Float, AnimationVector1D> = parts.getOrPut(part) { Animatable(0f) }

    private var moving by mutableIntStateOf(0)

    /** Something can still be seen coming in, so this is no time for heavy work. */
    val isMoving: Boolean get() = moving > 0

    fun start(part: String, order: Int) {
        if (!started.add(part)) return
        moving++
        scope.launch {
            var seen = true
            progress(part).animateTo(1f, cinemaEnterSpec(order)) {
                if (seen && value > 0.9f) {
                    seen = false
                    moving--
                }
            }
        }
    }
}

internal val LocalCinemaEntrance = staticCompositionLocalOf<CinemaEntrance?> { null }

private fun cinemaEnterSpec(order: Int) = tween<Float>(320, delayMillis = order * 60, easing = com.nuvio.tv.ui.theme.NuvioGlideEasing)

/**
 * Brings page content in once, [order] steps of 60 ms after the page opens: a fade with a short
 * rise. Plays on the first visit only, so returning from playback or scrolling back is instant.
 * [part] names it within a [CinemaEntrance].
 */
fun Modifier.cinemaEnter(order: Int, part: String = order.toString()): Modifier = composed {
    if (!LocalCinemaStyle.current) return@composed this
    var entered by rememberSaveable { mutableStateOf(false) }
    val entrance = LocalCinemaEntrance.current
    val progress = remember { if (entered) Animatable(1f) else entrance?.progress(part) ?: Animatable(0f) }
    LaunchedEffect(Unit) {
        if (!entered) {
            if (entrance != null) {
                entrance.start(part, order)
                snapshotFlow { progress.value }.first { it >= 1f }
            } else {
                progress.animateTo(1f, cinemaEnterSpec(order))
            }
            entered = true
        }
    }
    graphicsLayer {
        alpha = progress.value
        translationY = 16.dp.toPx() * (1f - progress.value)
    }
}

/** A light glass fill in Cinema, or [other] in every other layout. */
@androidx.compose.runtime.Composable
fun cinemaFill(
    other: androidx.compose.ui.graphics.Color,
    glass: androidx.compose.ui.graphics.Color = CinemaTokens.GlassFill
): androidx.compose.ui.graphics.Color = if (LocalCinemaStyle.current) glass else other

/**
 * Panels that sit over playing video. Video is drawn on its own hardware layer that the app cannot
 * read back, so these are tinted glass without blur; the film stays visible through them.
 */
fun Modifier.overVideoPanel(
    other: androidx.compose.ui.graphics.Color,
    shape: Shape
): Modifier = composed {
    if (LocalCinemaStyle.current) glass(shape, fill = CinemaTokens.OverVideoPanel) else background(other)
}

/**
 * Give dialogs and player lists the same deceleration, with room for focus at the edge, and a
 * highlight that glides from row to row.
 */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@androidx.compose.runtime.Composable
internal fun CinemaMenuScroll(
    /** See [MenuGlideScope]. */
    beneath: Boolean = false,
    content: @androidx.compose.runtime.Composable () -> Unit
) {
    val spec = remember {
        object : androidx.compose.foundation.gestures.BringIntoViewSpec {
            @Suppress("OVERRIDE_DEPRECATION")
            override val scrollAnimationSpec = CinemaTokens.menuFollow

            override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
                if (size >= containerSize) return 0f
                val margin = minOf(size * 0.25f, (containerSize - size) / 2f)
                return CinemaTokens.rowScrollDistance(offset, size, containerSize, margin)
            }
        }
    }
    val local = androidx.compose.foundation.gestures.LocalBringIntoViewSpec
    androidx.compose.runtime.CompositionLocalProvider(
        local provides if (LocalCinemaStyle.current) spec else local.current
    ) {
        MenuGlideScope(beneath, content)
    }
}

/** Pop-up panels grow the last few percent into place on a soft spring while they fade in. */
fun Modifier.cinemaPopIn(): Modifier = composed {
    if (!LocalCinemaStyle.current) return@composed this
    val scale = remember { Animatable(0.94f) }
    val fade = remember { Animatable(0f) }
    LaunchedEffect(Unit) { scale.animateTo(1f, CinemaTokens.focusSpring) }
    LaunchedEffect(Unit) { fade.animateTo(1f, CinemaTokens.libraryFade) }
    graphicsLayer {
        alpha = fade.value
        scaleX = scale.value
        scaleY = scale.value
    }
}
