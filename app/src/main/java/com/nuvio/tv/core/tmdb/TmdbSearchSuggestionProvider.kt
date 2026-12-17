package com.nuvio.tv.core.tmdb

import android.util.Log
import com.nuvio.tv.BuildConfig
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.remote.api.TmdbApi
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Type-ahead title suggestions from TMDB's `search/multi`, merged into the Search screen's
 * keyboard suggestion strip alongside the addon titles.
 *
 * TMDB answers quickly and independently of which addons are installed, so suggestions show up
 * as soon as the user types. Follows the TMDB enrichment toggle and its search suggestions module.
 */
@Singleton
class TmdbSearchSuggestionProvider @Inject constructor(
    private val tmdbApi: TmdbApi,
    private val settingsDataStore: TmdbSettingsDataStore
) {
    private val cacheMutex = Mutex()
    private val cache = object : LinkedHashMap<String, List<String>>(CACHE_SIZE, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, List<String>>?): Boolean =
            size > CACHE_SIZE
    }

    /** Whether TMDB suggestions are turned on for the active profile. */
    fun isEnabled(): Boolean {
        val settings = settingsDataStore.settings.value
        return settings.enabled && settings.useSearchSuggestions
    }

    /**
     * Movie and show titles matching [query], TMDB's relevance order. Empty when the feature is
     * off, the query is too short, or the request fails.
     */
    suspend fun suggestions(query: String): List<String> {
        val normalized = query.trim()
        if (normalized.length < MIN_QUERY_LENGTH || !isEnabled()) return emptyList()
        val language = normalizeLanguage(settingsDataStore.settings.value.language)
        val cacheKey = "${language.lowercase(Locale.US)}|${normalized.lowercase(Locale.US)}"
        cacheMutex.withLock { cache[cacheKey] }?.let { return it }

        val titles = try {
            tmdbApi.searchMulti(
                apiKey = BuildConfig.TMDB_API_KEY,
                query = normalized,
                language = language
            ).body()?.results.orEmpty()
                .asSequence()
                .filter { it.mediaType == "movie" || it.mediaType == "tv" }
                .mapNotNull { (it.title ?: it.name)?.trim()?.takeIf(String::isNotBlank) }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(MAX_SUGGESTIONS)
                .toList()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "TMDB suggestions failed: ${e.message}")
            return emptyList()
        }

        cacheMutex.withLock { cache[cacheKey] = titles }
        return titles
    }

    private fun normalizeLanguage(language: String?): String {
        val raw = language?.trim()?.takeIf { it.isNotBlank() }?.replace('_', '-') ?: return "en"
        val normalized = raw.split("-").let { parts ->
            if (parts.size == 2) "${parts[0].lowercase(Locale.US)}-${parts[1].uppercase(Locale.US)}"
            else raw.lowercase(Locale.US)
        }
        return if (normalized == "es-419") "es-MX" else normalized
    }

    private companion object {
        const val TAG = "TmdbSearchSuggestions"
        const val MIN_QUERY_LENGTH = 2
        const val MAX_SUGGESTIONS = 8
        const val CACHE_SIZE = 64
    }
}
