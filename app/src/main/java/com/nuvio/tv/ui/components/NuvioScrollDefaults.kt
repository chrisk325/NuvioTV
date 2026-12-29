package com.nuvio.tv.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorizedFiniteAnimationSpec
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.runtime.Immutable
import com.nuvio.tv.ui.theme.NuvioFocus
import kotlin.math.abs

@OptIn(ExperimentalFoundationApi::class)
object NuvioScrollDefaults {

    /**
     * Stiffness of the spring that every list follows the focus on, sideways and up and down.
     *
     * It is set by how far a picture moves from one frame to the next. At 320 a landscape card was
     * 60 px further along each frame: the eye no longer joins such steps up, and sees each poster
     * twice, side by side. At 140 it stays near 40, sets off softly and slides out over half a
     * second. Any softer, and a held key leaves the focused card behind (see dpadRepeatThrottle).
     */
    const val SCROLL_STIFFNESS = 140f

    /**
     * Critically damped: never overshoots, so the row does not wobble back at the end of a move.
     */
    private const val SCROLL_DAMPING = Spring.DampingRatioNoBouncy

    /**
     * The spring used for every focus-driven scroll in the app.
     *
     * Compose's bring-into-view animation only stops once the remaining distance is below
     * 0.01 px, which on this spring means about eight frames (~130 ms) of sub-pixel scrolling per
     * move: every one of those frames relayouts the lazy list and redraws every visible card while
     * nothing visibly moves (and pixel-snapped text shimmers). [focusFollowSpring] lands on the target
     * at a steady pixel per frame instead, so the scroll ends the moment it looks finished.
     */
    val scrollAnimationSpec: AnimationSpec<Float> = focusFollowSpring(
        dampingRatio = SCROLL_DAMPING,
        stiffness = SCROLL_STIFFNESS,
    )

    /** The same resting position as [smoothScrollSpec], with the quicker Cinema settle. */
    val cinemaScrollSpec = object : BringIntoViewSpec {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override val scrollAnimationSpec: AnimationSpec<Float> =
            com.nuvio.tv.ui.theme.CinemaTokens.rowFollow

        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
            smoothScrollSpec.calculateScrollDistance(offset, size, containerSize)
    }

    val smoothScrollSpec: BringIntoViewSpec = object : BringIntoViewSpec {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override val scrollAnimationSpec: AnimationSpec<Float> = NuvioScrollDefaults.scrollAnimationSpec

        override fun calculateScrollDistance(
            offset: Float,
            size: Float,
            containerSize: Float
        ): Float {
            if (containerSize <= 0f || size <= 0f) return 0f
            val itemCenter = offset + size / 2f
            val viewportTarget = containerSize * NuvioFocus.tokens.scrollViewportTarget
            val distance = itemCenter - viewportTarget
            if (offset >= 0f && offset + size <= containerSize && distance > 0f && distance < 12f) {
                return 0f
            }
            return distance
        }
    }

    /**
     * Horizontal card rows: keeps the focused card in the middle of the row.
     *
     * Near either end the row cannot scroll any further (the lazy list clamps), so the first cards
     * stay at the start and the last card ends up at the far edge, inside the row's padding. A
     * card too wide to centre within [edgePaddingPx] on both sides is aligned to the start edge.
     * The scroll animation is taken from [base], so the row keeps the feel of its surroundings.
     */
    fun centeredRowSpec(
        base: BringIntoViewSpec,
        edgePaddingPx: Float,
        isRtl: Boolean
    ): BringIntoViewSpec = object : BringIntoViewSpec {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override val scrollAnimationSpec: AnimationSpec<Float> = base.scrollAnimationSpec

        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
            if (containerSize <= 0f) return 0f
            val childSize = abs(size)
            val distance = if (childSize > containerSize - 2f * edgePaddingPx) {
                if (isRtl) (offset + size) - (containerSize - edgePaddingPx) else offset - edgePaddingPx
            } else {
                if (isRtl) (offset + size) - (containerSize + childSize) / 2f
                else offset - (containerSize - childSize) / 2f
            }
            return if (abs(distance) < 1f) 0f else distance
        }
    }

    /**
     * Wraps the platform's own bring-into-view behaviour (where it pivots, how far it moves) with
     * the settling spring, for when the user turned the Nuvio pivot off. The scroll still ends
     * cleanly instead of crawling through sub-pixel frames.
     */
    fun settled(platform: BringIntoViewSpec): BringIntoViewSpec = object : BringIntoViewSpec {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override val scrollAnimationSpec: AnimationSpec<Float> = platformSettlingSpec

        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float =
            platform.calculateScrollDistance(offset, size, containerSize)
    }

    // Only where it moves to is the platform's; how it gets there is the same in every list.
    private val platformSettlingSpec: AnimationSpec<Float> = focusFollowSpring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = SCROLL_STIFFNESS,
    )
}

/**
 * A float spring that lands exactly on its target as soon as it is within [settleDistance] and
 * moving slower than [settleVelocity] (both in the animated unit, px for scrolling), instead of
 * creeping towards it for the rest of its mathematical tail.
 *
 * Velocity carries through retargeting exactly as with a plain spring, which is what makes
 * repeated D-pad presses glide instead of restarting from rest.
 */
fun settlingSpring(
    dampingRatio: Float = Spring.DampingRatioNoBouncy,
    stiffness: Float = Spring.StiffnessMediumLow,
    settleDistance: Float = 0.5f,
    settleVelocity: Float = 40f,
): FiniteAnimationSpec<Float> = SettlingSpringSpec(
    spring = spring(dampingRatio = dampingRatio, stiffness = stiffness),
    settleDistance = settleDistance,
    settleVelocity = settleVelocity,
    stepped = false,
)

/**
 * A spring for [BringIntoViewSpec.scrollAnimationSpec], and only for that.
 *
 * Bring-into-view does not play a spec from start to end. On every frame it restarts it from the
 * distance that is left and the carried velocity, and asks where it is one frame later, so the
 * play time it passes is the length of that one frame. That has two consequences:
 *
 * - A frame that came late (a new row had to be composed, a collection paused the app) asks for a
 *   step several frames long, and the list lurches forward by all the distance it "missed". Here a
 *   step is at most [followStepNanos], half as long again as a frame of the screen in use, so
 *   after a late frame the glide carries on from where it was, at the speed it had.
 * - The distance that is left is measured from the laid out items, in whole pixels. A soft spring
 *   covers less than a pixel per frame near its end, so the last pixels come in a 1, 0, 0, 1, 0
 *   pattern: the list visibly stutters to its stop, and lays out and redraws all the way through.
 *   Over the last [FOLLOW_LANDING_DISTANCE] the list keeps at least [FOLLOW_LANDING_SPEED], one
 *   pixel per 60 Hz frame, and stops when it gets there.
 *
 * Do not pass this to animateScrollBy or an Animatable: their play time runs from the start of the
 * animation, and would stop at the longest step.
 */
fun focusFollowSpring(
    dampingRatio: Float = Spring.DampingRatioNoBouncy,
    stiffness: Float = Spring.StiffnessMediumLow,
): FiniteAnimationSpec<Float> = SettlingSpringSpec(
    spring = spring(dampingRatio = dampingRatio, stiffness = stiffness),
    settleDistance = FOLLOW_SETTLE_DISTANCE,
    settleVelocity = 40f,
    stepped = true,
)

private const val FOLLOW_SETTLE_DISTANCE = 1f
private const val FOLLOW_LANDING_DISTANCE = 8f

/** Pixels per second. */
private const val FOLLOW_LANDING_SPEED = 60f

/** One and a half frames at 60 Hz. */
private const val SHORTEST_FOLLOW_LIMIT_NANOS = 25_000_000L

@Volatile
private var followStepNanos = SHORTEST_FOLLOW_LIMIT_NANOS

/** Tells the lists how often the screen shows a frame, so that a slow one is not held back. */
internal fun setFollowRefreshRate(refreshRate: Float) {
    if (refreshRate <= 0f) return
    followStepNanos = maxOf(SHORTEST_FOLLOW_LIMIT_NANOS, (1_500_000_000L / refreshRate).toLong())
}

/** A gap this long is no late frame: animations are off, or the app was away. */
private const val FOLLOW_ARRIVED_NANOS = 1_000_000_000L

@Immutable
private class SettlingSpringSpec(
    private val spring: FiniteAnimationSpec<Float>,
    private val settleDistance: Float,
    private val settleVelocity: Float,
    private val stepped: Boolean,
) : FiniteAnimationSpec<Float> {
    override fun <V : AnimationVector> vectorize(
        converter: TwoWayConverter<Float, V>
    ): VectorizedFiniteAnimationSpec<V> =
        VectorizedSettlingSpring(
            delegate = spring.vectorize(converter),
            probe = spring.vectorize(converter),
            settleDistance = settleDistance,
            settleVelocity = settleVelocity,
            stepped = stepped,
        )

    override fun equals(other: Any?): Boolean =
        other is SettlingSpringSpec &&
            other.spring == spring &&
            other.settleDistance == settleDistance &&
            other.settleVelocity == settleVelocity &&
            other.stepped == stepped

    override fun hashCode(): Int =
        ((spring.hashCode() * 31 + settleDistance.hashCode()) * 31 + settleVelocity.hashCode()) * 31 +
            stepped.hashCode()
}

/**
 * A vectorized spring writes its answers into vectors it keeps and hands out, and bring-into-view
 * passes the last velocity it was given straight back in on the next frame. Asking [delegate] for
 * the velocity while working out a value would therefore overwrite the caller's own velocity, and
 * the spring would speed up twice on every frame. [probe] is a second copy for those side
 * questions, whose vectors never leave this class.
 */
private class VectorizedSettlingSpring<V : AnimationVector>(
    private val delegate: VectorizedFiniteAnimationSpec<V>,
    private val probe: VectorizedFiniteAnimationSpec<V>,
    private val settleDistance: Float,
    private val settleVelocity: Float,
    private val stepped: Boolean,
) : VectorizedFiniteAnimationSpec<V> {

    private val maxStepNanos: Long get() = if (stepped) followStepNanos else Long.MAX_VALUE

    // Float springs always animate an AnimationVector1D; anything else is passed through as is.
    private fun isSettled(value: V, target: V, velocity: V): Boolean {
        if (value !is AnimationVector1D || target !is AnimationVector1D || velocity !is AnimationVector1D) {
            return false
        }
        return abs(value.value - target.value) < settleDistance && abs(velocity.value) < settleVelocity
    }

    override fun getValueFromNanos(
        playTimeNanos: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V {
        if (stepped && playTimeNanos >= FOLLOW_ARRIVED_NANOS) return targetValue
        val time = playTimeNanos.coerceAtMost(maxStepNanos)
        val value = position(delegate, time, initialValue, targetValue, initialVelocity)
        val velocity = probe.getVelocityFromNanos(time, initialValue, targetValue, initialVelocity)
        return if (isSettled(value, targetValue, velocity)) targetValue else value
    }

    /** Where the spring is, or a little closer to the target if it is about to creep there. */
    private fun position(
        spring: VectorizedFiniteAnimationSpec<V>,
        time: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V {
        val value = spring.getValueFromNanos(time, initialValue, targetValue, initialVelocity)
        if (!stepped || value !is AnimationVector1D || initialValue !is AnimationVector1D ||
            targetValue !is AnimationVector1D || initialVelocity !is AnimationVector1D
        ) {
            return value
        }
        val left = initialValue.value - targetValue.value
        // Not while it is still swinging the other way after the target moved.
        if (abs(left) > FOLLOW_LANDING_DISTANCE || left * initialVelocity.value > 0f) return value
        val mostLeft = (abs(left) - FOLLOW_LANDING_SPEED * time / 1_000_000_000f).coerceAtLeast(0f)
        if (abs(value.value - targetValue.value) <= mostLeft) return value
        @Suppress("UNCHECKED_CAST")
        return AnimationVector1D(targetValue.value + if (left < 0f) -mostLeft else mostLeft) as V
    }

    override fun getVelocityFromNanos(
        playTimeNanos: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V {
        val time = playTimeNanos.coerceAtMost(maxStepNanos)
        val value = position(probe, time, initialValue, targetValue, initialVelocity)
        val velocity = delegate.getVelocityFromNanos(time, initialValue, targetValue, initialVelocity)
        val arrived = (stepped && playTimeNanos >= FOLLOW_ARRIVED_NANOS) || isSettled(value, targetValue, velocity)
        @Suppress("UNCHECKED_CAST")
        return if (arrived && velocity is AnimationVector1D) AnimationVector1D(0f) as V else velocity
    }

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
        delegate.getDurationNanos(initialValue, targetValue, initialVelocity)
            .let { if (stepped) it.coerceAtLeast(FOLLOW_ARRIVED_NANOS) else it }
}
