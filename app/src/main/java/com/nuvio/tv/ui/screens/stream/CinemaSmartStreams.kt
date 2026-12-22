package com.nuvio.tv.ui.screens.stream

import android.app.ActivityManager
import android.content.Context
import android.hardware.display.DisplayManager
import android.media.MediaCodecList
import android.os.Build
import android.view.Display
import androidx.compose.runtime.Immutable
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import java.util.Locale
import kotlin.math.log2
import kotlin.math.min

/*
 * Best match and the smart filters of the Choose a Source page, ported from the mobile app: what a
 * stream's text says about it (resolution, HDR, codec, audio, source, size, whether it plays at
 * once), a score for how well it suits this TV, and the filters the list can be narrowed by.
 */

internal enum class SmartResolution(val lines: Int, val label: String) {
    SD(480, "SD"),
    HD720(720, "720p"),
    FHD1080(1080, "1080p"),
    UHD4K(2160, "4K"),
}

internal enum class SmartHdr(val rank: Int, val label: String) {
    HDR10(1, "HDR10"),
    HDR10_PLUS(2, "HDR10+"),
    DOLBY_VISION(3, "Dolby Vision"),
}

internal enum class SmartCodec(val label: String) {
    HEVC("HEVC"),
    H264("H.264"),
    AV1("AV1"),
    OTHER("Other"),
}

internal enum class SmartAudio(val label: String) {
    ATMOS("Atmos"),
    DOLBY_DIGITAL("DD+ / DD 5.1"),
    DTS_TRUEHD("DTS / TrueHD"),
    STEREO("Stereo"),
}

internal enum class SmartSource(val rank: Int, val label: String) {
    HDTV(1, "HDTV"),
    WEBRIP(2, "WEBRip"),
    WEBDL(3, "WEB-DL"),
    BLURAY(4, "Blu-ray"),
    REMUX(5, "Remux"),
}

internal enum class SmartInstant { YES, NO, UNKNOWN }

internal enum class SmartHdrFilter(val label: String) {
    DOLBY_VISION("Dolby Vision"),
    HDR10("HDR10 / HDR10+"),
    SDR("SDR"),
}

@Immutable
internal data class SmartStreamInfo(
    val resolution: SmartResolution?,
    val hdr: SmartHdr?,
    val codec: SmartCodec?,
    val audio: Set<SmartAudio>,
    val source: SmartSource?,
    val sizeBytes: Long?,
    val instant: SmartInstant,
    val isLowQuality: Boolean,
    val languages: Set<String>,
    val multiAudio: Boolean,
)

/** "4K · Dolby Vision · Atmos · Remux · 18.2 GB": the strongest facts about a stream, in order. */
internal fun bestMatchQualityLine(info: SmartStreamInfo): String = listOfNotNull(
    info.resolution?.label,
    info.hdr?.label,
    when {
        SmartAudio.ATMOS in info.audio -> SmartAudio.ATMOS.label
        SmartAudio.DTS_TRUEHD in info.audio -> SmartAudio.DTS_TRUEHD.label
        SmartAudio.DOLBY_DIGITAL in info.audio -> SmartAudio.DOLBY_DIGITAL.label
        else -> null
    },
    info.source?.takeIf { it == SmartSource.REMUX || it == SmartSource.BLURAY }?.label,
    info.sizeBytes?.let(::formatSmartSize),
).joinToString(" · ")

internal fun formatSmartSize(bytes: Long): String {
    val gb = bytes / 1_000_000_000.0
    return if (gb >= 1.0) {
        val tenths = (gb * 10).toLong()
        "${tenths / 10}.${tenths % 10} GB"
    } else {
        "${(bytes / 1_000_000.0).toLong()} MB"
    }
}

internal object SmartStreamQuality {
    private const val B = "(?<![a-z0-9])"
    private const val E = "(?![a-z0-9])"

    private val res4k = Regex("${B}(2160p|4k|uhd|3840x2160)$E")
    private val res1080 = Regex("${B}(1080p|1080i|fhd|1920x1080)$E")
    private val res720 = Regex("${B}(720p|1280x720)$E")
    private val resSd = Regex("${B}(480p|576p|360p|sd|dvdrip|dvd)$E")

    private val dolbyVision = Regex("${B}(dv|dovi|dolby ?vision)$E")
    private val hdr10Plus = Regex("${B}(hdr10\\+|hdr10plus|hdr10p)")
    private val hdr10 = Regex("${B}(hdr10|hdr|hlg)$E")

    private val hevc = Regex("${B}(hevc|x265|h ?265)$E")
    private val h264 = Regex("${B}(avc|x264|h ?264)$E")
    private val av1 = Regex("${B}av1$E")
    private val otherCodec = Regex("${B}(vp9|xvid|divx|mpeg2)$E")

    private val atmos = Regex("${B}atmos$E")
    private val dolbyDigital = Regex("${B}(ddp|dd\\+|eac3|e ac 3|ac3|dd|dolby digital( plus)?)")
    private val dtsTrueHd = Regex("${B}(dts|truehd|true hd)")
    private val stereo = Regex("${B}(2 0|2ch|stereo)$E")
    private val surround = Regex("${B}(5 1|7 1|6ch|8ch)$E")
    private val aac = Regex("${B}aac")

    private val remux = Regex("${B}remux$E")
    private val bluray = Regex("${B}(bluray|blu ray|bdrip|brrip|bd)$E")
    private val webdl = Regex("${B}(web dl|webdl|web)$E")
    private val webrip = Regex("${B}(webrip|web rip)$E")
    private val hdtv = Regex("${B}(hdtv|pdtv|dsr)$E")
    private val lowQuality = Regex("${B}(cam|camrip|hdcam|hdts|telesync|hdtc|telecine|scr|screener|dvdscr|r5)$E")

    private val instantMarkers = Regex("(\\+]|⚡|${B}(instant|cached)$E)")
    private val notInstantMarkers = Regex("(⬇|⏳|${B}(download|uncached|not cached)$E)")
    private val sizePattern = Regex("(\\d+(?:[.,]\\d+)?)\\s?(tb|gb|gib|mb|mib)$E")
    private val separators = Regex("[._\\-\\[\\]()|/,:]+")

    private val languageTokens: Map<String, String> = buildMap {
        fun add(code: String, vararg tokens: String) = tokens.forEach { put(it, code) }
        add("en", "eng", "english")
        add("it", "ita", "italian", "italiano")
        add("es", "spa", "spanish", "espanol", "español", "castellano", "latino")
        add("fr", "fre", "fra", "french", "francais", "français", "vff", "vfq", "truefrench")
        add("de", "ger", "deu", "german", "deutsch")
        add("pt", "por", "portuguese", "portugues", "português", "dublado")
        add("id", "ind", "indonesian", "indonesia")
        add("ja", "jpn", "japanese")
        add("ko", "kor", "korean")
        add("zh", "zho", "chinese", "mandarin", "cantonese")
        add("hi", "hin", "hindi")
        add("ru", "rus", "russian")
        add("ar", "ara", "arabic")
        add("tr", "tur", "turkish")
        add("nl", "dut", "nld", "dutch")
        add("pl", "pol", "polish")
        add("sv", "swe", "swedish")
        add("th", "tha", "thai")
        add("vi", "vie", "vietnamese")
        add("ms", "msa", "malay")
        add("ta", "tam", "tamil")
        add("te", "tel", "telugu")
        add("uk", "ukr", "ukrainian")
        add("he", "heb", "hebrew")
        add("cs", "cze", "ces", "czech")
        add("hu", "hun", "hungarian")
        add("el", "gre", "ell", "greek")
        add("da", "dan", "danish")
        add("no", "nor", "norwegian")
        add("fi", "fin", "finnish")
        add("ro", "rum", "ron", "romanian")
    }
    private val flagCodes: Map<String, String> = mapOf(
        "🇬🇧" to "en", "🇺🇸" to "en", "🇮🇹" to "it", "🇪🇸" to "es", "🇲🇽" to "es",
        "🇫🇷" to "fr", "🇩🇪" to "de", "🇵🇹" to "pt", "🇧🇷" to "pt", "🇮🇩" to "id",
        "🇯🇵" to "ja", "🇰🇷" to "ko", "🇨🇳" to "zh", "🇹🇼" to "zh", "🇭🇰" to "zh",
        "🇮🇳" to "hi", "🇷🇺" to "ru", "🇸🇦" to "ar", "🇹🇷" to "tr", "🇳🇱" to "nl",
        "🇵🇱" to "pl", "🇸🇪" to "sv", "🇹🇭" to "th", "🇻🇳" to "vi", "🇲🇾" to "ms",
        "🇺🇦" to "uk", "🇮🇱" to "he", "🇨🇿" to "cs", "🇭🇺" to "hu", "🇬🇷" to "el",
        "🇩🇰" to "da", "🇳🇴" to "no", "🇫🇮" to "fi", "🇷🇴" to "ro",
    )
    private val multiTokens = setOf("multi", "dual", "multiaudio", "dualaudio")

    private const val CACHE_LIMIT = 3000
    private val cache = LinkedHashMap<Stream, SmartStreamInfo>()

    fun cached(stream: Stream): SmartStreamInfo {
        synchronized(cache) { cache[stream] }?.let { return it }
        val info = read(stream)
        synchronized(cache) {
            if (cache.size >= CACHE_LIMIT) cache.remove(cache.keys.first())
            cache[stream] = info
        }
        return info
    }

    fun read(stream: Stream): SmartStreamInfo {
        val raw = buildList {
            stream.behaviorHints?.filename?.let(::add)
            stream.name?.let(::add)
            stream.title?.let(::add)
            stream.description?.let(::add)
            stream.badges.forEach { add(it.name) }
        }.filter { it.isNotBlank() }.joinToString(" ").lowercase(Locale.ROOT)
        val text = raw.replace(separators, " ")
        val tokens = text.split(' ').filter { it.isNotBlank() }
        val languages = linkedSetOf<String>()
        flagCodes.forEach { (flag, code) -> if (raw.contains(flag)) languages += code }
        tokens.forEach { token -> languageTokens[token]?.let(languages::add) }
        return SmartStreamInfo(
            resolution = when {
                res4k.containsMatchIn(text) -> SmartResolution.UHD4K
                res1080.containsMatchIn(text) -> SmartResolution.FHD1080
                res720.containsMatchIn(text) -> SmartResolution.HD720
                resSd.containsMatchIn(text) -> SmartResolution.SD
                stream.qualityValue >= 2160 -> SmartResolution.UHD4K
                stream.qualityValue >= 1080 -> SmartResolution.FHD1080
                stream.qualityValue >= 720 -> SmartResolution.HD720
                stream.qualityValue > 0 -> SmartResolution.SD
                else -> null
            },
            hdr = when {
                dolbyVision.containsMatchIn(text) -> SmartHdr.DOLBY_VISION
                hdr10Plus.containsMatchIn(text) -> SmartHdr.HDR10_PLUS
                hdr10.containsMatchIn(text) -> SmartHdr.HDR10
                else -> null
            },
            codec = when {
                av1.containsMatchIn(text) -> SmartCodec.AV1
                hevc.containsMatchIn(text) -> SmartCodec.HEVC
                h264.containsMatchIn(text) -> SmartCodec.H264
                otherCodec.containsMatchIn(text) -> SmartCodec.OTHER
                else -> null
            },
            audio = buildSet {
                if (atmos.containsMatchIn(text)) add(SmartAudio.ATMOS)
                if (dolbyDigital.containsMatchIn(text)) add(SmartAudio.DOLBY_DIGITAL)
                if (dtsTrueHd.containsMatchIn(text)) add(SmartAudio.DTS_TRUEHD)
                if (stereo.containsMatchIn(text) || (aac.containsMatchIn(text) && !surround.containsMatchIn(text))) {
                    add(SmartAudio.STEREO)
                }
            },
            source = when {
                remux.containsMatchIn(text) -> SmartSource.REMUX
                bluray.containsMatchIn(text) -> SmartSource.BLURAY
                webrip.containsMatchIn(text) -> SmartSource.WEBRIP
                webdl.containsMatchIn(text) -> SmartSource.WEBDL
                hdtv.containsMatchIn(text) -> SmartSource.HDTV
                else -> null
            },
            sizeBytes = stream.behaviorHints?.videoSize?.takeIf { it > 0 } ?: readSize(raw),
            instant = readInstant(stream, raw),
            isLowQuality = lowQuality.containsMatchIn(text) && !webdl.containsMatchIn(text) && !bluray.containsMatchIn(text),
            languages = languages,
            multiAudio = tokens.any { it in multiTokens },
        )
    }

    private fun readSize(raw: String): Long? {
        val match = sizePattern.find(raw) ?: return null
        val number = match.groupValues[1].replace(',', '.').toDoubleOrNull() ?: return null
        val multiplier = when (match.groupValues[2]) {
            "tb" -> 1_000_000_000_000.0
            "gb", "gib" -> 1_000_000_000.0
            else -> 1_000_000.0
        }
        return (number * multiplier).toLong().takeIf { it > 0 }
    }

    private fun readInstant(stream: Stream, raw: String): SmartInstant {
        // The user's own media server.
        if (stream.serverTarget != null) return SmartInstant.YES
        when (stream.debridCacheStatus?.state) {
            StreamDebridCacheState.CACHED -> return SmartInstant.YES
            StreamDebridCacheState.NOT_CACHED -> return SmartInstant.NO
            else -> Unit
        }
        if (notInstantMarkers.containsMatchIn(raw)) return SmartInstant.NO
        if (instantMarkers.containsMatchIn(raw)) return SmartInstant.YES
        if (!stream.isTorrent() && !stream.isUsenet() && !stream.getStreamUrl().isNullOrBlank()) return SmartInstant.YES
        if (stream.needsLocalDebridResolve()) return SmartInstant.NO
        return SmartInstant.UNKNOWN
    }
}

/** What this TV can show and decode, read once. */
internal data class SmartDeviceProfile(
    val lines: Int,
    val hdrFormats: Set<SmartHdr>,
    val hevcHardware: Boolean,
    val av1Hardware: Boolean,
    val memoryMb: Int,
    val languages: List<String>,
) {
    val ampleMemory: Boolean get() = memoryMb >= 3000
    val maxComfortableLines: Int get() = if (lines >= 2160 && memoryMb >= 1500) 2160 else 1080

    companion object {
        @Volatile
        private var cached: SmartDeviceProfile? = null

        fun of(context: Context): SmartDeviceProfile = cached ?: read(context.applicationContext).also { cached = it }

        private fun read(context: Context): SmartDeviceProfile {
            val display = runCatching {
                context.getSystemService(DisplayManager::class.java)?.getDisplay(Display.DEFAULT_DISPLAY)
            }.getOrNull()
            val lines = runCatching {
                display?.supportedModes?.maxOfOrNull { minOf(it.physicalWidth, it.physicalHeight) }
            }.getOrNull()?.takeIf { it > 0 } ?: 1080
            val hdr: Set<SmartHdr> = runCatching { hdrFormatsOf(display) }.getOrDefault(emptySet())
            val decoders = runCatching {
                MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.filter { !it.isEncoder && isHardware(it) }
            }.getOrDefault(emptyList())
            fun decodes(mime: String) = decoders.any { info -> info.supportedTypes.any { it.equals(mime, true) } }
            val memoryMb = runCatching {
                val info = ActivityManager.MemoryInfo()
                context.getSystemService(ActivityManager::class.java)?.getMemoryInfo(info)
                (info.totalMem / (1024 * 1024)).toInt()
            }.getOrNull()?.takeIf { it > 0 } ?: 2048
            val languages = runCatching {
                val list = context.resources.configuration.locales
                (0 until list.size()).map { list[it].language }
            }.getOrDefault(emptyList()).filter { it.isNotBlank() }.distinct()
            return SmartDeviceProfile(
                lines = lines,
                hdrFormats = hdr,
                hevcHardware = decoders.isEmpty() || decodes("video/hevc"),
                av1Hardware = decodes("video/av01"),
                memoryMb = memoryMb,
                languages = languages,
            )
        }

        /** The HDR formats [display] says it can show. */
        @Suppress("DEPRECATION")
        private fun hdrFormatsOf(display: Display?): Set<SmartHdr> {
            val types: IntArray = display?.hdrCapabilities?.supportedHdrTypes ?: return emptySet()
            val formats = HashSet<SmartHdr>()
            for (type in types) {
                when (type) {
                    Display.HdrCapabilities.HDR_TYPE_DOLBY_VISION -> formats.add(SmartHdr.DOLBY_VISION)
                    Display.HdrCapabilities.HDR_TYPE_HDR10 -> formats.add(SmartHdr.HDR10)
                    Display.HdrCapabilities.HDR_TYPE_HDR10_PLUS -> formats.add(SmartHdr.HDR10_PLUS)
                }
            }
            return formats
        }

        private fun isHardware(info: android.media.MediaCodecInfo): Boolean =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) info.isHardwareAccelerated
            else !info.name.startsWith("OMX.google.", true) && !info.name.startsWith("c2.android.", true)
    }
}

internal object SmartStreamRanking {
    private const val HEAVY_4K_MBPS = 40.0

    fun score(
        info: SmartStreamInfo,
        device: SmartDeviceProfile,
        isEpisode: Boolean,
        limit: SmartResolutionLimit = SmartResolutionLimit.AUTO
    ): Double {
        val runtimeSeconds = if (isEpisode) 45 * 60 else 120 * 60
        val targetLines = when (limit) {
            SmartResolutionLimit.AUTO -> min(device.lines, device.maxComfortableLines)
            SmartResolutionLimit.P1080 -> 1080
            SmartResolutionLimit.P4K -> 2160
        }
        // Asking for 4K overrides what this TV says it can show.
        val mostLines = if (limit == SmartResolutionLimit.P4K) 2160 else device.maxComfortableLines
        val (sweetLow, sweetHigh) = when {
            targetLines <= 800 -> 1.5 to 5.0
            targetLines <= 1300 -> 4.0 to 12.0
            targetLines <= 1700 -> 6.0 to 25.0
            else -> 12.0 to 40.0
        }
        var score = 0.0

        score += when (info.instant) {
            SmartInstant.YES -> 40.0
            SmartInstant.UNKNOWN -> 15.0
            SmartInstant.NO -> 0.0
        }

        val lines = info.resolution?.lines
        score += if (lines == null) 15.0 else 30.0 * min(lines, targetLines).toDouble() / targetLines
        if (limit == SmartResolutionLimit.P1080 && lines != null && lines > 1080) score -= 25.0
        if (lines != null && lines > mostLines) score -= 60.0

        val mbps = info.sizeBytes?.let { it * 8.0 / runtimeSeconds / 1_000_000.0 }
        score += when {
            mbps == null -> 4.0
            mbps < sweetLow -> 10.0 * mbps / sweetLow
            mbps <= sweetHigh -> 10.0
            else -> 10.0 - min(40.0, 10.0 * log2(mbps / sweetHigh))
        }

        score += when (info.codec) {
            SmartCodec.AV1 -> when {
                device.av1Hardware -> 6.0
                lines != null && lines >= 2160 -> -50.0
                else -> -30.0
            }
            SmartCodec.HEVC -> if (device.hevcHardware) 6.0 else -30.0
            SmartCodec.H264 -> 4.0
            SmartCodec.OTHER -> -5.0
            null -> 0.0
        }

        val hdr = info.hdr
        if (hdr != null && device.hdrFormats.isNotEmpty()) {
            score += when {
                hdr in device.hdrFormats -> 10.0 + 4.0 * hdr.rank
                hdr == SmartHdr.DOLBY_VISION -> -10.0
                else -> 4.0
            }
        }

        if (!device.ampleMemory && lines != null && lines >= 2160) {
            val heavy = info.source == SmartSource.REMUX || (mbps != null && mbps > HEAVY_4K_MBPS)
            if (heavy) score -= 20.0
        }

        score += when (info.source) {
            SmartSource.REMUX, SmartSource.BLURAY, SmartSource.WEBDL -> 6.0
            SmartSource.WEBRIP -> 3.0
            SmartSource.HDTV -> 1.0
            null -> 2.0
        }
        score += when {
            SmartAudio.ATMOS in info.audio || SmartAudio.DOLBY_DIGITAL in info.audio -> 3.0
            info.audio.isNotEmpty() -> 1.0
            else -> 0.0
        }

        score += languageScore(info, device.languages)

        if (info.isLowQuality) score -= 100.0
        return score
    }

    private fun languageScore(info: SmartStreamInfo, preferred: List<String>): Double {
        val primary = preferred.firstOrNull() ?: return 0.0
        val secondary = preferred.drop(1).toSet()
        val codes = if (primary == "en" && info.languages.isEmpty() && !info.multiAudio) setOf("en") else info.languages
        return when {
            primary in codes -> 30.0
            codes.any { it in secondary } -> 20.0
            info.multiAudio && codes.isEmpty() -> 8.0
            codes.isNotEmpty() -> -25.0
            else -> 0.0
        }
    }

    /** The stream that suits this TV best, leaving out cams and the like while anything else is there. */
    fun best(
        streams: List<Stream>,
        device: SmartDeviceProfile,
        isEpisode: Boolean,
        limit: SmartResolutionLimit = SmartResolutionLimit.AUTO
    ): Stream? {
        val scored = streams.mapIndexed { index, stream ->
            Triple(stream, SmartStreamQuality.cached(stream), index)
        }
        val decent = scored.filterNot { it.second.isLowQuality }.ifEmpty { scored }
        return decent.maxWithOrNull(
            compareBy<Triple<Stream, SmartStreamInfo, Int>> { score(it.second, device, isEpisode, limit) }.thenByDescending { it.third }
        )?.first
    }
}

@Immutable
internal data class SmartStreamFilters(
    val resolutions: Set<SmartResolution> = emptySet(),
    val hdr: Set<SmartHdrFilter> = emptySet(),
    val codecs: Set<SmartCodec> = emptySet(),
    val audio: Set<SmartAudio> = emptySet(),
    val sources: Set<SmartSource> = emptySet(),
    val maxSizeGb: Int? = null,
    val instantOnly: Boolean = false,
    val hideLowQuality: Boolean = true,
) {
    /** How many choices differ from the defaults. */
    val activeCount: Int
        get() = resolutions.size + hdr.size + codecs.size + audio.size + sources.size +
            (if (maxSizeGb != null) 1 else 0) + (if (instantOnly) 1 else 0) + (if (!hideLowQuality) 1 else 0)

    /** Whether anything is taken out of the list beyond the default low-quality rule. */
    val narrows: Boolean
        get() = resolutions.isNotEmpty() || hdr.isNotEmpty() || codecs.isNotEmpty() || audio.isNotEmpty() ||
            sources.isNotEmpty() || maxSizeGb != null || instantOnly

    fun matches(info: SmartStreamInfo): Boolean {
        if (hideLowQuality && info.isLowQuality) return false
        if (instantOnly && info.instant != SmartInstant.YES) return false
        if (resolutions.isNotEmpty() && info.resolution !in resolutions) return false
        if (hdr.isNotEmpty()) {
            val kind = when (info.hdr) {
                SmartHdr.DOLBY_VISION -> SmartHdrFilter.DOLBY_VISION
                SmartHdr.HDR10, SmartHdr.HDR10_PLUS -> SmartHdrFilter.HDR10
                null -> SmartHdrFilter.SDR
            }
            if (kind !in hdr) return false
        }
        if (codecs.isNotEmpty() && info.codec !in codecs) return false
        if (audio.isNotEmpty() && audio.none { it in info.audio }) return false
        if (sources.isNotEmpty() && info.source !in sources) return false
        val maxGb = maxSizeGb
        if (maxGb != null) {
            val size = info.sizeBytes ?: return false
            if (size > maxGb * 1_000_000_000L) return false
        }
        return true
    }

    companion object {
        /** Everything the add-ons sent, for when smart sorting is off. */
        val Off = SmartStreamFilters(hideLowQuality = false)

        /** The sizes, in GB, a list can be kept under. */
        val SizeChoicesGb = listOf(5, 10, 20, 30)

        val Saver = androidx.compose.runtime.saveable.Saver<SmartStreamFilters, String>(
            save = { encode(it) },
            restore = { decode(it) }
        )

        fun encode(f: SmartStreamFilters): String = listOf(
            "res=${f.resolutions.joinToString(",") { it.name }}",
            "hdr=${f.hdr.joinToString(",") { it.name }}",
            "codec=${f.codecs.joinToString(",") { it.name }}",
            "audio=${f.audio.joinToString(",") { it.name }}",
            "source=${f.sources.joinToString(",") { it.name }}",
            "maxgb=${f.maxSizeGb ?: ""}",
            "instant=${if (f.instantOnly) 1 else 0}",
            "lowq=${if (f.hideLowQuality) 1 else 0}",
        ).joinToString(";")

        fun decode(value: String?): SmartStreamFilters {
            if (value.isNullOrBlank()) return SmartStreamFilters()
            val map = value.split(';').mapNotNull { part ->
                val index = part.indexOf('=')
                if (index <= 0) null else part.substring(0, index) to part.substring(index + 1)
            }.toMap()
            return SmartStreamFilters(
                resolutions = enumSet(map["res"]),
                hdr = enumSet(map["hdr"]),
                codecs = enumSet(map["codec"]),
                audio = enumSet(map["audio"]),
                sources = enumSet(map["source"]),
                maxSizeGb = map["maxgb"]?.toIntOrNull(),
                instantOnly = map["instant"] == "1",
                hideLowQuality = map["lowq"] != "0",
            )
        }

        private inline fun <reified T : Enum<T>> enumSet(value: String?): Set<T> {
            if (value.isNullOrBlank()) return emptySet()
            val names = value.split(',').toSet()
            return enumValues<T>().filter { it.name in names }.toSet()
        }
    }
}

internal fun <T> Set<T>.toggle(value: T): Set<T> = if (value in this) this - value else this + value

/** Quality tiers a source card's edge tells apart at a glance, as on mobile. */
internal enum class StreamQualityTier { Premium, High, Standard }

internal fun streamQualityTier(info: SmartStreamInfo): StreamQualityTier? = when {
    info.hdr == SmartHdr.DOLBY_VISION -> StreamQualityTier.Premium
    info.resolution == SmartResolution.UHD4K && info.hdr != null -> StreamQualityTier.Premium
    info.resolution == SmartResolution.UHD4K || info.resolution == SmartResolution.FHD1080 -> StreamQualityTier.High
    info.resolution != null -> StreamQualityTier.Standard
    else -> null
}

internal fun StreamQualityTier.edgeColor(): androidx.compose.ui.graphics.Color = when (this) {
    StreamQualityTier.Premium -> androidx.compose.ui.graphics.Color(0xFFE8C46A)
    StreamQualityTier.High -> androidx.compose.ui.graphics.Color(0xFFC9CED6)
    StreamQualityTier.Standard -> androidx.compose.ui.graphics.Color.White.copy(alpha = 0.22f)
}

/** Whether every word of [query] is somewhere in what the stream says about itself. */
internal fun Stream.matchesSearch(query: String): Boolean {
    val terms = query.trim().lowercase(Locale.ROOT).split(' ').filter { it.isNotEmpty() }
    if (terms.isEmpty()) return true
    val haystack = buildString {
        name?.let { append(it).append(' ') }
        title?.let { append(it).append(' ') }
        description?.let { append(it).append(' ') }
        pluginSourceName?.let { append(it).append(' ') }
        append(addonName).append(' ')
        behaviorHints?.filename?.let { append(it).append(' ') }
        badges.forEach { append(it.name).append(' ') }
    }.lowercase(Locale.ROOT)
    return terms.all { haystack.contains(it) }
}
