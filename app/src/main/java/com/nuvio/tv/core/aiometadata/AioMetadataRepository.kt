package com.nuvio.tv.core.aiometadata

import com.nuvio.tv.domain.model.Addon
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.json.Json

/** Holds the built-in AIOMetadata settings and the virtual addon they describe. */
object AioMetadataRepository {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private val _settings = MutableStateFlow(AioMetadataSettings())
    val settings: StateFlow<AioMetadataSettings> = _settings.asStateFlow()

    private val _addon = MutableStateFlow<Addon?>(null)

    /** The built-in addon while it is switched on, as the addon list shows it to the rest of the app. */
    val addon: StateFlow<Addon?> = _addon.asStateFlow()

    private var hasLoaded = false

    @Synchronized
    fun ensureLoaded() {
        if (hasLoaded) return
        loadFromDisk()
    }

    @Synchronized
    fun onProfileChanged() {
        hasLoaded = false
        loadFromDisk()
        AioMetadataEngine.clearCaches()
        AioMetadataIntegration.clearCaches()
    }

    fun snapshot(): AioMetadataSettings {
        ensureLoaded()
        return _settings.value
    }

    @Synchronized
    fun update(transform: (AioMetadataSettings) -> AioMetadataSettings) {
        ensureLoaded()
        val current = _settings.value
        val next = transform(current).normalized()
        if (next == current) return
        publish(next)
        AioMetadataStorage.save(json.encodeToString(AioMetadataSettings.serializer(), next))
        AioMetadataEngine.clearCaches()
        AioMetadataIntegration.clearCaches()
        // Meta and artwork caches elsewhere in the app follow [settings] and clear themselves.
        InAppLogger.info("AIOMetadata", "settings updated enabled=${next.enabled} placement=${next.placement}")
    }

    fun setEnabled(value: Boolean) = update { it.copy(enabled = value) }

    /** Shows a catalog on Home as well as in Discover, or only in Discover. */
    fun setCatalogOnHome(key: String, onHome: Boolean) = update { settings ->
        settings.copy(
            enabledCatalogs = if (onHome) settings.enabledCatalogs + key else settings.enabledCatalogs - key,
        )
    }

    fun setStreamingPlace(serviceId: String, place: AioCatalogPlace) = update { settings ->
        settings.copy(
            streamingServices = when {
                place == AioCatalogPlace.OFF -> settings.streamingServices - serviceId
                serviceId in settings.streamingServices -> settings.streamingServices
                else -> settings.streamingServices + serviceId
            },
            discoverOnlyStreaming = if (place == AioCatalogPlace.DISCOVER) {
                settings.discoverOnlyStreaming + serviceId
            } else {
                settings.discoverOnlyStreaming - serviceId
            },
        )
    }

    fun setListPlace(listId: String, place: AioCatalogPlace) = update { settings ->
        settings.copy(
            customLists = settings.customLists.map { list ->
                if (list.id == listId) {
                    list.copy(enabled = place != AioCatalogPlace.OFF, showInHome = place != AioCatalogPlace.DISCOVER)
                } else {
                    list
                }
            },
        )
    }

    private fun loadFromDisk() {
        if (!AioMetadataStorage.isReady) {
            publish(AioMetadataSettings())
            return
        }
        hasLoaded = true
        val stored = AioMetadataStorage.load()
        val settings = stored?.let {
            runCatching { json.decodeFromString(AioMetadataSettings.serializer(), it) }
                .onFailure { error ->
                    InAppLogger.warn("AIOMetadata", "stored settings unreadable: ${error.message.orEmpty()}")
                }
                .getOrNull()
        } ?: AioMetadataSettings()
        publish(settings.normalized())
    }

    private fun publish(settings: AioMetadataSettings) {
        _settings.value = settings
        _addon.value = if (settings.enabled) buildAddon(settings) else null
        if (settings.enabled) {
            // Genre, language, studio and season lists come from the providers; the manifest is
            // rebuilt once they are in.
            AioOptions.prefetch(settings) {
                val current = _settings.value
                if (current.enabled) _addon.value = buildAddon(current)
            }
        }
    }
}

private fun buildAddon(settings: AioMetadataSettings): Addon? =
    runCatching { AioMetadataAddon.managedAddon(settings) }
        .onFailure { error ->
            InAppLogger.warn("AIOMetadata", "manifest build failed: ${InAppLogger.throwableSummary(error)}")
        }
        .getOrNull()

internal fun AioMetadataSettings.normalized(): AioMetadataSettings = copy(
    language = language.trim().replace('_', '-').ifBlank { "en-US" },
    catalogNames = catalogNames
        .mapValues { it.value.trim().take(AioCatalogs.MAX_NAME_LENGTH) }
        .filter { (key, name) -> key.isNotBlank() && name.isNotEmpty() },
    tmdbApiKey = tmdbApiKey.trim(),
    tvdbApiKey = tvdbApiKey.trim(),
    fanartApiKey = fanartApiKey.trim(),
    rpdbApiKey = rpdbApiKey.trim(),
    topPosterApiKey = topPosterApiKey.trim(),
    mdblistApiKey = mdblistApiKey.trim(),
    geminiApiKey = geminiApiKey.trim(),
    lumiereApiBase = lumiereApiBase.trim().trimEnd('/'),
    catalogRefreshHours = catalogRefreshHours.takeIf { it in AioCatalogs.refreshHourOptions } ?: AioCatalogs.DEFAULT_REFRESH_HOURS,
    contentRatingCountry = contentRatingCountry.trim().uppercase(),
    castCount = castCount.coerceIn(0, 50),
    customPosterUrlPattern = customPosterUrlPattern.trim(),
    customBackgroundUrlPattern = customBackgroundUrlPattern.trim(),
    customLandscapeUrlPattern = customLandscapeUrlPattern.trim(),
    customLogoUrlPattern = customLogoUrlPattern.trim(),
    customThumbnailUrlPattern = customThumbnailUrlPattern.trim(),
    aiModel = aiModel.trim().ifBlank { "gemini-2.5-flash" },
    streamingServices = streamingServices.filter { AioStreamingServices.byId(it) != null }.distinct(),
    trailerAddonUrl = trailerAddonUrl.trim(),
    tvdbEpisodeOrders = tvdbEpisodeOrders.filterKeys { key -> key.isNotEmpty() && key.all(Char::isDigit) },
    tvdbShowSeasonNumbering = tvdbShowSeasonNumbering.filterKeys { key -> key.isNotEmpty() && key.all(Char::isDigit) },
    tvdbShowNames = tvdbShowNames.filterKeys { it in tvdbEpisodeOrders || it in tvdbShowSeasonNumbering },
)
