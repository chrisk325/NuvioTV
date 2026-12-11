package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** The ids one title is known by. Any of them may be missing. */
internal data class AioIds(
    val id: String = "",
    val tmdbId: Int? = null,
    val imdbId: String? = null,
    val tvdbId: Int? = null,
    val malId: Int? = null,
    val kitsuId: Int? = null,
    val anilistId: Int? = null,
    val anidbId: Int? = null,
) {
    fun merge(other: AioIds?): AioIds = if (other == null) this else AioIds(
        id = id.ifBlank { other.id },
        tmdbId = tmdbId ?: other.tmdbId,
        imdbId = imdbId ?: other.imdbId,
        tvdbId = tvdbId ?: other.tvdbId,
        malId = malId ?: other.malId,
        kitsuId = kitsuId ?: other.kitsuId,
        anilistId = anilistId ?: other.anilistId,
        anidbId = anidbId ?: other.anidbId,
    )

    companion object {
        /** Reads one ARM mapping (`{"myanimelist":1,"imdb":"tt…","themoviedb":…}`). */
        fun fromArm(mapping: JsonObject?): AioIds? = mapping?.let {
            AioIds(
                tmdbId = it.int("themoviedb"),
                imdbId = it.str("imdb")?.takeIf { imdb -> imdb.startsWith("tt") },
                tvdbId = it.int("thetvdb"),
                malId = it.int("myanimelist"),
                kitsuId = it.int("kitsu"),
                anilistId = it.int("anilist"),
                anidbId = it.int("anidb"),
            )
        }
    }
}

internal data class AioArtSet(
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val landscapePoster: String? = null,
) {
    fun orElse(other: AioArtSet): AioArtSet = AioArtSet(
        poster = poster ?: other.poster,
        background = background ?: other.background,
        logo = logo ?: other.logo,
        landscapePoster = landscapePoster ?: other.landscapePoster,
    )
}

/**
 * AIOMetadata's artwork rules: each of poster, background and logo comes from the source the
 * user picked for the content kind, falling back to the metadata provider's own; then the
 * rating-poster or custom URL patterns are applied on top.
 */
internal object AioArt {

    // region Provider selection

    suspend fun resolve(
        settings: AioMetadataSettings,
        kind: AioContentKind,
        isMovie: Boolean,
        ids: AioIds,
        metaArt: AioArtSet,
        tmdbDetails: JsonObject? = null,
    ): AioArtSet {
        val choice = settings.artFor(kind)
        val sources = setOf(choice.poster, choice.background, choice.logo)
        val cache = HashMap<AioArtSource, AioArtSet?>()

        suspend fun from(source: AioArtSource): AioArtSet? {
            if (source == AioArtSource.META) return metaArt
            if (cache.containsKey(source)) return cache[source]
            val art = guard {
                when (source) {
                    AioArtSource.TMDB -> tmdbArt(settings, isMovie, ids, tmdbDetails)
                    AioArtSource.TVDB -> tvdbArt(settings, isMovie, ids.tvdbId)
                    AioArtSource.FANART -> fanartArt(settings, isMovie, ids)
                    AioArtSource.IMDB -> imdbArt(ids.imdbId)
                    AioArtSource.MAL, AioArtSource.ANILIST, AioArtSource.KITSU -> animeProviderArt(source, ids)
                    AioArtSource.META -> metaArt
                }
            }
            cache[source] = art
            return art
        }
        // Fetch what the choice needs; each kind falls back to the provider's own art.
        sources.forEach { from(it) }
        val poster = from(choice.poster)?.poster ?: metaArt.poster
        val background = from(choice.background)?.background ?: metaArt.background
        val logo = from(choice.logo)?.logo ?: metaArt.logo
        return AioArtSet(poster = poster, background = background, logo = logo, landscapePoster = metaArt.landscapePoster)
    }

    private suspend fun <T> guard(block: suspend () -> T?): T? = try {
        block()
    } catch (error: CancellationException) {
        throw error
    } catch (_: Throwable) {
        null
    }

    // endregion

    // region TMDB

    suspend fun tmdbArt(settings: AioMetadataSettings, isMovie: Boolean, ids: AioIds, details: JsonObject?): AioArtSet? {
        val tmdbDetails = details?.takeIf { it.obj("images") != null } ?: run {
            val tmdbId = ids.tmdbId ?: return details?.let(::tmdbPlainArt)
            AioHttp.tmdb(
                settings,
                if (isMovie) "/movie/$tmdbId" else "/tv/$tmdbId",
                mapOf("append_to_response" to "images", "include_image_language" to settings.imageLanguages(details?.str("original_language"))),
            )
        }
        return tmdbArtFrom(settings, tmdbDetails)
    }

    private fun tmdbPlainArt(details: JsonObject): AioArtSet = AioArtSet(
        poster = details.str("poster_path")?.let { tmdbImage(it, "w500") },
        background = details.str("backdrop_path")?.let { tmdbImage(it, "original") },
    )

    fun tmdbArtFrom(settings: AioMetadataSettings, details: JsonObject): AioArtSet {
        val images = details.obj("images")
        val originalLanguage = details.str("original_language")
        val poster = selectTmdbImageByLang(settings, images?.objects("posters").orEmpty(), originalLanguage)
            ?.let { tmdbImage(it, "w500") }
            ?: details.str("poster_path")?.let { tmdbImage(it, "w500") }
        val background = selectTmdbBackground(settings, images?.objects("backdrops").orEmpty())
            ?.let { tmdbImage(it, "original") }
            ?: details.str("backdrop_path")?.let { tmdbImage(it, "original") }
        val logo = selectTmdbImageByLang(settings, images?.objects("logos").orEmpty(), originalLanguage)
            ?.let { tmdbImage(it, "original") }
        val landscape = selectTmdbImageByLang(
            settings,
            images?.objects("backdrops").orEmpty().filter { it.str("iso_639_1") != null && it.str("iso_639_1") != "xx" },
            originalLanguage,
        )?.let { tmdbImage(it, "w780") }
        return AioArtSet(poster = poster, background = background, logo = logo, landscapePoster = landscape ?: background)
    }

    /** AIOMetadata: a textless backdrop ('xx', then none), then the user's language, then the first. */
    fun selectTmdbBackground(settings: AioMetadataSettings, backdrops: List<JsonObject>): String? {
        if (backdrops.isEmpty()) return null
        val sorted = backdrops.sortedByDescending { it.double("vote_average") ?: 0.0 }
        return (
            sorted.firstOrNull { it.str("iso_639_1") == "xx" }
                ?: sorted.firstOrNull { it.str("iso_639_1") == null }
                ?: sorted.firstOrNull { it.str("iso_639_1") == settings.artLanguage() }
                ?: sorted.first()
            ).str("file_path")
    }

    /**
     * AIOMetadata's selectTmdbImageByLang: the language and country of the user's tag; then
     * with originalLangFallback the title's original language, else the language, English, the
     * original language, any image with text, and finally anything.
     */
    fun selectTmdbImageByLang(settings: AioMetadataSettings, images: List<JsonObject>, originalLanguage: String?): String? {
        if (images.isEmpty()) return null
        val sorted = images.sortedByDescending { it.double("vote_average") ?: 0.0 }
        val lang = settings.artLanguage()
        val country = if (settings.englishArtOnly) null else settings.region()
        fun inLang(code: String?) = sorted.firstOrNull { code != null && it.str("iso_639_1") == code }
        val exact = country?.let { c -> sorted.firstOrNull { it.str("iso_639_1") == lang && it.str("iso_3166_1") == c } }
        val pick = exact ?: if (settings.originalLangFallback && !settings.englishArtOnly) {
            inLang(lang) ?: inLang(originalLanguage) ?: inLang("en")
        } else {
            inLang(lang) ?: inLang("en") ?: inLang(originalLanguage)
        } ?: sorted.firstOrNull { val code = it.str("iso_639_1"); code != null && code != "xx" } ?: sorted.first()
        return pick.str("file_path")
    }

    // endregion

    // region TVDB

    suspend fun tvdbArt(settings: AioMetadataSettings, isMovie: Boolean, tvdbId: Int?): AioArtSet? {
        if (tvdbId == null || settings.tvdbApiKey.isBlank()) return null
        val data = AioHttp.tvdb(settings, if (isMovie) "/movies/$tvdbId/extended" else "/series/$tvdbId/artworks")
            .obj("data") ?: return null
        return tvdbArtFrom(settings, data, isMovie)
    }

    fun tvdbArtFrom(settings: AioMetadataSettings, data: JsonObject, isMovie: Boolean): AioArtSet {
        val artworks = data.objects("artworks")
        val (posterType, backgroundType, logoType) = if (isMovie) Triple(14, 15, 25) else Triple(2, 3, 23)
        return AioArtSet(
            poster = findTvdbArtwork(settings, artworks, posterType, textless = false) ?: data.str("image")?.tvdbImageUrl(),
            background = findTvdbArtwork(settings, artworks, backgroundType, textless = true),
            logo = findTvdbArtwork(settings, artworks, logoType, textless = false),
        )
    }

    fun findTvdbArtwork(settings: AioMetadataSettings, artworks: List<JsonObject>, type: Int, textless: Boolean): String? {
        val lang3 = if (settings.englishArtOnly) "eng" else settings.tvdbLanguage()
        fun rank(artwork: JsonObject): Int = when (artwork.str("language")) {
            lang3 -> if (textless) 1 else 0
            "eng" -> if (textless) 2 else 1
            null -> if (textless) 0 else 2
            else -> if (settings.englishArtOnly) 9 else 3
        }
        return artworks
            .filter { it.int("type") == type }
            .sortedWith(compareBy<JsonObject>({ rank(it) }, { -(it.double("score") ?: 0.0) }))
            .firstOrNull { rank(it) < 9 }
            ?.str("image")
            ?.tvdbImageUrl()
    }

    // endregion

    // region Fanart.tv

    suspend fun fanartArt(settings: AioMetadataSettings, isMovie: Boolean, ids: AioIds): AioArtSet? {
        val key = settings.fanartApiKey.takeIf(String::isNotBlank) ?: return null
        val url = if (isMovie) {
            val id = ids.tmdbId?.toString() ?: ids.imdbId ?: return null
            "${AioHttp.FANART_BASE}/movies/$id?api_key=$key"
        } else {
            val id = ids.tvdbId ?: return null
            "${AioHttp.FANART_BASE}/tv/$id?api_key=$key"
        }
        val response = AioHttp.getOrNull(url) as? JsonObject ?: return null
        val lang = settings.artLanguage()
        fun best(vararg fields: String, textless: Boolean = false): String? {
            val images = fields.flatMap { response.objects(it) }
            fun rank(image: JsonObject): Int = when (image.str("lang")) {
                lang -> if (textless) 1 else 0
                "en" -> if (textless) 2 else 1
                "00", null, "" -> if (textless) 0 else 2
                else -> if (settings.englishArtOnly) 9 else 3
            }
            return images
                .sortedWith(compareBy<JsonObject>({ rank(it) }, { -(it.str("likes")?.toIntOrNull() ?: 0) }))
                .firstOrNull { rank(it) < 9 }
                ?.str("url")
        }
        return if (isMovie) {
            AioArtSet(
                poster = best("movieposter"),
                background = best("moviebackground", textless = true),
                logo = best("hdmovielogo", "movielogo"),
            )
        } else {
            AioArtSet(
                poster = best("tvposter"),
                background = best("showbackground", textless = true),
                logo = best("hdtvlogo", "clearlogo"),
            )
        }
    }

    // endregion

    // region IMDb (metahub)

    suspend fun imdbArt(imdbId: String?): AioArtSet? {
        val id = imdbId?.takeIf { it.startsWith("tt") } ?: return null
        val logo = "${AioHttp.METAHUB_BASE}/logo/medium/$id/img"
        return AioArtSet(
            poster = "${AioHttp.METAHUB_BASE}/poster/medium/$id/img",
            background = "${AioHttp.METAHUB_BASE}/background/medium/$id/img",
            logo = logo.takeIf { AioHttp.exists(it) },
        )
    }

    // endregion

    // region Anime providers

    private suspend fun animeProviderArt(source: AioArtSource, ids: AioIds): AioArtSet? = when (source) {
        AioArtSource.MAL -> ids.malId?.let { malId ->
            val anime = AioHttp.jikan("/anime/$malId/full").obj("data")
            AioArtSet(poster = anime?.malPoster(), background = anime?.malPoster())
        }
        AioArtSource.KITSU -> ids.kitsuId?.let { kitsuId ->
            val attributes = AioHttp.kitsu("/anime/$kitsuId").obj("data")?.obj("attributes")
            AioArtSet(
                poster = attributes?.obj("posterImage")?.let { it.str("original") ?: it.str("large") },
                background = attributes?.obj("coverImage")?.let { it.str("original") ?: it.str("large") },
            )
        }
        AioArtSource.ANILIST -> ids.anilistId?.let { anilistId ->
            val media = AioHttp.anilist(
                "query (\$id: Int) { Media(id: \$id, type: ANIME) { coverImage { extraLarge large } bannerImage } }",
                buildJsonObject { put("id", anilistId) },
            ).obj("data")?.obj("Media")
            AioArtSet(
                poster = media?.obj("coverImage")?.let { it.str("extraLarge") ?: it.str("large") },
                background = media?.str("bannerImage"),
            )
        }
        else -> null
    }

    // endregion

    // region Rating posters and custom patterns

    const val RPDB_DEFAULT_PATTERN =
        "https://api.ratingposterdb.com/{rpdb_key}/imdb/poster-default/{imdb_id}.jpg?fallback=true"
    const val TOP_DEFAULT_PATTERN =
        "https://api.top-posters.com/{top_key}/imdb/poster/{imdb_id}.jpg?lang={language_short}"
    const val TOP_DEFAULT_THUMBNAIL_PATTERN =
        "https://api.top-posters.com/{top_key}/imdb/thumbnail/{imdb_id}/S{season}E{episode}.jpg?blur={blur}&fallback_url={thumbnail}&user_agent={user_agent}"
    private const val USER_AGENT = "NuvioMobile"

    fun posterPattern(settings: AioMetadataSettings): String? = when (settings.posterRatingProvider) {
        AioPosterRatingProvider.NONE -> null
        AioPosterRatingProvider.RPDB -> settings.customPosterUrlPattern.ifBlank { RPDB_DEFAULT_PATTERN }
        AioPosterRatingProvider.TOP -> settings.customPosterUrlPattern.ifBlank { TOP_DEFAULT_PATTERN }
        AioPosterRatingProvider.CUSTOM -> settings.customPosterUrlPattern.ifBlank { null }
    }

    fun thumbnailPattern(settings: AioMetadataSettings): String? = when (settings.posterRatingProvider) {
        AioPosterRatingProvider.NONE -> null
        AioPosterRatingProvider.TOP -> settings.customThumbnailUrlPattern.ifBlank { TOP_DEFAULT_THUMBNAIL_PATTERN }
        else -> settings.customThumbnailUrlPattern.ifBlank { null }
    }

    private fun landscapePattern(settings: AioMetadataSettings, posterPattern: String?): String? =
        settings.customLandscapeUrlPattern.ifBlank { null }
            ?: posterPattern?.takeIf { Regex("\\{shape\\??\\}").containsMatchIn(it) }

    /** Applies the poster, background, landscape and logo patterns, keeping [art] where one does not resolve. */
    fun applyPatterns(settings: AioMetadataSettings, type: String, ids: AioIds, art: AioArtSet, shape: String = "poster"): AioArtSet {
        val posterPattern = posterPattern(settings)
        val poster = posterPattern?.let { resolveCustomArtUrl(it, ids, type, settings, PatternExtra(shape = shape)) } ?: art.poster
        val background = settings.customBackgroundUrlPattern.ifBlank { null }
            ?.let { resolveCustomArtUrl(it, ids, type, settings, PatternExtra(shape = "landscape")) } ?: art.background
        val landscape = landscapePattern(settings, posterPattern)
            ?.let { resolveCustomArtUrl(it, ids, type, settings, PatternExtra(shape = "landscape")) } ?: art.landscapePoster
        val logo = settings.customLogoUrlPattern.ifBlank { null }
            ?.let { resolveCustomArtUrl(it, ids, type, settings, PatternExtra()) } ?: art.logo
        return AioArtSet(poster = poster, background = background, logo = logo, landscapePoster = landscape)
    }

    fun episodeThumbnail(
        settings: AioMetadataSettings,
        type: String,
        ids: AioIds,
        season: Int,
        episode: Int,
        thumbnail: String?,
    ): String? {
        val pattern = thumbnailPattern(settings) ?: return thumbnail
        return resolveCustomArtUrl(
            pattern,
            ids,
            type,
            settings,
            PatternExtra(
                season = season,
                episode = episode,
                blur = if (settings.blurThumbs) "true" else "false",
                thumbnail = thumbnail?.aioPercentEncode().orEmpty(),
            ),
        ) ?: thumbnail
    }

    data class PatternExtra(
        val shape: String = "poster",
        val season: Int? = null,
        val episode: Int? = null,
        val blur: String? = null,
        val thumbnail: String? = null,
    )

    fun resolveCustomArtUrl(pattern: String, ids: AioIds, type: String, settings: AioMetadataSettings, extra: PatternExtra): String? {
        if (pattern.isBlank()) return null
        if ("ratingposterdb.com" in pattern || "top-posters.com" in pattern) {
            return resolveRatingPosterUrl(pattern, ids, type, settings, extra)
        }
        return resolvePattern(pattern, ids, type, settings, extra)
    }

    private fun resolveRatingPosterUrl(pattern: String, ids: AioIds, type: String, settings: AioMetadataSettings, extra: PatternExtra): String? {
        resolvePattern(pattern, ids, type, settings, extra)?.let { return it }
        val prefix = if (type == "movie") "movie" else "series"
        val fallbacks = buildList<String> {
            when {
                "{imdb_id}" in pattern -> {
                    ids.tmdbId?.let { add(pattern.replaceFirst("/imdb/", "/tmdb/").replaceFirst("{imdb_id}", "$prefix-$it")) }
                    ids.tvdbId?.let { add(pattern.replaceFirst("/imdb/", "/tvdb/").replaceFirst("{imdb_id}", "$prefix-$it")) }
                }
                "{tmdb_id}" in pattern -> {
                    ids.imdbId?.let {
                        add(pattern.replaceFirst("/tmdb/", "/imdb/").replaceFirst("$prefix-{tmdb_id}", it).replaceFirst("{tmdb_id}", it))
                    }
                    ids.tvdbId?.let { add(pattern.replaceFirst("/tmdb/", "/tvdb/").replaceFirst("{tmdb_id}", it.toString())) }
                }
                "{tvdb_id}" in pattern -> {
                    ids.imdbId?.let {
                        add(pattern.replaceFirst("/tvdb/", "/imdb/").replaceFirst("$prefix-{tvdb_id}", it).replaceFirst("{tvdb_id}", it))
                    }
                    ids.tmdbId?.let { add(pattern.replaceFirst("/tvdb/", "/tmdb/").replaceFirst("{tvdb_id}", it.toString())) }
                }
            }
        }
        return fallbacks.firstNotNullOfOrNull { resolvePattern(it, ids, type, settings, extra) }
    }

    private val groupRegex = Regex("\\{[a-z_]+(?:\\|[a-z_]+)+\\??\\}")

    /** AIOMetadata's resolvePattern: a referenced placeholder without a value makes the whole URL null. */
    fun resolvePattern(pattern: String, ids: AioIds, type: String, settings: AioMetadataSettings, extra: PatternExtra): String? {
        if (pattern.isBlank()) return null
        val language = settings.language.ifBlank { "en-US" }
        val placeholders = linkedMapOf(
            "id" to ids.id,
            "tmdb_id" to (ids.tmdbId?.toString() ?: ""),
            "imdb_id" to (ids.imdbId ?: ""),
            "tvdb_id" to (ids.tvdbId?.toString() ?: ""),
            "mal_id" to (ids.malId?.toString() ?: ""),
            "kitsu_id" to (ids.kitsuId?.toString() ?: ""),
            "anilist_id" to (ids.anilistId?.toString() ?: ""),
            "anidb_id" to (ids.anidbId?.toString() ?: ""),
            "type" to type,
            "shape" to extra.shape,
            "season" to (extra.season?.toString() ?: ""),
            "episode" to (extra.episode?.toString() ?: ""),
            "language" to language,
            "language_short" to language.substringBefore('-'),
            "tmdb_key" to settings.tmdbApiKey,
            "rpdb_key" to settings.rpdbApiKey,
            "top_key" to settings.topPosterApiKey,
            "mdblist_key" to settings.mdblistApiKey,
            "fanart_key" to settings.fanartApiKey,
            "user_agent" to USER_AGENT,
        )
        var url = pattern
        for (group in groupRegex.findAll(pattern).map { it.value }.toSet()) {
            val optional = group.endsWith("?}")
            val names = group.substring(1, group.length - if (optional) 2 else 1).split('|')
            val value = names.firstNotNullOfOrNull { placeholders[it]?.takeIf(String::isNotEmpty) } ?: ""
            if (value.isEmpty() && !optional) return null
            url = url.replace(group, value)
        }
        for ((name, value) in placeholders) {
            url = url.replace("{$name?}", value)
            if ("{$name}" in url) {
                if (value.isEmpty()) return null
                url = url.replace("{$name}", value)
            }
        }
        url = url.replace("{blur}", extra.blur.orEmpty()).replace("{thumbnail}", extra.thumbnail.orEmpty())
        if ("ratingposterdb.com" in url && (Regex("t0-").containsMatchIn(url) || settings.rpdbApiKey.startsWith("t0-"))) {
            url = url.replace(Regex("([?&])lang=[^&]*")) { if (it.groupValues[1] == "?") "?" else "" }
                .replace("?&", "?")
                .removeSuffix("?")
        }
        return url
    }

    // endregion
}

internal fun JsonObject.malPoster(): String? {
    val images = obj("images") ?: return null
    return images.obj("webp")?.str("large_image_url")
        ?: images.obj("jpg")?.str("large_image_url")
        ?: images.obj("jpg")?.str("image_url")
}
