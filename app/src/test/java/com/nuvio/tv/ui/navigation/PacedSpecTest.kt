package com.nuvio.tv.ui.navigation

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.TargetBasedAnimation
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PacedSpecTest {

    private val frame = 16_666_667L
    private val glide = tween<Float>(440, easing = CubicBezierEasing(0.3f, 0f, 0.1f, 1f))
    private val close = spring<Float>(dampingRatio = 0.857f, stiffness = 150f, visibilityThreshold = 0.002f)

    private fun play(spec: FiniteAnimationSpec<Float>, from: Float = 0f, to: Float = 1f) =
        TargetBasedAnimation(spec, Float.VectorConverter, from, to)

    /** The value of every frame when the frame [held] took [heldFor]. */
    private fun values(animation: TargetBasedAnimation<Float, AnimationVector1D>, held: Int, heldFor: Long): List<Float> {
        val values = mutableListOf(animation.getValueFromNanos(0L))
        var time = 0L
        var count = 0
        while (time < animation.durationNanos) {
            time += if (count++ == held) heldFor else frame
            values += animation.getValueFromNanos(time)
        }
        return values
    }

    private fun longestStep(values: List<Float>) = values.zipWithNext { a, b -> kotlin.math.abs(b - a) }.max()

    @Test
    fun `frames on time play exactly as without it`() {
        for (step in listOf(frame, 2 * frame)) {
            val plain = play(glide)
            val paced = play(PacedSpec(glide))
            var time = 0L
            while (time <= plain.durationNanos + step) {
                assertEquals(plain.getValueFromNanos(time), paced.getValueFromNanos(time), 1e-4f)
                time += step
            }
        }
    }

    @Test
    fun `a first frame held up by building the page does not make the card leap`() {
        val plain = values(play(glide), held = 0, heldFor = 150_000_000L)
        val paced = values(play(PacedSpec(glide)), held = 0, heldFor = 150_000_000L)
        assertTrue("leapt ${plain[1]}", plain[1] > 0.6f)
        assertTrue("leapt ${paced[1]}", paced[1] < 0.06f)
        val smooth = longestStep(values(play(glide), held = -1, heldFor = 0L))
        assertTrue("${longestStep(paced)} against $smooth", longestStep(paced) < smooth * 1.6f)
    }

    @Test
    fun `it ends when it would have and never goes back`() {
        for (held in listOf(0, 3, 9)) {
            val animation = play(PacedSpec(glide))
            assertEquals(play(glide).durationNanos, animation.durationNanos)
            val values = values(animation, held, 120_000_000L)
            assertEquals(1f, values.last(), 0f)
            values.zipWithNext { a, b -> assertTrue("$a then $b", b >= a) }
        }
    }

    @Test
    fun `closing stands still for the wait and then sets off gently even when home took longer`() {
        val wait = 120_000_000L
        val animation = play(PacedSpec(close, wait), from = 1f, to = 0f)
        assertEquals(play(close, 1f, 0f).durationNanos + wait, animation.durationNanos)
        assertEquals(1f, animation.getValueFromNanos(wait), 0f)
        val late = values(play(PacedSpec(close, wait), from = 1f, to = 0f), held = 0, heldFor = 300_000_000L)
        val leapt = values(play(close, from = 1f, to = 0f), held = 0, heldFor = 180_000_000L)
        assertTrue("${leapt[1]}", leapt[1] < 0.5f)
        assertTrue("${late[1]}", late[1] > 0.85f)
        assertEquals(0f, late.last(), 0f)
    }

    @Test
    fun `asking twice in a frame or for the end speed does not move it on`() {
        val animation = play(PacedSpec(glide))
        animation.getVelocityVectorFromNanos(animation.durationNanos)
        val value = animation.getValueFromNanos(5 * frame)
        animation.getVelocityVectorFromNanos(5 * frame)
        assertEquals(value, animation.getValueFromNanos(5 * frame), 0f)
        // The transition's clock is a fraction of its length, and rounds.
        assertEquals(value, animation.getValueFromNanos(5 * frame - 200L), 0f)
    }

    @Test
    fun `it follows when it is taken back by hand`() {
        val animation = play(PacedSpec(glide))
        repeat(20) { animation.getValueFromNanos(it * frame) }
        assertEquals(play(glide).getValueFromNanos(3 * frame), animation.getValueFromNanos(3 * frame), 1e-4f)
    }
}
