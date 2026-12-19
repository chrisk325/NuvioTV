package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import coil3.request.ImageRequest
import com.nuvio.tv.ui.screens.home.HeroTitleBlock
import com.nuvio.tv.ui.screens.home.ModernHeroHandoffEntry
import com.nuvio.tv.ui.screens.home.modernHeroBackdropRequest

/**
 * The modern home hero's title block (logo, meta, ratings and description) for a title opened
 * from it, drawn in the details hero while the details load.
 */
@Composable
internal fun DetailsHandoffHeroTitle(entry: ModernHeroHandoffEntry) {
    HeroTitleBlock(
        previewProvider = { entry.preview },
        portraitMode = entry.portraitMode,
        showImdbRatings = entry.showImdbRatings,
        mdbListShowOnHero = entry.mdbListShowOnHero,
        mdbListRatingOrder = entry.mdbListRatingOrder,
        modifier = Modifier.fillMaxWidth(0.6f)
    )
}

/**
 * The home hero's backdrop request for [url] when the title was opened from the hero with that
 * backdrop: the same request the home made, so the bitmap comes from the memory cache at once.
 */
internal fun handoffBackdropRequest(
    context: android.content.Context,
    entry: ModernHeroHandoffEntry?,
    url: String?
): ImageRequest? {
    if (entry == null || url.isNullOrBlank()) return null
    if (entry.backdropUrl != url) return null
    if (entry.requestWidthPx <= 0 || entry.requestHeightPx <= 0) return null
    return modernHeroBackdropRequest(context, url, entry.requestWidthPx, entry.requestHeightPx)
}
