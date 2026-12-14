package com.nuvio.tv.core.aiometadata

import kotlinx.serialization.json.JsonObject

/**
 * LumiereDB, the self-hosted IMDb index AIOMetadata's Popular and Trending catalogs read
 * (AIOMetadata's utils/lumiereLists). It only answers IMDb ids; rows are built like any other.
 */
internal object AioLumiere {
    private const val LIST_PAGE_LIMIT = 50

    /** Cursor pages read at most: Popular is 500 titles deep, Trending 100. */
    private const val MAX_PAGES = 20

    fun base(settings: AioMetadataSettings): String {
        val trimmed = settings.lumiereApiBase.trim().trimEnd('/')
        require(trimmed.isNotEmpty()) { "LumiereDB address is not set" }
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) trimmed else "http://$trimmed"
    }

    fun listFor(catalogId: String): String? = when (catalogId) {
        "lumiere.popular" -> "popular"
        "lumiere.trending" -> "trending"
        else -> null
    }

    /** Every IMDb id of a list, following its cursor. */
    suspend fun listIds(settings: AioMetadataSettings, list: String, type: String, genreSlug: String?): List<String> {
        val ids = mutableListOf<String>()
        var cursor = ""
        repeat(MAX_PAGES) {
            val url = buildString {
                append(base(settings))
                append("/lists/").append(list)
                append("?type=").append(if (type == "movie") "movies" else "series")
                append("&limit=").append(LIST_PAGE_LIMIT)
                genreSlug?.let { append("&genres=").append(it.aioPercentEncode()) }
                if (cursor.isNotEmpty()) append("&cursor=").append(cursor.aioPercentEncode())
            }
            val response = AioHttp.getObject(url)
            val items = response.objects("items").ifEmpty { response.obj("data")?.objects("items").orEmpty() }
            items.mapNotNullTo(ids) { item -> item.str("tconst")?.takeIf { it.startsWith("tt") } }
            val meta = response.obj("meta") ?: response.obj("data")?.obj("meta")
            cursor = meta?.str("nextCursor").orEmpty()
            if (meta?.bool("hasMore") != true || cursor.isEmpty()) return ids.distinct()
        }
        return ids.distinct()
    }

    /** AIOMetadata's lumiereGenreLabel: "sci-fi" → "Sci-Fi", "tv-movie" → "TV-Movie". */
    fun genreLabel(slug: String): String = slug.split('-').joinToString("-") { part ->
        if (part == "tv") "TV" else part.replaceFirstChar { it.uppercase() }
    }

    /** LumiereDB caps search queries at 120 characters and results at 50 (AIOMetadata's lumiereSearch). */
    private const val MAX_QUERY_LENGTH = 120
    private const val PEOPLE_MAX_QUERY_LENGTH = 80
    private const val PEOPLE_LIMIT = 200

    /** AIOMetadata's LUMIERE_SEARCH_RESULT_LIMIT default: each result costs a TMDB lookup. */
    const val SEARCH_RESULT_LIMIT = 12

    private fun normalize(query: String, max: Int): String = query.replace(Regex("\\s+"), " ").trim().take(max)

    private fun kind(type: String): String = if (type == "movie") "movies" else "series"

    /** Titles matching [query], best first, as IMDb ids. */
    suspend fun search(settings: AioMetadataSettings, type: String, query: String): List<String> {
        val normalized = normalize(query, MAX_QUERY_LENGTH).takeIf(String::isNotEmpty) ?: return emptyList()
        val response = AioHttp.getObject(
            "${base(settings)}/search?query=${normalized.aioPercentEncode()}&type=${kind(type)}&limit=$SEARCH_RESULT_LIMIT",
        )
        return tconsts(response)
    }

    /** The titles the person named [query] is known for, as IMDb ids; none when LumiereDB knows no such person. */
    suspend fun peopleSearch(settings: AioMetadataSettings, type: String, query: String): List<String> {
        val normalized = normalize(query, PEOPLE_MAX_QUERY_LENGTH).takeIf(String::isNotEmpty) ?: return emptyList()
        val response = AioHttp.getOrNull(
            "${base(settings)}/search/people?query=${normalized.aioPercentEncode()}&type=${kind(type)}&limit=$PEOPLE_LIMIT",
        ) as? JsonObject ?: return emptyList()
        return tconsts(response)
    }

    private fun tconsts(response: JsonObject): List<String> {
        val items = response.objects("items").ifEmpty { response.obj("data")?.objects("items").orEmpty() }
        return items.mapNotNull { item -> item.str("tconst")?.takeIf { it.startsWith("tt") } }.distinct()
    }
}
