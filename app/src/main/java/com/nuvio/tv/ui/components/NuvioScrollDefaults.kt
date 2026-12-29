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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Immutable
import com.nuvio.tv.ui.theme.NuvioFocus
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.sqrt

@OptIn(ExperimentalFoundationApi::class)
object NuvioScrollDefaults {

    /**
     * Stiffness of the spring that every list follows the focus on, sideways and up and down.
     *
     * It is set by how far a picture moves from one frame to the next. At 320 a landscape card was
     * 60 px further along each frame: the eye no longer joins such steps up, and sees each poster
     * twice, side by side. At 80 it stays at 30, and takes a little over eight tenths of a second
     * from setting off to rest. Any softer, and a held key leaves the focused card off screen unless
     * it steps more slowly too (see dpadRepeatThrottle).
     */
    const val SCROLL_STIFFNESS = 80f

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
        stiffness = SCROLL_STIFFNESS,
    )

    /** [scrollAnimationSpec] along a row of cards, where a held key moves the focus card by card. */
    private val rowAnimationSpec: AnimationSpec<Float> = rowFollowSpring(SCROLL_STIFFNESS)

    /** How a row of cards inside [surroundings] follows the focus: the same way, see [rowFollowSpring]. */
    @Suppress("DEPRECATION")
    fun rowAnimation(surroundings: BringIntoViewSpec): AnimationSpec<Float> =
        surroundings.scrollAnimationSpec.let { if (it == scrollAnimationSpec) rowAnimationSpec else it }

    /** The same resting position as [smoothScrollSpec], with the quicker Cinema settle. */
    val cinemaScrollSpec = object : BringIntoViewSpec {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override val scrollAnimationSpec: AnimationSpec<Float> =
            com.nuvio.tv.ui.theme.CinemaTokens.homeFollow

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
     * Given its [state], the row comes to rest at its ends rather than running into them.
     */
    fun centeredRowSpec(
        base: BringIntoViewSpec,
        edgePaddingPx: Float,
        isRtl: Boolean,
        state: LazyListState? = null
    ): BringIntoViewSpec = object : BringIntoViewSpec {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override val scrollAnimationSpec: AnimationSpec<Float> = rowAnimation(base)

        override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
            if (containerSize <= 0f) return 0f
            val childSize = abs(size)
            val distance = if (childSize > containerSize - 2f * edgePaddingPx) {
                if (isRtl) (offset + size) - (containerSize - edgePaddingPx) else offset - edgePaddingPx
            } else {
                if (isRtl) (offset + size) - (containerSize + childSize) / 2f
                else offset - (containerSize - childSize) / 2f
            }
            val reachable = when {
                state == null -> distance
                isRtl -> -state.withinReach(-distance)
                else -> state.withinReach(distance)
            }
            // The cards may still part by a last pixel after the row has landed: not worth a move back.
            return if (abs(reachable) <= 1f) 0f else reachable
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
 * The motion of [focusFollowSpring] for animateScrollBy, whose play time runs from the start of the
 * animation: it eases in, never overshoots and slides out.
 */
fun glideSpring(stiffness: Float): FiniteAnimationSpec<Float> = SettlingSpringSpec(
    spring = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness),
    settleDistance = 0.5f,
    settleVelocity = 40f,
    stepped = false,
    glide = Glide(sqrt(stiffness), easesIn = true),
)

/**
 * A critically damped spring that can ease in.
 *
 * A spring pulls hardest at the very start, when it is furthest from its target: a row at rest is at
 * a third of its top speed one frame later, which reads as a jerk. Here the pull starts at a fifth of
 * that and may only build up with the speed there already is, so the row sets off slowly and gathers
 * way. From there on it is the spring. It only ever holds the spring back, so it cannot overshoot.
 *
 * It is worked out from the distance left and the speed alone, as bring-into-view needs it.
 */
@Immutable
internal data class Glide(private val rate: Float, private val easesIn: Boolean) {

    /** Where something [left] from its target and moving at [speed] is after [seconds], and how fast. */
    fun after(seconds: Float, left: Float, speed: Float): Pair<Float, Float> {
        if (seconds <= 0f) return left to speed
        val steps = ceil(seconds / GLIDE_STEP_SECONDS).toInt()
        val step = seconds / steps
        val decay = exp(-rate * step)
        var x = left
        var v = speed
        repeat(steps) {
            val push = v + rate * x
            var nextX = (x + push * step) * decay
            var nextV = (v - rate * push * step) * decay
            // Only while it sets off: not while it slows down, or still swings away from the target.
            if (easesIn && x * v <= 0f) {
                val towards = if (x > 0f) -1f else 1f
                val now = v * towards
                val most = now + (EASE_IN_START * rate * rate * abs(x) + EASE_IN_GAIN * rate * now) * step
                if (nextV * towards > most) {
                    nextV = most * towards
                    nextX = x + (v + nextV) / 2f * step
                }
            }
            x = nextX
            v = nextV
        }
        return x to v
    }

    private companion object {
        const val GLIDE_STEP_SECONDS = 0.004f
        const val EASE_IN_START = 0.2f
        const val EASE_IN_GAIN = 2f
    }
}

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
 * animation, and would stop at the longest step. [glideSpring] is for those.
 */
fun focusFollowSpring(
    stiffness: Float = Spring.StiffnessMediumLow,
    /** Sets off slowly and gathers way, see [Glide]. */
    easesIn: Boolean = true,
): FiniteAnimationSpec<Float> = SettlingSpringSpec(
    spring = spring(dampingRatio = Spring.DampingRatioNoBouncy, stiffness = stiffness),
    settleDistance = FOLLOW_SETTLE_DISTANCE,
    settleVelocity = FOLLOW_SETTLE_VELOCITY,
    stepped = true,
    glide = Glide(sqrt(stiffness), easesIn),
)

internal const val FOLLOW_SETTLE_DISTANCE = 1f
internal const val FOLLOW_LANDING_DISTANCE = 8f

/** Pixels per second. */
internal const val FOLLOW_SETTLE_VELOCITY = 40f
internal const val FOLLOW_LANDING_SPEED = 60f

/** One and a half frames at 60 Hz. */
private const val SHORTEST_FOLLOW_LIMIT_NANOS = 25_000_000L

@Volatile
private var followStepNanos = SHORTEST_FOLLOW_LIMIT_NANOS

/** Tells the lists how often the screen shows a frame, so that a slow one is not held back. */
internal fun setFollowRefreshRate(refreshRate: Float) {
    if (refreshRate <= 0f) return
    followStepNanos = maxOf(SHORTEST_FOLLOW_LIMIT_NANOS, (1_500_000_000L / refreshRate).toLong())
}

/** The seconds a list that follows the focus moves on by when the last frame was [nanos] ago. */
internal fun followStepSeconds(nanos: Long): Float = nanos.coerceIn(0L, followStepNanos) / 1_000_000_000f

/** A gap this long is no late frame: animations are off, or the app was away. */
internal const val FOLLOW_ARRIVED_NANOS = 1_000_000_000L

private const val EASE_IN_EXTRA_NANOS = 250_000_000L

@Immutable
private class SettlingSpringSpec(
    private val spring: FiniteAnimationSpec<Float>,
    private val settleDistance: Float,
    private val settleVelocity: Float,
    private val stepped: Boolean,
    private val glide: Glide? = null,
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
            glide = glide,
        )

    override fun equals(other: Any?): Boolean =
        other is SettlingSpringSpec &&
            other.spring == spring &&
            other.settleDistance == settleDistance &&
            other.settleVelocity == settleVelocity &&
            other.stepped == stepped &&
            other.glide == glide

    override fun hashCode(): Int =
        (((spring.hashCode() * 31 + settleDistance.hashCode()) * 31 + settleVelocity.hashCode()) * 31 +
            stepped.hashCode()) * 31 + glide.hashCode()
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
    private val glide: Glide?,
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
        val velocity = speed(probe, time, initialValue, targetValue, initialVelocity)
        return if (isSettled(value, targetValue, velocity)) targetValue else value
    }

    /** What is left of the way after [time], and the speed then. Null where the plain spring is used. */
    private fun glided(time: Long, initialValue: V, targetValue: V, initialVelocity: V): Pair<Float, Float>? {
        if (glide == null || initialValue !is AnimationVector1D || targetValue !is AnimationVector1D ||
            initialVelocity !is AnimationVector1D
        ) {
            return null
        }
        return glide.after(time / 1_000_000_000f, initialValue.value - targetValue.value, initialVelocity.value)
    }

    @Suppress("UNCHECKED_CAST")
    private fun vector(value: Float): V = AnimationVector1D(value) as V

    private fun speed(
        spring: VectorizedFiniteAnimationSpec<V>,
        time: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V = glided(time, initialValue, targetValue, initialVelocity)?.let { (_, speed) -> vector(speed) }
        ?: spring.getVelocityFromNanos(time, initialValue, targetValue, initialVelocity)

    /** Where the spring is, or a little closer to the target if it is about to creep there. */
    private fun position(
        spring: VectorizedFiniteAnimationSpec<V>,
        time: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V {
        val value = glided(time, initialValue, targetValue, initialVelocity)
            ?.let { (left, _) -> vector((targetValue as AnimationVector1D).value + left) }
            ?: spring.getValueFromNanos(time, initialValue, targetValue, initialVelocity)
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
        val velocity = speed(delegate, time, initialValue, targetValue, initialVelocity)
        val arrived = (stepped && playTimeNanos >= FOLLOW_ARRIVED_NANOS) || isSettled(value, targetValue, velocity)
        @Suppress("UNCHECKED_CAST")
        return if (arrived && velocity is AnimationVector1D) AnimationVector1D(0f) as V else velocity
    }

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
        delegate.getDurationNanos(initialValue, targetValue, initialVelocity)
            // Easing in takes a little longer than the spring by itself.
            .let { if (glide != null && !stepped) it + EASE_IN_EXTRA_NANOS else it }
            .let { if (stepped) it.coerceAtLeast(FOLLOW_ARRIVED_NANOS) else it }
}
