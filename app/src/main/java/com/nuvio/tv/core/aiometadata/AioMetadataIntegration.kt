package com.nuvio.tv.core.aiometadata

import androidx.compose.runtime.collectAsState
import com.nuvio.tv.core.poster.AddonArtwork
import com.nuvio.tv.domain.model.Addon
import com.nuvio.tv.domain.model.PosterShape
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull

/**
 * How the rest of the app defers to the built-in AIOMetadata engine. While it is on with
 * "use everywhere", every metadata lookup asks it first, its results are taken as they are, and
 * its artwork replaces the posters other catalogs carry.
 */
object AioMetadataIntegration {
    /** Whether AIOMetadata is the app-wide metadata and artwork source right now. */
    fun isActive(): Boolean {
        val settings = AioMetadataRepository.snapshot()
        return settings.enabled && settings.useEverywhere
    }

    /** [isActive], following changes to the settings. */
    val activeFlow: Flow<Boolean>
        get() = AioMetadataRepository.settings
            .map { it.enabled && it.useEverywhere }
            .distinctUntilChanged()

    /** Whether the built-in addon is placed before the installed ones. */
    fun isPrimary(settings: AioMetadataSettings = AioMetadataRepository.settings.value): Boolean =
        settings.useEverywhere || settings.placement == AioPlacement.PRIMARY

    fun isBuiltIn(addon: Addon?): Boolean = addon != null && AioMetadataAddon.isBuiltInUrl(addon.baseUrl)

    fun isBuiltInUrl(url: String?): Boolean = url != null && AioMetadataAddon.isBuiltInUrl(url)

    /** The built-in addon's current base URL, or null while it is off. */
    fun builtInBaseUrl(): String? = AioMetadataRepository.addon.value?.baseUrl

    /** Whether the engine can answer a meta request for [id] (by its id prefix). */
    fun handlesMetaId(id: String): Boolean {
        val settings = AioMetadataRepository.snapshot()
        if (!settings.enabled) return false
        return AioMetadataAddon.metaIdPrefixes(settings).any { prefix -> id.startsWith(prefix, ignoreCase = true) }
    }

    /**
     * Whether posters from a catalog served by [sourceAddonBaseUrl] should take AIOMetadata's
     * artwork: everything but its own catalogs, which carry its art already.
     */
    fun takesAioArtwork(sourceAddonBaseUrl: String?): Boolean = !isBuiltInUrl(sourceAddonBaseUrl)

    private val artworkCache = LinkedHashMap<String, AddonArtwork>()

    fun clearCaches() {
        synchronized(artworkCache) { artworkCache.clear() }
    }

    /**
     * The artwork AIOMetadata picks for a title, without building its episode list. Returns null
     * when the engine has nothing for it.
     */
    suspend fun artwork(type: String, id: String): AddonArtwork? {
        val settings = AioMetadataRepository.snapshot()
        if (!settings.enabled) return null
        if (!handlesMetaId(id)) return null
        val engineType = when (type.trim().lowercase()) {
            "tv", "show", "shows", "series" -> "series"
            else -> type.trim().lowercase()
        }
        val key = "${AioMetadataAddon.manifestUrl(settings)}|$engineType|$id"
        synchronized(artworkCache) { artworkCache[key] }?.let { return it }
        val meta = try {
            AioMetaEngine.meta(settings, engineType, id, includeVideos = false)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn("AIOMetadata", "artwork $engineType/$id failed: ${InAppLogger.throwableSummary(error)}")
            null
        } ?: return null
        val artwork = meta.toArtwork()
        if (artwork.hasArtwork) {
            synchronized(artworkCache) {
                artworkCache[key] = artwork
                while (artworkCache.size > ARTWORK_CACHE_SIZE) artworkCache.remove(artworkCache.keys.first())
            }
        }
        return artwork.takeIf { it.hasArtwork || it.background != null || it.logo != null }
    }

    private fun JsonObject.toArtwork(): AddonArtwork {
        fun field(name: String): String? =
            (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf(String::isNotBlank)
        return AddonArtwork(
            poster = field("poster"),
            posterShape = PosterShape.fromString(field("posterShape")),
            landscapePoster = field("landscapePoster"),
            background = field("background"),
            logo = field("logo"),
        )
    }

    private const val ARTWORK_CACHE_SIZE = 600
}

/** The id metadata addons look a title up by: IMDb first, then TMDB, then TVDB. */
fun metadataLookupId(imdb: String?, tmdb: String?, tvdb: String?): String? =
    imdb?.trim()?.takeIf { it.startsWith("tt") }
        ?: tmdb?.trim()?.takeIf { it.isNotBlank() }?.let { "tmdb:$it" }
        ?: tvdb?.trim()?.takeIf { it.isNotBlank() }?.let { "tvdb:$it" }

/** [metadataLookupId] for a media server title's external ids. */
fun com.nuvio.tv.core.tracking.TrackingExternalIds.metadataLookupId(): String? =
    metadataLookupId(imdb, tmdb?.toString(), tvdb)

/** Whether AIOMetadata is on and used everywhere, following changes to its settings. */
@androidx.compose.runtime.Composable
fun rememberAioMetadataEverywhere(): Boolean {
    val flow = androidx.compose.runtime.remember {
        AioMetadataRepository.ensureLoaded()
        AioMetadataRepository.settings
    }
    val settings = flow.collectAsState().value
    return settings.enabled && settings.useEverywhere
}
