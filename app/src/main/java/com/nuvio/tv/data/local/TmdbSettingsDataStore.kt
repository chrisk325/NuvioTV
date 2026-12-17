package com.nuvio.tv.data.local

import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.nuvio.tv.core.profile.ProfileManager
import com.nuvio.tv.domain.model.TmdbSettings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class TmdbSettingsDataStore @Inject constructor(
    private val factory: ProfileDataStoreFactory,
    private val profileManager: ProfileManager
) {
    companion object {
        private const val FEATURE = "tmdb_settings"
        /** Preference name of the user's own TMDB API key; kept out of the settings sync blob. */
        const val API_KEY_PREF = "tmdb_api_key"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun store(profileId: Int = profileManager.activeProfileId.value) =
        factory.get(profileId, FEATURE)

    private val enabledKey = booleanPreferencesKey("tmdb_enabled")
    private val modernHomeEnabledKey = booleanPreferencesKey("tmdb_modern_home_enabled")
    private val enrichContinueWatchingKey = booleanPreferencesKey("tmdb_enrich_continue_watching")
    private val languageKey = stringPreferencesKey("tmdb_language")
    private val useArtworkKey = booleanPreferencesKey("tmdb_use_artwork")
    private val useBasicInfoKey = booleanPreferencesKey("tmdb_use_basic_info")
    private val useDetailsKey = booleanPreferencesKey("tmdb_use_details")
    private val useCreditsKey = booleanPreferencesKey("tmdb_use_credits")
    private val useProductionsKey = booleanPreferencesKey("tmdb_use_productions")
    private val useNetworksKey = booleanPreferencesKey("tmdb_use_networks")
    private val useEpisodesKey = booleanPreferencesKey("tmdb_use_episodes")
    private val useSeasonPostersKey = booleanPreferencesKey("tmdb_use_season_posters")
    private val useTrailersKey = booleanPreferencesKey("tmdb_use_trailers")
    private val useMoreLikeThisKey = booleanPreferencesKey("tmdb_use_more_like_this")
    private val useCollectionsKey = booleanPreferencesKey("tmdb_use_collections")
    private val useSearchSuggestionsKey = booleanPreferencesKey("tmdb_use_search_suggestions")
    private val apiKeyKey = stringPreferencesKey(API_KEY_PREF)

    val settings: StateFlow<TmdbSettings> = profileManager.activeProfileId.flatMapLatest { pid ->
        factory.get(pid, FEATURE).data.map { prefs ->
            TmdbSettings(
                enabled = prefs[enabledKey] ?: false,
                modernHomeEnabled = prefs[modernHomeEnabledKey] ?: false,
                enrichContinueWatching = prefs[enrichContinueWatchingKey] ?: true,
                language = prefs[languageKey] ?: "en",
                useArtwork = prefs[useArtworkKey] ?: true,
                useBasicInfo = prefs[useBasicInfoKey] ?: true,
                useDetails = prefs[useDetailsKey] ?: true,
                useCredits = prefs[useCreditsKey] ?: true,
                useProductions = prefs[useProductionsKey] ?: true,
                useNetworks = prefs[useNetworksKey] ?: true,
                useEpisodes = prefs[useEpisodesKey] ?: true,
                useSeasonPosters = prefs[useSeasonPostersKey] ?: false,
                useTrailers = prefs[useTrailersKey] ?: true,
                useMoreLikeThis = prefs[useMoreLikeThisKey] ?: true,
                useCollections = prefs[useCollectionsKey] ?: true,
                useSearchSuggestions = prefs[useSearchSuggestionsKey] ?: true,
                apiKey = prefs[apiKeyKey].orEmpty()
            )
        }
    }.onEach { com.nuvio.tv.core.tmdb.TmdbApiKey.setUserKey(it.apiKey) }.stateIn(scope, SharingStarted.Eagerly, TmdbSettings())

    suspend fun setEnabled(enabled: Boolean) {
        store().edit { it[enabledKey] = enabled }
    }

    suspend fun setModernHomeEnabled(enabled: Boolean) {
        store().edit { it[modernHomeEnabledKey] = enabled }
    }

    suspend fun setEnrichContinueWatching(enabled: Boolean) {
        store().edit { it[enrichContinueWatchingKey] = enabled }
    }

    suspend fun setLanguage(language: String) {
        store().edit { it[languageKey] = language.ifBlank { "en" } }
    }

    suspend fun setUseArtwork(enabled: Boolean) {
        store().edit { it[useArtworkKey] = enabled }
    }

    suspend fun setUseBasicInfo(enabled: Boolean) {
        store().edit { it[useBasicInfoKey] = enabled }
    }

    suspend fun setUseDetails(enabled: Boolean) {
        store().edit { it[useDetailsKey] = enabled }
    }

    suspend fun setUseCredits(enabled: Boolean) {
        store().edit { it[useCreditsKey] = enabled }
    }

    suspend fun setUseProductions(enabled: Boolean) {
        store().edit { it[useProductionsKey] = enabled }
    }

    suspend fun setUseNetworks(enabled: Boolean) {
        store().edit { it[useNetworksKey] = enabled }
    }

    suspend fun setUseEpisodes(enabled: Boolean) {
        store().edit { it[useEpisodesKey] = enabled }
    }

    suspend fun setUseSeasonPosters(enabled: Boolean) {
        store().edit { it[useSeasonPostersKey] = enabled }
    }

    suspend fun setUseTrailers(enabled: Boolean) {
        store().edit { it[useTrailersKey] = enabled }
    }

    suspend fun setUseMoreLikeThis(enabled: Boolean) {
        store().edit { it[useMoreLikeThisKey] = enabled }
    }

    suspend fun setUseCollections(enabled: Boolean) {
        store().edit { it[useCollectionsKey] = enabled }
    }

    /** The user's own TMDB API key; blank goes back to the app's built-in key. */
    suspend fun setApiKey(key: String) {
        val trimmed = key.trim()
        store().edit {
            if (trimmed.isBlank()) it.remove(apiKeyKey) else it[apiKeyKey] = trimmed
        }
    }

    suspend fun setUseSearchSuggestions(enabled: Boolean) {
        store().edit { it[useSearchSuggestionsKey] = enabled }
    }
}
