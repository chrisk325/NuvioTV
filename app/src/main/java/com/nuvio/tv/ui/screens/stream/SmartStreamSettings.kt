package com.nuvio.tv.ui.screens.stream

import android.content.Context
import android.content.SharedPreferences
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.ui.screens.player.resolvePreferredAudioLanguages
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The sharpest picture Best match aims for. [AUTO] goes by what this TV can show. */
internal enum class SmartResolutionLimit { AUTO, P1080, P4K }

/**
 * The Smart Streams preferences, as on mobile. [sort] and [filters] are what the Choose a Source page
 * starts from; with [rememberChoices] on, what is picked there becomes the start for the next title.
 * Smart auto-play goes by [filters] and [resolutionLimit] too.
 */
internal data class SmartStreamSettings(
    val smartSorting: Boolean = true,
    val sort: CinemaSourceSort = CinemaSourceSort.ADDON_ORDER,
    val rememberChoices: Boolean = true,
    val resolutionLimit: SmartResolutionLimit = SmartResolutionLimit.AUTO,
    val filters: SmartStreamFilters = SmartStreamFilters()
)

/** Keeps [SmartStreamSettings] on this device: they are about what this TV plays best. */
internal class SmartStreamSettingsStore private constructor(private val preferences: SharedPreferences) {
    private val _state = MutableStateFlow(read())
    val state: StateFlow<SmartStreamSettings> = _state.asStateFlow()

    @Synchronized
    fun update(transform: (SmartStreamSettings) -> SmartStreamSettings) {
        val next = transform(_state.value)
        if (next == _state.value) return
        _state.value = next
        preferences.edit()
            .putBoolean(KEY_SMART_SORTING, next.smartSorting)
            .putString(KEY_SORT, next.sort.name)
            .putBoolean(KEY_REMEMBER, next.rememberChoices)
            .putString(KEY_LIMIT, next.resolutionLimit.name)
            .putString(KEY_FILTERS, SmartStreamFilters.encode(next.filters))
            .apply()
    }

    private fun read(): SmartStreamSettings {
        val defaults = SmartStreamSettings()
        return runCatching {
            SmartStreamSettings(
                smartSorting = preferences.getBoolean(KEY_SMART_SORTING, defaults.smartSorting),
                sort = enumOr(preferences.getString(KEY_SORT, null), defaults.sort),
                rememberChoices = preferences.getBoolean(KEY_REMEMBER, defaults.rememberChoices),
                resolutionLimit = enumOr(preferences.getString(KEY_LIMIT, null), defaults.resolutionLimit),
                filters = SmartStreamFilters.decode(preferences.getString(KEY_FILTERS, null))
            )
        }.getOrDefault(defaults)
    }

    private inline fun <reified T : Enum<T>> enumOr(value: String?, fallback: T): T =
        enumValues<T>().firstOrNull { it.name == value } ?: fallback

    companion object {
        // The file the source page's filters were kept in before there were settings for them.
        private const val PREFS = "cinema_smart_streams"
        private const val KEY_FILTERS = "filters"
        private const val KEY_SMART_SORTING = "smart_sorting"
        private const val KEY_SORT = "sort"
        private const val KEY_REMEMBER = "remember_choices"
        private const val KEY_LIMIT = "resolution_limit"

        @Volatile
        private var instance: SmartStreamSettingsStore? = null

        fun get(context: Context): SmartStreamSettingsStore = instance ?: synchronized(this) {
            instance ?: SmartStreamSettingsStore(
                context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            ).also { instance = it }
        }
    }
}

/** This TV, with the audio languages chosen in the player's settings in place of the system's. */
internal fun SmartDeviceProfile.withAudioLanguages(
    playerSettings: PlayerSettings,
    contentLanguage: String?
): SmartDeviceProfile = copy(
    languages = resolvePreferredAudioLanguages(
        preferredAudioLanguage = playerSettings.preferredAudioLanguage,
        secondaryPreferredAudioLanguage = playerSettings.secondaryPreferredAudioLanguage,
        deviceLanguages = languages,
        contentOriginalLanguage = contentLanguage
    ).map { it.substringBefore('-') }.distinct()
)

/** Smart auto-play: starts the stream Best match would pick, out of those the filters let through. */
internal object SmartAutoPlay {
    /** What auto source selection picks with, or null while another mode is chosen. */
    fun picker(
        context: Context,
        playerSettings: PlayerSettings,
        isEpisode: Boolean,
        contentLanguage: String?
    ): ((List<Stream>) -> Stream?)? {
        if (playerSettings.streamAutoPlayMode != StreamAutoPlayMode.SMART) return null
        val settings = SmartStreamSettingsStore.get(context).state.value
        val device = SmartDeviceProfile.of(context).withAudioLanguages(playerSettings, contentLanguage)
        return { streams -> pick(streams, settings, device, isEpisode) }
    }

    /**
     * Cams and the like are never started on their own, and a stream known to need loading first
     * only when nothing else is left.
     */
    fun pick(
        streams: List<Stream>,
        settings: SmartStreamSettings,
        device: SmartDeviceProfile,
        isEpisode: Boolean
    ): Stream? {
        val filters = settings.filters.copy(hideLowQuality = true)
        val allowed = streams.filter { filters.matches(SmartStreamQuality.cached(it)) }
        val ready = allowed.filter { SmartStreamQuality.cached(it).instant != SmartInstant.NO }.ifEmpty { allowed }
        return SmartStreamRanking.best(ready, device, isEpisode, settings.resolutionLimit)
    }
}
