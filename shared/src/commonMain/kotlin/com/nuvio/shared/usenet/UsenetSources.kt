package com.nuvio.shared.usenet

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.appendPathSegments
import kotlinx.serialization.Serializable
import kotlin.random.Random

internal fun newSourceId(): String {
    val bytes = Random.nextBytes(16)
    bytes[6] = ((bytes[6].toInt() and 0x0f) or 0x40).toByte()
    bytes[8] = ((bytes[8].toInt() and 0x3f) or 0x80).toByte()
    val hex = bytes.joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
    return "${hex.substring(0, 8)}-${hex.substring(8, 12)}-${hex.substring(12, 16)}-${hex.substring(16, 20)}-${hex.substring(20)}"
}

/** 1 is the highest priority. */
val USENET_PRIORITIES = 1..5

/** The usual Newznab API path, filled in for new indexers. */
const val DEFAULT_API_PATH = "/api"

/** An NNTP provider (Usenet server account). Credentials stay on this device (Keychain). */
@Serializable
data class UsenetProvider(
    val id: String = newSourceId(),
    val name: String = "",
    val host: String = "",
    val port: Int = 563,
    val tls: Boolean = true,
    val username: String = "",
    val password: String = "",
    val connections: Int = 20,
    val enabled: Boolean = true,
    /** Equal priorities share article traffic; lower priorities only fill missing articles. */
    val priority: Int = 1
) {
    /** Throws [IllegalArgumentException] with a message the settings screen shows. */
    fun validate() {
        require(name.isNotBlank() && host.isNotBlank()) { "Name and server host are required" }
        require(port in 1..65535 && connections in 1..4096) { "Invalid port or connection limit" }
        require(priority in USENET_PRIORITIES) { "Invalid priority" }
        require(!host.contains(Regex("[\\s/@?#]"))) { "Enter a server host without a URL or port" }
        require(!username.contains(':') && !(username + password).contains(Regex("[\\r\\n\\u0000]"))) {
            "Invalid provider credentials"
        }
        val bare = host.removeSurrounding("[", "]")
        require(bare.isNotEmpty() && (bare.contains(':') || bare.all { it.isLetterOrDigit() || it == '.' || it == '-' || it == '_' })) {
            "Enter a valid server host"
        }
    }

    /** The engine's server URL: nntps://user:pass@host:563/20?priority=1. */
    fun serverUrl(): String {
        val authority = if (host.contains(':')) "[${host.removeSurrounding("[", "]")}]" else host
        val credentials = if (username.isNotEmpty() || password.isNotEmpty()) "${formEncode(username)}:${formEncode(password)}@" else ""
        return "${if (tls) "nntps" else "nntp"}://$credentials$authority:$port/$connections?priority=$priority"
    }

    override fun toString() = "UsenetProvider(id=$id, enabled=$enabled)"
}

/** A Newznab-compatible indexer. */
@Serializable
data class UsenetIndexer(
    val id: String = newSourceId(),
    val name: String = "",
    /** The indexer's URL; [apiPath] is appended to it. */
    val apiUrl: String = "",
    val apiKey: String = "",
    val enabled: Boolean = true,
    /** Equal priorities are searched together; lower priorities only when higher ones find nothing (fallback mode). */
    val priority: Int = 1,
    /** Path of the Newznab API under [apiUrl], usually /api. */
    val apiPath: String = "",
    /** Null uses the global fetch setting; zero reads all pages. */
    val fetchResultsLimit: Int? = null,
    /** Automatic: an ID search, then the title when it finds nothing. Forced query: title only. Both: ID and title. */
    val searchMode: UsenetSearchMode = UsenetSearchMode.AUTO,
    /** Hide ambiguous title matches: extra title words must be confirmed (off by default). */
    val strictTitleMatching: Boolean = false,
    /** A title search drops a release whose reported IMDb / TMDB / TVDB ID disagrees with the title's. */
    val rejectConflictingIds: Boolean = true,
    /** Newznab indexers list NZBs; Torznab indexers (Jackett, Prowlarr) list torrents played through debrid. */
    val protocol: IndexerProtocol = IndexerProtocol.NEWZNAB,
    /** Sent with searches, capability checks and tests of this indexer; blank uses the global Search/API User-Agent. */
    val searchUserAgent: String = "",
    /**
     * Sent when the engine downloads this indexer's NZBs; blank uses the global NZB download
     * User-Agent. An add-on's own User-Agent still comes first for the add-on's results.
     */
    val downloadUserAgent: String = "",
    /** Newznab categories searched for movies, comma-separated; blank searches [DEFAULT_MOVIE_CATEGORIES]. */
    val movieCategories: String = "",
    /** Newznab categories searched for series, comma-separated; blank searches [DEFAULT_TV_CATEGORIES]. */
    val tvCategories: String = "",
    /** Seconds a request to this indexer may take; null keeps [DEFAULT_TIMEOUT_SECONDS]. */
    val timeoutSeconds: Int? = null
) {
    /**
     * The categories searched for series or movies. Indexers that file regional releases under their
     * own top-level categories, outside 2000 and 5000, are only searched there when listed here.
     */
    fun categories(series: Boolean): String =
        normalizedCategories(if (series) tvCategories else movieCategories)
            .ifEmpty { if (series) DEFAULT_TV_CATEGORIES else DEFAULT_MOVIE_CATEGORIES }

    /** The User-Agent of a search request, from [searchUserAgent] or else [global]. */
    fun searchAgent(global: String): String = searchUserAgent.trim().ifEmpty { global }

    /** The whole time, in milliseconds, a request to this indexer may take. */
    val timeoutMillis: Long get() = (timeoutSeconds ?: DEFAULT_TIMEOUT_SECONDS) * 1000L

    /** [apiUrl] with [apiPath] appended; a URL that already ends with the path is used as is. */
    fun endpointUrl(): Url? {
        val url = runCatching { Url(apiUrl.trim()) }.getOrNull() ?: return null
        if (url.protocol.name != "http" && url.protocol.name != "https") return null
        if (url.host.isBlank() || !apiUrl.trim().contains("://")) return null
        val path = apiPath.trim().trim('/')
        if (path.isEmpty()) return url
        val segments = path.split('/')
        val existing = url.encodedPath.split('/').filter { it.isNotEmpty() }
        if (existing.takeLast(segments.size) == segments) return url
        return URLBuilder(url).apply { appendPathSegments(segments) }.build()
    }

    /** [endpointUrl] as text; the URL as entered while it is invalid or has no path to add. */
    val endpoint: String get() = if (apiPath.isBlank()) apiUrl.trim() else endpointUrl()?.toString() ?: apiUrl

    fun validate() {
        val url = endpointUrl()
        require(name.isNotBlank() && url != null) { "A name and valid HTTP(S) API URL are required" }
        require(priority in USENET_PRIORITIES) { "Invalid priority" }
        require(fetchResultsLimit == null || fetchResultsLimit in 0..UsenetSourceConfiguration.MAX_INDEXER_RESULTS) { "Invalid fetch limit" }
        require(!apiPath.contains(Regex("[?#\\\\\\s]")) && apiPath.split('/').none { it == "." || it == ".." }) {
            "Enter an API path such as /api"
        }
        require(url!!.user.isNullOrEmpty() && url.password.isNullOrEmpty() && url.fragment.isEmpty()) {
            "Use an API URL without user credentials or a fragment"
        }
        require(isValidUserAgent(searchUserAgent.trim()) && isValidUserAgent(downloadUserAgent.trim())) {
            "Use a User-Agent of plain text on one line, up to 256 characters"
        }
        require(isValidCategories(movieCategories) && isValidCategories(tvCategories)) {
            "Use category numbers separated by commas, such as 2000,2100"
        }
        require(timeoutSeconds == null || timeoutSeconds in TIMEOUT_RANGE) { "Invalid timeout" }
    }

    /** What an indexer's state and statistics are kept under: a hash of its endpoint and key. */
    internal fun stateKey(): String = Sha256.hex("$endpoint\n$apiKey")

    override fun toString() = "UsenetIndexer(id=$id, enabled=$enabled)"

    companion object {
        const val DEFAULT_MOVIE_CATEGORIES = "2000"
        const val DEFAULT_TV_CATEGORIES = "5000"
        /** The whole time a request may take when the indexer sets none. */
        const val DEFAULT_TIMEOUT_SECONDS = 25
        val TIMEOUT_CHOICES = listOf(5, 10, 15, 20, 30, 45, 60, 90)
        val TIMEOUT_RANGE = 1..120
        private const val MAX_CATEGORIES = 32
        private val CATEGORY = Regex("\\d{1,7}")

        /** "2000, 2100," as "2000,2100"; blank when nothing is listed. */
        fun normalizedCategories(value: String): String =
            value.split(',').map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString(",")

        /** Blank, or up to [MAX_CATEGORIES] category numbers separated by commas. */
        fun isValidCategories(value: String): Boolean {
            val categories = value.split(',').map { it.trim() }.filter { it.isNotEmpty() }
            return categories.size <= MAX_CATEGORIES && categories.all { CATEGORY.matches(it) }
        }
    }
}

@Serializable
enum class UsenetSort { QUALITY, LARGEST, SMALLEST, NEWEST, INDEXER }

@Serializable
enum class UsenetSearchMode { AUTO, FORCED_QUERY, BOTH }

@Serializable
enum class IndexerProtocol { NEWZNAB, TORZNAB }

/**
 * Torznab indexers, searched like Newznab ones; their torrents play through the debrid service
 * connected in Settings › Debrid, so they need no Usenet provider.
 */
@Serializable
data class TorznabConfiguration(
    val enabled: Boolean = false,
    val indexers: List<UsenetIndexer> = emptyList(),
    /** On: torrents the debrid service has not cached are hidden, since they cannot play at once. */
    val onlyCached: Boolean = true,
    /** [UsenetSourceConfiguration.UNLIMITED_RESULTS] lists every cached result. */
    val maxResults: Int = 50
) {
    val ready: Boolean get() = enabled && indexers.any { it.enabled }

    val resultLimit: Int get() = if (maxResults == UsenetSourceConfiguration.UNLIMITED_RESULTS) Int.MAX_VALUE else maxResults

    fun normalized() = copy(indexers = indexers.map { it.copy(protocol = IndexerProtocol.TORZNAB) }.sortedBy { it.priority })

    fun validate() {
        require(indexers.size <= 20) { "Too many Torznab indexers" }
        require(indexers.map { it.id }.distinct().size == indexers.size)
        require(indexers.all { it.protocol == IndexerProtocol.TORZNAB })
        indexers.forEach { it.validate() }
        require(maxResults == UsenetSourceConfiguration.UNLIMITED_RESULTS ||
            maxResults in 1..UsenetSourceConfiguration.MAX_LISTED_RESULTS)
    }

    companion object {
        const val GROUP_NAME = "Torznab"
    }
}

const val DEFAULT_USENET_ADDON_NAME_FORMAT = "{indexer.name}"
internal const val LEGACY_USENET_INDEXER_NAME_TOKEN = "{indexer}"

/** What an indexer advertises about itself (caps, feed), or what NZBHydra2 reports for each result. */
@Serializable
data class UsenetIndexerMetadata(
    val name: String? = null,
    val aggregator: String? = null,
    val host: String? = null,
    val url: String? = null,
    val tagline: String? = null
)

/** The variables a result label format can use. */
enum class UsenetIndexerVariable(val token: String, val description: String) {
    CUSTOM_NAME("{indexer.customName}", "The name entered in Nuvio"),
    NAME(DEFAULT_USENET_ADDON_NAME_FORMAT, "The indexer's advertised name (through NZBHydra2: the original indexer)"),
    AGGREGATOR("{indexer.aggregator}", "NZBHydra2 when the result came through it, else empty"),
    HOST("{indexer.host}", "The indexer's website or API host"),
    URL("{indexer.url}", "The indexer's advertised website"),
    TAGLINE("{indexer.tagline}", "The indexer's advertised tagline");

    companion object {
        val all: List<UsenetIndexerVariable> get() = entries
    }
}

internal fun usenetIndexerPreviewMetadata(tagline: String) = UsenetIndexerMetadata(
    name = "altHUB", aggregator = "NZBHydra2", host = "hydra.example.com", url = "https://hydra.example.com", tagline = tagline
)

private val indexerVariablePattern = Regex("\\{indexer(?:\\.[a-zA-Z]+)?\\}")

internal fun normalizeUsenetAddonNameFormat(format: String): String = format.trim().ifEmpty { DEFAULT_USENET_ADDON_NAME_FORMAT }

/** A result's label: [format] with the indexer variables filled in; the indexer's name when it comes out empty. */
fun formatUsenetAddonName(format: String, customName: String, indexer: UsenetIndexerMetadata): String {
    val name = indexer.name ?: customName
    return indexerVariablePattern.replace(normalizeUsenetAddonNameFormat(format)) { match ->
        when (match.value) {
            LEGACY_USENET_INDEXER_NAME_TOKEN, UsenetIndexerVariable.CUSTOM_NAME.token -> customName
            UsenetIndexerVariable.NAME.token -> name
            UsenetIndexerVariable.AGGREGATOR.token -> indexer.aggregator.orEmpty()
            UsenetIndexerVariable.HOST.token -> indexer.host.orEmpty()
            UsenetIndexerVariable.URL.token -> indexer.url.orEmpty()
            UsenetIndexerVariable.TAGLINE.token -> indexer.tagline.orEmpty()
            else -> match.value
        }
    }.trim().ifEmpty { name }
}

/** The label format applied to a sample NZBHydra2 result, for the settings preview. */
fun previewUsenetAddonName(format: String): String =
    formatUsenetAddonName(format, "Hydra", usenetIndexerPreviewMetadata("Usenet indexer"))

/** A profile's built-in Usenet source: providers, indexers and result options. */
@Serializable
data class UsenetSourceConfiguration(
    val enabled: Boolean = false,
    /** Set once the notice shown before the first switch-on in this profile was accepted. */
    val firstUseAccepted: Boolean = false,
    val providers: List<UsenetProvider> = emptyList(),
    val indexers: List<UsenetIndexer> = emptyList(),
    val sort: UsenetSort = UsenetSort.QUALITY,
    val minResolution: Int = 0,
    val maxSizeGb: Int = 0,
    val maxAgeDays: Int = 0,
    /** [UNLIMITED_RESULTS] lists every result. */
    val maxResults: Int = 50,
    /** Default fetch allowance for indexers without an override; [AUTO_INDEXER_RESULTS] follows [maxResults]. */
    val indexerResultsLimit: Int = DEFAULT_INDEXER_RESULTS,
    val excludeLowQuality: Boolean = true,
    /** On: whole Blu-ray and DVD releases are hidden. Off by default: a Blu-ray plays from its feature clip. */
    val excludeFullDisc: Boolean = false,
    /** On: lower indexer priorities are only searched when higher ones find nothing. */
    val indexerFallback: Boolean = false,
    /** On: a release found by several indexers is shown once, from the highest priority. */
    val hideDuplicates: Boolean = false,
    /** On: each result shows its release name above its size, age and indexer. */
    val showReleaseNames: Boolean = true,
    /** On: [nameTemplate] and [descriptionTemplate] replace the built-in text of results. See [UsenetStreamFormat]. */
    val customFormat: Boolean = false,
    /** Blank keeps the built-in name. */
    val nameTemplate: String = "",
    /** Blank keeps the built-in description. */
    val descriptionTemplate: String = "",
    /** On: releases that played recently are listed first, whatever the sort. */
    val availableFirst: Boolean = false,
    /** On: results show as each indexer answers. Off: once all answered, or after a short wait. */
    val progressiveResults: Boolean = false,
    /** On: the Built-in Usenet group is listed before the add-ons' streams. */
    val listFirst: Boolean = false,
    /** Filter lists per category (audio and subtitle languages included). */
    val categoryFilters: Map<UsenetCriterion, UsenetFilterRules> = emptyMap(),
    /** The order categories decide the sort in; null: languages first, then the other categories. */
    val sortPriority: List<UsenetCriterion>? = null,
    val smallestFirst: Boolean = false,
    val oldestFirst: Boolean = false,
    /** The label of each result's group ("{indexer.name}" by default: one group per indexer). */
    val addonNameFormat: String = DEFAULT_USENET_ADDON_NAME_FORMAT,
    /** Set: every Usenet result is listed under this one name instead of [addonNameFormat]'s. */
    val customAddonName: String = "",
    /** Torrent indexers, a separate source from Usenet with its own switch. */
    val torznab: TorznabConfiguration = TorznabConfiguration()
) {
    fun rules(key: UsenetCriterion): UsenetFilterRules = when (key) {
        UsenetCriterion.INDEXER -> categoryFilters[key]?.let { saved ->
            val ids = indexers.map { it.id }.toSet()
            saved.copy(required = saved.required.filter(ids::contains), excluded = saved.excluded.filter(ids::contains),
                included = saved.included.filter(ids::contains), preferred = saved.preferred.filter(ids::contains))
        } ?: UsenetFilterRules()
        else -> categoryFilters[key] ?: UsenetFilterRules()
    }

    /** The categories that decide the order, first to last: those with preferred values (and size, age, indexer priority when chosen). */
    val effectivePriority: List<UsenetCriterion> get() = sortPriority?.distinct()?.filter { key ->
        !key.categorical || rules(key).let { it.sortEnabled && it.preferred.isNotEmpty() }
    } ?: (listOf(UsenetCriterion.AUDIO_LANGUAGE, UsenetCriterion.SUBTITLE_LANGUAGE) +
        UsenetCriterion.entries.filter { it.categorical && !it.language })
        .filter { rules(it).let { rule -> rule.sortEnabled && rule.preferred.isNotEmpty() } }

    /** The priority list as the settings show it: the saved order, then the other categories. */
    val priorityOrder: List<UsenetCriterion> get() {
        val saved = sortPriority?.distinct().orEmpty()
        val defaults = listOf(UsenetCriterion.AUDIO_LANGUAGE, UsenetCriterion.SUBTITLE_LANGUAGE) +
            UsenetCriterion.entries.filter { !it.language }
        return saved + defaults.filter { it !in saved }
    }

    fun withRules(key: UsenetCriterion, value: UsenetFilterRules): UsenetSourceConfiguration {
        val updated = copy(categoryFilters = if (value.isEmpty && value.sortEnabled) categoryFilters - key else categoryFilters + (key to value))
        // A newly chosen preference joins the end of an explicitly ordered list.
        return if (sortPriority != null && key !in sortPriority && rules(key).preferred.isEmpty() && value.preferred.isNotEmpty())
            updated.copy(sortPriority = sortPriority + key) else updated
    }

    val ready: Boolean get() = enabled && providers.any { it.enabled } && indexers.any { it.enabled }
    val configured: Boolean get() = providers.isNotEmpty() && indexers.isNotEmpty()
    val resultLimit: Int get() = if (maxResults == UNLIMITED_RESULTS) Int.MAX_VALUE else maxResults

    val indexerResults: Int get() = when {
        indexerResultsLimit in 1..MAX_INDEXER_RESULTS -> indexerResultsLimit
        maxResults == UNLIMITED_RESULTS -> MAX_INDEXER_RESULTS
        else -> maxOf(DEFAULT_INDEXER_RESULTS, maxResults)
    }

    /** Zero means unlimited fetching. */
    fun indexerResults(indexer: UsenetIndexer): Int = indexer.fetchResultsLimit ?: indexerResults

    /** The enabled providers, as the engine is given them. */
    fun servers(): List<String> = providers.filter { it.enabled }.map { it.serverUrl() }

    /** List order is the hierarchy: by priority, then by the user's order within a priority. */
    fun normalized() = copy(providers = providers.sortedBy { it.priority }, indexers = indexers.sortedBy { it.priority },
        torznab = torznab.normalized())

    fun validate() {
        require(providers.size <= 64 && indexers.size <= 20) { "Too many providers or indexers" }
        require(providers.map { it.id }.distinct().size == providers.size)
        require(indexers.map { it.id }.distinct().size == indexers.size)
        providers.forEach { it.validate() }
        indexers.forEach { it.validate() }
        require(indexers.none { it.protocol == IndexerProtocol.TORZNAB }) { "Torznab indexers belong in the Torznab list" }
        torznab.validate()
        require(providers.filter { it.enabled }.sumOf { it.connections } <= 4096) { "Total connections exceed 4096" }
        require(minResolution in listOf(0, 480, 720, 1080, 2160))
        require(nameTemplate.length <= 4000 && descriptionTemplate.length <= 4000) { "Template too long" }
        require(maxSizeGb in 0..1000 && maxAgeDays in 0..10000 &&
            (maxResults == UNLIMITED_RESULTS || maxResults in 1..MAX_LISTED_RESULTS) &&
            indexerResultsLimit in AUTO_INDEXER_RESULTS..MAX_INDEXER_RESULTS)
    }

    companion object {
        const val UNLIMITED_RESULTS = 0
        const val MAX_LISTED_RESULTS = 500
        const val DEFAULT_INDEXER_RESULTS = 200
        const val MAX_INDEXER_RESULTS = 1000
        const val AUTO_INDEXER_RESULTS = 0
        val INDEXER_RESULT_CHOICES = listOf(100, 200, 500, MAX_INDEXER_RESULTS)
    }
}

/** Replaces the element with the same id as [value], or adds it at the end. */
internal fun <T> List<T>.replaceOrAdd(value: T, id: (T) -> String): List<T> =
    if (any { id(it) == id(value) }) map { if (id(it) == id(value)) value else it } else this + value

/** URLEncoder.encode(value, "UTF-8") with spaces as %20. */
internal fun formEncode(value: String): String = buildString {
    for (b in value.encodeToByteArray()) {
        val c = b.toInt() and 0xff
        val ch = c.toChar()
        if (c < 0x80 && (ch.isLetterOrDigit() || ch in "-_.*")) append(ch)
        else { append('%'); append("0123456789ABCDEF"[c shr 4]); append("0123456789ABCDEF"[c and 15]) }
    }
}
