package com.nuvio.tv.ui.screens.home

import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.aiometadata.AioCatalogRefresh
import com.nuvio.tv.core.aiometadata.AioCatalogs
import com.nuvio.tv.core.aiometadata.AioMetadataAddon
import com.nuvio.tv.core.aiometadata.AioMetadataRepository
import com.nuvio.tv.core.cache.MetadataCache
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.CatalogDescriptor
import com.nuvio.tv.domain.model.skipStep
import com.nuvio.tv.domain.model.supportsExtra
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** How often the built-in AIOMetadata rows are checked against their refresh interval. */
private const val AIO_REFRESH_CHECK_MS = 10L * 60L * 1000L

/**
 * Hand refreshes of the built-in AIOMetadata catalogs ([AioCatalogRefresh]), and keeping their
 * rows as fresh as the addon's refresh interval while the app stays open.
 */
internal fun HomeViewModel.observeAioCatalogRefresh() {
    viewModelScope.launch {
        AioCatalogRefresh.requests.collect { request ->
            when (request) {
                AioCatalogRefresh.Request.All -> builtInHomeCatalogs().forEach { (addon, catalog) ->
                    refreshBuiltInRow(addon, catalog, forceRefresh = true, requestedByUser = true)
                }
                is AioCatalogRefresh.Request.One -> refreshBuiltInCatalog(request.type, request.catalogId)
            }
        }
    }
    viewModelScope.launch {
        while (true) {
            delay(AIO_REFRESH_CHECK_MS)
            val settings = AioMetadataRepository.snapshot()
            if (!settings.enabled) continue
            // With the content cache on, the cache answers until a page is older than the interval;
            // with it off, the rows are built again once the interval has passed.
            val now = SystemClock.elapsedRealtime()
            val due = now - lastAioAutoRefreshAtMs >= settings.catalogRefreshHours * 60L * 60L * 1000L
            if (!MetadataCache.isEnabled && !due) continue
            lastAioAutoRefreshAtMs = now
            builtInHomeCatalogs().forEach { (addon, catalog) ->
                refreshBuiltInRow(addon, catalog, forceRefresh = false, requestedByUser = false)
            }
        }
    }
}

private fun builtInAddon(addons: List<Addon>): Addon? =
    addons.firstOrNull { AioMetadataAddon.isBuiltInUrl(it.baseUrl) }

/** The built-in addon's catalogs that have a row on Home now. */
private fun HomeViewModel.builtInHomeCatalogs(): List<Pair<Addon, CatalogDescriptor>> {
    val addon = builtInAddon(addonsCache) ?: return emptyList()
    val loadedKeys = synchronized(catalogStateLock) { catalogsMap.keys.toSet() }
    return addon.catalogs
        .filter { !it.isSearchOnlyCatalog() && catalogKey(addon.id, it.apiType, it.id) in loadedKeys }
        .map { addon to it }
}

private fun HomeViewModel.refreshBuiltInRow(
    addon: Addon,
    catalog: CatalogDescriptor,
    forceRefresh: Boolean,
    requestedByUser: Boolean
) {
    val name = AioCatalogs.nameKey(catalog.id, catalog.apiType)
    if (requestedByUser && !AioCatalogRefresh.begin(name)) return
    lastHomeCatalogRefreshAtMs = SystemClock.elapsedRealtime()
    pendingCatalogLoads += 1
    loadCatalogPipeline(
        addon = addon,
        catalog = catalog,
        generation = catalogLoadGeneration,
        isRefresh = true,
        requestedByUser = requestedByUser,
        forceRefresh = forceRefresh,
        onDone = if (requestedByUser) ({ AioCatalogRefresh.end(name) }) else null
    )
}

/**
 * One built-in catalog: its Home row when it has one, otherwise its first page past every cache,
 * so the catalog screen and Discover get the new one too.
 */
private fun HomeViewModel.refreshBuiltInCatalog(type: String, catalogId: String) {
    val homeRow = builtInHomeCatalogs().firstOrNull { (_, catalog) -> catalog.apiType == type && catalog.id == catalogId }
    if (homeRow != null) {
        refreshBuiltInRow(homeRow.first, homeRow.second, forceRefresh = true, requestedByUser = true)
        return
    }
    val addon = builtInAddon(addonsCache) ?: AioMetadataRepository.addon.value ?: return
    val catalog = addon.catalogs.firstOrNull { it.apiType == type && it.id == catalogId } ?: return
    val name = AioCatalogs.nameKey(catalogId, type)
    if (!AioCatalogRefresh.begin(name)) return
    viewModelScope.launch {
        try {
            catalogRepository.refreshCatalog(
                addonBaseUrl = addon.baseUrl,
                addonId = addon.id,
                addonName = addon.displayName,
                catalogId = catalog.id,
                catalogName = catalog.name,
                type = catalog.apiType,
                skip = 0,
                skipStep = catalog.skipStep(),
                supportsSkip = catalog.supportsExtra("skip")
            ).collect { }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            Log.w(HomeViewModel.TAG, "AIOMetadata catalog refresh failed: $type/$catalogId", error)
        } finally {
            AioCatalogRefresh.end(name)
        }
    }
}
