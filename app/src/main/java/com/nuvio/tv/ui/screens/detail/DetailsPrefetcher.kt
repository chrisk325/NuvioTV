package com.nuvio.tv.ui.screens.detail

import android.util.Log
import com.nuvio.tv.core.aiometadata.AioMetadataIntegration
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.repository.MetaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Starts loading a title's details as its card is pressed (the select key goes down), before the
 * click lands and the details page opens. It asks for the meta the same way the page does, and
 * [MetaRepository] keeps the answer and shares a request still running, so the page picks up
 * what was fetched instead of asking again.
 *
 * It also remembers the card each title was opened from, so the page can show the card's artwork
 * and title while the details load (see [ListedPreviews]).
 */
@Singleton
class DetailsPrefetcher @Inject constructor(
    private val metaRepository: MetaRepository,
    private val tmdbService: TmdbService,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    fun prefetch(preview: MetaPreview) {
        ListedPreviews.remember(preview)
        val type = preview.apiType
        val id = preview.id
        if (type.isBlank() || id.isBlank()) return
        // Media server titles are always asked of the server when their page opens.
        if (ServerItemRef.isServerId(id)) return
        val key = "$type:$id"
        if (jobs[key]?.isActive == true) return
        if (metaRepository.getCachedMeta(type, id) != null) return

        val job = scope.launch {
            try {
                val lookupId = resolveLookupId(id, type)
                val aioBaseUrl = AioMetadataIntegration.builtInBaseUrl()
                    ?.takeIf { AioMetadataIntegration.isActive() }
                val aioId = listOf(lookupId, id).firstOrNull { AioMetadataIntegration.handlesMetaId(it) }
                val result = when {
                    aioBaseUrl != null && aioId != null ->
                        metaRepository.getMeta(addonBaseUrl = aioBaseUrl, type = type, id = aioId)
                    layoutPreferenceDataStore.preferExternalMetaAddonDetail.value ->
                        metaRepository.getMetaFromAllAddons(type = type, id = lookupId)
                    else -> preview.sourceAddonBaseUrl?.takeIf { it.isNotBlank() }
                        ?.let { baseUrl -> metaRepository.getMeta(addonBaseUrl = baseUrl, type = type, id = lookupId) }
                        ?: metaRepository.getMetaFromAllAddons(type = type, id = lookupId)
                }.first { it !is NetworkResult.Loading }
                Log.d(TAG, "Prefetched meta type=$type id=$id found=${result is NetworkResult.Success}")
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(TAG, "Prefetch failed type=$type id=$id", error)
            }
        }
        jobs[key] = job
        job.invokeOnCompletion { jobs.remove(key, job) }
    }

    /** As the details page does: a TMDB id is looked up by its IMDb id when TMDB knows it. */
    private suspend fun resolveLookupId(id: String, type: String): String {
        val raw = id.trim()
        if (!raw.startsWith("tmdb:", ignoreCase = true)) return raw
        val tmdbNumericId = raw.substringAfter(':', missingDelimiterValue = "")
            .substringBefore(':')
            .toIntOrNull()
            ?: return raw
        return withTimeoutOrNull(5_000L) { tmdbService.tmdbToImdb(tmdbNumericId, type) }
            ?.takeIf { it.isNotBlank() }
            ?: raw
    }

    private companion object {
        const val TAG = "DetailsPrefetcher"
    }
}

/** Where cards reach the app's [DetailsPrefetcher]; set once the application starts. */
object DetailsPrefetch {
    @Volatile
    private var prefetcher: DetailsPrefetcher? = null

    fun install(prefetcher: DetailsPrefetcher) {
        this.prefetcher = prefetcher
    }

    fun prefetch(preview: MetaPreview) {
        val installed = prefetcher
        if (installed != null) installed.prefetch(preview) else ListedPreviews.remember(preview)
    }
}

/** The cards titles were last opened from, newest last, so a page can show its card while it loads. */
object ListedPreviews {
    private const val MAX = 200
    private val previews = LinkedHashMap<String, MetaPreview>()

    fun remember(preview: MetaPreview) {
        if (preview.id.isBlank()) return
        val key = key(preview.apiType, preview.id)
        synchronized(previews) {
            previews.remove(key)
            previews[key] = preview
            while (previews.size > MAX) previews.remove(previews.keys.first())
        }
    }

    fun find(type: String, id: String): MetaPreview? = synchronized(previews) { previews[key(type, id)] }

    private fun key(type: String, id: String) = "${type.trim().lowercase()}:${id.trim()}"
}
