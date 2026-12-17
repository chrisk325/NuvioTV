package com.nuvio.tv.core.search

import java.util.Locale
import kotlin.math.max
import kotlin.math.min

/**
 * Typo-tolerant matching for search suggestions.
 *
 * TMDB (and most addon catalogs) only match what was typed exactly, so "avenfers", "avvenger" or
 * "avender" find nothing. [fallbackQueries] produces a few looser queries to fetch candidates with,
 * and [distance] decides which candidate titles are close enough to what the user typed.
 */
internal object SearchFuzzyMatcher {

    /** Normalizes for comparison: lowercase, letters/digits only, single spaces. */
    fun normalize(value: String): String = buildString {
        var lastWasSpace = true
        value.lowercase(Locale.ROOT).forEach { char ->
            if (char.isLetterOrDigit()) {
                append(char)
                lastWasSpace = false
            } else if (!lastWasSpace) {
                append(' ')
                lastWasSpace = true
            }
        }
    }.trimEnd()

    /** Typos allowed for a query of this many characters. */
    fun allowedTypos(query: String): Int {
        val length = normalize(query).length
        return when {
            length < 4 -> 0
            length < 7 -> 1
            else -> 2
        }
    }

    /**
     * Smallest edit distance between [query] and any part of [title] that starts at a word boundary,
     * so the query can match a title prefix ("avender" -> "Avengers: Endgame") or a later word
     * ("spidr" -> "The Amazing Spider-Man"). 0 means the title already contains the query.
     */
    fun distance(query: String, title: String): Int {
        val q = normalize(query)
        val t = normalize(title)
        if (q.isEmpty() || t.isEmpty()) return Int.MAX_VALUE
        if (t.contains(q)) return 0

        var best = Int.MAX_VALUE
        val starts = buildList {
            add(0)
            t.forEachIndexed { index, char -> if (char == ' ' && index + 1 < t.length) add(index + 1) }
        }
        for (start in starts) {
            val remaining = t.length - start
            // Compare against slices a couple of characters shorter/longer than the query, which
            // covers a missing, extra or swapped letter.
            val minLength = max(1, q.length - 2)
            val maxLength = min(remaining, q.length + 2)
            for (length in minLength..maxLength) {
                best = min(best, damerauLevenshtein(q, t.substring(start, start + length)))
                if (best == 0) return 0
            }
        }
        return best
    }

    /** True when [title] is within the allowed number of typos of [query]. */
    fun matches(query: String, title: String): Boolean = distance(query, title) <= allowedTypos(query)

    /**
     * Ranking key for a candidate title, lower is better: typo count first, then whether the match
     * covers a whole word ("frozn" -> "Frozen" before "Frontline"), then whether it is at the start
     * of the title ("jokr" -> "Joker" before "Impractical Jokers").
     */
    fun rank(query: String, title: String): Triple<Int, Int, Int> {
        val q = normalize(query)
        val t = normalize(title)
        val typos = distance(q, t)
        if (typos == 0) return Triple(0, 0, if (t.startsWith(q)) 0 else 1)
        val allowed = allowedTypos(q)
        val startsAtTitle = t.startsWith(q) || distance(q, t.take(q.length + 2)) <= allowed
        return Triple(
            typos,
            if (endsAtWordMatch(q, t, allowed)) 0 else 1,
            if (startsAtTitle) 0 else 1,
        )
    }

    /** True when [q] is within [allowed] typos of a whole word run of [t] (normalized input). */
    private fun endsAtWordMatch(q: String, t: String, allowed: Int): Boolean {
        if (t.contains(q)) return true
        val starts = buildList {
            add(0)
            t.forEachIndexed { index, char -> if (char == ' ' && index + 1 < t.length) add(index + 1) }
        }
        for (start in starts) {
            val minLength = max(1, q.length - 2)
            val maxLength = min(t.length - start, q.length + 2)
            for (length in minLength..maxLength) {
                val end = start + length
                if ((end == t.length || t[end] == ' ') && damerauLevenshtein(q, t.substring(start, end)) <= allowed) {
                    return true
                }
            }
        }
        return false
    }

    /**
     * Looser queries to send to TMDB when the typed query finds nothing close. TMDB has no typo
     * tolerance but matches word prefixes, so these aim to drop the typo out of the query. Results
     * are then filtered with [matches], so a broad query like "aven" only contributes close titles.
     *
     * In priority order, at most [MAX_FALLBACK_QUERIES]:
     * - doubled letters collapsed ("avvenger" -> "avenger")
     * - the longest word after the first, for a typo in the first word ("gmae of thrones" -> "thrones")
     * - prefixes, which TMDB matches as word prefixes ("titanc" -> "titan", "avenfers" -> "aven", "spi")
     * - for short single words, adjacent letters swapped ("dnue" -> "dune")
     */
    fun fallbackQueries(query: String): List<String> {
        val q = normalize(query)
        if (q.length < 4) return emptyList()
        val collapsed = buildString {
            q.forEachIndexed { index, char -> if (index == 0 || char != q[index - 1] || char.isDigit()) append(char) }
        }
        val words = q.split(' ')
        val longestOtherWord = words.drop(1).maxByOrNull { it.length }.orEmpty()
        val candidates = buildList {
            add(collapsed)
            add(longestOtherWord)
            if (q.length <= 6) add(q.dropLast(1))
            add(q.take(max(4, (q.length * 0.6).toInt())))
            add(q.take(4))
            add(q.take(3))
            if (q.length <= 5 && words.size == 1) {
                for (i in 0 until q.length - 1) {
                    add(q.substring(0, i) + q[i + 1] + q[i] + q.substring(i + 2))
                }
            }
        }
        return candidates
            .map { it.trim() }
            .filter { it.length >= 3 && it != q }
            .distinct()
            .take(MAX_FALLBACK_QUERIES)
    }

    private const val MAX_FALLBACK_QUERIES = 4

    /** Optimal string alignment distance (Damerau-Levenshtein with adjacent transpositions). */
    fun damerauLevenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        val rows = a.length + 1
        val cols = b.length + 1
        val d = Array(rows) { IntArray(cols) }
        for (i in 0 until rows) d[i][0] = i
        for (j in 0 until cols) d[0][j] = j
        for (i in 1 until rows) {
            for (j in 1 until cols) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                var value = min(min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost)
                if (i > 1 && j > 1 && a[i - 1] == b[j - 2] && a[i - 2] == b[j - 1]) {
                    value = min(value, d[i - 2][j - 2] + 1)
                }
                d[i][j] = value
            }
        }
        return d[a.length][b.length]
    }
}
