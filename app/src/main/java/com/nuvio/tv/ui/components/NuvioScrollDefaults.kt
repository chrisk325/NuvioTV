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
     * Stiffness of the focus-follow scroll spring.
     *
     * The old value (180) gave a floaty glide whose tail lasted well over half a second, so the
     * list was still relaying out while the user had already pressed again. 280 keeps the glide
     * (peak speed of a one-card step stays near 30 px per 60 Hz frame, so there is no visible
     * stepping) but settles noticeably sooner and keeps the list within about one card of focus
     * while a direction key is held.
     */
    private const val SCROLL_STIFFNESS = 280f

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
     * nothing visibly moves (and pixel-snapped text shimmers). [settlingSpring] snaps to the target once it
     * is within half a pixel and nearly still, so the scroll ends the moment it looks finished.
     */
    val scrollAnimationSpec: AnimationSpec<Float> = settlingSpring(
        dampingRatio = SCROLL_DAMPING,
        stiffness = SCROLL_STIFFNESS,
    )

    /** The same resting position as [smoothScrollSpec], with the quicker Cinema settle. */
    val cinemaScrollSpec = object : BringIntoViewSpec {
        @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
        override val scrollAnimationSpec: AnimationSpec<Float> =
            com.nuvio.tv.ui.theme.CinemaTokens.rowScroll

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

    // The platform default is spring() (stiffness 1500, critically damped): keep that feel.
    private val platformSettlingSpec: AnimationSpec<Float> = settlingSpring(
        dampingRatio = Spring.DampingRatioNoBouncy,
        stiffness = Spring.StiffnessMedium,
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
)

@Immutable
private class SettlingSpringSpec(
    private val spring: FiniteAnimationSpec<Float>,
    private val settleDistance: Float,
    private val settleVelocity: Float,
) : FiniteAnimationSpec<Float> {
    override fun <V : AnimationVector> vectorize(
        converter: TwoWayConverter<Float, V>
    ): VectorizedFiniteAnimationSpec<V> =
        VectorizedSettlingSpring(spring.vectorize(converter), settleDistance, settleVelocity)

    override fun equals(other: Any?): Boolean =
        other is SettlingSpringSpec &&
            other.spring == spring &&
            other.settleDistance == settleDistance &&
            other.settleVelocity == settleVelocity

    override fun hashCode(): Int =
        (spring.hashCode() * 31 + settleDistance.hashCode()) * 31 + settleVelocity.hashCode()
}

private class VectorizedSettlingSpring<V : AnimationVector>(
    private val delegate: VectorizedFiniteAnimationSpec<V>,
    private val settleDistance: Float,
    private val settleVelocity: Float,
) : VectorizedFiniteAnimationSpec<V> {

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
        val value = delegate.getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
        val velocity = delegate.getVelocityFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
        return if (isSettled(value, targetValue, velocity)) targetValue else value
    }

    override fun getVelocityFromNanos(
        playTimeNanos: Long,
        initialValue: V,
        targetValue: V,
        initialVelocity: V
    ): V {
        val value = delegate.getValueFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
        val velocity = delegate.getVelocityFromNanos(playTimeNanos, initialValue, targetValue, initialVelocity)
        @Suppress("UNCHECKED_CAST")
        return if (isSettled(value, targetValue, velocity)) AnimationVector1D(0f) as V else velocity
    }

    override fun getDurationNanos(initialValue: V, targetValue: V, initialVelocity: V): Long =
        delegate.getDurationNanos(initialValue, targetValue, initialVelocity)
}
