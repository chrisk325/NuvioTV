package com.nuvio.tv.ui.components

import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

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
        val (plainFrames, _) = framesToRest(spring(dampingRatio = 1f, stiffness = 280f), 300f)

        assertEquals(0f, overshoot, 0f)
        assertTrue("settled in $settledFrames frames, plain $plainFrames", settledFrames < plainFrames)
        // The plain spring spends its last stretch moving less than half a pixel per frame.
        assertTrue("settled in $settledFrames frames, plain $plainFrames", plainFrames - settledFrames >= 6)
        // About 0.7 s at 60 Hz for a one-card move, nearly all of it visible motion.
        assertTrue("took $settledFrames frames", settledFrames <= 42)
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
}
