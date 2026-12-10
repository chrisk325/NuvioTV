package com.nuvio.tv.domain.repository

import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.domain.model.Addon
import kotlinx.coroutines.flow.Flow

interface AddonRepository {
    /**
     * The addons the app uses: the installed ones, plus the built-in AIOMetadata addon while it
     * is switched on (first when it is primary, otherwise last).
     */
    fun getInstalledAddons(): Flow<List<Addon>>

    /**
     * Only the addons the user installed, in their stored order, without built-in ones: for
     * screens and services that edit, count, export or sync that list.
     */
    fun getStoredAddons(): Flow<List<Addon>> = getInstalledAddons()
    suspend fun fetchAddon(baseUrl: String): NetworkResult<Addon>
    suspend fun addAddon(url: String)
    suspend fun removeAddon(url: String)
    suspend fun setAddonOrder(urls: List<String>)
    suspend fun setAddonEnabled(url: String, enabled: Boolean)
}
