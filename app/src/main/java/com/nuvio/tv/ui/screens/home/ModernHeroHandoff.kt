package com.nuvio.tv.ui.screens.home

import androidx.compose.runtime.Immutable

/**
 * What the modern home hero was showing for a title as it was opened: its preview (logo, meta,
 * ratings and description) and its backdrop, with the size the backdrop was decoded at.
 *
 * The details page draws this while its details load, so it opens on the hero already on screen
 * instead of a skeleton. Requesting the backdrop at the home's size reads the bitmap Coil already
 * holds in memory, so it is on screen in the first frame rather than decoded again.
 */
@Immutable
data class ModernHeroHandoffEntry(
    val itemType: String,
    val itemId: String,
    val preview: HeroPreview,
    val backdropUrl: String?,
    val requestWidthPx: Int,
    val requestHeightPx: Int,
    val portraitMode: Boolean,
    val showImdbRatings: Boolean,
    val mdbListShowOnHero: Boolean,
    val mdbListRatingOrder: List<String>,
    /** False for Continue Watching, whose hero describes the episode and not the title. */
    val describesTitle: Boolean = true,
    /** [backdropUrl] when it is the title's own artwork, which the details page then keeps. */
    val titleArtwork: String? = null
)

object ModernHeroHandoff {
    @Volatile
    private var entry: ModernHeroHandoffEntry? = null

    fun arm(value: ModernHeroHandoffEntry) {
        entry = value
    }

    fun clear() {
        entry = null
    }

    /** The hero handed off for this title, or null when it was opened from somewhere else. */
    fun find(itemType: String, itemId: String): ModernHeroHandoffEntry? {
        val current = entry ?: return null
        if (itemId.isBlank()) return null
        if (current.itemId.trim() != itemId.trim()) return null
        if (!current.itemType.trim().equals(itemType.trim(), ignoreCase = true)) return null
        return current
    }
}
