package com.nuvio.shared.usenet

/** The release's source, as release names write it. */
enum class UsenetReleaseQuality { REMUX, BLURAY, WEB_DL, WEBRIP, HDTV, DVD, CAM, UNKNOWN }

/** What a release name says about its video (Android's StreamRankingFacts, the parts the results use). */
internal data class UsenetReleaseFacts(
    val resolution: Int,
    val quality: UsenetReleaseQuality,
    /** DV, HDR10_PLUS, HDR. */
    val visual: Set<String>,
    /** HEVC, AVC, AV1 or UNKNOWN. */
    val codec: String,
    /** Lowercase language codes in the order named (en, de, multi). */
    val languages: List<String>
) {
    companion object {
        private fun token(value: String) = Regex("(?i)(?<![a-z0-9])(?:$value)(?![a-z0-9])")
        private val RESOLUTION = Regex("(?i)(?<!\\d)(2160|1440|1080|720|576|480|360)[pi]?(?!\\d)")
        private val FOUR_K = token("4k|uhd")
        private val REMUX = token("remux|bdremux")
        private val BLURAY = token("blu-?ray|bluray|bdrip|brrip|bd25|bd50|bd66|bd100|bdmv")
        private val WEB_DL = token("web-?dl|webdl|web")
        private val WEBRIP = token("web-?rip|webrip")
        private val HDTV = token("hdtv|pdtv|dsr|tvrip")
        private val DVD = token("dvd|dvdrip|dvd5|dvd9|dvdr")
        private val CAM = token("cam|hdcam|ts|telesync|hdts|tc|telecine|scr|screener|dvdscr")
        private val DV = token("dv|dovi|dolby[ ._-]?vision")
        private val HDR10P = token("hdr10\\+|hdr10plus|hdr10p")
        private val HDR = token("hdr|hdr10|hlg")
        private val HEVC = token("hevc|[xh][ .]?265")
        private val AVC = token("avc|[xh][ .]?264")
        private val AV1 = token("av1")
        private val LANGUAGES = listOf(
            "multi" to "multi", "dual" to "multi", "english|eng" to "en", "german|ger|deu" to "de",
            "french|fre|fra|truefrench|vff|vfq|vf2" to "fr", "italian|ita" to "it",
            "spanish|spa|esp|castellano|latino" to "es", "portuguese|por|pt-?br" to "pt", "dutch|nld" to "nl",
            "polish|pol|pl" to "pl", "russian|rus" to "ru", "ukrainian|ukr" to "uk", "hindi|hin" to "hi",
            "tamil|tam" to "ta", "telugu|tel" to "te", "korean|kor" to "ko", "japanese|jpn|jap" to "ja",
            "chinese|chs|cht|mandarin|cantonese" to "zh", "turkish|tur" to "tr", "arabic|ara" to "ar",
            "swedish|swe" to "sv", "danish|dan" to "da", "norwegian|nor" to "no", "finnish|fin" to "fi",
            "nordic" to "nordic", "czech|cze|ces" to "cs", "hungarian|hun" to "hu", "greek|gre|ell" to "el",
            "hebrew|heb" to "he", "thai|tha" to "th", "vietnamese|vie" to "vi", "romanian|rum|ron" to "ro"
        ).map { (pattern, code) -> token(pattern) to code }

        fun parse(title: String): UsenetReleaseFacts {
            val tags = UsenetReleaseLabels.tags(title.take(2048))
            val resolution = RESOLUTION.find(tags)?.groupValues?.get(1)?.toInt() ?: if (FOUR_K.containsMatchIn(tags)) 2160 else 0
            val quality = when {
                REMUX.containsMatchIn(tags) -> UsenetReleaseQuality.REMUX
                CAM.containsMatchIn(tags) -> UsenetReleaseQuality.CAM
                WEBRIP.containsMatchIn(tags) -> UsenetReleaseQuality.WEBRIP
                WEB_DL.containsMatchIn(tags) -> UsenetReleaseQuality.WEB_DL
                BLURAY.containsMatchIn(tags) -> UsenetReleaseQuality.BLURAY
                HDTV.containsMatchIn(tags) -> UsenetReleaseQuality.HDTV
                DVD.containsMatchIn(tags) -> UsenetReleaseQuality.DVD
                else -> UsenetReleaseQuality.UNKNOWN
            }
            val visual = buildSet {
                if (DV.containsMatchIn(tags)) add("DV")
                if (HDR10P.containsMatchIn(tags)) add("HDR10_PLUS") else if (HDR.containsMatchIn(tags)) add("HDR")
            }
            val codec = when {
                HEVC.containsMatchIn(tags) -> "HEVC"
                AV1.containsMatchIn(tags) -> "AV1"
                AVC.containsMatchIn(tags) -> "AVC"
                else -> "UNKNOWN"
            }
            return UsenetReleaseFacts(resolution, quality, visual, codec, languagesOf(tags))
        }

        fun languagesOf(tags: String): List<String> = LANGUAGES
            .mapNotNull { (pattern, code) -> pattern.find(tags)?.let { it.range.first to code } }
            .sortedBy { it.first }.map { it.second }.distinct()
    }
}

/**
 * What a release's name says for its result's text: the streaming service of a web release, its main
 * audio track, the languages it names and its group. Tags are read from the year, episode or
 * resolution on, so words of the title (It, Max, Now) are not taken for tags.
 */
internal data class UsenetReleaseLabels(
    val service: String?,
    val audio: String?,
    val languages: List<String>,
    val group: String?
) {
    companion object {
        fun parse(title: String): UsenetReleaseLabels {
            val tags = tags(title.take(2048))
            val service = ITUNES_SOURCE_TAG.find(tags)?.let { "iTunes" }
                ?: SERVICES.firstNotNullOfOrNull { (name, pattern) -> name.takeIf { pattern.containsMatchIn(tags) } }
            return UsenetReleaseLabels(service, audio(tags),
                UsenetReleaseFacts.languagesOf(ITUNES_SOURCE_TAG.replace(tags, " ")).map { it.uppercase() },
                group(title.take(2048)))
        }

        fun group(title: String): String? {
            var name = EXTENSION.replace(title.trim(), "").trimEnd('-', ' ')
            while (true) {
                val shorter = REPOST.replace(name, "").trimEnd('-', ' ')
                if (shorter == name) break
                name = shorter
            }
            return GROUP.find(name)?.groupValues?.get(1)?.takeUnless { name.endsWith("WEB-DL", ignoreCase = true) }
        }

        fun tags(title: String): String {
            val start = listOfNotNull(
                YEAR.findAll(title).firstOrNull { it.range.first > 0 }?.range?.first,
                EPISODE.find(title)?.range?.first,
                RESOLUTION.find(title)?.range?.first
            ).minOrNull() ?: return title
            return title.substring(start)
        }

        fun quality(quality: UsenetReleaseQuality): String? = when (quality) {
            UsenetReleaseQuality.REMUX -> "Remux"
            UsenetReleaseQuality.BLURAY -> "BluRay"
            UsenetReleaseQuality.WEB_DL -> "WEB-DL"
            UsenetReleaseQuality.WEBRIP -> "WEBRip"
            UsenetReleaseQuality.HDTV -> "HDTV"
            UsenetReleaseQuality.DVD -> "DVD"
            UsenetReleaseQuality.CAM -> "CAM"
            UsenetReleaseQuality.UNKNOWN -> null
        }

        fun visual(visual: Set<String>): String? = listOfNotNull(
            "DV".takeIf { "DV" in visual },
            when { "HDR10_PLUS" in visual -> "HDR10+"; "HDR" in visual -> "HDR"; else -> null }
        ).joinToString(" ").ifEmpty { null }

        fun codec(codec: String): String? = codec.takeIf { it != "UNKNOWN" }

        /** Categorical filters use every reported track, including the channels attached to its codec. */
        fun filterTags(release: UsenetRelease): Map<UsenetCriterion, Set<String>> {
            val text = tags(release.title.take(2048))
            val facts = release.facts
            val quality = QUALITY_TYPES.firstOrNull { it.second.containsMatchIn(text) }?.first ?: when (facts.quality) {
                UsenetReleaseQuality.REMUX -> "BluRay REMUX"
                UsenetReleaseQuality.DVD -> "DVDRip"
                else -> quality(facts.quality)
            }
            val encode = codec(facts.codec) ?: OTHER_ENCODES.firstOrNull { it.second.containsMatchIn(text) }?.first
            val visual = buildSet {
                for ((name, pattern) in VISUAL_TAGS) if (pattern.containsMatchIn(text)) add(name)
                if ("DV" in facts.visual) add("DV")
                if ("HDR" in facts.visual || "HDR10_PLUS" in facts.visual || "HDR10" in this || "HDR10+" in this || "HLG" in this) add("HDR")
                if (SDR.containsMatchIn(text)) add("SDR")
                when {
                    "DV" in this && "HDR" in this -> add("HDR+DV")
                    "DV" in this -> add("DV Only")
                    "HDR" in this -> add("HDR Only")
                }
            }
            val audio = mutableSetOf<String>()
            val channels = mutableSetOf<String>()
            // The longest codec at each position, so DTS-HD MA is one track.
            for (match in TRACK.findAll(text)) {
                val found = CODECS.firstNotNullOfOrNull { (name, pattern) ->
                    pattern.matchEntire(match.value)?.let { name to it.groupValues }
                } ?: continue
                val (name, groups) = found
                audio += if (name == "LPCM") "PCM" else name
                if (groups.size > 2 && groups[1].isNotEmpty()) channels += "${groups[1]}.${groups[2]}"
            }
            if (ATMOS.containsMatchIn(text)) audio += "Atmos"
            CHANNELS.findAll(text).map { "${it.groupValues[1]}.${it.groupValues[2]}" }.filterTo(channels) { it in KNOWN_CHANNELS }
            CHANNEL_COUNT.findAll(text).mapNotNullTo(channels) { SPEAKERS[it.groupValues[1]] }
            return mapOf(UsenetCriterion.QUALITY to setOfNotNull(quality), UsenetCriterion.ENCODE to setOfNotNull(encode),
                UsenetCriterion.VISUAL to visual, UsenetCriterion.AUDIO to audio, UsenetCriterion.CHANNEL to channels)
        }

        private val QUALITY_TYPES by lazy { listOf(
            "DVD REMUX" to token("dvd[ ._-]?remux|remux[ ._-]?dvd"),
            "HC HD-Rip" to token("hc[ ._-]?hd[ ._-]?rip"), "HDRip" to token("hd[ ._-]?rip"),
            "TS" to token("telesync|hdts|ts"), "TC" to token("telecine|hdtc|tc"), "SCR" to token("dvd[ ._-]?scr|scr|screener")
        ) }
        private val OTHER_ENCODES by lazy { listOf("VC-1" to token("vc[ ._-]?1"), "XviD" to token("xvid"),
            "DivX" to token("divx"), "MPEG-4" to token("mpeg[ ._-]?4")) }
        private val VISUAL_TAGS by lazy { listOf(
            "HDR10+" to token("hdr10(?:[+]|plus)"), "HDR10" to token("hdr10(?![+])"), "HLG" to token("hlg"),
            "10bit" to token("10[ ._-]?bit"), "3D" to token("3d"), "IMAX" to token("imax"),
            "AI" to token("ai"), "Upscaled" to token("upscal(?:e|ed)"), "H-OU" to token("h[ ._-]?ou"),
            "H-SBS" to token("h[ ._-]?sbs")
        ) }
        private val SDR by lazy { token("sdr") }
        /** Any codec, so each position is matched once by the longest one. */
        private val TRACK by lazy { Regex(CODECS.joinToString("|") { "(?:" + it.second.pattern.removePrefix("(?i)") + ")" }, RegexOption.IGNORE_CASE) }

        fun languages(codes: List<String>): String? = when {
            codes.isEmpty() -> null
            codes.size <= 2 -> codes.joinToString("+")
            else -> codes.take(2).joinToString("+") + " +${codes.size - 2}"
        }

        private fun audio(tags: String): String? {
            val found = CODECS.firstNotNullOfOrNull { (name, pattern) -> pattern.find(tags)?.let { name to it } }
            val channels = found?.second?.let { match -> match.groupValues[1].takeIf { it.isNotEmpty() }?.let { "$it.${match.groupValues[2]}" } }
                ?: CHANNELS.findAll(tags).map { "${it.groupValues[1]}.${it.groupValues[2]}" }.firstOrNull { it in KNOWN_CHANNELS }
                ?: CHANNEL_COUNT.find(tags)?.let { SPEAKERS[it.groupValues[1]] }
            return listOfNotNull(found?.first, channels, "Atmos".takeIf { ATMOS.containsMatchIn(tags) })
                .joinToString(" ").ifEmpty { null }
        }

        private fun token(value: String) = Regex("(?i)(?<![a-z0-9])(?:$value)(?![a-z0-9])")
        private val YEAR = Regex("(?<![0-9a-zA-Z])(?:19|20)[0-9]{2}(?![0-9a-zA-Z])")
        private val EPISODE = Regex("(?i)(?<![a-z0-9])s[0-9]{1,3}(?:[ ._-]?e[0-9]{1,4})?(?![a-z0-9])")
        private val RESOLUTION = Regex("(?i)(?<![0-9a-z])(?:2160|1440|1080|720|576|480|360|240|144)[pi](?![a-z0-9])|(?<![a-z0-9])(?:4k|uhd)(?![a-z0-9])")
        private val EXTENSION = Regex("(?i)\\.(?:mkv|mp4|m2ts|ts|nzb)$")
        private val REPOST = Regex("(?i)(?:-(?:xpost|repost|postbot|xsp|obfuscated|scrambled|asrequested|" +
            "alternativetorequested|rakuv[a-z0-9]*|buymore|4p|4planet|chamele0n|whiterev)|\\[[^\\]]{1,20}\\])$")
        private val GROUP = Regex("(?i)-((?:D-Z0N3)|[a-z0-9][a-z0-9._]{1,31})$")
        private val SERVICES = listOf(
            "Prime" to token("amzn"), "Netflix" to token("nf"), "Apple TV+" to token("atvp"),
            "Disney+" to token("dsnp"), "Max" to token("hmax|max"), "Hulu" to token("hulu"),
            "Peacock" to token("pcok"), "Paramount+" to token("pmtp"), "Crunchyroll" to token("cr"),
            "Stan" to token("stan")
        )
        private fun audioCodec(value: String) =
            Regex("(?i)(?<![a-z0-9])(?:$value)(?:[ ._-]?([1-8])[ ._]([0-2]))?(?![a-z0-9])")
        private val CODECS = listOf(
            "TrueHD" to audioCodec("true[ ._-]?hd"),
            "DTS:X" to audioCodec("dts[ ._:-]?x"),
            "DTS-HD MA" to audioCodec("dts[ ._-]?hd[ ._-]?ma|dts[ ._-]?ma"),
            "DTS-HD" to audioCodec("dts[ ._-]?hd(?:[ ._-]?hra)?"),
            "DD+" to audioCodec("ddp|dd\\+|e[ ._-]?ac[ ._-]?3"),
            "DD" to audioCodec("dd|ac[ ._-]?3"),
            "DTS-ES" to audioCodec("dts[ ._-]?es"),
            "DTS" to audioCodec("dts"),
            "FLAC" to audioCodec("flac"),
            "LPCM" to audioCodec("l?pcm"),
            "AAC" to audioCodec("aac"),
            "Opus" to audioCodec("opus")
        )
        private val CHANNELS = Regex("(?<![0-9])(?<![0-9][ ._])([1-8])[ ._]([0-2])(?![0-9])(?![ ._][0-9])")
        private val KNOWN_CHANNELS = setOf("1.0", "2.0", "2.1", "5.1", "6.1", "7.1")
        private val CHANNEL_COUNT = token("([2678])ch")
        private val SPEAKERS = mapOf("2" to "2.0", "6" to "5.1", "7" to "6.1", "8" to "7.1")
        private val ATMOS = token("atmos")
    }
}
