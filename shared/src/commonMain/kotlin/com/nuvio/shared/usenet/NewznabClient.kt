package com.nuvio.shared.usenet

import com.nuvio.shared.storage.KeyValueStore
import com.nuvio.shared.util.currentTimeMillis
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsChannel
import io.ktor.http.Url
import io.ktor.utils.io.readAvailable
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json

/** Requests to an indexer are paused until [until] because it reported a limit. */
class IndexerCooldownException(val until: Long) : IllegalStateException("Indexer limit reached")

/** The indexer answered with an HTTP error status and no Newznab error that says more. */
class IndexerHttpException(val code: Int) : IllegalStateException("Indexer HTTP $code")

/** The indexer could not be reached. */
class IndexerUnreachableException : IllegalStateException("Could not reach indexer")

/** One request through [UsenetProxyTransport], cancelled with its coroutine. */
internal suspend fun UsenetProxyTransport.send(url: String, method: String, headers: Map<String, String>,
    proxy: IndexerProxy, timeoutSeconds: Double): UsenetTransportResult =
    kotlinx.coroutines.suspendCancellableCoroutine { continuation ->
        val call = request(url, method, headers, proxy.url(), timeoutSeconds) { result ->
            if (continuation.isActive) continuation.resumeWith(Result.success(result))
        }
        continuation.invokeOnCancellation { call.cancel() }
    }

internal fun isSearchRejection(e: Exception): Boolean = e is NewznabUnsupportedSearchException ||
    (e is IndexerHttpException && e.code in 400..499 && e.code !in setOf(401, 403, 408, 429))

/** Why the last request to an indexer failed. Categories only: raw errors could echo keys. */
@Serializable
enum class IndexerProblem { AUTH, UNREACHABLE, RESPONSE, PROXY }

/** What settings show for an indexer: a limit pause, the last failure, and what it reported left for today. */
data class IndexerStatus(
    val pausedUntil: Long = 0,
    val problem: IndexerProblem? = null,
    val apiHitsLeft: Int? = null,
    val grabsLeft: Int? = null,
    val leftAt: Long = 0
)

@Serializable
internal data class NewznabIndexerState(
    val caps: NewznabCapabilities? = null,
    val capsFetchedAt: Long = 0,
    val blockedUntil: Long = 0,
    val touchedAt: Long = 0,
    val problem: IndexerProblem? = null,
    val apiHitsLeft: Int? = null,
    val grabsLeft: Int? = null,
    val leftAt: Long = 0
)

/** Capabilities and limit cooldowns per indexer, kept across restarts; keyed by a hash of endpoint and key. */
internal class NewznabIndexerStates(private val store: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), NewznabIndexerState.serializer())
    private var loaded: MutableMap<String, NewznabIndexerState>? = null
    private val changes = MutableStateFlow(0)
    val revision: StateFlow<Int> = changes.asStateFlow()

    private val states: MutableMap<String, NewznabIndexerState>
        get() = loaded ?: (runCatching { json.decodeFromString(serializer, store.getString(KEY) ?: "{}") }
            .getOrDefault(emptyMap())).toMutableMap().also { loaded = it }

    fun get(indexer: UsenetIndexer): NewznabIndexerState? = states[indexer.stateKey()]

    fun update(indexer: UsenetIndexer, change: (NewznabIndexerState) -> NewznabIndexerState) {
        val key = indexer.stateKey()
        val now = currentTimeMillis()
        val all = states
        all[key] = change(all[key] ?: NewznabIndexerState()).copy(touchedAt = now)
        all.entries.removeAll { now - it.value.touchedAt > RETENTION_MS }
        while (all.size > MAX_ENTRIES) all.remove(all.minBy { it.value.touchedAt }.key)
        store.putString(KEY, json.encodeToString(serializer, all.toMap()))
        changes.value += 1
    }

    fun clear() {
        loaded = mutableMapOf()
        store.putString(KEY, null)
        changes.value += 1
    }

    private companion object {
        const val KEY = "usenet.indexerState.v1"
        const val RETENTION_MS = 30L * 24 * 3600 * 1000
        const val MAX_ENTRIES = 100
    }
}

/** Newznab requests with caps caching, season caching, cooldowns and paging. */
class NewznabClient internal constructor(
    private val http: HttpClient,
    private val states: NewznabIndexerStates,
    private val stats: UsenetSourceStats?,
    /** The global User-Agent of the next request; settings can change it at any time. An indexer's own comes first. */
    private val agent: () -> String,
    /** Where the next request goes; settings can change it at any time. */
    private val route: () -> IndexerRoute = { IndexerRoute.Direct },
    private val transport: () -> UsenetProxyTransport? = { null }
) {
    private val seasons = LinkedHashMap<String, Pair<Long, List<UsenetRelease>>>()

    suspend fun capabilities(indexer: UsenetIndexer, live: Boolean = false): NewznabCapabilities {
        val cached = states.get(indexer)?.takeIf { it.caps != null }
        // Capabilities saved before the indexer's own name and site were read are fetched again once.
        if (!live && cached?.caps?.server != null && now() - cached.capsFetchedAt < CAPS_TTL_MS) return cached.caps
        val caps = try {
            request(indexer, NewznabProtocol.apiUrl(indexer, "caps").build(), live, parse = NewznabProtocol::capabilities)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) {
            if (!live && cached != null) return cached.caps!! else throw e
        }
        states.update(indexer) { it.copy(caps = caps, capsFetchedAt = now()) }
        return caps
    }

    suspend fun search(indexer: UsenetIndexer, request: UsenetSearchRequest, caps: NewznabCapabilities,
        results: Int = UsenetSourceConfiguration.DEFAULT_INDEXER_RESULTS): List<UsenetRelease> = coroutineScope {
        val season = async {
            try {
                Result.success(seasonReleases(indexer, request, caps, results).orEmpty()
                    .filter { NewznabProtocol.matches(it, request, idSearch = true, requireNumbering = true) })
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { Result.failure(e) }
        }
        val url = NewznabProtocol.searchUrl(indexer, request, caps) ?: return@coroutineScope season.await().getOrThrow()
        val episode = try {
            pages(indexer, url, request, caps, results).filter { NewznabProtocol.matches(it, request, NewznabProtocol.isIdSearch(url)) }
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { return@coroutineScope season.await().getOrNull()?.takeIf { it.isNotEmpty() } ?: throw e }
        (episode + season.await().getOrDefault(emptyList())).distinctBy { it.nzbUrl }
    }

    /** Checks the endpoint and the API key with live requests: caps, then a one-result search. */
    suspend fun verify(indexer: UsenetIndexer) {
        capabilities(indexer, live = true)
        val latest = NewznabProtocol.apiUrl(indexer, "search").apply { parameters["limit"] = "1" }.build()
        request(indexer, latest, ignoreCooldown = true, parse = NewznabProtocol::requireSearchAnswer)
    }

    private suspend fun seasonReleases(indexer: UsenetIndexer, request: UsenetSearchRequest,
        caps: NewznabCapabilities, results: Int): List<UsenetRelease>? {
        val url = NewznabProtocol.searchUrl(indexer, request, caps, wholeSeason = true) ?: return null
        val key = "$url#$results"
        seasons[key]?.takeIf { now() - it.first < SEASON_TTL_MS }?.let { cached ->
            return cached.second.map { it.copy(indexerId = indexer.id, indexerName = indexer.name) }
        }
        val releases = try {
            pages(indexer, url, request, caps, results, wholeSeason = true)
        } catch (e: CancellationException) { throw e }
        catch (e: Exception) { if (isSearchRejection(e)) emptyList() else throw e }
        seasons.remove(key)
        seasons[key] = now() to releases
        while (seasons.size > MAX_SEASONS) seasons.remove(seasons.keys.first())
        return releases
    }

    private suspend fun pages(indexer: UsenetIndexer, url: Url, request: UsenetSearchRequest,
        caps: NewznabCapabilities, results: Int, wholeSeason: Boolean = false): List<UsenetRelease> {
        require(results >= 0) { "Invalid fetch limit" }
        val limit = caps.limit.coerceIn(1, 100)
        val kind = if (request.series) ContentKind.SHOW else ContentKind.MOVIE
        val releases = mutableListOf<UsenetRelease>()
        val seenUrls = hashSetOf<String>()
        val seenPages = hashSetOf<String>()
        var offset = 0
        while (results == 0 || offset < results) {
            currentCoroutineContext().ensureActive()
            val pageSize = if (results == 0) limit else minOf(limit, results - offset)
            val base = if (offset == 0) url else NewznabProtocol.searchUrl(indexer, request, caps, offset, wholeSeason) ?: break
            val next = NewznabProtocol.withLimit(base, pageSize)
            val answer = try {
                request(indexer, next, kind = kind) { xml -> NewznabProtocol.releases(xml, indexer, caps) to Sha256.hex(xml) }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { if (offset == 0) throw e else break }
            val (page, fingerprint) = answer
            if (page.items == 0 || !seenPages.add(fingerprint)) break
            val fresh = page.releases.filter { seenUrls.add(it.nzbUrl) }
            if (page.releases.isNotEmpty() && fresh.isEmpty()) break
            releases += if (results == 0) fresh else fresh.take(pageSize)
            if (offset > Int.MAX_VALUE - pageSize) break
            offset += pageSize
            if (page.total?.let { offset >= it } ?: (page.items < pageSize)) break
        }
        return releases
    }

    private class IndexerResponse(val code: Int, val headers: Map<String, String>, val body: String)

    private suspend fun <T> request(indexer: UsenetIndexer, url: Url, ignoreCooldown: Boolean = false,
        kind: ContentKind? = null, parse: (String) -> T): T {
        val blockedUntil = states.get(indexer)?.blockedUntil ?: 0
        if (!ignoreCooldown && blockedUntil > now()) throw IndexerCooldownException(blockedUntil)
        fun count(outcome: RequestOutcome, elapsedMs: Long = 0) = stats?.indexerRequest(indexer.id, kind, outcome, elapsedMs)
        val started = now()
        val response = try { get(indexer, url) }
            catch (e: CancellationException) { throw e }
            catch (e: IndexerUnreachableException) {
                count(RequestOutcome.FAILED)
                // Through a proxy, the proxy is the likelier cause, and the one the user can fix.
                note(indexer, if (route() != IndexerRoute.Direct) IndexerProblem.PROXY else IndexerProblem.UNREACHABLE)
                throw e
            }
            catch (e: IndexerProxyException) { count(RequestOutcome.FAILED); note(indexer, IndexerProblem.PROXY); throw e }
            catch (e: Exception) { count(RequestOutcome.FAILED); note(indexer, IndexerProblem.RESPONSE); throw e }
        val elapsedMs = now() - started
        val retryAfter = UsenetDates.retryAfterMs(response.headers["retry-after"])
        if (response.code == 429) {
            count(RequestOutcome.LIMITED)
            throw cooldown(indexer, retryAfter?.coerceAtMost(MAX_THROTTLE_MS) ?: THROTTLE_MS)
        }
        return try {
            if (response.code !in 200..299) {
                NewznabProtocol.throwIfKnownError(response.body)
                if (response.code == 401 || response.code == 403) throw NewznabAuthException()
                throw IndexerHttpException(response.code)
            }
            parse(response.body).also {
                val apiHitsLeft = left(response.headers, API_LEFT_HEADERS)
                val grabsLeft = left(response.headers, GRABS_LEFT_HEADERS)
                if (apiHitsLeft == 0 || grabsLeft == 0) cooldown(indexer, EXHAUSTED_MS)
                if (apiHitsLeft != null || grabsLeft != null) states.update(indexer) {
                    it.copy(problem = null, apiHitsLeft = apiHitsLeft, grabsLeft = grabsLeft, leftAt = now())
                } else note(indexer, null)
                count(RequestOutcome.ANSWERED, elapsedMs)
            }
        } catch (_: NewznabQuotaException) {
            count(RequestOutcome.LIMITED)
            throw cooldown(indexer, retryAfter ?: QUOTA_MS)
        } catch (e: NewznabAuthException) {
            count(RequestOutcome.FAILED)
            note(indexer, IndexerProblem.AUTH); throw e
        } catch (e: CancellationException) { throw e
        } catch (e: Exception) {
            count(RequestOutcome.FAILED)
            note(indexer, IndexerProblem.RESPONSE); throw e
        }
    }

    private fun note(indexer: UsenetIndexer, problem: IndexerProblem?) {
        if (states.get(indexer)?.problem != problem) states.update(indexer) { it.copy(problem = problem) }
    }

    val statusChanges: StateFlow<Int> get() = states.revision

    fun status(indexer: UsenetIndexer): IndexerStatus = states.get(indexer).let { state ->
        val fresh = state != null && now() - state.leftAt < LEFT_TTL_MS
        IndexerStatus(state?.blockedUntil?.takeIf { it > now() } ?: 0, state?.problem, state?.apiHitsLeft?.takeIf { fresh },
            state?.grabsLeft?.takeIf { fresh }, state?.leftAt?.takeIf { fresh } ?: 0)
    }

    private fun left(headers: Map<String, String>, names: List<String>) =
        names.firstNotNullOfOrNull { headers[it.lowercase()]?.trim()?.toIntOrNull() }?.coerceAtLeast(0)

    private fun cooldown(indexer: UsenetIndexer, durationMs: Long): IndexerCooldownException {
        states.update(indexer) { it.copy(blockedUntil = maxOf(it.blockedUntil, now() + durationMs)) }
        return IndexerCooldownException(states.get(indexer)?.blockedUntil ?: (now() + durationMs))
    }

    private fun now() = currentTimeMillis()

    /** Requests that report redirects instead of following them: a .torrent link may redirect to a magnet. */
    private val torrentHttp: HttpClient by lazy { http.config { followRedirects = false } }

    /**
     * The info hash of a Torznab release that only gave a .torrent link. Jackett and Prowlarr often
     * answer that link with a redirect to a magnet, which names the hash; otherwise the .torrent file
     * is read and hashed. Null when neither works. Goes through the indexer proxy like searches (where
     * only a magnet answer is read), with [indexer]'s own User-Agent when it has one.
     */
    suspend fun torrentInfoHash(link: String, indexer: UsenetIndexer? = null): String? {
        var url = runCatching { Url(link) }.getOrNull() ?: return null
        repeat(MAX_TORRENT_REDIRECTS) {
            val answer = try { torrentRequest(url, indexer) }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { return null } ?: return null
            val location = answer.location
            when {
                answer.code in 300..399 && location != null -> {
                    if (location.startsWith("magnet:", ignoreCase = true)) return TorznabProtocol.magnetInfoHash(location)
                    url = TorznabProtocol.resolve(url, location)?.let { runCatching { Url(it) }.getOrNull() } ?: return null
                }
                answer.code in 200..299 -> {
                    val body = answer.body ?: return null
                    // Some indexers answer with the magnet as text.
                    val text = body.copyOf(minOf(body.size, 2048)).decodeToString().trim()
                    if (text.startsWith("magnet:", ignoreCase = true)) return TorznabProtocol.magnetInfoHash(text)
                    return if (answer.binary) TorznabProtocol.torrentInfoHash(body) else null
                }
                else -> return null
            }
        }
        return null
    }

    private class TorrentAnswer(val code: Int, val location: String?, val body: ByteArray?, val binary: Boolean)

    private suspend fun torrentRequest(url: Url, indexer: UsenetIndexer?): TorrentAnswer? = when (val current = route()) {
        IndexerRoute.Direct -> {
            val response = torrentHttp.get(url) {
                header(USER_AGENT, indexer?.searchAgent(agent()) ?: agent())
                header("Cache-Control", "no-store")
                timeout { requestTimeoutMillis = 15_000; connectTimeoutMillis = 10_000; socketTimeoutMillis = 10_000 }
            }
            val body = if (response.status.value in 200..299) readLimited(response, MAX_TORRENT_BYTES) else null
            TorrentAnswer(response.status.value, response.headers["Location"], body, binary = true)
        }
        IndexerRoute.Unavailable -> null
        is IndexerRoute.Via -> {
            val transport = transport() ?: return null
            val result = transport.send(url.toString(), "GET",
                mapOf(USER_AGENT to (indexer?.searchAgent(agent()) ?: agent()), "Cache-Control" to "no-store"), current.proxy, 15.0)
            if (result.status <= 0) null
            else TorrentAnswer(result.status, result.headers.entries.firstOrNull { it.key.equals("Location", true) }?.value,
                result.body?.encodeToByteArray(), binary = false)
        }
    }

    private suspend fun readLimited(response: HttpResponse, limit: Int): ByteArray {
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(64 * 1024)
        val out = ArrayList<ByteArray>()
        var total = 0
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read < 0) break
            if (read == 0) continue
            total += read
            check(total <= limit) { "Response is too large" }
            out += buffer.copyOf(read)
        }
        val bytes = ByteArray(total)
        var at = 0
        for (chunk in out) { chunk.copyInto(bytes, at); at += chunk.size }
        return bytes
    }

    private suspend fun get(indexer: UsenetIndexer, url: Url): IndexerResponse = when (val current = route()) {
        IndexerRoute.Direct -> getDirect(indexer, url)
        // Never a direct request instead: the indexer would see the device's address.
        IndexerRoute.Unavailable -> throw IndexerProxyException("The indexer proxy setting could not be read")
        is IndexerRoute.Via -> getVia(indexer, url, current.proxy)
    }

    private suspend fun getVia(indexer: UsenetIndexer, url: Url, proxy: IndexerProxy): IndexerResponse {
        val transport = transport() ?: throw IndexerProxyException("The indexer proxy isn't available here")
        val result = transport.send(url.toString(), "GET", mapOf(USER_AGENT to indexer.searchAgent(agent()), "Cache-Control" to "no-store"),
            proxy, indexer.timeoutMillis / 1000.0)
        if (result.status <= 0) throw IndexerUnreachableException()
        val body = result.body.orEmpty()
        check(body.length <= MAX_XML_BYTES) { "Indexer response is too large" }
        return IndexerResponse(result.status, result.headers.mapKeys { it.key.lowercase() }, body)
    }

    private suspend fun getDirect(indexer: UsenetIndexer, url: Url): IndexerResponse {
        val response: HttpResponse = try {
            http.get(url) {
                header(USER_AGENT, indexer.searchAgent(agent()))
                header("Cache-Control", "no-store")
                // The indexer's own timeout bounds the whole request; reading may wait as long, so a
                // slow first byte is not cut short by a shorter socket timeout.
                val limit = indexer.timeoutMillis
                timeout {
                    requestTimeoutMillis = limit
                    connectTimeoutMillis = minOf(10_000L, limit)
                    socketTimeoutMillis = if (indexer.timeoutSeconds == null) 20_000L else limit
                }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { throw IndexerUnreachableException() }
        val channel = response.bodyAsChannel()
        val buffer = ByteArray(64 * 1024)
        val out = ArrayList<ByteArray>()
        var total = 0
        while (true) {
            val read = channel.readAvailable(buffer, 0, buffer.size)
            if (read < 0) break
            if (read == 0) continue
            total += read
            check(total <= MAX_XML_BYTES) { "Indexer response is too large" }
            out += buffer.copyOf(read)
        }
        val bytes = ByteArray(total)
        var at = 0
        for (chunk in out) { chunk.copyInto(bytes, at); at += chunk.size }
        val headers = response.headers.entries().associate { it.key.lowercase() to it.value.firstOrNull().orEmpty() }
        return IndexerResponse(response.status.value, headers, bytes.decodeToString())
    }

    private companion object {
        const val MAX_XML_BYTES = 4 * 1024 * 1024
        const val MAX_TORRENT_BYTES = 8 * 1024 * 1024
        const val MAX_TORRENT_REDIRECTS = 5
        const val CAPS_TTL_MS = 7L * 24 * 3600 * 1000
        const val THROTTLE_MS = 60_000L
        const val MAX_THROTTLE_MS = 15 * 60_000L
        const val QUOTA_MS = 30 * 60_000L
        const val EXHAUSTED_MS = 15 * 60_000L
        const val SEASON_TTL_MS = 2 * 3600_000L
        const val MAX_SEASONS = 50
        const val LEFT_TTL_MS = 24 * 3600_000L
        val API_LEFT_HEADERS = listOf("X-RateLimit-Daily-Remaining", "x-api-remaining")
        val GRABS_LEFT_HEADERS = listOf("X-DNZBLimit-Daily-Remaining", "x-grab-remaining")
    }
}
