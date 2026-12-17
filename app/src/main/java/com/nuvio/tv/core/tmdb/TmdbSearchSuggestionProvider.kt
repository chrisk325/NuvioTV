package com.nuvio.tv.core.tmdb

import android.util.Log
import com.nuvio.tv.core.search.SearchFuzzyMatcher
import com.nuvio.tv.data.local.TmdbSettingsDataStore
import com.nuvio.tv.data.remote.api.TmdbApi
import com.nuvio.tv.data.remote.api.TmdbMultiSearchResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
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
 *
 * Typo-tolerant: when nothing TMDB returns is close to what was typed ("avenfers", "avvenger"),
 * a few looser queries from [SearchFuzzyMatcher.fallbackQueries] are searched too, and titles
 * within the allowed number of typos are ranked by closeness, then popularity.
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
     * Movie and show titles matching [query], closest first. Empty when the feature is off, the
     * query is too short, or the request fails.
     */
    suspend fun suggestions(query: String): List<String> {
        val normalized = query.trim()
        if (normalized.length < MIN_QUERY_LENGTH || !isEnabled()) return emptyList()
        val language = normalizeLanguage(settingsDataStore.settings.value.language)
        val cacheKey = "${language.lowercase(Locale.US)}|${normalized.lowercase(Locale.US)}"
        cacheMutex.withLock { cache[cacheKey] }?.let { return it }

        val titles = try {
            fetchSuggestions(normalized, language)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "TMDB suggestions failed: ${e.message}")
            return emptyList()
        }

        cacheMutex.withLock { cache[cacheKey] = titles }
        return titles
    }

    private suspend fun fetchSuggestions(query: String, language: String): List<String> {
        val primary = search(SearchEndpoint.MULTI, query, language)
        // An exact hit only counts if it is a real title, not an obscure one that happens to be
        // spelled like the typo (TMDB has a near-zero-popularity film called "Avangers").
        if (primary.any { it.popularity >= EXACT_MATCH_MIN_POPULARITY && SearchFuzzyMatcher.distance(query, it.title) == 0 }) {
            return primary.toTitles()
        }

        val fallbackQueries = SearchFuzzyMatcher.fallbackQueries(query)
        if (fallbackQueries.isEmpty()) return primary.toTitles()
        val fallback = coroutineScope {
            fallbackQueries.map { fallbackQuery ->
                async {
                    try {
                        // search/multi pads short prefixes with people ("aven" -> actors named
                        // Aven), pushing titles off the first page, so short ones query movies
                        // and shows separately.
                        if (fallbackQuery.length >= 5) {
                            search(SearchEndpoint.MULTI, fallbackQuery, language)
                        } else {
                            coroutineScope {
                                val movies = async { search(SearchEndpoint.MOVIE, fallbackQuery, language) }
                                val shows = async { search(SearchEndpoint.TV, fallbackQuery, language) }
                                movies.await() + shows.await()
                            }
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        emptyList()
                    }
                }
            }.awaitAll().flatten()
        }

        val allowedTypos = SearchFuzzyMatcher.allowedTypos(query)
        val close = (primary + fallback)
            .map { candidate -> candidate to SearchFuzzyMatcher.rank(query, candidate.title) }
            .filter { (_, rank) -> rank.first <= allowedTypos }
            .sortedWith(
                compareBy<Pair<Candidate, Triple<Int, Int, Int>>> { (_, rank) -> rank.first }
                    .thenBy { (_, rank) -> rank.second }
                    .thenBy { (_, rank) -> rank.third }
                    .thenByDescending { (candidate, _) -> candidate.popularity }
            )
            .map { (candidate, _) -> candidate }
        // TMDB's own (non-close) hits for the typed query follow the corrected ones.
        return (close + primary).toTitles()
    }

    private suspend fun search(endpoint: SearchEndpoint, query: String, language: String): List<Candidate> {
        val apiKey = TmdbApiKey.current()
        val response: TmdbMultiSearchResponse? = when (endpoint) {
            SearchEndpoint.MULTI -> tmdbApi.searchMulti(apiKey = apiKey, query = query, language = language)
            SearchEndpoint.MOVIE -> tmdbApi.searchMovieTitles(apiKey = apiKey, query = query, language = language)
            SearchEndpoint.TV -> tmdbApi.searchTvTitles(apiKey = apiKey, query = query, language = language)
        }.body()
        return response?.results.orEmpty()
            .filter { (it.mediaType ?: endpoint.impliedMediaType).let { type -> type == "movie" || type == "tv" } }
            .mapNotNull { result ->
                val title = (result.title ?: result.name)?.trim()?.takeIf(String::isNotBlank)
                    ?: return@mapNotNull null
                Candidate(title = title, popularity = result.popularity ?: 0.0)
            }
    }

    private fun List<Candidate>.toTitles(): List<String> =
        map { it.title }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .take(MAX_SUGGESTIONS)

    private data class Candidate(val title: String, val popularity: Double)

    private enum class SearchEndpoint(val impliedMediaType: String?) {
        MULTI(null),
        MOVIE("movie"),
        TV("tv")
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
        const val EXACT_MATCH_MIN_POPULARITY = 3.0
    }
}
