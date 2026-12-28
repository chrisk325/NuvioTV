package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * Every provider AIOMetadata talks to, called straight from the device. Responses are kept in a
 * small in-memory cache so one screen asking twice does not call twice.
 */
internal object AioHttp {
    const val TMDB_BASE = "https://api.themoviedb.org/3"
    const val TVDB_BASE = "https://api4.thetvdb.com/v4"
    const val TVMAZE_BASE = "https://api.tvmaze.com"

    /** AIOMetadata's default Jikan host: api.jikan.moe is retired; this one speaks the same API. */
    const val JIKAN_BASE = "https://api.tenrai.org/v1"
    const val KITSU_BASE = "https://kitsu.io/api/edge"
    const val ANILIST_URL = "https://graphql.anilist.co"
    const val ARM_BASE = "https://arm.haglund.dev/api/v2"
    const val FANART_BASE = "https://webservice.fanart.tv/v3"
    const val CINEMETA_BASE = "https://v3-cinemeta.strem.io"
    const val METAHUB_BASE = "https://images.metahub.space"
    const val MDBLIST_BASE = "https://api.mdblist.com"
    const val GEMINI_BASE = "https://generativelanguage.googleapis.com/v1beta"

    private const val CACHE_LIMIT = 400

    /**
     * How long a provider response is reused. Home decides when a catalog is asked for again
     * (its refresh interval, or a manual refresh, which clears this cache); this only stops the
     * many calls one catalog or title makes from being repeated within a short while.
     */
    private const val CACHE_TTL_MS = 30L * 60L * 1000L
    private const val JIKAN_MIN_SPACING_MS = 400L
    private const val TMDB_RATE_LIMIT_RETRIES = 2

    val json = Json { ignoreUnknownKeys = true }

    private val cacheLock = Any()
    private class Entry(val value: JsonElement, val storedAtMs: Long)

    private val cache = LinkedHashMap<String, Entry>()

    private val tvdbTokenMutex = Mutex()
    private var tvdbToken: Pair<String, String>? = null

    private val jikanMutex = Mutex()
    private var lastJikanCall: Long? = null

    fun clear() {
        synchronized(cacheLock) { cache.clear() }
    }

    // region Generic

    suspend fun getJson(url: String, headers: Map<String, String> = emptyMap()): JsonElement {
        cached(url)?.let { return it }
        val text = if (headers.isEmpty()) httpGetText(url) else httpGetTextWithHeaders(url, headers)
        val parsed = json.parseToJsonElement(text)
        remember(url, parsed)
        return parsed
    }

    suspend fun getObject(url: String, headers: Map<String, String> = emptyMap()): JsonObject =
        getJson(url, headers) as? JsonObject ?: error("Unexpected response from ${url.substringBefore('?')}")

    /** GET that answers null for a missing resource instead of throwing. */
    suspend fun getOrNull(url: String, headers: Map<String, String> = emptyMap()): JsonElement? =
        try {
            getJson(url, headers)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }

    /** Whether an image URL answers 200: metahub serves an error for logos it does not have. */
    suspend fun exists(url: String): Boolean {
        cached("exists:$url")?.let { return (it as? kotlinx.serialization.json.JsonPrimitive)?.content == "true" }
        val ok = try {
            httpRequestRaw("HEAD", url, emptyMap(), "").status in 200..299
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            false
        }
        remember("exists:$url", kotlinx.serialization.json.JsonPrimitive(ok.toString()))
        return ok
    }

    private fun cached(key: String): JsonElement? = synchronized(cacheLock) {
        val entry = cache.remove(key) ?: return@synchronized null
        if ((System.nanoTime() / 1_000_000L) - entry.storedAtMs > CACHE_TTL_MS) return@synchronized null
        cache[key] = entry
        entry.value
    }

    private fun remember(key: String, value: JsonElement) = synchronized(cacheLock) {
        cache.remove(key)
        cache[key] = Entry(value, (System.nanoTime() / 1_000_000L))
        while (cache.size > CACHE_LIMIT) cache.remove(cache.keys.first())
    }

    private fun query(params: Map<String, String?>): String =
        params.entries.filter { it.value != null }.joinToString("&") { "${it.key}=${it.value!!.aioPercentEncode()}" }

    // endregion

    // region TMDB

    fun tmdbKey(settings: AioMetadataSettings): String =
        settings.tmdbApiKey.ifBlank { com.nuvio.tv.core.tmdb.TmdbApiKey.current() }.also {
            require(it.isNotBlank()) { "No TMDB API key" }
        }

    suspend fun tmdb(settings: AioMetadataSettings, path: String, params: Map<String, String?> = emptyMap()): JsonObject {
        val all = LinkedHashMap<String, String?>()
        all["api_key"] = tmdbKey(settings)
        if (!params.containsKey("language")) all["language"] = settings.language
        all.putAll(params)
        val separator = if ('?' in path) "&" else "?"
        val url = "$TMDB_BASE$path$separator${query(all)}"
        repeat(TMDB_RATE_LIMIT_RETRIES) { attempt ->
            try {
                return getObject(url)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                // Rows ask for many titles at once; one turned away for that would be missing from its row.
                if (error.message?.contains("429") != true) throw error
                delay(1_000L * (attempt + 1))
            }
        }
        return getObject(url)
    }

    // endregion

    // region TVDB

    suspend fun tvdb(settings: AioMetadataSettings, path: String): JsonObject {
        val token = tvdbToken(settings.tvdbApiKey)
        return getObject("$TVDB_BASE$path", mapOf("Authorization" to "Bearer $token"))
    }

    suspend fun tvdbOrNull(settings: AioMetadataSettings, path: String): JsonObject? =
        try {
            tvdb(settings, path)
        } catch (error: CancellationException) {
            throw error
        } catch (_: Throwable) {
            null
        }

    private suspend fun tvdbToken(apiKey: String): String {
        require(apiKey.isNotBlank()) { "TVDB needs an API key" }
        return tvdbTokenMutex.withLock {
            tvdbToken?.takeIf { it.first == apiKey }?.let { return@withLock it.second }
            val body = buildJsonObject { put("apikey", apiKey) }.toString()
            val response = json.parseToJsonElement(httpPostJson("$TVDB_BASE/login", body)) as? JsonObject
            val token = response?.obj("data")?.str("token") ?: error("TVDB login failed")
            tvdbToken = apiKey to token
            token
        }
    }

    // endregion

    // region Anime providers

    /** Jikan allows about three calls a second: calls are spaced, and a throttled one is retried. */
    suspend fun jikan(path: String): JsonObject {
        val url = "$JIKAN_BASE$path"
        cached(url)?.let { return it as JsonObject }
        var lastError: Throwable? = null
        repeat(3) { attempt ->
            jikanMutex.withLock {
                lastJikanCall?.let { (System.nanoTime() / 1_000_000L) - it }?.let { elapsed ->
                    if (elapsed < JIKAN_MIN_SPACING_MS) delay(JIKAN_MIN_SPACING_MS - elapsed)
                }
                lastJikanCall = (System.nanoTime() / 1_000_000L)
            }
            try {
                val parsed = json.parseToJsonElement(httpGetText(url)) as? JsonObject
                    ?: error("Unexpected Jikan response")
                remember(url, parsed)
                return parsed
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                lastError = error
                if (attempt < 2) delay(1_000L * (attempt + 1))
            }
        }
        throw lastError ?: IllegalStateException("Jikan request failed")
    }

    suspend fun kitsu(path: String): JsonObject =
        getObject("$KITSU_BASE$path", mapOf("Accept" to "application/vnd.api+json"))

    suspend fun anilist(query: String, variables: JsonObject): JsonObject {
        val body = buildJsonObject {
            put("query", query)
            put("variables", variables)
        }.toString()
        val key = "anilist:$body"
        cached(key)?.let { return it as JsonObject }
        val text = httpPostJsonWithHeaders(ANILIST_URL, body, mapOf("Accept" to "application/json"))
        val parsed = json.parseToJsonElement(text) as? JsonObject ?: error("Unexpected AniList response")
        remember(key, parsed)
        return parsed
    }

    // endregion

    // region ARM id mapping

    /** ARM's id set for one anime: anidb, anilist, imdb, kitsu, myanimelist, themoviedb, thetvdb… */
    suspend fun armIds(source: String, id: Int): JsonObject? =
        when (val element = getOrNull("$ARM_BASE/ids?source=$source&id=$id")) {
            is JsonObject -> element
            is JsonArray -> element.firstOrNull() as? JsonObject
            else -> null
        }

    /** Every anime ARM maps to a TMDB, IMDb or TVDB id (one show can be several anime seasons). */
    suspend fun armReverse(source: String, id: String): List<JsonObject> {
        val path = when (source) {
            "themoviedb" -> "themoviedb?id=$id"
            "imdb" -> "imdb?id=$id"
            "thetvdb" -> "thetvdb?id=$id"
            else -> return emptyList()
        }
        return (getOrNull("$ARM_BASE/$path") as? JsonArray)?.objects().orEmpty()
    }

    /** Maps many MyAnimeList ids in one call; the answer keeps the request order, null for unknown ids. */
    suspend fun armBulkMal(malIds: List<Int>): Map<Int, JsonObject> {
        val ids = malIds.filter { it in 1..50_000_000 }.distinct()
        if (ids.isEmpty()) return emptyMap()
        val result = LinkedHashMap<Int, JsonObject>()
        val missing = ids.filter { id ->
            val hit = cached("$ARM_BASE/ids?source=myanimelist&id=$id") as? JsonObject
            if (hit != null) result[id] = hit
            hit == null
        }
        missing.chunked(100).forEach { chunk ->
            val body = buildJsonArray { chunk.forEach { add(buildJsonObject { put("myanimelist", it) }) } }.toString()
            val answer = try {
                json.parseToJsonElement(httpPostJson("$ARM_BASE/ids", body)) as? JsonArray
            } catch (error: CancellationException) {
                throw error
            } catch (_: Throwable) {
                null
            } ?: return@forEach
            chunk.forEachIndexed { index, malId ->
                val mapping = answer.getOrNull(index) as? JsonObject ?: return@forEachIndexed
                result[malId] = mapping
                remember("$ARM_BASE/ids?source=myanimelist&id=$malId", mapping)
            }
        }
        return result
    }

    // endregion

    // region Others

    suspend fun cinemeta(type: String, imdbId: String): JsonObject? =
        (getOrNull("$CINEMETA_BASE/meta/$type/$imdbId.json") as? JsonObject)?.obj("meta")

    suspend fun gemini(apiKey: String, model: String, prompt: String): String {
        val body = buildJsonObject {
            put(
                "contents",
                buildJsonArray {
                    add(
                        buildJsonObject {
                            put("parts", buildJsonArray { add(buildJsonObject { put("text", prompt) }) })
                        },
                    )
                },
            )
            put("generationConfig", buildJsonObject { put("temperature", 0.2) })
        }.toString()
        val url = "$GEMINI_BASE/models/${model.ifBlank { "gemini-2.5-flash" }}:generateContent"
        val text = httpPostJsonWithHeaders(url, body, mapOf("x-goog-api-key" to apiKey))
        val response = json.parseToJsonElement(text) as? JsonObject ?: error("Unexpected Gemini response")
        return response.objects("candidates").firstOrNull()?.obj("content")?.objects("parts")
            ?.mapNotNull { it.str("text") }?.joinToString("\n")
            ?: error("Gemini returned no text")
    }

    // endregion
}

// region Settings helpers

internal fun AioMetadataSettings.lang2(): String = language.substringBefore('-').lowercase().ifBlank { "en" }

/** Region of the language tag ("en-US" → "US"), as AIOMetadata uses for watch regions. */
internal fun AioMetadataSettings.region(): String? =
    language.substringAfter('-', "").uppercase().takeIf { it.length == 2 }

internal fun AioMetadataSettings.certificationCountry(): String =
    contentRatingCountry.trim().uppercase().takeIf { it.length == 2 } ?: region() ?: "US"

internal fun AioMetadataSettings.artLanguage(): String = if (englishArtOnly) "en" else lang2()

internal fun AioMetadataSettings.imageLanguages(originalLanguage: String? = null): String =
    listOfNotNull(artLanguage(), "en", originalLanguage, "null").distinct().joinToString(",")

internal fun AioMetadataSettings.tvdbLanguage(): String = tvdbLanguageOf(lang2())

internal fun tvdbLanguageOf(lang2: String): String = when (lang2) {
    "en" -> "eng"
    "de" -> "deu"
    "fr" -> "fra"
    "es" -> "spa"
    "it" -> "ita"
    "pt" -> "por"
    "nl" -> "nld"
    "ja" -> "jpn"
    "ko" -> "kor"
    "zh" -> "zho"
    "ru" -> "rus"
    "pl" -> "pol"
    "sv" -> "swe"
    "da" -> "dan"
    "fi" -> "fin"
    "no", "nb" -> "nor"
    "tr" -> "tur"
    "ar" -> "ara"
    "he" -> "heb"
    "hi" -> "hin"
    "cs" -> "ces"
    "hu" -> "hun"
    "el" -> "ell"
    "ro" -> "ron"
    "uk" -> "ukr"
    "th" -> "tha"
    "vi" -> "vie"
    "id" -> "ind"
    else -> "eng"
}

internal fun aioToday(): String = java.time.LocalDate.now(java.time.ZoneId.systemDefault()).toString()

internal fun aioCurrentYear(): Int = aioToday().take(4).toInt()

/** "yyyy-MM-dd" for [days] days from today (negative for the past). */
internal fun aioDateOffset(days: Int): String {
    val millis = System.currentTimeMillis() + days * 86_400_000L
    return java.time.Instant.ofEpochMilli(millis).atZone(java.time.ZoneId.systemDefault()).toLocalDate().toString()
}

/** An ISO-8601 instant ("2024-01-01T00:00:00Z") for epoch milliseconds. */
internal fun aioIsoInstant(epochMillis: Long): String = java.time.Instant.ofEpochMilli(epochMillis).toString()

/** Epoch milliseconds of an ISO-8601 instant; offsets other than Z are accepted too. */
internal fun aioParseInstantMillis(text: String): Long =
    runCatching { java.time.Instant.parse(text).toEpochMilli() }
        .getOrElse { java.time.OffsetDateTime.parse(text).toInstant().toEpochMilli() }

internal fun tmdbImage(path: String, size: String): String = "https://image.tmdb.org/t/p/$size$path"

internal fun String.tvdbImageUrl(): String = if (startsWith("http")) this else "https://artworks.thetvdb.com$this"

// endregion
