package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.net.TrafficStats
import android.os.Build
import android.os.Debug
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.system.OsConstants
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.Text
import com.nuvio.tv.core.network.StreamSpeedTester
import com.nuvio.tv.core.player.LoadDecisionProbe
import com.nuvio.tv.core.usenet.UsenetSidecar
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

internal enum class DebugStatSeverity {
    NORMAL,
    WARNING,
    DANGER
}

internal data class DebugStat(
    val label: String,
    val value: String,
    val severity: DebugStatSeverity = DebugStatSeverity.NORMAL
) {
    val warn: Boolean get() = severity != DebugStatSeverity.NORMAL

    constructor(label: String, value: String, warn: Boolean) : this(
        label = label,
        value = value,
        severity = if (warn) DebugStatSeverity.WARNING else DebugStatSeverity.NORMAL
    )
}

internal data class PlayerSnapshot(
    val aheadMs: Long,
    val videoBitrate: Int,
    val audioBitrate: Int,
    val durationMs: Long,
    val droppedFrames: Int,
    val fileSizeBytes: Long?,
    val nativeMemoryBytes: Long? = null,
    val isLoading: Boolean = false,
    val isPlaying: Boolean = false,
    val bufferedPositionMs: Long = -1L
)

@OptIn(UnstableApi::class)
@Composable
internal fun PlayerDebugStatsOverlay(
    viewModel: PlayerViewModel,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val sampler = remember { DebugStatsSampler(context) }
    var stats by remember { mutableStateOf(emptyList<DebugStat>()) }
    var probedFileSize by remember { mutableStateOf<Long?>(null) }

    LaunchedEffect(Unit) {
        // Hold off until playback is running so the first samples are not startup noise, but give up
        // waiting on the mpv engine, which never exposes an ExoPlayer.
        var waited = 0L
        while (viewModel.exoPlayer?.playbackState != Player.STATE_READY && waited < 30_000L) {
            delay(250L)
            waited += 250L
        }
        delay(2000L)

        // Only some addons send videoSize, so ask the server once when nothing upstream knew it.
        if (viewModel.getCurrentFileSizeBytes() == null) {
            val url = viewModel.getCurrentStreamUrl()
            if (url.isNotBlank()) {
                probedFileSize = StreamSpeedTester
                    .getStreamContentLength(url, viewModel.getCurrentHeaders())
                    .takeIf { it > 0L }
            }
        }

        while (true) {
            // Player fields must be read on this thread; everything else blocks, so it goes to IO.
            val player = viewModel.exoPlayer
            val snapshot = player?.let {
                PlayerSnapshot(
                    aheadMs = (it.bufferedPosition - it.currentPosition).coerceAtLeast(0L),
                    videoBitrate = runCatching { it.videoFormat?.bitrate }.getOrNull() ?: -1,
                    audioBitrate = runCatching { it.audioFormat?.bitrate }.getOrNull() ?: -1,
                    durationMs = runCatching { it.duration }.getOrNull() ?: -1L,
                    droppedFrames = runCatching { it.videoDecoderCounters?.droppedBufferCount }.getOrNull() ?: 0,
                    fileSizeBytes = viewModel.getCurrentFileSizeBytes() ?: probedFileSize,
                    nativeMemoryBytes = viewModel.getPlayerNativeMemoryBytes(),
                    isLoading = it.isLoading,
                    isPlaying = it.isPlaying,
                    bufferedPositionMs = it.bufferedPosition
                )
            }
            val streamUrl = viewModel.getCurrentStreamUrl()
            stats = withContext(Dispatchers.IO) { sampler.sample(snapshot, streamUrl) }
            delay(1000L)
        }
    }

    if (stats.isEmpty()) return

    Column(
        modifier = modifier
            .clip(RoundedCornerShape(8.dp))
            .background(Color(0x99000000))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(3.dp)
    ) {
        stats.forEach { stat ->
            Row {
                Text(
                    text = stat.label,
                    modifier = Modifier.width(64.dp),
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Medium,
                    color = Color(0xFF8A8A8A)
                )
                val (color, fontWeight) = when (stat.severity) {
                    DebugStatSeverity.DANGER -> Color(0xFFF44336) to FontWeight.Bold
                    DebugStatSeverity.WARNING -> Color(0xFFFFB300) to FontWeight.Bold
                    DebugStatSeverity.NORMAL -> Color(0xFFF0F0F0) to FontWeight.Normal
                }
                Text(
                    text = stat.value,
                    fontFamily = FontFamily.Monospace,
                    fontSize = 11.sp,
                    fontWeight = fontWeight,
                    color = color
                )
            }
        }
    }
}

@OptIn(UnstableApi::class)
private class DebugStatsSampler(context: Context) {

    private val appContext = context.applicationContext
    private val powerManager = appContext
        .getSystemService(Context.POWER_SERVICE) as? PowerManager
    private val cores = Runtime.getRuntime().availableProcessors().coerceAtLeast(1)
    private val clockTicks = runCatching { Os.sysconf(OsConstants._SC_CLK_TCK) }
        .getOrDefault(100L).coerceAtLeast(1L)

    private var lastCpuTicks = -1L
    private var lastMajorFaults = -1L
    private var lastProcAtMs = 0L
    private var lastRxBytes = -1L
    private var lastRxAtMs = 0L
    private var bufferTotal = 0.0
    private var bufferSamples = 0
    private var networkTotal = 0.0
    private var networkSamples = 0
    private var cpuTotal = 0.0
    private var cpuSamples = 0
    private var faultTotal = 0.0
    private var faultSamples = 0
    private var headroomMisses = 0
    private var usenetUrl: String? = null
    private var lastUsenetBytes = -1L
    private var lastUsenetAtMs = 0L

    fun sample(snapshot: PlayerSnapshot?, streamUrl: String? = null): List<DebugStat> = buildList {
        val proc = readProcTimes()
        val now = System.currentTimeMillis()
        val elapsedSeconds = if (lastProcAtMs > 0L) (now - lastProcAtMs) / 1000.0 else 0.0

        add(cpuStat(proc, elapsedSeconds))
        add(majorFaultStat(proc, elapsedSeconds))
        if (proc != null) {
            lastCpuTicks = proc.cpuTicks
            lastMajorFaults = proc.majorFaults
            lastProcAtMs = now
        }

        add(memoryStat(snapshot))
        add(bufferStat(snapshot))
        add(storageStat())
        add(loadingStat(snapshot))
        add(loaderStat())
        add(bitrateStat(snapshot))
        add(networkStat())
        add(parallelStat())
        addAll(usenetStats(streamUrl))
        add(droppedStat(snapshot))
        addAll(thermalStats())
    }.filterNot { it.value == UNAVAILABLE }

    private fun cpuStat(proc: ProcTimes?, elapsedSeconds: Double): DebugStat {
        if (proc == null) return DebugStat("cpu", UNAVAILABLE)
        if (lastCpuTicks < 0L || elapsedSeconds <= 0.0) return DebugStat("cpu", "...")
        val cpuSeconds = (proc.cpuTicks - lastCpuTicks).toDouble() / clockTicks
        val percent = cpuSeconds / elapsedSeconds / cores * 100.0
        cpuTotal += percent
        cpuSamples++
        return DebugStat(
            label = "cpu",
            value = String.format(Locale.US, "%.0f%%   avg %.0f%%", percent, cpuTotal / cpuSamples),
            warn = percent >= 60.0
        )
    }

    // Faults that had to hit storage, so a high rate means the device is paging rather than playing.
    private fun majorFaultStat(proc: ProcTimes?, elapsedSeconds: Double): DebugStat {
        if (proc == null) return DebugStat("paging", UNAVAILABLE)
        if (lastMajorFaults < 0L || elapsedSeconds <= 0.0) return DebugStat("paging", "...")
        val perSecond = (proc.majorFaults - lastMajorFaults).toDouble() / elapsedSeconds
        faultTotal += perSecond
        faultSamples++
        return DebugStat(
            label = "paging",
            value = String.format(Locale.US, "%.0f/s   avg %.0f/s", perSecond, faultTotal / faultSamples),
            warn = perSecond >= 100.0
        )
    }

    // majflt, utime and stime are fields 12, 14 and 15, counted after a comm field that can itself
    // contain spaces.
    private fun readProcTimes(): ProcTimes? = runCatching {
        val stat = File("/proc/self/stat").readText()
        val f = stat.substring(stat.lastIndexOf(')') + 1).trim().split(" ")
        ProcTimes(
            cpuTicks = f[11].toLong() + f[12].toLong(),
            majorFaults = f[9].toLong()
        )
    }.getOrNull()

    // Performance mode puts the player buffers in native memory, so the java heap alone hides them.
    private fun memoryStat(snapshot: PlayerSnapshot?): DebugStat {
        val runtime = Runtime.getRuntime()
        val usedMb = (runtime.totalMemory() - runtime.freeMemory()) / MB
        val maxMb = runtime.maxMemory() / MB
        val playerNativeBytes = snapshot?.nativeMemoryBytes
        val nativeMb = if (playerNativeBytes != null && playerNativeBytes >= 0L) {
            playerNativeBytes / MB
        } else {
            runCatching { Debug.getNativeHeapAllocatedSize() / MB }.getOrDefault(-1L)
        }
        val targetBufferMb = NuvioExoPlayerPerformanceHelper.calculatedMemoryUsageMb
        val nativeText = when {
            nativeMb < 0L -> ""
            targetBufferMb > 0 -> "   native $nativeMb / $targetBufferMb MB"
            else -> "   native $nativeMb MB"
        }
        val safeLimitMb = NuvioExoPlayerPerformanceHelper.getSafeNativeMemoryLimitMb(appContext)
        val warningLimitMb = NuvioExoPlayerPerformanceHelper.getWarningNativeMemoryLimitMb(appContext)

        val severity = when {
            nativeMb > 0L && nativeMb > warningLimitMb -> DebugStatSeverity.DANGER
            nativeMb > 0L && nativeMb > safeLimitMb -> DebugStatSeverity.WARNING
            maxMb > 0L && usedMb.toDouble() / maxMb >= 0.90 -> DebugStatSeverity.DANGER
            maxMb > 0L && usedMb.toDouble() / maxMb >= 0.80 -> DebugStatSeverity.WARNING
            else -> DebugStatSeverity.NORMAL
        }

        return DebugStat(
            label = "memory",
            value = "$usedMb / $maxMb MB$nativeText",
            severity = severity
        )
    }

    private fun bufferStat(snapshot: PlayerSnapshot?): DebugStat {
        if (snapshot == null) return DebugStat("buffer", UNAVAILABLE)
        val ahead = snapshot.aheadMs / 1000.0
        bufferTotal += ahead
        bufferSamples++
        return DebugStat(
            label = "buffer",
            value = String.format(Locale.US, "%.1fs   avg %.1fs", ahead, bufferTotal / bufferSamples),
            warn = ahead < 5.0
        )
    }

    // The file rate covers every track plus container overhead, so it reads higher than the video
    // track alone and the two are labelled apart rather than mixed.
    private fun bitrateStat(snapshot: PlayerSnapshot?): DebugStat {
        val fileBps = PlayerBitrateEstimator.fileBitrateBps(
            snapshot?.fileSizeBytes,
            snapshot?.durationMs ?: -1L
        )
        if (fileBps != null) {
            val sizeGb = (snapshot?.fileSizeBytes ?: 0L) / (1024.0 * 1024.0 * 1024.0)
            return DebugStat(
                "bitrate",
                String.format(Locale.US, "%.1f Mbps file   %.1f GB", fileBps / 1_000_000.0, sizeGb)
            )
        }
        val video = snapshot?.videoBitrate ?: -1
        val audio = snapshot?.audioBitrate ?: -1
        if (video <= 0 && audio <= 0) return DebugStat("bitrate", UNAVAILABLE)
        val totalMbps = (video.coerceAtLeast(0) + audio.coerceAtLeast(0)) / 1_000_000.0
        return DebugStat("bitrate", String.format(Locale.US, "%.1f Mbps tracks", totalMbps))
    }

    private fun networkStat(): DebugStat {
        val rx = runCatching { TrafficStats.getUidRxBytes(Process.myUid()) }.getOrDefault(-1L)
        if (rx < 0L) return DebugStat("network", UNAVAILABLE)
        val now = System.currentTimeMillis()
        val previousRx = lastRxBytes
        val previousAt = lastRxAtMs
        lastRxBytes = rx
        lastRxAtMs = now
        if (previousRx < 0L || now <= previousAt) return DebugStat("network", "...")
        val mbps = (rx - previousRx).toDouble() / ((now - previousAt) / 1000.0) * 8.0 / 1_000_000.0
        networkTotal += mbps
        networkSamples++
        return DebugStat(
            label = "network",
            value = String.format(
                Locale.US,
                "%.1f Mbps   avg %.1f",
                mbps,
                networkTotal / networkSamples
            )
        )
    }

    // Whether the player is loading and how fast the buffer fills. Intake is how far the buffered
    // position moved per second of wall time: 1.0x keeps pace with 1x playback, under it the buffer
    // shrinks. The load control's last decision says what stopped loading, if anything.
    private var lastBufferedPositionMs = -1L
    private var lastBufferedAtMs = 0L

    // What the disk read-ahead has stored past the player's read point. Hidden when it is not running.
    @OptIn(UnstableApi::class)
    private fun storageStat(): DebugStat {
        val aheadBytes = VodReadAhead.storedAheadBytes()
        if (aheadBytes < 0L) return DebugStat("storage", UNAVAILABLE)
        return DebugStat("storage", "${aheadBytes / MB} MB ahead")
    }

    @OptIn(UnstableApi::class)
    private fun loadingStat(snapshot: PlayerSnapshot?): DebugStat {
        if (snapshot == null || snapshot.bufferedPositionMs < 0L) return DebugStat("loading", UNAVAILABLE)
        val now = System.currentTimeMillis()
        val previous = lastBufferedPositionMs
        val previousAt = lastBufferedAtMs
        lastBufferedPositionMs = snapshot.bufferedPositionMs
        lastBufferedAtMs = now
        val moved = snapshot.bufferedPositionMs - previous
        // A seek moves the buffered position anywhere; such a step is not intake.
        val intake = if (previous >= 0L && now > previousAt && moved >= 0L && moved <= (now - previousAt) * 30L) {
            moved.toDouble() / (now - previousAt)
        } else {
            null
        }

        val probe = LoadDecisionProbe
        val decision = if (probe.decidedAtMs <= 0L) {
            "decision n/a"
        } else {
            val agoS = (SystemClock.elapsedRealtime() - probe.decidedAtMs) / 1000.0
            val verdict = when {
                probe.loading -> "go"
                probe.storageLimited -> "stop: rest goes to storage"
                probe.held -> "held: player UI open"
                probe.maxBufferUs > 0L && probe.bufferedUs >= probe.maxBufferUs -> "stop: max buffer reached"
                probe.targetBytes > 0L && probe.allocatedBytes >= probe.targetBytes -> "stop: byte target reached"
                else -> "stop"
            }
            val bytes = if (probe.allocatedBytes >= 0L && probe.targetBytes > 0L) {
                "   ${probe.allocatedBytes / MB}/${probe.targetBytes / MB} MB"
            } else {
                ""
            }
            String.format(Locale.US, "decision %s %.1fs ago%s", verdict, agoS, bytes)
        }
        val intakeText = intake?.let { String.format(Locale.US, "%.1fx", it) } ?: "..."
        val aheadS = snapshot.aheadMs / 1000.0
        val severity = when {
            snapshot.isPlaying && !snapshot.isLoading && aheadS < 10.0 -> DebugStatSeverity.DANGER
            snapshot.isPlaying && intake != null && intake < 0.9 -> DebugStatSeverity.WARNING
            else -> DebugStatSeverity.NORMAL
        }
        return DebugStat(
            label = "loading",
            value = "${if (snapshot.isLoading) "yes" else "NO"}   intake $intakeText   $decision",
            severity = severity
        )
    }

    // What the stream's loader thread is doing, from a few looks at its stack over ~0.4 s: the share
    // of looks in each activity. "paused by player" is the load waiting for the player to ask for
    // more; the rest are steps of turning network bytes into buffer.
    private fun loaderStat(): DebugStat {
        val loaders = runCatching {
            Thread.getAllStackTraces().keys.filter { it.name.startsWith(LOADER_THREAD_PREFIX) }
        }.getOrDefault(emptyList())
        if (loaders.isEmpty()) return DebugStat("loader", "no load running")
        val counts = HashMap<Thread, MutableMap<String, Int>>()
        repeat(LOADER_LOOKS) { look ->
            for (thread in loaders) {
                val label = classifyLoader(thread)
                val perThread = counts.getOrPut(thread) { LinkedHashMap() }
                perThread[label] = (perThread[label] ?: 0) + 1
            }
            if (look < LOADER_LOOKS - 1) Thread.sleep(LOADER_LOOK_GAP_MS)
        }
        // Loader threads that were idle every time are other, finished loads (a sidecar subtitle).
        val busy = counts.filterValues { it.keys != setOf(IDLE) }
        if (busy.isEmpty()) return DebugStat("loader", "idle")
        val totals = LinkedHashMap<String, Int>()
        busy.values.forEach { perThread -> perThread.forEach { (label, n) -> totals[label] = (totals[label] ?: 0) + n } }
        val looks = totals.values.sum().coerceAtLeast(1)
        val summary = totals.entries.sortedByDescending { it.value }.take(3)
            .joinToString("   ") { "${it.key} ${it.value * 100 / looks}%" }
        val prefix = if (busy.size > 1) "${busy.size} loads: " else ""
        return DebugStat("loader", prefix + summary)
    }

    private fun classifyLoader(thread: Thread): String {
        val frames = runCatching { thread.stackTrace }.getOrDefault(emptyArray())
        for (frame in frames) {
            val c = frame.className
            val m = frame.methodName
            when {
                c.endsWith(".ConditionVariable") && m == "block" -> return "paused by player"
                c.startsWith("java.util.concurrent.ThreadPoolExecutor") && m == "getTask" -> return IDLE
                c.contains("ParallelRangeDataSource") &&
                    (m.startsWith("awaitChunk") || m.startsWith("awaitServeFromInFlight") ||
                        m.startsWith("acquireChunkBuffer")) -> return "waiting for parallel chunk"
                c.startsWith("com.nuvio.tv.libass") -> return "feeding libass"
                c.contains("NuvioAssTrackOutput") || c.contains("NuvioAssMatroskaExtractor") ||
                    c.contains("SubtitleCharsetDetector") -> return "ASS lines"
                c.contains("VodCacheWriteSink") || c.startsWith("androidx.media3.datasource.cache") -> return "disk cache"
                c.startsWith("java.net") || c.startsWith("okio") || c.startsWith("okhttp3") ||
                    c.contains("conscrypt", ignoreCase = true) || c.contains("SSL") ||
                    c.startsWith("sun.nio") || c.startsWith("java.nio.channels") -> return "reading network"
                c.contains("SampleDataQueue") || c.contains("SampleQueue") || c.contains("Allocator") ||
                    c.endsWith(".Allocation") -> return "writing buffer"
                c.contains("Matroska") || c.contains("EbmlReader") || c.contains("VarintReader") ||
                    c.startsWith("androidx.media3.extractor") || c.startsWith("com.nuvio.tv.core.player.dvmkv") ->
                    return "unpacking MKV"
            }
        }
        val top = frames.firstOrNull()?.let { "${it.className.substringAfterLast('.')}.${it.methodName}" } ?: "?"
        return when (thread.state) {
            Thread.State.BLOCKED -> "blocked on a lock in $top"
            Thread.State.WAITING, Thread.State.TIMED_WAITING -> "waiting in $top"
            else -> "running $top"
        }
    }

    // Parallel Connections, for the current session: the reader's waits for chunk bytes, stall
    // restarts (and those skipped because every connection was slow), the bytes restarts kept, and
    // chunks that found no native memory. Shown only while parallel connections are in use.
    private fun parallelStat(): DebugStat {
        if (!ParallelRangeDataSource.hudActive) return DebugStat("parallel", UNAVAILABLE)
        val failures = ParallelRangeDataSource.hudNativeChunkFailures
        val timeouts = ParallelRangeDataSource.hudChunkWaitTimeouts
        val maxWaitMs = ParallelRangeDataSource.hudMaxChunkWaitMs
        val severity = when {
            failures > 0 || timeouts > 0 -> DebugStatSeverity.DANGER
            maxWaitMs >= 5_000L || ParallelRangeDataSource.hudNativeChunkWaits > 0 -> DebugStatSeverity.WARNING
            else -> DebugStatSeverity.NORMAL
        }
        return DebugStat(
            label = "parallel",
            value = String.format(
                Locale.US,
                "wait %.1fs max %.1fs   restarts %d skipped %d kept %d MB   timeouts %d   " +
                    "memory waits %d fails %d",
                ParallelRangeDataSource.hudLastChunkWaitMs / 1000.0,
                maxWaitMs / 1000.0,
                ParallelRangeDataSource.hudHedgeRestarts,
                ParallelRangeDataSource.hudHedgeSkipped,
                ParallelRangeDataSource.hudHedgeResumedBytes / MB,
                timeouts,
                ParallelRangeDataSource.hudNativeChunkWaits,
                failures
            ),
            severity = severity
        )
    }

    private fun usenetStats(streamUrl: String?): List<DebugStat> {
        val url = streamUrl?.takeIf { UsenetSidecar.isSessionUrl(it) }
        if (url != usenetUrl) {
            usenetUrl = url
            lastUsenetBytes = -1L
        }
        if (url == null) return emptyList()
        val live = UsenetSidecar.peek()?.liveStats(url) ?: return emptyList()
        val now = System.currentTimeMillis()
        val bytes = live.bytes
        val previousBytes = lastUsenetBytes
        val previousAt = lastUsenetAtMs
        lastUsenetBytes = bytes
        lastUsenetAtMs = now
        val speed = if (previousBytes < 0L || now <= previousAt || bytes < previousBytes) "..." else
            String.format(Locale.US, "%.1f Mbps", (bytes - previousBytes) * 8.0 / ((now - previousAt) / 1000.0) / 1_000_000.0)
        val ttfb = live.ttfbMs?.let { String.format(Locale.US, "   ttfb %.0f ms", it) }.orEmpty()
        val filled = if (live.filledArticles > 0) " (${live.filledArticles} filled)" else ""
        val severity = when {
            live.failure != null -> DebugStatSeverity.DANGER
            live.missing > live.filledArticles -> DebugStatSeverity.WARNING
            else -> DebugStatSeverity.NORMAL
        }
        return listOfNotNull(
            DebugStat("usenet", "$speed$ttfb   missing ${live.missing}$filled", severity),
            DebugStat("nntp err", "${live.errors}", warn = true).takeIf { live.errors > 0 }
        )
    }

    private fun droppedStat(snapshot: PlayerSnapshot?): DebugStat {
        val dropped = snapshot?.droppedFrames ?: 0
        return DebugStat("dropped", "$dropped frames", warn = dropped > 0)
    }

    // Headroom is normalised so 1.00 is the throttling point; the status line only matters once it trips.
    private fun thermalStats(): List<DebugStat> {
        val pm = powerManager ?: return listOf(DebugStat("thermal", UNAVAILABLE))
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            return listOf(DebugStat("thermal", UNAVAILABLE))
        }
        val headroom = if (headroomMisses >= MAX_HEADROOM_MISSES) {
            Float.NaN
        } else {
            runCatching { pm.getThermalHeadroom(0) }.getOrDefault(Float.NaN)
        }
        headroomMisses = if (headroom.isNaN()) headroomMisses + 1 else 0
        val status = runCatching { pm.currentThermalStatus }.getOrDefault(PowerManager.THERMAL_STATUS_NONE)
        val headroomStat = DebugStat(
            label = "thermal",
            value = if (headroom.isNaN()) UNAVAILABLE else String.format(Locale.US, "%.2f / 1.00", headroom),
            warn = !headroom.isNaN() && headroom >= 0.9f
        )
        val throttleName = throttleName(status) ?: return listOf(headroomStat)
        return listOf(headroomStat, DebugStat("throttle", throttleName, warn = true))
    }

    private fun throttleName(status: Int): String? = when (status) {
        PowerManager.THERMAL_STATUS_LIGHT -> "light"
        PowerManager.THERMAL_STATUS_MODERATE -> "moderate"
        PowerManager.THERMAL_STATUS_SEVERE -> "severe"
        PowerManager.THERMAL_STATUS_CRITICAL -> "critical"
        PowerManager.THERMAL_STATUS_EMERGENCY -> "emergency"
        PowerManager.THERMAL_STATUS_SHUTDOWN -> "shutdown"
        else -> null
    }

    private data class ProcTimes(val cpuTicks: Long, val majorFaults: Long)

    private companion object {
        const val LOADER_THREAD_PREFIX = "ExoPlayer:Loader:"
        const val LOADER_LOOKS = 10
        const val LOADER_LOOK_GAP_MS = 40L
        const val IDLE = "idle"
        const val MB = 1024L * 1024L
        const val MAX_HEADROOM_MISSES = 3

        // A row carrying this is one the device will never fill in, so it is dropped rather than
        // taking a line; the warmup placeholder is left alone so no row appears a second later.
        const val UNAVAILABLE = "n/a"
    }
}
