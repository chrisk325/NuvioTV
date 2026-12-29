package com.nuvio.tv.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GlideMotionTest {

    private val frame = 1f / 60f

    /** The pill [rows] rows of 72 px above the row that now has it. */
    private fun GlideMotion.from(rows: Int, other: GlideMotion = GlideMotion()) =
        takeOver(other, x = 0f, y = -72f * rows, wider = 0f, taller = 0f)

    @Test
    fun arrivesWithinAThirdOfASecondWithoutOvershoot() {
        val motion = GlideMotion().apply { from(rows = 1) }
        var last = motion.top
        var frames = 0
        while (motion.step(frame)) {
            assertTrue(motion.top in last..0f)
            last = motion.top
            frames++
        }
        assertTrue("took $frames frames", frames in 8..20)
        assertEquals(0f, motion.top, 0f)
        assertFalse(motion.moving)
    }

    @Test
    fun aHeldKeyIsOneMovement() {
        var motion = GlideMotion().apply { from(rows = 1) }
        var focusedRow = 72f
        var place = focusedRow + motion.top
        repeat(45) { index ->
            if (index > 0 && index % 3 == 0) {
                focusedRow += 72f
                motion = GlideMotion().apply { from(rows = 1, other = motion) }
            }
            motion.step(frame)
            val next = focusedRow + motion.top
            val travelled = next - place
            assertTrue("frame $index moved $travelled", travelled > 0f && travelled < 40f)
            // Once under way it keeps its pace from one row to the next.
            if (index > 8) assertTrue("frame $index moved $travelled", travelled > 18f)
            place = next
        }
    }

    @Test
    fun takesTheShapeOfTheNewRow() {
        val motion = GlideMotion()
        motion.takeOver(GlideMotion(), x = 30f, y = 0f, wider = 40f, taller = -10f)
        assertEquals(30f, motion.left, 0f)
        assertEquals(70f, motion.right, 0f)
        assertEquals(-10f, motion.bottom, 0f)
        while (motion.step(frame)) Unit
        assertEquals(0f, motion.right, 0f)
        assertEquals(0f, motion.bottom, 0f)
    }
}
