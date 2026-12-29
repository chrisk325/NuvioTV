package com.nuvio.tv.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt

class SettlingSpringTest {

    private val frameNanos = 16_666_667L

    /**
     * Steps [spec] towards zero the way Compose's bring-into-view animation does: one frame at a
     * time, from the current value with the carried velocity, until the remaining distance is
     * below 0.01 px. Returns the frame count and the furthest the value went past zero.
     */
    private fun framesToRest(spec: AnimationSpec<Float>, start: Float): Pair<Int, Float> {
        val vectorized = spec.vectorize(Float.VectorConverter)
        val zero = AnimationVector1D(0f)
        var value = start
        var velocity = AnimationVector1D(0f)
        var frames = 0
        var overshoot = 0f
        while (abs(value) >= 0.01f && frames < 10_000) {
            val current = AnimationVector1D(value)
            val next = vectorized.getValueFromNanos(frameNanos, current, zero, velocity).value
            velocity = vectorized.getVelocityFromNanos(frameNanos, current, zero, velocity)
            value = next
            if (start > 0f && value < 0f) overshoot = maxOf(overshoot, -value)
            frames++
        }
        return frames to overshoot
    }

    @Test
    fun `scroll spring lands exactly and well before the plain spring tail`() {
        val (settledFrames, overshoot) = framesToRest(NuvioScrollDefaults.scrollAnimationSpec, 300f)
        val (plainFrames, _) = framesToRest(spring(dampingRatio = 1f, stiffness = NuvioScrollDefaults.SCROLL_STIFFNESS), 300f)

        assertEquals(0f, overshoot, 0f)
        assertTrue("settled in $settledFrames frames, plain $plainFrames", settledFrames < plainFrames)
        // The plain spring spends its last stretch moving less than half a pixel per frame.
        assertTrue("settled in $settledFrames frames, plain $plainFrames", plainFrames - settledFrames >= 6)
        // About 0.7 s at 60 Hz for a one-card move, nearly all of it visible motion.
        assertTrue("took $settledFrames frames", settledFrames <= 48)
    }

    @Test
    fun `settling never cuts a move that is still visibly travelling`() {
        val vectorized = settlingSpring(stiffness = 280f).vectorize(Float.VectorConverter)
        val zero = AnimationVector1D(0f)
        // Close to the target but still moving fast: must not snap.
        val value = vectorized.getValueFromNanos(
            frameNanos, AnimationVector1D(0.4f), zero, AnimationVector1D(-500f)
        ).value
        assertTrue(value != 0f)
    }

    @Test
    fun `a late frame continues the glide instead of jumping`() {
        val spec = focusFollowSpring(stiffness = 280f).vectorize(Float.VectorConverter)
        val zero = AnimationVector1D(0f)
        val start = AnimationVector1D(500f)
        val rest = AnimationVector1D(0f)
        val longestStep = spec.getValueFromNanos(25_000_000L, start, zero, rest).value
        val tenFrames = spec.getValueFromNanos(10 * frameNanos, start, zero, rest).value
        assertEquals(longestStep, tenFrames, 0f)
        assertTrue(tenFrames > 0f)
    }

    @Test
    fun `with animations off the scroll arrives in one step`() {
        val spec = focusFollowSpring(stiffness = 280f).vectorize(Float.VectorConverter)
        val zero = AnimationVector1D(0f)
        val start = AnimationVector1D(500f)
        val rest = AnimationVector1D(0f)
        val duration = spec.getDurationNanos(start, zero, rest)
        assertEquals(0f, spec.getValueFromNanos(duration, start, zero, rest).value, 0f)
    }

    @Test
    fun `the list slows down evenly to its stop`() {
        for (stiffness in listOf(NuvioScrollDefaults.SCROLL_STIFFNESS, 320f)) {
            val spec = focusFollowSpring(stiffness = stiffness).vectorize(Float.VectorConverter)
            val zero = AnimationVector1D(0f)
            var left = 300
            var velocity = AnimationVector1D(0f)
            var carry = 0f
            val moves = mutableListOf<Int>()
            // As a lazy list does: it moves in whole pixels, and what is left is measured from it.
            while (left != 0 && moves.size < 1_000) {
                val current = AnimationVector1D(left.toFloat())
                val next = spec.getValueFromNanos(frameNanos, current, zero, velocity).value
                velocity = spec.getVelocityFromNanos(frameNanos, current, zero, velocity)
                carry += left - next
                val move = if (abs(carry) > 0.5f) carry.roundToInt() else 0
                carry -= move
                left -= move
                moves += move
            }
            assertEquals(300, moves.sum())
            assertTrue("$stiffness: $moves", moves.all { it > 0 })
        }
    }

    @Test
    fun `a glide sets off gently and never passes its target`() {
        val glide = Glide(rate = 10f, easesIn = true)
        val spring = Glide(rate = 10f, easesIn = false)
        val frame = 1f / 60f
        assertTrue(500f - glide.after(frame, 500f, 0f).first < (500f - spring.after(frame, 500f, 0f).first) / 2f)
        var left = 500f
        var speed = 0f
        val moves = mutableListOf<Float>()
        repeat(90) {
            val (nextLeft, nextSpeed) = glide.after(frame, left, speed)
            moves += left - nextLeft
            left = nextLeft
            speed = nextSpeed
        }
        assertTrue(moves.all { it >= 0f })
        assertTrue(left in 0f..0.5f)
        // Gathers way for a while, then only slows down.
        val fastest = moves.indexOf(moves.max())
        assertTrue("fastest at frame $fastest", fastest in 5..12)
        assertTrue(moves.take(fastest + 1).zipWithNext().all { (now, next) -> next >= now })
        assertTrue(moves.drop(fastest).zipWithNext().all { (now, next) -> next <= now })
    }

    @Test
    fun `asking for a value leaves the carried velocity alone`() {
        val zero = AnimationVector1D(0f)
        val start = AnimationVector1D(500f)
        for (spec in listOf(settlingSpring(stiffness = 280f), focusFollowSpring(stiffness = 280f))) {
            val vectorized = spec.vectorize(Float.VectorConverter)
            val velocity = vectorized.getVelocityFromNanos(frameNanos, start, zero, AnimationVector1D(0f))
            val before = velocity.value
            vectorized.getValueFromNanos(frameNanos, start, zero, velocity)
            assertEquals(before, velocity.value, 0f)
        }
    }
}
