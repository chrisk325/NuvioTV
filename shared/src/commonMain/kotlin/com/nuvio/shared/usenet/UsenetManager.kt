package com.nuvio.shared.usenet

import com.nuvio.shared.model.AddonStreams
import com.nuvio.shared.model.Stream
import com.nuvio.shared.storage.KeyValueStore
import com.nuvio.shared.tmdb.TmdbService
import com.nuvio.shared.util.currentTimeMillis
import io.ktor.client.HttpClient
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray

/** What Test proxy found. */
data class UsenetProxyTest(val ok: Boolean, val message: String)

/** The release that opened ([source], after [attempts] fallbacks) and its session. */
data class UsenetOpened(val playback: UsenetPlayback, val source: Stream, val attempts: Int)

private const val BUDGET_MS = 120_000L
private const val FIRST_MS = 60_000L
private const val NEXT_MS = 30_000L

/**
 * Built-in Usenet for one profile (Swift: `core.usenet`): the engine, sources (providers and
 * indexers), settings, searches, statistics and the releases remembered as unplayable.
 *
 * Provider passwords and indexer API keys are kept in [secureStore] (the Keychain on tvOS), per
 * profile, and never synced.
 */
class UsenetManager internal constructor(
    http: HttpClient,
    tmdb: TmdbService,
    /** Device-wide, non-secret state (tuning, indexer caps and cooldowns, statistics). */
    private val deviceStore: KeyValueStore,
    private val profileStore: KeyValueStore,
    private val profileIndex: Int
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    /** Where sources (with their credentials) are kept; the app sets the Keychain before anything reads them. */
    var secureStore: KeyValueStore? = null
        set(value) { field = value; cachedSources = null; settingsStore.invalidate() }

    /** HTTP through the indexer proxy (the app's URLSession); without it a set proxy stops indexer traffic. */
    var proxyTransport: UsenetProxyTransport? = null

    private val settingsStore = UsenetSettingsStore(deviceStore) { secureStore }
    private val states = NewznabIndexerStates(deviceStore)
    val stats = UsenetSourceStats(deviceStore)
    val unplayable = UnplayableReleases(deviceStore)
    val client = NewznabClient(http, states, stats, { settingsStore.read().searchAgent },
        { IndexerRoute.of(settingsStore.read()) }, { proxyTransport })
    val remuxDb = RemuxDb(http, deviceStore)
    val search = BuiltInUsenetService(client, tmdb, unplayable, stats, remuxDb) { settingsStore.read() }
    val torznab = TorznabSourceService(search, client)
    val engine = UsenetEngine(http, { settingsStore.read() }, stats, unplayable, profileIndex)

    // --- Settings ------------------------------------------------------------------------------

    val settings: UsenetConfiguration get() = settingsStore.read()

    /** Throws [IllegalArgumentException] for invalid values. */
    @Throws(Exception::class)
    fun updateSettings(value: UsenetConfiguration) {
        val previous = settingsStore.read()
        settingsStore.write(value)
        if (previous != settingsStore.read()) engine.settingsChanged()
    }

    // --- Sources -------------------------------------------------------------------------------

    private var cachedSources: UsenetSourceConfiguration? = null
    private val sourcesKey get() = "usenet.sources.p$profileIndex"

    val sources: UsenetSourceConfiguration
        get() = cachedSources ?: ((secureStore ?: profileStore).getString(sourcesKey)?.let {
            runCatching { json.decodeFromString(UsenetSourceConfiguration.serializer(), it) }.getOrNull()
        } ?: UsenetSourceConfiguration()).also {
            cachedSources = it
            stats.knowProviders(it.providers)
        }

    /** Saves the profile's sources (validated); throws [IllegalArgumentException] with a message to show. */
    @Throws(Exception::class)
    fun updateSources(value: UsenetSourceConfiguration) {
        val normalized = value.normalized()
        normalized.validate()
        (secureStore ?: profileStore).putString(sourcesKey, json.encodeToString(UsenetSourceConfiguration.serializer(), normalized))
        cachedSources = normalized
        stats.knowProviders(normalized.providers)
        engine.cancelPrefetch()
    }

    @Throws(Exception::class)
    fun saveProvider(provider: UsenetProvider) {
        provider.validate()
        updateSources(sources.copy(providers = sources.providers.replaceOrAdd(provider) { it.id }))
    }

    @Throws(Exception::class)
    fun saveIndexer(indexer: UsenetIndexer) {
        indexer.validate()
        if (indexer.protocol == IndexerProtocol.TORZNAB) {
            val torznab = sources.torznab
            updateSources(sources.copy(torznab = torznab.copy(indexers = torznab.indexers.replaceOrAdd(indexer) { it.id })))
        } else {
            updateSources(sources.copy(indexers = sources.indexers.replaceOrAdd(indexer) { it.id }))
        }
    }

    @Throws(Exception::class)
    fun removeProvider(id: String) = updateSources(sources.copy(providers = sources.providers.filterNot { it.id == id }))

    @Throws(Exception::class)
    fun removeIndexer(id: String) = updateSources(sources.copy(indexers = sources.indexers.filterNot { it.id == id },
        torznab = sources.torznab.copy(indexers = sources.torznab.indexers.filterNot { it.id == id })))

    /** Moves a provider up (-1) or down (+1) within its priority. */
    @Throws(Exception::class)
    fun moveProvider(id: String, offset: Int) = updateSources(sources.copy(providers = moved(sources.providers, id, offset, { it.id }, { it.priority })))

    @Throws(Exception::class)
    fun moveIndexer(id: String, offset: Int) = updateSources(sources.copy(
        indexers = moved(sources.indexers, id, offset, { it.id }, { it.priority }),
        torznab = sources.torznab.copy(indexers = moved(sources.torznab.indexers, id, offset, { it.id }, { it.priority }))))

    private fun <T> moved(list: List<T>, id: String, offset: Int, idOf: (T) -> String, priorityOf: (T) -> Int): List<T> {
        val index = list.indexOfFirst { idOf(it) == id }
        val target = index + offset
        if (index < 0 || target !in list.indices || priorityOf(list[target]) != priorityOf(list[index])) return list
        return list.toMutableList().also { val item = it.removeAt(index); it.add(target, item) }
    }

    fun newProvider(): UsenetProvider = UsenetProvider(name = "Provider ${sources.providers.size + 1}")
    fun newIndexer(): UsenetIndexer = UsenetIndexer(name = "Indexer ${sources.indexers.size + 1}", apiPath = DEFAULT_API_PATH)
    fun newTorznabIndexer(): UsenetIndexer = UsenetIndexer(name = "Torznab ${sources.torznab.indexers.size + 1}",
        apiPath = DEFAULT_API_PATH, protocol = IndexerProtocol.TORZNAB)

    // --- Torznab -------------------------------------------------------------------------------

    val torznabSettings: TorznabConfiguration get() = sources.torznab

    @Throws(Exception::class)
    fun setTorznabEnabled(enabled: Boolean) = updateSources(sources.copy(torznab = sources.torznab.copy(enabled = enabled)))

    @Throws(Exception::class)
    fun setTorznabOnlyCached(onlyCached: Boolean) = updateSources(sources.copy(torznab = sources.torznab.copy(onlyCached = onlyCached)))

    /** 0 lists every cached result. */
    @Throws(Exception::class)
    fun setTorznabMaxResults(maxResults: Int) = updateSources(sources.copy(torznab = sources.torznab.copy(maxResults = maxResults)))

    fun searchesTorznab(type: String): Boolean = sources.torznab.ready && type.lowercase() in BUILT_IN_USENET_TYPES

    /** Torrents from the Torznab indexers; [cacheCheck] marks their debrid cache state. */
    suspend fun torznabSearch(type: String, videoId: String, season: Int?, episode: Int?, contentId: String?,
        catalogTitle: String?, catalogYear: Int?, cacheCheck: suspend (List<AddonStreams>) -> List<AddonStreams>): TorznabSearchResult? =
        torznab.search(sources, type, videoId, season, episode, contentId, catalogTitle, catalogYear, cacheCheck)

    fun indexerStatus(indexer: UsenetIndexer): IndexerStatus = client.status(indexer)

    /** Live check of an indexer's capabilities and API key; null when it works, else a message without secrets. */
    suspend fun testIndexer(indexer: UsenetIndexer): String? = try {
        indexer.validate()
        client.verify(indexer)
        null
    } catch (e: CancellationException) { throw e
    } catch (e: IllegalArgumentException) { e.message ?: "Invalid indexer"
    } catch (_: NewznabAuthException) { "The indexer rejected the API key."
    } catch (_: IndexerUnreachableException) { "Could not reach the indexer. Check the URL."
    } catch (_: NewznabQuotaException) { "The indexer's API limit is reached for now."
    } catch (e: IndexerCooldownException) { "The indexer's API limit is reached for now."
    } catch (e: IndexerHttpException) { "The indexer answered with HTTP ${e.code}."
    } catch (_: Exception) { "The indexer's answer was not a Newznab answer. Check the URL and API path." }

    // --- Searching -----------------------------------------------------------------------------

    /** Whether streams screens should search the built-in source for [type]. */
    fun searches(type: String): Boolean = sources.ready && type.lowercase() in BUILT_IN_USENET_TYPES

    fun searchFlow(type: String, videoId: String, season: Int?, episode: Int?, contentId: String?, runtimeMinutes: Int?,
        catalogTitle: String? = null, catalogYear: Int? = null): Flow<BuiltInUsenetResult> =
        search.search(sources, type, videoId, season, episode, contentId, runtimeMinutes, catalogTitle, catalogYear)

    /** Labels and orders the built-in group after a release's outcome changed. */
    fun arrange(groups: List<AddonStreams>): List<AddonStreams> =
        BuiltInUsenetService.arrangeOutcomes(groups, unplayable, sources.availableFirst)

    /**
     * The Usenet streams to try after [selected] failed, in the order shown (automatic fallback):
     * skips releases already known to fail. Empty when fallback is off.
     */
    fun fallbackCandidates(selected: Stream, shown: List<Stream>): List<Stream> {
        val cfg = settings
        if (!cfg.fallbackEnabled || !selected.isUsenet()) return emptyList()
        val start = shown.indexOfFirst { it.nzbUrl == selected.nzbUrl && it.servers == selected.servers }
        return shown.drop(if (start < 0) 0 else start + 1)
            .filter { it.isUsenet() && it.nzbUrl != selected.nzbUrl && !unplayable.contains(it) }
            .distinctBy { it.nzbUrl }
            .take(cfg.fallbackMaxAttempts)
    }

    /**
     * Opens [selected]; when it fails and automatic fallback is on, the next Usenet releases of
     * [shown] (in the order shown) within Android's budget: 60 s for the first, 30 s for each next,
     * 120 s in all. [onAttempt] tells each new attempt ("Missing articles. Trying next stream (attempt 2)…").
     * [season]/[episode] below 0 mean none. Throws the last failure; [UsenetEngine.cancelOpen] stops it.
     */
    @Throws(Exception::class)
    suspend fun openWithFallback(selected: Stream, shown: List<Stream>, season: Int, episode: Int,
        onAttempt: (String) -> Unit): UsenetOpened {
        val fallback = settings.fallbackEnabled
        val candidates = ArrayDeque(fallbackCandidates(selected, shown))
        val failedProviders = mutableSetOf<List<String>>()
        var current = selected
        var attempt = 0
        var spent = 0L
        while (true) {
            val allowance = minOf(BUDGET_MS - spent, if (!fallback) BUDGET_MS else if (attempt == 0) FIRST_MS else NEXT_MS)
            val started = currentTimeMillis()
            val waitedBefore = engine.repairWaitedMs
            try {
                return UsenetOpened(engine.open(current, season, episode, allowance), current, attempt)
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) {
                // Time spent waiting for a PAR2 repair is not preparation time.
                spent += (currentTimeMillis() - started - (engine.repairWaitedMs - waitedBefore)).coerceAtLeast(0)
                val failure = e as? UsenetPreparationException
                if (failure?.scope == UsenetPreparationException.Scope.ENGINE) throw e
                if (failure?.scope == UsenetPreparationException.Scope.PROVIDER) failedProviders += current.servers.orEmpty().sorted()
                if (spent >= BUDGET_MS) throw UsenetPreparationException("Usenet preparation time budget exhausted: ${e.message ?: "failed"}")
                var next: Stream? = null
                while (next == null && candidates.isNotEmpty()) {
                    val candidate = candidates.removeFirst()
                    if (candidate.servers.orEmpty().sorted() !in failedProviders && !unplayable.contains(candidate)) next = candidate
                }
                if (next == null) throw e
                attempt++
                val reason = usenetFailureReason(failure?.failure)
                    ?: e.message?.lineSequence()?.firstOrNull()?.trim()?.let(::usenetRedacted)?.take(80)
                onAttempt(if (reason.isNullOrBlank()) "Trying next stream (attempt $attempt)…"
                    else "${reason.trimEnd('.', ' ')}. Trying next stream (attempt $attempt)…")
                current = next
            }
        }
    }

    fun shutdown() {
        stats.flush()
        engine.onBackground()
    }

    fun onBackground() {
        stats.flush()
        engine.onBackground()
    }

    fun onForeground() = engine.onForeground()

    // --- Indexer proxy -------------------------------------------------------------------------

    /** The proxy as settings show it (no login), null when none is set. */
    val indexerProxyDisplay: String? get() = settings.proxy?.displayName()
    val indexerProxyUsername: String get() = settings.proxy?.username.orEmpty()
    val indexerProxyHasPassword: Boolean get() = settings.proxy?.password?.isNotEmpty() == true
    /** A proxy is set but could not be read: indexer requests are paused until it is set again. */
    val indexerProxyUnreadable: Boolean get() = settings.proxyUnreadable

    /** The indexer whose host the proxy test reaches: the first enabled one, else the first. */
    val proxyTestHost: String? get() = proxyTestIndexer()?.let { indexerHost(it.apiUrl) }

    private fun proxyTestIndexer() = sources.indexers.firstOrNull { it.enabled } ?: sources.indexers.firstOrNull()

    /**
     * Saves the proxy entered ([address], and a login of its own fields); a blank password keeps the
     * saved one for the same proxy and username. Throws [IllegalArgumentException] for an invalid address.
     */
    @Throws(Exception::class)
    fun saveIndexerProxy(address: String, username: String, password: String) {
        val proxy = IndexerProxy.entered(address, username, password, settings.proxy)
            ?: throw IllegalArgumentException("Enter an http:// or socks5:// address with a host name or IP address.")
        updateSettings(settings.copy(indexerProxy = proxy.url(), proxyUnreadable = false))
    }

    /** Indexers are reached directly again. */
    @Throws(Exception::class)
    fun turnOffIndexerProxy() = updateSettings(settings.copy(indexerProxy = "", proxyUnreadable = false))

    /**
     * Reaches the first indexer's host through the proxy entered, asking for its front page: no API
     * key, path or third-party service is involved. Returns whether it answered and what to show.
     */
    suspend fun testIndexerProxy(address: String, username: String, password: String): UsenetProxyTest {
        val proxy = IndexerProxy.entered(address, username, password, settings.proxy)
            ?: return UsenetProxyTest(false, "Enter an http:// or socks5:// address with a host name or IP address.")
        val indexer = proxyTestIndexer() ?: return UsenetProxyTest(false, "Add an indexer to test the proxy.")
        val host = indexerHost(indexer.apiUrl)
        val transport = proxyTransport ?: return UsenetProxyTest(false, "The proxy can't be used here.")
        val scheme = if (indexer.apiUrl.trim().startsWith("http://", ignoreCase = true)) "http" else "https"
        val result = try {
            transport.send("$scheme://$host/", "HEAD", mapOf(USER_AGENT to settings.searchAgent), proxy, 20.0)
        } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        return if (result != null && result.status > 0) UsenetProxyTest(true, "Reached $host through the proxy.")
        else UsenetProxyTest(false, "Could not reach $host through the proxy.")
    }

    // --- Phone setup page ----------------------------------------------------------------------

    /** The proxy as the phone sees it: its password is never sent back. */
    fun phoneProxySnapshot(): String = buildJsonObject {
        put("address", indexerProxyDisplay.orEmpty())
        put("username", indexerProxyUsername)
        put("hasPassword", indexerProxyHasPassword)
        put("unreadable", indexerProxyUnreadable)
        proxyTestHost?.let { put("testHost", it) }
    }.toString()

    /** Saves (or with "off", turns off) the proxy sent by the phone page; throws with a message to show. */
    @Throws(Exception::class)
    fun phoneSaveProxy(body: String) {
        val o = json.parseToJsonElement(body) as JsonObject
        if (o.flag("off") == true) turnOffIndexerProxy()
        else saveIndexerProxy(o.text("address").orEmpty(), o.text("username").orEmpty(), o.text("password").orEmpty())
    }

    suspend fun phoneTestProxy(body: String): UsenetProxyTest {
        val o = runCatching { json.parseToJsonElement(body) as JsonObject }.getOrNull()
            ?: return UsenetProxyTest(false, "Enter an http:// or socks5:// address with a host name or IP address.")
        return testIndexerProxy(o.text("address").orEmpty(), o.text("username").orEmpty(), o.text("password").orEmpty())
    }

    /**
     * The sources as the phone page sees them: no passwords or API keys, and no query part of an
     * indexer URL (it can hold keys); [hasPassword]/[hasKey] say whether one is saved.
     */
    fun phoneSnapshot(): String = buildJsonObject {
        putJsonArray("providers") {
            sources.providers.forEach { p ->
                add(buildJsonObject {
                    put("id", p.id); put("name", p.name); put("host", p.host); put("port", p.port); put("tls", p.tls)
                    put("username", p.username); put("hasPassword", p.password.isNotEmpty()); put("connections", p.connections)
                    put("priority", p.priority); put("enabled", p.enabled)
                })
            }
        }
        putJsonArray("indexers") {
            sources.indexers.forEach { i ->
                add(buildJsonObject {
                    put("id", i.id); put("name", i.name); put("apiUrl", i.apiUrl.substringBefore('?')); put("apiPath", i.apiPath)
                    put("hasKey", i.apiKey.isNotEmpty()); put("priority", i.priority); put("enabled", i.enabled)
                    i.fetchResultsLimit?.let { put("fetchResultsLimit", it) }
                    put("searchMode", i.searchMode.name)
                    put("rejectConflictingIds", i.rejectConflictingIds)
                    put("strictTitleMatching", i.strictTitleMatching)
                    put("searchUserAgent", i.searchUserAgent)
                    put("downloadUserAgent", i.downloadUserAgent)
                    put("movieCategories", i.movieCategories)
                    put("tvCategories", i.tvCategories)
                    put("timeoutSeconds", i.timeoutSeconds ?: -1)
                })
            }
        }
        put("customAddonName", sources.customAddonName)
        put("addonNameFormat", sources.addonNameFormat)
    }.toString()

    private fun JsonObject.text(name: String): String? = (this[name] as? JsonPrimitive)?.contentOrNull
    private fun JsonObject.number(name: String): Int? = (this[name] as? JsonPrimitive)?.let { it.intOrNull ?: it.contentOrNull?.trim()?.toIntOrNull() }
    private fun JsonObject.flag(name: String): Boolean? = (this[name] as? JsonPrimitive)?.let { it.booleanOrNull ?: it.contentOrNull?.toBooleanStrictOrNull() }

    /**
     * Saves a provider sent by the phone page. A blank password keeps the saved one only for the same
     * server and account (host, port, TLS, username), so a saved secret never goes to another server.
     * Returns the saved provider's name; throws with a message to show.
     */
    @Throws(Exception::class)
    fun phoneProvider(body: String): String = phoneProviderObject(json.parseToJsonElement(body) as JsonObject).also { saveProvider(it) }.name

    @Throws(Exception::class)
    fun phoneIndexer(body: String): String = phoneIndexerObject(json.parseToJsonElement(body) as JsonObject).also { saveIndexer(it) }.name

    private fun phoneProviderObject(o: JsonObject): UsenetProvider {
        val existing = o.text("id")?.let { id -> sources.providers.firstOrNull { it.id == id } }
        val base = existing ?: UsenetProvider()
        val edited = base.copy(
            name = o.text("name")?.trim() ?: base.name, host = o.text("host")?.trim() ?: base.host,
            port = o.number("port") ?: base.port, tls = o.flag("tls") ?: base.tls,
            username = o.text("username")?.trim() ?: base.username,
            connections = o.number("connections") ?: base.connections, priority = o.number("priority") ?: base.priority,
            enabled = o.flag("enabled") ?: base.enabled)
        val password = o.text("password").orEmpty()
        val sameServer = existing != null && existing.host == edited.host && existing.port == edited.port &&
            existing.tls == edited.tls && existing.username == edited.username
        return edited.copy(password = when {
            password.isNotEmpty() -> password
            sameServer -> existing!!.password
            else -> ""
        })
    }

    private fun phoneIndexerObject(o: JsonObject): UsenetIndexer {
        val existing = o.text("id")?.let { id -> sources.indexers.firstOrNull { it.id == id } }
        val base = existing ?: newIndexer()
        val url = o.text("apiUrl")?.trim()
        // The page never sees the saved query: an unchanged URL keeps it.
        val apiUrl = if (url != null && existing != null && url == existing.apiUrl.substringBefore('?')) existing.apiUrl else url ?: base.apiUrl
        val limit = o["fetchResultsLimit"]?.let { (it as? JsonPrimitive)?.contentOrNull?.trim()?.toIntOrNull() }
        val edited = base.copy(name = o.text("name")?.trim() ?: base.name, apiUrl = apiUrl,
            apiPath = o.text("apiPath")?.trim() ?: base.apiPath, priority = o.number("priority") ?: base.priority,
            enabled = o.flag("enabled") ?: base.enabled,
            fetchResultsLimit = if (o.containsKey("fetchResultsLimit")) limit else base.fetchResultsLimit,
            searchMode = o.text("searchMode")?.let { mode -> UsenetSearchMode.entries.firstOrNull { it.name == mode } } ?: base.searchMode,
            rejectConflictingIds = o.flag("rejectConflictingIds") ?: base.rejectConflictingIds,
            strictTitleMatching = o.flag("strictTitleMatching") ?: base.strictTitleMatching,
            // Missing keeps the saved value; blank uses the global setting or the default categories.
            searchUserAgent = o.text("searchUserAgent")?.trim() ?: base.searchUserAgent,
            downloadUserAgent = o.text("downloadUserAgent")?.trim() ?: base.downloadUserAgent,
            movieCategories = o.text("movieCategories")?.let(UsenetIndexer::normalizedCategories) ?: base.movieCategories,
            tvCategories = o.text("tvCategories")?.let(UsenetIndexer::normalizedCategories) ?: base.tvCategories,
            // -1 selects the default timeout.
            timeoutSeconds = when (val seconds = o.number("timeoutSeconds")) {
                null -> base.timeoutSeconds
                -1 -> null
                else -> seconds
            })
        val key = o.text("apiKey").orEmpty()
        val sameServer = existing != null && existing.apiUrl == edited.apiUrl && existing.apiPath == edited.apiPath
        return edited.copy(apiKey = when {
            key.isNotEmpty() -> key.trim()
            sameServer -> existing!!.apiKey
            else -> ""
        })
    }

    /** Saves the Usenet addon name and result label format sent by the phone page's Formatter section. */
    @Throws(Exception::class)
    fun phoneFormatter(body: String) {
        val o = json.parseToJsonElement(body) as JsonObject
        updateSources(sources.copy(customAddonName = o.text("customAddonName")?.trim() ?: sources.customAddonName,
            addonNameFormat = o.text("addonNameFormat")?.let(::normalizeUsenetAddonNameFormat) ?: sources.addonNameFormat))
    }

    /** Tests an indexer sent by the phone page (blank key: the saved one, for the same server). */
    suspend fun phoneTestIndexer(body: String): String? = try {
        testIndexer(phoneIndexerObject(json.parseToJsonElement(body) as JsonObject))
    } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message ?: "Invalid indexer" }

    /** The provider a phone page test means, with its saved password when it is the same server. */
    @Throws(Exception::class)
    fun phoneProviderForTest(body: String): UsenetProvider = phoneProviderObject(json.parseToJsonElement(body) as JsonObject)
}
