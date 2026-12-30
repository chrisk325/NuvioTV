package com.nuvio.shared.xray

import com.nuvio.shared.data.AddonJson
import com.nuvio.shared.data.asArray
import com.nuvio.shared.data.asObject
import com.nuvio.shared.data.nonBlank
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
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** What is playing, as XrayDB wants it: for an episode, the ids of the show. */
internal data class XrayVideo(
    val imdbId: String? = null,
    val tvdbId: String? = null,
    val tmdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val lengthSeconds: Double,
    /** Two letters: what the names of the buttons and the sentences for the viewer come in. */
    val language: String
) {
    val isKnown: Boolean get() = imdbId != null || tvdbId != null || tmdbId != null
}

/** A picture of the video, and the [second] it really shows. Without a [jpegBase64] it could not be taken. */
internal class XrayPicture(val second: Double, val jpegBase64: String?)

/** Something to press on a card: the same question again, with [send] in it. */
class SceneButton internal constructor(val name: String, internal val send: JsonObject)

internal data class XrayCard(
    val name: String,
    val picture: String? = null,
    val line: String? = null,
    val tmdbId: Int? = null,
    val box: SceneFaceBox? = null,
    val open: XrayOpenCard? = null,
    val buttons: List<SceneButton> = emptyList()
)

/** What a card has to open. For a face the server is not sure about: that face, and who it could be. */
internal data class XrayOpenCard(val heading: String?, val picture: String?, val cards: List<XrayCard>)

/** What the server wants before it is asked again. */
internal data class XrayNext(
    /** The seconds of the video to take pictures of. */
    val pictures: List<Double>,
    val width: Int,
    val waitMs: Long
)

internal data class XrayAnswer(
    /** A line above the cards, or a sentence for the viewer when there are none. */
    val heading: String? = null,
    val cards: List<XrayCard> = emptyList(),
    /** Where the cast is from, which has to be shown with it. */
    val credit: String? = null,
    /** Null when the server is done. */
    val next: XrayNext? = null
)

internal class XrayException(val status: Int) : Exception("XrayDB answered $status") {
    /** Another server would say the same. */
    val isWrongQuestion: Boolean get() = status == 400
    /** Too many questions, from this home or altogether: worth another try in a moment. */
    val isBusy: Boolean get() = status == 429 || status == 503
}

/**
 * The XrayDB servers (github.com/xraydb/xraydb, version 1.3) that tell which actors are in a paused
 * picture (port of Android XrayClient).
 */
internal class XrayClient(
    private val http: HttpClient,
    private val servers: List<String> = servers(URLS, KEY),
    /** Where the pictures are packed: they are large for the main thread. */
    private val worker: CoroutineDispatcher = Dispatchers.Default
) {
    val serverCount: Int get() = servers.size

    /**
     * Who is at [atSeconds]. Without it the server only gets ready for this video. [pictures] are all
     * that were taken there so far, [send] is what a pressed button had.
     */
    suspend fun look(
        server: Int,
        video: XrayVideo,
        atSeconds: Double? = null,
        pictures: List<XrayPicture> = emptyList(),
        send: JsonObject? = null
    ): XrayAnswer = withContext(worker) {
        val address = servers[server]
        val response = http.post("$address/look") {
            header("Accept", "application/json")
            // The first look at a title may wait for the server to learn its cast.
            timeout { requestTimeoutMillis = ANSWER_TIMEOUT_MS; socketTimeoutMillis = ANSWER_TIMEOUT_MS }
            setBody(TextContent(xrayQuestion(video, atSeconds, pictures, send).toString(), ContentType.Application.Json))
        }
        if (response.status.value !in 200..299) throw XrayException(response.status.value)
        val answer = AddonJson.parseToJsonElement(response.bodyAsText()).asObject() ?: error("Unexpected XrayDB answer")
        parseXrayAnswer(answer, address)
    }

    companion object {
        private const val ANSWER_TIMEOUT_MS = 20_000L

        /** The servers behind "In this scene", the first one that answers is used, and the key they ask for: as in the Android app. */
        const val URLS = "https://xray.slokker.cc/api,https://xray-backup.slokker.cc/api"
        const val KEY = "tKOcoUI2qNRRZ522gcvHwxypVgJKOtL4"

        /** `https://host/api/KEY` for each of the comma separated [urls], which already lead to `/api`. */
        fun servers(urls: String, key: String): List<String> = urls.split(',')
            .map { it.trim().trimEnd('/') }
            .filter { it.isNotEmpty() }
            .map { if (it.endsWith("/$key")) it else "$it/$key" }
    }
}

internal fun xrayQuestion(video: XrayVideo, atSeconds: Double?, pictures: List<XrayPicture>, send: JsonObject?): JsonObject = buildJsonObject {
    putJsonObject("ids") {
        video.imdbId?.let { put("Imdb", it) }
        video.tvdbId?.let { put("Tvdb", it) }
        video.tmdbId?.let { put("Tmdb", it) }
    }
    if (video.season != null && video.episode != null) {
        put("season", video.season)
        put("episode", video.episode)
    }
    put("length", video.lengthSeconds)
    put("language", video.language)
    atSeconds?.let { put("at", it) }
    if (pictures.isNotEmpty()) {
        put("pictures", JsonArray(pictures.map { picture ->
            buildJsonObject {
                put("at", picture.second)
                picture.jpegBase64?.let { put("image", it) }
            }
        }))
    }
    send?.forEach { (name, value) -> put(name, value) }
}

/** [server] is the address that gave the answer: some of its pictures are only there. */
internal fun parseXrayAnswer(answer: JsonObject, server: String): XrayAnswer = XrayAnswer(
    heading = answer.text("heading"),
    cards = answer.cards(server),
    credit = answer.text("credit"),
    next = answer["next"].asObject()?.let { next ->
        XrayNext(
            pictures = next["pictures"].asArray().orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull },
            width = next.number("width")?.toInt()?.coerceIn(320, 3840) ?: DEFAULT_PICTURE_WIDTH,
            waitMs = ((next.number("wait") ?: 0.0) * 1000).toLong().coerceIn(0L, 60_000L)
        )
    }
)

private const val DEFAULT_PICTURE_WIDTH = 1600

private fun JsonObject.cards(server: String): List<XrayCard> = this["cards"].asArray().orEmpty().mapNotNull { element ->
    val card = element.asObject() ?: return@mapNotNull null
    XrayCard(
        name = card.text("name") ?: return@mapNotNull null,
        picture = card.picture(server),
        line = card.text("line"),
        tmdbId = card["ids"].asObject()?.text("Tmdb")?.toIntOrNull(),
        box = card["box"].asArray().orEmpty().mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toInt() }
            .takeIf { it.size == 4 }?.let { (left, top, width, height) -> SceneFaceBox(left, top, width, height) },
        open = card["open"].asObject()?.let { XrayOpenCard(it.text("heading"), it.picture(server), it.cards(server)) },
        buttons = card["buttons"].asArray().orEmpty().mapNotNull { button ->
            val name = button.asObject()?.text("name") ?: return@mapNotNull null
            SceneButton(name, button.asObject()?.get("send").asObject() ?: return@mapNotNull null)
        }
    )
}

/** The cut-out of a face is on the server itself, for ten minutes. */
private fun JsonObject.picture(server: String): String? = text("picture")?.let { if (it.startsWith("/")) server + it else it }

private fun JsonObject.number(name: String): Double? = (this[name] as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.text(name: String): String? = nonBlank(name)?.trim()
