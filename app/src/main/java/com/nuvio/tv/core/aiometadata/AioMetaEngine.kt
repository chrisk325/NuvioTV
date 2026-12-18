package com.nuvio.tv.core.aiometadata

import kotlinx.serialization.json.JsonPrimitive
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * AIOMetadata's getMeta: picks the metadata provider for the title's kind and builds a Stremio
 * meta object from it, with artwork, credits, certifications and episode lists.
 */
private typealias MetaStep = suspend () -> JsonObject?

internal object AioMetaEngine {
    private const val TVDB_PAGE_LIMIT = 30
    /** Carries a TVDB season's poster on its raw episodes through season renumbering. */
    private const val SEASON_POSTER_TAG = "_aioSeasonPoster"
    private const val JIKAN_EPISODE_PAGES = 40
    private val animeIdPrefixes = listOf("mal:", "kitsu:", "anilist:", "anidb:")

    suspend fun meta(requestSettings: AioMetadataSettings, type: String, id: String, includeVideos: Boolean = true): JsonObject? {
        // "Retain requested ID" answers with the kind of id the title was asked for.
        val settings = requestSettings.copy(animeIdProvider = requestSettings.animeIdProvider.resolveFor(id))
        val isMovie = type == "movie"
        if (animeIdPrefixes.any { id.startsWith(it) }) return animeMeta(settings, id, type, includeVideos)
        if (id.startsWith("tvdbc:")) return tvdbCollectionMeta(settings, id)

        if (settings.forceAnimeForDetectedImdb && settings.animeProvider != AioAnimeProvider.OFF) {
            detectedAnimeMalId(settings, isMovie, id)?.let { malId ->
                return animeMeta(settings, "mal:$malId", type, includeVideos, requestedId = id)
            }
        }

        val chain: List<MetaStep> = if (isMovie) {
            when (settings.movieProvider) {
                AioMovieProvider.TMDB -> listOf<MetaStep>({ tmdbMovieById(settings, id, AioContentKind.MOVIE) })
                AioMovieProvider.TVDB -> listOf<MetaStep>({ tvdbMovieById(settings, id, AioContentKind.MOVIE) }, { tmdbMovieById(settings, id, AioContentKind.MOVIE) })
                AioMovieProvider.IMDB -> listOf<MetaStep>({ imdbMeta(settings, "movie", id, AioContentKind.MOVIE) }, { tmdbMovieById(settings, id, AioContentKind.MOVIE) })
            }
        } else {
            when (settings.seriesProvider) {
                AioSeriesProvider.TMDB -> listOf<MetaStep>({ tmdbSeriesById(settings, id, AioContentKind.SERIES, includeVideos) })
                AioSeriesProvider.TVDB -> listOf<MetaStep>(
                    { tvdbSeriesById(settings, id, AioContentKind.SERIES, includeVideos) },
                    { tmdbSeriesById(settings, id, AioContentKind.SERIES, includeVideos) },
                )
                AioSeriesProvider.TVMAZE -> listOf<MetaStep>(
                    { tvmazeSeriesById(settings, id, AioContentKind.SERIES, includeVideos) },
                    { tmdbSeriesById(settings, id, AioContentKind.SERIES, includeVideos) },
                )
                AioSeriesProvider.IMDB -> listOf<MetaStep>(
                    { imdbMeta(settings, "series", id, AioContentKind.SERIES) },
                    { tmdbSeriesById(settings, id, AioContentKind.SERIES, includeVideos) },
                )
            }
        }
        var lastError: Throwable? = null
        for (step in chain + listOf<MetaStep>({ imdbMeta(settings, type, id, if (isMovie) AioContentKind.MOVIE else AioContentKind.SERIES) })) {
            try {
                step()?.let { return it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
            }
        }
        lastError?.let { throw it }
        return null
    }

    /** TMDB's English credits when the language is another one and the user wants Latin cast names. */
    private suspend fun latinCredits(settings: AioMetadataSettings, media: String, tmdbId: Int, preview: Boolean): JsonObject? {
        if (preview || !settings.tmdbForceLatinCastNames || settings.language.lowercase().startsWith("en")) return null
        return try {
            AioHttp.tmdb(settings, "/$media/$tmdbId/credits", mapOf("language" to "en-US"))
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * AIOMetadata's "Scrape IMDb data": finds a title's IMDb id on IMDb when TMDB has none, and
     * keeps it only when the title, kind and year match and Cinemeta knows it.
     */
    internal suspend fun scrapeImdbId(type: String, title: String?, date: String?): String? {
        val name = title?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        val year = date?.take(4)?.toIntOrNull()
        return try {
            val query = name.lowercase().aioPercentEncode()
            val results = (AioHttp.getOrNull("https://v3.sg.media-imdb.com/suggestion/titles/x/$query.json") as? JsonObject)
                ?.objects("d").orEmpty()
            val kinds = if (type == "movie") setOf("movie") else setOf("tvSeries", "tvMiniSeries")
            val match = results.firstOrNull { result ->
                val id = result.str("id") ?: return@firstOrNull false
                id.startsWith("tt") && result.str("qid") in kinds &&
                    normalizedTitle(result.str("l")) == normalizedTitle(name) &&
                    (year == null || result.int("y")?.let { kotlin.math.abs(it - year) <= 1 } != false)
            }?.str("id") ?: return null
            match.takeIf { AioHttp.cinemeta(type, it) != null }
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }
    }

    private fun normalizedTitle(title: String?): String =
        title.orEmpty().lowercase().filter { it.isLetterOrDigit() }

    // region Id resolution

    suspend fun tmdbIdFor(settings: AioMetadataSettings, isMovie: Boolean, id: String): Int? = when {
        id.startsWith("tmdb:") -> id.idNumber("tmdb:")
        id.startsWith("tt") -> AioHttp.tmdb(settings, "/find/${id.substringBefore(':')}", mapOf("external_source" to "imdb_id"))
            .objects(if (isMovie) "movie_results" else "tv_results").firstOrNull()?.int("id")
        id.startsWith("tvdb:") -> AioHttp.tmdb(settings, "/find/${id.idNumber("tvdb:")}", mapOf("external_source" to "tvdb_id"))
            .objects(if (isMovie) "movie_results" else "tv_results").firstOrNull()?.int("id")
        else -> null
    }

    private suspend fun detectedAnimeMalId(settings: AioMetadataSettings, isMovie: Boolean, id: String): Int? {
        val entries = when {
            id.startsWith("tt") -> AioHttp.armReverse("imdb", id.substringBefore(':'))
            id.startsWith("tmdb:") -> if (isMovie) emptyList() else AioHttp.armReverse("themoviedb", id.idNumber("tmdb:").toString())
            id.startsWith("tvdb:") -> AioHttp.armReverse("thetvdb", id.idNumber("tvdb:").toString())
            else -> emptyList()
        }
        val wanted = if (isMovie) setOf("MOVIE") else setOf("TV", "ONA", "OVA", "TV_SHORT")
        return entries.filter { it.str("media")?.uppercase() in wanted || it.str("media") == null }
            .sortedWith(compareBy({ it.int("themoviedb-season")?.let { s -> if (s == 0) 99 else s } ?: 1 }, { it.int("myanimelist") ?: Int.MAX_VALUE }))
            .firstNotNullOfOrNull { it.int("myanimelist") }
    }

    // endregion

    // region TMDB movie

    private suspend fun tmdbMovieById(settings: AioMetadataSettings, id: String, kind: AioContentKind): JsonObject? {
        val tmdbId = tmdbIdFor(settings, isMovie = true, id) ?: return null
        return tmdbMovie(settings, tmdbId, id, kind, AioIds())
    }

    suspend fun tmdbMovie(settings: AioMetadataSettings, tmdbId: Int, requestedId: String, kind: AioContentKind, known: AioIds, preview: Boolean = false): JsonObject {
        val details = AioHttp.tmdb(
            settings,
            "/movie/$tmdbId",
            mapOf(
                "append_to_response" to if (preview) "images,external_ids,release_dates" else "credits,videos,images,external_ids,release_dates",
                "include_image_language" to settings.imageLanguages(),
            ),
        )
        val imdbId = details.str("imdb_id") ?: details.obj("external_ids")?.str("imdb_id") ?: known.imdbId
            ?: if (!preview && settings.tmdbScrapeImdb) {
                scrapeImdbId("movie", details.str("original_title") ?: details.str("title"), details.str("release_date"))
            } else {
                null
            }
        val ids = known.merge(AioIds(id = imdbId ?: "tmdb:$tmdbId", tmdbId = tmdbId, imdbId = imdbId))
        val providerArt = AioArt.tmdbArtFrom(settings, details)
        val art = AioArt.applyPatterns(settings, "movie", ids, AioArt.resolve(settings, kind, isMovie = true, ids, providerArt, details))
        val certifications = movieCertifications(details)
        val certification = certifications[settings.certificationCountry()] ?: certifications["US"]
        val imdbRating = imdbRating(imdbId, "movie")
        val credits = latinCredits(settings, "movie", tmdbId, preview) ?: details.obj("credits")
        val title = details.str("title") ?: details.str("original_title") ?: requestedId
        val genres = details.objects("genres").mapNotNull { it.str("name") }
        val releaseDate = details.str("release_date")
        return buildJsonObject {
            put("id", imdbId ?: fallbackId(requestedId, "tmdb:$tmdbId"))
            put("type", "movie")
            put("_metaProvider", "tmdb")
            put("name", title)
            imdbId?.let { put("imdb_id", it) }
            put("moviedb_id", tmdbId)
            put("description", describe(settings, details.str("overview"), "TMDB", certification))
            details.str("tagline")?.trim()?.takeIf { it.isNotEmpty() }?.let { put("tagline", it) }
            putArt(art)
            putStrings("genres", genres)
            releaseDate?.let {
                put("year", it.take(4))
                put("releaseInfo", it.take(4))
                put("released", it.toIsoDate())
            }
            details.int("runtime")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            details.objects("production_countries").mapNotNull { it.str("name") }
                .takeIf { it.isNotEmpty() }?.let { put("country", it.joinToString(", ")) }
            details.str("original_language")?.let { put("language", it) }
            details.str("status")?.let { put("status", it) }
            details.str("homepage")?.let { put("website", it) }
            imdbRating?.let { put("imdbRating", it) }
            certification?.let { put("certification", it) }
            if (!preview) {
                putCredits(settings, credits, creators = emptyList())
                putTrailers(settings, details.obj("videos"))
                putLinks(imdbRating, imdbId, title, "movie", genres, credits, settings)
            }
            putReleaseAvailability(details)
            putJsonObject("behaviorHints") {
                put(
                    "defaultVideoId",
                    if (kind == AioContentKind.ANIME && settings.animeIdProvider == AioAnimeIdProvider.KITSU && ids.kitsuId != null) {
                        "kitsu:${ids.kitsuId}"
                    } else {
                        imdbId ?: "tmdb:$tmdbId"
                    },
                )
                put("hasScheduledVideos", false)
            }
            putJsonObject("app_extras") {
                if (!preview) putCreditExtras(settings, credits)
                putJsonObject("certifications") { certifications.forEach { (country, value) -> put(country, value) } }
                certification?.let { put("certification", it) }
            }
        }
    }

    /**
     * The certification for [settings]' country (then the US, then any) from a TMDB details
     * response that appended `release_dates` (movies) or `content_ratings` (series).
     */
    fun tmdbCertification(settings: AioMetadataSettings, details: JsonObject, isMovie: Boolean): String? {
        val certifications = if (isMovie) {
            movieCertifications(details)
        } else {
            details.obj("content_ratings")?.objects("results").orEmpty().mapNotNull { rating ->
                val code = rating.str("iso_3166_1") ?: return@mapNotNull null
                code to (rating.str("rating") ?: return@mapNotNull null)
            }.toMap()
        }
        return certifications[settings.certificationCountry()] ?: certifications["US"] ?: certifications.values.firstOrNull()
    }

    private fun movieCertifications(details: JsonObject): Map<String, String> =
        details.obj("release_dates")?.objects("results").orEmpty().mapNotNull { country ->
            val code = country.str("iso_3166_1") ?: return@mapNotNull null
            val certification = country.objects("release_dates")
                .sortedBy { it.int("type") ?: 9 }
                .firstNotNullOfOrNull { it.str("certification") }
                ?: return@mapNotNull null
            code to certification
        }.toMap()

    /** AIOMetadata keeps the earliest release of any kind and the earliest home release (types 4–6). */
    private fun JsonObjectBuilder.putReleaseAvailability(details: JsonObject) {
        val releases = details.obj("release_dates")?.objects("results").orEmpty().flatMap { it.objects("release_dates") }
        if (releases.isEmpty()) return
        val any = releases.mapNotNull { it.str("release_date") }.minOrNull()
        val home = releases.filter { (it.int("type") ?: 0) in 4..6 }.mapNotNull { it.str("release_date") }.minOrNull()
        putJsonObject("_releaseAvailability") {
            any?.let { put("earliestAnyReleaseDate", it) }
            home?.let { put("earliestHomeReleaseDate", it) }
        }
    }

    // endregion

    // region TMDB series

    private suspend fun tmdbSeriesById(settings: AioMetadataSettings, id: String, kind: AioContentKind, includeVideos: Boolean): JsonObject? {
        val tmdbId = tmdbIdFor(settings, isMovie = false, id) ?: return null
        return tmdbSeries(settings, tmdbId, id, kind, AioIds(), includeVideos)
    }

    suspend fun tmdbSeries(
        settings: AioMetadataSettings,
        tmdbId: Int,
        requestedId: String,
        kind: AioContentKind,
        known: AioIds,
        includeVideos: Boolean,
        preview: Boolean = false,
    ): JsonObject {
        val details = AioHttp.tmdb(
            settings,
            "/tv/$tmdbId",
            mapOf(
                "append_to_response" to if (preview) "images,external_ids,content_ratings" else "credits,videos,images,external_ids,content_ratings",
                "include_image_language" to settings.imageLanguages(),
            ),
        )
        val external = details.obj("external_ids")
        val imdbId = external?.str("imdb_id") ?: known.imdbId
            ?: if (!preview && settings.tmdbScrapeImdb) {
                scrapeImdbId("series", details.str("original_name") ?: details.str("name"), details.str("first_air_date"))
            } else {
                null
            }
        val tvdbId = external?.int("tvdb_id") ?: known.tvdbId
        val ids = known.merge(AioIds(id = imdbId ?: "tmdb:$tmdbId", tmdbId = tmdbId, imdbId = imdbId, tvdbId = tvdbId))
        val providerArt = AioArt.tmdbArtFrom(settings, details)
        val art = AioArt.applyPatterns(settings, "series", ids, AioArt.resolve(settings, kind, isMovie = false, ids, providerArt, details))
        val certifications = details.obj("content_ratings")?.objects("results").orEmpty().mapNotNull { rating ->
            val code = rating.str("iso_3166_1") ?: return@mapNotNull null
            code to (rating.str("rating") ?: return@mapNotNull null)
        }.toMap()
        val certification = certifications[settings.certificationCountry()] ?: certifications["US"]
        val status = details.str("status")
        val ongoing = status in setOf("Returning Series", "In Production", "Planned")
        val imdbRating = imdbRating(imdbId, "series")
        val title = details.str("name") ?: details.str("original_name") ?: requestedId
        val genres = details.objects("genres").mapNotNull { it.str("name") }
        val credits = latinCredits(settings, "tv", tmdbId, preview) ?: details.obj("credits")
        val videos = if (includeVideos && !preview) {
            tmdbEpisodes(settings, tmdbId, details, imdbId, kind, ids, art)
        } else {
            null
        }
        return buildJsonObject {
            put("id", imdbId ?: fallbackId(requestedId, "tmdb:$tmdbId"))
            put("type", "series")
            put("_metaProvider", "tmdb")
            put("name", title)
            imdbId?.let { put("imdb_id", it) }
            tvdbId?.let { put("tvdb_id", it.toString()) }
            put("moviedb_id", tmdbId)
            put("description", describe(settings, details.str("overview"), "TMDB", certification))
            details.str("tagline")?.trim()?.takeIf { it.isNotEmpty() }?.let { put("tagline", it) }
            putArt(art)
            putStrings("genres", genres)
            val first = details.str("first_air_date")
            first?.let {
                put("year", it.take(4))
                put("released", it.toIsoDate())
            }
            put("releaseInfo", buildReleaseInfo(first, details.str("last_air_date"), ongoing))
            status?.let { put("status", it) }
            (details.ints("episode_run_time").firstOrNull() ?: details.obj("last_episode_to_air")?.int("runtime"))
                ?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            details.strings("origin_country").takeIf { it.isNotEmpty() }?.let { put("country", it.joinToString(", ")) }
            details.str("original_language")?.let { put("language", it) }
            details.str("homepage")?.let { put("website", it) }
            imdbRating?.let { put("imdbRating", it) }
            certification?.let { put("certification", it) }
            if (!preview) {
                val creators = details.objects("created_by").mapNotNull { it.str("name") }
                putCredits(settings, credits, creators)
                putTrailers(settings, details.obj("videos"))
                putLinks(imdbRating, imdbId, title, "series", genres, credits, settings)
            }
            videos?.let { put("videos", JsonArray(it)) }
            putJsonObject("behaviorHints") {
                put("hasScheduledVideos", ongoing)
            }
            putJsonObject("app_extras") {
                if (!preview) putCreditExtras(settings, credits)
                putJsonObject("certifications") { certifications.forEach { (country, value) -> put(country, value) } }
                certification?.let { put("certification", it) }
            }
        }
    }

    private suspend fun tmdbEpisodes(
        settings: AioMetadataSettings,
        tmdbId: Int,
        details: JsonObject,
        imdbId: String?,
        kind: AioContentKind,
        ids: AioIds,
        art: AioArtSet,
    ): List<JsonObject> {
        val seasonList = details.objects("seasons")
        val seasonNumbers = seasonList.mapNotNull { it.int("season_number") }
        if (seasonNumbers.isEmpty()) return emptyList()
        val seasonPosters = seasonList.mapNotNull { season ->
            val number = season.int("season_number") ?: return@mapNotNull null
            season.str("poster_path")?.let { number to tmdbImage(it, "w500") }
        }.toMap()
        val seasons = coroutineScope {
            seasonNumbers.chunked(20).map { chunk ->
                async {
                    val response = AioHttp.tmdb(settings, "/tv/$tmdbId", mapOf("append_to_response" to chunk.joinToString(",") { "season/$it" }))
                    chunk.mapNotNull { number -> response.obj("season/$number")?.let { number to it } }
                }
            }.awaitAll().flatten()
        }.sortedBy { it.first }

        // Stream addons know IMDb numbering; a season Cinemeta does not have falls back to TMDB ids.
        val cinemetaSeasons = imdbId?.let { id ->
            AioHttp.cinemeta("series", id)?.objects("videos")
                ?.filter { it.str("released") != null || it.str("firstAired") != null }
                ?.mapNotNull { it.int("season") }?.toSet()
        }.orEmpty()
        val animeSeasonIds: Map<Int, String> = if (kind == AioContentKind.ANIME &&
            settings.animeIdProvider != AioAnimeIdProvider.IMDB
        ) {
            AioHttp.armReverse("themoviedb", tmdbId.toString())
                .filter { it.int("themoviedb-season") != null }
                .sortedBy { it.int("myanimelist") ?: Int.MAX_VALUE }
                .groupBy { it.int("themoviedb-season")!! }
                .mapNotNull { (season, entries) ->
                    val first = entries.first()
                    val id = when (settings.animeIdProvider) {
                        AioAnimeIdProvider.KITSU -> first.int("kitsu")?.let { "kitsu:$it" }
                        AioAnimeIdProvider.MAL -> first.int("myanimelist")?.let { "mal:$it" }
                        AioAnimeIdProvider.IMDB, AioAnimeIdProvider.RETAIN -> null
                    } ?: return@mapNotNull null
                    season to id
                }.toMap()
        } else {
            emptyMap()
        }
        val today = aioToday()
        return seasons.flatMap { (seasonNumber, season) ->
            season.objects("episodes").mapNotNull { episode ->
                val number = episode.int("episode_number") ?: return@mapNotNull null
                val airDate = episode.str("air_date")
                val aired = airDate != null && airDate <= today
                val videoId = when {
                    seasonNumber == 0 -> "${imdbId ?: "tmdb:$tmdbId"}:0:$number"
                    animeSeasonIds[seasonNumber] != null -> "${animeSeasonIds[seasonNumber]}:$number"
                    imdbId != null && seasonNumber in cinemetaSeasons -> "$imdbId:$seasonNumber:$number"
                    else -> "tmdb:$tmdbId:$seasonNumber:$number"
                }
                val still = episode.str("still_path")?.let { tmdbImage(it, "w500") }
                val fallbackThumb = art.background ?: seasonPosters[seasonNumber]
                val thumbnail = when {
                    settings.blurThumbs -> fallbackThumb
                    !aired -> fallbackThumb
                    else -> still ?: fallbackThumb
                }
                buildJsonObject {
                    put("id", videoId)
                    put("title", episode.str("name") ?: "Episode $number")
                    put("season", seasonNumber)
                    put("episode", number)
                    put("number", number)
                    airDate?.let { put("released", it.toIsoDate()) }
                    put("available", aired)
                    episode.str("overview")?.let { put("overview", it) }
                    AioArt.episodeThumbnail(settings, "series", ids, seasonNumber, number, thumbnail)?.let { put("thumbnail", it) }
                    episode.int("runtime")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
                    episode.double("vote_average")?.takeIf { it > 0 }?.let { put("rating", it.oneDecimal()) }
                    seasonPosters[seasonNumber]?.let { put("seasonPoster", it) }
                }
            }
        }
    }

    // endregion

    // region TVDB

    private suspend fun tvdbIdFor(settings: AioMetadataSettings, isMovie: Boolean, id: String): Int? = when {
        id.startsWith("tvdb:") -> id.idNumber("tvdb:")
        id.startsWith("tt") -> AioHttp.tvdb(settings, "/search/remoteid/${id.substringBefore(':')}").objects("data")
            .firstNotNullOfOrNull { (if (isMovie) it.obj("movie") else it.obj("series"))?.int("id") }
        id.startsWith("tmdb:") -> {
            val tmdbId = id.idNumber("tmdb:")
            AioHttp.tmdb(settings, if (isMovie) "/movie/$tmdbId/external_ids" else "/tv/$tmdbId/external_ids").int("tvdb_id")
        }
        else -> null
    }

    private fun tvdbTranslation(settings: AioMetadataSettings, data: JsonObject, field: String): String? {
        val translations = data.obj("translations")
        val list = translations?.objects(if (field == "name") "nameTranslations" else "overviewTranslations").orEmpty()
        val lang3 = settings.tvdbLanguage()
        return list.firstOrNull { it.str("language") == lang3 }?.str(field)
            ?: list.firstOrNull { it.str("language") == "eng" }?.str(field)
    }

    private fun tvdbRemoteId(data: JsonObject, source: String): String? =
        data.objects("remoteIds").firstOrNull { it.str("sourceName")?.contains(source, ignoreCase = true) == true }?.str("id")

    /**
     * AIOMetadata's handleTvdbCollection: a TVDB collection as one movie-typed title whose videos
     * are its movies, numbered in the collection's order, each with the id streams are found by.
     */
    private suspend fun tvdbCollectionMeta(settings: AioMetadataSettings, id: String): JsonObject? {
        if (settings.tvdbApiKey.isBlank()) return null
        val collectionId = id.removePrefix("tvdbc:").toIntOrNull() ?: return null
        val details = AioCatalogEngine.collectionDetails(settings, collectionId) ?: return null
        val translation = AioCatalogEngine.collectionTranslation(settings, collectionId)
        val movieIds = details.objects("entities")
            .sortedBy { it.int("order") ?: 0 }
            .mapNotNull { it.int("movieId") }
        val semaphore = Semaphore(6)
        val movies = coroutineScope {
            movieIds.map { movieId ->
                async {
                    semaphore.withPermit {
                        try {
                            AioHttp.tvdb(settings, "/movies/$movieId/extended?meta=translations").obj("data")?.let { movieId to it }
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
        val today = aioToday()
        val tagGenres = details.objects("tags").filter { it.str("tagName") == "Genre" }.mapNotNull { it.str("name") }
        val genres = tagGenres.ifEmpty { movies.flatMap { (_, data) -> data.objects("genres").mapNotNull { it.str("name") } }.distinct() }
        val background = movies.firstOrNull()?.let { (_, data) -> AioArt.tvdbArtFrom(settings, data, isMovie = true).background }
        return buildJsonObject {
            put("id", id)
            put("type", "movie")
            put("_metaProvider", "tvdb")
            put("name", translation?.str("name") ?: details.str("name") ?: id)
            put("description", describe(settings, translation?.str("overview") ?: details.str("overview"), "TVDB", null))
            details.str("image")?.takeIf(String::isNotBlank)?.let { put("poster", it.tvdbImageUrl()) }
            background?.let { put("background", it) }
            putStrings("genres", genres)
            putJsonArray("videos") {
                movies.forEachIndexed { index, (movieId, data) ->
                    val imdbId = tvdbRemoteId(data, "IMDB")
                    val released = data.str("first_release")?.takeIf { it.length >= 10 }
                        ?: data.obj("first_release")?.str("Date")
                        ?: data.objects("releases").mapNotNull { it.str("date") }.minOrNull()
                    addJsonObject {
                        put("id", imdbId ?: "tvdb:$movieId")
                        put("title", tvdbTranslation(settings, data, "name") ?: data.str("name") ?: "Movie ${index + 1}")
                        put("season", 1)
                        put("episode", index + 1)
                        (tvdbTranslation(settings, data, "overview") ?: data.str("overview"))?.let { put("overview", it) }
                        data.str("image")?.takeIf(String::isNotBlank)?.let { put("thumbnail", it.tvdbImageUrl()) }
                        released?.let {
                            put("released", it.take(10).toIsoDate())
                            put("available", it.take(10) <= today)
                        }
                    }
                }
            }
        }
    }

    private suspend fun tvdbMovieById(settings: AioMetadataSettings, id: String, kind: AioContentKind): JsonObject? {
        if (settings.tvdbApiKey.isBlank()) return null
        val tvdbId = tvdbIdFor(settings, isMovie = true, id) ?: return null
        val data = AioHttp.tvdb(settings, "/movies/$tvdbId/extended?meta=translations").obj("data") ?: return null
        val imdbId = tvdbRemoteId(data, "IMDB") ?: id.takeIf { it.startsWith("tt") }
        val tmdbId = tvdbRemoteId(data, "TheMovieDB")?.toIntOrNull()
        val ids = AioIds(id = imdbId ?: "tvdb:$tvdbId", tmdbId = tmdbId, imdbId = imdbId, tvdbId = tvdbId)
        val providerArt = AioArt.tvdbArtFrom(settings, data, isMovie = true)
        val art = AioArt.applyPatterns(settings, "movie", ids, AioArt.resolve(settings, kind, true, ids, providerArt))
        val name = tvdbTranslation(settings, data, "name") ?: data.str("name") ?: id
        val genres = data.objects("genres").mapNotNull { it.str("name") }
        val released = data.objects("releases").mapNotNull { it.str("date") }.minOrNull() ?: data.str("year")?.let { "$it-01-01" }
        val certification = tvdbCertification(settings, data)
        val imdbRating = imdbRating(imdbId, "movie")
        return buildJsonObject {
            put("id", imdbId ?: "tvdb:$tvdbId")
            put("type", "movie")
            put("_metaProvider", "tvdb")
            put("name", name)
            imdbId?.let { put("imdb_id", it) }
            put("tvdb_id", tvdbId.toString())
            put("description", describe(settings, tvdbTranslation(settings, data, "overview") ?: data.str("overview"), "TVDB", certification))
            putArt(art)
            putStrings("genres", genres)
            released?.let {
                put("year", it.take(4))
                put("releaseInfo", it.take(4))
                put("released", it.toIsoDate())
            }
            data.int("runtime")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            imdbRating?.let { put("imdbRating", it) }
            certification?.let { put("certification", it) }
            putTvdbCredits(settings, data, certification)
            putTvdbTrailers(data)
            putJsonObject("behaviorHints") { put("defaultVideoId", imdbId ?: "tvdb:$tvdbId") }
        }
    }

    private suspend fun tvdbSeriesById(settings: AioMetadataSettings, id: String, kind: AioContentKind, includeVideos: Boolean): JsonObject? {
        if (settings.tvdbApiKey.isBlank()) return null
        val tvdbId = tvdbIdFor(settings, isMovie = false, id) ?: return null
        return tvdbSeries(settings, tvdbId, id, kind, AioIds(), includeVideos)
    }

    suspend fun tvdbSeries(settings: AioMetadataSettings, tvdbId: Int, requestedId: String, kind: AioContentKind, known: AioIds, includeVideos: Boolean): JsonObject? {
        val data = AioHttp.tvdb(settings, "/series/$tvdbId/extended?meta=translations").obj("data") ?: return null
        val imdbId = tvdbRemoteId(data, "IMDB") ?: known.imdbId ?: requestedId.takeIf { it.startsWith("tt") }?.substringBefore(':')
        val tmdbId = tvdbRemoteId(data, "TheMovieDB")?.toIntOrNull() ?: known.tmdbId
        val ids = known.merge(AioIds(id = imdbId ?: "tvdb:$tvdbId", tmdbId = tmdbId, imdbId = imdbId, tvdbId = tvdbId))
        val providerArt = AioArt.tvdbArtFrom(settings, data, isMovie = false)
        val art = AioArt.applyPatterns(settings, "series", ids, AioArt.resolve(settings, kind, false, ids, providerArt))
        val name = tvdbTranslation(settings, data, "name") ?: data.str("name") ?: requestedId
        val status = data.obj("status")?.str("name")
        val ongoing = status == "Continuing" || status == "Upcoming"
        val certification = tvdbCertification(settings, data)
        val imdbRating = imdbRating(imdbId, "series")
        val videoBase = imdbId ?: "tvdb:$tvdbId"
        val videos = if (includeVideos) tvdbEpisodes(settings, tvdbId, data, videoBase, ids, art) else null
        return buildJsonObject {
            put("id", imdbId ?: "tvdb:$tvdbId")
            put("type", "series")
            put("_metaProvider", "tvdb")
            put("name", name)
            imdbId?.let { put("imdb_id", it) }
            put("tvdb_id", tvdbId.toString())
            tmdbId?.let { put("moviedb_id", it) }
            put("description", describe(settings, tvdbTranslation(settings, data, "overview") ?: data.str("overview"), "TVDB", certification))
            putArt(art)
            putStrings("genres", data.objects("genres").mapNotNull { it.str("name") })
            val first = data.str("firstAired")
            first?.let {
                put("year", it.take(4))
                put("released", it.toIsoDate())
            }
            put("releaseInfo", buildReleaseInfo(first, data.str("lastAired"), ongoing))
            status?.let { put("status", it) }
            data.int("averageRuntime")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            data.str("originalCountry")?.let { put("country", it.uppercase()) }
            data.str("originalLanguage")?.let { put("language", it) }
            imdbRating?.let { put("imdbRating", it) }
            certification?.let { put("certification", it) }
            putTvdbCredits(settings, data, certification)
            putTvdbTrailers(data)
            videos?.let { put("videos", JsonArray(it)) }
            putJsonObject("behaviorHints") { put("hasScheduledVideos", ongoing) }
        }
    }

    private fun tvdbCertification(settings: AioMetadataSettings, data: JsonObject): String? {
        val ratings = data.objects("contentRatings")
        val country3 = when (settings.certificationCountry()) {
            "US" -> "usa"
            "GB" -> "gbr"
            "DE" -> "deu"
            "FR" -> "fra"
            "CA" -> "can"
            "AU" -> "aus"
            "NL" -> "nld"
            "ES" -> "esp"
            "IT" -> "ita"
            "BR" -> "bra"
            "IN" -> "ind"
            "JP" -> "jpn"
            else -> "usa"
        }
        return ratings.firstOrNull { it.str("country") == country3 }?.str("name")
            ?: ratings.firstOrNull { it.str("country") == "usa" }?.str("name")
            ?: ratings.firstNotNullOfOrNull { it.str("name") }
    }

    private suspend fun tvdbEpisodes(
        settings: AioMetadataSettings,
        tvdbId: Int,
        series: JsonObject,
        videoBase: String,
        ids: AioIds,
        art: AioArtSet,
    ): List<JsonObject> {
        val language = settings.tvdbLanguage()
        val order = settings.episodeOrderFor(tvdbId)
        var episodes = if (order.readsBySeason) emptyList() else tvdbEpisodesByType(settings, tvdbId, order.apiValue, language)
        var episodesOrder = order
        if (episodes.isEmpty() && order != AioTvdbSeasonType.OFFICIAL && order != AioTvdbSeasonType.DEFAULT) {
            episodes = tvdbEpisodesFromSeasons(settings, series, order.apiValue)
        }
        if (episodes.isEmpty() && order != AioTvdbSeasonType.OFFICIAL) {
            episodes = tvdbEpisodesByType(settings, tvdbId, AioTvdbSeasonType.OFFICIAL.apiValue, language)
            episodesOrder = AioTvdbSeasonType.OFFICIAL
        }
        val seasonPosters = tvdbSeasonPosters(series, episodesOrder)
        if (seasonPosters.isNotEmpty()) {
            episodes = episodes.map { episode ->
                val poster = episode.int("seasonNumber")?.let(seasonPosters::get) ?: return@map episode
                JsonObject(episode + (SEASON_POSTER_TAG to JsonPrimitive(poster)))
            }
        }
        episodes = normalizeTvdbYearSeasons(episodes, settings.seasonNumberingFor(tvdbId))
        val today = aioToday()
        return episodes.mapNotNull { episode ->
            val season = episode.int("seasonNumber") ?: return@mapNotNull null
            val number = episode.int("number") ?: return@mapNotNull null
            val aired = episode.str("aired")
            val available = aired != null && aired <= today
            val still = episode.str("image")?.tvdbImageUrl()
            val thumbnail = if (settings.blurThumbs || !available) art.background ?: still else still ?: art.background
            buildJsonObject {
                put("id", "$videoBase:$season:$number")
                put("title", episode.str("name") ?: "Episode $number")
                put("season", season)
                put("episode", number)
                put("number", number)
                aired?.let { put("released", it.toIsoDate()) }
                put("available", available)
                episode.str("overview")?.let { put("overview", it) }
                AioArt.episodeThumbnail(settings, "series", ids, season, number, thumbnail)?.let { put("thumbnail", it) }
                episode.int("runtime")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
                episode.str(SEASON_POSTER_TAG)?.let { put("seasonPoster", it) }
            }
        }.sortedWith(compareBy({ it.int("season") ?: 0 }, { it.int("episode") ?: 0 }))
    }

    /**
     * TVDB's season artwork by season number, from the seasons of the episode order in use
     * (the aired order when that order has none).
     */
    private fun tvdbSeasonPosters(series: JsonObject, order: AioTvdbSeasonType): Map<Int, String> {
        fun postersOf(type: String): Map<Int, String> = series.objects("seasons")
            .filter { it.obj("type")?.str("type") == type }
            .mapNotNull { season ->
                val number = season.int("number") ?: return@mapNotNull null
                season.str("image")?.takeIf { it.isNotBlank() }?.let { number to it.tvdbImageUrl() }
            }.toMap()
        return postersOf(order.apiValue).ifEmpty { postersOf(AioTvdbSeasonType.OFFICIAL.apiValue) }
    }

    private suspend fun tvdbEpisodesByType(settings: AioMetadataSettings, tvdbId: Int, seasonType: String, language: String): List<JsonObject> {
        val episodes = mutableListOf<JsonObject>()
        var page = 0
        while (page < TVDB_PAGE_LIMIT) {
            val response = AioHttp.tvdbOrNull(settings, "/series/$tvdbId/episodes/$seasonType/$language?page=$page")
                ?: if (page == 0) AioHttp.tvdbOrNull(settings, "/series/$tvdbId/episodes/$seasonType?page=$page") ?: break else break
            episodes += response.obj("data")?.objects("episodes").orEmpty()
            if (response.obj("links")?.str("next").isNullOrBlank()) break
            page++
        }
        return episodes
    }

    /** Episodes of an order that only TVDB's seasons hold, numbered as those seasons number them. */
    private suspend fun tvdbEpisodesFromSeasons(settings: AioMetadataSettings, series: JsonObject, seasonType: String): List<JsonObject> {
        val seasons = series.objects("seasons").filter { it.obj("type")?.str("type") == seasonType }
        if (seasons.isEmpty()) return emptyList()
        val gate = Semaphore(4)
        val details = coroutineScope {
            seasons.map { season ->
                async {
                    val id = season.int("id") ?: return@async null
                    gate.withPermit { AioHttp.tvdbOrNull(settings, "/seasons/$id/extended")?.obj("data") }
                }
            }.awaitAll()
        }
        return seasons.flatMapIndexed { index, season ->
            val number = season.int("number") ?: return@flatMapIndexed emptyList()
            details[index]?.objects("episodes").orEmpty().map { episode ->
                JsonObject(episode + ("seasonNumber" to JsonPrimitive(number)))
            }
        }.sortedWith(compareBy({ it.int("seasonNumber") ?: 0 }, { it.int("number") ?: 0 }))
    }

    /** Numbers year seasons (S2014, S2015…) 1, 2, 3… unless the show keeps TVDB's years. */
    internal fun normalizeTvdbYearSeasons(episodes: List<JsonObject>, numbering: AioSeasonNumbering): List<JsonObject> {
        if (numbering == AioSeasonNumbering.YEARS) return episodes
        val seasons = episodes.mapNotNull { it.int("seasonNumber") }.toSortedSet()
        if (seasons.none { it > 1900 }) return episodes
        val renumbered = seasons.filter { it != 0 }.withIndex().associate { (index, season) -> season to index + 1 }
        return episodes.map { episode ->
            val season = episode.int("seasonNumber") ?: return@map episode
            val number = renumbered[season] ?: return@map episode
            JsonObject(episode + ("seasonNumber" to JsonPrimitive(number)))
        }
    }

    private fun JsonObjectBuilder.putTvdbCredits(settings: AioMetadataSettings, data: JsonObject, certification: String?) {
        val characters = data.objects("characters")
        val actors = characters.filter { it.str("peopleType") == "Actor" || it.int("type") == 3 }
            .sortedBy { it.int("sort") ?: Int.MAX_VALUE }
            .take(settings.castCount.coerceAtLeast(0))
        val directors = characters.filter { it.str("peopleType") == "Director" || it.int("type") == 1 }.mapNotNull { it.str("personName") }.distinct()
        val writers = characters.filter { it.str("peopleType") == "Writer" || it.int("type") == 2 }.mapNotNull { it.str("personName") }.distinct()
        putStrings("cast", actors.mapNotNull { it.str("personName") })
        putStrings("director", directors)
        putStrings("writer", writers)
        putJsonObject("app_extras") {
            // The apps read the age rating from here, as on the TMDB metas.
            certification?.let { put("certification", it) }
            putJsonArray("cast") {
                actors.forEach { actor ->
                    val personName = actor.str("personName") ?: return@forEach
                    addJsonObject {
                        put("name", personName)
                        actor.str("name")?.let { put("character", it) }
                        (actor.str("personImgURL") ?: actor.str("image"))?.let { put("photo", it.tvdbImageUrl()) }
                    }
                }
            }
        }
    }

    private fun JsonObjectBuilder.putTvdbTrailers(data: JsonObject) {
        val trailers = data.objects("trailers").mapNotNull { trailer ->
            val url = trailer.str("url") ?: return@mapNotNull null
            val key = Regex("(?:v=|youtu\\.be/)([\\w-]{11})").find(url)?.groupValues?.get(1) ?: return@mapNotNull null
            key to (trailer.str("name") ?: "Trailer")
        }
        if (trailers.isEmpty()) return
        putJsonArray("trailers") {
            trailers.forEach { (key, name) ->
                addJsonObject {
                    put("source", key)
                    put("type", "Trailer")
                    put("name", name)
                }
            }
        }
    }

    // endregion

    // region TVmaze

    private suspend fun tvmazeSeriesById(settings: AioMetadataSettings, id: String, kind: AioContentKind, includeVideos: Boolean): JsonObject? {
        val lookup = when {
            id.startsWith("tt") -> "${AioHttp.TVMAZE_BASE}/lookup/shows?imdb=${id.substringBefore(':')}"
            id.startsWith("tvdb:") -> "${AioHttp.TVMAZE_BASE}/lookup/shows?thetvdb=${id.idNumber("tvdb:")}"
            id.startsWith("tvmaze:") -> null
            id.startsWith("tmdb:") -> {
                val external = AioHttp.tmdb(settings, "/tv/${id.idNumber("tmdb:")}/external_ids")
                external.str("imdb_id")?.let { "${AioHttp.TVMAZE_BASE}/lookup/shows?imdb=$it" }
                    ?: external.int("tvdb_id")?.let { "${AioHttp.TVMAZE_BASE}/lookup/shows?thetvdb=$it" }
                    ?: return null
            }
            else -> return null
        }
        val showId = if (lookup == null) id.idNumber("tvmaze:") else (AioHttp.getOrNull(lookup) as? JsonObject)?.int("id") ?: return null
        return tvmazeSeries(settings, showId, kind, includeVideos)
    }

    suspend fun tvmazeSeries(settings: AioMetadataSettings, showId: Int, kind: AioContentKind, includeVideos: Boolean): JsonObject? {
        val show = AioHttp.getOrNull("${AioHttp.TVMAZE_BASE}/shows/$showId?embed[]=episodes&embed[]=cast&embed[]=crew&embed[]=seasons") as? JsonObject
            ?: return null
        val externals = show.obj("externals")
        val imdbId = externals?.str("imdb")
        val tvdbId = externals?.int("thetvdb")
        val ids = AioIds(id = imdbId ?: tvdbId?.let { "tvdb:$it" } ?: "tvmaze:$showId", imdbId = imdbId, tvdbId = tvdbId)
        val providerArt = AioArtSet(
            poster = show.obj("image")?.let { it.str("original") ?: it.str("medium") },
            background = show.obj("image")?.str("original"),
        )
        val art = AioArt.applyPatterns(settings, "series", ids, AioArt.resolve(settings, kind, false, ids, providerArt))
        val status = show.str("status")
        val ongoing = status == "Running" || status == "In Development" || status == "To Be Determined"
        val videoBase = imdbId ?: tvdbId?.let { "tvdb:$it" } ?: "tvmaze:$showId"
        val embedded = show.obj("_embedded")
        val cast = embedded?.objects("cast").orEmpty().take(settings.castCount.coerceAtLeast(0))
        val crew = embedded?.objects("crew").orEmpty()
        val seasonPosters = embedded?.objects("seasons").orEmpty().mapNotNull { season ->
            val number = season.int("number") ?: return@mapNotNull null
            season.obj("image")?.let { it.str("original") ?: it.str("medium") }?.let { number to it }
        }.toMap()
        val imdbRating = imdbRating(imdbId, "series")
        val today = aioToday()
        return buildJsonObject {
            put("id", ids.id)
            put("type", "series")
            put("_metaProvider", "tvmaze")
            put("name", show.str("name") ?: "tvmaze:$showId")
            imdbId?.let { put("imdb_id", it) }
            tvdbId?.let { put("tvdb_id", it.toString()) }
            put("description", describe(settings, show.str("summary")?.stripHtml(), "TVmaze", null))
            putArt(art)
            putStrings("genres", show.strings("genres"))
            val premiered = show.str("premiered")
            premiered?.let {
                put("year", it.take(4))
                put("released", it.toIsoDate())
            }
            put("releaseInfo", buildReleaseInfo(premiered, show.str("ended"), ongoing))
            status?.let { put("status", it) }
            (show.int("averageRuntime") ?: show.int("runtime"))?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            (show.obj("network") ?: show.obj("webChannel"))?.obj("country")?.str("name")?.let { put("country", it) }
            show.str("officialSite")?.let { put("website", it) }
            (imdbRating ?: show.obj("rating")?.double("average")?.oneDecimal())?.let { put("imdbRating", it) }
            putStrings("cast", cast.mapNotNull { it.obj("person")?.str("name") })
            putStrings("director", crew.filter { it.str("type")?.contains("Director") == true }.mapNotNull { it.obj("person")?.str("name") }.distinct())
            putStrings("writer", crew.filter { it.str("type") in setOf("Creator", "Writer", "Developer") }.mapNotNull { it.obj("person")?.str("name") }.distinct())
            if (includeVideos) {
                putJsonArray("videos") {
                    embedded?.objects("episodes").orEmpty().forEach { episode ->
                        val season = episode.int("season") ?: return@forEach
                        val number = episode.int("number") ?: return@forEach
                        val airdate = episode.str("airdate")
                        val available = airdate != null && airdate <= today
                        val still = episode.obj("image")?.let { it.str("original") ?: it.str("medium") }
                        val thumbnail = if (settings.blurThumbs || !available) art.background ?: still else still ?: art.background
                        addJsonObject {
                            put("id", "$videoBase:$season:$number")
                            put("title", episode.str("name") ?: "Episode $number")
                            put("season", season)
                            put("episode", number)
                            put("number", number)
                            (episode.str("airstamp") ?: airdate?.toIsoDate())?.let { put("released", it) }
                            put("available", available)
                            episode.str("summary")?.stripHtml()?.let { put("overview", it) }
                            AioArt.episodeThumbnail(settings, "series", ids, season, number, thumbnail)?.let { put("thumbnail", it) }
                            episode.int("runtime")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
                            seasonPosters[season]?.let { put("seasonPoster", it) }
                        }
                    }
                }
            }
            putJsonObject("behaviorHints") { put("hasScheduledVideos", ongoing) }
            putJsonObject("app_extras") {
                putJsonArray("cast") {
                    cast.forEach { member ->
                        val person = member.obj("person") ?: return@forEach
                        addJsonObject {
                            put("name", person.str("name") ?: return@addJsonObject)
                            member.obj("character")?.str("name")?.let { put("character", it) }
                            person.obj("image")?.str("medium")?.let { put("photo", it) }
                        }
                    }
                }
            }
        }
    }

    // endregion

    // region IMDb (Cinemeta)

    private suspend fun imdbMeta(settings: AioMetadataSettings, type: String, id: String, kind: AioContentKind): JsonObject? {
        val imdbId = when {
            id.startsWith("tt") -> id.substringBefore(':')
            id.startsWith("tmdb:") -> {
                val tmdbId = id.idNumber("tmdb:")
                AioHttp.tmdb(settings, if (type == "movie") "/movie/$tmdbId/external_ids" else "/tv/$tmdbId/external_ids").str("imdb_id")
            }
            else -> null
        } ?: return null
        val meta = AioHttp.cinemeta(type, imdbId) ?: return null
        val ids = AioIds(id = imdbId, imdbId = imdbId, tmdbId = meta.int("moviedb_id"), tvdbId = meta.int("tvdb_id"))
        val providerArt = AioArtSet(poster = meta.str("poster"), background = meta.str("background"), logo = meta.str("logo"))
        val art = AioArt.applyPatterns(settings, type, ids, AioArt.resolve(settings, kind, type == "movie", ids, providerArt))
        return JsonObject(
            meta.toMutableMap().apply {
                put("id", kotlinx.serialization.json.JsonPrimitive(imdbId))
                put("_metaProvider", kotlinx.serialization.json.JsonPrimitive("imdb"))
                put("description", kotlinx.serialization.json.JsonPrimitive(describe(settings, meta.str("description"), "IMDB", null)))
                art.poster?.let { put("poster", kotlinx.serialization.json.JsonPrimitive(it)) }
                art.background?.let { put("background", kotlinx.serialization.json.JsonPrimitive(it)) }
                art.logo?.let { put("logo", kotlinx.serialization.json.JsonPrimitive(it)) }
                if (type == "series") {
                    meta.arr("videos")?.let { videos ->
                        put(
                            "videos",
                            JsonArray(
                                videos.objects().map { video ->
                                    val season = video.int("season")
                                    val episode = video.int("episode") ?: video.int("number")
                                    if (season == null || episode == null) return@map video
                                    val thumb = if (settings.blurThumbs) art.background else video.str("thumbnail")
                                    val resolved = AioArt.episodeThumbnail(settings, type, ids, season, episode, thumb)
                                    JsonObject(video.toMutableMap().apply { resolved?.let { put("thumbnail", kotlinx.serialization.json.JsonPrimitive(it)) } })
                                },
                            ),
                        )
                    }
                }
            },
        )
    }

    private suspend fun imdbRating(imdbId: String?, type: String): String? {
        if (imdbId == null) return null
        return AioHttp.cinemeta(type, imdbId)?.str("imdbRating")?.takeIf { it != "N/A" }
    }

    // endregion

    // region Anime

    private suspend fun animeIds(id: String): AioIds? {
        val (source, number) = when {
            id.startsWith("mal:") -> "myanimelist" to id.idNumber("mal:")
            id.startsWith("kitsu:") -> "kitsu" to id.idNumber("kitsu:")
            id.startsWith("anilist:") -> "anilist" to id.idNumber("anilist:")
            id.startsWith("anidb:") -> "anidb" to id.idNumber("anidb:")
            else -> return null
        }
        val mapped = AioIds.fromArm(AioHttp.armIds(source, number))
        val own = when (source) {
            "myanimelist" -> AioIds(malId = number)
            "kitsu" -> AioIds(kitsuId = number)
            "anilist" -> AioIds(anilistId = number)
            else -> AioIds(anidbId = number)
        }
        return own.merge(mapped)
    }

    suspend fun animeMeta(
        settings: AioMetadataSettings,
        id: String,
        type: String,
        includeVideos: Boolean,
        requestedId: String = id,
    ): JsonObject? {
        val ids = (animeIds(id) ?: AioIds()).copy(id = requestedId)
        val isMovieHint = type == "movie"
        val provider = if (settings.animeProvider == AioAnimeProvider.OFF) AioAnimeProvider.MAL else settings.animeProvider
        val attempts: List<MetaStep> = when (provider) {
            AioAnimeProvider.MAL -> listOf<MetaStep>({ ids.malId?.let { malMeta(settings, it, ids, requestedId, includeVideos) } })
            AioAnimeProvider.KITSU -> listOf<MetaStep>(
                { ids.kitsuId?.let { kitsuMeta(settings, it, ids, requestedId, includeVideos) } },
                { ids.malId?.let { malMeta(settings, it, ids, requestedId, includeVideos) } },
            )
            AioAnimeProvider.TMDB -> listOf<MetaStep>(
                {
                    ids.tmdbId?.let {
                        if (isMovieHint) tmdbMovie(settings, it, requestedId, AioContentKind.ANIME, ids)
                        else tmdbSeries(settings, it, requestedId, AioContentKind.ANIME, ids, includeVideos)
                    }
                },
                { ids.malId?.let { malMeta(settings, it, ids, requestedId, includeVideos) } },
            )
            AioAnimeProvider.TVDB -> listOf<MetaStep>(
                { ids.tvdbId?.takeIf { !isMovieHint && settings.tvdbApiKey.isNotBlank() }?.let { tvdbSeries(settings, it, requestedId, AioContentKind.ANIME, ids, includeVideos) } },
                { ids.malId?.let { malMeta(settings, it, ids, requestedId, includeVideos) } },
            )
            AioAnimeProvider.IMDB -> listOf<MetaStep>(
                { ids.imdbId?.let { imdbMeta(settings, if (isMovieHint) "movie" else "series", it, AioContentKind.ANIME) } },
                { ids.malId?.let { malMeta(settings, it, ids, requestedId, includeVideos) } },
            )
            AioAnimeProvider.OFF -> emptyList()
        }
        var lastError: Throwable? = null
        for (attempt in attempts) {
            try {
                attempt()?.let { return it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
            }
        }
        lastError?.let { throw it }
        return null
    }

    private suspend fun malMeta(settings: AioMetadataSettings, malId: Int, known: AioIds, requestedId: String, includeVideos: Boolean): JsonObject {
        val anime = AioHttp.jikan("/anime/$malId/full").obj("data") ?: error("MyAnimeList has no anime $malId")
        val ids = known.merge(AioIds(malId = malId))
        val stremioType = malStremioType(anime)
        val isMovie = stremioType == "movie"
        val malPoster = anime.malPoster()
        val providerArt = AioArtSet(poster = malPoster, background = malPoster)
        val art = AioArt.applyPatterns(
            settings,
            stremioType,
            ids,
            AioArt.resolve(settings, AioContentKind.ANIME, isMovie, ids, providerArt),
        )
        val certification = malRatingToCertification(anime.str("rating"))
        val genres = (anime.objects("genres") + anime.objects("themes") + anime.objects("demographics"))
            .mapNotNull { it.str("name") }.distinct()
        val studios = anime.objects("studios").mapNotNull { it.str("name") }
        val name = malTitle(settings, anime) ?: requestedId
        val aired = anime.obj("aired")
        val airing = anime.bool("airing") == true
        val videos = if (!isMovie && includeVideos) malEpisodes(settings, anime, malId, ids, art) else null
        return buildJsonObject {
            put("id", requestedId)
            put("type", stremioType)
            put("_metaProvider", "mal")
            put("_malId", malId)
            put("name", name)
            ids.imdbId?.let { put("imdb_id", it) }
            ids.kitsuId?.let { put("kitsu_id", it.toString()) }
            put("mal_id", malId.toString())
            ids.tvdbId?.let { put("tvdb_id", it.toString()) }
            ids.tmdbId?.let { put("moviedb_id", it) }
            put("description", describe(settings, anime.str("synopsis"), "MAL", certification ?: anime.str("rating")?.substringBefore(" - ")))
            putArt(art)
            putStrings("genres", genres)
            val from = aired?.str("from")?.take(10)
            val to = aired?.str("to")?.take(10)
            from?.let {
                put("year", it.take(4))
                put("released", it.toIsoDate())
            }
            put("releaseInfo", if (isMovie) from?.take(4).orEmpty() else buildReleaseInfo(from, to, airing))
            anime.str("status")?.let { put("status", it) }
            anime.str("duration")?.let { duration ->
                val hours = Regex("(\\d+) hr").find(duration)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                val minutes = Regex("(\\d+) min").find(duration)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                (hours * 60 + minutes).takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            }
            anime.double("score")?.let { put("imdbRating", it.oneDecimal()) }
            certification?.let { put("certification", it) }
            putStrings("director", studios)
            anime.obj("trailer")?.str("youtube_id")?.let { key ->
                putJsonArray("trailers") {
                    addJsonObject {
                        put("source", key)
                        put("type", "Trailer")
                        put("name", "Trailer")
                    }
                }
            }
            videos?.let { put("videos", JsonArray(it)) }
            putJsonObject("behaviorHints") {
                if (isMovie) put("defaultVideoId", animeVideoBase(settings, ids, requestedId, movie = true))
                put("hasScheduledVideos", airing)
            }
            putJsonObject("app_extras") {
                certification?.let { put("certification", it) }
                putJsonArray("studios") { studios.forEach { add(it) } }
            }
        }
    }

    /** The id episodes carry, as the anime id provider asks. */
    private fun animeVideoBase(settings: AioMetadataSettings, ids: AioIds, requestedId: String, movie: Boolean): String = when (settings.animeIdProvider) {
        AioAnimeIdProvider.IMDB, AioAnimeIdProvider.RETAIN -> ids.imdbId ?: ids.kitsuId?.let { "kitsu:$it" } ?: requestedId
        AioAnimeIdProvider.KITSU -> ids.kitsuId?.let { "kitsu:$it" } ?: ids.malId?.let { "mal:$it" } ?: requestedId
        AioAnimeIdProvider.MAL -> ids.malId?.let { "mal:$it" } ?: requestedId
    }.let { if (movie) it else it }

    private suspend fun malEpisodes(settings: AioMetadataSettings, anime: JsonObject, malId: Int, ids: AioIds, art: AioArtSet): List<JsonObject> {
        val episodes = mutableListOf<JsonObject>()
        var page = 1
        while (page <= JIKAN_EPISODE_PAGES) {
            val response = try {
                AioHttp.jikan("/anime/$malId/episodes?page=$page")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                break
            }
            episodes += response.objects("data")
            if (response.obj("pagination")?.bool("has_next_page") != true) break
            page++
        }
        val byNumber = episodes.mapNotNull { episode -> episode.int("mal_id")?.let { it to episode } }.toMap()
        val count = maxOf(anime.int("episodes") ?: 0, byNumber.keys.maxOrNull() ?: 0)
        val mapping = AioHttp.armIds("myanimelist", malId)
        val imdbSeason = mapping?.int("thetvdb-season") ?: mapping?.int("themoviedb-season") ?: 1
        val today = aioToday()
        val airing = anime.bool("airing") == true
        return (1..count).mapNotNull { number ->
            val episode = byNumber[number]
            if (settings.malSkipFiller && episode?.bool("filler") == true) return@mapNotNull null
            if (settings.malSkipRecap && episode?.bool("recap") == true) return@mapNotNull null
            val aired = episode?.str("aired")
            val available = if (aired != null) aired.take(10) <= today else !airing
            val videoId = when (settings.animeIdProvider) {
                AioAnimeIdProvider.IMDB, AioAnimeIdProvider.RETAIN -> ids.imdbId?.let { "$it:$imdbSeason:$number" }
                    ?: ids.kitsuId?.let { "kitsu:$it:$number" } ?: "mal:$malId:$number"
                AioAnimeIdProvider.KITSU -> ids.kitsuId?.let { "kitsu:$it:$number" } ?: "mal:$malId:$number"
                AioAnimeIdProvider.MAL -> "mal:$malId:$number"
            }
            val season = if (settings.animeIdProvider == AioAnimeIdProvider.IMDB && ids.imdbId != null) imdbSeason else 1
            buildJsonObject {
                put("id", videoId)
                put("title", episode?.str("title") ?: "Episode $number")
                put("season", season)
                put("episode", number)
                put("number", number)
                aired?.let { put("released", it) }
                put("available", available)
                AioArt.episodeThumbnail(settings, "series", ids, season, number, art.background)?.let { put("thumbnail", it) }
                episode?.double("score")?.let { put("rating", it.oneDecimal()) }
                if (episode?.bool("filler") == true) put("filler", true)
                if (episode?.bool("recap") == true) put("recap", true)
            }
        }
    }

    private suspend fun kitsuMeta(settings: AioMetadataSettings, kitsuId: Int, known: AioIds, requestedId: String, includeVideos: Boolean): JsonObject {
        val data = AioHttp.kitsu("/anime/$kitsuId").obj("data") ?: error("Kitsu has no anime $kitsuId")
        val attributes = data.obj("attributes") ?: error("Kitsu anime $kitsuId has no attributes")
        val ids = known.merge(AioIds(kitsuId = kitsuId))
        val isMovie = attributes.str("subtype") == "movie"
        val stremioType = if (isMovie) "movie" else "series"
        val providerArt = AioArtSet(
            poster = attributes.obj("posterImage")?.let { it.str("original") ?: it.str("large") },
            background = attributes.obj("coverImage")?.let { it.str("original") ?: it.str("large") },
        )
        val art = AioArt.applyPatterns(settings, stremioType, ids, AioArt.resolve(settings, AioContentKind.ANIME, isMovie, ids, providerArt))
        val certification = attributes.str("ageRating")?.let { rating ->
            when (rating) {
                "G" -> "G"
                "PG" -> "PG"
                "R" -> "R"
                "R18" -> "NC-17"
                else -> null
            }
        }
        val genres = (AioHttp.getOrNull("${AioHttp.KITSU_BASE}/anime/$kitsuId/categories?page[limit]=20") as? JsonObject)
            ?.objects("data")?.mapNotNull { it.obj("attributes")?.str("title") }.orEmpty()
        val start = attributes.str("startDate")
        val end = attributes.str("endDate")
        val ongoing = attributes.str("status") == "current"
        val videos = if (!isMovie && includeVideos) kitsuEpisodes(settings, kitsuId, attributes, ids, art) else null
        return buildJsonObject {
            put("id", requestedId)
            put("type", stremioType)
            put("_metaProvider", "kitsu")
            put("_kitsuId", kitsuId)
            put("name", kitsuTitle(settings, attributes) ?: requestedId)
            ids.imdbId?.let { put("imdb_id", it) }
            put("kitsu_id", kitsuId.toString())
            ids.malId?.let { put("mal_id", it.toString()) }
            put("description", describe(settings, attributes.str("synopsis"), "KITSU", certification))
            putArt(art)
            putStrings("genres", genres)
            start?.let {
                put("year", it.take(4))
                put("released", it.toIsoDate())
            }
            put("releaseInfo", if (isMovie) start?.take(4).orEmpty() else buildReleaseInfo(start, end, ongoing))
            attributes.str("status")?.let { put("status", it) }
            attributes.int("episodeLength")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            attributes.double("averageRating")?.let { put("imdbRating", (it / 10).oneDecimal()) }
            certification?.let { put("certification", it) }
            attributes.str("youtubeVideoId")?.let { key ->
                putJsonArray("trailers") {
                    addJsonObject {
                        put("source", key)
                        put("type", "Trailer")
                        put("name", "Trailer")
                    }
                }
            }
            videos?.let { put("videos", JsonArray(it)) }
            putJsonObject("behaviorHints") {
                if (isMovie) put("defaultVideoId", animeVideoBase(settings, ids, requestedId, movie = true))
                put("hasScheduledVideos", ongoing)
            }
        }
    }

    private suspend fun kitsuEpisodes(settings: AioMetadataSettings, kitsuId: Int, attributes: JsonObject, ids: AioIds, art: AioArtSet): List<JsonObject> {
        val episodes = mutableListOf<JsonObject>()
        var offset = 0
        while (offset < 2_000) {
            val response = AioHttp.getOrNull("${AioHttp.KITSU_BASE}/anime/$kitsuId/episodes?page[limit]=20&page[offset]=$offset&sort=number") as? JsonObject
                ?: break
            val page = response.objects("data")
            episodes += page
            if (page.size < 20 || response.obj("links")?.str("next") == null) break
            offset += 20
        }
        val byNumber = episodes.mapNotNull { episode -> episode.obj("attributes")?.let { a -> a.int("number")?.let { it to a } } }.toMap()
        val count = maxOf(attributes.int("episodeCount") ?: 0, byNumber.keys.maxOrNull() ?: 0)
        val today = aioToday()
        val mapping = ids.malId?.let { AioHttp.armIds("myanimelist", it) }
        val imdbSeason = mapping?.int("thetvdb-season") ?: mapping?.int("themoviedb-season") ?: 1
        return (1..count).map { number ->
            val episode = byNumber[number]
            val aired = episode?.str("airdate")
            val videoId = when (settings.animeIdProvider) {
                AioAnimeIdProvider.IMDB, AioAnimeIdProvider.RETAIN -> ids.imdbId?.let { "$it:$imdbSeason:$number" } ?: "kitsu:$kitsuId:$number"
                AioAnimeIdProvider.KITSU -> "kitsu:$kitsuId:$number"
                AioAnimeIdProvider.MAL -> ids.malId?.let { "mal:$it:$number" } ?: "kitsu:$kitsuId:$number"
            }
            val season = if (settings.animeIdProvider == AioAnimeIdProvider.IMDB && ids.imdbId != null) imdbSeason else 1
            val still = episode?.obj("thumbnail")?.str("original")
            val available = aired != null && aired <= today
            val thumbnail = if (settings.blurThumbs || !available) art.background ?: still else still ?: art.background
            buildJsonObject {
                put("id", videoId)
                put("title", episode?.obj("titles")?.let { it.str("en") ?: it.str("en_us") ?: it.str("en_jp") } ?: episode?.str("canonicalTitle") ?: "Episode $number")
                put("season", season)
                put("episode", number)
                put("number", number)
                aired?.let { put("released", it.toIsoDate()) }
                put("available", available)
                episode?.str("synopsis")?.let { put("overview", it) }
                AioArt.episodeThumbnail(settings, "series", ids, season, number, thumbnail)?.let { put("thumbnail", it) }
                episode?.int("length")?.takeIf { it > 0 }?.let { put("runtime", formatRuntime(it)) }
            }
        }
    }

    // endregion

    // region Shared parts

    /** A tt or TMDB request without an IMDb id answers with the TMDB id; anime and TVDB ids are kept. */
    private fun fallbackId(requestedId: String, tmdbId: String): String =
        if (requestedId.startsWith("tt") || requestedId.startsWith("tmdb:")) tmdbId else requestedId

    fun malStremioType(anime: JsonObject): String = if (anime.str("type") == "Movie") "movie" else "series"

    /** English title when the language is English, else the localized one Jikan has, else the romaji title. */
    fun malTitle(settings: AioMetadataSettings, anime: JsonObject): String? {
        val lang = settings.lang2()
        val titles = anime.objects("titles")
        val localized = when (lang) {
            "en" -> anime.str("title_english")
            "ja" -> anime.str("title_japanese")
            else -> titles.firstOrNull { it.str("type").equals(languageNameOf(lang), ignoreCase = true) }?.str("title")
        }
        return localized ?: anime.str("title_english") ?: anime.str("title")
    }

    private fun languageNameOf(lang2: String): String = when (lang2) {
        "de" -> "German"
        "fr" -> "French"
        "es" -> "Spanish"
        "it" -> "Italian"
        "pt" -> "Portuguese"
        else -> "English"
    }

    /** AIOMetadata's getKitsuLocalizedTitle: the most specific locale first. */
    fun kitsuTitle(settings: AioMetadataSettings, attributes: JsonObject): String? {
        val titles = attributes.obj("titles")
        val normalized = settings.language.lowercase().replace('-', '_')
        val base = normalized.substringBefore('_')
        val candidates = listOf(normalized, base, "${base}_us", "${base}_jp", "en", "en_us", "en_jp")
        return candidates.firstNotNullOfOrNull { titles?.str(it) } ?: attributes.str("canonicalTitle")
    }

    fun malRatingToCertification(rating: String?): String? {
        val prefix = rating?.substringBefore(" - ")?.trim()?.uppercase() ?: return null
        return when (prefix) {
            "G" -> "G"
            "PG" -> "PG"
            "PG-13" -> "PG-13"
            "R", "R - 17+" -> "R"
            "R+", "RX" -> "NC-17"
            else -> null
        }
    }

    fun buildReleaseInfo(first: String?, last: String?, ongoing: Boolean): String {
        if (first.isNullOrBlank()) return ""
        val firstYear = first.take(4)
        if (ongoing || last.isNullOrBlank()) return "$firstYear-"
        val lastYear = last.take(4)
        return if (firstYear == lastYear) firstYear else "$firstYear-$lastYear"
    }

    private fun formatRuntime(minutes: Int): String {
        val hours = minutes / 60
        val rest = minutes % 60
        return when {
            hours == 0 -> "${rest}min"
            rest == 0 -> "${hours}h"
            else -> "${hours}h${rest}min"
        }
    }

    fun describe(settings: AioMetadataSettings, overview: String?, provider: String, certification: String?): String {
        var text = overview.orEmpty().trim()
        if (settings.displayAgeRating && !certification.isNullOrBlank()) {
            text = if (text.isEmpty()) "[$certification]" else "[$certification] $text"
        }
        if (settings.showMetaProviderAttribution) {
            text = if (text.isEmpty()) "[Meta provided by $provider]" else "$text\n\n[Meta provided by $provider]"
        }
        return text
    }

    private fun JsonObjectBuilder.putArt(art: AioArtSet) {
        art.poster?.let { put("poster", it) }
        put("posterShape", "poster")
        art.background?.let { put("background", it) }
        art.landscapePoster?.let { put("landscapePoster", it) }
        art.logo?.let { put("logo", it) }
    }

    private fun castOf(settings: AioMetadataSettings, credits: JsonObject?): List<JsonObject> =
        credits?.objects("cast").orEmpty().take(settings.castCount.coerceAtLeast(0))

    private fun directorsOf(credits: JsonObject?, creators: List<String> = emptyList()): List<String> =
        (creators + credits?.objects("crew").orEmpty().filter { it.str("job") == "Director" }.mapNotNull { it.str("name") }).distinct()

    private fun writersOf(credits: JsonObject?): List<String> =
        credits?.objects("crew").orEmpty().filter { it.str("department") == "Writing" }.mapNotNull { it.str("name") }.distinct()

    private fun JsonObjectBuilder.putCredits(settings: AioMetadataSettings, credits: JsonObject?, creators: List<String>) {
        putStrings("cast", castOf(settings, credits).mapNotNull { it.str("name") })
        putStrings("director", directorsOf(credits, creators))
        putStrings("writer", (creators + writersOf(credits)).distinct())
    }

    private fun JsonObjectBuilder.putCreditExtras(settings: AioMetadataSettings, credits: JsonObject?) {
        fun person(member: JsonObject, character: String?): JsonObject? {
            val name = member.str("name") ?: return null
            return buildJsonObject {
                put("name", name)
                put("character", character ?: name)
                member.str("profile_path")?.let { put("photo", "https://image.tmdb.org/t/p/w276_and_h350_face$it") }
                member.int("id")?.let { put("tmdbId", it) }
            }
        }
        val crew = credits?.objects("crew").orEmpty()
        put("cast", JsonArray(castOf(settings, credits).mapNotNull { person(it, it.str("character")) }))
        put("directors", JsonArray(crew.filter { it.str("job") == "Director" }.mapNotNull { person(it, null) }))
        put("writers", JsonArray(crew.filter { it.str("job") == "Writer" }.mapNotNull { person(it, null) }))
    }

    /** User language first, then English, then everything, as AIOMetadata picks trailers. */
    private fun JsonObjectBuilder.putTrailers(settings: AioMetadataSettings, videos: JsonObject?) {
        val all = videos?.objects("results").orEmpty()
            .filter { it.str("site") == "YouTube" && it.str("type") == "Trailer" }
        val lang = settings.lang2()
        val chosen = all.filter { it.str("iso_639_1") == lang }.ifEmpty { all.filter { it.str("iso_639_1") == "en" } }.ifEmpty { all }
        if (chosen.isEmpty()) return
        putJsonArray("trailers") {
            chosen.forEach { video ->
                val key = video.str("key") ?: return@forEach
                addJsonObject {
                    put("source", key)
                    put("type", "Trailer")
                    video.str("name")?.let { put("name", it) }
                    video.str("iso_639_1")?.let { put("lang", it) }
                }
            }
        }
    }

    private fun JsonObjectBuilder.putLinks(
        imdbRating: String?,
        imdbId: String?,
        title: String,
        type: String,
        genres: List<String>,
        credits: JsonObject?,
        settings: AioMetadataSettings,
    ) {
        putJsonArray("links") {
            if (imdbId != null) {
                addJsonObject {
                    put("name", imdbRating ?: "N/A")
                    put("category", "imdb")
                    put("url", "https://imdb.com/title/$imdbId")
                }
                addJsonObject {
                    put("name", title)
                    put("category", "share")
                    put("url", "https://www.strem.io/s/${type}/${slug(title)}-${imdbId.removePrefix("tt")}")
                }
            }
            val manifest = "${AioMetadataAddon.BASE_URL}/manifest.json".aioPercentEncode()
            genres.forEach { genre ->
                addJsonObject {
                    put("name", genre)
                    put("category", "Genres")
                    put("url", "stremio:///discover/$manifest/$type/tmdb.top?genre=${genre.aioPercentEncode()}")
                }
            }
            castOf(settings, credits).mapNotNull { it.str("name") }.forEach { name -> addSearchLink(name, "Cast") }
            directorsOf(credits).forEach { name -> addSearchLink(name, "Directors") }
            writersOf(credits).forEach { name -> addSearchLink(name, "Writers") }
        }
    }

    private fun kotlinx.serialization.json.JsonArrayBuilder.addSearchLink(name: String, category: String) {
        addJsonObject {
            put("name", name)
            put("category", category)
            put("url", "stremio:///search?search=${name.aioPercentEncode()}")
        }
    }

    private fun slug(title: String): String =
        title.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    // endregion
}
