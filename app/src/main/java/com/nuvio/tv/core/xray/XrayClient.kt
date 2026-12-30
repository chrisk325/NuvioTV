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
internal data class XrayVideo(
    val imdbId: String? = null,
    val tvdbId: String? = null,
    val tmdbId: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val lengthSeconds: Double,
    /** Two letters: what the names of the buttons and the sentences for the viewer come in. */
    val language: String,
) {
    val isKnown: Boolean get() = imdbId != null || tvdbId != null || tmdbId != null
}

/** A picture of the video, and the [second] it really shows. Without a [jpeg] it could not be taken. */
internal class XrayPicture(val second: Double, val jpeg: ByteArray?)

/** Something to press on a card: the same question again, with [send] in it. */
data class SceneButton(val name: String, val send: JsonObject)

internal data class XrayCard(
    val name: String,
    val picture: String? = null,
    val line: String? = null,
    val tmdbId: Int? = null,
    /** Where the face is in the paused picture: left, top, width and height, in thousandths of it. */
    val box: List<Int>? = null,
    val open: XrayOpenCard? = null,
    val buttons: List<SceneButton> = emptyList(),
)

/** What a card has to open. For a face the server is not sure about: that face, and who it could be. */
internal data class XrayOpenCard(val heading: String?, val picture: String?, val cards: List<XrayCard>)

/** What the server wants before it is asked again. */
internal data class XrayNext(
    /** The seconds of the video to take pictures of. */
    val pictures: List<Double>,
    val width: Int,
    val waitMs: Long,
)

internal data class XrayAnswer(
    /** A line above the cards, or a sentence for the viewer when there are none. */
    val heading: String? = null,
    val cards: List<XrayCard> = emptyList(),
    /** Where the cast is from, which has to be shown with it. */
    val credit: String? = null,
    /** Null when the server is done. */
    val next: XrayNext? = null,
    /** What this app could do better. Not for the viewer. */
    val hint: String? = null,
)

internal class XrayException(val status: Int) : Exception("XrayDB answered $status") {
    /** Another server would say the same. */
    val isWrongQuestion: Boolean get() = status == 400

    /** Too many questions, from this home or altogether: worth another try in a moment. */
    val isBusy: Boolean get() = status == 429 || status == 503
}

/**
 * The XrayDB servers (github.com/xraydb/xraydb, version 1.3) that tell which actors are in a paused
 * picture. Their addresses and key are baked into the build, in build.gradle.kts; without any
 * it is off.
 */
internal class XrayClient(
    private val servers: List<String>,
    private val post: suspend (url: String, body: String) -> Pair<Int, String> = ::postJson,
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
        send: JsonObject? = null,
    ): XrayAnswer {
        val address = servers[server]
        val body = xrayQuestion(video, atSeconds, pictures, send).toString()
        val (status, text) = withTimeoutOrNull(AnswerTimeoutMs) { post("$address/look", body) }
            ?: error("XrayDB did not answer in time")
        if (status !in 200..299) throw XrayException(status)
        val answer = json.parseToJsonElement(text) as? JsonObject ?: error("Unexpected XrayDB answer")
        return parseXrayAnswer(answer, address)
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
        .map { url -> if (key.isBlank() || url.endsWith("/${key.trim()}")) url else "$url/${key.trim()}" }

internal fun xrayQuestion(
    video: XrayVideo,
    atSeconds: Double?,
    pictures: List<XrayPicture>,
    send: JsonObject?,
): JsonObject = buildJsonObject {
    put(
        "ids",
        buildJsonObject {
            video.imdbId?.let { put("Imdb", it) }
            video.tvdbId?.let { put("Tvdb", it) }
            video.tmdbId?.let { put("Tmdb", it) }
        },
    )
    if (video.season != null && video.episode != null) {
        put("season", video.season)
        put("episode", video.episode)
    }
    put("length", video.lengthSeconds)
    put("language", video.language)
    atSeconds?.let { put("at", it) }
    if (pictures.isNotEmpty()) {
        put(
            "pictures",
            JsonArray(
                pictures.map { picture ->
                    buildJsonObject {
                        put("at", picture.second)
                        picture.jpeg?.let { put("image", Base64.encode(it)) }
                    }
                },
            ),
        )
    }
    send?.forEach { (name, value) -> put(name, value) }
}

/** [server] is the address that gave the answer: some of its pictures are only there. */
internal fun parseXrayAnswer(answer: JsonObject, server: String): XrayAnswer = XrayAnswer(
    heading = answer.text("heading"),
    cards = answer.cards(server),
    credit = answer.text("credit"),
    next = (answer["next"] as? JsonObject)?.let { next ->
        XrayNext(
            pictures = next.array("pictures").mapNotNull { (it as? JsonPrimitive)?.doubleOrNull },
            width = next.number("width")?.toInt()?.coerceIn(320, 3840) ?: DefaultPictureWidth,
            waitMs = ((next.number("wait") ?: 0.0) * 1000).toLong().coerceIn(0L, 60_000L),
        )
    },
    hint = answer.text("hint"),
)

private const val DefaultPictureWidth = 1600

private fun JsonObject.cards(server: String): List<XrayCard> = array("cards").mapNotNull { element ->
    val card = element as? JsonObject ?: return@mapNotNull null
    XrayCard(
        name = card.text("name") ?: return@mapNotNull null,
        picture = card.picture(server),
        line = card.text("line"),
        tmdbId = (card["ids"] as? JsonObject)?.text("Tmdb")?.toIntOrNull(),
        box = card.array("box").mapNotNull { (it as? JsonPrimitive)?.doubleOrNull?.toInt() }.takeIf { it.size == 4 },
        open = (card["open"] as? JsonObject)?.let {
            XrayOpenCard(heading = it.text("heading"), picture = it.picture(server), cards = it.cards(server))
        },
        buttons = card.array("buttons").mapNotNull { button ->
            val name = (button as? JsonObject)?.text("name") ?: return@mapNotNull null
            SceneButton(name, button["send"] as? JsonObject ?: return@mapNotNull null)
        },
    )
}

/** The cut-out of a face is on the server itself, for ten minutes. */
private fun JsonObject.picture(server: String): String? =
    text("picture")?.let { if (it.startsWith("/")) server + it else it }

private fun JsonObject.array(name: String): List<JsonElement> = (this[name] as? JsonArray).orEmpty()

private fun JsonObject.number(name: String): Double? = (this[name] as? JsonPrimitive)?.doubleOrNull

private fun JsonObject.text(name: String): String? =
    (this[name] as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }
