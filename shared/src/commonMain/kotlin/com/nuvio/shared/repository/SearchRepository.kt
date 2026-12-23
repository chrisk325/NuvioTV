package com.nuvio.shared.repository

import com.nuvio.shared.model.Addon
import com.nuvio.shared.model.CatalogRow
import com.nuvio.shared.search.SearchUpdate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class SearchRepository(private val catalogs: CatalogRepository) {

    /** The rows found so far each time an add-on answers, in the add-ons' own order. */
    fun searchFlow(addons: List<Addon>, query: String): Flow<SearchUpdate> = channelFlow {
        val targets = addons.filter { it.enabled }.flatMap { addon -> addon.searchCatalogs.map { addon to it } }
        val found = arrayOfNulls<CatalogRow>(targets.size)
        val lock = Mutex()
        targets.mapIndexed { index, (addon, catalog) ->
            launch {
                val row = try {
                    catalogs.loadRow(addon, catalog, extraArgs = mapOf("search" to query.trim()))
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                if (row == null || row.items.isEmpty()) return@launch
                lock.withLock {
                    found[index] = row
                    send(SearchUpdate(found.filterNotNull(), isDone = false))
                }
            }
        }.joinAll()
        send(SearchUpdate(found.filterNotNull(), isDone = true))
    }

    /** The page after [row] of the same search; null when its add-on is gone. */
    @Throws(Exception::class)
    suspend fun nextPage(addons: List<Addon>, row: CatalogRow): CatalogRow? {
        val addon = addons.firstOrNull { it.baseUrl == row.addonBaseUrl } ?: return null
        val catalog = addon.catalogs.firstOrNull { it.id == row.catalogId && it.apiType == row.apiType } ?: return null
        return catalogs.loadRow(addon, catalog, row.nextSkip, row.extraArgs)
    }

    /** Queries every enabled search catalog in parallel; empty and failed catalogs are dropped. */
    @Throws(Exception::class)
    suspend fun search(addons: List<Addon>, query: String): List<CatalogRow> {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) return emptyList()
        val slots = addons.filter { it.enabled }.flatMap { addon ->
            addon.searchCatalogs.map { addon to it }
        }
        return coroutineScope {
            slots.map { (addon, catalog) ->
                async {
                    try {
                        catalogs.loadRow(addon, catalog, extraArgs = mapOf("search" to trimmed))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        null
                    }
                }
            }.awaitAll()
        }.filterNotNull().filter { it.items.isNotEmpty() }
    }
}
