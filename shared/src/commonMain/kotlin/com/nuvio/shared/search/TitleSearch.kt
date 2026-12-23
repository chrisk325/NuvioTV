package com.nuvio.shared.search

import com.nuvio.shared.model.CatalogRow
import com.nuvio.shared.model.MetaPreview

/** What a search has found so far; add-ons answer one by one. */
data class SearchUpdate(val rows: List<CatalogRow>, val isDone: Boolean)

/** A title TMDB suggests. */
internal data class SuggestedTitle(val title: String, val popularity: Double)

/** Orders what the add-ons and TMDB found (port of Android's CinemaSearch and SearchViewModel). */
object TitleSearch {
    const val MIN_QUERY_LENGTH = 2
    private const val MAX_SUGGESTIONS = 8
    private const val FUZZY_RANK_BASE = 4
    private const val EXACT_MATCH_MIN_POPULARITY = 3.0
    private val separator = Regex("[^\\p{L}\\p{N}]+")

    fun isShow(item: MetaPreview): Boolean =
        item.apiType.equals("series", ignoreCase = true) || item.apiType.equals("tv", ignoreCase = true)

    /** Every title found, once, the closest names first; equally close ones keep their order. */
    fun hits(rows: List<List<MetaPreview>>, query: String): List<MetaPreview> {
        val wanted = query.trim().lowercase()
        val seen = HashSet<String>()
        fun rank(name: String): Int {
            val lower = name.lowercase()
            return when {
                lower == wanted -> 0
                lower.startsWith(wanted) -> 1
                " $wanted" in lower -> 2
                else -> 3
            }
        }
        return rows.flatten().filter { seen.add("${it.apiType}:${it.id}") }.sortedBy { rank(it.name) }
    }

    /**
     * Titles to finish the query with, best match first. [names]: each catalog's titles in its own
     * order, taken one position at a time so every catalog's best matches lead. [tmdb]: TMDB's,
     * which may also match with a typo or two.
     */
    fun suggestions(names: List<List<String>>, tmdb: List<String>, query: String): List<String> {
        val wanted = query.trim().lowercase()
        if (wanted.length < MIN_QUERY_LENGTH) return emptyList()
        val corrected = tmdb.mapTo(HashSet()) { it.lowercase() }
        val catalogs = names + listOf(tmdb)
        val seen = HashSet<String>()
        val merged = mutableListOf<String>()
        for (position in 0 until catalogs.maxOf { it.size }) {
            catalogs.forEach { list -> list.getOrNull(position)?.let { if (seen.add(it.lowercase())) merged += it } }
        }
        return merged.mapNotNull { name -> rank(name, wanted, fuzzy = name.lowercase() in corrected)?.let { name to it } }
            .sortedBy { it.second }
            .map { it.first }
            .take(MAX_SUGGESTIONS)
    }

    private fun rank(title: String, wanted: String, fuzzy: Boolean): Int? {
        val lower = title.lowercase()
        if (lower == wanted) return 0
        if (lower.startsWith(wanted)) return 1
        if (wanted in lower) return 2
        // "wolf wall" finds "The Wolf of Wall Street": each word takes a different word of the title.
        val words = wanted.split(separator).filter { it.isNotEmpty() }
        val left = lower.split(separator).filterTo(mutableListOf()) { it.isNotEmpty() }
        val everyWordMatches = words.size >= 2 && words.all { word ->
            val index = left.indexOfFirst { it.startsWith(word) }
            if (index >= 0) left.removeAt(index)
            index >= 0
        }
        if (everyWordMatches) return 3
        if (!fuzzy) return null
        val typos = SearchFuzzyMatcher.distance(wanted, title)
        return if (typos <= SearchFuzzyMatcher.allowedTypos(wanted)) FUZZY_RANK_BASE + typos else null
    }

    /** A real title has the query in it, so no looser queries are needed. */
    internal fun isFound(query: String, titles: List<SuggestedTitle>): Boolean =
        titles.any { it.popularity >= EXACT_MATCH_MIN_POPULARITY && SearchFuzzyMatcher.distance(query, it.title) == 0 }

    /** Close titles by typos, then popularity; TMDB's own answers for the query follow. */
    internal fun corrected(query: String, primary: List<SuggestedTitle>, fallback: List<SuggestedTitle>): List<String> {
        val allowed = SearchFuzzyMatcher.allowedTypos(query)
        val close = (primary + fallback).map { it to SearchFuzzyMatcher.rank(query, it.title) }
            .filter { (_, rank) -> rank.first <= allowed }
            .sortedWith(
                compareBy<Pair<SuggestedTitle, Triple<Int, Int, Int>>> { it.second.first }
                    .thenBy { it.second.second }
                    .thenBy { it.second.third }
                    .thenByDescending { it.first.popularity }
            )
            .map { it.first }
        return titles(close + primary)
    }

    internal fun titles(found: List<SuggestedTitle>): List<String> =
        found.map { it.title }.distinctBy { it.lowercase() }.take(MAX_SUGGESTIONS)
}
