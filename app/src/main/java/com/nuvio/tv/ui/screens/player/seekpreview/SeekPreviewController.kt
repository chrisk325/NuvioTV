package com.nuvio.tv.ui.screens.player.seekpreview

import android.net.Uri
import android.util.Log
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.time.TimeSource
import kotlin.time.TimeSource.Monotonic.ValueTimeMark

private const val FrameMaxWidthPx = 320

private const val MaxCachedFrames = 100

private const val MinBucketMs = 1_000L
private const val MaxBucketMs = 5_000L
private const val BucketsPerTitle = 1_000L

private const val MaxInitialFailures = 3

/** The frame source holds a second video decoder, so it is let go soon after a seek. */
private const val IdleReleaseMs = 5_000L

private const val WarmUpDelayMs = 1_200L

private const val ThumbnailAskMs = 80L
/** Counted over the time spent seeking only, and long enough for a slow first request to be tried again. */
private const val ThumbnailFallbackMs = 25_000L
private const val ThumbnailRetryMs = 1_000L

/** Longer than the thumbnailer waits before it opens a file again after a failed request. */
private const val PrepareRetryMs = 5_000L
private const val PrepareAttempts = 6

private const val LogTag = "Player/SeekPreview"

internal class SeekPreviewFrame(val positionMs: Long, val bitmap: ImageBitmap)

/** Fetches thumbnails only while the viewer seeks, as more competes with playback; [prepareFeed] reads just the index ahead. */
@Stable
internal class SeekPreviewController(
    private val url: String,
    private val headers: Map<String, String>,
) {
    @OptIn(ExperimentalCoroutinesApi::class)
    private val decodeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val requests = MutableStateFlow<Long?>(null)

    private val cache = LinkedHashMap<Long, ImageBitmap>()
    private var worker: Job? = null
    private var releaseJob: Job? = null
    private var scrubbing = false
    private var consecutiveFailures = 0
    private var hasSucceeded = false

    @Volatile
    private var source: SeekPreviewFrameSource? = null
    private var sourceOpened = false

    private var connectionGeneration = 0

    private var feed: SeekPreviewFeed? = null
    private var feedOpened = false
    private var feedFailed = false
    private var feedWanted: Long? = null
    private var feedAskedAt: ValueTimeMark? = null
    private var feedAskJob: Job? = null
    private var feedDurationMs = 0L
    private var feedRetryJob: Job? = null
    private var feedWaitedMs = 0L
    private val feedCache = LinkedHashMap<Long, ImageBitmap>()
    private var disposed = false

    var frame by mutableStateOf<SeekPreviewFrame?>(null)
        private set

    var isUnavailable by mutableStateOf(false)
        private set

    fun request(positionMs: Long, durationMs: Long) {
        if (isUnavailable || durationMs <= 0L) return
        if (openFeed() != null) {
            scrubbing = true
            feedDurationMs = durationMs
            wantFeed(positionMs.coerceIn(0L, durationMs))
            return
        }
        scrubbing = true
        releaseJob?.cancel()
        val bucket = bucketFor(positionMs.coerceIn(0L, durationMs), durationMs)
        val cached = cache.remove(bucket)?.also { cache[bucket] = it }
        if (cached != null) {
            frame = SeekPreviewFrame(bucket, cached)
        } else {
            nearestCached(bucket)?.let { frame = it }
        }
        requests.value = bucket
        if (worker == null) worker = scope.launch { decodeRequests() }
    }

    /**
     * Reads the file's index during playback, a few short requests and no decoding, so that the first
     * seek waits only for its picture. Call while playback isn't buffering, and cancel when it is.
     */
    suspend fun prepareFeed() {
        delay(WarmUpDelayMs)
        repeat(PrepareAttempts) {
            if (disposed || scrubbing || isUnavailable) return
            val opened = openFeed() ?: return
            opened.prepare()
            delay(PrepareRetryMs)
        }
    }

    fun endScrub() {
        scrubbing = false
        if (feed != null) {
            feedWanted = null
            feedAskJob?.cancel()
            feedAskJob = null
            // The feed stays open: it drops its decoders by itself, and opening a large file again is slow.
            feedRetryJob?.cancel()
            return
        }
        requests.value = null
        scheduleRelease()
    }

    private fun openFeed(): SeekPreviewFeed? {
        if (feedFailed) return null
        if (!feedOpened) {
            feedOpened = true
            feed = openSeekPreviewFeed(url, headers, ::onFeedThumbnail)
            if (feed == null) feedFailed = true
            Log.i(
                LogTag,
                "native thumbnails=${feed != null} headers=${headers.size} url=${redactUrl(url)}",
            )
        }
        return feed
    }

    private fun wantFeed(positionMs: Long) {
        feedWanted = positionMs
        nearestFeed(positionMs)?.let { near ->
            if (isCloser(near.positionMs, positionMs)) frame = near
        }
        if (feedAskJob?.isActive == true) return
        val waitMs = feedAskedAt?.let { ThumbnailAskMs - it.elapsedNow().inWholeMilliseconds } ?: 0L
        if (waitMs <= 0L) {
            askFeed()
        } else {
            feedAskJob = scope.launch {
                delay(waitMs)
                askFeed()
            }
        }
    }

    private fun askFeed() {
        feedAskJob = null
        feedAskedAt = TimeSource.Monotonic.markNow()
        val wanted = feedWanted ?: return
        feed?.want(wanted, frame?.positionMs)
        if (feedRetryJob?.isActive != true) feedRetryJob = scope.launch { retryFeed() }
    }

    /**
     * Asks again while the head is held still, since the thumbnailer drops requests after a failed read,
     * and gives up on it once the viewer has waited too long for a first thumbnail.
     */
    private suspend fun retryFeed() {
        while (true) {
            delay(ThumbnailRetryMs)
            val wanted = feedWanted ?: return
            feed?.want(wanted, frame?.positionMs) ?: return
            if (hasSucceeded) continue
            feedWaitedMs += ThumbnailRetryMs
            if (feedWaitedMs >= ThumbnailFallbackMs) {
                onFeedThumbnail(-1L, null, "no thumbnail after ${feedWaitedMs}ms of seeking")
                return
            }
        }
    }

    private fun onFeedThumbnail(positionMs: Long, bitmap: ImageBitmap?, error: String?) {
        if (disposed || feed == null) return
        if (bitmap == null) {
            Log.i(LogTag, "no native thumbnails: $error")
            feedFailed = true
            feed?.close()
            feed = null
            feedAskJob?.cancel()
            feedAskJob = null
            feedRetryJob?.cancel()
            feedCache.clear()
            val wanted = feedWanted
            feedWanted = null
            if (scrubbing && wanted != null) {
                request(wanted, feedDurationMs)
            }
            return
        }
        hasSucceeded = true
        feedCache.remove(positionMs)
        feedCache[positionMs] = bitmap
        while (feedCache.size > MaxCachedFrames) {
            feedCache.remove(feedCache.keys.first())
        }
        val wanted = feedWanted
        if (wanted != null) {
            if (isCloser(positionMs, wanted)) frame = SeekPreviewFrame(positionMs, bitmap)
        }
    }

    private fun isCloser(positionMs: Long, wantedMs: Long): Boolean {
        val shown = frame ?: return true
        return abs(positionMs - wantedMs) <= abs(shown.positionMs - wantedMs)
    }

    private fun nearestFeed(positionMs: Long): SeekPreviewFrame? {
        var bestKey: Long? = null
        var bestDistance = Long.MAX_VALUE
        for (key in feedCache.keys) {
            val distance = abs(key - positionMs)
            if (distance < bestDistance) {
                bestDistance = distance
                bestKey = key
            }
        }
        val key = bestKey ?: return null
        val bitmap = feedCache[key] ?: return null
        return SeekPreviewFrame(key, bitmap)
    }

    private fun scheduleRelease() {
        releaseJob?.cancel()
        releaseJob = scope.launch {
            delay(IdleReleaseMs)
            if (scrubbing) return@launch
            requests.value = null
            releaseConnection()
        }
    }

    private fun releaseConnection() {
        connectionGeneration++
        source?.cancel()
        CoroutineScope(decodeDispatcher).launch {
            val activeSource = source ?: return@launch
            source = null
            sourceOpened = false
            runCatching { activeSource.close() }
            Log.d(LogTag, "connection released")
        }
    }

    fun dispose() {
        disposed = true
        feed?.close()
        feed = null
        scope.cancel()
        source?.cancel()
        CoroutineScope(decodeDispatcher).launch {
            runCatching { source?.close() }
            source = null
        }
    }

    private suspend fun decodeRequests() {
        requests.filterNotNull().collect { bucket ->
            if (cache.containsKey(bucket) && source != null) return@collect
            val started = TimeSource.Monotonic.markNow()
            val generation = connectionGeneration
            val bitmap = try {
                withContext(decodeDispatcher) { decodeFrame(bucket) }
            } catch (cancellation: CancellationException) {
                throw cancellation
            } catch (error: Throwable) {
                if (generation != connectionGeneration) return@collect
                onFailure(bucket, started.elapsedNow().inWholeMilliseconds, error)
                return@collect
            }
            val elapsedMs = started.elapsedNow().inWholeMilliseconds
            if (bitmap == null) {
                onFailure(bucket, elapsedMs, null)
                return@collect
            }
            Log.d(LogTag, "frame at ${bucket}ms ${bitmap.width}x${bitmap.height} in ${elapsedMs}ms")
            hasSucceeded = true
            consecutiveFailures = 0
            cache[bucket] = bitmap
            while (cache.size > MaxCachedFrames) {
                cache.remove(cache.keys.first())
            }
            val latest = requests.value
            val shown = frame
            if (latest == bucket || shown == null || shown.positionMs != latest) {
                frame = if (latest == bucket) {
                    SeekPreviewFrame(bucket, bitmap)
                } else {
                    latest?.let(::nearestCached) ?: SeekPreviewFrame(bucket, bitmap)
                }
            }
        }
    }

    private fun decodeFrame(positionMs: Long): ImageBitmap? {
        if (!sourceOpened) {
            sourceOpened = true
            source = openSeekPreviewFrameSource(url, headers)
            Log.i(
                LogTag,
                "source=${source?.let { it::class.simpleName } ?: "none"} headers=${headers.size} " +
                    "url=${redactUrl(url)}",
            )
        }
        val activeSource = source ?: throw UnsupportedSeekPreviewSource
        return activeSource.frameAt(positionMs, FrameMaxWidthPx)
    }

    private fun onFailure(positionMs: Long, elapsedMs: Long, error: Throwable?) {
        consecutiveFailures++
        val reason = error?.let { "${it::class.simpleName}: ${it.message}" } ?: "no frame"
        Log.w(LogTag, "frame at ${positionMs}ms failed after ${elapsedMs}ms: $reason")
        if (error === UnsupportedSeekPreviewSource) {
            isUnavailable = true
        } else if (!hasSucceeded && consecutiveFailures >= MaxInitialFailures) {
            Log.w(LogTag, "disabled for this stream after $consecutiveFailures failures")
            isUnavailable = true
        }
        if (isUnavailable) {
            frame = null
            worker?.cancel()
            releaseConnection()
        }
    }

    private fun nearestCached(bucket: Long): SeekPreviewFrame? {
        var bestKey: Long? = null
        var bestDistance = Long.MAX_VALUE
        for (key in cache.keys) {
            val distance = abs(key - bucket)
            if (distance < bestDistance) {
                bestDistance = distance
                bestKey = key
            }
        }
        val key = bestKey ?: return null
        val bitmap = cache[key] ?: return null
        return SeekPreviewFrame(key, bitmap)
    }

    private object UnsupportedSeekPreviewSource : RuntimeException("no frame source for this stream")
}

private fun redactUrl(url: String): String =
    Uri.parse(url).let { uri -> "${uri.scheme}://${uri.host}" }

internal fun bucketFor(positionMs: Long, durationMs: Long): Long {
    val bucketMs = (durationMs / BucketsPerTitle).coerceIn(MinBucketMs, MaxBucketMs)
    return ((positionMs + bucketMs / 2) / bucketMs * bucketMs).coerceAtMost(durationMs)
}

@Composable
internal fun rememberSeekPreviewController(
    url: String?,
    headers: Map<String, String>,
): SeekPreviewController? {
    val controller = remember(url, headers) {
        url?.let { SeekPreviewController(it, headers) }
    }
    DisposableEffect(controller) {
        onDispose { controller?.dispose() }
    }
    return controller
}
