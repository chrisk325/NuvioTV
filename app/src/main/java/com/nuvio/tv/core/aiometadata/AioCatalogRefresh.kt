package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Hand refreshes of the built-in AIOMetadata catalogs. Settings and the catalog screens ask here;
 * Home, which owns the rows, carries them out and reports which catalogs are being fetched.
 * Catalogs are named by [AioCatalogs.nameKey] (`id:type`).
 */
object AioCatalogRefresh {
    sealed interface Request {
        /** One catalog: its Home row when it has one, otherwise its cached first page. */
        data class One(val type: String, val catalogId: String) : Request

        /** Every built-in catalog on Home. */
        data object All : Request
    }

    private val _requests = MutableSharedFlow<Request>(extraBufferCapacity = 16)
    val requests: SharedFlow<Request> = _requests.asSharedFlow()

    private val _refreshing = MutableStateFlow<Set<String>>(emptySet())

    /** Catalogs ([AioCatalogs.nameKey]) being refreshed by hand right now. */
    val refreshing: StateFlow<Set<String>> = _refreshing.asStateFlow()

    fun refresh(type: String, catalogId: String) {
        _requests.tryEmit(Request.One(type, catalogId))
    }

    fun refreshAll() {
        // Drop the provider responses once, then let every catalog be built through fresh ones.
        AioMetadataEngine.clearCaches()
        _requests.tryEmit(Request.All)
    }

    /** Marks [key] as being refreshed; false when it already is. */
    fun begin(key: String): Boolean {
        while (true) {
            val keys = _refreshing.value
            if (key in keys) return false
            if (_refreshing.compareAndSet(keys, keys + key)) return true
        }
    }

    fun end(key: String) {
        _refreshing.update { it - key }
    }
}
