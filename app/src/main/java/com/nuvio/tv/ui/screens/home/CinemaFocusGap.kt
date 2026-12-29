package com.nuvio.tv.ui.screens.home

import androidx.compose.runtime.State
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.focus.FocusEventModifierNode
import androidx.compose.ui.focus.FocusState
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.node.LayoutModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.ObserverModifierNode
import androidx.compose.ui.node.observeReads
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.offset
import com.nuvio.tv.ui.components.NuvioScrollDefaults
import com.nuvio.tv.ui.components.followStepSeconds
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.launch

/**
 * Opens [gap] on either side of a card while it, or anything inside it, has focus, and for as long
 * as [held] is true. [gaps] is shared by the cards of the row, and [index] is this one's place in it.
 *
 * A step to another row runs two of these at once, one closing and one opening, while the page
 * itself scrolls. So the animation only measures the card's row again, on the frames where the gap
 * changes by a whole pixel, and never recomposes the card. At rest it costs a card nothing.
 */
internal fun Modifier.cinemaFocusGap(gaps: CinemaFocusGaps, index: Int, gap: Dp, held: State<Boolean>): Modifier =
    this then CinemaFocusGapElement(gaps, index, gap, held)

/** The spring the row itself moves on, so that the cards before and after part as it slides. */
private val GapRate = sqrt(NuvioScrollDefaults.SCROLL_STIFFNESS)

/** A gap this near its end, and changing this slowly in a second, has a part of a pixel to go. */
private const val GAP_SETTLE_SHARE = 0.004f
private const val GAP_SETTLE_SPEED = 0.05f

/** The room beside one card. */
internal class CardGap {
    var index = 0

    /** How wide it is on either side when it is all the way open, in pixels. */
    var width = 0f

    /** Whether it is to be open: 1 or 0. */
    var target = 0f

    /** How far open it is, and how much that changes in a second. */
    var share = 0f
    var speed = 0f

    /** The room before and after the card, in whole pixels. */
    val before = mutableIntStateOf(0)
    val after = mutableIntStateOf(0)
}

/**
 * The gaps of one row, which open and close as one movement.
 *
 * As focus moves along a row, one gap opens by just as much as the others close, so the cards on
 * either side stay the same distance apart. That only holds if all of them move on the same clock and
 * are rounded together. With an animation and a rounding of its own for each, a held key had them add
 * up to a few pixels more or less from one frame to the next: every card after them shook, and so did
 * the row, which measures the way to the focused card through them.
 */
internal class CinemaFocusGaps(private val scope: CoroutineScope) {
    /** Those that are open, or on their way to or from it. */
    private val active = ArrayList<CardGap>()
    private var moving = false

    /** Puts [gap] where it is to be without moving there. */
    fun place(gap: CardGap) {
        gap.share = gap.target
        gap.speed = 0f
        if (gap.target > 0f) {
            if (gap !in active) active += gap
            arrange()
        } else {
            forget(gap)
            gap.before.intValue = 0
            gap.after.intValue = 0
        }
    }

    /** Takes [gap] to its target from where it is, at the speed it has. */
    fun move(gap: CardGap) {
        if (gap !in active) active += gap
        if (moving) return
        moving = true
        scope.launch { glide() }
    }

    fun forget(gap: CardGap) {
        active -= gap
    }

    private suspend fun glide() {
        // Zero with animations turned off.
        val scale = currentCoroutineContext()[MotionDurationScale]?.scaleFactor ?: 1f
        var last = 0L
        do {
            val goesOn = withFrameNanos { now ->
                val seconds = when {
                    scale == 0f -> Float.POSITIVE_INFINITY
                    last == 0L -> 0f
                    else -> followStepSeconds(((now - last) / scale).toLong())
                }
                last = now
                // Set in the frame itself: focus may move again before this loop has ended.
                step(seconds).also { moving = it }
            }
        } while (goesOn)
    }

    /** Moves all of them on by [seconds]. False once they have arrived. */
    fun step(seconds: Float): Boolean {
        var arrived = true
        if (seconds != Float.POSITIVE_INFINITY) {
            val decay = exp(-GapRate * seconds)
            active.forEach { gap ->
                val left = gap.share - gap.target
                val push = gap.speed + GapRate * left
                val next = (left + push * seconds) * decay
                gap.share = gap.target + next
                gap.speed = (gap.speed - GapRate * push * seconds) * decay
                if (abs(next) > GAP_SETTLE_SHARE || abs(gap.speed) > GAP_SETTLE_SPEED) arrived = false
            }
        }
        if (arrived) {
            active.forEach { gap ->
                gap.share = gap.target
                gap.speed = 0f
            }
        }
        arrange()
        if (arrived) active.removeAll { it.target == 0f }
        return !arrived
    }

    /** Rounds where each card is moved to rather than the room beside it, so that nothing adds up. */
    private fun arrange() {
        if (active.size > 1) active.sortBy { it.index }
        var end = 0f
        var endPx = 0
        active.forEach { gap ->
            val side = gap.width * gap.share.coerceAtLeast(0f)
            val cardPx = (end + side).roundToInt()
            end += 2f * side
            val nextPx = end.roundToInt()
            gap.before.intValue = cardPx - endPx
            gap.after.intValue = nextPx - cardPx
            endPx = nextPx
        }
    }
}

private data class CinemaFocusGapElement(
    val gaps: CinemaFocusGaps,
    val index: Int,
    val gap: Dp,
    val held: State<Boolean>
) : ModifierNodeElement<CinemaFocusGapNode>() {
    override fun create() = CinemaFocusGapNode(gaps, index, gap, held)

    override fun update(node: CinemaFocusGapNode) = node.update(gaps, index, gap, held)

    override fun InspectorInfo.inspectableProperties() {
        name = "cinemaFocusGap"
    }
}

private class CinemaFocusGapNode(
    private var gaps: CinemaFocusGaps,
    private var index: Int,
    private var gap: Dp,
    private var held: State<Boolean>
) : FocusEventModifierNode, LayoutModifierNode, ObserverModifierNode, Modifier.Node() {

    private var hasFocus = false
    private var isHeld = false
    private val room = CardGap()

    private val target: Float get() = if (hasFocus || isHeld) 1f else 0f

    fun update(gaps: CinemaFocusGaps, index: Int, gap: Dp, held: State<Boolean>) {
        val moved = this.gaps !== gaps
        if (moved) this.gaps.forget(room)
        this.gaps = gaps
        this.index = index
        this.gap = gap
        this.held = held
        if (!isAttached) return
        fit()
        if (moved) gaps.place(room)
        onObservedReadsChanged()
    }

    private fun fit() {
        room.index = index
        room.width = with(requireDensity()) { gap.toPx() }
    }

    // Also runs for a card taken from the reuse pool, which must not keep the gap it had before.
    // A held card starts with its gap open.
    override fun onAttach() {
        hasFocus = false
        fit()
        readHeld()
        room.target = target
        gaps.place(room)
    }

    override fun onDetach() {
        gaps.forget(room)
    }

    override fun onObservedReadsChanged() {
        readHeld()
        settle()
    }

    override fun onFocusEvent(focusState: FocusState) {
        if (hasFocus == focusState.hasFocus) return
        hasFocus = focusState.hasFocus
        if (isAttached) settle()
    }

    private fun readHeld() = observeReads { isHeld = held.value }

    private fun settle() {
        if (room.target == target) return
        room.target = target
        gaps.move(room)
    }

    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val before = room.before.intValue
        val both = before + room.after.intValue
        val placeable = measurable.measure(constraints.offset(horizontal = -both))
        return layout(constraints.constrainWidth(placeable.width + both), placeable.height) {
            placeable.placeRelative(before, 0)
        }
    }
}
