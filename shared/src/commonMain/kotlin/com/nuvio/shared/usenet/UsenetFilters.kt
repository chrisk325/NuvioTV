package com.nuvio.shared.usenet

import kotlinx.serialization.Serializable

/**
 * One category's filter rules (Android's UsenetFilterRules): [required] keeps releases matching any
 * value, [excluded] hides releases with an excluded tag, [included] keeps a match through the other
 * rules and limits, and [preferred] orders values within the category.
 */
@Serializable
data class UsenetFilterRules(
    val required: List<String> = emptyList(),
    val excluded: List<String> = emptyList(),
    val included: List<String> = emptyList(),
    val preferred: List<String> = emptyList(),
    val sortEnabled: Boolean = true
) {
    val filters get() = required.isNotEmpty() || excluded.isNotEmpty()
    val isEmpty get() = required.isEmpty() && excluded.isEmpty() && included.isEmpty() && preferred.isEmpty()

    fun needsOriginal(sortActive: Boolean) = "original" in required || "original" in excluded ||
        "original" in included || (sortActive && "original" in preferred)

    private fun matches(tags: Set<String>, choice: String, language: Boolean, originalLanguage: String?) =
        if (language) tags.any { languageMatches(it, choice, originalLanguage) } else choice in tags

    internal fun includes(tags: Set<String>, language: Boolean, originalLanguage: String?) =
        included.any { matches(tags, it, language, originalLanguage) }

    internal fun allows(tags: Set<String>, language: Boolean, originalLanguage: String?): Boolean {
        if (required.isNotEmpty() && required.none { matches(tags, it, language, originalLanguage) }) return false
        // For languages, every reported language of the track type must be excluded.
        return if (language) tags.any { tag -> excluded.none { languageMatches(tag, it, originalLanguage) } }
            else tags.none { it in excluded }
    }

    internal fun rank(tags: Set<String>, language: Boolean, originalLanguage: String?): Int =
        preferred.indexOfFirst { matches(tags, it, language, originalLanguage) }.let { if (it < 0) preferred.size else it }
}

/** Which list of a category a value is in (the settings editor moves values between them). */
enum class UsenetFilterList { REQUIRED, EXCLUDED, INCLUDED, PREFERRED }

@Serializable
enum class UsenetCriterion(val choices: List<String> = emptyList()) {
    RESOLUTION(listOf("2160p", "1440p", "1080p", "720p", "576p", "480p", "360p", "240p", "144p", "Unknown")),
    QUALITY(listOf("BluRay REMUX", "BluRay", "WEB-DL", "WEBRip", "HDRip", "HC HD-Rip", "DVD REMUX", "DVDRip", "HDTV", "CAM", "TS", "TC", "SCR", "Unknown")),
    ENCODE(listOf("AV1", "HEVC", "AVC", "VC-1", "XviD", "DivX", "MPEG-4", "Unknown")),
    VISUAL(listOf("HDR+DV", "DV Only", "HDR Only", "HDR10+", "HDR10", "DV", "HDR", "HLG", "10bit", "3D", "IMAX", "AI", "Upscaled", "SDR", "H-OU", "H-SBS", "Unknown")),
    AUDIO(listOf("Atmos", "DD+", "DD", "DTS:X", "DTS-HD MA", "DTS-HD", "DTS-ES", "DTS", "TrueHD", "PCM", "Opus", "FLAC", "AAC", "Unknown")),
    CHANNEL(listOf("1.0", "2.0", "2.1", "5.1", "6.1", "7.1", "Unknown")),
    AUDIO_LANGUAGE, SUBTITLE_LANGUAGE, INDEXER, SIZE, AGE, INDEXER_PRIORITY;

    val language get() = this == AUDIO_LANGUAGE || this == SUBTITLE_LANGUAGE
    val categorical get() = this != SIZE && this != AGE && this != INDEXER_PRIORITY

    val title: String get() = when (this) {
        RESOLUTION -> "Resolution"
        QUALITY -> "Quality"
        ENCODE -> "Encode"
        VISUAL -> "Visual tags"
        AUDIO -> "Audio tags"
        CHANNEL -> "Audio channels"
        AUDIO_LANGUAGE -> "Audio language"
        SUBTITLE_LANGUAGE -> "Subtitle language"
        INDEXER -> "Indexer"
        SIZE -> "Size"
        AGE -> "Age"
        INDEXER_PRIORITY -> "Indexer priority"
    }

    internal fun tags(release: UsenetRelease): Set<String> = when (this) {
        AUDIO_LANGUAGE -> release.audioTags
        SUBTITLE_LANGUAGE -> release.subtitleTags
        INDEXER -> setOf(release.indexerId)
        RESOLUTION -> setOf(if (release.resolution > 0) "${release.resolution}p" else "Unknown")
        else -> release.filterTags[this].orEmpty().ifEmpty { setOf("Unknown") }
    }

    companion object {
        /** The categories with filter lists, in the settings' order. */
        val filterable: List<UsenetCriterion> get() = entries.filter { it.categorical }
        val all: List<UsenetCriterion> get() = entries
        fun named(name: String): UsenetCriterion? = entries.firstOrNull { it.name == name }
    }
}

/** A value a category's lists can hold, with the text the settings show for it. */
data class UsenetFilterOption(val value: String, val title: String)

/** The values offered for [criterion] (indexers by name, languages and their tags by name). */
fun UsenetCriterion.options(config: UsenetSourceConfiguration): List<UsenetFilterOption> {
    if (this == UsenetCriterion.INDEXER) return config.indexers.map { UsenetFilterOption(it.id, it.name) }
    if (!language) return choices.map { UsenetFilterOption(it, it) }
    return buildList {
        add(UsenetFilterOption("dual", "Dual audio"))
        add(UsenetFilterOption("dubbed", "Dubbed"))
        add(UsenetFilterOption("multi", "Multi"))
        add(UsenetFilterOption("original", "Original language"))
        add(UsenetFilterOption("unknown", "Unknown"))
        addAll(USENET_LANGUAGES.map { UsenetFilterOption(it.code, it.name) }.sortedBy { it.title })
    }
}

/** Filters and preference order over a configuration's rules (Android's UsenetResultOrder). */
internal class UsenetResultOrder(config: UsenetSourceConfiguration, seasonEpisodes: Map<Int, Int>?) {
    private val rules: Map<UsenetCriterion, UsenetFilterRules> =
        UsenetCriterion.entries.filter { it.categorical }.associateWith(config::rules)
    private val include = rules.filterValues { it.included.isNotEmpty() }
    private val restrictions: Map<UsenetCriterion, UsenetFilterRules> = rules.filterValues { it.filters }

    fun includes(release: UsenetRelease) = include.any { (key, rules) ->
        rules.includes(key.tags(release), key.language, release.originalLanguage)
    }

    fun allows(release: UsenetRelease) = restrictions.all { (key, rules) ->
        rules.allows(key.tags(release), key.language, release.originalLanguage)
    }

    val comparator: Comparator<UsenetRelease>? = config.effectivePriority.mapNotNull { key ->
        when (key) {
            UsenetCriterion.SIZE -> numeric(config.smallestFirst) { it.episodeSize(seasonEpisodes) }
            UsenetCriterion.AGE -> numeric(config.oldestFirst) { it.publishedAt }
            UsenetCriterion.INDEXER_PRIORITY -> {
                val order = config.indexers.associate { it.id to it.priority }
                compareBy { release: UsenetRelease -> order[release.indexerId] ?: Int.MAX_VALUE }
            }
            else -> rules.getValue(key).takeIf { it.preferred.isNotEmpty() }?.let { selected ->
                compareBy { release: UsenetRelease -> selected.rank(key.tags(release), key.language, release.originalLanguage) }
            }
        }
    }.reduceOrNull { first, next -> first.then(next) }

    private fun numeric(ascending: Boolean, value: (UsenetRelease) -> Long): Comparator<UsenetRelease> =
        compareBy { release ->
            val n = value(release)
            when {
                n <= 0 -> Long.MAX_VALUE
                ascending -> n
                else -> -n
            }
        }
}

/** The case-sensitive iTunes source tag can appear alongside a separate Italian language tag. */
internal val ITUNES_SOURCE_TAG = Regex("(?<![A-Za-z0-9])iT(?![A-Za-z0-9])")

/** Maps indexer track labels to the language codes the settings offer (Android's NewznabLanguages). */
internal object NewznabLanguages {
    private val aliases: Map<String, String> = buildMap {
        putAll(LANGUAGE_NAME_ALIASES)
        putAll(LANGUAGE_OVERRIDES)
        for (language in USENET_LANGUAGES) {
            put(language.code.lowercase(), language.code)
            val name = language.name.lowercase()
            put(name, language.code)
            if (name.substringBefore(" (") !in this) put(name.substringBefore(" ("), language.code.substringBefore('-'))
        }
        put("multi", "multi")
        put("multi audio", "multi")
        put("multi subs", "multi")
        put("dual", "dual")
        put("dual audio", "dual")
        put("dubbed", "dubbed")
        put("original", "original")
        put("zh-hans", "zh-CN")
        put("zh-hant", "zh-TW")
    }

    private fun tag(pattern: String) = Regex("(?i)(?<![\\p{L}\\p{N}])(?:$pattern)(?![\\p{L}\\p{N}])")
    private val multiSubs = tag("multi[ ._-]*sub(?:title)?s?")
    private val audioTags = mapOf(
        "dual" to tag("dual(?:[ ._-]*(?:audio|aac2?|ac3))?"),
        "multi" to tag("multi(?:[ ._-]*audio)?"),
        "dubbed" to tag("dub(?:s|bed|bing)?")
    )
    private val yearOrEpisode = tag("(?:19|20)[0-9]{2}|s[0-9]{1,2}(?:e[0-9]{1,3})?")
    private val resolution = tag("[0-9]{3,4}[pi]|4k")
    private val words = Regex("[\\p{L}]+")

    fun releaseTags(release: UsenetRelease, subtitles: Boolean): Set<String> = buildSet {
        val reported = if (subtitles) release.subtitleLanguages else release.audioLanguages
        addAll(reported)
        val title = yearOrEpisode.find(release.title)?.let { release.title.substring(it.range.last + 1) } ?: release.title
        if (subtitles) {
            if (multiSubs.containsMatchIn(title)) add("multi")
        } else {
            val audioTitle = multiSubs.replace(title, " ")
            for ((code, pattern) in audioTags) if (pattern.containsMatchIn(audioTitle)) add(code)
            if (reported.isEmpty()) {
                // Short language codes in a movie's own title are often just ordinary words.
                val languageTitle = ITUNES_SOURCE_TAG.replace(audioTitle, " ")
                val start = if (title != release.title) 0 else resolution.find(languageTitle)?.range?.last ?: languageTitle.length
                for (word in words.findAll(languageTitle)) {
                    val token = word.value.lowercase()
                    if ((word.range.first >= start || token.length >= 3) && token !in audioTags && token != "original") {
                        aliases[token]?.let { add(it.lowercase()) }
                    }
                }
            }
        }
        if (isEmpty()) add("unknown")
    }

    fun parse(attributes: List<String>): Set<String> = buildSet {
        for (attribute in attributes) {
            for (value in attribute.split(',', ';', '/', '|')) {
                val label = value.trim().lowercase().replace('_', '-')
                // Some indexers send labels such as "Portuguese (BR)" or "Arabic (SA)".
                val base = label.substringBefore('(').substringBefore('-').trim()
                val language = aliases[label] ?: aliases[base] ?: continue
                val region = label.substringAfter('(', "").substringBefore(')').trim()
                val code = aliases[label] ?: aliases["$language-$region"] ?: language
                add(code.lowercase())
            }
        }
    }
}

/** Resolves Original against the same track for every rule, including exclusions. */
internal fun languageMatches(actual: String, selected: String, originalLanguage: String?): Boolean {
    val track = if (actual == "original" && originalLanguage != null) originalLanguage else actual
    val choice = if (selected == "original" && originalLanguage != null) originalLanguage else selected
    return track.equals(choice, ignoreCase = true) || track.startsWith("$choice-", ignoreCase = true)
}
