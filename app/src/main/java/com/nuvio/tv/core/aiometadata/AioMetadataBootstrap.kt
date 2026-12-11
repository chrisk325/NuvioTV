package com.nuvio.tv.core.aiometadata

import android.content.Context
import com.nuvio.tv.core.poster.AddonArtworkResolver
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.repository.MetaRepository
import dagger.Lazy
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts the built-in AIOMetadata engine: its HTTP client and per-profile settings store, the
 * reload when the active profile changes, and clearing the app's meta and artwork caches when
 * its settings change so every screen picks the new choices up.
 */
@Singleton
class AioMetadataBootstrap @Inject constructor(
    @ApplicationContext private val context: Context,
    private val okHttpClient: OkHttpClient,
    private val profileManager: ProfileManager,
    private val metaRepository: Lazy<MetaRepository>,
    private val addonArtworkResolver: Lazy<AddonArtworkResolver>,
    private val simklApiClient: com.nuvio.tv.data.simkl.SimklApiClient,
    private val simklAuthStorage: com.nuvio.tv.data.simkl.SimklAuthStorage,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var started = false

    @Synchronized
    fun start() {
        if (started) return
        started = true
        AioNet.initialize(okHttpClient)
        AioSimkl.initialize(simklApiClient, simklAuthStorage)
        AioMetadataStorage.initialize(context) { profileManager.activeProfileId.value }
        // Anything read before the store was ready saw defaults: load the active profile's now.
        AioMetadataRepository.onProfileChanged()

        scope.launch {
            profileManager.activeProfileId
                .drop(1)
                .collect { AioMetadataRepository.onProfileChanged() }
        }
        scope.launch {
            AioMetadataRepository.settings
                .drop(1)
                .collect {
                    metaRepository.get().clearCache()
                    addonArtworkResolver.get().clear()
                }
        }
    }
}
