package com.nuvio.shared.usenet

import com.nuvio.shared.storage.KeyValueStore
import com.nuvio.shared.util.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlin.math.abs

enum class StatsPeriod { LAST_7_DAYS, LAST_30_DAYS, ALL_TIME }
enum class ContentKind { MOVIE, SHOW }
enum class RequestOutcome { ANSWERED, FAILED, LIMITED }
enum class SearchOutcome { ANSWERED, FAILED, PAUSED }

@Serializable
data class IndexerCounts(
    val searches: Int = 0,
    val emptySearches: Int = 0,
    val failedSearches: Int = 0,
    val pausedSearches: Int = 0,
    val releases: Long = 0,
    val requests: Int = 0,
    val failedRequests: Int = 0,
    val limitedRequests: Int = 0,
    val answered: Int = 0,
    val responseMs: Long = 0,
    val grabs: Int = 0,
    val played: Int = 0,
    val unavailable: Int = 0
) {
    operator fun plus(o: IndexerCounts) = IndexerCounts(searches + o.searches, emptySearches + o.emptySearches,
        failedSearches + o.failedSearches, pausedSearches + o.pausedSearches, releases + o.releases, requests + o.requests,
        failedRequests + o.failedRequests, limitedRequests + o.limitedRequests, answered + o.answered,
        responseMs + o.responseMs, grabs + o.grabs, played + o.played, unavailable + o.unavailable)

    val averageResponseMs: Long get() = if (answered > 0) responseMs / answered else 0
}

@Serializable
data class ProviderCounts(
    val sessions: Int = 0,
    val failedOpens: Int = 0,
    val articles: Long = 0,
    val bytes: Long = 0,
    val missing: Long = 0,
    val errors: Long = 0,
    val ttfbMs: Long = 0,
    val ttfbSessions: Int = 0
) {
    operator fun plus(o: ProviderCounts) = ProviderCounts(sessions + o.sessions, failedOpens + o.failedOpens,
        articles + o.articles, bytes + o.bytes, missing + o.missing, errors + o.errors, ttfbMs + o.ttfbMs, ttfbSessions + o.ttfbSessions)

    /** Share of the articles asked of it that it had, 0–100; null before it was asked. */
    val completion: Double? get() = (articles + missing).takeIf { it > 0 }?.let { articles * 100.0 / it }
    val averageTtfbMs: Long get() = if (ttfbSessions > 0) ttfbMs / ttfbSessions else 0
}

@Serializable
internal data class SourceRecord<T>(val since: Long, val touchedAt: Long, val total: T, val days: Map<Long, T> = emptyMap())

@Serializable
internal data class StoredUsenetStats(
    val indexers: Map<String, SourceRecord<IndexerCounts>> = emptyMap(),
    val providers: Map<String, SourceRecord<ProviderCounts>> = emptyMap(),
    /** NZB URL hash → indexer id, for releases listed in the last day. */
    val listed: Map<String, String> = emptyMap(),
    /** NZB URL hash → when its played/unavailable result last counted. */
    val outcomes: Map<String, Long> = emptyMap()
)

@Serializable
private data class ProviderReports(val providers: List<ProviderReport> = emptyList())

@Serializable
private data class ProviderReport(val server: Int = -1, val articles: Long = 0, val bytes: Long = 0,
    val missing: Long = 0, val errors: Long = 0, val ttfbMs: Double = 0.0)

/** Which account a server URL is: its host, port and username (not its password, connections or priority). */
internal fun providerAccount(serverUrl: String?): String? {
    val url = serverUrl ?: return null
    val scheme = url.substringBefore("://", "").lowercase().takeIf { it == "nntp" || it == "nntps" } ?: return null
    val rest = url.substringAfter("://").substringBefore('/').substringBefore('?')
    val user = if ('@' in rest) rest.substringBeforeLast('@').substringBefore(':') else ""
    val hostPort = rest.substringAfterLast('@')
    val host: String
    val port: Int?
    if (hostPort.startsWith("[")) {
        host = hostPort.substringBefore(']').removePrefix("[")
        port = hostPort.substringAfter("]:", "").toIntOrNull()
    } else {
        host = hostPort.substringBefore(':')
        port = hostPort.substringAfter(':', "").toIntOrNull()
    }
    if (host.isEmpty()) return null
    return "${host.lowercase()}:${port ?: if (scheme == "nntps") 563 else 119}\n$user"
}

/**
 * How each indexer and provider did. Kept per day for 30 days and in total under the sources' ids,
 * never with a name, key or credential; written at most every few seconds.
 */
class UsenetSourceStats internal constructor(private val store: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = false }
    private val changes = MutableStateFlow(0)
    val revision: StateFlow<Int> = changes.asStateFlow()
    private var data: StoredUsenetStats? = null
    private var dirty = false
    private var savedAt = 0L
    /** Provider account → provider id, from the profile's sources. */
    private var accounts: Map<String, String> = emptyMap()

    var period: StatsPeriod
        get() = store.getString(PERIOD_KEY)?.let { runCatching { StatsPeriod.valueOf(it) }.getOrNull() } ?: StatsPeriod.LAST_30_DAYS
        set(value) { store.putString(PERIOD_KEY, value.name); changes.value += 1 }

    /** [period] by name (LAST_7_DAYS, LAST_30_DAYS, ALL_TIME), for the settings screen. */
    var periodKey: String
        get() = period.name
        set(value) { period = runCatching { StatsPeriod.valueOf(value) }.getOrDefault(StatsPeriod.LAST_30_DAYS) }

    private fun load(): StoredUsenetStats = data ?: (store.getString(KEY)?.let {
        runCatching { json.decodeFromString(StoredUsenetStats.serializer(), it) }.getOrNull()
    } ?: StoredUsenetStats()).also { data = it }

    private fun today(now: Long) = now / DAY_MS

    private fun change(edit: (StoredUsenetStats) -> StoredUsenetStats) {
        data = edit(load())
        dirty = true
        changes.value += 1
        if (currentTimeMillis() - savedAt > SAVE_INTERVAL_MS) flush()
    }

    fun flush() {
        if (!dirty) return
        val now = currentTimeMillis()
        val cutoff = today(now) - DAYS
        val current = load()
        val pruned = current.copy(
            indexers = current.indexers.filterValues { now - it.touchedAt < FORGET_MS }.mapValues { (_, r) -> r.copy(days = r.days.filterKeys { it > cutoff }) },
            providers = current.providers.filterValues { now - it.touchedAt < FORGET_MS }.mapValues { (_, r) -> r.copy(days = r.days.filterKeys { it > cutoff }) },
            listed = current.listed.entries.toList().takeLast(MAX_LISTED).associate { it.key to it.value },
            outcomes = current.outcomes.filterValues { now - it < OUTCOME_INTERVAL_MS }
        )
        data = pruned
        store.putString(KEY, json.encodeToString(StoredUsenetStats.serializer(), pruned))
        dirty = false
        savedAt = now
    }

    fun reset() {
        data = StoredUsenetStats()
        store.putString(KEY, null)
        dirty = false
        changes.value += 1
    }

    private fun <T> SourceRecord<T>?.add(now: Long, empty: T, delta: T, plus: (T, T) -> T): SourceRecord<T> {
        val day = today(now)
        val record = this ?: SourceRecord(now, now, empty)
        return record.copy(touchedAt = now, total = plus(record.total, delta),
            days = record.days + (day to plus(record.days[day] ?: empty, delta)))
    }

    private fun indexer(id: String, delta: IndexerCounts) = change { s ->
        val now = currentTimeMillis()
        s.copy(indexers = s.indexers + (id to s.indexers[id].add(now, IndexerCounts(), delta, IndexerCounts::plus)))
    }

    private fun provider(id: String, delta: ProviderCounts) = change { s ->
        val now = currentTimeMillis()
        s.copy(providers = s.providers + (id to s.providers[id].add(now, ProviderCounts(), delta, ProviderCounts::plus)))
    }

    @Suppress("UNUSED_PARAMETER")
    internal fun indexerRequest(id: String, kind: ContentKind?, outcome: RequestOutcome, elapsedMs: Long) = indexer(id, when (outcome) {
        RequestOutcome.ANSWERED -> IndexerCounts(requests = 1, answered = 1, responseMs = elapsedMs.coerceAtLeast(0))
        RequestOutcome.FAILED -> IndexerCounts(requests = 1, failedRequests = 1)
        RequestOutcome.LIMITED -> IndexerCounts(requests = 1, limitedRequests = 1)
    })

    @Suppress("UNUSED_PARAMETER")
    internal fun indexerSearch(id: String, kind: ContentKind, outcome: SearchOutcome, found: Int = 0) = indexer(id, when (outcome) {
        SearchOutcome.ANSWERED -> IndexerCounts(searches = 1, emptySearches = if (found == 0) 1 else 0, releases = found.toLong())
        SearchOutcome.FAILED -> IndexerCounts(searches = 1, failedSearches = 1)
        SearchOutcome.PAUSED -> IndexerCounts(searches = 1, pausedSearches = 1)
    })

    /** Remembers which indexer listed each release, so its download and outcome count for it. */
    internal fun remember(nzbUrls: List<String>, indexerId: String) {
        if (nzbUrls.isEmpty()) return
        val s = load()
        data = s.copy(listed = s.listed + nzbUrls.associate { Sha256.hex(it) to indexerId })
        dirty = true
    }

    private fun indexerOf(nzbUrl: String?): String? = nzbUrl?.let { load().listed[Sha256.hex(it)] }

    internal fun grabbed(nzbUrl: String?) { indexerOf(nzbUrl)?.let { indexer(it, IndexerCounts(grabs = 1)) } }

    internal fun played(nzbUrl: String?) = outcome(nzbUrl) { IndexerCounts(played = 1) }
    internal fun unavailable(nzbUrl: String?) = outcome(nzbUrl) { IndexerCounts(unavailable = 1) }

    private fun outcome(nzbUrl: String?, delta: () -> IndexerCounts) {
        val id = indexerOf(nzbUrl) ?: return
        val key = Sha256.hex(nzbUrl!!)
        val now = currentTimeMillis()
        val last = load().outcomes[key]
        if (last != null && abs(now - last) < OUTCOME_INTERVAL_MS) return
        val s = load()
        data = s.copy(outcomes = s.outcomes + (key to now))
        indexer(id, delta())
    }

    /** Tells which provider id each server account is, so counts follow a provider through edits. */
    internal fun knowProviders(providers: List<UsenetProvider>) {
        accounts = providers.mapNotNull { p -> providerAccount(p.serverUrl())?.let { it to p.id } }.toMap()
    }

    /** What each provider did for a session the engine closed, or for an open it refused. */
    internal fun providerSession(servers: List<String>, report: String, refused: Boolean = false, failure: String? = null) {
        val parsed = runCatching { json.decodeFromString(ProviderReports.serializer(), report) }.getOrNull() ?: return
        val blamed = refused && failure in UnplayableReleases.KINDS && failure != "blank-content"
        val askedAny = parsed.providers.any { it.articles + it.missing + it.errors > 0 }
        if (refused && !askedAny) return
        for ((index, server) in servers.withIndex()) {
            val id = accounts[providerAccount(server) ?: continue] ?: continue
            val r = parsed.providers.firstOrNull { it.server == index }
            provider(id, ProviderCounts(
                sessions = 1,
                failedOpens = if (blamed && r != null && r.missing + r.errors > 0) 1 else 0,
                articles = r?.articles ?: 0, bytes = r?.bytes ?: 0, missing = r?.missing ?: 0, errors = r?.errors ?: 0,
                ttfbMs = r?.ttfbMs?.toLong()?.takeIf { it > 0 } ?: 0, ttfbSessions = if ((r?.ttfbMs ?: 0.0) > 0) 1 else 0))
        }
    }

    private fun <T> SourceRecord<T>.select(period: StatsPeriod, empty: T, plus: (T, T) -> T): T = when (period) {
        StatsPeriod.ALL_TIME -> total
        StatsPeriod.LAST_7_DAYS -> days.filterKeys { it > today(currentTimeMillis()) - 7 }.values.fold(empty, plus)
        StatsPeriod.LAST_30_DAYS -> days.filterKeys { it > today(currentTimeMillis()) - DAYS }.values.fold(empty, plus)
    }

    fun indexerCounts(id: String): IndexerCounts = load().indexers[id]?.select(period, IndexerCounts(), IndexerCounts::plus) ?: IndexerCounts()
    fun providerCounts(id: String): ProviderCounts = load().providers[id]?.select(period, ProviderCounts(), ProviderCounts::plus) ?: ProviderCounts()

    private companion object {
        const val KEY = "usenet.stats.v1"
        const val PERIOD_KEY = "usenet.stats.period"
        const val DAY_MS = 86_400_000L
        const val DAYS = 30
        const val FORGET_MS = 180L * DAY_MS
        const val SAVE_INTERVAL_MS = 5_000L
        const val OUTCOME_INTERVAL_MS = 12 * 3600_000L
        const val MAX_LISTED = 5_000
    }
}
