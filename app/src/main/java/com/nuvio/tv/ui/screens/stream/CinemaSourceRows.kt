package com.nuvio.tv.ui.screens.stream

import androidx.compose.runtime.Immutable
import com.nuvio.tv.core.streams.StreamRankingFacts
import com.nuvio.tv.core.streams.StreamReleaseQuality
import com.nuvio.tv.domain.model.Stream

/** A result as the Cinema page shows it: what the release name and the add-on's text say about it. */
@Immutable
internal class CinemaSource(
    val key: String,
    val stream: Stream,
    /** Lines of picture height; 0 when nothing says. */
    val height: Int,
    val release: StreamReleaseQuality,
    val codec: String?,
    val picture: List<String>,
    val sound: List<String>,
    /** Two-letter codes, plus "multi" and "dual". */
    val languages: List<String>,
    val sizeBytes: Long?,
    val seeders: Int?,
    val name: String,
    val fileName: String
) {
    val heightLabel: String? get() = heightLabel(height)

    /** Kept here so a card or a filter need not hash the whole stream to look it up. */
    val info: SmartStreamInfo by lazy { SmartStreamQuality.cached(stream) }

    /** An add-on's donation or chat invite rather than something to play. */
    val isSupportAsk: Boolean by lazy {
        sizeBytes == null && fileName.isEmpty() &&
            listOfNotNull(stream.name, stream.title, stream.description).any { SupportAsk.containsMatchIn(it) }
    }

    /** Reads what sorting, filtering and drawing need; call it off the main thread. */
    fun prepare() {
        info
        isSupportAsk
    }

    companion object {
        fun heightLabel(height: Int): String? = when {
            height >= 2160 -> "4K"
            height > 0 -> "${height}p"
            else -> null
        }
    }
}

/**
 * [ADDON_ORDER] keeps the streams as the add-ons returned them, grouped by add-on. [BEST_MATCH] puts
 * first what suits this TV best, by the score [pick] is given.
 */
internal enum class CinemaSourceSort { BEST_MATCH, RECOMMENDED, ADDON_ORDER, QUALITY, LARGEST, SMALLEST }

/** [known] holds rows made before, so a new batch of results only costs the new ones. */
internal fun cinemaSources(streams: List<Stream>, known: MutableMap<Stream, CinemaSource>): List<CinemaSource> {
    val used = HashSet<String>(streams.size)
    return streams.map { stream ->
        val source = known[stream] ?: describe(stream).also { known[stream] = it }
        if (used.add(source.key)) source
        else {
            var copy = 2
            while (!used.add("${source.key}#$copy")) copy++
            source.withKey("${source.key}#$copy")
        }
    }
}

private fun tier(h: Int): Int = when {
    h >= 2160 -> 100000 + h
    h >= 1080 -> 50000 + h
    else -> h
}

internal fun List<CinemaSource>.pick(
    height: Int?,
    language: String?,
    sort: CinemaSourceSort,
    score: (CinemaSource) -> Double = { 0.0 }
): List<CinemaSource> {
    val kept = if (height == null && language == null) this else filter {
        (height == null || it.height == height) &&
            (language == null || language in it.languages)
    }
    val sorted = when (sort) {
        CinemaSourceSort.BEST_MATCH -> kept.map { it to score(it) }.sortedByDescending { it.second }.map { it.first }
        CinemaSourceSort.RECOMMENDED -> kept.sortedByDescending { tier(it.height) }
        CinemaSourceSort.ADDON_ORDER -> kept
        CinemaSourceSort.QUALITY -> kept.sortedByDescending { it.height }
        CinemaSourceSort.LARGEST -> kept.sortedByDescending { it.sizeBytes ?: -1L }
        CinemaSourceSort.SMALLEST -> kept.sortedBy { it.sizeBytes ?: Long.MAX_VALUE }
    }
    // An add-on's donation or chat invite is not a source, so it goes under all of them.
    val (asks, sources) = sorted.partition { it.isSupportAsk }
    return if (asks.isEmpty()) sorted else sources + asks
}

private val SupportAsk =
    Regex("""donat|support (the|this|our) (project|add-?on|development)|support us|buy me a coffee|ko-?fi|patreon|join (the|our) (discord|telegram)""", RegexOption.IGNORE_CASE)

private fun CinemaSource.withKey(key: String) = CinemaSource(
    key, stream, height, release, codec, picture, sound, languages, sizeBytes, seeders, name, fileName
)

private fun describe(stream: Stream): CinemaSource {
    val texts = listOfNotNull(stream.name, stream.title, stream.description).filter { it.isNotBlank() }
    val fileName = stream.behaviorHints?.filename?.takeIf { it.isNotBlank() }
        ?: texts.asSequence().flatMap { it.lineSequence() }.map { it.trim() }.firstOrNull { ReleaseLine.containsMatchIn(it) }
        ?: ""
    val everything = texts.joinToString(" ")
    val file = StreamRankingFacts.parse(fileName)
    val said = StreamRankingFacts.parse(everything)
    val visual = file.visual + said.visual
    val audio = file.audio + said.audio
    return CinemaSource(
        key = stream.stableKey(),
        stream = stream,
        height = file.resolution.takeIf { it > 0 } ?: said.resolution.takeIf { it > 0 } ?: stream.qualityValue.coerceAtLeast(0),
        release = file.quality.takeIf { it != StreamReleaseQuality.UNKNOWN } ?: said.quality,
        codec = (file.codec.takeIf { it != "UNKNOWN" } ?: said.codec.takeIf { it != "UNKNOWN" })
            ?.let { if (it == "AVC") "H.264" else it },
        picture = buildList {
            if ("DV" in visual) add("Dolby Vision")
            if ("HDR10_PLUS" in visual) add("HDR10+") else if ("HDR" in visual) add("HDR")
        },
        sound = buildList {
            if ("TRUEHD" in audio) add("TrueHD")
            if ("DTS_HD" in audio) add("DTS-HD")
            if ("DDP" in audio) add("Dolby Digital Plus")
            if ("ATMOS" in audio) add("Atmos")
            if ("AAC" in audio && size == 0) add("AAC")
        },
        languages = languagesIn("$fileName $everything"),
        sizeBytes = stream.behaviorHints?.videoSize?.takeIf { it > 0 } ?: sizeIn(everything),
        seeders = Seeders.find(everything)?.groupValues?.get(1)?.toIntOrNull(),
        name = texts.firstOrNull()?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() } ?: "",
        fileName = fileName
    )
}

private val ReleaseLine = Regex("(?i)\\.(mkv|mp4|avi|m2ts)\\b|\\b(2160|1080|720|480)p\\b.*[._-]")
private val Seeders = Regex("(?:👤|👥|🌱|(?i:seeds?:|seeders?:))\\s*(\\d{1,6})")
private val Size = Regex("(?i)(\\d+(?:[.,]\\d+)?)\\s?(GB|GiB|MB|MiB)\\b")

private fun sizeIn(text: String): Long? {
    val match = Size.find(text) ?: return null
    val amount = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
    val unit = if (match.groupValues[2].startsWith("G", ignoreCase = true)) 1_073_741_824.0 else 1_048_576.0
    return (amount * unit).toLong().takeIf { it > 0 }
}

private val MoreLanguages = listOf(
    "ta" to "tamil|tam", "te" to "telugu|tel", "ml" to "malayalam|mal", "kn" to "kannada|kan",
    "bn" to "bengali|ben", "pa" to "punjabi|pan", "mr" to "marathi|mar", "ur" to "urdu|urd"
).map { (code, words) -> code to Regex("(?i)(?:^|[^a-z0-9])(?:$words)(?:\\z|[^a-z0-9])") }

private val FlagLanguage = mapOf(
    "GB" to "en", "US" to "en", "IN" to "hi", "FR" to "fr", "DE" to "de", "ES" to "es", "MX" to "es", "IT" to "it",
    "JP" to "ja", "KR" to "ko", "CN" to "zh", "RU" to "ru", "PT" to "pt", "BR" to "pt", "NL" to "nl", "PL" to "pl",
    "TR" to "tr", "UA" to "uk", "SA" to "ar", "IL" to "he"
)
private val Flag = Regex("\uD83C([\uDDE6-\uDDFF])\uD83C([\uDDE6-\uDDFF])")

private fun languagesIn(text: String): List<String> = buildSet {
    addAll(StreamRankingFacts.languagesOf(text))
    MoreLanguages.forEach { (code, pattern) -> if (pattern.containsMatchIn(text)) add(code) }
    Flag.findAll(text).forEach { match ->
        val country = match.groupValues.drop(1).joinToString("") { ('A' + (it[0].code - 0xDDE6)).toString() }
        FlagLanguage[country]?.let(::add)
    }
}.toList()

/** The Choose a Source order for other menus: 4K, then Full HD, then the rest, add-on support asks last. */
internal fun orderedForMenu(streams: List<Stream>): List<Stream> =
    cinemaSources(streams, HashMap()).pick(null, null, CinemaSourceSort.RECOMMENDED).map { it.stream }
