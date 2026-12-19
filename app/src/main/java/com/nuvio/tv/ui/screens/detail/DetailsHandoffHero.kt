package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import coil3.request.ImageRequest
import coil3.request.crossfade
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

/**
 * A hero for a title opened from a card rather than the modern home hero: the card's backdrop,
 * logo, meta line, ratings and description, so the details page opens on the title's artwork and
 * text instead of a blank page while its details load.
 *
 * Its request size is 0, so [handoffBackdropRequest] never claims its backdrop: the page asks for
 * the backdrop at its own size (which [DetailsPrefetcher] already started loading on key down).
 */
internal fun listedPreviewHandoff(
    context: android.content.Context,
    preview: com.nuvio.tv.domain.model.MetaPreview
): ModernHeroHandoffEntry? {
    if (preview.name.isBlank()) return null
    val apiType = preview.apiType
    val heroPreview = com.nuvio.tv.ui.screens.home.HeroPreview(
        title = preview.name,
        logo = preview.logo?.takeIf { it.isNotBlank() },
        description = preview.description?.takeIf { it.isNotBlank() },
        contentTypeText = when (apiType.lowercase()) {
            "movie" -> context.getString(com.nuvio.tv.R.string.type_movie)
            "series" -> context.getString(com.nuvio.tv.R.string.type_series)
            else -> apiType.replaceFirstChar { it.uppercase() }
        },
        isSeries = com.nuvio.tv.ui.screens.home.isSeriesType(apiType),
        yearText = com.nuvio.tv.ui.screens.home.extractYearText(
            preview.type, preview.releaseInfo, preview.released
        ),
        runtimeText = com.nuvio.tv.ui.util.formatHeroRuntime(preview.runtime),
        imdbText = preview.imdbRating?.let { String.format(java.util.Locale.getDefault(), "%.1f", it) },
        ageRatingText = preview.ageRating,
        statusText = preview.status,
        countryText = preview.country,
        languageText = preview.language?.uppercase(),
        genres = com.nuvio.tv.ui.util.StableList(preview.genres.take(3)),
        poster = preview.poster,
        backdrop = preview.backdropUrl,
        imageUrl = preview.poster ?: preview.backdropUrl,
        mdbListRatings = preview.mdbListRatings,
        mdbListRatingOrder = preview.mdbListRatingOrder
    )
    return ModernHeroHandoffEntry(
        itemType = apiType,
        itemId = preview.id,
        preview = heroPreview,
        // Real backdrop art only: a portrait poster stretched over the page is left to the
        // loading page's own fallback, so it never sits under the loaded backdrop.
        backdropUrl = (preview.background ?: preview.landscapePoster)?.takeIf { it.isNotBlank() },
        requestWidthPx = 0,
        requestHeightPx = 0,
        portraitMode = false,
        showImdbRatings = true,
        mdbListShowOnHero = preview.mdbListRatings?.isEmpty() == false,
        mdbListRatingOrder = preview.mdbListRatingOrder
    )
}

/**
 * The request the details page makes for its full-screen backdrop while it loads. Shared with
 * [DetailsPrefetcher] so a backdrop preloaded on key down is a memory-cache hit on the page.
 */
internal fun detailsBackdropRequest(
    context: android.content.Context,
    url: String,
    widthPx: Int,
    heightPx: Int
): ImageRequest = ImageRequest.Builder(context)
    .data(url)
    .crossfade(false)
    .size(width = widthPx, height = heightPx)
    .build()
