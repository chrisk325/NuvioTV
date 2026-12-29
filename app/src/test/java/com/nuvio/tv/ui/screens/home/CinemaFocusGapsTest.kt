package com.nuvio.tv.ui.screens.home

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaFocusGapsTest {

    private val frame = 1f / 60f

    // Nothing is launched: the tests take each step themselves.
    private val gaps = CinemaFocusGaps(CoroutineScope(Job().apply { cancel() }))

    private fun row(width: Float) = List(12) { place ->
        CardGap().apply {
            index = place
            this.width = width
            target = if (place == 0) 1f else 0f
            gaps.place(this)
        }
    }

    private fun CardGap.room() = before.intValue + after.intValue

    private fun List<CardGap>.focus(from: Int, to: Int) {
        this[from].target = 0f
        gaps.move(this[from])
        this[to].target = 1f
        gaps.move(this[to])
    }

    @Test
    fun `the cards after the focused one stay put while a key is held`() {
        // 18 dp at the densities TVs use, one of which does not come to whole pixels.
        for (width in listOf(36f, 72f, 23.94f)) {
            val row = row(width)
            val room = row.sumOf { it.room() }
            for (step in 0 until 9) {
                row.focus(step, step + 1)
                repeat(15) { index ->
                    gaps.step(if (step == 0 && index == 0) 0f else frame)
                    assertEquals("$width, step $step, frame $index", room, row.sumOf { it.room() })
                }
            }
            row.forEach(gaps::forget)
        }
    }

    @Test
    fun `a card between two gaps never moves back`() {
        val row = row(36f)
        fun place(card: Int) = row.take(card).sumOf { it.room() } + row[card].before.intValue
        row.focus(0, 1)
        var last = place(1)
        repeat(90) {
            gaps.step(frame)
            val now = place(1)
            assertTrue(now <= last)
            last = now
        }
        assertEquals(36, last)
    }

    @Test
    fun `it ends with one gap open and the same room on either side`() {
        val row = row(36f)
        row.focus(0, 3)
        var frames = 0
        while (gaps.step(frame)) frames++
        assertTrue("took $frames frames", frames in 30..75)
        row.forEachIndexed { place, gap ->
            assertEquals(if (place == 3) 36 else 0, gap.before.intValue)
            assertEquals(if (place == 3) 36 else 0, gap.after.intValue)
        }
    }

    @Test
    fun `with animations off the gap opens in one step`() {
        val row = row(36f)
        row.focus(0, 1)
        assertTrue(!gaps.step(Float.POSITIVE_INFINITY))
        assertEquals(0, row[0].room())
        assertEquals(72, row[1].room())
    }
}
