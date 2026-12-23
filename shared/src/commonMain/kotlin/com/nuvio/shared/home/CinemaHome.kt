package com.nuvio.shared.home

import com.nuvio.shared.model.MetaPreview
import com.nuvio.shared.repository.CatalogSlot

/** The form a catalogue's cards take on the Cinema home. */
enum class CinemaRowKind {
    /** Posters that grow taller under focus and say what they are. */
    GROWING,
    /** A ranking of ten: a large number on the poster, its genre along the bottom. */
    NUMBERED,
    /** Three large cards to a screen, with the title's own lettering. */
    FEATURE,
    /** Posters with their release date along the bottom. */
    DATED
}

/** The rows the Cinema home adds between and after the catalogues. */
enum class CinemaExtraRow { BANNER, MOODS, LIBRARY, TRAILERS, COLLECTIONS, GENRES, RECENT }

/** A genre, or a mood made of genres, with posters of titles on Home to illustrate it. */
data class CinemaTopic(val title: String, val genre: String, val posters: List<String>)

data class CinemaTopics(
    val trailers: List<MetaPreview> = emptyList(),
    val moods: List<CinemaTopic> = emptyList(),
    val genres: List<CinemaTopic> = emptyList()
)

/** A catalogue on a page of shelves, with the genre it is asked for ("" = all). */
data class CatalogShelf(val slot: CatalogSlot, val genre: String)

/** What the Cinema home makes of the catalogues (port of Android's CinemaHomeRows). */
object CinemaHome {
    private val rankedCatalog = Regex("top|popular|trending|most.?watched|imdb", RegexOption.IGNORE_CASE)

    /** What the catalogues become after the first two rankings: a repeating mix. */
    private val pattern = listOf(
        CinemaRowKind.GROWING, CinemaRowKind.GROWING, CinemaRowKind.FEATURE, CinemaRowKind.GROWING,
        CinemaRowKind.GROWING, CinemaRowKind.DATED, CinemaRowKind.NUMBERED, CinemaRowKind.GROWING
    )

    private val moods = listOf(
        "Edge of Your Seat" to listOf("Thriller", "Crime"),
        "Epic Worlds" to listOf("Sci-Fi", "Science Fiction", "Fantasy", "Sci-Fi & Fantasy"),
        "Laugh Out Loud" to listOf("Comedy"),
        "Big Adventures" to listOf("Adventure", "Action & Adventure"),
        "Quietly Devastating" to listOf("Drama"),
        "After Dark" to listOf("Horror", "Mystery"),
        "Non-Stop Action" to listOf("Action")
    )

    fun rowKinds(slots: List<CatalogSlot>): List<CinemaRowKind> =
        kinds(slots.map { rankedCatalog.containsMatchIn(it.catalog.id) || rankedCatalog.containsMatchIn(it.catalog.name) })

    internal fun kinds(ranked: List<Boolean>): List<CinemaRowKind> {
        var rankedAtStart = 0
        var step = 0
        return ranked.map { isRanked ->
            if (isRanked && rankedAtStart < 2) {
                rankedAtStart++
                CinemaRowKind.NUMBERED
            } else {
                val kind = pattern[step++ % pattern.size]
                if (kind == CinemaRowKind.NUMBERED && !isRanked) CinemaRowKind.GROWING else kind
            }
        }
    }

    /** Which extra rows come right after the catalogue at [index], of [count]. */
    fun extrasAfter(index: Int, count: Int): List<CinemaExtraRow> {
        fun at(wanted: Int) = wanted.coerceAtMost(count - 1) == index
        return buildList {
            if (at(5)) { add(CinemaExtraRow.BANNER); add(CinemaExtraRow.MOODS) }
            if (at(7)) add(CinemaExtraRow.LIBRARY)
            if (at(8)) {
                add(CinemaExtraRow.TRAILERS)
                add(CinemaExtraRow.COLLECTIONS)
                add(CinemaExtraRow.GENRES)
                add(CinemaExtraRow.RECENT)
            }
        }
    }

    /** Worked out from what the catalogues have loaded so far. */
    fun topics(rows: List<List<MetaPreview>>): CinemaTopics {
        val byGenre = LinkedHashMap<String, MutableList<MetaPreview>>()
        val trailers = mutableListOf<MetaPreview>()
        val seen = HashSet<String>()
        rows.forEach { items ->
            for (item in items) {
                if (item.poster.isNullOrBlank() || !seen.add(item.id)) continue
                if (trailers.size < 20 && item.trailerYtIds.isNotEmpty()) trailers.add(item)
                item.genres.filter { it.isNotBlank() }.distinct().forEach { byGenre.getOrPut(it) { mutableListOf() }.add(item) }
            }
        }
        return CinemaTopics(
            trailers = trailers,
            moods = moods.mapNotNull { (name, genres) ->
                val genre = genres.firstOrNull { it in byGenre } ?: return@mapNotNull null
                val items = genres.flatMap { byGenre[it].orEmpty() }.distinctBy { it.id }
                if (items.size < 4) null else CinemaTopic(name, genre, items.take(4).mapNotNull { it.poster })
            },
            genres = byGenre.entries.filter { it.value.size >= 3 }.sortedByDescending { it.value.size }.take(12)
                .mapIndexed { index, (genre, items) ->
                    CinemaTopic(genre, genre, listOfNotNull(items[index % items.size].poster))
                }
        )
    }

    /** Posters for the banner, taken from across the catalogues rather than one row. */
    fun bannerPosters(rows: List<List<MetaPreview>>): List<String> =
        rows.flatMap { it.take(4) }.mapNotNull { it.poster }.filter { it.isNotBlank() }.distinct().take(12)

    /** The movie catalogues of [slots], or with a [genre] every catalogue that has it. */
    fun shelves(slots: List<CatalogSlot>, genre: String?): List<CatalogShelf> = slots.mapNotNull { slot ->
        val extra = slot.catalog.extra.firstOrNull { it.name.equals("genre", ignoreCase = true) }
        if (genre != null) {
            extra?.options?.firstOrNull { it.equals(genre, ignoreCase = true) }?.let { CatalogShelf(slot, it) }
        } else if (!slot.catalog.apiType.equals("movie", ignoreCase = true)) {
            null
        } else {
            val required = extra?.isRequired == true || slot.catalog.extraRequired.any { it.equals("genre", ignoreCase = true) }
            if (required) (extra?.defaultValue ?: extra?.options?.firstOrNull())?.let { CatalogShelf(slot, it) } else CatalogShelf(slot, "")
        }
    }.take(MAX_SHELVES)

    private const val MAX_SHELVES = 14
}
