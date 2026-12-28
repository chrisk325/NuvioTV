package com.nuvio.tv.ui.screens.detail

import android.os.SystemClock
import android.util.Log
import com.nuvio.tv.core.aiometadata.AioMetadataIntegration
import com.nuvio.tv.core.network.NetworkResult
import com.nuvio.tv.core.tmdb.TmdbService
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.local.TrailerSettingsDataStore
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.data.thememusic.ThemeMusicService
import com.nuvio.tv.data.thememusic.themeMusicYear
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.repository.MetaRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    @dagger.hilt.android.qualifiers.ApplicationContext private val context: android.content.Context,
    private val metaRepository: MetaRepository,
    private val tmdbService: TmdbService,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore,
    private val trailerSettingsDataStore: TrailerSettingsDataStore,
    private val themeMusicService: ThemeMusicService
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val jobs = ConcurrentHashMap<String, Job>()

    fun prefetch(preview: MetaPreview) {
        ListedPreviews.remember(preview)
        preloadBackdrop(preview)
        prefetchTheme(preview, load = true)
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

    /**
     * Looks up the theme music of a title that may be opened next; its page shares the lookup and
     * its answer. With [load] a theme that is known already starts loading as well.
     */
    fun prefetchTheme(preview: MetaPreview, load: Boolean) {
        val type = preview.apiType
        val id = preview.id
        if (type.isBlank() || id.isBlank() || ServerItemRef.isServerId(id)) return
        val asked = SystemClock.uptimeMillis()
        scope.launch {
            try {
                if (!trailerSettingsDataStore.settings.first().themeMusic) return@launch
                val tmdbId = tmdbService.ensureTmdbId(id, type, fallbackImdbId = preview.imdbId)?.toIntOrNull()
                    ?: return@launch
                val theme = themeMusicService.find(tmdbId, type, preview.name, themeMusicYear(preview.releaseInfo))
                // Later than this the page is opening, and making a player would cost it frames.
                if (theme != null && load && SystemClock.uptimeMillis() - asked < THEME_LOAD_WITHIN_MS) {
                    withContext(Dispatchers.Main) { ThemeMusicWarm.warm(context, theme) }
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                Log.w(TAG, "Theme prefetch failed type=$type id=$id", error)
            }
        }
    }

    /**
     * Starts decoding the card's backdrop at the size the details page draws it, into the
     * background loader's memory cache, so the page opens on it rather than on a plain colour.
     */
    private fun preloadBackdrop(preview: MetaPreview) {
        val url = preview.backdropUrl?.takeIf { it.isNotBlank() } ?: return
        if (lastPreloadedBackdrop == url) return
        lastPreloadedBackdrop = url
        runCatching {
            val configuration = context.resources.configuration
            val density = context.resources.displayMetrics.density
            // Matches the page: screenWidthDp.dp.roundToPx().
            val widthPx = kotlin.math.round(configuration.screenWidthDp * density).toInt()
            val heightPx = kotlin.math.round(configuration.screenHeightDp * density).toInt()
            if (widthPx <= 0 || heightPx <= 0) return
            val loader = com.nuvio.tv.core.cache.ImageCache.loaderFor(
                com.nuvio.tv.core.cache.CacheType.Backgrounds, context
            )
            loader.enqueue(detailsBackdropRequest(context, url, widthPx, heightPx))
            // And the blurred picture around it, as the page asks for it.
            coil3.SingletonImageLoader.get(context).enqueue(softBackdropRequest(context, url))
        }.onFailure { Log.w(TAG, "Backdrop preload failed", it) }
    }

    @Volatile
    private var lastPreloadedBackdrop: String? = null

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
        const val THEME_LOAD_WITHIN_MS = 120L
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

    /** Looks up the theme music of a title that has been focused for a while. */
    fun prefetchTheme(preview: MetaPreview) {
        prefetcher?.prefetchTheme(preview, load = false)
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
