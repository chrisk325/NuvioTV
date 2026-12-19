package com.nuvio.tv.ui.screens.home.cinema

import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL

/** Keep the first ten numbered, then use stable ranges as more pages arrive. */
internal fun collectionShelves(row: CatalogRow): List<CatalogRow> = buildList {
    if (row.items.isEmpty()) return@buildList
    // Only the final shelf owns the next-page loading indicator.
    add(row.copy(items = row.items.take(10), isLoading = row.isLoading && row.items.size <= 10))
    row.items.drop(10).chunked(20).forEachIndexed { index, group ->
        val first = 11 + index * 20
        val last = first + group.lastIndex
        add(row.copy(
            catalogName = "${row.catalogName} · $first–$last",
            items = group,
            isLoading = row.isLoading && last == row.items.size
        ))
    }
}

/** Bound retries and keep alternate artwork even if all poster hosts are unavailable. */
internal fun collectionPictures(items: List<MetaPreview>, wide: Boolean = false): List<String> {
    fun urls(select: (MetaPreview) -> String?) = items.asSequence().mapNotNull(select)
        .map { it.trim() }.filter { it.isNotEmpty() && it != PLACEHOLDER_IMAGE_URL && it != "null" }
        .distinct().take(3)
    val posters = urls { it.poster } + urls { it.rawPosterUrl }
    val backgrounds = urls { it.background } + urls { it.landscapePoster }
    return (if (wide) backgrounds + posters else posters + backgrounds).distinct().toList()
}

