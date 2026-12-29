package com.nuvio.tv.ui.components

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.snapshots.Snapshot
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlin.math.sqrt

/** While a key is held the row keeps closer to the focus: this many times the spring's own rate. */
private const val HELD_RATE_SHARE = 1.8f

/** A held step is spread over a little more than the time to the next, so a late one leaves no gap. */
private const val HELD_SPREAD = 1.1f

/** Less than this is the row's cards parting around the focused one, not a step to another card. */
private const val STEP_DISTANCE = 8f

/** A step shows in the row's distance within a few frames. One older than this belongs to no jump. */
private const val STEP_AGE_NANOS = 200_000_000L

/** A key only repeats every so often, so its steps are further apart than they have to be. */
private const val FIRST_PERIOD_SHARE = 1.15f

/** The steps a held Left or Right takes along a row, noted by dpadRepeatThrottle. Main thread only. */
internal class HeldSteps {
    var count = 0
        private set

    /** The seconds from one step to the next. */
    var period = 0f
        private set

    private var lastNanos = 0L

    /** The held key moves the focus now. Steps are at least [gateMs] apart. */
    fun step(nowNanos: Long, gateMs: Long) {
        val expected = gateMs * FIRST_PERIOD_SHARE / 1000f
        val measured = (nowNanos - lastNanos) / 1_000_000_000f
        period = if (count == 0 || measured > expected * 2f) expected
        else (period + measured.coerceAtLeast(expected / 2f)) / 2f
        lastNanos = nowNanos
        count++
    }

    fun justTaken(nowNanos: Long): Boolean = count > 0 && nowNanos - lastNanos < STEP_AGE_NANOS
}

/** One key is held at a time, whichever row it is in. */
internal val HeldRowSteps = HeldSteps()

/**
 * The spring of [focusFollowSpring] for rows of cards, moving the same way on a single press.
 *
 * Up and down, a held key drags the page at an even speed. Along a row it moves the focus card by
 * card, and a spring that is told of each new card as it comes pulls away and slows down again four
 * times a second. So the way to a card that a held key steps to is let out evenly over the time to
 * its next step: the row takes up one speed and keeps it.
 *
 * It also keeps count of the parts of a pixel the list has yet to move. What is left is measured
 * from the laid out cards, in whole pixels, and those parts would be asked for twice.
 *
 * Only for [androidx.compose.foundation.gestures.BringIntoViewSpec.scrollAnimationSpec]: it remembers
 * the frame before, and needs its value and then its velocity asked for once a frame.
 */
internal fun rowFollowSpring(stiffness: Float): FiniteAnimationSpec<Float> = RowFollowSpec(stiffness)

@Immutable
private data class RowFollowSpec(private val stiffness: Float) : FiniteAnimationSpec<Float> {
    // Bring-into-view asks for this once for each scroll, so each starts with nothing remembered.
    override fun <V : AnimationVector> vectorize(
        converter: TwoWayConverter<Float, V>
    ): VectorizedFiniteAnimationSpec<V> = VectorizedRowFollow(converter, RowFollow(sqrt(stiffness)))
}

private class VectorizedRowFollow<V : AnimationVector>(
    private val converter: TwoWayConverter<Float, V>,
    private val follow: RowFollow,
) : VectorizedFiniteAnimationSpec<V> {

    override fun getValueFromNanos(
        playTimeNanos: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V {
        val target = converter.convertFromVector(targetValue)
        follow.move(
            seconds = if (playTimeNanos >= FOLLOW_ARRIVED_NANOS) Float.POSITIVE_INFINITY
            else followStepSeconds(playTimeNanos),
            left = converter.convertFromVector(initialValue) - target,
            velocity = converter.convertFromVector(initialVelocity),
            nowNanos = System.nanoTime()
        )
        return converter.convertToVector(target + follow.left)
    }

    override fun getVelocityFromNanos(
        playTimeNanos: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V = converter.convertToVector(follow.velocity)

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long = FOLLOW_ARRIVED_NANOS
}

/** One scroll of a row towards the focused card, frame by frame. */
internal class RowFollow(private val rate: Float, private val steps: HeldSteps = HeldRowSteps) {
    private val glide = Glide(rate, easesIn = true)
    private val heldRate = rate * HELD_RATE_SHARE

    /** What is left of the way after the last [move]. */
    var left = 0f
        private set
    var velocity = 0f
        private set

    /** The part of a pixel the list has been asked for and not moved yet. */
    private var carry = 0f

    /** What the list should measure on the next frame, unless the focus moves on. */
    private var expected = Float.NaN

    /** The part of the way that a held key has added and that is still to be let out, at [pace]. */
    private var waiting = 0f
    private var pace = 0f
    private var stepsSeen = -1

    /** Moves on by [seconds] from [left], as measured now, at [velocity]. */
    fun move(seconds: Float, left: Float, velocity: Float, nowNanos: Long) {
        takeStep(if (expected.isNaN()) left else left - expected, left, nowNanos)
        // The list has all it was asked for and is still not there: the way ends between two pixels.
        if (abs(left - carry) < 0.01f) carry = 0f
        val start = left - carry
        var x = start
        var v = velocity
        var time = seconds
        if (time == Float.POSITIVE_INFINITY) {
            x = 0f
            v = 0f
            waiting = 0f
            time = 0f
        }

        if (waiting * x <= 0f) waiting = 0f else if (abs(waiting) > abs(x)) waiting = x
        if (waiting != 0f && time > 0f) {
            // The same spring, after a target that moves off at [pace].
            val evenly = minOf(time, abs(waiting) / pace)
            val drift = if (waiting > 0f) pace else -pace
            val lag = 2f * drift / heldRate
            val offset = x - waiting - lag
            val push = v + drift + heldRate * offset
            val decay = exp(-heldRate * evenly)
            waiting -= drift * evenly
            x = (offset + push * evenly) * decay + lag + waiting
            v = (v + drift - heldRate * push * evenly) * decay - drift
            time -= evenly
            if (time > 0f) waiting = 0f
        }
        if (time > 0f) {
            val from = x
            val closing = if (x > 0f) -v else v
            if (closing > rate * abs(x)) {
                // Too fast to stop in time, as when the end of the row comes in sight: slow down evenly.
                val decay = if (x == 0f) 0f else exp(-closing / abs(x) * time)
                x *= decay
                v *= decay
            } else {
                val (nextX, nextV) = glide.after(time, x, v)
                x = nextX
                v = nextV
            }
            if (abs(from) <= FOLLOW_LANDING_DISTANCE && from * v <= 0f) {
                val mostLeft = (abs(from) - FOLLOW_LANDING_SPEED * time).coerceAtLeast(0f)
                if (abs(x) > mostLeft) x = if (from < 0f) -mostLeft else mostLeft
            }
            if (abs(x) < FOLLOW_SETTLE_DISTANCE && abs(v) < FOLLOW_SETTLE_VELOCITY) {
                x = 0f
                v = 0f
            }
        }
        if (x * start < 0f) {
            x = 0f
            v = 0f
        }

        // The list adds this to its own part of a pixel, and moves once that makes more than half of one.
        this.left = x + carry
        this.velocity = v
        val wanted = left - x
        val moved = if (abs(wanted) > 0.5f) wanted.roundToInt() else 0
        carry = wanted - moved
        expected = left - moved
    }

    /** The way to the focused card is [jump] longer than it should be: focus has moved on. */
    private fun takeStep(jump: Float, left: Float, nowNanos: Long) {
        if (abs(jump) < STEP_DISTANCE) return
        val held = steps.count != stepsSeen && steps.justTaken(nowNanos)
        stepsSeen = steps.count
        if (held && jump * left > 0f) {
            waiting = (if (waiting * jump > 0f) waiting else 0f) + jump
            pace = abs(waiting) / (steps.period * HELD_SPREAD)
        } else {
            waiting = 0f
        }
    }
}

/**
 * As much of [distance] as this row can scroll, in the direction of its items. The way to a card near
 * either end is longer than that, and a spring that is let run for all of it hits the end of the row
 * at speed instead of coming to rest there. The end is only known once its card is on screen.
 */
internal fun LazyListState.withinReach(distance: Float): Float {
    val layout = Snapshot.withoutReadObservation { layoutInfo }
    val items = layout.visibleItemsInfo
    if (distance > 0f) {
        val last = items.lastOrNull() ?: return distance
        if (last.index != layout.totalItemsCount - 1) return distance
        val contentEnd = layout.viewportEndOffset - layout.afterContentPadding
        return distance.coerceAtMost((last.offset + last.size - contentEnd).coerceAtLeast(0).toFloat())
    }
    val first = items.firstOrNull() ?: return distance
    if (first.index != 0) return distance
    return distance.coerceAtLeast(first.offset.coerceAtMost(0).toFloat())
}
