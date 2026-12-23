package com.nuvio.tv.ui.screens.home

import com.nuvio.tv.domain.model.catalogRowLegacyKey
import com.nuvio.tv.domain.model.legacyKey
import com.nuvio.tv.ui.screens.detail.CinemaFeed
import com.nuvio.tv.ui.screens.detail.CinemaFeeds
import kotlinx.coroutines.flow.map

/** Home's catalogs in full: its rows show only the first titles of a long one. */
internal fun HomeViewModel.cinemaFeeds() = CinemaFeeds { catalogId, addonId, apiType ->
    val key = catalogRowLegacyKey(addonId, apiType, catalogId)
    CinemaFeed(
        titles = fullCatalogRows.map { rows -> rows.firstOrNull { it.legacyKey() == key }?.items.orEmpty() },
        more = { onEvent(HomeEvent.OnLoadMoreCatalog(catalogId, addonId, apiType)) }
    )
}
