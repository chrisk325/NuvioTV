package com.nuvio.shared.usenet

import com.nuvio.shared.network.AppUserAgent
import com.nuvio.shared.storage.KeyValueStore
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json

/** How KuvioTV names itself to indexers and NZB servers when no User-Agent was chosen. */
const val USENET_DEFAULT_USER_AGENT = "kuviotvos/1.0.0"

/** The default before the app was renamed. Early versions saved it like one the user chose. */
private const val FORMER_USER_AGENT = "nuviotvos/1.0.0"

internal const val USER_AGENT = "User-Agent"

/** An HTTP header value: printable ASCII on one line. */
internal fun isValidUserAgent(value: String) = value.length <= 256 && value.all { it in ' '..'~' }

/** A RemuxDB server: blank for the default, else an http(s) URL with no query or fragment. */
fun isValidRemuxDbUrl(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return true
    if (trimmed.length > 512 || trimmed.any { it.isWhitespace() } || '?' in trimmed || '#' in trimmed) return false
    val match = Regex("""^(?i:https?)://([^/:@]+)(:\d{1,5})?(/.*)?$""").matchEntire(trimmed) ?: return false
    return match.groupValues[1].isNotBlank()
}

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
    val downloadUserAgent: String = "",
    /**
     * Rebuild articles every provider lost from the release's PAR2 files, in the engine, once
     * playback finds some missing. Each repair downloads at least the release's full size.
     */
    val par2Repair: Boolean = false,
    /** Look Usenet results' files up on RemuxDB, for their real video, HDR, audio and languages. */
    val remuxDb: Boolean = true,
    /** The RemuxDB server; blank for [REMUXDB_DEFAULT_URL]. */
    val remuxDbUrl: String = "",
    /**
     * Blank for none; otherwise an [IndexerProxy] URL for indexer searches and NZB downloads. It may
     * carry a login, so it is kept in the Keychain, not with the other settings.
     */
    @Transient val indexerProxy: String = "",
    /** A proxy is stored but could not be read; indexer traffic waits until it is set again. */
    @Transient val proxyUnreadable: Boolean = false
) {
    /** The proxy indexer traffic must use, or null to connect directly. */
    val proxy: IndexerProxy? get() = IndexerProxy.parse(indexerProxy)

    /** Keeps only a valid proxy, in canonical form; setting or clearing one replaces an unreadable one. */
    internal fun canonicalProxy(): UsenetConfiguration = copy(
        indexerProxy = IndexerProxy.parse(indexerProxy)?.url().orEmpty(),
        proxyUnreadable = proxyUnreadable && indexerProxy.isBlank()
    )

    val searchAgent: String get() = searchUserAgent.trim().ifEmpty { AppUserAgent.orDefault(USENET_DEFAULT_USER_AGENT) }
    val downloadAgent: String get() = downloadUserAgent.trim().ifEmpty { AppUserAgent.orDefault(USENET_DEFAULT_USER_AGENT) }

    /**
     * The engine's soft memory target for this profile, MiB. Throughput takes the engine's maximum
     * (512), so its automatic read-ahead window can reach 256 articles (two per connection for up to
     * 128 connections) on an account with that many connections.
     */
    val memoryMiB: Int get() = when (profile) { "low-memory" -> 96; "throughput" -> 512; else -> 144 }

    fun validate() {
        require(isValidUserAgent(searchUserAgent) && isValidUserAgent(downloadUserAgent)) { "Invalid User-Agent" }
        require(profile in PROFILES)
        require(readAhead in 0..512 && maxConnections in 0..4096)
        require(fallbackMaxAttempts in 1..50)
        require(maxMissingArticles in 1..50)
        require(maxConsecutiveMissing in 1..10 && maxConsecutiveMissing <= maxMissingArticles)
        require(isValidRemuxDbUrl(remuxDbUrl)) { "Invalid RemuxDB URL" }
    }

    fun sanitized(): UsenetConfiguration {
        val missing = maxMissingArticles.coerceIn(1, 50)
        return copy(
            profile = profile.takeIf { it in PROFILES } ?: "balanced",
            readAhead = readAhead.coerceIn(0, 512), maxConnections = maxConnections.coerceIn(0, 4096),
            maxMissingArticles = missing, maxConsecutiveMissing = maxConsecutiveMissing.coerceIn(1, minOf(10, missing)),
            fallbackMaxAttempts = fallbackMaxAttempts.coerceIn(1, 50),
            searchUserAgent = chosen(searchUserAgent),
            downloadUserAgent = chosen(downloadUserAgent),
            remuxDbUrl = remuxDbUrl.trim().trimEnd('/').takeIf(::isValidRemuxDbUrl).orEmpty()
        )
    }

    companion object {
        val PROFILES = listOf("low-memory", "balanced", "throughput")

        private fun chosen(agent: String) =
            agent.takeIf { isValidUserAgent(it) && it.trim() != FORMER_USER_AGENT }.orEmpty()
    }
}

internal class UsenetSettingsStore(
    private val store: KeyValueStore,
    /** Where the proxy (which may carry a login) is kept: the Keychain once the app has set it. */
    private val secure: () -> KeyValueStore?
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private var cached: UsenetConfiguration? = null

    /** Read again, with the proxy, once the Keychain is available. */
    fun invalidate() { cached = null }

    fun read(): UsenetConfiguration = cached ?: (store.getString(KEY)?.let {
        runCatching { json.decodeFromString(UsenetConfiguration.serializer(), it).sanitized() }.getOrNull()
    } ?: UsenetConfiguration()).let(::withProxy).also { cached = it }

    /**
     * A proxy that can no longer be read must not quietly turn into a direct connection: indexer
     * traffic stops until it is set again.
     */
    private fun withProxy(base: UsenetConfiguration): UsenetConfiguration {
        if (store.getString(PROXY_SET_KEY) != "1") return base
        val proxy = (secure() ?: store).getString(PROXY_KEY)?.let { IndexerProxy.parse(it)?.url() }
            ?: return base.copy(proxyUnreadable = true)
        return base.copy(indexerProxy = proxy)
    }

    fun write(value: UsenetConfiguration) {
        // Saving the default shown in the editor keeps the automatic one, which follows the app-wide setting.
        fun custom(agent: String) = agent.trim().takeUnless { it == USENET_DEFAULT_USER_AGENT || it == AppUserAgent.custom }.orEmpty()
        val saved = value.copy(searchUserAgent = custom(value.searchUserAgent), downloadUserAgent = custom(value.downloadUserAgent))
            .canonicalProxy()
        saved.validate()
        // Another setting changed while the stored proxy is unreadable: it stays, and so does the stop.
        if (!saved.proxyUnreadable) {
            val previous = cached?.indexerProxy
            if (saved.indexerProxy.isEmpty()) {
                (secure() ?: store).putString(PROXY_KEY, null)
                store.putString(PROXY_SET_KEY, null)
            } else if (previous != saved.indexerProxy || store.getString(PROXY_SET_KEY) != "1") {
                (secure() ?: store).putString(PROXY_KEY, saved.indexerProxy)
                store.putString(PROXY_SET_KEY, "1")
            }
        }
        store.putString(KEY, json.encodeToString(UsenetConfiguration.serializer(), saved))
        cached = saved
    }

    private companion object {
        const val KEY = "usenet.performance.v1"
        const val PROXY_KEY = "usenet.indexerProxy"
        const val PROXY_SET_KEY = "usenet.indexerProxy.set"
    }
}
