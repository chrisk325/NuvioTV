package com.nuvio.tv.core.xray

import com.nuvio.tv.BuildConfig
import com.nuvio.tv.core.aiometadata.httpRequestRaw
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlin.io.encoding.Base64

/** What is playing, as XrayDB wants it: for an episode, the ids of the show. */
internal data class XrayTitle(
    val imdbId: String? = null,
    val tvdbId: String? = null,
    val tmdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
) {
    val isKnown: Boolean get() = imdbId != null || tvdbId != null || tmdbId != null
}

internal data class XrayPerson(
    val name: String,
    val role: String? = null,
    val photo: String? = null,
    /** False when the server is only guessing. The cast list has no such field. */
    val sure: Boolean = true,
)

/** Where somebody paused before: the names found around [second]. */
internal data class XraySpot(val second: Double, val names: List<String>)

internal data class XrayCast(
    /** The server's handle for this title; every picture goes with it. Other servers do not know it. */
    val title: String,
    val people: List<XrayPerson>,
    val spots: List<XraySpot>,
    /** A cartoon: its cast is only heard, so there are no faces to find. */
    val onlyVoices: Boolean = false,
    /** Which of the client's servers gave it. */
    val server: Int = 0,
)

internal data class XrayLook(
    val people: List<XrayPerson>,
    /** How many faces are in the picture, named or not. */
    val faces: Int,
    /** The server is still learning the faces of this cast: the same picture is worth sending again. */
    val more: Boolean,
)

internal class XrayException(val status: Int) : Exception("XrayDB answered $status") {
    /** The server no longer knows the title handle, so the cast has to be asked for again. */
    val isUnknownTitle: Boolean get() = status == 404

    /** Too many questions from this home: worth another try in a moment. */
    val isTooOften: Boolean get() = status == 429

    /** The server is gone or has too much to do: another one may answer. */
    val isServerTrouble: Boolean get() = status >= 500
}

/**
 * The XrayDB servers (github.com/xraydb/xraydb) that tell which actors are in a paused picture. Their
 * addresses and key are baked into the build (`XRAYDB_URL`, `XRAYDB_KEY`); without any it is off.
 */
internal class XrayClient(
    private val servers: List<String>,
    private val post: suspend (url: String, body: String) -> Pair<Int, String> = ::postJson,
) {
    val serverCount: Int get() = servers.size

    suspend fun cast(server: Int, title: XrayTitle, lengthSeconds: Int): XrayCast {
        val answer = ask(
            server,
            "cast",
            buildJsonObject {
                put(
                    "ids",
                    buildJsonObject {
                        title.imdbId?.let { put("Imdb", it) }
                        title.tvdbId?.let { put("Tvdb", it) }
                        title.tmdbId?.let { put("Tmdb", it) }
                    },
                )
                if (title.season != null && title.episode != null) {
                    put("season", title.season)
                    put("episode", title.episode)
                }
                put("length", lengthSeconds)
            },
        )
        return parseXrayCast(answer).copy(server = server)
    }

    /**
     * Who is in [jpeg]. [atSeconds] puts what the server finds onto the shared list for everybody who
     * pauses there later, so it is only given when it is exactly where the picture was taken.
     */
    suspend fun look(cast: XrayCast, jpeg: ByteArray, atSeconds: Double?, lengthSeconds: Int): XrayLook {
        val answer = ask(
            cast.server,
            "look",
            buildJsonObject {
                put("title", cast.title)
                put("image", Base64.encode(jpeg))
                atSeconds?.let { put("at", it) }
                put("length", lengthSeconds)
            },
        )
        return parseXrayLook(answer)
    }

    private suspend fun ask(server: Int, path: String, body: JsonObject): JsonObject {
        val url = "${servers[server]}/$path"
        val (status, text) = withTimeoutOrNull(AnswerTimeoutMs) { post(url, body.toString()) }
            ?: error("XrayDB did not answer in time")
        if (status !in 200..299) throw XrayException(status)
        return json.parseToJsonElement(text) as? JsonObject ?: error("Unexpected XrayDB answer")
    }

    companion object {
        /** The first look at a title may wait for the server to learn its cast. */
        private const val AnswerTimeoutMs = 20_000L

        val default = XrayClient(xrayServers(BuildConfig.XRAYDB_URL, BuildConfig.XRAYDB_KEY))
    }
}

private val json = Json { ignoreUnknownKeys = true }

private suspend fun postJson(url: String, body: String): Pair<Int, String> {
    val response = httpRequestRaw(
        method = "POST",
        url = url,
        headers = mapOf("Accept" to "application/json", "Content-Type" to "application/json"),
        body = body,
    )
    return response.status to response.body
}

/** `https://host/api/KEY` for each of the comma separated [urls], which already lead to `/api`. */
internal fun xrayServers(urls: String, key: String): List<String> =
    urls.split(',')
        .map { it.trim().trimEnd('/') }
        .filter { it.isNotEmpty() }
        .map { url -> if (key.isBlank() || url.endsWith("/$key")) url else "$url/${key.trim()}" }

internal fun parseXrayCast(answer: JsonObject): XrayCast = XrayCast(
    title = answer.text("title") ?: error("XrayDB gave no title"),
    people = answer.people(),
    spots = (answer["spots"] as? JsonArray).orEmpty().mapNotNull(::parseSpot),
    onlyVoices = answer.text("voices") == "true",
)

internal fun parseXrayLook(answer: JsonObject): XrayLook = XrayLook(
    people = answer.people(),
    faces = answer.text("faces")?.toIntOrNull() ?: 0,
    more = answer.text("more") == "true",
)

/** `[length, second, [names], homes]` */
private fun parseSpot(element: JsonElement): XraySpot? {
    val parts = element as? JsonArray ?: return null
    val second = (parts.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
    val names = (parts.getOrNull(2) as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    return XraySpot(second, names).takeIf { names.isNotEmpty() }
}

private fun JsonObject.people(): List<XrayPerson> =
    (this["people"] as? JsonArray).orEmpty().mapNotNull { element ->
        val person = element as? JsonObject ?: return@mapNotNull null
        XrayPerson(
            name = person.text("name") ?: return@mapNotNull null,
            role = person.text("role"),
            photo = person.text("photo"),
            sure = person.text("sure") != "false",
        )
    }

private fun JsonObject.text(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
