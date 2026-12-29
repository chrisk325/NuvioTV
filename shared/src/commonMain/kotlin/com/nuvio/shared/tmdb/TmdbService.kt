package com.nuvio.shared.tmdb

import com.nuvio.shared.search.SearchFuzzyMatcher
import com.nuvio.shared.search.SuggestedTitle
import com.nuvio.shared.search.TitleSearch
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.asObject
import com.nuvio.shared.data.int
import com.nuvio.shared.data.long
import com.nuvio.shared.data.nonBlank
import com.nuvio.shared.data.obj
import com.nuvio.shared.data.objects
import com.nuvio.shared.data.str
import com.nuvio.shared.model.ContentType
import com.nuvio.shared.model.MetaCastMember
import com.nuvio.shared.model.MetaPreview
import com.nuvio.shared.model.PosterShape
import com.nuvio.shared.util.encodeUrlComponent
import com.nuvio.shared.xray.SceneKnownFor
import com.nuvio.shared.xray.ScenePersonIntro
import com.nuvio.shared.xray.personNameKey
import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonObject

data class TmdbPerson(
    val id: Int,
    val name: String,
    val role: String?,
    val photo: String?
)

/** A trailer or teaser on YouTube. */
data class TmdbTrailer(val key: String, val name: String, val year: String?) {
    val thumbnail: String get() = "https://i.ytimg.com/vi/$key/hqdefault.jpg"
}

/** The next episode to air, as TMDB names it. */
data class TmdbNextEpisode(val season: Int, val episode: Int, val airDate: String)

/** Extra metadata layered over add-on meta (port of the Android TmdbMetadataService subset). */
data class TmdbEnrichment(
    val tmdbId: Int,
    val isShow: Boolean,
    val logo: String?,
    val backdrop: String?,
    val localizedTitle: String?,
    val genres: List<String>,
    val rating: String?,
    val runtimeMinutes: Int?,
    val status: String?,
    val countries: List<String>,
    val language: String?,
    val productionCompanies: List<String>,
    val directors: List<String>,
    val writers: List<String>,
    val overview: String?,
    val tagline: String?,
    val cast: List<TmdbPerson>,
    val crew: List<TmdbPerson>,
    val recommendations: List<MetaPreview>,
    val collectionName: String?,
    val collectionParts: List<MetaPreview>,
    val certification: String?,
    val networks: List<String>,
    val trailerYoutubeKeys: List<String>,
    val budget: Long? = null,
    val revenue: Long? = null,
    /** Movie release date / show first air date (yyyy-MM-dd). */
    val releaseDate: String? = null,
    val lastAirDate: String? = null,
    val seasonCount: Int? = null,
    val episodeCount: Int? = null,
    /** Countries of origin (TMDB origin_country), else production countries. */
    val originCountries: List<String> = emptyList(),
    val poster: String? = null,
    val imdbId: String? = null,
    /** Show seasons (season 0 / specials excluded). */
    val seasonNumbers: List<Int> = emptyList(),
    val trailers: List<TmdbTrailer> = emptyList(),
    val nextEpisode: TmdbNextEpisode? = null,
    /** Network and studio logos by name. */
    val companyLogos: Map<String, String> = emptyMap()
)

/** One page of a collection source. */
data class TmdbPage(val items: List<MetaPreview>, val hasMore: Boolean)

data class TmdbEpisode(
    val season: Int,
    val episode: Int,
    val title: String?,
    val overview: String?,
    val thumbnail: String?,
    val runtimeMinutes: Int?,
    /** The season's poster (w500), the same on every episode of the season. */
    val seasonPoster: String? = null,
    /** TMDB's score out of ten ("8.4"). */
    val rating: String? = null
)

data class TmdbPersonDetail(
    val id: Int,
    val name: String,
    val biography: String?,
    val photo: String?,
    val birthday: String?,
    val placeOfBirth: String?,
    val knownFor: String?,
    val credits: List<MetaPreview>,
    /** Full filmography split by kind, most popular first (Fusion-style actor page). */
    val movies: List<MetaPreview> = emptyList(),
    val shows: List<MetaPreview> = emptyList()
)

class TmdbService(private val http: HttpClient, private val apiKey: String) {
    val isConfigured: Boolean get() = apiKey.isNotBlank()

    private val cache = LinkedHashMap<String, TmdbEnrichment>()
    private val mutex = Mutex()

    /** Finds the TMDB id for an IMDb id. Returns null when unknown. */
    suspend fun findByImdb(imdbId: String, isShow: Boolean): Int? {
        val body = get("find/${encodeUrlComponent(imdbId)}?external_source=imdb_id") ?: return null
        val list = body.objects(if (isShow) "tv_results" else "movie_results")
        return list.firstOrNull()?.int("id")
    }

    suspend fun findByTvdb(tvdbId: Int, isShow: Boolean): Int? =
        get("find/$tvdbId?external_source=tvdb_id")?.objects(if (isShow) "tv_results" else "movie_results")?.firstOrNull()?.int("id")

    /** IMDb id for a TMDB id (used to open "tmdb:123" recommendations with Cinemeta). */
    @Throws(Exception::class)
    suspend fun imdbIdFor(tmdbId: Int, isShow: Boolean): String? =
        get("${if (isShow) "tv" else "movie"}/$tmdbId/external_ids")?.nonBlank("imdb_id")

    @Throws(Exception::class)
    suspend fun enrich(id: String, imdbId: String?, isShow: Boolean, language: String): TmdbEnrichment? {
        if (!isConfigured) return null
        val key = "$id|$isShow|$language"
        mutex.withLock { cache[key] }?.let { return it }
        val tmdbId = when {
            id.startsWith("tmdb:") -> id.removePrefix("tmdb:").substringBefore(':').toIntOrNull()
            imdbId != null -> findByImdb(imdbId, isShow)
            id.startsWith("tt") -> findByImdb(id.substringBefore(':'), isShow)
            else -> null
        } ?: return null
        val kind = if (isShow) "tv" else "movie"
        val lang = language.ifBlank { "en-US" }
        val append = if (isShow) "aggregate_credits,images,recommendations,content_ratings,videos,external_ids"
        else "credits,images,recommendations,release_dates,videos,external_ids"
        val body = get(
            "$kind/$tmdbId?language=${encodeUrlComponent(lang)}&append_to_response=$append" +
                "&include_image_language=${encodeUrlComponent(lang.substringBefore('-'))},en,null"
        ) ?: return null

        val credits = body.obj(if (isShow) "aggregate_credits" else "credits")
        val cast = credits?.objects("cast").orEmpty().take(30).mapNotNull { c ->
            val name = c.nonBlank("name") ?: return@mapNotNull null
            val role = c.nonBlank("character") ?: c.objects("roles").firstOrNull()?.nonBlank("character")
            TmdbPerson(c.int("id") ?: return@mapNotNull null, name, role, image(c.str("profile_path"), "w185"))
        }
        val crew = credits?.objects("crew").orEmpty()
            .filter { (it.str("job") ?: it.objects("jobs").firstOrNull()?.str("job")) in setOf("Director", "Screenplay", "Writer", "Creator") }
            .distinctBy { it.int("id") }
            .take(8)
            .mapNotNull { c ->
                val name = c.nonBlank("name") ?: return@mapNotNull null
                TmdbPerson(c.int("id") ?: return@mapNotNull null, name, c.str("job") ?: c.objects("jobs").firstOrNull()?.str("job"), image(c.str("profile_path"), "w185"))
            }
        val logos = body.obj("images")?.objects("logos").orEmpty()
        val logo = (logos.firstOrNull { it.str("iso_639_1") == lang.substringBefore('-') } ?: logos.firstOrNull { it.str("iso_639_1") == "en" } ?: logos.firstOrNull())
            ?.str("file_path")
        val certification = if (isShow) {
            body.obj("content_ratings")?.objects("results")?.firstOrNull { it.str("iso_3166_1") == lang.substringAfter('-', "US") }?.nonBlank("rating")
        } else {
            body.obj("release_dates")?.objects("results")?.firstOrNull { it.str("iso_3166_1") == lang.substringAfter('-', "US") }
                ?.objects("release_dates")?.firstNotNullOfOrNull { it.nonBlank("certification") }
        }
        val collection = body.obj("belongs_to_collection")
        val parts = collection?.int("id")?.let { cid -> get("collection/$cid?language=${encodeUrlComponent(lang)}") }
            ?.objects("parts").orEmpty().sortedBy { it.str("release_date") ?: "9999" }.mapNotNull { it.toPreview(false) }

        val crewJobs = credits?.objects("crew").orEmpty()
        fun crewNames(jobs: Set<String>) = crewJobs.filter {
            (it.str("job") ?: it.objects("jobs").firstOrNull()?.str("job")) in jobs
        }.mapNotNull { it.nonBlank("name") }.distinct()
        val runtime = body.int("runtime") ?: body["episode_run_time"]?.let { com.nuvio.shared.data.coerceStringList(it) }?.firstOrNull()?.toIntOrNull()
        val result = TmdbEnrichment(
            tmdbId = tmdbId,
            isShow = isShow,
            logo = image(logo, "w500"),
            backdrop = image(body.str("backdrop_path"), "original"),
            localizedTitle = body.nonBlank(if (isShow) "name" else "title"),
            genres = body.objects("genres").mapNotNull { it.nonBlank("name") },
            rating = score(body),
            runtimeMinutes = runtime?.takeIf { it > 0 },
            status = body.nonBlank("status"),
            countries = body.objects("production_countries").mapNotNull { it.nonBlank("iso_3166_1") }
                .ifEmpty { com.nuvio.shared.data.coerceStringList(body["origin_country"]) },
            language = body.nonBlank("original_language"),
            productionCompanies = body.objects("production_companies").mapNotNull { it.nonBlank("name") },
            directors = crewNames(setOf("Director")) + body.objects("created_by").mapNotNull { it.nonBlank("name") },
            writers = crewNames(setOf("Screenplay", "Writer")),
            overview = body.nonBlank("overview"),
            tagline = body.nonBlank("tagline"),
            cast = cast,
            crew = crew,
            recommendations = body.obj("recommendations")?.objects("results").orEmpty().take(20).mapNotNull { it.toPreview(isShow) },
            collectionName = collection?.nonBlank("name"),
            collectionParts = parts,
            certification = certification,
            networks = body.objects("networks").mapNotNull { it.nonBlank("name") }.distinct(),
            trailerYoutubeKeys = body.obj("videos")?.objects("results").orEmpty()
                .filter { it.str("site") == "YouTube" && it.str("type") in setOf("Trailer", "Teaser") }
                .mapNotNull { it.nonBlank("key") },
            budget = body.long("budget")?.takeIf { it > 0 },
            revenue = body.long("revenue")?.takeIf { it > 0 },
            releaseDate = body.nonBlank(if (isShow) "first_air_date" else "release_date"),
            lastAirDate = body.nonBlank("last_air_date"),
            seasonCount = body.int("number_of_seasons")?.takeIf { it > 0 },
            episodeCount = body.int("number_of_episodes")?.takeIf { it > 0 },
            originCountries = com.nuvio.shared.data.coerceStringList(body["origin_country"])
                .ifEmpty { body.objects("production_countries").mapNotNull { it.nonBlank("iso_3166_1") } },
            poster = image(body.str("poster_path"), "w500"),
            imdbId = (body.obj("external_ids")?.nonBlank("imdb_id") ?: body.nonBlank("imdb_id"))?.takeIf { it.startsWith("tt") },
            seasonNumbers = body.objects("seasons").mapNotNull { it.int("season_number") }.filter { it > 0 }.distinct().sorted(),
            trailers = body.obj("videos")?.objects("results").orEmpty()
                .filter { it.str("site") == "YouTube" && it.str("type") in setOf("Trailer", "Teaser") }
                .sortedBy { if (it.str("type") == "Trailer") 0 else 1 }
                .mapNotNull { v ->
                    TmdbTrailer(
                        key = v.nonBlank("key") ?: return@mapNotNull null,
                        name = v.nonBlank("name") ?: "Trailer",
                        year = v.nonBlank("published_at")?.take(4)
                    )
                }.distinctBy { it.key },
            nextEpisode = body.obj("next_episode_to_air")?.let { n ->
                TmdbNextEpisode(
                    season = n.int("season_number") ?: return@let null,
                    episode = n.int("episode_number") ?: return@let null,
                    airDate = n.nonBlank("air_date") ?: return@let null
                )
            },
            companyLogos = (body.objects("networks") + body.objects("production_companies")).mapNotNull { c ->
                val name = c.nonBlank("name") ?: return@mapNotNull null
                image(c.str("logo_path"), "w300")?.let { name to it }
            }.toMap()
        )
        mutex.withLock {
            cache[key] = result
            if (cache.size > 50) cache.remove(cache.keys.first())
        }
        return result
    }

    private fun score(o: JsonObject): String? =
        o.str("vote_average")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { ((it * 10).toInt() / 10.0).toString() }

    /** The title in English, whatever language the page shows. */
    internal suspend fun englishTitle(tmdbId: Int, isShow: Boolean): String? =
        get("${if (isShow) "tv" else "movie"}/$tmdbId?language=en-US")?.let { it.nonBlank("title") ?: it.nonBlank("name") }

    /** One season's episodes (Android useEpisodes: titles, overviews, stills, runtimes). */
    @Throws(Exception::class)
    suspend fun seasonEpisodes(tmdbId: Int, season: Int, language: String): List<TmdbEpisode> {
        val body = get("tv/$tmdbId/season/$season?language=${encodeUrlComponent(language.ifBlank { "en-US" })}")
            ?: return emptyList()
        val seasonPoster = image(body.str("poster_path"), "w500")
        return body.objects("episodes").mapNotNull { e ->
            TmdbEpisode(
                season = season,
                episode = e.int("episode_number") ?: return@mapNotNull null,
                title = e.nonBlank("name"),
                overview = e.nonBlank("overview"),
                thumbnail = image(e.str("still_path"), "w500"),
                runtimeMinutes = e.int("runtime"),
                seasonPoster = seasonPoster,
                rating = score(e)
            )
        }
    }

    @Throws(Exception::class)
    suspend fun person(id: Int, language: String): TmdbPersonDetail? {
        val body = get("person/$id?language=${encodeUrlComponent(language.ifBlank { "en-US" })}&append_to_response=combined_credits") ?: return null
        val all = (body.obj("combined_credits")?.objects("cast").orEmpty() + body.obj("combined_credits")?.objects("crew").orEmpty())
            .distinctBy { it.int("id") to it.str("media_type") }
            .sortedByDescending { it.str("popularity")?.toDoubleOrNull() ?: 0.0 }
        val credits = all.take(40).mapNotNull { it.toPreview(it.str("media_type") == "tv") }
        // Talk / award shows the person merely appeared in are noise in a filmography.
        val noise = setOf(10763, 10767) // News, Talk
        val movies = all.filter { it.str("media_type") == "movie" }.take(60).mapNotNull { it.toPreview(false) }
        val shows = all.filter { it.str("media_type") == "tv" }
            .filter { show -> show["genre_ids"]?.let { com.nuvio.shared.data.coerceStringList(it) }.orEmpty().none { it.toIntOrNull() in noise } }
            .take(60).mapNotNull { it.toPreview(true) }
        return TmdbPersonDetail(
            id = id,
            name = body.nonBlank("name") ?: return null,
            biography = body.nonBlank("biography"),
            photo = image(body.str("profile_path"), "h632"),
            birthday = body.nonBlank("birthday"),
            placeOfBirth = body.nonBlank("place_of_birth"),
            knownFor = body.nonBlank("known_for_department"),
            credits = credits,
            movies = movies,
            shows = shows
        )
    }

    // --- Collection sources (Nuvio collections: TMDB lists, collections, people, discover) -------

    /** A TMDB list ("list/{id}"), in the list's order; items carry their own media type. */
    @Throws(Exception::class)
    suspend fun listPage(id: Int, page: Int, language: String): TmdbPage {
        val body = get("list/$id?page=$page&language=${encodeUrlComponent(language.ifBlank { "en-US" })}") ?: return TmdbPage(emptyList(), false)
        val items = body.objects("items").mapNotNull { it.toPreview(it.str("media_type") == "tv") }
        val totalPages = body.int("total_pages") ?: page
        return TmdbPage(items, page < totalPages && items.isNotEmpty())
    }

    /** A movie collection's films, oldest first (TMDB's order). */
    @Throws(Exception::class)
    suspend fun collectionPage(id: Int, language: String): TmdbPage {
        val body = get("collection/$id?language=${encodeUrlComponent(language.ifBlank { "en-US" })}") ?: return TmdbPage(emptyList(), false)
        return TmdbPage(body.objects("parts").mapNotNull { it.toPreview(false) }, false)
    }

    /** A person's films or shows: as cast, or as director when [director]. */
    @Throws(Exception::class)
    suspend fun personCreditsPage(id: Int, director: Boolean, isShow: Boolean, language: String): TmdbPage {
        val body = get("person/$id/combined_credits?language=${encodeUrlComponent(language.ifBlank { "en-US" })}") ?: return TmdbPage(emptyList(), false)
        val wanted = if (isShow) "tv" else "movie"
        val entries = if (director) body.objects("crew").filter { it.str("job").equals("Director", ignoreCase = true) }
            else body.objects("cast")
        val items = entries.filter { it.str("media_type") == wanted }
            .mapNotNull { it.toPreview(isShow) }
            .distinctBy { it.id }
        return TmdbPage(items, false)
    }

    /** discover/movie or discover/tv with the given query parameters (sort_by, with_genres, …). */
    @Throws(Exception::class)
    suspend fun discoverPage(isShow: Boolean, params: Map<String, String>, page: Int, language: String): TmdbPage {
        val query = (params + mapOf("page" to page.toString(), "language" to language.ifBlank { "en-US" }))
            .entries.joinToString("&") { "${it.key}=${encodeUrlComponent(it.value)}" }
        val body = get("discover/${if (isShow) "tv" else "movie"}?$query") ?: return TmdbPage(emptyList(), false)
        val items = body.objects("results").mapNotNull { it.toPreview(isShow) }.distinctBy { it.id }
        val totalPages = body.int("total_pages") ?: page
        return TmdbPage(items, page < totalPages && items.isNotEmpty())
    }

    private fun JsonObject.toPreview(isShow: Boolean): MetaPreview? {
        val id = int("id") ?: return null
        val name = nonBlank(if (isShow) "name" else "title") ?: nonBlank("title") ?: nonBlank("name") ?: return null
        return MetaPreview(
            id = "tmdb:$id",
            type = if (isShow) ContentType.SERIES else ContentType.MOVIE,
            name = name,
            poster = image(str("poster_path"), "w342"),
            posterShape = PosterShape.POSTER,
            background = image(str("backdrop_path"), "w1280"),
            logo = null,
            description = str("overview"),
            releaseInfo = (str("release_date") ?: str("first_air_date"))?.take(4),
            imdbRating = str("vote_average")?.toDoubleOrNull()?.takeIf { it > 0 }?.let { ((it * 10).toInt() / 10.0).toString() },
            genres = emptyList(),
            ratingSource = "tmdb"
        )
    }

    private fun image(path: String?, size: String): String? =
        path?.takeIf { it.isNotBlank() && it != "null" }?.let { "https://image.tmdb.org/t/p/$size$it" }

    /**
     * Movie and show titles for the search page's suggestions, closest first (port of Android's
     * TmdbSearchSuggestionProvider). TMDB forgives no typos, so when nothing real matches a few
     * looser queries are asked too.
     */
    internal suspend fun titleSuggestions(query: String, language: String): List<String> {
        val primary = searchTitles("multi", query, language)
        if (TitleSearch.isFound(query, primary)) return TitleSearch.titles(primary)
        val fallback = coroutineScope {
            SearchFuzzyMatcher.fallbackQueries(query).flatMap { looser ->
                // People crowd out titles for short prefixes, so those ask for movies and shows apart.
                (if (looser.length >= 5) listOf("multi") else listOf("movie", "tv"))
                    .map { kind -> async { searchTitles(kind, looser, language) } }
            }.awaitAll().flatten()
        }
        return TitleSearch.corrected(query, primary, fallback)
    }

    private suspend fun searchTitles(kind: String, query: String, language: String): List<SuggestedTitle> =
        get("search/$kind?query=${encodeUrlComponent(query)}&language=${encodeUrlComponent(language)}")
            ?.objects("results").orEmpty()
            .filter { (it.nonBlank("media_type") ?: kind) in setOf("movie", "tv") }
            .mapNotNull { result ->
                (result.nonBlank("title") ?: result.nonBlank("name"))
                    ?.let { SuggestedTitle(it, result.str("popularity")?.toDoubleOrNull() ?: 0.0) }
            }

    internal suspend fun scenes(tmdbId: Int, isShow: Boolean): List<String> =
        parseScenes(get("${if (isShow) "tv" else "movie"}/$tmdbId/images?include_image_language=null"))

    internal fun parseScenes(body: JsonObject?): List<String> =
        body?.objects("backdrops").orEmpty()
            .filter { it.nonBlank("iso_639_1") == null }
            .mapNotNull { image(it.nonBlank("file_path"), "w1280") }
            .distinct()
            .take(12)

    // --- Pause screen: who is in the scene (port of Android AioPeople) ---------------------------

    /** The cast of a film, or of one episode with its guests; the whole show's when the episode has none. */
    internal suspend fun sceneCast(tmdbId: Int, isShow: Boolean, season: Int?, episode: Int?, language: String): List<MetaCastMember> {
        val lang = "language=${encodeUrlComponent(language.ifBlank { "en-US" })}"
        if (!isShow) return people(get("movie/$tmdbId/credits?$lang")?.objects("cast"))
        if (season != null && episode != null) {
            val credits = get("tv/$tmdbId/season/$season/episode/$episode/credits?$lang")
            people(credits?.objects("cast").orEmpty() + credits?.objects("guest_stars").orEmpty()).takeIf { it.isNotEmpty() }?.let { return it }
        }
        return people(get("tv/$tmdbId/aggregate_credits?$lang")?.objects("cast"))
    }

    /** Finds an actor by name, for somebody the cast list of the title does not have. */
    internal suspend fun findPerson(name: String, language: String): MetaCastMember? {
        val key = personNameKey(name)
        return get("search/person?query=${encodeUrlComponent(name)}&language=${encodeUrlComponent(language.ifBlank { "en-US" })}")
            ?.objects("results").orEmpty()
            .firstOrNull { key.isNotEmpty() && personNameKey(it.str("name").orEmpty()) == key }?.toPerson()
    }

    /** Dates and best known titles of a person, without [exceptTitleId] (the one playing). */
    internal suspend fun personIntro(id: Int, exceptTitleId: Int?, language: String): ScenePersonIntro? {
        val body = get("person/$id?language=${encodeUrlComponent(language.ifBlank { "en-US" })}&append_to_response=combined_credits") ?: return null
        val knownFor = body.obj("combined_credits")?.objects("cast").orEmpty()
            .filter { it.nonBlank("poster_path") != null && it.int("id") != exceptTitleId }
            // News and Talk: guest appearances, not what somebody is known for.
            .filter { credit -> credit["genre_ids"]?.let { com.nuvio.shared.data.coerceStringList(it) }.orEmpty().none { it == "10763" || it == "10767" } }
            .filterNot { it.str("character").orEmpty().startsWith("Self", ignoreCase = true) }
            // Votes stand for how many people have seen it; popularity is only about this week.
            .sortedByDescending { it.int("vote_count") ?: 0 }
            .distinctBy { it.int("id") to it.str("media_type") }
            .mapNotNull { credit ->
                SceneKnownFor(
                    title = credit.nonBlank("title") ?: credit.nonBlank("name") ?: return@mapNotNull null,
                    poster = image(credit.str("poster_path"), "w185") ?: return@mapNotNull null
                )
            }
            .take(4)
        return ScenePersonIntro(image(body.str("profile_path"), PERSON_PHOTO), body.nonBlank("birthday"), body.nonBlank("deathday"), knownFor)
    }

    private fun people(list: List<JsonObject>?): List<MetaCastMember> =
        list.orEmpty().mapNotNull { it.toPerson() }.distinctBy { it.tmdbId ?: it.name }.take(40)

    private fun JsonObject.toPerson(): MetaCastMember? = MetaCastMember(
        name = nonBlank("name") ?: return null,
        character = nonBlank("character") ?: objects("roles").firstNotNullOfOrNull { it.nonBlank("character") },
        photo = image(str("profile_path"), PERSON_PHOTO),
        tmdbId = int("id")
    )

    /** A raw TMDB answer (built-in Usenet search metadata); null when unconfigured or failed. */
    internal suspend fun raw(path: String): JsonObject? = get(path)

    private suspend fun get(path: String): JsonObject? {
        if (!isConfigured) return null
        val isBearer = apiKey.length > 40
        val url = "$API/$path" + if (isBearer) "" else (if ('?' in path) "&" else "?") + "api_key=${encodeUrlComponent(apiKey)}"
        val response = runCatching {
            http.get(url) { if (isBearer) header("Authorization", "Bearer $apiKey") }
        }.getOrNull() ?: return null
        if (!response.status.isSuccess()) return null
        return runCatching { AddonJson.parseToJsonElement(response.bodyAsText()).asObject() }.getOrNull()
    }

    private companion object {
        const val API = "https://api.themoviedb.org/3"
        const val PERSON_PHOTO = "w276_and_h350_face"
    }
}
