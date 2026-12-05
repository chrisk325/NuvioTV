package com.nuvio.tv.core.player

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.LoadControl
import androidx.media3.exoplayer.upstream.DefaultAllocator

/**
 * DefaultLoadControl that keeps the forward buffer topped up during playback.
 *
 * Stock DefaultLoadControl loads until Max Buffer (or the byte target) is reached, then stops
 * and only resumes once the buffer has drained below Min Buffer. So the first fill goes all
 * the way ahead, but afterwards the buffer sags to Min Buffer before any more is fetched,
 * which looks like the player stopped buffering ahead. Here loading resumes as soon as there
 * is room below Max Buffer and under the byte target again.
 */
@UnstableApi
open class TopUpLoadControl(
    allocator: DefaultAllocator,
    minBufferMs: Int,
    maxBufferMs: Int,
    bufferForPlaybackMs: Int,
    bufferForPlaybackAfterRebufferMs: Int,
    private val fixedTargetBufferBytes: Int,
    prioritizeTimeOverSizeThresholds: Boolean,
    backBufferDurationMs: Int,
    retainBackBufferFromKeyframe: Boolean
) : DefaultLoadControl(
    allocator,
    minBufferMs,
    maxBufferMs,
    bufferForPlaybackMs,
    bufferForPlaybackAfterRebufferMs,
    fixedTargetBufferBytes,
    prioritizeTimeOverSizeThresholds,
    backBufferDurationMs,
    retainBackBufferFromKeyframe
) {

    private val topUpAllocator = allocator
    private val maxBufferUs = maxBufferMs.toLong() * 1000L

    /** Max Buffer, for the stats overlay (LoadDecisionProbe). */
    val maxBufferDurationUs: Long get() = maxBufferUs

    /** The byte target loading stops at, for the stats overlay (LoadDecisionProbe). */
    fun currentTargetBytes(): Int = topUpTargetBytes()

    /**
     * Byte target the top-up must stay under. Unknown ([C.LENGTH_UNSET]) disables the top-up,
     * leaving the stock behaviour, since loading past the memory target is never safe.
     */
    protected open fun topUpTargetBytes(): Int = fixedTargetBufferBytes

    // Rebuffer escalation. All of it runs on the playback thread.
    private val rebufferStartsMs = ArrayDeque<Long>()
    private var inRebuffer = false

    /**
     * A stall that keeps coming back means the link is not keeping up with the file. Resuming at
     * the stock few seconds then plays a few seconds and stalls again, over and over. So after the
     * first stall in a while, each further stall refills for longer before playing: fewer, longer
     * pauses instead of constant stutter. The refill also ends once the memory target is reached,
     * since the buffer cannot hold more than that anyway.
     */
    override fun shouldStartPlayback(parameters: LoadControl.Parameters): Boolean {
        val stockSays = super.shouldStartPlayback(parameters)
        if (!parameters.rebuffering) return stockSays
        val now = SystemClock.elapsedRealtime()
        if (!inRebuffer) {
            inRebuffer = true
            rebufferStartsMs.addLast(now)
        }
        while (rebufferStartsMs.isNotEmpty() && now - rebufferStartsMs.first() > REBUFFER_WINDOW_MS) {
            rebufferStartsMs.removeFirst()
        }
        if (!stockSays) return false
        val requiredUs = escalatedRefillUs(rebufferStartsMs.size)
        if (requiredUs <= 0L) return true
        if (parameters.bufferedDurationUs >= requiredUs) return true
        val targetBytes = topUpTargetBytes()
        return targetBytes > 0 &&
            topUpAllocator.totalBytesAllocated >= targetBytes.toLong() * REFILL_TARGET_PERCENT / 100
    }

    private fun escalatedRefillUs(stallsInWindow: Int): Long {
        val seconds = when {
            stallsInWindow <= 1 -> return 0L
            stallsInWindow == 2 -> 10L
            stallsInWindow == 3 -> 20L
            else -> 30L
        }
        // A refill longer than the buffer can hold would never finish.
        return (seconds * 1_000_000L).coerceAtMost(maxBufferUs * REFILL_TARGET_PERCENT / 100)
    }

    override fun shouldContinueLoading(parameters: LoadControl.Parameters): Boolean {
        // Playback has resumed since the last stall (stall starts are told apart by this flag).
        if (!parameters.rebuffering) inRebuffer = false
        // Super still owns the below-Min Buffer rules (including prioritizeTimeOverSizeThresholds)
        // and its per-player loading state.
        if (super.shouldContinueLoading(parameters)) return true
        if (parameters.bufferedDurationUs >= maxBufferUs) return false
        val targetBytes = topUpTargetBytes()
        if (targetBytes == C.LENGTH_UNSET || targetBytes <= 0) return false
        return topUpAllocator.totalBytesAllocated < targetBytes
    }

    private companion object {
        // Stalls further apart than this are unrelated, so the next one starts the count again.
        const val REBUFFER_WINDOW_MS = 3L * 60L * 1000L
        const val REFILL_TARGET_PERCENT = 90L
    }
}
