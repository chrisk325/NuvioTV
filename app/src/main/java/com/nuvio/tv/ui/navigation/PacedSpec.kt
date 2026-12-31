package com.nuvio.tv.ui.navigation

import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.runtime.Immutable

/** The furthest a frame moves on: two frames of a 50 Hz screen. Later than that, it was held up. */
private const val LONGEST_STEP_NANOS = 41_000_000L

/** Less than this backwards is the rounding of the transition's own clock. */
private const val ROUNDING_NANOS = 1_000_000L

/**
 * The time of an animation whose frames can be held up. A page change starts its clock before the
 * new page is built, so all the time that took comes in one step, and the card would leap by it.
 * Here such a step counts for no more than [LONGEST_STEP_NANOS]. The rest is made up evenly over
 * the time that is left, so the animation still ends when it would have. On time it changes nothing.
 */
internal class PacedClock {
    private var seen = 0L
    private var paced = 0L

    /** Where the animation is at [time] of [duration]. Asked in the order of the frames. */
    fun at(time: Long, duration: Long): Long {
        val now = time.coerceIn(0L, duration)
        if (now < seen - ROUNDING_NANOS) {
            // Taken back by hand, not played.
            seen = now
            paced = now
        } else if (now >= duration) {
            seen = duration
            paced = duration
        } else if (now > seen) {
            val step = minOf(now - seen, LONGEST_STEP_NANOS)
            val rate = (duration - paced).toDouble() / (duration - seen)
            paced = (paced + (step * rate).toLong()).coerceAtMost(duration)
            seen = now
        }
        return paced
    }
}

/** [spec] played after [waitNanos], on a [PacedClock] that starts once the wait is over. */
@Immutable
internal data class PacedSpec(
    private val spec: FiniteAnimationSpec<Float>,
    private val waitNanos: Long = 0L
) : FiniteAnimationSpec<Float> {
    // Each animation asks for its own, and so starts with a clock of its own.
    override fun <V : AnimationVector> vectorize(
        converter: TwoWayConverter<Float, V>
    ): VectorizedFiniteAnimationSpec<V> {
        val played = spec.vectorize(converter)
        val clock = PacedClock()
        return object : VectorizedFiniteAnimationSpec<V> {
            private fun time(playTimeNanos: Long, from: V, to: V, velocity: V) =
                clock.at(playTimeNanos - waitNanos, played.getDurationNanos(from, to, velocity))

            override fun getValueFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V) =
                played.getValueFromNanos(
                    time(playTimeNanos, initialValue, targetValue, initialVelocity),
                    initialValue, targetValue, initialVelocity
                )

            override fun getVelocityFromNanos(playTimeNanos: Long, initialValue: V, targetValue: V, initialVelocity: V) =
                played.getVelocityFromNanos(
                    time(playTimeNanos, initialValue, targetValue, initialVelocity),
                    initialValue, targetValue, initialVelocity
                )

            // Not by way of the clock, which would then be at its end.
            override fun getEndVelocity(initialValue: V, targetValue: V, initialVelocity: V) =
                played.getEndVelocity(initialValue, targetValue, initialVelocity)

            override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V) =
                played.getDurationNanos(initialValue, targetValue, initialVelocity) + waitNanos
        }
    }
}
