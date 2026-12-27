package com.nuvio.tv.core.player

import android.os.SystemClock
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.TrackGroupArray
import androidx.media3.exoplayer.trackselection.ExoTrackSelection
import androidx.media3.exoplayer.upstream.Allocator

/**
 * Wraps the player's [LoadControl] and pauses buffer top-up while the user is interacting
 * with the player UI, as long as at least [comfortBufferUs] is already buffered.
 *
 * Everything else, including whether to start playback, is the delegate's decision. The
 * delegate is still asked first on every call so its own per-player loading state stays
 * current; the gate can only turn a "keep loading" into a "not now", never the reverse.
 * Below the comfort level, during a rebuffer, or once the UI goes idle, loading carries on
 * exactly as the delegate decides. ExoPlayer re-asks on every work loop, so loading resumes
 * on its own when the hold ends.
 *
 * It also keeps the memory buffer at [storageRamLimitUs] while the disk read-ahead holds what comes
 * after it. That limit is off while the player waits to start or resume: a refill can ask for more
 * than the limit, and would otherwise never be met.
 */
@UnstableApi
class InteractionAwareLoadControl(
    private val delegate: LoadControl,
    private val comfortBufferUs: Long = DEFAULT_COMFORT_BUFFER_US,
    private val isHolding: () -> Boolean = PlaybackInteractionGate::isHolding,
    /** How much to keep in memory while storage holds the rest, or negative for no such limit. */
    private val storageRamLimitUs: () -> Long = { -1L },
    /** Told on every decision whether memory holds all it is going to. */
    private val onRamFull: (Boolean) -> Unit = {},
    private val nowMs: () -> Long = SystemClock::elapsedRealtime
) : LoadControl {

    // Playback thread only. ExoPlayer asks shouldStartPlayback only while it waits to play.
    private var lastNotReadyAtMs = Long.MIN_VALUE

    override fun getAllocator(): Allocator = delegate.allocator

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        val delegateSays = delegate.shouldContinueLoading(parameters)
        val storageLimited = delegateSays && isStorageLimited(parameters)
        val held = delegateSays && !storageLimited && shouldHold(parameters)
        onRamFull(!delegateSays || storageLimited)
        // The stats overlay shows this decision (LoadDecisionProbe); recording it changes nothing.
        LoadDecisionProbe.record(parameters.bufferedDurationUs, delegateSays, held, storageLimited, delegate)
        return delegateSays && !held && !storageLimited
    }

    private fun isStorageLimited(parameters: LoadControl.Parameters): Boolean {
        val limitUs = storageRamLimitUs()
        if (limitUs < 0L || parameters.bufferedDurationUs < limitUs) return false
        return lastNotReadyAtMs == Long.MIN_VALUE || nowMs() - lastNotReadyAtMs > NOT_READY_FRESH_MS
    }

    private fun shouldHold(parameters: LoadControl.Parameters): Boolean =
        !parameters.rebuffering &&
            parameters.bufferedDurationUs >= comfortBufferUs &&
            isHolding()

    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean =
        delegate.shouldStartPlayback(parameters).also { ready ->
            lastNotReadyAtMs = if (ready) Long.MIN_VALUE else nowMs()
        }

    override fun shouldContinuePreloading(
        timeline: Timeline,
        mediaPeriodId: MediaSource.MediaPeriodId,
        bufferedDurationUs: Long
    ): Boolean = delegate.shouldContinuePreloading(timeline, mediaPeriodId, bufferedDurationUs)

    override fun onPrepared(playerId: PlayerId) = delegate.onPrepared(playerId)

    override fun onTracksSelected(
        parameters: LoadControl.Parameters,
        trackGroups: TrackGroupArray,
        trackSelections: Array<out ExoTrackSelection?>
    ) = delegate.onTracksSelected(parameters, trackGroups, trackSelections)

    override fun onStopped(playerId: PlayerId) = delegate.onStopped(playerId)

    override fun onReleased(playerId: PlayerId) = delegate.onReleased(playerId)

    override fun getBackBufferDurationUs(playerId: PlayerId): Long =
        delegate.getBackBufferDurationUs(playerId)

    override fun retainBackBufferFromKeyframe(playerId: PlayerId): Boolean =
        delegate.retainBackBufferFromKeyframe(playerId)

    companion object {
        /**
         * 20 s is far above any start or rebuffer threshold, and at 70 Mbps still under 200 MB,
         * so a byte-capped buffer that cannot reach it simply never holds.
         */
        const val DEFAULT_COMFORT_BUFFER_US = 20_000_000L

        /**
         * Usenet speed varies more than a debrid host's, so opening the controls must not let the
         * reserve run down to the default.
         */
        const val USENET_COMFORT_BUFFER_US = 40_000_000L

        // A waiting player asks every few milliseconds, so an older answer is from a wait that ended.
        private const val NOT_READY_FRESH_MS = 1_500L
    }
}
