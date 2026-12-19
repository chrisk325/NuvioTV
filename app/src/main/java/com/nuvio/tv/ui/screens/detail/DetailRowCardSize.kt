package com.nuvio.tv.ui.screens.detail

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.nuvio.tv.domain.model.HomeLayout

/**
 * Card dimensions for the detail page's More Like This and Collection rows, matched to the
 * catalog row cards of the active home layout so posters look the same size everywhere.
 */
data class DetailRowCardSize(
    val portraitWidth: Dp,
    val portraitHeight: Dp,
    val landscapeWidth: Dp
) {
    val landscapeHeight: Dp get() = landscapeWidth * (9f / 16f)

    companion object {
        val Default = from(HomeLayout.MODERN, posterCardWidthDp = 126)

        fun from(layout: HomeLayout, posterCardWidthDp: Int): DetailRowCardSize {
            val w = posterCardWidthDp.dp
            val h = w * 1.5f
            return when (layout) {
                // ClassicHomeContent: catalog posters scaled 1.35x; landscape width = scaled height.
                HomeLayout.CLASSIC -> DetailRowCardSize(
                    portraitWidth = w * 1.35f,
                    portraitHeight = h * 1.35f,
                    landscapeWidth = h * 1.35f
                )
                // GridHomeContent: base poster size; landscape width = poster height.
                HomeLayout.GRID -> DetailRowCardSize(
                    portraitWidth = w,
                    portraitHeight = h,
                    landscapeWidth = h
                )
                // ModernHomeContent catalog card sizes.
                HomeLayout.MODERN, HomeLayout.CINEMA -> DetailRowCardSize(
                    portraitWidth = w * 0.84f * 1.08f,
                    portraitHeight = h * 0.84f * 1.08f,
                    landscapeWidth = w * 1.24f * 1.34f
                )
            }
        }
    }
}
