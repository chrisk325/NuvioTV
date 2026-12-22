package com.nuvio.tv.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CinemaMenuPlacementTest {
    private val screen = Size(960f, 540f)
    private val menu = Size(292f, 260f)
    private val edge = 28f
    private val gap = 18f

    private fun enlarge(card: Size) = enlargedCardSize(card, screen, menu.width, edge, gap, smallHeight = 64f)

    @Test
    fun `a poster grows a lot and keeps its proportions`() {
        val size = enlarge(Size(126f, 189f))
        assertTrue(size.height > 189f * 1.7f)
        assertEquals(126f / 189f, size.width / size.height, 0.001f)
    }

    @Test
    fun `the menu opens on the side with room and nothing leaves the screen`() {
        val size = enlarge(Size(126f, 189f))
        for (x in 0..960 step 40) for (y in 0..540 step 60) {
            val placed = placeCinemaMenu(screen, Offset(x.toFloat(), y.toFloat()), size, menu, edge, gap)
            assertTrue(placed.card.left >= edge && placed.card.right <= screen.width - edge + 0.01f)
            assertTrue(placed.card.top >= edge && placed.card.bottom <= screen.height - edge + 0.01f)
            if (placed.menuOnRight) {
                assertTrue(placed.menu.x >= placed.card.right + gap - 0.01f)
            } else {
                assertTrue(placed.menu.x + menu.width <= placed.card.left - gap + 0.01f)
            }
        }
        assertTrue(placeCinemaMenu(screen, Offset(100f, 270f), size, menu, edge, gap).menuOnRight)
        assertFalse(placeCinemaMenu(screen, Offset(880f, 270f), size, menu, edge, gap).menuOnRight)
    }
}
