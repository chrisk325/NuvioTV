package com.nuvio.tv.core.usenet

import android.content.Context
import com.nuvio.tv.core.streams.StreamRankingFacts
import java.util.Locale
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * RemuxDB: what other players read from a release's file when they played it (its video, HDR,
 * audio tracks and languages), looked up by the title's IMDb id and matched to a Usenet result by
 * its indexer and the release's id there, as AIOStreams does. What a release's name says can be
 * wrong or missing; a probe of the file is not. Lookups go to the RemuxDB server set in the Usenet
 * settings and carry the title's IMDb id (and episode) and a random id for this install.
 */
object RemuxDb {
    const val DEFAULT_URL = "https://remuxdb.1632022.xyz"

    /** The indexers RemuxDB names, by the domain their API and NZB links are on (AIOStreams' list). */
    private val INDEXERS = mapOf(
        "abnzb.com" to "abnzb", "althub.co.za" to "althub", "amenzb.moe" to "amenzb",
        "animetosho.org" to "animetosho", "animetosho.net" to "animetosho", "aninzb.moe" to "aninzb",
        "clubnzb.com" to "clubnzb", "digitalcarnage.info" to "digitalcarnage", "dognzb.cr" to "dognzb",
        "drunkenslug.com" to "drunkenslug", "gingadaddy.com" to "gingadaddy", "miatrix.com" to "miatrix",
        "newzbay.cc" to "newzbay", "ninjacentral.co.za" to "ninjacentral", "nzbatlas.com" to "nzbatlas",
        "nzb.life" to "nzb_life", "nzbfinder.ws" to "nzbfinder", "nzbgeek.info" to "nzbgeek",
        "nzbnest.com" to "nzbnest", "nzbnoob.com" to "nzbnoob", "nzbplanet.net" to "nzbplanet",
        "nzbstars.com" to "nzbstars", "pourcesoir.in" to "pourcesoir", "squareeyed.org" to "squareeyed",
        "tabula-rasa.pw" to "tabula_rasa", "torbox.app" to "torbox", "treasure-maps.com" to "treasure_maps",
        "usenet-crawler.com" to "usenet_crawler", "videothek.io" to "videothek",
    )

    private const val CACHE_TTL_MS = 6 * 60 * 60 * 1000L
    private const val NEGATIVE_TTL_MS = 30 * 60 * 1000L
    private const val ERROR_TTL_MS = 60 * 1000L
    private const val TIMEOUT_MS = 2_000L
    private const val MAX_CACHED = 200

    private val json = Json { ignoreUnknownKeys = true }
    private val http = OkHttpClient.Builder().connectTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS)
        .readTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).callTimeout(TIMEOUT_MS, TimeUnit.MILLISECONDS).build()
    private val cache = object : LinkedHashMap<String, Pair<Long, List<RemuxDbVersion>>>(32, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Pair<Long, List<RemuxDbVersion>>>) = size > MAX_CACHED
    }
    private val lock = Mutex()

    /** The RemuxDB name of the indexer [url] is on; null when RemuxDB does not know it. */
    fun indexerOf(url: String?): String? {
        val host = url?.toHttpUrlOrNull()?.host?.lowercase(Locale.ROOT) ?: return null
        return INDEXERS.entries.firstOrNull { (domain, _) -> host == domain || host.endsWith(".$domain") }?.value
    }

    /** The release's id on its indexer: the link's `id`, or a 32–40 digit hex name in its path. */
    fun guidOf(url: String?): String? {
        val parsed = url?.toHttpUrlOrNull() ?: return null
        parsed.queryParameter("id")?.takeIf { it.isNotBlank() }?.let { return it }
        return GUID_IN_PATH.find(parsed.encodedPath)?.groupValues?.get(1)
    }

    private val GUID_IN_PATH = Regex("/([a-fA-F0-9]{32,40})(?:[./]|$)")

    /** The IMDb id, season and episode of a Stremio video id such as tt0903747:1:2; null for any other id. */
    fun videoOf(videoId: String, season: Int? = null, episode: Int? = null): Triple<String, Int?, Int?>? {
        val parts = videoId.trim().split(':')
        val imdb = parts.firstOrNull()?.takeIf { it.matches(Regex("tt\\d+")) } ?: return null
        val s = season ?: parts.getOrNull(1)?.toIntOrNull()
        val e = episode ?: parts.getOrNull(2)?.toIntOrNull()
        // RemuxDB rejects a season or episode on its own.
        return if ((s == null) != (e == null)) null else Triple(imdb, s, e)
    }

    /**
     * The versions of a movie, or of an episode, RemuxDB has probes of; empty when it has none, the
     * lookup failed or took over two seconds. Cached for six hours, half an hour when it has none.
     */
    suspend fun versions(context: Context, baseUrl: String, imdbId: String, season: Int?, episode: Int?): List<RemuxDbVersion> {
        val base = baseUrl.trim().trimEnd('/').ifEmpty { DEFAULT_URL }
        val id = if (season != null && episode != null) "$imdbId:$season:$episode" else imdbId
        val key = "$base|$id"
        lock.withLock { cache[key]?.takeIf { it.first > System.currentTimeMillis() }?.let { return it.second } }
        val found = withTimeoutOrNull(TIMEOUT_MS + 500) { fetch(context, base, id) }
        val ttl = when {
            found == null -> ERROR_TTL_MS
            found.isEmpty() -> NEGATIVE_TTL_MS
            else -> CACHE_TTL_MS
        }
        lock.withLock { cache[key] = (System.currentTimeMillis() + ttl) to found.orEmpty() }
        return found.orEmpty()
    }

    private suspend fun fetch(context: Context, base: String, id: String): List<RemuxDbVersion>? {
        val url = "$base/api/media/${java.net.URLEncoder.encode(id, "UTF-8")}/versions".toHttpUrlOrNull() ?: return null
        val request = Request.Builder().url(url).header("x-client-id", clientId(context))
            .header("Accept", "application/json").build()
        val body = try {
            withContext(Dispatchers.IO) { call(request) }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { return null } ?: return emptyList()
        return try { parse(body) } catch (_: Exception) { null }
    }

    /** The body of a found answer; null for 404 (none). */
    private suspend fun call(request: Request): String? = suspendCancellableCoroutine { continuation ->
        val call = http.newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { if (continuation.isActive) continuation.resumeWith(Result.failure(e)) }
            override fun onResponse(call: Call, response: Response) {
                response.use {
                    val result = when {
                        it.code == 404 -> Result.success(null)
                        it.isSuccessful -> Result.success(it.body?.string().orEmpty())
                        else -> Result.failure(IOException("RemuxDB answered ${it.code}"))
                    }
                    if (continuation.isActive) continuation.resumeWith(result)
                }
            }
        })
    }

    @Volatile private var id: String? = null

    /** A random id for this install, which RemuxDB asks every client for. */
    private fun clientId(context: Context): String = id ?: synchronized(this) {
        id ?: context.getSharedPreferences("remuxdb", Context.MODE_PRIVATE).let { prefs ->
            prefs.getString("client_id", null) ?: "nuvio-tv-${UUID.randomUUID()}".also { prefs.edit().putString("client_id", it).apply() }
        }.also { id = it }
    }

    internal fun parse(body: String): List<RemuxDbVersion> {
        val array = json.parseToJsonElement(body) as? JsonArray ?: return emptyList()
        return array.mapNotNull { element ->
            val version = element as? JsonObject ?: return@mapNotNull null
            RemuxDbVersion(
                sources = (version["sources"] as? JsonArray).orEmpty().mapNotNull { source ->
                    (source as? JsonObject)?.let {
                        RemuxDbSource(it.string("kind").orEmpty(), it.string("indexer"), it.string("indexer_guid"),
                            it.string("filename"), it.string("torrent_info_hash"), it.long("torrent_file_idx")?.toInt())
                    }
                },
                tracks = (version["tracks"] as? JsonArray).orEmpty().mapNotNull { track ->
                    (track as? JsonObject)?.let {
                        RemuxDbTrack(kind = it.string("kind").orEmpty(), codec = it.string("codec"), profile = it.string("profile"),
                            language = it.string("language"), title = it.string("title"),
                            isDefault = it.bool("is_default"), isExternal = it.bool("is_external"),
                            width = it.long("width")?.toInt(), height = it.long("height")?.toInt(),
                            bitDepth = it.long("bit_depth")?.toInt(), colorTransfer = it.string("color_transfer"),
                            dvProfile = it.long("dv_profile")?.toInt(), hdr10Plus = it.bool("hdr10_plus_present"),
                            channels = it.long("channels")?.toInt(), channelLayout = it.string("channel_layout"))
                    }
                },
                container = version.string("container"),
                duration = (version["duration"] as? JsonPrimitive)?.doubleOrNull,
                size = version.long("size"),
                bitrate = version.long("bitrate"),
                chapters = (version["chapters"] as? JsonArray)?.isNotEmpty() == true,
            )
        }
    }

    private fun JsonObject.string(key: String): String? =
        (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull && it.isString }?.content
    private fun JsonObject.long(key: String): Long? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }?.longOrNull
    private fun JsonObject.bool(key: String): Boolean = (this[key] as? JsonPrimitive)?.booleanOrNull == true
    private fun JsonArray?.orEmpty(): List<JsonElement> = this ?: emptyList()

    /**
     * [groups] with each addon's Usenet release RemuxDB has a probe of carrying it, its summary added to
     * the description. Built-in indexer results are left alone: the search attaches theirs.
     */
    suspend fun enrichAddonStreams(
        context: Context,
        groups: List<com.nuvio.tv.domain.model.AddonStreams>,
        videoId: String,
        season: Int?,
        episode: Int?
    ): List<com.nuvio.tv.domain.model.AddonStreams> {
        fun wanted(s: com.nuvio.tv.domain.model.Stream) =
            s.isUsenet() && s.builtInUsenetRank == null && s.remuxDb == null && indexerOf(s.nzbUrl) != null
        if (groups.none { g -> g.streams.any(::wanted) }) return groups
        val settings = withContext(Dispatchers.IO) { UsenetSettings.read(context) }
        if (!settings.remuxDb) return groups
        val (imdb, s, e) = videoOf(videoId, season, episode) ?: return groups
        val versions = versions(context, settings.remuxDbUrl, imdb, s, e)
        if (versions.isEmpty()) return groups
        return groups.map { group ->
            if (group.streams.none(::wanted)) group
            else group.copy(streams = group.streams.map { stream ->
                val probe = if (wanted(stream)) match(versions, stream.nzbUrl)?.probe else null
                if (probe == null) stream
                else stream.copy(remuxDb = probe, description = listOfNotNull(
                    stream.description?.takeIf { it.isNotBlank() }, probe.summary().takeIf { it.isNotBlank() }
                ).joinToString("\n").ifEmpty { null })
            })
        }
    }

    /** The version [nzbUrl] is a probe of, by its indexer and its id there; null when none is. */
    fun match(versions: List<RemuxDbVersion>, nzbUrl: String?, infoUrl: String? = null): RemuxDbVersion? {
        if (versions.isEmpty()) return null
        for (url in listOf(nzbUrl, infoUrl)) {
            val indexer = indexerOf(url) ?: continue
            val guid = guidOf(url) ?: continue
            versions.firstOrNull { v -> v.sources.any { it.indexer == indexer && it.guid.equals(guid, ignoreCase = true) } }
                ?.let { return it }
        }
        return null
    }
}

data class RemuxDbSource(val kind: String, val indexer: String?, val guid: String?, val filename: String?,
    val infoHash: String?, val fileIdx: Int?)

data class RemuxDbTrack(
    val kind: String, val codec: String?, val profile: String?, val language: String?, val title: String?,
    val isDefault: Boolean, val isExternal: Boolean, val width: Int?, val height: Int?, val bitDepth: Int?,
    val colorTransfer: String?, val dvProfile: Int?, val hdr10Plus: Boolean, val channels: Int?, val channelLayout: String?
)

data class RemuxDbVersion(
    val sources: List<RemuxDbSource>,
    val tracks: List<RemuxDbTrack>,
    val container: String? = null,
    val duration: Double? = null,
    val size: Long? = null,
    val bitrate: Long? = null,
    val chapters: Boolean = false,
) {
    /** What the probe says, as Nuvio shows and ranks it. */
    val probe: RemuxDbProbe by lazy(LazyThreadSafetyMode.PUBLICATION) { RemuxDbProbe.of(this) }
}

/** A release's file as RemuxDB probed it, in the terms of Nuvio's ranking and labels. */
data class RemuxDbProbe(
    /** 2160, 1080, 720, …; 0 when it has no video track. */
    val resolution: Int,
    /** HEVC, AVC, AV1 or UNKNOWN, as [StreamRankingFacts.codec]. */
    val codec: String,
    /** As [StreamRankingFacts.visual]: DV, HDR, HDR10_PLUS, HDR_DV, DV_ONLY, SDR, NO_HDR_LABEL. */
    val visual: Set<String>,
    /** As [StreamRankingFacts.audio]: ATMOS, TRUEHD, DTS_HD, DDP, AAC. */
    val audio: Set<String>,
    /** The best audio track, as release names write it: "TrueHD 7.1 Atmos". */
    val audioLabel: String?,
    /** Audio and subtitle languages, as the language settings' codes (en, de, pt-BR). */
    val audioLanguages: Set<String>,
    val subtitleLanguages: Set<String>,
    val bitDepth: Int?,
) {
    /** [facts] with what the probe knows in place of what the name says. */
    fun applyTo(facts: StreamRankingFacts): StreamRankingFacts = facts.copy(
        resolution = resolution.takeIf { it > 0 } ?: facts.resolution,
        codec = codec.takeIf { it != "UNKNOWN" } ?: facts.codec,
        visual = if (resolution > 0) visual else facts.visual,
        audio = if (audio.isNotEmpty()) audio else facts.audio,
        knownLanguages = audioLanguages.map { it.substringBefore('-').lowercase(Locale.ROOT) }.toSet()
            .takeIf { it.isNotEmpty() } ?: facts.knownLanguages,
    )

    /** One line for a result's details: "2160p HEVC 10-bit DV HDR10 • TrueHD 7.1 Atmos • EN, DE • Subs EN". */
    fun summary(): String = listOfNotNull(
        listOfNotNull(resolution.takeIf { it > 0 }?.let { if (it >= 2160) "4K" else "${it}p" },
            codec.takeIf { it != "UNKNOWN" }, bitDepth?.takeIf { it > 8 }?.let { "$it-bit" },
            UsenetReleaseLabels.visual(visual)).joinToString(" ").ifEmpty { null },
        audioLabel,
        audioLanguages.takeIf { it.isNotEmpty() }?.joinToString(", ") { it.uppercase(Locale.ROOT) },
        subtitleLanguages.takeIf { it.isNotEmpty() }?.let { subs ->
            "Subs " + subs.take(MAX_SUBTITLES).joinToString(", ") { it.uppercase(Locale.ROOT) } +
                if (subs.size > MAX_SUBTITLES) " +${subs.size - MAX_SUBTITLES}" else ""
        },
    ).joinToString(" • ")

    companion object {
        private const val MAX_SUBTITLES = 4

        fun of(version: RemuxDbVersion): RemuxDbProbe {
            val video = version.tracks.firstOrNull { it.kind == "video" && it.isDefault }
                ?: version.tracks.filter { it.kind == "video" }.maxByOrNull { (it.width ?: 0) * (it.height ?: 0) }
            val audios = version.tracks.filter { it.kind == "audio" }
            val subtitles = version.tracks.filter { it.kind == "subtitle" && !it.isExternal }
            val transfer = video?.colorTransfer?.lowercase(Locale.ROOT).orEmpty()
            val dv = video?.dvProfile != null
            val hdr = transfer == "smpte2084" || transfer == "arib-std-b67" || video?.hdr10Plus == true
            val visual = if (video == null) emptySet() else buildSet {
                if (dv) { add("DV"); add(if (hdr) "HDR_DV" else "DV_ONLY") }
                if (hdr) add("HDR")
                if (video.hdr10Plus) add("HDR10_PLUS")
                if (!dv && !hdr) { add("SDR"); add("NO_HDR_LABEL") }
            }
            val audioTags = buildSet {
                for (track in audios) {
                    val kind = audioKind(track)
                    if (atmos(track)) add("ATMOS")
                    when (kind) {
                        "TrueHD" -> add("TRUEHD")
                        "DTS-HD MA", "DTS:X", "DTS-HD HRA" -> add("DTS_HD")
                        "DD+" -> add("DDP")
                        "AAC" -> add("AAC")
                    }
                }
            }
            val best = audios.maxWithOrNull(compareBy<RemuxDbTrack> { it.isDefault }
                .thenBy { AUDIO_RANK.indexOf(audioKind(it)).let { rank -> if (rank < 0) AUDIO_RANK.size else rank }.unaryMinus() }
                .thenBy { it.channels ?: 0 })
            return RemuxDbProbe(
                resolution = video?.let { resolution(it.width ?: 0, it.height ?: 0) } ?: 0,
                codec = when (video?.codec?.lowercase(Locale.ROOT)) {
                    "hevc", "h265" -> "HEVC"
                    "h264", "avc", "avc1" -> "AVC"
                    "av1" -> "AV1"
                    else -> "UNKNOWN"
                },
                visual = visual,
                audio = audioTags,
                audioLabel = best?.let { track ->
                    listOfNotNull(audioKind(track), channels(track), "Atmos".takeIf { atmos(track) }).joinToString(" ")
                },
                audioLanguages = audios.mapNotNull { language(it.language) }.toCollection(LinkedHashSet()),
                subtitleLanguages = subtitles.mapNotNull { language(it.language) }.toCollection(LinkedHashSet()),
                bitDepth = video?.bitDepth,
            )
        }

        /** Best first, as release names rank them. */
        private val AUDIO_RANK = listOf("TrueHD", "DTS:X", "DTS-HD MA", "FLAC", "PCM", "DTS-HD HRA", "DD+", "DTS", "DD", "Opus", "AAC", "MP3")

        private fun audioKind(track: RemuxDbTrack): String? {
            val codec = track.codec?.lowercase(Locale.ROOT) ?: return null
            val profile = track.profile?.lowercase(Locale.ROOT).orEmpty()
            return when {
                codec == "truehd" -> "TrueHD"
                codec == "dts" && "dts:x" in profile -> "DTS:X"
                codec == "dts" && ("ma" in profile || "master" in profile) -> "DTS-HD MA"
                codec == "dts" && ("hra" in profile || "high res" in profile) -> "DTS-HD HRA"
                codec == "dts" -> "DTS"
                codec == "eac3" -> "DD+"
                codec == "ac3" -> "DD"
                codec == "aac" -> "AAC"
                codec == "flac" -> "FLAC"
                codec == "opus" -> "Opus"
                codec == "mp3" -> "MP3"
                codec.startsWith("pcm") -> "PCM"
                else -> codec.uppercase(Locale.ROOT)
            }
        }

        private fun atmos(track: RemuxDbTrack) = listOfNotNull(track.profile, track.title)
            .any { it.contains("atmos", ignoreCase = true) } || track.profile?.contains("JOC", ignoreCase = true) == true

        private fun channels(track: RemuxDbTrack): String? = when (val n = track.channels ?: return null) {
            in 1..2 -> "$n.0"
            else -> "${n - 1}.1"
        }

        private fun resolution(width: Int, height: Int): Int = when {
            width >= 3200 || height >= 1800 -> 2160
            width >= 2200 || height >= 1300 -> 1440
            width >= 1800 || height >= 900 -> 1080
            width >= 1200 || height >= 650 -> 720
            height >= 540 -> 576
            height >= 400 || width >= 640 -> 480
            height > 0 -> 360
            else -> 0
        }

        private val ISO3 = Locale.getISOLanguages().associateBy { Locale(it).isO3Language }
        private val BIBLIOGRAPHIC = mapOf("ger" to "de", "fre" to "fr", "chi" to "zh", "dut" to "nl", "cze" to "cs",
            "gre" to "el", "per" to "fa", "rum" to "ro", "slo" to "sk", "ice" to "is", "mac" to "mk", "may" to "ms",
            "arm" to "hy", "geo" to "ka", "alb" to "sq", "baq" to "eu", "bur" to "my", "tib" to "bo", "wel" to "cy")

        /** An ISO 639 code or a name as the language settings' code; null for und, zxx and other unknowns. */
        internal fun language(value: String?): String? {
            val code = value?.trim()?.lowercase(Locale.ROOT)?.replace('_', '-')?.takeIf { it.isNotEmpty() } ?: return null
            if (code in setOf("und", "zxx", "mis", "mul", "unknown")) return null
            val base = code.substringBefore('-')
            return when {
                base.length == 2 -> base
                base.length == 3 -> BIBLIOGRAPHIC[base] ?: ISO3[base]
                else -> NewznabLanguages.parse(listOf(code)).firstOrNull()
            }
        }
    }
}
