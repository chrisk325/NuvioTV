package com.nuvio.shared.usenet

import com.nuvio.shared.network.AppUserAgent
import com.nuvio.shared.storage.KeyValueStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** How Nuvio names itself to indexers and NZB servers when no User-Agent was chosen. */
const val USENET_DEFAULT_USER_AGENT = "nuviotvos/1.0.0"

internal const val USER_AGENT = "User-Agent"

/** An HTTP header value: printable ASCII on one line. */
internal fun isValidUserAgent(value: String) = value.length <= 256 && value.all { it in ' '..'~' }

/** Device-local engine tuning (Android's Usenet streaming settings); never holds credentials or NZB URLs. */
@Serializable
data class UsenetConfiguration(
    val profile: String = "balanced",
    val readAhead: Int = 0,
    val maxConnections: Int = 0,
    val prewarmOnLaunch: Boolean = false,
    val fastMkvStartup: Boolean = true,
    val fastNzbFetch: Boolean = true,
    val prefetchResults: Boolean = false,
    val cacheNzb: Boolean = true,
    val allowPrivateNetwork: Boolean = false,
    val holeFilling: Boolean = false,
    val maxMissingArticles: Int = 5,
    val maxConsecutiveMissing: Int = 2,
    val fallbackEnabled: Boolean = false,
    val fallbackMaxAttempts: Int = 5,
    /** Blank: the app-wide User-Agent. Sent by built-in indexer searches, capability checks and tests. */
    val searchUserAgent: String = "",
    /** Blank: the app-wide User-Agent. Sent by NZB downloads unless an add-on supplies its own. */
    val downloadUserAgent: String = ""
) {
    val searchAgent: String get() = searchUserAgent.trim().ifEmpty { AppUserAgent.orDefault(USENET_DEFAULT_USER_AGENT) }
    val downloadAgent: String get() = downloadUserAgent.trim().ifEmpty { AppUserAgent.orDefault(USENET_DEFAULT_USER_AGENT) }

    /** The engine's soft memory target for this profile, MiB. */
    val memoryMiB: Int get() = when (profile) { "low-memory" -> 96; "throughput" -> 224; else -> 144 }

    fun validate() {
        require(isValidUserAgent(searchUserAgent) && isValidUserAgent(downloadUserAgent)) { "Invalid User-Agent" }
        require(profile in PROFILES)
        require(readAhead in 0..512 && maxConnections in 0..4096)
        require(fallbackMaxAttempts in 1..50)
        require(maxMissingArticles in 1..50)
        require(maxConsecutiveMissing in 1..10 && maxConsecutiveMissing <= maxMissingArticles)
    }

    fun sanitized(): UsenetConfiguration {
        val missing = maxMissingArticles.coerceIn(1, 50)
        return copy(
            profile = profile.takeIf { it in PROFILES } ?: "balanced",
            readAhead = readAhead.coerceIn(0, 512), maxConnections = maxConnections.coerceIn(0, 4096),
            maxMissingArticles = missing, maxConsecutiveMissing = maxConsecutiveMissing.coerceIn(1, minOf(10, missing)),
            fallbackMaxAttempts = fallbackMaxAttempts.coerceIn(1, 50),
            searchUserAgent = searchUserAgent.takeIf(::isValidUserAgent).orEmpty(),
            downloadUserAgent = downloadUserAgent.takeIf(::isValidUserAgent).orEmpty()
        )
    }

    companion object {
        val PROFILES = listOf("low-memory", "balanced", "throughput")
    }
}

internal class UsenetSettingsStore(private val store: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var cached: UsenetConfiguration? = null

    fun read(): UsenetConfiguration = cached ?: (store.getString(KEY)?.let {
        runCatching { json.decodeFromString(UsenetConfiguration.serializer(), it).sanitized() }.getOrNull()
    } ?: UsenetConfiguration()).also { cached = it }

    fun write(value: UsenetConfiguration) {
        // Saving the default shown in the editor keeps the automatic one, which follows the app-wide setting.
        fun custom(agent: String) = agent.trim().takeUnless { it == USENET_DEFAULT_USER_AGENT || it == AppUserAgent.custom }.orEmpty()
        val saved = value.copy(searchUserAgent = custom(value.searchUserAgent), downloadUserAgent = custom(value.downloadUserAgent))
        saved.validate()
        store.putString(KEY, json.encodeToString(UsenetConfiguration.serializer(), saved))
        cached = saved
    }

    private companion object { const val KEY = "usenet.performance.v1" }
}
