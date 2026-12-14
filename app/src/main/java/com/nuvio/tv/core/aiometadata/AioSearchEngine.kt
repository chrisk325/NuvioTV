package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject

/** AIOMetadata's getSearch: title search per provider, anime search, people search and AI search. */
internal object AioSearchEngine {
    private const val PAGE_SIZE = 20
    /**
     * Titles asked of Simkl's anime search, AIOMetadata's default. Titles whose search row has
     * only Simkl's id need one detail request each, so this also bounds the requests a search makes.
     */
    private const val SIMKL_SEARCH_LIMIT = 20
    private const val SIMKL_CONCURRENCY = 4

    suspend fun search(settings: AioMetadataSettings, type: String, query: String, skip: Int): List<JsonObject> {
        val isMovie = type == "movie"
        val provider = if (isMovie) settings.movieSearch else settings.seriesSearch
        val items = when (provider) {
            AioSearchProvider.TMDB -> tmdbSearch(settings, type, query, skip)
            AioSearchProvider.TVDB -> if (settings.tvdbApiKey.isBlank()) tmdbSearch(settings, type, query, skip) else tvdbSearch(settings, type, query, skip)
            AioSearchProvider.TVMAZE -> if (isMovie) tmdbSearch(settings, type, query, skip) else tvmazeSearch(query, skip)
            AioSearchProvider.IMDB -> imdbSearch(type, query, skip)
            // Without a LumiereDB address AIOMetadata falls back to the default provider, TMDB.
            AioSearchProvider.LUMIERE -> if (settings.lumiereApiBase.isBlank()) tmdbSearch(settings, type, query, skip) else lumiereSearch(settings, type, query, skip)
        }
        return AioCatalogEngine.tmdbPreviews(settings, items)
    }

    private suspend fun tmdbSearch(settings: AioMetadataSettings, type: String, query: String, skip: Int): List<AioListItem> {
        val media = if (type == "movie") "movie" else "tv"
        val page = skip / PAGE_SIZE + 1
        val results = AioHttp.tmdb(
            settings,
            "/search/$media",
            mapOf("query" to query, "page" to page.toString(), "include_adult" to settings.includeAdult.toString()),
        ).objects("results")
        return results.mapNotNull { item -> item.int("id")?.let { AioListItem(type, tmdbId = it) } }
    }

    private suspend fun tvdbSearch(settings: AioMetadataSettings, type: String, query: String, skip: Int): List<AioListItem> {
        val kind = if (type == "movie") "movie" else "series"
        val response = AioHttp.tvdb(settings, "/search?query=${query.aioPercentEncode()}&type=$kind&limit=$PAGE_SIZE&offset=$skip")
        return response.objects("data").mapNotNull { row ->
            val remote = row.objects("remote_ids")
            fun remoteId(source: String) = remote.firstOrNull { it.str("sourceName")?.contains(source, ignoreCase = true) == true }?.str("id")
            AioListItem(
                type = type,
                tmdbId = remoteId("TheMovieDB")?.toIntOrNull(),
                imdbId = remoteId("IMDB"),
                tvdbId = row.str("tvdb_id")?.toIntOrNull() ?: row.str("id")?.substringAfter('-')?.toIntOrNull(),
                name = row.str("name"),
                poster = row.str("image_url") ?: row.str("thumbnail"),
                year = row.str("year"),
            )
        }
    }

    /** AIOMetadata's performLumiereSearch: LumiereDB's ranking, built with the usual providers. One page. */
    private suspend fun lumiereSearch(settings: AioMetadataSettings, type: String, query: String, skip: Int): List<AioListItem> {
        if (skip > 0) return emptyList()
        return AioLumiere.search(settings, type, query).map { AioListItem(type, imdbId = it) }
    }

    private suspend fun tvmazeSearch(query: String, skip: Int): List<AioListItem> {
        if (skip > 0) return emptyList()
        val results = AioHttp.getJson("${AioHttp.TVMAZE_BASE}/search/shows?q=${query.aioPercentEncode()}") as? JsonArray
            ?: return emptyList()
        return results.objects().mapNotNull { row ->
            val show = row.obj("show") ?: return@mapNotNull null
            AioListItem(
                type = "series",
                imdbId = show.obj("externals")?.str("imdb"),
                tvdbId = show.obj("externals")?.int("thetvdb"),
                name = show.str("name"),
                poster = show.obj("image")?.let { it.str("original") ?: it.str("medium") },
                year = show.str("premiered")?.take(4),
            )
        }
    }

    /** IMDb's suggestion service, as AIOMetadata's IMDb search uses. */
    private suspend fun imdbSearch(type: String, query: String, skip: Int): List<AioListItem> {
        if (skip > 0) return emptyList()
        val response = AioHttp.getObject("https://v3.sg.media-imdb.com/suggestion/titles/x/${query.aioPercentEncode()}.json")
        val movieKinds = setOf("movie", "tvMovie", "video", "short")
        val seriesKinds = setOf("tvSeries", "tvMiniSeries")
        return response.objects("d").mapNotNull { row ->
            val id = row.str("id")?.takeIf { it.startsWith("tt") } ?: return@mapNotNull null
            val kind = row.str("qid") ?: return@mapNotNull null
            val matches = if (type == "movie") kind in movieKinds else kind in seriesKinds
            if (!matches) return@mapNotNull null
            AioListItem(
                type = type,
                imdbId = id,
                name = row.str("l"),
                poster = row.obj("i")?.str("imageUrl"),
                year = row.int("y")?.toString(),
            )
        }
    }

    /**
     * Anime search, as AIOMetadata's "Anime Series Search" ([movies] false) and "Anime Movies
     * Search" ([movies] true), each from its own provider. When Simkl cannot be asked (no client
     * id) or its request fails, MyAnimeList answers instead, as AIOMetadata falls back to its
     * default provider.
     */
    suspend fun animeSearch(settings: AioMetadataSettings, query: String, skip: Int, movies: Boolean): List<JsonObject> {
        val chosen = if (movies) settings.animeMovieSearchProvider else settings.animeSearch
        return when (chosen) {
            AioAnimeSearchProvider.MAL -> malAnimeSearch(settings, query, skip, movies)
            AioAnimeSearchProvider.KITSU -> kitsuSearch(settings, query, skip, movies)
            AioAnimeSearchProvider.SIMKL -> {
                // Nuvio's Simkl app is an AUTH V2 app: Simkl answers it only with a user's token.
                if (!AioSimkl.available() || !AioSimkl.connected()) {
                    InAppLogger.warn("AIOMetadata", "Simkl anime search needs a connected Simkl account; using MyAnimeList")
                    return malAnimeSearch(settings, query, skip, movies)
                }
                try {
                    simklAnimeSearch(settings, query, skip, movies)
                } catch (error: CancellationException) {
                    throw error
                } catch (error: Throwable) {
                    InAppLogger.warn(
                        "AIOMetadata",
                        "Simkl anime search failed; using MyAnimeList: ${InAppLogger.throwableSummary(error)}"
                    )
                    malAnimeSearch(settings, query, skip, movies)
                }
            }
        }
    }

    private suspend fun malAnimeSearch(settings: AioMetadataSettings, query: String, skip: Int, movies: Boolean): List<JsonObject> {
        val sfw = if (settings.sfw) "&sfw=true" else ""
        val base = "/anime?q=${query.aioPercentEncode()}&limit=${AioCatalogEngine.JIKAN_PAGE_SIZE}$sfw"
        if (movies) {
            // Jikan filters movies itself, so pages line up with the app's skip.
            val page = skip / AioCatalogEngine.JIKAN_PAGE_SIZE + 1
            return AioCatalogEngine.malPreviews(settings, AioHttp.jikan("$base&type=movie&page=$page").objects("data"))
        }
        // Jikan takes one type at a time: movies are left out here, so the results come as one
        // page (two of Jikan's) rather than pages the app's skip could not line up with.
        if (skip > 0) return emptyList()
        val first = AioHttp.jikan("$base&page=1")
        val second = if (first.obj("pagination")?.bool("has_next_page") == true) {
            runCatching { AioHttp.jikan("$base&page=2") }.getOrNull()
        } else {
            null
        }
        val formats = animeFormatsFor(settings, movies = false, malNames = true)
        val anime = (first.objects("data") + second?.objects("data").orEmpty())
            .filter { it.str("type")?.lowercase() in formats }
        return AioCatalogEngine.malPreviews(settings, anime)
    }

    private suspend fun kitsuSearch(settings: AioMetadataSettings, query: String, skip: Int, movies: Boolean): List<JsonObject> {
        // Kitsu filters subtypes itself (several at once), so pages line up with the app's skip.
        val subtypes = animeFormatsFor(settings, movies).joinToString(",") { if (it == "tv" || it == "ona" || it == "ova") it.uppercase() else it }
        val response = AioHttp.kitsu(
            "/anime?filter[text]=${query.aioPercentEncode()}&filter[subtype]=$subtypes&page[limit]=20&page[offset]=$skip"
        )
        return response.objects("data").mapNotNull { row ->
            val kitsuId = row.str("id")?.toIntOrNull() ?: return@mapNotNull null
            val attributes = row.obj("attributes") ?: return@mapNotNull null
            if (settings.sfw && attributes.bool("nsfw") == true) return@mapNotNull null
            val type = if (attributes.str("subtype") == "movie") "movie" else "series"
            val imdbId = if (settings.animeUseImdbIdForCatalogAndSearch && type == "series") {
                AioHttp.armIds("kitsu", kitsuId)?.str("imdb")
            } else {
                null
            }
            val itemId = imdbId ?: "kitsu:$kitsuId"
            val ids = AioIds(id = itemId, kitsuId = kitsuId, imdbId = imdbId)
            val art = AioArt.applyPatterns(
                settings,
                type,
                ids,
                AioArtSet(
                    poster = attributes.obj("posterImage")?.let { it.str("original") ?: it.str("large") },
                    background = attributes.obj("coverImage")?.let { it.str("original") ?: it.str("large") },
                ),
            )
            kotlinx.serialization.json.buildJsonObject {
                put("id", kotlinx.serialization.json.JsonPrimitive(itemId))
                put("type", kotlinx.serialization.json.JsonPrimitive(type))
                put("name", kotlinx.serialization.json.JsonPrimitive(AioMetaEngine.kitsuTitle(settings, attributes) ?: return@mapNotNull null))
                art.poster?.let { put("poster", kotlinx.serialization.json.JsonPrimitive(it)) }
                put("posterShape", kotlinx.serialization.json.JsonPrimitive("poster"))
                art.background?.let { put("background", kotlinx.serialization.json.JsonPrimitive(it)) }
                put("description", kotlinx.serialization.json.JsonPrimitive(AioMetaEngine.describe(settings, attributes.str("synopsis"), "KITSU", null)))
                attributes.str("startDate")?.take(4)?.let { put("releaseInfo", kotlinx.serialization.json.JsonPrimitive(it)) }
                attributes.double("averageRating")?.let { put("imdbRating", kotlinx.serialization.json.JsonPrimitive((it / 10).oneDecimal())) }
            }
        }
    }


    /**
     * Simkl's anime search, as AIOMetadata's: one request for up to [SIMKL_SEARCH_LIMIT] titles,
     * kept by format (movies; or TV, ONA, OVA and specials, only TV and ONA while series use
     * their IMDb id). Each title is shown under the id the anime provider uses, from the ids
     * Simkl gives or, when it gives too few, from its title details and ARM.
     */
    private suspend fun simklAnimeSearch(settings: AioMetadataSettings, query: String, skip: Int, movies: Boolean): List<JsonObject> {
        // Results are kept by format after they are fetched, so they come as one page.
        if (skip > 0) return emptyList()
        val response = AioSimkl.get(
            "/search/anime",
            mapOf("q" to query, "limit" to SIMKL_SEARCH_LIMIT.toString(), "page" to "1", "extended" to "full"),
        ) as? JsonArray ?: return emptyList()
        val allowed = simklAnimeTypes(settings, movies)
        val items = response.objects()
            .filter { item -> (item.str("anime_type") ?: item.str("type"))?.lowercase() in allowed }
            .distinctBy { it.obj("ids")?.let { ids -> ids.str("simkl_id") ?: ids.str("simkl") } ?: it.str("title") }
        val semaphore = kotlinx.coroutines.sync.Semaphore(SIMKL_CONCURRENCY)
        return kotlinx.coroutines.coroutineScope {
            items.map { item ->
                async {
                    semaphore.withPermit {
                        try {
                            simklPreview(settings, item, movies)
                        } catch (error: CancellationException) {
                            throw error
                        } catch (_: Throwable) {
                            null
                        }
                    }
                }
            }.awaitAll().filterNotNull()
        }
    }

    internal fun simklAnimeTypes(settings: AioMetadataSettings, movies: Boolean): Set<String> = animeFormatsFor(settings, movies)

    /**
     * The anime formats AIOMetadata's getSearch keeps: movies; or TV, OVA, ONA and specials, only
     * TV and ONA while series use their IMDb id. MyAnimeList names specials "tv special", Kitsu
     * and Simkl "special".
     */
    internal fun animeFormatsFor(settings: AioMetadataSettings, movies: Boolean, malNames: Boolean = false): Set<String> = when {
        movies -> setOf("movie")
        settings.animeUseImdbIdForCatalogAndSearch -> setOf("tv", "ona")
        else -> setOf("tv", "ova", "ona", if (malNames) "tv special" else "special")
    }

    private suspend fun simklPreview(settings: AioMetadataSettings, item: JsonObject, movie: Boolean): JsonObject? {
        val type = if (movie) "movie" else "series"
        var ids = simklIds(item.obj("ids"))
        val simklId = item.obj("ids")?.let { it.str("simkl_id") ?: it.str("simkl") }
        // The search answer can carry only Simkl's own id; its title details have the rest.
        if (ids.malId == null && ids.kitsuId == null && ids.anilistId == null && ids.anidbId == null && simklId != null) {
            val details = try {
                AioSimkl.get("/anime/$simklId", mapOf("extended" to "full")) as? JsonObject
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            ids = ids.merge(simklIds(details?.obj("ids")))
        }
        // ARM fills in the provider ids the anime provider or the artwork may need.
        val armSource = when {
            ids.malId != null -> "myanimelist" to ids.malId
            ids.anilistId != null -> "anilist" to ids.anilistId
            ids.kitsuId != null -> "kitsu" to ids.kitsuId
            ids.anidbId != null -> "anidb" to ids.anidbId
            else -> null
        }
        if (armSource != null) {
            ids = ids.merge(AioIds.fromArm(AioHttp.armIds(armSource.first, armSource.second!!)))
        }
        val id = animeItemId(settings, type, ids) ?: return null
        val withId = ids.copy(id = id)
        val simklPoster = item.str("poster")?.let { "https://wsrv.nl/?url=https://simkl.in/posters/${it}_m.webp&q=90" }
        val simklFanart = item.str("fanart")?.let { "https://wsrv.nl/?url=https://simkl.in/fanart/${it}_medium.jpg" }
        val art = try {
            AioArt.applyPatterns(
                settings,
                type,
                withId,
                AioArt.resolve(
                    settings,
                    AioContentKind.ANIME,
                    movie,
                    withId,
                    AioArtSet(poster = simklPoster, background = simklFanart ?: simklPoster),
                ),
            )
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            AioArtSet(poster = simklPoster, background = simklFanart ?: simklPoster)
        }
        val name = item.str("title") ?: item.str("title_romaji") ?: item.str("title_en") ?: return null
        val year = item.int("year")?.toString() ?: item.str("release_date")?.take(4)
        return kotlinx.serialization.json.buildJsonObject {
            put("id", kotlinx.serialization.json.JsonPrimitive(id))
            put("type", kotlinx.serialization.json.JsonPrimitive(type))
            put("name", kotlinx.serialization.json.JsonPrimitive(name))
            art.poster?.let { put("poster", kotlinx.serialization.json.JsonPrimitive(it)) }
            put("posterShape", kotlinx.serialization.json.JsonPrimitive("poster"))
            art.background?.let { put("background", kotlinx.serialization.json.JsonPrimitive(it)) }
            art.logo?.let { put("logo", kotlinx.serialization.json.JsonPrimitive(it)) }
            item.str("overview")?.let {
                put("description", kotlinx.serialization.json.JsonPrimitive(AioMetaEngine.describe(settings, it, "SIMKL", null)))
            }
            year?.let { put("releaseInfo", kotlinx.serialization.json.JsonPrimitive(it)) }
            item.obj("ratings")?.let { it.obj("mal")?.double("rating") ?: it.obj("simkl")?.double("rating") }?.let {
                put("imdbRating", kotlinx.serialization.json.JsonPrimitive(it.oneDecimal()))
            }
        }
    }

    /** The ids in a Simkl "ids" object: mal, kitsu, anilist, anidb, imdb, tmdb and tvdb, as Simkl names them. */
    internal fun simklIds(ids: JsonObject?): AioIds {
        if (ids == null) return AioIds()
        return AioIds(
            malId = ids.int("mal"),
            kitsuId = ids.int("kitsu"),
            anilistId = ids.int("anilist"),
            anidbId = ids.int("anidb"),
            imdbId = ids.str("imdb")?.takeIf { it.startsWith("tt") },
            tmdbId = ids.int("tmdb"),
            tvdbId = ids.int("tvdb"),
        )
    }

    /**
     * The id an anime search result is shown under, as the MyAnimeList catalogs pick it: series
     * by IMDb id while "Use IMDb ID for catalog/search" is on, otherwise the anime provider's id,
     * otherwise its MyAnimeList id, then any other id AIOMetadata can open.
     */
    internal fun animeItemId(settings: AioMetadataSettings, type: String, ids: AioIds): String? {
        val imdbForSeries = ids.imdbId?.takeIf { settings.animeUseImdbIdForCatalogAndSearch && type == "series" }
        return imdbForSeries
            ?: when (settings.animeProvider) {
                AioAnimeProvider.KITSU -> ids.kitsuId?.let { "kitsu:$it" }
                AioAnimeProvider.TMDB -> ids.tmdbId?.let { "tmdb:$it" }
                AioAnimeProvider.TVDB -> ids.tvdbId?.let { "tvdb:$it" }
                AioAnimeProvider.IMDB -> ids.imdbId
                else -> null
            }
            ?: ids.malId?.let { "mal:$it" }
            ?: ids.kitsuId?.let { "kitsu:$it" }
            ?: ids.anilistId?.let { "anilist:$it" }
            ?: ids.anidbId?.let { "anidb:$it" }
            ?: ids.imdbId
            ?: ids.tmdbId?.let { "tmdb:$it" }
            ?: ids.tvdbId?.let { "tvdb:$it" }
    }

    /** The best matching person's work of the asked type, most popular first. */
    suspend fun peopleSearch(settings: AioMetadataSettings, type: String, query: String, skip: Int): List<JsonObject> {
        if (settings.peopleSearchProvider == AioPeopleSearchProvider.LUMIERE && settings.lumiereApiBase.isNotBlank()) {
            // AIOMetadata's performLumierePeopleSearch: the person's titles in LumiereDB's order, a page at a time.
            val titles = AioLumiere.peopleSearch(settings, type, query).drop(skip).take(PAGE_SIZE)
            return AioCatalogEngine.tmdbPreviews(settings, titles.map { AioListItem(type, imdbId = it) })
        }
        val person = AioHttp.tmdb(settings, "/search/person", mapOf("query" to query, "include_adult" to settings.includeAdult.toString()))
            .objects("results").firstOrNull() ?: return emptyList()
        val personId = person.int("id") ?: return emptyList()
        val credits = AioHttp.tmdb(settings, "/person/$personId/combined_credits")
        val media = if (type == "movie") "movie" else "tv"
        val work = (credits.objects("cast") + credits.objects("crew").filter { it.str("job") in setOf("Director", "Creator", "Writer", "Screenplay") })
            .filter { it.str("media_type") == media }
            .filterNot { media == "tv" && it.ints("genre_ids").any { genre -> genre == 10767 || genre == 10763 } }
            .distinctBy { it.int("id") }
            .sortedByDescending { it.double("popularity") ?: 0.0 }
            .drop(skip)
            .take(PAGE_SIZE)
        return AioCatalogEngine.tmdbPreviews(settings, work.mapNotNull { it.int("id")?.let { id -> AioListItem(type, tmdbId = id) } })
    }

    /** Gemini turns a description into titles, which TMDB then resolves, as AIOMetadata's AI search. */
    suspend fun aiSearch(settings: AioMetadataSettings, type: String, query: String, skip: Int): List<JsonObject> {
        if (skip > 0) return emptyList()
        val key = settings.geminiApiKey.takeIf(String::isNotBlank) ?: error("AI search needs a Gemini API key")
        val kind = if (type == "movie") "movies" else "TV series"
        val prompt = """
            You recommend $kind. The request is: "$query".
            Answer with only a JSON array of up to 20 objects, most relevant first, each {"title": string, "year": number}.
            Use the original release title and first release year. No commentary, no markdown.
        """.trimIndent()
        val answer = AioHttp.gemini(key, settings.aiModel, prompt)
        val jsonText = answer.substringAfter('[', "").substringBeforeLast(']', "")
        val suggestions = runCatching { AioHttp.json.parseToJsonElement("[$jsonText]") as? JsonArray }.getOrNull()
            ?.objects().orEmpty()
        val media = if (type == "movie") "movie" else "tv"
        val items = suggestions.mapNotNull { suggestion ->
            val title = suggestion.str("title") ?: return@mapNotNull null
            val year = suggestion.int("year")
            val params = buildMap<String, String> {
                put("query", title)
                put("include_adult", settings.includeAdult.toString())
                if (year != null) put(if (type == "movie") "primary_release_year" else "first_air_date_year", year.toString())
            }
            val found = try {
                AioHttp.tmdb(settings, "/search/$media", params).objects("results").firstOrNull()
                    ?: AioHttp.tmdb(settings, "/search/$media", mapOf("query" to title)).objects("results").firstOrNull()
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            }
            found?.int("id")?.let { AioListItem(type, tmdbId = it) }
        }
        return AioCatalogEngine.tmdbPreviews(settings, items)
    }
}
