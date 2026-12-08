package com.nuvio.tv.core.usenet

import com.nuvio.tv.core.network.AppUserAgentRepository
import android.content.Context
import com.nuvio.tv.BuildConfig
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * How Nuvio names itself to indexers and NZB servers, like the app's other HTTP requests.
 * Built from the installed version, so it follows every update.
 */
internal val NUVIO_USER_AGENT = "Nuvio/${BuildConfig.VERSION_NAME.ifBlank { "dev" }}"

internal const val USER_AGENT = "User-Agent"

/** A RemuxDB server: blank for the default, else an http(s) URL with no query. */
internal fun isValidRemuxDbUrl(value: String): Boolean {
    val trimmed = value.trim()
    if (trimmed.isEmpty()) return true
    val url = runCatching { java.net.URI(trimmed) }.getOrNull() ?: return false
    return trimmed.length <= 512 && url.scheme?.lowercase() in setOf("http", "https") && !url.host.isNullOrBlank() &&
        url.rawQuery == null && url.rawFragment == null
}

/** An HTTP header value: printable ASCII on one line. */
internal fun isValidUserAgent(value: String) = value.length <= 256 && value.all { it in ' '..'~' }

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
    /**
     * Rebuild articles every provider lost from the release's PAR2 files, in the engine, once
     * playback finds some missing. Each repair downloads at least the release's full size.
     */
    val par2Repair: Boolean = false,
    /** Look Usenet results' files up on RemuxDB, for their real video, HDR, audio and languages. */
    val remuxDb: Boolean = true,
    /** The RemuxDB server; blank for [RemuxDb.DEFAULT_URL]. */
    val remuxDbUrl: String = "",
    /** Blank means the app-wide User-Agent, else [NUVIO_USER_AGENT]; only a User-Agent the user chose is stored. */
    val searchUserAgent: String = "",
    /** Blank means the app-wide User-Agent, else [NUVIO_USER_AGENT]; independent of the search User-Agent. */
    val downloadUserAgent: String = "",
    /** Blank for none; otherwise an [IndexerProxy] URL for indexer searches and NZB downloads. */
    val indexerProxy: String = "",
    /** A proxy is stored but could not be decrypted; indexer traffic waits until it is set again. */
    val proxyUnreadable: Boolean = false
) {
    /** The proxy indexer traffic must use, or null to connect directly. */
    val proxy: IndexerProxy? get() = IndexerProxy.parse(indexerProxy)

    /**
     * Keeps only a valid proxy, in canonical form. Setting a proxy, or clearing it, replaces
     * one that could not be read; any other change keeps the stop.
     */
    internal fun canonicalProxy(): UsenetConfiguration = copy(
        indexerProxy = IndexerProxy.parse(indexerProxy)?.url().orEmpty(),
        proxyUnreadable = proxyUnreadable && indexerProxy.isBlank()
    )

    /** Sent by built-in indexer searches, capability checks and connection tests. */
    val searchAgent: String get() = searchUserAgent.trim().ifEmpty { AppUserAgentRepository.orDefault(NUVIO_USER_AGENT) }
    /** Sent by NZB downloads, unless an addon supplies its own User-Agent. */
    val downloadAgent: String get() = downloadUserAgent.trim().ifEmpty { AppUserAgentRepository.orDefault(NUVIO_USER_AGENT) }
}

/**
 * Device-local tuning; never contains provider credentials or NZB URLs. The indexer proxy,
 * which may carry a login, is kept apart under the keystore like the sources' credentials.
 */
@Singleton
class UsenetSettings @Inject constructor(@ApplicationContext private val context: Context) {
    private val preferences = context.getSharedPreferences("usenet_performance", Context.MODE_PRIVATE)
    private val state = MutableStateFlow(read(context))
    val settings = state.asStateFlow()

    fun update(configuration: UsenetConfiguration) {
        // Saving the default shown in the editor (Nuvio's own, or the app-wide one) keeps the
        // automatic one, which follows app updates and the app-wide setting.
        fun customAgent(agent: String) = agent.trim()
            .takeUnless { it == NUVIO_USER_AGENT || it == AppUserAgentRepository.custom }.orEmpty()
        val value = configuration.copy(
            searchUserAgent = customAgent(configuration.searchUserAgent),
            downloadUserAgent = customAgent(configuration.downloadUserAgent)
        ).canonicalProxy()
        require(isValidUserAgent(value.searchUserAgent))
        require(isValidUserAgent(value.downloadUserAgent))
        require(value.profile in listOf("low-memory", "balanced", "throughput"))
        require(value.readAhead in 0..512 && value.maxConnections in 0..4096)
        require(value.fallbackMaxAttempts in 1..50)
        require(value.maxMissingArticles in 1..50)
        require(value.maxConsecutiveMissing in 1..10 && value.maxConsecutiveMissing <= value.maxMissingArticles)
        require(isValidRemuxDbUrl(value.remuxDbUrl))
        val editor = preferences.edit()
        // Another setting changed while the stored proxy is unreadable: it stays, and so does the stop.
        if (!value.proxyUnreadable) {
            if (value.indexerProxy.isEmpty()) editor.remove(PROXY_KEY)
            // An unchanged proxy is not sealed again on every unrelated toggle.
            else if (proxyCache?.second != value.indexerProxy || preferences.getString(PROXY_KEY, null) != proxyCache?.first)
                editor.putString(PROXY_KEY, UsenetKeystore.seal(value.indexerProxy, PROXY_KEY).also { proxyCache = it to value.indexerProxy })
        }
        editor.putString("profile", value.profile)
            .putInt("readAhead", value.readAhead).putInt("maxConnections", value.maxConnections)
            .putBoolean("prewarmOnLaunch", value.prewarmOnLaunch)
            .putBoolean("fastMkvStartup", value.fastMkvStartup)
            .putBoolean("fastNzbFetch", value.fastNzbFetch)
            .putBoolean("prefetchResults", value.prefetchResults)
            .putBoolean("cacheNzb", value.cacheNzb)
            .putBoolean("allowPrivateNetwork", value.allowPrivateNetwork)
            .putBoolean("holeFilling", value.holeFilling)
            .putInt("maxMissingArticles", value.maxMissingArticles)
            .putInt("maxConsecutiveMissing", value.maxConsecutiveMissing)
            .putBoolean("fallbackEnabled", value.fallbackEnabled)
            .putBoolean("par2Repair", value.par2Repair)
            .putBoolean("remuxDb", value.remuxDb)
            .putString("remuxDbUrl", value.remuxDbUrl.trim().trimEnd('/'))
            .putInt("fallbackMaxAttempts", value.fallbackMaxAttempts)
            .putString("searchUserAgent", value.searchUserAgent)
            .putString("downloadUserAgent", value.downloadUserAgent)
            .remove("userAgent").apply()
        state.value = value
        UsenetSidecar.get(context).settingsChanged()
    }

    companion object {
        private const val PROXY_KEY = "indexer_proxy"

        /** The last proxy decrypted, by its ciphertext: read on every search and session, decrypted once. */
        @Volatile private var proxyCache: Pair<String, String>? = null

        /**
         * A proxy that can no longer be read (the keystore lost its key) must not quietly turn
         * into a direct connection: indexer traffic stops until it is set again.
         */
        private fun readProxy(prefs: android.content.SharedPreferences): Pair<String, Boolean> {
            val stored = prefs.getString(PROXY_KEY, null) ?: return "" to false
            proxyCache?.takeIf { it.first == stored }?.let { return it.second to false }
            val proxy = runCatching { UsenetKeystore.open(stored, PROXY_KEY) }.getOrNull()
                ?.let { IndexerProxy.parse(it)?.url() } ?: return "" to true
            proxyCache = stored to proxy
            return proxy to false
        }

        fun read(context: Context): UsenetConfiguration {
            val prefs = context.getSharedPreferences("usenet_performance", Context.MODE_PRIVATE)
            val maxMissingArticles = prefs.getInt("maxMissingArticles", 5).coerceIn(1, 50)
            // Keep the old shared override for both until the separate fields have been saved.
            // An explicitly saved blank must stay automatic, without reviving the old override.
            val legacyAgent = prefs.getString("userAgent", null)?.takeIf(::isValidUserAgent).orEmpty()
            val (proxy, proxyUnreadable) = readProxy(prefs)
            return UsenetConfiguration(
                profile = prefs.getString("profile", "balanced")?.takeIf { it in listOf("low-memory", "balanced", "throughput") } ?: "balanced",
                readAhead = prefs.getInt("readAhead", 0).coerceIn(0, 512),
                maxConnections = prefs.getInt("maxConnections", 0).coerceIn(0, 4096),
                prewarmOnLaunch = prefs.getBoolean("prewarmOnLaunch", false),
                fastMkvStartup = prefs.getBoolean("fastMkvStartup", true),
                fastNzbFetch = prefs.getBoolean("fastNzbFetch", true),
                prefetchResults = prefs.getBoolean("prefetchResults", false),
                cacheNzb = prefs.getBoolean("cacheNzb", true),
                allowPrivateNetwork = prefs.getBoolean("allowPrivateNetwork", false),
                holeFilling = prefs.getBoolean("holeFilling", false),
                maxMissingArticles = maxMissingArticles,
                maxConsecutiveMissing = prefs.getInt("maxConsecutiveMissing", 2).coerceIn(1, minOf(10, maxMissingArticles)),
                fallbackEnabled = prefs.getBoolean("fallbackEnabled", false),
                par2Repair = prefs.getBoolean("par2Repair", false),
                remuxDb = prefs.getBoolean("remuxDb", true),
                remuxDbUrl = prefs.getString("remuxDbUrl", "")?.takeIf(::isValidRemuxDbUrl).orEmpty(),
                fallbackMaxAttempts = prefs.getInt("fallbackMaxAttempts", 5).coerceIn(1, 50),
                searchUserAgent = prefs.getString("searchUserAgent", legacyAgent)?.takeIf(::isValidUserAgent).orEmpty(),
                downloadUserAgent = prefs.getString("downloadUserAgent", legacyAgent)?.takeIf(::isValidUserAgent).orEmpty(),
                indexerProxy = proxy,
                proxyUnreadable = proxyUnreadable
            )
        }
    }
}
