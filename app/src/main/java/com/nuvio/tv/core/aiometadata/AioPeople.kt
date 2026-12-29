package com.nuvio.tv.core.aiometadata

import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject

/** One person as the pause screen introduces them. */
internal data class AioPersonDetails(
    val photo: String?,
    /** ISO dates, as TMDB gives them. */
    val birthday: String?,
    val deathday: String?,
    val knownFor: List<AioKnownFor>,
)

internal data class AioKnownFor(val title: String, val poster: String, val genre: String?)

/**
 * Cast and people from the built-in AIOMetadata engine, with its own key, language and cache. Works
 * whether or not its addon is switched on: these are lookups for the player, not catalogs.
 *
 * Everything answers null or empty instead of throwing.
 */
internal object AioPeople {
    private const val CAST_LIMIT = 40
    private const val KNOWN_FOR_LIMIT = 6

    /** TMDB's News and Talk genres: guest appearances, not what somebody is known for. */
    private val APPEARANCE_GENRES = setOf(10763, 10767)
    private val NON_LETTERS = Regex("[^\\p{L}\\p{N}]+")

    /** Every id [id] is known by, as far as AIOMetadata can tell. */
    suspend fun ids(isMovie: Boolean, id: String, known: AioIds): AioIds {
        val settings = AioMetadataRepository.snapshot()
        val fromArm = quietly {
            armSource(id)?.let { (source, number) -> AioIds.fromArm(AioHttp.armIds(source, number)) }
        }
        val own = AioIds(
            id = id,
            tmdbId = id.takeIf { it.startsWith("tmdb:") }?.numberAfter("tmdb:"),
            imdbId = id.substringBefore(':').takeIf { it.startsWith("tt") },
            tvdbId = id.takeIf { it.startsWith("tvdb:") }?.numberAfter("tvdb:"),
        ).merge(known).merge(fromArm)
        if (own.tmdbId != null) return own
        val lookup = own.imdbId ?: own.tvdbId?.let { "tvdb:$it" } ?: return own
        return own.copy(tmdbId = quietly { AioMetaEngine.tmdbIdFor(settings, isMovie, lookup) })
    }

    /** The cast of a film, or of one episode with its guests; the whole show's when the episode has none. */
    suspend fun cast(isMovie: Boolean, tmdbId: Int, season: Int?, episode: Int?): List<MetaCastMember> {
        val settings = AioMetadataRepository.snapshot()
        if (isMovie) {
            return quietly { AioHttp.tmdb(settings, "/movie/$tmdbId/credits") }?.objects("cast").toPeople()
        }
        if (season != null && episode != null) {
            val credits = quietly { AioHttp.tmdb(settings, "/tv/$tmdbId/season/$season/episode/$episode/credits") }
            val people = (credits?.objects("cast").orEmpty() + credits?.objects("guest_stars").orEmpty()).toPeople()
            if (people.isNotEmpty()) return people
        }
        return quietly { AioHttp.tmdb(settings, "/tv/$tmdbId/aggregate_credits") }?.objects("cast").toPeople()
    }

    /** Finds an actor by name, for somebody the cast list of the title does not have. */
    suspend fun find(name: String): MetaCastMember? {
        val results = quietly {
            AioHttp.tmdb(AioMetadataRepository.snapshot(), "/search/person", mapOf("query" to name))
        }?.objects("results").orEmpty()
        return results.firstOrNull { sameName(it.str("name").orEmpty(), name) }?.toPerson()
    }

    suspend fun details(tmdbId: Int, exceptTitleId: Int?): AioPersonDetails? = quietly {
        val person = AioHttp.tmdb(
            AioMetadataRepository.snapshot(),
            "/person/$tmdbId",
            mapOf("append_to_response" to "combined_credits"),
        )
        aioPersonDetails(person, exceptTitleId)
    }

    fun aioPersonDetails(person: JsonObject, exceptTitleId: Int?): AioPersonDetails = AioPersonDetails(
        photo = person.str("profile_path")?.let { tmdbImage(it, PHOTO_SIZE) },
        birthday = person.str("birthday"),
        deathday = person.str("deathday"),
        knownFor = person.obj("combined_credits")?.objects("cast").orEmpty()
            .asSequence()
            .filter { it.str("poster_path") != null && it.int("id") != exceptTitleId }
            .filterNot { credit -> credit.ints("genre_ids").any { it in APPEARANCE_GENRES } }
            .filterNot { it.str("character").orEmpty().startsWith("Self", ignoreCase = true) }
            // Votes stand for how many people have seen it; popularity is only about this week.
            .sortedByDescending { it.int("vote_count") ?: 0 }
            .distinctBy { it.int("id") to it.str("media_type") }
            .mapNotNull { credit ->
                val type = if (credit.str("media_type") == "movie") "movie" else "series"
                AioKnownFor(
                    title = credit.str("title") ?: credit.str("name") ?: return@mapNotNull null,
                    poster = tmdbImage(credit.str("poster_path") ?: return@mapNotNull null, POSTER_SIZE),
                    genre = credit.ints("genre_ids").firstNotNullOfOrNull { AioTmdbGenres.nameForId(type, it) },
                )
            }
            .take(KNOWN_FOR_LIMIT)
            .toList(),
    )

    /** Whether two sources mean the same person, whatever the case, accents and punctuation. */
    fun sameName(a: String, b: String): Boolean = nameKey(a).let { it.isNotEmpty() && it == nameKey(b) }

    fun nameKey(name: String): String = buildString {
        name.lowercase().replace(NON_LETTERS, "").forEach { append(FOLDED[it] ?: it.toString()) }
    }

    private fun List<JsonObject>?.toPeople(): List<MetaCastMember> =
        orEmpty().mapNotNull { it.toPerson() }.distinctBy { it.tmdbId ?: it.name }.take(CAST_LIMIT)

    private fun JsonObject.toPerson(): MetaCastMember? = MetaCastMember(
        name = str("name") ?: return null,
        character = str("character") ?: objects("roles").firstNotNullOfOrNull { it.str("character") },
        photo = str("profile_path")?.let { tmdbImage(it, PHOTO_SIZE) },
        tmdbId = int("id"),
    )

    private fun armSource(id: String): Pair<String, Int>? =
        listOf("kitsu:" to "kitsu", "mal:" to "myanimelist", "anilist:" to "anilist", "anidb:" to "anidb")
            .firstOrNull { (prefix, _) -> id.startsWith(prefix) }
            ?.let { (prefix, source) -> id.numberAfter(prefix)?.let { source to it } }

    private fun String.numberAfter(prefix: String): Int? = removePrefix(prefix).substringBefore(':').toIntOrNull()

    private suspend fun <T> quietly(block: suspend () -> T): T? =
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }

    private const val PHOTO_SIZE = "w276_and_h350_face"
    private const val POSTER_SIZE = "w185"

    private val FOLDED: Map<Char, String> = buildMap {
        fun fold(letters: String, plain: String) = letters.forEach { put(it, plain) }
        fold("àáâãäåāăą", "a")
        fold("çćĉċč", "c")
        fold("ďđð", "d")
        fold("èéêëēĕėęě", "e")
        fold("ĝğġģ", "g")
        fold("ìíîïĩīĭįı", "i")
        fold("ķ", "k")
        fold("ĺļľł", "l")
        fold("ñńņň", "n")
        fold("òóôõöøōŏő", "o")
        fold("ŕŗř", "r")
        fold("śŝşšș", "s")
        fold("ţťț", "t")
        fold("ùúûüũūŭůűų", "u")
        fold("ýÿ", "y")
        fold("źżž", "z")
        fold("ß", "ss")
        fold("æ", "ae")
        fold("œ", "oe")
    }
}
