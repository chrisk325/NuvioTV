package com.nuvio.tv.ui.screens.search

import com.nuvio.tv.domain.model.catalogRowLegacyKey
import com.nuvio.tv.domain.model.legacyKey
import com.nuvio.tv.ui.screens.detail.CinemaFeed
import com.nuvio.tv.ui.screens.detail.CinemaFeeds
import kotlinx.coroutines.flow.map

/** The rows a search found, as they load. */
internal fun SearchViewModel.cinemaFeeds() = CinemaFeeds { catalogId, addonId, apiType ->
    val key = catalogRowLegacyKey(addonId, apiType, catalogId)
    CinemaFeed(
        titles = uiState.map { state -> state.catalogRows.firstOrNull { it.legacyKey() == key }?.items.orEmpty() },
        more = { onEvent(SearchEvent.LoadMoreCatalog(catalogId, addonId, apiType)) }
    )
}
