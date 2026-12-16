package com.nuvio.tv.ui.util

import androidx.compose.foundation.ScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.withFrameNanos
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * D-pad scrolling for a [ScrollState] (long text, dialogs, bios) that keeps one continuous motion
 * across key presses.
 *
 * `scope.launch { state.animateScrollBy(x) }` per key press cancels the running animation and
 * starts the next one from rest, so holding or tapping a direction key stutters: the text stops
 * dead on every press. Here every press only moves the target; a single frame loop follows it on
 * a critically damped spring and keeps its velocity, so the text glides and lands without
 * overshoot. The loop stops as soon as it is within half a pixel, so it does no idle work.
 */
@Stable
class SmoothScroller internal constructor(
    private val state: ScrollState,
    private val scope: CoroutineScope,
    stiffness: Float,
) {
    private val omega = sqrt(stiffness)
    private var target = 0f
    private var job: Job? = null

    /** Whether a scroll by [delta] would move at all, given the target already requested. */
    fun canScrollBy(delta: Float): Boolean {
        val base = if (job?.isActive == true) target else state.value.toFloat()
        return if (delta > 0f) base < state.maxValue else base > 0f
    }

    /** Moves the destination by [delta] px, clamped to the content. */
    fun scrollBy(delta: Float) {
        val base = if (job?.isActive == true) target else state.value.toFloat()
        scrollTo(base + delta)
    }

    /** Moves the destination to [position] px, clamped to the content. */
    fun scrollTo(position: Float) {
        target = position.coerceIn(0f, state.maxValue.toFloat())
        if (job?.isActive == true) return
        job = scope.launch {
            state.scroll {
                var current = state.value.toFloat()
                var velocity = 0f
                // Move on the very next frame instead of idling one frame to get a time base.
                var lastFrame = -1L
                while (true) {
                    val now = withFrameNanos { it }
                    val dt = if (lastFrame < 0L) {
                        FIRST_FRAME_SEC
                    } else {
                        ((now - lastFrame) / 1_000_000_000f).coerceIn(0f, 0.05f)
                    }
                    lastFrame = now
                    // Content can shrink while scrolling: never chase a target past the end.
                    target = target.coerceIn(0f, state.maxValue.toFloat())

                    // Exact step of a critically damped spring towards the target.
                    val error = current - target
                    val decay = exp(-omega * dt)
                    val newError = (error + (velocity + omega * error) * dt) * decay
                    velocity = (velocity - omega * (velocity + omega * error) * dt) * decay

                    val settled = abs(newError) < 0.5f && abs(velocity) < 40f
                    val next = if (settled) target else target + newError
                    val consumed = scrollBy(next - current)
                    current += consumed
                    // Stop once landed, or when the content edge swallowed the step.
                    if (settled || (consumed == 0f && next != current)) break
                }
            }
        }
    }
}

private const val FIRST_FRAME_SEC = 1f / 60f

/**
 * Remembers a [SmoothScroller] for [state]. [stiffness] sets how quickly it follows; the default
 * matches the app's focus-scroll spring closely enough that text and lists feel the same.
 */
@Composable
fun rememberSmoothScroller(state: ScrollState, stiffness: Float = 320f): SmoothScroller {
    val scope = rememberCoroutineScope()
    return remember(state, scope, stiffness) { SmoothScroller(state, scope, stiffness) }
}
