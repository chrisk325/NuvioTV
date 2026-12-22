package com.nuvio.tv.ui.components

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size

/** Where an enlarged card and its menu rest on the screen. */
internal class CinemaMenuPlacement(val card: Rect, val menu: Offset, val menuOnRight: Boolean)

/** The size a held [card] grows to, in its own proportions. Only a lack of space makes it smaller. */
internal fun enlargedCardSize(card: Size, screen: Size, menuWidth: Float, edge: Float, gap: Float, smallHeight: Float): Size {
    val room = (screen.width - edge * 2 - gap - menuWidth).coerceAtLeast(1f)
    val growth = if (card.height < smallHeight) {
        // A button or a season tab: a nudge is enough to set it apart.
        SMALL_GROWTH
    } else {
        val widthLimit = screen.width * if (card.width > card.height) 0.44f else 0.32f
        minOf(widthLimit / card.width, screen.height * 0.64f / card.height, CARD_GROWTH).coerceAtLeast(1f)
    }
    val scale = minOf(growth, room / card.width, (screen.height - edge * 2) / card.height)
    return Size(card.width * scale, card.height * scale)
}

/**
 * Enlarges the card about its own centre, moved only as far as the screen edges and the menu
 * require. The menu opens to the right where it fits, else to the left.
 */
internal fun placeCinemaMenu(screen: Size, anchor: Offset, card: Size, menu: Size, edge: Float, gap: Float): CinemaMenuPlacement {
    fun clamp(value: Float, size: Float, total: Float) = value.coerceAtMost(total - edge - size).coerceAtLeast(edge)
    var left = clamp(anchor.x - card.width / 2f, card.width, screen.width)
    val top = clamp(anchor.y - card.height / 2f, card.height, screen.height)
    val roomRight = screen.width - edge - (left + card.width) - gap
    val roomLeft = left - gap - edge
    val onRight = roomRight >= menu.width || (roomLeft < menu.width && roomRight >= roomLeft)
    if (onRight && roomRight < menu.width) {
        left = (screen.width - edge - menu.width - gap - card.width).coerceAtLeast(edge)
    } else if (!onRight && roomLeft < menu.width) {
        left = edge + menu.width + gap
    }
    val menuLeft = clamp(if (onRight) left + card.width + gap else left - gap - menu.width, menu.width, screen.width)
    val menuTop = clamp(top + (card.height - menu.height) / 2f, menu.height, screen.height)
    return CinemaMenuPlacement(Rect(Offset(left, top), card), Offset(menuLeft, menuTop), onRight)
}

private const val CARD_GROWTH = 2.4f
private const val SMALL_GROWTH = 1.15f
