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
        leadCapBytes: Long
    ) {
        synchronized(lock) {
            stopLocked()
            owner = sessionOwner
            trackedKey = key
            frontierBytes = -1L
            reportedContentLength = -1L
            hint = null
            if (leadCapBytes < MIN_LEAD_CAP_BYTES) {
                Log.i(TAG, "off: cache leaves ${leadCapBytes / MB} MB of lead, below ${MIN_LEAD_CAP_BYTES / MB} MB")
                return
            }
            Log.i(TAG, "start: leadCap=${leadCapBytes / MB} MB")
            prefetcher = Prefetcher(cache, upstreamFactory, uri, key, leadCapBytes).also { it.start() }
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

    private class Prefetcher(
        private val cache: Cache,
        private val upstreamFactory: DataSource.Factory,
        private val uri: Uri,
        private val key: String,
        private val leadCapBytes: Long
    ) : Thread("VodReadAhead") {

        @Volatile private var running = true
        @Volatile private var currentWriter: CacheWriter? = null

        private val cacheDataSource: CacheDataSource = CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(upstreamFactory)
            .setCacheWriteDataSinkFactory(
                CacheDataSink.Factory().setCache(cache).setFragmentSize(FRAGMENT_BYTES)
            )
            // The player only reads, so nothing holds a lock for long; waiting is better than
            // falling through to an uncached download of the same bytes.
            .setFlags(CacheDataSource.FLAG_BLOCK_ON_CACHE)
            .createDataSource()

        private val copyBuffer = ByteArray(COPY_BUFFER_BYTES)

        private var contentLength = -1L
        private var lengthWaitStartedMs = -1L
        private var allowed = false
        private var consecutiveFailures = 0

        // Link estimate, bits per second.
        private var linkBps = -1.0
        private var lastSampleAtMs = -1L
        private var lastSampleFrontier = -1L

        init {
            isDaemon = true
            priority = Thread.NORM_PRIORITY - 1
        }

        fun shutdown() {
            running = false
            currentWriter?.cancel()
            interrupt()
        }

        override fun run() {
            while (running) {
                try {
                    step()
                } catch (e: InterruptedException) {
                    if (!running) break
                } catch (e: InterruptedIOException) {
                    if (!running) break
                } catch (e: IOException) {
                    consecutiveFailures++
                    val backoffMs = (FAILURE_BACKOFF_MS shl (consecutiveFailures - 1).coerceAtMost(4))
                        .coerceAtMost(MAX_FAILURE_BACKOFF_MS)
                    Log.w(TAG, "chunk failed ($consecutiveFailures): ${e.message}; retry in ${backoffMs}ms")
                    if (!sleepQuietly(backoffMs)) break
                } catch (t: Throwable) {
                    Log.w(TAG, "unexpected: ${t.message}")
                    if (!sleepQuietly(MAX_FAILURE_BACKOFF_MS)) break
                }
            }
            Log.i(TAG, "stopped")
        }

        private fun step() {
            val state = playbackStateProvider?.invoke()
            val frontier = frontierBytes
            sampleStallRate(state, frontier)

            val length = resolveContentLength()
            if (state == null || length <= 0L || frontier < 0L || state.durationMs <= 0L) {
                sleep(POLL_MS)
                return
            }
            updateHint(state, length, frontier)

            // Below the RAM comfort level the player needs the link more than the disk does, so
            // only a paused player or one with a healthy RAM buffer shares it with the read-ahead.
            allowed = when {
                state.userPaused -> true
                allowed -> state.bufferedAheadMs >= STOP_BELOW_RAM_MS
                else -> state.bufferedAheadMs >= START_ABOVE_RAM_MS
            }
            if (!allowed) {
                sleep(POLL_MS)
                return
            }

            val from = frontier + GAP_AHEAD_OF_PLAYER_BYTES
            val until = minOf(length, frontier + leadCapBytes)
            val hole = findHole(from, until)
            if (hole == null) {
                sleep(IDLE_MS)
                return
            }
            fetch(hole.first, minOf(CHUNK_BYTES, hole.second), length)
            consecutiveFailures = 0
        }

        private fun findHole(from: Long, until: Long): Pair<Long, Long>? {
            var position = from
            while (position < until) {
                val cached = cache.getCachedLength(key, position, until - position)
                when {
                    cached > 0L -> position += cached
                    cached < 0L -> return position to -cached
                    else -> return position to (until - position)
                }
            }
            return null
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
                recordChunkRate(newBytes, SystemClock.elapsedRealtime() - startedMs)
            }
            if (position + length >= contentLength) {
                Log.i(TAG, "reached the end of the file")
            }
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
            return !state.userPaused && state.bufferedAheadMs < STOP_BELOW_RAM_MS
        }

        private fun resolveContentLength(): Long {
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
            // The player learns the length on its first open; ask the server only if it has not
            // after a while, since this probe competes with the player's startup.
            val now = SystemClock.elapsedRealtime()
            if (lengthWaitStartedMs < 0L) lengthWaitStartedMs = now
            if (now - lengthWaitStartedMs < LENGTH_PROBE_DELAY_MS) return -1L
            lengthWaitStartedMs = now
            val probe = upstreamFactory.createDataSource()
            try {
                val opened = probe.open(DataSpec.Builder().setUri(uri).setPosition(0L).build())
                if (opened > 0L) storeContentLength(opened)
            } finally {
                runCatching { probe.close() }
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
        private fun sampleStallRate(state: PlaybackState?, frontier: Long) {
            val now = SystemClock.elapsedRealtime()
            if (state == null || !state.isBuffering || frontier < 0L || currentWriter != null) {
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
            if (bytes > 0L) addRateSample(bytes * 8_000.0 / elapsedMs)
        }

        private fun recordChunkRate(bytes: Long, elapsedMs: Long) {
            if (bytes < MIN_RATE_SAMPLE_BYTES || elapsedMs <= 0L) return
            addRateSample(bytes * 8_000.0 / elapsedMs)
        }

        private fun addRateSample(bps: Double) {
            linkBps = if (linkBps < 0.0) bps else linkBps * (1.0 - RATE_EWMA_ALPHA) + bps * RATE_EWMA_ALPHA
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

        private fun sleepQuietly(ms: Long): Boolean = try {
            sleep(ms)
            true
        } catch (_: InterruptedException) {
            running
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
    private const val START_ABOVE_RAM_MS = 20_000L
    private const val STOP_BELOW_RAM_MS = 10_000L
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
