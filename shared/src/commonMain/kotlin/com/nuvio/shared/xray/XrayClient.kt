package com.nuvio.shared.xray

import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.asArray
import com.nuvio.shared.data.asObject
import com.nuvio.shared.data.int
import com.nuvio.shared.data.nonBlank
import com.nuvio.shared.data.objects
import com.nuvio.shared.data.str
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.content.TextContent
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What is playing, as XrayDB wants it: for an episode, the ids of the show. */
internal data class XrayTitle(
    val imdbId: String? = null,
    val tvdbId: String? = null,
    val tmdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null
) {
    val isKnown: Boolean get() = imdbId != null || tvdbId != null || tmdbId != null
}

internal data class XrayPerson(
    val name: String,
    val role: String? = null,
    val photo: String? = null,
    /** False when the server is only guessing. The cast list has no such field. */
    val sure: Boolean = true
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
    val server: Int = 0
)

internal data class XrayLook(
    val people: List<XrayPerson>,
    /** How many faces are in the picture, named or not. */
    val faces: Int,
    /** The server is still learning the faces of this cast: the same picture is worth sending again. */
    val more: Boolean
)

internal class XrayException(val status: Int) : Exception("XrayDB answered $status") {
    /** The server no longer knows the title handle, so the cast has to be asked for again. */
    val isUnknownTitle: Boolean get() = status == 404
    /** Too many questions from this home: worth another try in a moment. */
    val isTooOften: Boolean get() = status == 429
    /** The server is gone or has too much to do: another one may answer. */
    val isServerTrouble: Boolean get() = status >= 500
}

/** The XrayDB servers (github.com/xraydb/xraydb) that tell which actors are in a paused picture (port of Android XrayClient). */
internal class XrayClient(
    private val http: HttpClient,
    private val servers: List<String>,
    /** Where the pictures are packed: they are large for the main thread. */
    private val worker: CoroutineDispatcher = Dispatchers.Default
) {
    val serverCount: Int get() = servers.size

    suspend fun cast(server: Int, title: XrayTitle, lengthSeconds: Int): XrayCast = parseXrayCast(
        ask(server, "cast") {
            buildJsonObject {
                putJsonObject("ids") {
                    title.imdbId?.let { put("Imdb", it) }
                    title.tvdbId?.let { put("Tvdb", it) }
                    title.tmdbId?.let { put("Tmdb", it) }
                }
                if (title.season != null && title.episode != null) {
                    put("season", title.season)
                    put("episode", title.episode)
                }
                put("length", lengthSeconds)
            }
        }
    ).copy(server = server)

    /**
     * Who is in the picture ([jpegBase64]). [atSeconds] puts what the server finds onto the shared
     * list for everybody who pauses there later, so it is only given when it is exactly where the
     * picture was taken.
     */
    suspend fun look(cast: XrayCast, jpegBase64: String, atSeconds: Double?, lengthSeconds: Int): XrayLook = parseXrayLook(
        ask(cast.server, "look") {
            buildJsonObject {
                put("title", cast.title)
                put("image", jpegBase64)
                atSeconds?.let { put("at", it) }
                put("length", lengthSeconds)
            }
        }
    )

    private suspend fun ask(server: Int, path: String, body: () -> JsonObject): JsonObject = withContext(worker) {
        val response = http.post("${servers[server]}/$path") {
            header("Accept", "application/json")
            // The first look at a title may wait for the server to learn its cast.
            timeout { requestTimeoutMillis = ANSWER_TIMEOUT_MS; socketTimeoutMillis = ANSWER_TIMEOUT_MS }
            setBody(TextContent(body().toString(), ContentType.Application.Json))
        }
        if (response.status.value !in 200..299) throw XrayException(response.status.value)
        AddonJson.parseToJsonElement(response.bodyAsText()).asObject() ?: error("Unexpected XrayDB answer")
    }

    companion object {
        private const val ANSWER_TIMEOUT_MS = 20_000L

        /**
         * The servers behind "In this scene" (the first one that answers is used) and the key they
         * ask for, the same as in the Android app. XRAYDB_URL / XRAYDB_KEY replace them.
         */
        private const val DEFAULT_URLS = "https://xray.slokker.cc/api,https://xray-backup.slokker.cc/api"
        private const val DEFAULT_KEY = "tKOcoUI2qNRRZ522gcvHwxypVgJKOtL4"

        /** `https://host/api/KEY` for each of the comma separated [urls], which already lead to `/api`. */
        fun servers(urls: String, key: String): List<String> {
            val secret = key.trim().ifEmpty { DEFAULT_KEY }
            return urls.ifBlank { DEFAULT_URLS }.split(',')
                .map { it.trim().trimEnd('/') }
                .filter { it.isNotEmpty() }
                .map { if (it.endsWith("/$secret")) it else "$it/$secret" }
        }
    }
}

internal fun parseXrayCast(answer: JsonObject): XrayCast = XrayCast(
    title = answer.nonBlank("title") ?: error("XrayDB gave no title"),
    people = answer.people(),
    spots = answer["spots"].asArray().orEmpty().mapNotNull(::parseSpot),
    onlyVoices = answer.str("voices") == "true"
)

internal fun parseXrayLook(answer: JsonObject): XrayLook = XrayLook(
    people = answer.people(),
    faces = answer.int("faces") ?: 0,
    more = answer.str("more") == "true"
)

/** `[length, second, [names], homes]` */
private fun parseSpot(element: JsonElement): XraySpot? {
    val parts = element.asArray() ?: return null
    val second = (parts.getOrNull(1) as? JsonPrimitive)?.doubleOrNull ?: return null
    val names = parts.getOrNull(2).asArray().orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
    return XraySpot(second, names).takeIf { names.isNotEmpty() }
}

private fun JsonObject.people(): List<XrayPerson> = objects("people").mapNotNull { person ->
    XrayPerson(
        name = person.nonBlank("name") ?: return@mapNotNull null,
        role = person.nonBlank("role"),
        photo = person.nonBlank("photo"),
        sure = person.str("sure") != "false"
    )
}
