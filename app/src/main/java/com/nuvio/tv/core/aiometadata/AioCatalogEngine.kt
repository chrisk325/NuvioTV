package com.nuvio.tv.core.aiometadata

import com.nuvio.tv.BuildConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A title a catalog lists, before its meta preview is built. */
internal data class AioListItem(
    val type: String,
    val tmdbId: Int? = null,
    val imdbId: String? = null,
    val tvdbId: Int? = null,
    val name: String? = null,
    val poster: String? = null,
    val year: String? = null,
)

/** AIOMetadata's getCatalog: every catalog the built-in addon offers. */
internal object AioCatalogEngine {
    /** The page sizes TMDB and Jikan answer with; neither gives more per call. */
    const val TMDB_PAGE_SIZE = 20
    const val JIKAN_PAGE_SIZE = 25

    /** How many of those pages make up one page of a catalog. */
    private const val PROVIDER_PAGES = 2
    private const val TMDB_MAX_PAGE = 500
    const val TVDB_PAGE_SIZE = 40
    const val LIST_PAGE_SIZE = 40

    /** What the manifest says a page holds, for screens that ask by page number (Discover). */
    const val CATALOG_PAGE_SIZE = TMDB_PAGE_SIZE * PROVIDER_PAGES
    const val CUSTOM_LIST_PREFIX = "list."
    private const val PREVIEW_CONCURRENCY = 12

    suspend fun catalog(settings: AioMetadataSettings, type: String, catalogId: String, extras: Map<String, String>): List<JsonObject> {
        val skip = extras["skip"]?.toIntOrNull()?.coerceAtLeast(0) ?: 0
        val genre = extras["genre"]?.trim()?.takeIf { it.isNotEmpty() && !it.equals("none", ignoreCase = true) }
        val search = extras["search"]?.trim()?.takeIf(String::isNotEmpty)
        val metas = when {
            catalogId == AioCatalogs.SEARCH -> search?.let { AioSearchEngine.search(settings, type, it, skip) }.orEmpty()
            catalogId == AioCatalogs.SEARCH_ANIME -> search?.let { AioSearchEngine.animeSearch(settings, it, skip, movies = false) }.orEmpty()
            catalogId == AioCatalogs.SEARCH_ANIME_MOVIE -> search?.let { AioSearchEngine.animeSearch(settings, it, skip, movies = true) }.orEmpty()
            catalogId == AioCatalogs.SEARCH_PEOPLE -> search?.let { AioSearchEngine.peopleSearch(settings, type, it, skip) }.orEmpty()
            catalogId == AioCatalogs.SEARCH_AI -> search?.let { AioSearchEngine.aiSearch(settings, type, it, skip) }.orEmpty()
            catalogId.startsWith(AioStreamingServices.CATALOG_PREFIX) -> streamingCatalog(settings, type, catalogId, genre, skip)
            catalogId.startsWith(CUSTOM_LIST_PREFIX) -> customListCatalog(settings, type, catalogId.removePrefix(CUSTOM_LIST_PREFIX), skip)
            catalogId == "tmdb.trending" -> tmdbTrending(settings, type, genre, skip)
            catalogId == "tvdb.collections" -> tvdbCollections(settings, skip)
            catalogId.startsWith("lumiere.") -> lumiereCatalog(settings, type, catalogId, genre, skip)
            catalogId.startsWith("tmdb.") -> tmdbDiscoverCatalog(settings, type, catalogId, genre, skip)
            catalogId.startsWith("tvdb.") -> tvdbCatalog(settings, type, catalogId, genre, skip)
            catalogId == "tvmaze.schedule" -> tvmazeSchedule(settings, genre, skip)
            catalogId.startsWith("mal.") -> malCatalog(settings, catalogId, genre, skip)
            else -> emptyList()
        }
        val isSearch = catalogId.startsWith("aiom.search")
        return applyCatalogFilters(settings, type, metas, isSearch)
    }

    /**
     * The [PROVIDER_PAGES] TMDB pages from [skip] on, fetched at the same time, as one list. Only the
     * first one has to succeed: titles a later one missed come with the next page of the catalog.
     */
    internal suspend fun tmdbPages(skip: Int, fetch: suspend (page: Int) -> List<JsonObject>): List<JsonObject> {
        val first = skip / TMDB_PAGE_SIZE + 1
        if (first > TMDB_MAX_PAGE) return emptyList()
        return coroutineScope {
            val later = (first + 1 until first + PROVIDER_PAGES).filter { it <= TMDB_MAX_PAGE }.map { page ->
                async {
                    try {
                        fetch(page)
                    } catch (error: CancellationException) {
                        throw error
                    } catch (_: Throwable) {
                        emptyList()
                    }
                }
            }
            fetch(first) + later.awaitAll().flatten()
        }
    }

    /** [tmdbPages] for Jikan, one after the other: its calls are spaced anyway, and it says when a page is the last. */
    private suspend fun jikanPages(skip: Int, path: (page: Int) -> String): List<JsonObject> {
        val first = skip / JIKAN_PAGE_SIZE + 1
        val all = mutableListOf<JsonObject>()
        for (page in first until first + PROVIDER_PAGES) {
            val response = try {
                AioHttp.jikan(path(page))
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (page == first) throw error
                break
            }
            all += response.objects("data")
            if (response.obj("pagination")?.bool("has_next_page") == false) break
        }
        return all
    }

    fun withPrefix(settings: AioMetadataSettings, name: String): String =
        if (settings.showPrefix) "AIOMetadata - $name" else name

    // region TMDB

    private suspend fun genreId(settings: AioMetadataSettings, type: String, genre: String?): String? {
        if (genre == null) return null
        val lists = AioOptions.current(settings)
        val genres = if (type == "movie") lists.tmdbMovieGenres else lists.tmdbSeriesGenres
        return genres.firstOrNull { it.name == genre }?.id
            ?: AioTmdbGenres.idForName(type, genre)?.toString()
    }

    /** AIOMetadata's buildParameters for the discover-based TMDB catalogs. */
    suspend fun discoverParameters(settings: AioMetadataSettings, type: String, catalogId: String, genre: String?, page: Int): Map<String, String?> {
        val media = if (type == "movie") "movie" else "tv"
        val params = linkedMapOf<String, String?>(
            "language" to settings.language,
            "page" to page.toString(),
            "vote_count.gte" to "50",
            "include_adult" to settings.includeAdult.toString(),
        )
        certificationFilter(settings.ageRating, media)?.let { (country, certifications) ->
            params["certification_country"] = country
            params["certification"] = certifications
        }
        when (catalogId) {
            "tmdb.top" -> {
                params["sort_by"] = "primary_release_date.desc"
                genreId(settings, type, genre)?.let { params["with_genres"] = it }
                if (type != "movie") {
                    params["watch_region"] = settings.region()
                    params["with_watch_monetization_types"] = "flatrate|free|ads|rent|buy"
                }
            }
            "tmdb.year" -> {
                val year = genre ?: aioCurrentYear().toString()
                params[if (type == "movie") "primary_release_year" else "first_air_date_year"] = year
                params["sort_by"] = "popularity.desc"
            }
            "tmdb.language" -> {
                val code = genre?.let { name -> AioOptions.current(settings).tmdbLanguages.firstOrNull { it.name == name }?.id?.substringBefore('-') ?: "" }
                    ?: settings.lang2()
                params["with_original_language"] = code
                params["sort_by"] = "popularity.desc"
            }
            "tmdb.top_rated" -> {
                params["sort_by"] = "vote_average.desc"
                params["vote_count.gte"] = "500"
                params["without_genres"] = "99,10755"
                genreId(settings, type, genre)?.let { params["with_genres"] = it }
            }
            "tmdb.airing_today" -> {
                val today = aioToday()
                params["air_date.gte"] = today
                params["air_date.lte"] = today
                params["sort_by"] = "popularity.desc"
                params["with_type"] = "2|3|4"
                params.remove("vote_count.gte")
                genre?.let { params["with_origin_country"] = it.uppercase() }
            }
        }
        if (type == "movie") {
            listOf("air_date.gte", "air_date.lte", "first_air_date.gte", "first_air_date.lte").forEach(params::remove)
        }
        // A watch-provider filter needs a region, as in AIOMetadata's sanitizer.
        if (params["with_watch_providers"] != null && params["watch_region"].isNullOrBlank()) {
            params.remove("with_watch_providers")
            params.remove("with_watch_monetization_types")
        }
        if (params["watch_region"].isNullOrBlank()) params.remove("watch_region")
        return params
    }

    private suspend fun tmdbDiscoverCatalog(settings: AioMetadataSettings, type: String, catalogId: String, genre: String?, skip: Int): List<JsonObject> {
        val media = if (type == "movie") "movie" else "tv"
        val params = discoverParameters(settings, type, catalogId, genre, page = 1)
        var results = tmdbPages(skip) { page ->
            AioHttp.tmdb(settings, "/discover/$media", params + ("page" to page.toString())).objects("results")
        }
        if (catalogId == "tmdb.airing_today") {
            results = results.filter { item ->
                val spam = item.str("poster_path") == null && item.str("backdrop_path") == null &&
                    (item.int("vote_count") ?: 0) == 0 && item.ints("genre_ids").isEmpty()
                !spam
            }
        }
        if (catalogId == "tmdb.top") {
            results = results.sortedByDescending { it.str("release_date") ?: it.str("first_air_date") ?: "" }
        }
        return tmdbPreviews(settings, results.mapNotNull { it.int("id")?.let { id -> AioListItem(type, tmdbId = id) } })
    }

    private suspend fun tmdbTrending(settings: AioMetadataSettings, type: String, window: String?, skip: Int): List<JsonObject> {
        val media = if (type == "movie") "movie" else "tv"
        val timeWindow = if (window.equals("Day", ignoreCase = true)) "day" else "week"
        val results = tmdbPages(skip) { page ->
            AioHttp.tmdb(
                settings,
                "/trending/$media/$timeWindow",
                mapOf("page" to page.toString(), "include_adult" to settings.includeAdult.toString()),
            ).objects("results")
        }
        return tmdbPreviews(settings, results.mapNotNull { it.int("id")?.let { id -> AioListItem(type, tmdbId = id) } })
    }

    private suspend fun streamingCatalog(settings: AioMetadataSettings, type: String, catalogId: String, genre: String?, skip: Int): List<JsonObject> {
        val service = AioStreamingServices.byId(catalogId.removePrefix(AioStreamingServices.CATALOG_PREFIX)) ?: return emptyList()
        val media = if (type == "movie") "movie" else "tv"
        val params = linkedMapOf<String, String?>(
            "language" to settings.language,
            "include_adult" to settings.includeAdult.toString(),
        )
        certificationFilter(settings.ageRating, media)?.let { (country, certifications) ->
            params["certification_country"] = country
            params["certification"] = certifications
        }
        genreId(settings, type, genre)?.let { params["with_genres"] = it }
        if (service.country.isNotBlank()) {
            params["with_watch_providers"] = service.providerId.toString()
            params["watch_region"] = service.country
            params["with_watch_monetization_types"] = "flatrate|free|ads"
        }
        params["sort_by"] = "popularity.desc"
        val results = tmdbPages(skip) { page ->
            AioHttp.tmdb(settings, "/discover/$media", params + ("page" to page.toString())).objects("results")
        }
        return tmdbPreviews(settings, results.mapNotNull { it.int("id")?.let { id -> AioListItem(type, tmdbId = id) } })
    }

    /** AIOMetadata's tmdbCertificationFilter: the US scale up to the cap; NC-17 and no cap filter nothing. */
    fun certificationFilter(ageRating: AioAgeRating, media: String): Pair<String, String>? {
        val cap = ageRating.usMovieCert ?: return null
        if (cap == "NC-17") return null
        val movieScale = listOf("G", "PG", "PG-13", "R", "NC-17")
        val tvScale = listOf("TV-Y", "TV-Y7", "TV-G", "TV-PG", "TV-14", "TV-MA")
        val scale = if (media == "movie") movieScale else tvScale
        val top = if (media == "movie") cap else MOVIE_TO_TV[cap] ?: return null
        return "US" to scale.subList(0, scale.indexOf(top) + 1).joinToString("|")
    }

    private val MOVIE_TO_TV = mapOf("G" to "TV-G", "PG" to "TV-PG", "PG-13" to "TV-14", "R" to "TV-MA", "NC-17" to "TV-MA")

    /** Builds each item's meta as AIOMetadata does for catalog rows, a few at a time. */
    suspend fun tmdbPreviews(settings: AioMetadataSettings, items: List<AioListItem>): List<JsonObject> {
        val semaphore = Semaphore(PREVIEW_CONCURRENCY)
        return coroutineScope {
            items.map { item ->
                async {
                    semaphore.withPermit { preview(settings, item) }
                }
            }.awaitAll().filterNotNull().distinctBy { it.str("id") }
        }
    }

    private suspend fun preview(settings: AioMetadataSettings, item: AioListItem): JsonObject? = try {
        val isMovie = item.type == "movie"
        val tmdbId = item.tmdbId ?: when {
            item.imdbId != null -> AioMetaEngine.tmdbIdFor(settings, isMovie, item.imdbId)
            item.tvdbId != null -> AioMetaEngine.tmdbIdFor(settings, isMovie, "tvdb:${item.tvdbId}")
            else -> null
        }
        val kind = if (isMovie) AioContentKind.MOVIE else AioContentKind.SERIES
        when {
            tmdbId != null && isMovie -> AioMetaEngine.tmdbMovie(settings, tmdbId, "tmdb:$tmdbId", kind, AioIds(imdbId = item.imdbId), preview = true)
            tmdbId != null -> AioMetaEngine.tmdbSeries(settings, tmdbId, "tmdb:$tmdbId", kind, AioIds(imdbId = item.imdbId, tvdbId = item.tvdbId), includeVideos = false, preview = true)
            else -> basicPreview(settings, item)
        }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        basicPreview(settings, item)
    }

    /** A row for a title TMDB does not know: what the list itself said, with the art patterns applied. */
    private fun basicPreview(settings: AioMetadataSettings, item: AioListItem): JsonObject? {
        val id = item.imdbId ?: item.tvdbId?.let { "tvdb:$it" } ?: item.tmdbId?.let { "tmdb:$it" } ?: return null
        val name = item.name ?: return null
        val ids = AioIds(id = id, imdbId = item.imdbId, tvdbId = item.tvdbId, tmdbId = item.tmdbId)
        val art = AioArt.applyPatterns(settings, item.type, ids, AioArtSet(poster = item.poster))
        return buildJsonObject {
            put("id", id)
            put("type", item.type)
            put("name", name)
            art.poster?.let { put("poster", it) }
            put("posterShape", "poster")
            item.year?.let { put("releaseInfo", it) }
        }
    }

    // endregion

    // region TVDB

    private suspend fun tvdbCatalog(settings: AioMetadataSettings, type: String, catalogId: String, genre: String?, skip: Int): List<JsonObject> {
        if (settings.tvdbApiKey.isBlank()) return emptyList()
        val isMovie = type == "movie"
        val genreId = genre?.let { name -> AioOptions.current(settings).tvdbGenres.firstOrNull { it.name == name }?.id }
        if (catalogId == "tvdb.genres" && genre != null && genreId == null) return emptyList()
        val entries = when (catalogId) {
            "tvdb.trending" -> {
                val year = aioCurrentYear()
                val nextWeek = aioDateOffset(7)
                (tvdbFilter(settings, isMovie, genreId, year) + tvdbFilter(settings, isMovie, genreId, year - 1))
                    .distinctBy { it.int("id") }
                    .filter { isMovie || (it.str("firstAired")?.let { date -> date <= nextWeek } ?: false) }
                    .sortedByDescending { it.double("score") ?: 0.0 }
            }
            "tvdb.genres" -> tvdbFilter(settings, isMovie, genreId, null)
            else -> return emptyList()
        }
        val page = entries.drop(skip).take(TVDB_PAGE_SIZE)
        return page.mapNotNull { entry ->
            val id = entry.int("id") ?: return@mapNotNull null
            val ids = AioIds(id = "tvdb:$id", tvdbId = id)
            val poster = entry.str("image")?.tvdbImageUrl()
            val art = AioArt.applyPatterns(settings, type, ids, AioArtSet(poster = poster))
            buildJsonObject {
                put("id", "tvdb:$id")
                put("type", type)
                put("name", entry.str("name") ?: return@mapNotNull null)
                art.poster?.let { put("poster", it) }
                put("posterShape", "poster")
                (entry.str("year") ?: entry.str("firstAired")?.take(4))?.let { put("releaseInfo", it) }
                entry.str("overview")?.let { put("description", it) }
            }
        }
    }

    private suspend fun tvdbFilter(settings: AioMetadataSettings, isMovie: Boolean, genreId: String?, year: Int?): List<JsonObject> {
        val country = tvdbCountry(settings.region() ?: "US")
        val path = buildString {
            append(if (isMovie) "/movies/filter" else "/series/filter")
            append("?country=$country&lang=${settings.tvdbLanguage()}&sort=score")
            if (!isMovie) append("&sortType=desc")
            if (isMovie) append("&status=5")
            genreId?.let { append("&genre=$it") }
            year?.let { append("&year=$it") }
        }
        return AioHttp.tvdb(settings, path).objects("data")
    }

    private fun tvdbCountry(region: String): String = when (region.uppercase()) {
        "US" -> "usa"
        "GB" -> "gbr"
        "DE" -> "deu"
        "FR" -> "fra"
        "ES" -> "esp"
        "IT" -> "ita"
        "NL" -> "nld"
        "CA" -> "can"
        "AU" -> "aus"
        "BR" -> "bra"
        "IN" -> "ind"
        "JP" -> "jpn"
        "KR" -> "kor"
        "MX" -> "mex"
        "PL" -> "pol"
        "PT" -> "prt"
        "SE" -> "swe"
        "TR" -> "tur"
        else -> "usa"
    }

    /**
     * AIOMetadata's getTvdbCollectionsCatalog: TVDB's lists that are movie collections, in TVDB's
     * order, as `tvdbc:` titles. Lists are checked a few at a time until the page is filled.
     */
    private suspend fun tvdbCollections(settings: AioMetadataSettings, skip: Int): List<JsonObject> {
        if (settings.tvdbApiKey.isBlank()) return emptyList()
        val wanted = skip + TVDB_PAGE_SIZE
        val served = mutableListOf<JsonObject>()
        var tvdbPage = 0
        while (served.size < wanted && tvdbPage < MAX_COLLECTION_LIST_PAGES) {
            val lists = AioHttp.tvdb(settings, "/lists?page=$tvdbPage").objects("data")
            if (lists.isEmpty()) break
            for (batch in lists.chunked(PREVIEW_CONCURRENCY * 2)) {
                val semaphore = Semaphore(PREVIEW_CONCURRENCY)
                val details = coroutineScope {
                    batch.map { list ->
                        async {
                            val id = list.int("id") ?: return@async null
                            semaphore.withPermit { collectionDetails(settings, id) }
                        }
                    }.awaitAll()
                }
                served += details.filterNotNull().filter(::servesAsCollection)
                if (served.size >= wanted) break
            }
            tvdbPage++
        }
        val page = served.drop(skip).take(TVDB_PAGE_SIZE)
        val semaphore = Semaphore(PREVIEW_CONCURRENCY)
        return coroutineScope {
            page.map { extended ->
                async {
                    semaphore.withPermit {
                        val id = extended.int("id") ?: return@withPermit null
                        val translation = collectionTranslation(settings, id)
                        buildJsonObject {
                            put("id", "tvdbc:$id")
                            put("type", "movie")
                            put("name", translation?.str("name") ?: extended.str("name") ?: return@withPermit null)
                            extended.str("image")?.takeIf(String::isNotBlank)?.let { put("poster", it.tvdbImageUrl()) }
                            put("posterShape", "poster")
                            (translation?.str("overview") ?: extended.str("overview"))?.let { put("description", it) }
                            extended.int("year")?.let { put("releaseInfo", it.toString()) }
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private const val MAX_COLLECTION_LIST_PAGES = 5

    suspend fun collectionDetails(settings: AioMetadataSettings, id: Int): JsonObject? = try {
        AioHttp.tvdb(settings, "/lists/$id/extended").obj("data")
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }

    /** The collection's name and overview in the user's language, else English. */
    suspend fun collectionTranslation(settings: AioMetadataSettings, id: Int): JsonObject? {
        for (language in listOf(settings.tvdbLanguage(), "eng").distinct()) {
            val translation = try {
                AioHttp.tvdbOrNull(settings, "/lists/$id/translations/$language")?.obj("data")
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            if (translation?.str("name") != null) return translation
        }
        return null
    }

    fun servesAsCollection(extended: JsonObject): Boolean =
        extended.str("name") != null && extended.objects("entities").any { it.int("movieId") != null }

    // endregion

    // region LumiereDB

    /** AIOMetadata's getLumiereCatalog: LumiereDB's list, a page of IMDb ids built into rows. */
    private suspend fun lumiereCatalog(settings: AioMetadataSettings, type: String, catalogId: String, genre: String?, skip: Int): List<JsonObject> {
        val list = AioLumiere.listFor(catalogId) ?: return emptyList()
        if (settings.lumiereApiBase.isBlank() || (type != "movie" && type != "series")) return emptyList()
        val ids = AioLumiere.listIds(settings, list, type, genre?.lowercase())
        val page = ids.drop(skip).take(LIST_PAGE_SIZE)
        return tmdbPreviews(settings, page.map { AioListItem(type, imdbId = it) })
    }

    // endregion

    // region TVmaze

    /** Today's schedule for a country, without news and talk shows, one row per show, by air time. */
    private suspend fun tvmazeSchedule(settings: AioMetadataSettings, country: String?, skip: Int): List<JsonObject> {
        val today = aioToday()
        val countryCode = country?.uppercase() ?: settings.region() ?: "US"
        val schedule = AioHttp.getJson("${AioHttp.TVMAZE_BASE}/schedule?date=$today&country=$countryCode") as? JsonArray
            ?: return emptyList()
        val entries = schedule.objects()
            .filter { entry ->
                val showType = entry.obj("show")?.str("type")?.lowercase()
                showType != null && showType != "news" && showType != "talk show"
            }
            .distinctBy { it.obj("show")?.int("id") }
            .sortedBy { it.str("airstamp") ?: "" }
            .drop(skip)
            .take(TMDB_PAGE_SIZE * PROVIDER_PAGES)
        val items = entries.mapNotNull { entry ->
            val show = entry.obj("show") ?: return@mapNotNull null
            val externals = show.obj("externals")
            AioListItem(
                type = "series",
                imdbId = externals?.str("imdb"),
                tvdbId = externals?.int("thetvdb"),
                name = show.str("name"),
                poster = show.obj("image")?.let { it.str("original") ?: it.str("medium") },
                year = show.str("premiered")?.take(4),
            )
        }
        return tmdbPreviews(settings, items)
    }

    // endregion

    // region MyAnimeList

    private suspend fun malCatalog(settings: AioMetadataSettings, catalogId: String, genre: String?, skip: Int): List<JsonObject> {
        val sfw = if (settings.sfw) "&sfw=true" else ""
        val limit = "&limit=$JIKAN_PAGE_SIZE"
        val decade = mapOf(
            "mal.80sDecade" to ("1980-01-01" to "1989-12-31"),
            "mal.90sDecade" to ("1990-01-01" to "1999-12-31"),
            "mal.00sDecade" to ("2000-01-01" to "2009-12-31"),
            "mal.10sDecade" to ("2010-01-01" to "2019-12-31"),
            "mal.20sDecade" to ("2020-01-01" to "2029-12-31"),
        )
        val anime: List<JsonObject> = when (catalogId) {
            "mal.airing" -> jikanPages(skip) { page -> "/seasons/now?page=$page$limit$sfw" }
            "mal.upcoming" -> jikanPages(skip) { page -> "/seasons/upcoming?page=$page$limit$sfw" }
            "mal.top_anime" -> jikanPages(skip) { page -> "/top/anime?page=$page$limit$sfw" }
            "mal.top_movies" -> jikanPages(skip) { page -> "/top/anime?type=movie&page=$page$limit$sfw" }
            "mal.top_series" -> jikanPages(skip) { page -> "/top/anime?type=tv&page=$page$limit$sfw" }
            "mal.most_popular" -> jikanPages(skip) { page -> "/top/anime?filter=bypopularity&page=$page$limit$sfw" }
            "mal.most_favorites" -> jikanPages(skip) { page -> "/top/anime?filter=favorite&page=$page$limit$sfw" }
            "mal.schedule" -> {
                val day = (genre ?: currentWeekday()).lowercase()
                jikanPages(skip) { page -> "/schedules?filter=$day&page=$page$limit$sfw" }
            }
            "mal.genres" -> {
                val genreId = malGenreId(settings, genre)
                val genreParam = genreId?.let { "genres=$it&" }.orEmpty()
                jikanPages(skip) { page -> "/anime?${genreParam}order_by=members&sort=desc&page=$page$limit$sfw" }
                    .filter { it.str("type")?.lowercase() in setOf("tv", "movie", "ova", "ona") }
            }
            "mal.studios" -> {
                val studios = AioOptions.current(settings).malStudios
                val studioId = (genre?.let { name -> studios.firstOrNull { it.name == name } } ?: studios.firstOrNull())?.id
                    ?: return emptyList()
                jikanPages(skip) { page -> "/anime?producers=$studioId&order_by=members&sort=desc&page=$page$limit" }
            }
            "mal.seasons" -> {
                val season = genre ?: AioOptions.currentMalSeason()
                val name = season.substringBefore(' ').lowercase()
                val year = season.substringAfter(' ').toIntOrNull() ?: return emptyList()
                jikanPages(skip) { page -> "/seasons/$year/$name?page=$page$limit$sfw" }
            }
            "mal.season_top", "mal.season_top_new" -> {
                val all = currentSeasonByScore(settings)
                val chosen = if (catalogId == "mal.season_top_new") {
                    all.filterNot { anime -> anime.int("mal_id")?.let { hasPrequelOrParent(it) } ?: false }
                } else {
                    all
                }
                chosen.drop(skip).take(JIKAN_PAGE_SIZE * PROVIDER_PAGES)
            }
            else -> decade[catalogId]?.let { (start, end) ->
                val genreParam = malGenreId(settings, genre)?.let { "&genres=$it" }.orEmpty()
                jikanPages(skip) { page -> "/anime?start_date=$start&end_date=$end&order_by=members&sort=desc&page=$page$limit$genreParam$sfw" }
            }.orEmpty()
        }
        return malPreviews(settings, anime)
    }

    private suspend fun malGenreId(settings: AioMetadataSettings, genre: String?): String? =
        genre?.let { name -> AioOptions.current(settings).malGenres.firstOrNull { it.name == name }?.id }

    private fun currentWeekday(): String {
        val days = AioOptions.weekdays
        val epochDays = System.currentTimeMillis() / 86_400_000L
        // 1970-01-01 was a Thursday; local time zone offsets are below a day and do not matter here.
        return days[((epochDays + 3) % 7).toInt()]
    }

    private suspend fun currentSeasonByScore(settings: AioMetadataSettings): List<JsonObject> {
        val all = mutableListOf<JsonObject>()
        val sfw = if (settings.sfw) "&sfw=true" else ""
        for (page in 1..10) {
            val response = AioHttp.jikan("/seasons/now?filter=tv&limit=$JIKAN_PAGE_SIZE&page=$page$sfw")
            all += response.objects("data")
            if (response.obj("pagination")?.bool("has_next_page") != true) break
        }
        return all.filter { (it.double("score") ?: 0.0) > 0 }.distinctBy { it.int("mal_id") }
            .sortedByDescending { it.double("score") ?: 0.0 }
    }

    private suspend fun hasPrequelOrParent(malId: Int): Boolean = try {
        AioHttp.jikan("/anime/$malId/relations").objects("data")
            .any { it.str("relation") == "Prequel" || it.str("relation") == "Parent story" }
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        false
    }

    /** Rows for Jikan results, with the id the anime provider asks for (ARM maps them in one call). */
    suspend fun malPreviews(settings: AioMetadataSettings, anime: List<JsonObject>): List<JsonObject> {
        val unique = anime.distinctBy { it.int("mal_id") }.filter { it.int("mal_id") != null }
        val needsMapping = settings.animeProvider != AioAnimeProvider.MAL || settings.animeUseImdbIdForCatalogAndSearch || settings.animeArt.poster != AioArtSource.META ||
            settings.animeArt.background != AioArtSource.META || settings.animeArt.logo != AioArtSource.META ||
            settings.posterRatingProvider != AioPosterRatingProvider.NONE
        val mappings = if (needsMapping) AioHttp.armBulkMal(unique.mapNotNull { it.int("mal_id") }) else emptyMap()
        val semaphore = Semaphore(PREVIEW_CONCURRENCY)
        return coroutineScope {
            unique.map { item ->
                async {
                    semaphore.withPermit {
                        val malId = item.int("mal_id")!!
                        val ids = AioIds(malId = malId).merge(AioIds.fromArm(mappings[malId]))
                        malPreview(settings, item, ids)
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    private suspend fun malPreview(settings: AioMetadataSettings, anime: JsonObject, ids: AioIds): JsonObject? {
        val malId = ids.malId ?: return null
        val type = AioMetaEngine.malStremioType(anime)
        // "Use IMDb ID for catalog/search for series": series show their IMDb id when there is one.
        val imdbForSeries = ids.imdbId?.takeIf { settings.animeUseImdbIdForCatalogAndSearch && type == "series" }
        val id = imdbForSeries ?: when (settings.animeProvider) {
            AioAnimeProvider.KITSU -> ids.kitsuId?.let { "kitsu:$it" }
            AioAnimeProvider.TMDB -> ids.tmdbId?.let { "tmdb:$it" }
            AioAnimeProvider.TVDB -> ids.tvdbId?.let { "tvdb:$it" }
            AioAnimeProvider.IMDB -> ids.imdbId
            else -> null
        } ?: "mal:$malId"
        val malPoster = anime.malPoster()
        val withId = ids.copy(id = id)
        val art = try {
            AioArt.applyPatterns(
                settings,
                type,
                withId,
                AioArt.resolve(settings, AioContentKind.ANIME, type == "movie", withId, AioArtSet(poster = malPoster, background = malPoster)),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            AioArtSet(poster = malPoster, background = malPoster)
        }
        val certification = AioMetaEngine.malRatingToCertification(anime.str("rating"))
        val aired = anime.obj("aired")
        val airing = anime.bool("airing") == true
        return buildJsonObject {
            put("id", id)
            put("type", type)
            put("name", AioMetaEngine.malTitle(settings, anime) ?: return null)
            art.poster?.let { put("poster", it) }
            put("posterShape", "poster")
            art.background?.let { put("background", it) }
            art.logo?.let { put("logo", it) }
            put("description", AioMetaEngine.describe(settings, anime.str("synopsis"), "MAL", certification))
            val from = aired?.str("from")?.take(10)
            put(
                "releaseInfo",
                if (type == "movie") from?.take(4).orEmpty() else AioMetaEngine.buildReleaseInfo(from, aired?.str("to")?.take(10), airing),
            )
            from?.let { put("released", it.toIsoDate()) }
            anime.str("status")?.let { put("status", it) }
            anime.double("score")?.let { put("imdbRating", it.oneDecimal()) }
            certification?.let { put("certification", it) }
            putStrings("genres", (anime.objects("genres") + anime.objects("themes")).mapNotNull { it.str("name") }.distinct())
        }
    }

    // endregion

    // region Custom lists

    private suspend fun customListCatalog(settings: AioMetadataSettings, type: String, listId: String, skip: Int): List<JsonObject> {
        val list = settings.customLists.firstOrNull { it.id == listId && it.enabled } ?: return emptyList()
        val items = when (list.source) {
            AioListSource.MDBLIST -> mdblistItems(settings, list, type, skip)
            AioListSource.TMDB -> tmdbListItems(settings, list, type, skip)
            AioListSource.TRAKT -> traktListItems(list, type, skip)
            AioListSource.LETTERBOXD -> letterboxdItems(list, type, skip)
        }
        return tmdbPreviews(settings, items)
    }

    private suspend fun mdblistItems(settings: AioMetadataSettings, list: AioCustomList, type: String, skip: Int): List<AioListItem> {
        val key = settings.mdblistApiKey.takeIf(String::isNotBlank) ?: error("MDBList needs an API key")
        val listId = mdblistListId(list.reference, key)
        val mediaType = if (type == "movie") "movie" else "show"
        val url = "${AioHttp.MDBLIST_BASE}/lists/$listId/items?limit=$LIST_PAGE_SIZE&offset=$skip&apikey=${key.aioPercentEncode()}" +
            "&append_to_response=genres,poster&unified=true&mediatype=$mediaType"
        val element = AioHttp.getJson(url)
        val rows = when (element) {
            is JsonArray -> element.objects()
            is JsonObject -> element.objects(if (type == "movie") "movies" else "shows").ifEmpty { element.objects("items") }
            else -> emptyList()
        }
        return rows.filter { (it.str("mediatype") ?: mediaType) == mediaType }.map { row ->
            AioListItem(
                type = type,
                tmdbId = row.int("id") ?: row.obj("ids")?.int("tmdb"),
                imdbId = row.str("imdb_id") ?: row.obj("ids")?.str("imdb"),
                tvdbId = row.int("tvdb_id") ?: row.obj("ids")?.int("tvdb"),
                name = row.str("title"),
                poster = row.str("poster"),
                year = row.str("release_year"),
            )
        }
    }

    /** A list id, or "user/slug" from an mdblist.com URL resolved to its id. */
    private suspend fun mdblistListId(reference: String, key: String): String {
        val trimmed = reference.trim().trimEnd('/')
        if (trimmed.all(Char::isDigit) || trimmed == "watchlist") return trimmed
        val path = trimmed.substringAfter("mdblist.com/lists/", trimmed)
        val parts = path.split('/').filter(String::isNotEmpty)
        if (parts.size < 2) return trimmed
        val info = AioHttp.getJson("${AioHttp.MDBLIST_BASE}/lists/${parts[0]}/${parts[1]}?apikey=${key.aioPercentEncode()}")
        val listObject = (info as? JsonArray)?.objects()?.firstOrNull() ?: (info as? JsonObject)
        return listObject?.int("id")?.toString() ?: error("MDBList list not found")
    }

    private suspend fun tmdbListItems(settings: AioMetadataSettings, list: AioCustomList, type: String, skip: Int): List<AioListItem> {
        val listId = Regex("(\\d+)").find(list.reference.substringAfter("/list/", list.reference))?.value ?: error("Bad TMDB list")
        val wanted = if (type == "movie") "movie" else "tv"
        val all = mutableListOf<AioListItem>()
        var page = 1
        while (all.size < skip + LIST_PAGE_SIZE && page <= 50) {
            val response = AioHttp.tmdb(settings, "/list/$listId", mapOf("page" to page.toString()))
            val items = response.objects("items")
            all += items.filter { (it.str("media_type") ?: "movie") == wanted }.mapNotNull { item ->
                AioListItem(type, tmdbId = item.int("id") ?: return@mapNotNull null)
            }
            if (page >= (response.int("total_pages") ?: 1) || items.isEmpty()) break
            page++
        }
        return all.drop(skip).take(LIST_PAGE_SIZE)
    }

    private suspend fun traktListItems(list: AioCustomList, type: String, skip: Int): List<AioListItem> {
        require(BuildConfig.TRAKT_CLIENT_ID.isNotBlank()) { "Trakt is not configured in this build" }
        val path = list.reference.trim().substringAfter("trakt.tv/").trimEnd('/')
        val parts = path.split('/').filter(String::isNotEmpty)
        val apiPath = when {
            parts.size >= 4 && parts[0] == "users" && parts[2] == "lists" -> "users/${parts[1]}/lists/${parts[3]}"
            parts.size >= 2 && parts[0] == "lists" -> "lists/${parts[1]}"
            else -> error("Unrecognised Trakt list")
        }
        val kind = if (type == "movie") "movie" else "show"
        val page = skip / LIST_PAGE_SIZE + 1
        val headers = mapOf("trakt-api-version" to "2", "trakt-api-key" to BuildConfig.TRAKT_CLIENT_ID, "Content-Type" to "application/json")
        val response = AioHttp.getJson("https://api.trakt.tv/$apiPath/items/$kind?page=$page&limit=$LIST_PAGE_SIZE", headers) as? JsonArray
            ?: return emptyList()
        return response.objects().mapNotNull { row ->
            val media = row.obj(kind) ?: return@mapNotNull null
            val ids = media.obj("ids")
            AioListItem(
                type = type,
                tmdbId = ids?.int("tmdb"),
                imdbId = ids?.str("imdb"),
                tvdbId = ids?.int("tvdb"),
                name = media.str("title"),
                year = media.int("year")?.toString(),
            )
        }
    }

    /** Letterboxd lists through StremThru, which AIOMetadata uses; the list page header names the list. */
    private suspend fun letterboxdItems(list: AioCustomList, type: String, skip: Int): List<AioListItem> {
        if (type != "movie") return emptyList()
        var url = list.reference.trim()
        if (!url.startsWith("http")) url = "https://letterboxd.com/$url"
        val isWatchlist = url.trimEnd('/').endsWith("/watchlist")
        val requestUrl = if (isWatchlist) url.trimEnd('/').removeSuffix("/watchlist") + "/" else url.trimEnd('/') + "/"
        val response = httpRequestRaw("GET", requestUrl, mapOf("Accept" to "text/html"), "", maxResponseBodyBytes = 64 * 1024)
        val identifier = response.headers.entries.firstOrNull { it.key.equals("x-letterboxd-identifier", ignoreCase = true) }?.value
            ?: error("Letterboxd list identifier not found")
        val source = if (isWatchlist) {
            "https://stremthru.13377001.xyz/v0/meta/letterboxd/users/$identifier/lists/watchlist"
        } else {
            "https://stremthru.13377001.xyz/v0/meta/letterboxd/lists/$identifier"
        }
        val data = AioHttp.getObject(source, mapOf("Accept" to "application/json")).obj("data")
        return data?.objects("items").orEmpty().drop(skip).take(LIST_PAGE_SIZE).mapNotNull { item ->
            val idMap = item.obj("id_map")
            AioListItem(
                type = "movie",
                tmdbId = idMap?.int("tmdb"),
                imdbId = idMap?.str("imdb"),
                name = item.str("title"),
                poster = item.str("poster"),
                year = item.int("year")?.toString(),
            ).takeIf { it.tmdbId != null || it.imdbId != null }
        }
    }

    // endregion

    // region Filters

    /** AIOMetadata's applyCatalogFilters: age rating, unreleased movies and unreleased shows. */
    fun applyCatalogFilters(settings: AioMetadataSettings, type: String, metas: List<JsonObject>, isSearch: Boolean): List<JsonObject> {
        var result = metas
        if (settings.ageRating != AioAgeRating.NONE) {
            result = result.filter { passesAgeRating(it.str("certification"), it.str("type") ?: type, settings.ageRating) }
        }
        if (!isSearch && settings.hideUnreleasedDigital) {
            result = result.filter { it.str("type") != "movie" || isReleasedDigitally(it) }
        }
        if (!isSearch && settings.hideUnreleasedShows) {
            val today = aioToday()
            result = result.filter { it.str("type") != "series" || !isUnreleasedShow(it, today) }
        }
        return result.map(::stripInternal)
    }

    private fun stripInternal(meta: JsonObject): JsonObject =
        if (meta.containsKey("_releaseAvailability")) JsonObject(meta - "_releaseAvailability") else meta

    fun passesAgeRating(certification: String?, type: String, cap: AioAgeRating): Boolean {
        val value = certification?.trim().orEmpty()
        if (value.isEmpty() || value.uppercase() in setOf("NR", "UR", "UNRATED", "NOT RATED", "N/A", "NONE")) return true
        val movieScale = listOf("G", "PG", "PG-13", "R", "NC-17")
        val tvScale = listOf("TV-Y", "TV-Y7", "TV-G", "TV-PG", "TV-14", "TV-MA")
        val capMovie = cap.usMovieCert ?: return true
        val isTv = type == "series"
        var scale = if (isTv) tvScale else movieScale
        var capValue = if (isTv) MOVIE_TO_TV[capMovie] ?: capMovie else capMovie
        if (value !in scale) {
            val other = if (isTv) movieScale else tvScale
            if (value in other) {
                scale = other
                capValue = if (isTv) capMovie else MOVIE_TO_TV[capMovie] ?: capMovie
            }
        }
        val capIndex = scale.indexOf(capValue)
        val index = scale.indexOf(value)
        if (capIndex == -1 || index == -1) return true
        return index <= capIndex
    }

    /** AIOMetadata's isReleasedDigitally: older than a year, or a home release already out. */
    fun isReleasedDigitally(meta: JsonObject): Boolean {
        val today = aioToday()
        val availability = meta.obj("_releaseAvailability")
        val released = meta.str("released")?.take(10)
        if (released == null) {
            if (availability != null) {
                val any = availability.str("earliestAnyReleaseDate")?.take(10)
                if (any == null || any > today) return false
                val home = availability.str("earliestHomeReleaseDate")?.take(10)
                return home != null && home <= today
            }
            return true
        }
        if (released > today) return false
        if (released <= aioDateOffset(-365)) return true
        if (availability == null) return true
        val home = availability.str("earliestHomeReleaseDate")?.take(10)
        return home != null && home <= today
    }

    private fun isUnreleasedShow(meta: JsonObject, today: String): Boolean {
        val status = meta.str("status")?.lowercase()
        if (status in setOf("not yet aired", "upcoming", "not_yet_released", "planned", "unreleased", "tba")) return true
        val released = meta.str("released")?.take(10) ?: return false
        return released > today
    }

    // endregion
}
