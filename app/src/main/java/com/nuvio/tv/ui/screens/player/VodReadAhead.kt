package com.nuvio.tv.ui.screens.player

import android.net.Uri
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.ceil

/**
 * Disk read-ahead for progressive streams (debrid links and the local Usenet engine).
 *
 * The player's own buffer lives in RAM and is capped by the memory budget, which holds well under
 * a minute of a high-bitrate remux. A scene that runs above the link speed for longer than that
 * drains it and the player stalls, even when the file's average bitrate is below the link. Here a
 * background writer downloads ahead of the player into the VOD disk cache, as far as the cache can
 * hold, at whatever rate the link gives. The player reads that region straight off disk.
 *
 * While it runs, memory holds only the first seconds ([ramLimitUs]) and storage holds everything
 * after them. If the read-ahead cannot do its part, the limit goes away and the player buffers in
 * memory as it does without a disk cache.
 *
 * The player's cache source is read-only while this runs: a writing reader locks every byte from
 * its read point to the next cached span, which for an unbounded request is the rest of the file,
 * and that would leave nothing for the read-ahead to lock. As a pure reader it takes no lock, reads
 * the network only where the read-ahead has not been, and moves onto disk the moment it reaches
 * data the read-ahead wrote.
 *
 * It also watches the link against the file's bitrate. When the file needs more than the link
 * gives, no buffer can keep up; [hint] then says how long a pause would build enough head start.
 */
@UnstableApi
internal object VodReadAhead {

    private const val TAG = "VodReadAhead"

    data class PlaybackState(
        val positionMs: Long,
        val bufferedPositionMs: Long,
        val durationMs: Long,
        val isPlaying: Boolean,
        val isBuffering: Boolean
    ) {
        val userPaused: Boolean get() = !isPlaying && !isBuffering
        val bufferedAheadMs: Long get() = (bufferedPositionMs - positionMs).coerceAtLeast(0L)
    }

    /**
     * The link is slower than the file. [pauseMinutes] is how long a pause builds enough lead;
     * [smoothMinutes] is how much playback that lead then covers, or -1 when it covers the rest
     * of the title.
     */
    data class SlowLinkHint(
        val linkMbps: Int,
        val fileMbps: Int,
        val pauseMinutes: Int,
        val smoothMinutes: Int
    )

    /** Set by the player controller; read on the read-ahead thread. Must be safe off the main thread. */
    @Volatile var playbackStateProvider: (() -> PlaybackState?)? = null

    /**
     * Memory holds all it is going to, by time or by bytes. A high-bitrate file can fill the byte
     * budget before it reaches the seconds the read-ahead waits for.
     */
    @Volatile var ramFull: Boolean = false

    @Volatile var hint: SlowLinkHint? = null
        private set

    @Volatile private var trackedKey: String? = null
    @Volatile private var frontierBytes: Long = -1L
    @Volatile private var reportedContentLength: Long = -1L

    @Volatile private var prefetcher: Prefetcher? = null
    private var owner: Any? = null
    private val lock = Any()

    /** [sessionOwner] is the factory that started it; only it can stop it (see [stop]). */
    fun start(
        sessionOwner: Any,
        cache: Cache,
        upstreamFactory: DataSource.Factory,
        uri: Uri,
        key: String,
        leadCapBytes: Long,
        workers: Int = DEFAULT_WORKERS,
        startBufferSeconds: Int = DEFAULT_START_BUFFER_SECONDS
    ) {
        synchronized(lock) {
            stopLocked()
            owner = sessionOwner
            trackedKey = key
            frontierBytes = -1L
            reportedContentLength = -1L
            hint = null
            ramFull = false
            if (leadCapBytes < MIN_LEAD_CAP_BYTES) {
                Log.i(TAG, "off: cache leaves ${leadCapBytes / MB} MB of lead, below ${MIN_LEAD_CAP_BYTES / MB} MB")
                return
            }
            Log.i(TAG, "start: leadCap=${leadCapBytes / MB} MB workers=$workers startBuffer=${startBufferSeconds}s")
            prefetcher = Prefetcher(cache, upstreamFactory, uri, key, leadCapBytes, workers, startBufferSeconds).also { it.start() }
        }
    }

    /**
     * Stops the read-ahead if [sessionOwner] started it. A player closing after the next one has
     * already started must not stop the new one's read-ahead.
     */
    fun stop(sessionOwner: Any) {
        synchronized(lock) {
            if (owner === sessionOwner) stopLocked()
        }
    }

    private fun stopLocked() {
        prefetcher?.shutdown()
        prefetcher = null
        owner = null
        trackedKey = null
        hint = null
    }

    /** How much the player should keep in memory, or -1 when storage is not holding the rest. */
    fun ramLimitUs(): Long = prefetcher?.ramLimitUs() ?: -1L

    /** Bytes stored past the player's read point, or -1 when the read-ahead is not running. */
    fun storedAheadBytes(): Long = prefetcher?.storedAheadBytes() ?: -1L

    /** Seconds kept in memory for a Memory Before Storage setting of [settingSeconds]. */
    internal fun ramLimitMs(settingSeconds: Int): Long =
        settingSeconds.coerceAtLeast(MIN_START_BUFFER_SECONDS) * 1000L

    // A little under the limit, which the buffer hovers around rather than sits at.
    internal fun startAboveMs(ramLimitMs: Long): Long = ramLimitMs * 8L / 10L

    /**
     * Below the comfort level the player needs the link more than the disk does, so only a paused
     * player, or one whose memory is full or nearly so, shares it with the read-ahead.
     */
    internal fun mayDownload(
        wasDownloading: Boolean,
        userPaused: Boolean,
        ramFull: Boolean,
        bufferedAheadMs: Long,
        ramLimitMs: Long
    ): Boolean {
        val startMs = startAboveMs(ramLimitMs)
        val neededMs = if (wasDownloading) startMs / 2 else startMs
        return userPaused || ramFull || bufferedAheadMs >= neededMs
    }

    /**
     * Whether storage can be counted on for what memory leaves out. [canRun] is whether the length
     * and duration it needs are known; they arrive shortly after the start.
     */
    internal fun storageCarries(canRun: Boolean, sinceStartMs: Long, failuresInARow: Int): Boolean =
        failuresInARow < MAX_FAILURES_BEFORE_RAM && (canRun || sinceStartMs < CAN_RUN_GRACE_MS)

    /**
     * The byte the player has read up to in [key], or -1 when unknown. The evictor keeps what is
     * behind the playhead relative to this, since the playhead estimate from the duration fraction
     * can run ahead of the real read point on variable-bitrate files.
     */
    fun frontierFor(key: String): Long = if (key == trackedKey) frontierBytes else -1L

    internal fun reportOpen(key: String, position: Long, openedLength: Long, requestedLengthUnset: Boolean) {
        if (key != trackedKey) return
        if (requestedLengthUnset && openedLength != C.LENGTH_UNSET.toLong() && openedLength > 0L) {
            reportedContentLength = position + openedLength
        }
    }

    internal fun reportRead(key: String, endPosition: Long, bytesSinceOpen: Long) {
        // Short reads at the head or tail (container index lookups) are not where playback is.
        if (bytesSinceOpen < STREAMING_READ_BYTES) return
        if (key != trackedKey) return
        frontierBytes = endPosition
    }

    // ── Prefetch thread ──────────────────────────────────────────────────────────────────────

    /**
     * Downloads ahead of the player over [workers] connections at once. A single connection tops
     * out at what one TCP window over the round trip carries, and many hosts also cap each
     * connection, so one sequential writer left most of a fast line idle. Each worker claims its own
     * hole (a [CHUNK_BYTES] range nobody else is fetching) so no two workers fetch the same bytes,
     * and each writes through its own cache source, since a cache source is not thread safe.
     */
    private class Prefetcher(
        private val cache: Cache,
        private val upstreamFactory: DataSource.Factory,
        private val uri: Uri,
        private val key: String,
        private val leadCapBytes: Long,
        workers: Int,
        startBufferSeconds: Int
    ) {

        @Volatile private var running = true

        private val workerCount = workers.coerceIn(MIN_WORKERS, MAX_WORKERS)
        private val memoryLimitMs: Long = VodReadAhead.ramLimitMs(startBufferSeconds)
        private val startedAtMs = SystemClock.elapsedRealtime()
        @Volatile private var canRun = false
        // Across all workers; any of them storing something ends the streak.
        private val failuresInARow = AtomicInteger(0)
        private val threads: List<Worker> = List(workerCount) { Worker(it) }

        // Ranges being fetched right now: start -> end (exclusive). Guarded by itself.
        private val claims = HashMap<Long, Long>()

        @Volatile private var contentLength = -1L
        private var lengthWaitStartedMs = -1L
        private val lengthLock = Any()

        @Volatile private var allowed = false
        private val allowLock = Any()

        // Link estimate, bits per second: the sum of what each busy worker is pulling.
        @Volatile private var linkBps = -1.0
        private val workerBps = DoubleArray(workerCount) { -1.0 }
        private val workerSampleAtMs = LongArray(workerCount) { -1L }
        private val rateLock = Any()
        private var lastSampleAtMs = -1L
        private var lastSampleFrontier = -1L

        fun start() {
            threads.forEach { it.start() }
        }

        fun shutdown() {
            running = false
            threads.forEach { it.cancel() }
        }

        fun ramLimitUs(): Long {
            val sinceStartMs = SystemClock.elapsedRealtime() - startedAtMs
            return if (storageCarries(canRun, sinceStartMs, failuresInARow.get())) memoryLimitMs * 1000L else -1L
        }

        fun storedAheadBytes(): Long {
            val frontier = frontierBytes
            if (frontier < 0L) return 0L
            return runCatching { cache.getCachedBytes(key, frontier, leadCapBytes) }
                .getOrDefault(0L).coerceAtLeast(0L)
        }

        private fun newCacheDataSource(): CacheDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory().setCache(cache).setFragmentSize(FRAGMENT_BYTES)
            )
            // The player only reads, so nothing holds a lock for long; waiting is better than
            // falling through to an uncached download of the same bytes.
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .createDataSource()

        private inner class Worker(private val index: Int) : Thread("VodReadAhead-$index") {

            @Volatile private var currentWriter: CacheWriter? = null
            private val cacheDataSource = newCacheDataSource()
            private val copyBuffer = ByteArray(COPY_BUFFER_BYTES)
            private var consecutiveFailures = 0

            init {
                isDaemon = true
                priority = Thread.NORM_PRIORITY - 1
            }

            fun cancel() {
                currentWriter?.cancel()
                interrupt()
            }

            override fun run() {
                // Stagger the extra workers a little so they do not all open at the same instant.
                if (index > 0 && !sleepQuietly(index * WORKER_STAGGER_MS)) return
                while (running) {
                    try {
                        step()
                    } catch (e: InterruptedException) {
                        if (!running) break
                    } catch (e: InterruptedIOException) {
                        if (!running) break
                    } catch (e: IOException) {
                        consecutiveFailures++
                        failuresInARow.incrementAndGet()
                        val backoffMs = (FAILURE_BACKOFF_MS shl (consecutiveFailures - 1).coerceAtMost(4))
                            .coerceAtMost(MAX_FAILURE_BACKOFF_MS)
                        Log.w(TAG, "worker $index chunk failed ($consecutiveFailures): ${e.message}; retry in ${backoffMs}ms")
                        if (!sleepQuietly(backoffMs)) break
                    } catch (t: Throwable) {
                        Log.w(TAG, "worker $index unexpected: ${t.message}")
                        if (!sleepQuietly(MAX_FAILURE_BACKOFF_MS)) break
                    }
                }
                if (index == 0) Log.i(TAG, "stopped")
            }

            private fun step() {
                val state = playbackStateProvider?.invoke()
                val frontier = frontierBytes
                // Bookkeeping that needs doing once, not once per connection.
                if (index == 0) sampleStallRate(state, frontier, anyWriting())

                val length = resolveContentLength(probe = index == 0)
                if (index == 0) canRun = length > 0L && state != null && state.durationMs > 0L
                if (state == null || length <= 0L || frontier < 0L || state.durationMs <= 0L) {
                    sleep(POLL_MS)
                    return
                }
                if (index == 0) updateHint(state, length, frontier)

                if (!updateAllowed(state)) {
                    sleep(POLL_MS)
                    return
                }

                val from = frontier + GAP_AHEAD_OF_PLAYER_BYTES
                val until = minOf(length, frontier + leadCapBytes)
                val claim = claimHole(from, until)
                if (claim == null) {
                    sleep(IDLE_MS)
                    return
                }
                try {
                    fetch(claim.first, claim.second - claim.first, length)
                } finally {
                    synchronized(claims) { claims.remove(claim.first) }
                }
                consecutiveFailures = 0
            }

            private fun fetch(position: Long, length: Long, contentLength: Long) {
                val spec = DataSpec.Builder()
                    .setUri(uri)
                    .setKey(key)
                    .setPosition(position)
                    .setLength(length)
                    .build()
                val startedMs = SystemClock.elapsedRealtime()
                var newBytes = 0L
                lateinit var writer: CacheWriter
                writer = CacheWriter(cacheDataSource, spec, copyBuffer) { _, bytesCached, newBytesCached ->
                    newBytes += newBytesCached
                    if (shouldAbandon(position, length, bytesCached)) writer.cancel()
                }
                currentWriter = writer
                try {
                    writer.cache()
                } catch (e: InterruptedIOException) {
                    if (!running) throw e
                    // Abandoned on purpose: the player caught up, seeked away, or needs the link.
                } finally {
                    currentWriter = null
                    if (newBytes > 0L) failuresInARow.set(0)
                    recordChunkRate(index, newBytes, SystemClock.elapsedRealtime() - startedMs)
                }
                if (position + length >= contentLength) {
                    Log.i(TAG, "reached the end of the file")
                }
            }

            fun isWriting(): Boolean = currentWriter != null

            private fun sleepQuietly(ms: Long): Boolean = try {
                sleep(ms)
                true
            } catch (_: InterruptedException) {
                running
            }
        }

        private fun anyWriting(): Boolean = threads.any { it.isWriting() }

        private fun updateAllowed(state: PlaybackState): Boolean = synchronized(allowLock) {
            allowed = mayDownload(allowed, state.userPaused, ramFull, state.bufferedAheadMs, memoryLimitMs)
            allowed
        }

        /**
         * Claims the first range in [from, until) that is neither cached nor being fetched by
         * another worker, at most [CHUNK_BYTES] long. Null when there is nothing left to fetch.
         */
        private fun claimHole(from: Long, until: Long): Pair<Long, Long>? = synchronized(claims) {
            var position = from
            while (position < until) {
                val claimedEnd = claims.entries.firstOrNull { position >= it.key && position < it.value }?.value
                if (claimedEnd != null) {
                    position = claimedEnd
                    continue
                }
                val cached = cache.getCachedLength(key, position, until - position)
                if (cached > 0L) {
                    position += cached
                    continue
                }
                val holeLength = if (cached < 0L) -cached else until - position
                // Stop short of the next range another worker holds.
                val nextClaimStart = claims.keys.filter { it > position }.minOrNull() ?: Long.MAX_VALUE
                val end = minOf(position + holeLength, position + CHUNK_BYTES, nextClaimStart, until)
                if (end <= position) return@synchronized null
                claims[position] = end
                return@synchronized position to end
            }
            null
        }

        private fun shouldAbandon(position: Long, length: Long, bytesCached: Long): Boolean {
            if (!running) return true
            val frontier = frontierBytes
            if (frontier >= 0L) {
                // The player is reading from the network at or near what this chunk is writing,
                // so carrying on would download the same bytes twice.
                if (frontier + MIN_GAP_BYTES > position + bytesCached) return true
                // A seek backwards put this chunk beyond the lead the cache can hold.
                if (position > frontier + leadCapBytes) return true
                // A seek forwards past this chunk.
                if (frontier > position + length) return true
            }
            val state = playbackStateProvider?.invoke() ?: return false
            return !mayDownload(true, state.userPaused, ramFull, state.bufferedAheadMs, memoryLimitMs)
        }

        private fun resolveContentLength(probe: Boolean): Long {
            val known = contentLength
            if (known > 0L) return known
            synchronized(lengthLock) {
                if (contentLength > 0L) return contentLength
                val stored = runCatching { ContentMetadata.getContentLength(cache.getContentMetadata(key)) }
                    .getOrDefault(C.LENGTH_UNSET.toLong())
                if (stored > 0L) {
                    contentLength = stored
                    return stored
                }
                val reported = reportedContentLength
                if (reported > 0L) {
                    storeContentLength(reported)
                    return reported
                }
                if (!probe) return -1L
                // The player learns the length on its first open; ask the server only if it has not
                // after a while, since this probe competes with the player's startup.
                val now = SystemClock.elapsedRealtime()
                if (lengthWaitStartedMs < 0L) lengthWaitStartedMs = now
                if (now - lengthWaitStartedMs < LENGTH_PROBE_DELAY_MS) return -1L
                lengthWaitStartedMs = now
            }
            val probeSource = upstreamFactory.createDataSource()
            try {
                val opened = probeSource.open(DataSpec.Builder().setUri(uri).setPosition(0L).build())
                if (opened > 0L) synchronized(lengthLock) { storeContentLength(opened) }
            } finally {
                runCatching { probeSource.close() }
            }
            return contentLength
        }

        private fun storeContentLength(length: Long) {
            contentLength = length
            // The player's read-only cache source then knows how far each read may go.
            runCatching {
                val mutations = ContentMetadataMutations()
                ContentMetadataMutations.setContentLength(mutations, length)
                cache.applyContentMetadataMutations(key, mutations)
            }
        }

        // While the player is stalled the read-ahead stands aside, so how fast the read point
        // moves is how fast the link delivers.
        private fun sampleStallRate(state: PlaybackState?, frontier: Long, writing: Boolean) {
            val now = SystemClock.elapsedRealtime()
            if (state == null || !state.isBuffering || frontier < 0L || writing) {
                lastSampleAtMs = -1L
                return
            }
            if (lastSampleAtMs < 0L || frontier < lastSampleFrontier) {
                lastSampleAtMs = now
                lastSampleFrontier = frontier
                return
            }
            val elapsedMs = now - lastSampleAtMs
            if (elapsedMs < RATE_SAMPLE_MS) return
            val bytes = frontier - lastSampleFrontier
            lastSampleAtMs = now
            lastSampleFrontier = frontier
            if (bytes > 0L) {
                val bps = bytes * 8_000.0 / elapsedMs
                linkBps = if (linkBps < 0.0) bps else linkBps * (1.0 - RATE_EWMA_ALPHA) + bps * RATE_EWMA_ALPHA
            }
        }

        private fun recordChunkRate(worker: Int, bytes: Long, elapsedMs: Long) {
            if (bytes < MIN_RATE_SAMPLE_BYTES || elapsedMs <= 0L) return
            val bps = bytes * 8_000.0 / elapsedMs
            synchronized(rateLock) {
                val previous = workerBps[worker]
                workerBps[worker] = if (previous < 0.0) bps else previous * (1.0 - RATE_EWMA_ALPHA) + bps * RATE_EWMA_ALPHA
                val now = SystemClock.elapsedRealtime()
                workerSampleAtMs[worker] = now
                // The connections share the link, so the link is what the recently busy ones add up to.
                var sum = 0.0
                for (i in 0 until workerCount) {
                    if (workerBps[i] > 0.0 && now - workerSampleAtMs[i] <= WORKER_RATE_FRESH_MS) sum += workerBps[i]
                }
                if (sum > 0.0) linkBps = sum
            }
        }

        private fun updateHint(state: PlaybackState, length: Long, frontier: Long) {
            val link = linkBps
            if (link <= 0.0) {
                hint = null
                return
            }
            val fileBps = length * 8_000.0 / state.durationMs
            if (link >= fileBps * KEEPS_UP_RATIO) {
                hint = null
                return
            }
            val linkBytesPerSec = link / 8.0
            val drainBytesPerSec = (fileBps - link) / 8.0
            val remainingSec = (state.durationMs - state.positionMs).coerceAtLeast(0L) / 1000.0
            // The lead it takes to finish without stopping: what playback outruns the link by.
            val neededLead = drainBytesPerSec * remainingSec
            val haveLead = runCatching { cache.getCachedBytes(key, frontier, leadCapBytes) }
                .getOrDefault(0L).coerceAtLeast(0L)
            val coversRest = neededLead <= leadCapBytes
            val targetLead = if (coversRest) neededLead else leadCapBytes.toDouble()
            val missing = (targetLead - haveLead).coerceAtLeast(0.0)
            hint = SlowLinkHint(
                linkMbps = (link / 1_000_000.0).toInt(),
                fileMbps = ceil(fileBps / 1_000_000.0).toInt(),
                pauseMinutes = ceil(missing / linkBytesPerSec / 60.0).toInt().coerceAtLeast(1),
                smoothMinutes = if (coversRest) -1 else (targetLead / drainBytesPerSec / 60.0).toInt()
            )
        }
    }

    private const val MB = 1024L * 1024L
    const val MIN_LEAD_CAP_BYTES = 256L * MB
    private const val CHUNK_BYTES = 16L * MB
    // Small fragments so the player sees written data soon; each commit is one file.
    private const val FRAGMENT_BYTES = 4L * MB
    private const val COPY_BUFFER_BYTES = 128 * 1024
    // Room left for the player's own network read, which runs ahead of its read point.
    private const val GAP_AHEAD_OF_PLAYER_BYTES = 32L * MB
    private const val MIN_GAP_BYTES = 8L * MB
    private const val STREAMING_READ_BYTES = 1L * MB
    // Settings defaults: one connection, and 10 s in memory with everything after it in storage.
    const val DEFAULT_WORKERS = 1
    const val MIN_WORKERS = 1
    const val MAX_WORKERS = 8
    const val DEFAULT_START_BUFFER_SECONDS = 10
    // Less than this leaves too little to ride out a slow storage read or a new connection.
    const val MIN_START_BUFFER_SECONDS = 10
    private const val MAX_FAILURES_BEFORE_RAM = 3
    // Longer than the wait before the length is probed for.
    private const val CAN_RUN_GRACE_MS = 15_000L
    private const val WORKER_STAGGER_MS = 150L
    private const val WORKER_RATE_FRESH_MS = 15_000L
    private const val POLL_MS = 500L
    private const val IDLE_MS = 1_000L
    private const val FAILURE_BACKOFF_MS = 2_000L
    private const val MAX_FAILURE_BACKOFF_MS = 30_000L
    private const val LENGTH_PROBE_DELAY_MS = 10_000L
    private const val RATE_SAMPLE_MS = 2_000L
    private const val MIN_RATE_SAMPLE_BYTES = 2L * MB
    private const val RATE_EWMA_ALPHA = 0.3
    // Within 5 percent counts as keeping up: the estimate is not that precise.
    private const val KEEPS_UP_RATIO = 0.95
}

/**
 * Reports how far the player has read in the stream, for [VodReadAhead]. Wraps the player's cache
 * source; costs a field update per read.
 */
@UnstableApi
internal class ReadFrontierDataSource(private val delegate: DataSource) : DataSource {

    private var key: String? = null
    private var position = 0L
    private var bytesSinceOpen = 0L

    override fun addTransferListener(transferListener: TransferListener) =
        delegate.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val opened = delegate.open(dataSpec)
        val resolvedKey = dataSpec.key ?: dataSpec.uri.toString()
        key = resolvedKey
        position = dataSpec.position
        bytesSinceOpen = 0L
        VodReadAhead.reportOpen(
            resolvedKey,
            dataSpec.position,
            opened,
            requestedLengthUnset = dataSpec.length == C.LENGTH_UNSET.toLong()
        )
        return opened
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = delegate.read(buffer, offset, length)
        if (read > 0) {
            position += read
            bytesSinceOpen += read
            key?.let { VodReadAhead.reportRead(it, position, bytesSinceOpen) }
        }
        return read
    }

    override fun getUri(): Uri? = delegate.uri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.responseHeaders

    override fun close() {
        key = null
        delegate.close()
    }
}
