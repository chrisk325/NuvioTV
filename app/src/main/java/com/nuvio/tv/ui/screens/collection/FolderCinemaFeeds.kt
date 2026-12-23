package com.nuvio.tv.ui.screens.collection

import com.nuvio.tv.ui.screens.detail.CinemaFeed
import com.nuvio.tv.ui.screens.detail.CinemaFeeds
import kotlinx.coroutines.flow.map

/** The catalogs of a folder, as they load. */
internal fun FolderDetailViewModel.cinemaFeeds() = CinemaFeeds { catalogId, addonId, apiType ->
    CinemaFeed(
        titles = uiState.map { state ->
            state.tabs.firstNotNullOfOrNull { tab ->
                tab.catalogRow?.takeIf { it.catalogId == catalogId && it.addonId == addonId && it.apiType == apiType }
            }?.items.orEmpty()
        },
        more = { loadMoreForCatalog(catalogId, addonId, apiType) }
    )
}
