package com.nuvio.tv.ui.components

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sqrt

class RowFollowTest {

    private val frameNanos = 16_666_667L
    private val rate = sqrt(NuvioScrollDefaults.SCROLL_STIFFNESS)
    private val card = 260

    private class Press(val frame: Int, val cards: Int, val held: Boolean)

    /** One press, and then the key's own repeats once it has been held for half a second. */
    private fun hold(steps: Int) = listOf(Press(0, 1, held = false)) +
        List(steps) { Press(30 + it * 15, 1, held = true) }

    /**
     * The pixels a row moves by on each frame, as Compose scrolls it: in whole ones, with the rest
     * kept for later, and with what is left measured from where the row is.
     */
    private fun moves(presses: List<Press>, frames: Int, frameNanos: Long = this.frameNanos, end: Int = Int.MAX_VALUE): List<Int> {
        val steps = HeldSteps()
        var follow: RowFollow? = null
        var focused = 0
        var place = 0
        var pending = 0f
        var velocity = 0f
        val moves = mutableListOf<Int>()
        for (frame in 0 until frames) {
            val now = 1_000_000_000L + frame * frameNanos
            presses.filter { it.frame == frame }.forEach {
                if (it.held) steps.step(now, gateMs = 210)
                focused += it.cards * card
            }
            val left = (minOf(focused, end) - place).toFloat()
            if (left == 0f) {
                follow = null
                velocity = 0f
                moves += 0
                continue
            }
            val current = follow ?: RowFollow(rate, steps).also { follow = it }
            current.move(frameNanos / 1_000_000_000f, left, velocity, now)
            velocity = current.velocity
            pending += left - current.left
            val move = if (abs(pending) > 0.5f) pending.roundToInt() else 0
            pending -= move
            place += move
            moves += move
        }
        assertEquals("came to rest on the focused card", minOf(focused, end), place)
        return moves
    }

    @Test
    fun `a single press moves as the page does`() {
        val page = focusFollowSpring(stiffness = NuvioScrollDefaults.SCROLL_STIFFNESS).vectorize(Float.VectorConverter)
        val zero = AnimationVector1D(0f)
        var value = AnimationVector1D(card.toFloat())
        var velocity = AnimationVector1D(0f)
        var place = 0
        moves(listOf(Press(0, 1, held = false)), frames = 80).forEachIndexed { frame, move ->
            val next = page.getValueFromNanos(frameNanos, value, zero, velocity)
            velocity = page.getVelocityFromNanos(frameNanos, value, zero, velocity)
            value = next
            place += move
            assertEquals("frame $frame", card - value.value, place.toFloat(), 1.01f)
        }
    }

    @Test
    fun `a held key moves the row at one speed`() {
        val moves = moves(hold(steps = 16), frames = 360)
        assertTrue("never back: $moves", moves.all { it >= 0 })
        // From the second held step to the last.
        val underWay = moves.subList(60, 255)
        assertTrue("$underWay", underWay.max() - underWay.min() <= 3)
        // It gathers way and slows down without a lurch.
        assertTrue("$moves", moves.zipWithNext().all { (now, next) -> abs(next - now) <= 3 })
    }

    @Test
    fun `the focused card stays close while a key is held`() {
        val moves = moves(hold(steps = 16), frames = 360)
        var place = 0
        moves.forEachIndexed { frame, move ->
            place += move
            val focused = hold(steps = 16).count { it.frame <= frame } * card
            assertTrue("frame $frame", focused - place <= card * 1.7f)
        }
    }

    @Test
    fun `a row whose end comes in sight still comes to rest`() {
        val steps = HeldSteps()
        val follow = RowFollow(rate, steps)
        // On its way to a card far off at full speed when the last one turns up 60 px ahead.
        var left = 60f
        var velocity = -1100f
        val moves = mutableListOf<Float>()
        while (left != 0f && moves.size < 200) {
            follow.move(frameNanos / 1_000_000_000f, left, velocity, 0L)
            velocity = follow.velocity
            moves += left - follow.left
            left = (left - moves.last()).roundToInt().toFloat()
        }
        assertEquals(0f, left, 0f)
        assertTrue("$moves", moves.size > 6)
        assertTrue("$moves", moves.all { it > -0.51f })
    }

    @Test
    fun `it lands wherever the frames fall`() {
        for (hz in listOf(24, 30, 50, 60, 120)) {
            val nanos = 1_000_000_000L / hz
            val moves = moves(listOf(Press(0, 1, false), Press(hz / 4, 1, false), Press(hz / 2, -1, false)), hz * 4, nanos)
            assertEquals("$hz", card, moves.sum())
        }
    }

    @Test
    fun `a way that ends between two pixels is not chased for ever`() {
        val follow = RowFollow(rate, HeldSteps())
        // The list only moves in whole pixels: once it has gone past, the row counts as there.
        var place = 0
        var pending = 0f
        var velocity = 0f
        var frames = 0
        while (place < 40.3f && frames < 500) {
            val left = 40.3f - place
            follow.move(frameNanos / 1_000_000_000f, left, velocity, 0L)
            velocity = follow.velocity
            pending += left - follow.left
            val move = if (abs(pending) > 0.5f) pending.roundToInt() else 0
            pending -= move
            place += move
            frames++
        }
        assertEquals(41, place)
    }

    @Test
    fun `with animations off the row arrives in one step`() {
        val spec = rowFollowSpring(stiffness = 80f).vectorize(Float.VectorConverter)
        val zero = AnimationVector1D(0f)
        val start = AnimationVector1D(500f)
        val duration = spec.getDurationNanos(start, zero, zero)
        assertEquals(0f, spec.getValueFromNanos(duration, start, zero, zero).value, 0f)
        assertEquals(0f, spec.getVelocityFromNanos(duration, start, zero, zero).value, 0f)
    }

    @Test
    fun `only the app's own spring is replaced along a row`() {
        val row = NuvioScrollDefaults.rowAnimation(NuvioScrollDefaults.smoothScrollSpec)
        assertTrue(row != NuvioScrollDefaults.scrollAnimationSpec)
        assertEquals(row, NuvioScrollDefaults.rowAnimation(NuvioScrollDefaults.cinemaScrollSpec))
        assertEquals(row, NuvioScrollDefaults.rowAnimation(NuvioScrollDefaults.settled(NuvioScrollDefaults.smoothScrollSpec)))
    }
}
