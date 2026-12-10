package com.nuvio.shared.usenet

import com.nuvio.shared.model.Stream
import com.nuvio.shared.model.StreamBehaviorHints
import com.nuvio.shared.model.Subtitle
import com.nuvio.shared.util.currentTimeMillis
import io.ktor.client.HttpClient
import io.ktor.client.plugins.timeout
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.contentType
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import kotlin.random.Random

/**
 * Where the engine runs: the app links the Go engine as a static library (tvOS cannot start a
 * child process) and implements this with its C API. Swift: `UsenetEngineBridge`.
 */
interface UsenetEngineHost {
    /** True when the real engine is linked (false for a build made without it). */
    val isAvailable: Boolean
    /** Directory for the engine's NZB cache. */
    val nzbCacheDir: String
    /** nuvio_usenet_start: the bootstrap record in, {"protocol":1,"port":N} or {"error":"…"} out. Blocks briefly. */
    fun start(bootstrapJson: String): String
    /** nuvio_usenet_stop: closes the server and its sessions. */
    fun stop()
}

/** Control-plane failures only; media errors use the player's own recovery. */
class UsenetPreparationException(
    message: String,
    val scope: Scope = Scope.SOURCE,
    /** The engine's X-Usenet-Failure kind, such as "missing-article". */
    val failure: String? = null,
    /** The engine's X-Usenet-Providers report for an open it refused. */
    val providers: String? = null,
    /** The engine's X-Usenet-Repair: the PAR2 repair a "repairing" failure waits for. */
    val repair: String? = null
) : Exception(message) {
    enum class Scope { SOURCE, PROVIDER, ENGINE }
}

/** Where a PAR2 repair the engine runs for a release has got to, as GET /repairs/{key} reports it. */
data class UsenetRepairProgress(
    val stage: String,
    val done: Long,
    val total: Long,
    val queued: Boolean,
    val finished: Boolean,
    val ok: Boolean
) {
    /** How far the current stage is, from 0 to 1, or null before it knows its size. */
    val fraction: Double? get() = if (total > 0) (done.toDouble() / total).coerceIn(0.0, 1.0) else null

    val message: String get() {
        val percent = ((fraction ?: 0.0) * 100).toInt()
        return when {
            queued -> "Missing articles found. Waiting to rebuild them from PAR2…"
            stage == "checking" -> "Rebuilding missing articles from PAR2: checking the release… $percent%"
            stage == "recovery" -> "Rebuilding missing articles from PAR2: downloading recovery data… $percent%"
            stage == "reading" -> "Rebuilding missing articles from PAR2: reading the release… $percent%"
            else -> "Rebuilding missing articles from PAR2… $percent%"
        }
    }

    companion object {
        fun parse(text: String): UsenetRepairProgress? = runCatching {
            val root = Json.parseToJsonElement(text) as JsonObject
            val progress = root["progress"] as? JsonObject
            fun JsonObject?.long(name: String) = (this?.get(name) as? JsonPrimitive)?.longOrNull ?: 0L
            fun JsonObject.flag(name: String) = (this[name] as? JsonPrimitive)?.booleanOrNull ?: false
            UsenetRepairProgress(
                stage = (progress?.get("stage") as? JsonPrimitive)?.contentOrNull.orEmpty(),
                done = progress.long("done"), total = progress.long("total"),
                queued = root.flag("queued"), finished = root.flag("finished"), ok = root.flag("ok"))
        }.getOrNull()
    }
}

/** A Usenet release the engine opened: the player plays [url]. */
data class UsenetPlayback(
    val url: String,
    /** The original stream with [url] in place of its NZB; its subtitles include the release's own. */
    val stream: Stream,
    val filename: String,
    val size: Long
)

data class UsenetProviderLive(val server: Int, val articles: Long, val bytes: Long, val missing: Long, val errors: Long, val ttfbMs: Double?)

data class UsenetLiveStats(val providers: List<UsenetProviderLive>, val filledArticles: Long, val failure: String?) {
    val bytes: Long get() = providers.sumOf { it.bytes }
    val articles: Long get() = providers.sumOf { it.articles }
    val missing: Long get() = providers.sumOf { it.missing }
    val errors: Long get() = providers.sumOf { it.errors }
    val completion: Double? get() = (articles + missing).takeIf { it > 0 }?.let { (articles * 1000.0 / it).toLong() / 10.0 }
}

/** What the last Usenet start measured: from the click to the opened session, and to the first frame. */
data class UsenetStartupReport(val recordedAtMs: Long, val openMs: Long, val firstFrameMs: Long?, val nzbCache: String?,
    val fastMkvStartup: Boolean, val fastNzbFetch: Boolean)

/** The player URL for a session path "/stream/<id>/<name>"; disc clips keep their BDMV/STREAM folders. */
internal fun usenetStreamUrl(endpoint: String, id: String, path: String): String {
    val name = path.removePrefix("/stream/$id/")
    return "$endpoint/stream/$id/" + name.split('/').joinToString("/") { encodeUriSegment(it) }
}

internal fun encodeUriSegment(segment: String): String = buildString {
    for (byte in segment.encodeToByteArray()) {
        val c = byte.toInt() and 0xFF
        if (c < 0x80 && (c.toChar().isLetterOrDigit() || c.toChar() in "_-!.~'()*")) append(c.toChar())
        else { append('%'); append("0123456789ABCDEF"[c shr 4]); append("0123456789ABCDEF"[c and 15]) }
    }
}

/** Engine and network messages can carry URLs, whose queries hold API keys: keep only the host. */
fun usenetRedacted(message: String): String =
    message.replace(Regex("""(https?|nntps?)://(?:[^@\s/"]*@)?([^/\s"?]+)[^\s"]*"""), "$1://$2/…").take(240)

/** What the player says for an engine failure kind (X-Usenet-Failure on a 410 answer). */
fun usenetFailureExplanation(kind: String?): String? = when (kind) {
    "missing-article", "hole-limit" -> "Parts of this release are missing from your Usenet providers."
    "invalid-article" -> "Parts of this release are damaged."
    "provider-authentication" -> "Your Usenet provider refused the login. Check the username and password."
    "provider-quota" -> "Your Usenet provider's quota is used up."
    "blank-content" -> "This release is empty (a fake upload)."
    "proxy" -> "The NZB couldn't be downloaded through your indexer proxy. Check it in Settings › Usenet."
    else -> null
}

/** A few words per engine failure kind, for "Trying next stream" messages. */
fun usenetFailureReason(kind: String?): String? = when (kind) {
    "missing-article" -> "Articles missing on your providers"
    "hole-limit" -> "Too many missing articles"
    "invalid-article" -> "Damaged articles"
    "provider-authentication" -> "Provider login failed"
    "provider-quota" -> "Provider quota reached"
    "provider" -> "Provider unavailable"
    "blank-content" -> "Empty release"
    "proxy" -> "Indexer proxy unreachable"
    else -> null
}

/** Failures the same release repeats with the same providers: no point retrying it. */
fun isPermanentUsenetFailure(kind: String?): Boolean =
    kind in setOf("missing-article", "hole-limit", "invalid-article", "provider-authentication", "provider-quota")

/**
 * The in-process engine and its sessions (Android's UsenetSidecar). One session plays at a time; a
 * prefetched one is reused when its release is chosen. Only the player that owns a session releases it.
 */
class UsenetEngine internal constructor(
    private val http: HttpClient,
    private val settings: () -> UsenetConfiguration,
    private val stats: UsenetSourceStats,
    private val unplayable: UnplayableReleases,
    private val profileIndex: Int
) {
    var host: UsenetEngineHost? = null

    private val json = Json { ignoreUnknownKeys = true }
    private val mutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var endpoint: String? = null
    private var token: String? = null
    /** The profile and memory target the running engine started with; another one restarts it when idle. */
    private var runningProfile: String? = null
    /** What the running engine named in its readiness record beyond protocol 1 (e.g. "nzbProxy"). */
    private var engineFeatures: Set<String> = emptySet()
    private var sessionId: String? = null
    private var playbackUrl: String? = null
    private var sessionServers: Map<String, List<String>> = emptyMap()
    private var idleStop: Job? = null
    private var foreground = true
    /** The PAR2 repair key of each session the engine named one for, by playback URL. */
    private var sessionRepairs: Map<String, String> = emptyMap()

    /** The PAR2 repair playback is waiting for, while it waits; null otherwise. Polled by the UI. */
    var repairProgress: UsenetRepairProgress? = null
        private set
    /** Total time spent waiting for repairs; open budgets leave it out. */
    var repairWaitedMs: Long = 0L
        private set

    private data class PreparationKey(val nzb: String?, val servers: List<String>?, val headers: Map<String, String>,
        val fileIdx: Int?, val selector: String?, val season: Int?, val episode: Int?, val configuration: UsenetConfiguration)
    private var prepared: UsenetPlayback? = null
    private var preparedKey: PreparationKey? = null
    private var preparedExpiry: Job? = null
    private var prefetchJob: Job? = null
    private var prefetchKey: PreparationKey? = null

    private var trace: Pair<String, Long>? = null
    private var pendingReport: UsenetStartupReport? = null
    var lastStartup: UsenetStartupReport? = null
        private set

    val isAvailable: Boolean get() = host?.isAvailable == true

    private fun engineSeason(stream: Stream, season: Int?, episode: Int?): Pair<Int?, Int?> =
        if (stream.usenetSeason != null && stream.usenetEpisode != null) stream.usenetSeason to stream.usenetEpisode else season to episode

    /** An add-on's User-Agent, or a built-in indexer's own, takes precedence over the download setting. */
    private fun nzbHeaders(stream: Stream, configuration: UsenetConfiguration): Map<String, String> {
        val headers = stream.behaviorHints?.proxyHeaders?.request.orEmpty()
        return if (headers.keys.any { it.equals(USER_AGENT, ignoreCase = true) }) headers
        else headers + (USER_AGENT to configuration.downloadAgent)
    }

    private fun key(stream: Stream, season: Int?, episode: Int?): PreparationKey {
        val configuration = settings()
        val (s, e) = engineSeason(stream, season, episode)
        return PreparationKey(stream.nzbUrl, stream.servers, nzbHeaders(stream, configuration), stream.fileIdx,
            stream.fileMustInclude, s, e, configuration)
    }

    private var openJob: Deferred<UsenetPlayback>? = null

    /**
     * The proxy the engine downloads the NZB through, or null for a direct download. A proxy that
     * cannot be read, or an engine that would ignore it, stops the open: a direct download would show
     * the indexer the device's address.
     */
    private fun nzbProxy(configuration: UsenetConfiguration): String? = when (val route = IndexerRoute.of(configuration)) {
        IndexerRoute.Direct -> null
        IndexerRoute.Unavailable -> throw UsenetPreparationException(
            "The indexer proxy could not be read. Set it again in Usenet settings.", UsenetPreparationException.Scope.ENGINE, "proxy")
        is IndexerRoute.Via -> if (NZB_PROXY_FEATURE in engineFeatures) route.proxy.url() else throw UsenetPreparationException(
            "This Usenet engine cannot use the indexer proxy.", UsenetPreparationException.Scope.ENGINE, "proxy")
    }

    /**
     * Opens [stream] (or reuses its prefetched session) within [timeoutMs]. Throws
     * [UsenetPreparationException]; [cancelOpen] abandons it. [season]/[episode] below 0 mean none.
     */
    @Throws(Exception::class)
    suspend fun open(stream: Stream, season: Int, episode: Int, timeoutMs: Long): UsenetPlayback {
        val job = scope.async {
            preparationTimeout(timeoutMs) { openWaitingForRepairs(stream, season.takeIf { it >= 0 }, episode.takeIf { it >= 0 }) }
                ?: throw UsenetPreparationException("Took too long to open")
        }
        openJob = job
        return job.await()
    }

    /**
     * A release whose missing articles the engine is rebuilding from PAR2 is waited for, while
     * [repairProgress] reports the repair, and opened again once it is done.
     */
    private suspend fun openWaitingForRepairs(stream: Stream, season: Int?, episode: Int?): UsenetPlayback {
        repeat(MAX_REPAIR_WAITS) {
            try {
                return openNow(stream, season, episode)
            } catch (e: UsenetPreparationException) {
                val key = e.repair?.takeIf { e.failure == REPAIRING } ?: throw e
                awaitRepair(key)
            }
        }
        return openNow(stream, season, episode)
    }

    /**
     * Runs [block] for at most [timeoutMs], except that time spent waiting for a PAR2 repair does
     * not count: the repair's end starts the clock again. Null when it ran out of time.
     */
    private suspend fun <T : Any> preparationTimeout(timeoutMs: Long, block: suspend () -> T): T? = coroutineScope {
        val work = async { block() }
        var result: T? = withTimeoutOrNull(timeoutMs) { work.await() }
        while (result == null && repairProgress != null) {
            while (result == null && repairProgress != null) result = withTimeoutOrNull(1_000L) { work.await() }
            if (result == null) result = withTimeoutOrNull(timeoutMs) { work.await() }
        }
        if (result == null) work.cancel()
        result
    }

    /**
     * Waits for the PAR2 repair [key] to finish, reporting it in [repairProgress]. Returns whether it
     * rebuilt what was missing; false also when the engine has no such repair or stopped.
     */
    @Throws(Exception::class)
    suspend fun awaitRepair(key: String): Boolean {
        val started = currentTimeMillis()
        try {
            repairProgress = UsenetRepairProgress("", 0, 0, queued = true, finished = false, ok = false)
            var unanswered = 0
            while (unanswered < 3) {
                currentCoroutineContext().ensureActive()
                if (endpoint == null) return false
                val state = repairState(key)
                if (state == null) unanswered++ else {
                    unanswered = 0
                    repairProgress = state
                    if (state.finished) return state.ok
                }
                delay(REPAIR_PROGRESS_POLL_MS)
            }
            return false
        } finally {
            repairProgress = null
            repairWaitedMs += currentTimeMillis() - started
        }
    }

    /** The key of the PAR2 repair the session at [url] would wait for, while that repair is not done. */
    @Throws(Exception::class)
    suspend fun unfinishedRepair(url: String): String? {
        val key = sessionRepairs[url] ?: return null
        return repairState(key)?.takeIf { !it.finished }?.let { key }
    }

    private suspend fun repairState(key: String): UsenetRepairProgress? {
        val base = endpoint ?: return null
        val bearer = token ?: return null
        return runCatching {
            val response = http.get("$base/repairs/${encodeUriSegment(key)}") {
                header("Authorization", "Bearer $bearer")
                timeout { requestTimeoutMillis = 5_000 }
            }
            if (response.status.value in 200..299) UsenetRepairProgress.parse(response.bodyAsText()) else null
        }.getOrNull()
    }

    /** Whether the engine is rebuilding, or about to rebuild, a release from its PAR2 files. */
    private suspend fun repairingLocked(): Boolean {
        val base = endpoint ?: return false
        if (PAR2_REPAIR_FEATURE !in engineFeatures) return false
        val text = runCatching {
            val response = http.get("$base/repairs") {
                header("Authorization", "Bearer $token")
                timeout { requestTimeoutMillis = 2_000 }
            }
            if (response.status.value in 200..299) response.bodyAsText() else null
        }.getOrNull() ?: return false
        val repairs = runCatching { (json.parseToJsonElement(text) as JsonObject)["repairs"] as? JsonObject }.getOrNull() ?: return false
        return repairs.values.any { ((it as? JsonObject)?.get("finished") as? JsonPrimitive)?.booleanOrNull == false }
    }

    /**
     * Stops the engine once no session owns it, [delayMs] from now, unless it is rebuilding a
     * release from PAR2: then it is asked again every [REPAIR_POLL_MS] until the repair is done.
     */
    private suspend fun stopWhenIdle(delayMs: Long) {
        delay(delayMs)
        while (true) {
            mutex.withLock {
                if (sessionId != null) return
                if (!repairingLocked()) { stopLocked(); return }
            }
            delay(REPAIR_POLL_MS)
        }
    }

    /** The user cancelled the preparation, or left the screen. */
    fun cancelOpen() {
        openJob?.cancel()
        openJob = null
    }

    private suspend fun openNow(stream: Stream, season: Int?, episode: Int?): UsenetPlayback = withContext(Dispatchers.Default) {
        val key = key(stream, season, episode)
        val pending = prefetchJob?.takeIf { prefetchKey == key }
        if (pending == null) prefetchJob?.cancel()
        pending?.join()
        mutex.withLock {
            prefetchJob = null; prefetchKey = null
            val cached = prepared
            if (cached != null && preparedKey == key && endpoint != null) {
                clearPreparedLocked()
                trace = cached.url to currentTimeMillis()
                return@withLock cached
            }
            if (prepared != null) releaseSessionLocked()
            val started = currentTimeMillis()
            openLocked(stream, season, episode).also { trace = it.url to started }
        }
    }

    /** Opt-in (Prepare first result): opens a release ahead of the click. Silent on failure. */
    fun prefetch(stream: Stream, season: Int?, episode: Int?) {
        if (!stream.isUsenet() || !settings().prefetchResults || !isAvailable) return
        val key = key(stream, season, episode)
        if (prefetchKey == key && prefetchJob?.isActive == true) return
        prefetchJob?.cancel()
        prefetchKey = key
        prefetchJob = scope.launch {
            mutex.withLock {
                if (!foreground || (sessionId != null && prepared == null)) return@withLock
                if (prepared != null) { if (preparedKey == key) return@withLock; releaseSessionLocked() }
                try {
                    val opened = openLocked(stream, season, episode)
                    prepared = opened
                    preparedKey = key
                    preparedExpiry = scope.launch {
                        delay(120_000)
                        mutex.withLock { if (prepared === opened) releaseSessionLocked() }
                    }
                } catch (e: CancellationException) { throw e
                } catch (_: Exception) { }
            }
        }
    }

    fun cancelPrefetch() {
        prefetchJob?.cancel(); prefetchJob = null; prefetchKey = null
        scope.launch { mutex.withLock { if (prepared != null) releaseSessionLocked() } }
    }

    private suspend fun openLocked(stream: Stream, season: Int?, episode: Int?): UsenetPlayback {
        val configuration = settings()
        var previousId = sessionId
        var openedId: String? = null
        try {
            startLocked()
            previousId = sessionId
            val nzbProxy = nzbProxy(configuration)
            val (engineSeason, engineEpisode) = engineSeason(stream, season, episode)
            val request = buildJsonObject {
                put("keepSessionId", previousId ?: "")
                put("cacheScope", "unscoped")
                put("legacyCacheScope", profileIndex.toString())
                put("nzbUrl", stream.nzbUrl)
                putJsonArray("servers") { stream.servers.orEmpty().forEach { add(JsonPrimitive(it)) } }
                stream.fileIdx?.let { put("fileIdx", it) }
                stream.fileMustInclude?.let { put("fileMustInclude", it) }
                engineSeason?.let { put("season", it) }
                engineEpisode?.let { put("episode", it) }
                putJsonObject("headers") { nzbHeaders(stream, configuration).forEach { (k, v) -> put(k, v) } }
                putJsonObject("config") {
                    put("profile", configuration.profile)
                    put("readAhead", configuration.readAhead)
                    put("maxConnections", configuration.maxConnections)
                    put("fastMkvStartup", configuration.fastMkvStartup)
                    put("fastNzbFetch", configuration.fastNzbFetch)
                    put("cacheNzb", configuration.cacheNzb)
                    put("allowPrivateNetwork", configuration.allowPrivateNetwork)
                    put("holeFilling", configuration.holeFilling)
                    put("maxMissingArticles", configuration.maxMissingArticles)
                    put("maxConsecutiveMissing", configuration.maxConsecutiveMissing)
                    // An engine without repairs ignores these; one with them rebuilds what playback finds
                    // missing, and reads that reach those articles answer "repairing" to be waited for.
                    if (configuration.par2Repair) {
                        put("par2Repair", true)
                        put("par2RepairWait", true)
                    }
                    nzbProxy?.let { put("nzbProxy", it) }
                }
            }
            val result = json.parseToJsonElement(control("/sessions", request.toString())) as JsonObject
            val newId = result.string("id") ?: error("Invalid engine answer")
            val newPath = result.string("path") ?: error("Invalid engine answer")
            require(newId.matches(Regex("[0-9a-f]{48}")) && newPath.startsWith("/stream/$newId/")) { "Invalid engine answer" }
            openedId = newId
            val base = endpoint ?: error("Engine stopped")
            val url = usenetStreamUrl(base, newId, newPath)
            val nativeSubtitles = (result["subtitles"] as? JsonArray).orEmpty().mapNotNull { item ->
                val o = item as? JsonObject ?: return@mapNotNull null
                val subtitleId = o.string("id")?.takeIf { it.toIntOrNull() != null } ?: return@mapNotNull null
                Subtitle(id = "usenet-$newId-$subtitleId",
                    url = "$base/subtitle/$newId/$subtitleId/${encodeUriSegment(o.string("filename") ?: "subtitle.srt")}",
                    lang = o.string("lang") ?: "und", addonName = stream.addonName, addonLogo = stream.addonLogo, isStreamProvided = true)
            }
            val filename = result.string("filename") ?: newPath.substringAfterLast('/')
            val size = (result["size"] as? JsonPrimitive)?.longOrNull ?: 0L
            val resolved = stream.copy(url = url, externalUrl = null, infoHash = null,
                subtitles = stream.subtitles + nativeSubtitles,
                behaviorHints = (stream.behaviorHints ?: StreamBehaviorHints(null, null, null)).copy(
                    proxyHeaders = null, filename = filename, videoSize = size))
            sessionId = newId
            playbackUrl = url
            result.string("repair")?.takeIf { it.isNotBlank() }?.let { sessionRepairs = sessionRepairs + (url to it) }
            sessionServers = sessionServers.filterKeys { it == previousId } + (newId to stream.servers.orEmpty())
            val lookup = (((result["startup"] as? JsonObject)?.get("nzbCache")) as? JsonObject)?.string("lookup")
            if (lookup == "miss" || lookup == "disabled") stats.grabbed(stream.nzbUrl)
            pendingReport = UsenetStartupReport(currentTimeMillis(), 0, null, lookup, configuration.fastMkvStartup, configuration.fastNzbFetch)
            previousId?.let { retire(it) }
            return UsenetPlayback(url, resolved, filename, size)
        } catch (e: Exception) {
            val repairing = (e as? UsenetPreparationException)?.failure == REPAIRING
            (e as? UsenetPreparationException)?.takeUnless { repairing }?.let { failure ->
                failure.failure?.let {
                    unplayable.record(stream, it)
                    if (it in UnplayableReleases.KINDS) stats.unavailable(stream.nzbUrl)
                }
                failure.providers?.let { report ->
                    runCatching { stats.providerSession(stream.servers.orEmpty(), report, refused = true, failure = failure.failure) }
                }
            }
            if (previousId != null && sessionId == previousId && endpoint != null) {
                openedId?.let { retire(it) }
            } else if (repairing && endpoint != null) {
                // The engine is rebuilding the release: keep it for the open that follows the repair.
                if (sessionId == null) { idleStop?.cancel(); idleStop = scope.launch { stopWhenIdle(REPAIR_POLL_MS) } }
            } else if (e !is CancellationException) {
                stopLocked()
            }
            throw e
        }
    }

    /** Closes a replaced session in the background; the engine also reconciles abandoned ones on the next open. */
    private fun retire(id: String) {
        scope.launch {
            repeat(3) { attempt ->
                if (attempt > 0) delay(1_000L * attempt)
                val answer = runCatching { withTimeoutOrNull(2_000L) { control("/sessions/$id", null, delete = true) } }.getOrNull()
                if (answer != null) { report(id, answer); return@launch }
            }
        }
    }

    private fun report(id: String, answer: String) {
        val servers = sessionServers[id] ?: return
        sessionServers = sessionServers - id
        runCatching { stats.providerSession(servers, answer) }
    }

    /** The player showed the first frame of [url]: the release played (labels it AVAILABLE) and the startup is recorded. */
    fun firstFrame(url: String, stream: Stream) {
        unplayable.recordPlayed(stream)
        stats.played(stream.nzbUrl)
        val (traced, started) = trace ?: return
        if (traced != url) return
        trace = null
        val now = currentTimeMillis()
        lastStartup = (pendingReport ?: UsenetStartupReport(now, 0, null, null, settings().fastMkvStartup, settings().fastNzbFetch))
            .copy(recordedAtMs = now, firstFrameMs = now - started)
    }

    /** The playing release failed with an engine [kind]: remembered for results and fallback. */
    fun playbackFailed(stream: Stream, kind: String?) {
        unplayable.record(stream, kind)
        if (kind in UnplayableReleases.KINDS) stats.unavailable(stream.nzbUrl)
    }

    /** Live counts for the overlay; null when [url] is not the playing session. */
    @Throws(Exception::class)
    suspend fun liveStats(url: String): UsenetLiveStats? {
        if (url != playbackUrl) return null
        val id = sessionId ?: return null
        val base = endpoint ?: return null
        val bearer = token ?: return null
        return runCatching {
            val response = http.get("$base/sessions/$id/diagnostics") {
                header("Authorization", "Bearer $bearer")
                timeout { requestTimeoutMillis = 1_500 }
            }
            if (response.status.value !in 200..299) return@runCatching null
            val root = json.parseToJsonElement(response.bodyAsText()) as JsonObject
            val providers = (root["providers"] as? JsonArray).orEmpty().mapNotNull { item ->
                val p = item as? JsonObject ?: return@mapNotNull null
                fun long(name: String) = (p[name] as? JsonPrimitive)?.longOrNull ?: 0L
                UsenetProviderLive((p["server"] as? JsonPrimitive)?.longOrNull?.toInt() ?: -1, long("articles"), long("bytes"),
                    long("missing"), long("errors"), (p["ttfbMs"] as? JsonPrimitive)?.doubleOrNull?.takeIf { it > 0 })
            }
            UsenetLiveStats(providers, (root["filledArticles"] as? JsonPrimitive)?.longOrNull ?: 0L,
                (root["streamFailure"] as? JsonPrimitive)?.takeIf { it.isString }?.contentOrNull?.takeIf { it.isNotBlank() })
        }.getOrNull()
    }

    fun isSessionUrl(url: String?): Boolean = url != null && url.startsWith("http://127.0.0.1:") && url.contains("/stream/")

    /** Only the session [url] owns is released: an older screen must not end a newer one. */
    fun release(url: String?) {
        if (url != null && url == playbackUrl) cancelOpen()
        scope.launch { mutex.withLock { if (url != null && url == playbackUrl) releaseSessionLocked() } }
    }

    private suspend fun releaseSessionLocked() {
        clearPreparedLocked()
        val id = sessionId
        sessionId = null; playbackUrl = null
        if (id != null) {
            val answer = try { withTimeoutOrNull(2_000L) { control("/sessions/$id", null, delete = true) } }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            if (answer == null) { stopLocked(); return }
            report(id, answer)
        }
        if (!foreground) { stopLocked(); return }
        idleStop?.cancel()
        if (settings().prewarmOnLaunch) { idleStop = null; return }
        // Keep the Go runtime across episode changes, dropping sockets, credentials and buffers.
        idleStop = scope.launch { stopWhenIdle(30_000) }
    }

    private fun clearPreparedLocked() {
        preparedExpiry?.cancel(); preparedExpiry = null
        prepared = null; preparedKey = null
    }

    /** Starts the engine early (Start engine at launch), or when results first include Usenet. */
    fun prewarm(always: Boolean = false) {
        if (!isAvailable || (!always && !settings().prewarmOnLaunch)) return
        scope.launch {
            mutex.withLock {
                if (!foreground || sessionId != null) return@withLock
                try {
                    startLocked()
                    if (!settings().prewarmOnLaunch) {
                        idleStop?.cancel()
                        idleStop = scope.launch { stopWhenIdle(120_000) }
                    }
                } catch (e: CancellationException) { throw e } catch (_: Exception) { stopLocked() }
            }
        }
    }

    fun onBackground() {
        foreground = false
        prefetchJob?.cancel(); prefetchJob = null; prefetchKey = null
        scope.launch {
            mutex.withLock {
                if (sessionId != null && prepared == null) return@withLock
                // A PAR2 repair keeps the engine until it is done; the next play reads what it rebuilt.
                if (sessionId == null && endpoint != null && repairingLocked()) {
                    idleStop?.cancel(); idleStop = scope.launch { stopWhenIdle(REPAIR_POLL_MS) }
                } else { clearPreparedLocked(); sessionId = null; stopLocked() }
            }
        }
    }

    fun onForeground() {
        foreground = true
        prewarm()
    }

    /** Settings changed: unused sessions go, and a restart applies a new memory profile. */
    fun settingsChanged() {
        cancelPrefetch()
        prewarm()
    }

    private suspend fun healthy(): Boolean {
        val base = endpoint ?: return false
        return runCatching {
            http.get("$base/health") { header("Authorization", "Bearer $token"); timeout { requestTimeoutMillis = 1_500 } }
                .status.value in 200..299
        }.getOrDefault(false)
    }

    private suspend fun startLocked() {
        idleStop?.cancel(); idleStop = null
        val host = host ?: throw UsenetPreparationException("The Usenet engine isn't set up in this app.", UsenetPreparationException.Scope.ENGINE)
        if (!host.isAvailable) throw UsenetPreparationException("This build does not include the Usenet engine.", UsenetPreparationException.Scope.ENGINE)
        val cfg = settings()
        if (endpoint != null && (runningProfile == "${cfg.profile}:${cfg.memoryMiB}" || sessionId != null)) {
            // tvOS may reclaim the listening socket of a suspended app: check before reuse.
            if (healthy()) return
        }
        stopLocked()
        val secret = Random.nextBytes(32).joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
        val bootstrap = buildJsonObject {
            put("token", secret)
            put("nzbCacheDir", if (cfg.cacheNzb) host.nzbCacheDir else "")
            put("memoryMiB", cfg.memoryMiB)
            // The engine verifies TLS with the system trust store (Security framework).
            putJsonArray("certificates") { }
        }
        val record = withTimeoutOrNull(15_000) { withContext(Dispatchers.Default) { host.start(bootstrap.toString()) } }
            ?: throw UsenetPreparationException("The Usenet engine did not start.", UsenetPreparationException.Scope.ENGINE)
        val parsed = runCatching { json.parseToJsonElement(record) as JsonObject }.getOrNull()
        parsed?.string("error")?.let { throw UsenetPreparationException(it, UsenetPreparationException.Scope.ENGINE) }
        val port = (parsed?.get("port") as? JsonPrimitive)?.longOrNull?.toInt()
        if (parsed == null || (parsed["protocol"] as? JsonPrimitive)?.longOrNull != 1L || port == null || port !in 1..65535) {
            throw UsenetPreparationException("The Usenet engine did not start.", UsenetPreparationException.Scope.ENGINE)
        }
        endpoint = "http://127.0.0.1:$port"
        token = secret
        runningProfile = "${cfg.profile}:${cfg.memoryMiB}"
        engineFeatures = (parsed["features"] as? JsonArray).orEmpty()
            .mapNotNull { (it as? JsonPrimitive)?.takeIf { p -> p.isString }?.content?.takeIf(String::isNotEmpty) }.toSet()
    }

    private fun stopLocked() {
        clearPreparedLocked()
        idleStop?.cancel(); idleStop = null
        sessionServers = emptyMap()
        val wasRunning = endpoint != null
        endpoint = null; token = null; runningProfile = null; engineFeatures = emptySet(); sessionId = null; playbackUrl = null
        sessionRepairs = emptyMap()
        if (wasRunning) runCatching { host?.stop() }
    }

    private suspend fun control(path: String, payload: String?, delete: Boolean = false): String {
        val base = endpoint ?: throw UsenetPreparationException("The Usenet engine stopped.", UsenetPreparationException.Scope.ENGINE)
        val bearer = token
        val response: HttpResponse = try {
            if (delete) http.delete("$base$path") {
                header("Authorization", "Bearer $bearer")
                timeout { requestTimeoutMillis = 150_000; socketTimeoutMillis = 120_000 }
            } else http.post("$base$path") {
                header("Authorization", "Bearer $bearer")
                contentType(ContentType.Application.Json)
                setBody(payload.orEmpty())
                timeout { requestTimeoutMillis = 150_000; socketTimeoutMillis = 120_000 }
            }
        } catch (e: CancellationException) { throw e
        } catch (_: Exception) {
            throw UsenetPreparationException("Couldn't reach the Usenet engine.", UsenetPreparationException.Scope.ENGINE)
        }
        val text = runCatching { response.bodyAsText() }.getOrDefault("")
        if (response.status.value in 200..299) return text
        val failure = response.headers["X-Usenet-Failure"]
        val scope = when (failure) {
            "configuration" -> UsenetPreparationException.Scope.ENGINE
            "provider" -> UsenetPreparationException.Scope.PROVIDER
            // Every release would fail the same way until the proxy is fixed.
            "proxy" -> UsenetPreparationException.Scope.ENGINE
            else -> UsenetPreparationException.Scope.SOURCE
        }
        throw UsenetPreparationException(usenetRedacted(text.take(240)).ifBlank { "Usenet engine error ${response.status.value}" },
            scope, failure, providers = response.headers["X-Usenet-Providers"], repair = response.headers["X-Usenet-Repair"])
    }

    private companion object {
        const val NZB_PROXY_FEATURE = "nzbProxy"
        const val PAR2_REPAIR_FEATURE = "par2Repair"
        const val REPAIR_POLL_MS = 30_000L
        const val REPAIR_PROGRESS_POLL_MS = 2_000L
        /** How many repairs one open waits for before it gives up waiting. */
        const val MAX_REPAIR_WAITS = 2
        /** The engine's X-Usenet-Failure for a read that waits for a PAR2 repair. */
        const val REPAIRING = "repairing"
    }

    private fun JsonObject.string(name: String): String? = (this[name] as? JsonPrimitive)?.takeIf { it.isString }?.content
}
