package com.nuvio.tv.core.player.libass

import android.view.Surface

/**
 * libass's Overlay (GPU Blend) render mode, from `libnuvio_ass_gpu.so`: moments rendered ahead into
 * a queue, each a picture of masks that the GPU blends as tinted quads. A handle is shared by a
 * rendering thread, which queues moments, and a showing thread, which owns the window and takes
 * them; each call says whose it is.
 */
internal object AssGpuBlendNative {
    val loaded: Boolean = runCatching { System.loadLibrary("nuvio_ass_gpu") }.isSuccess

    /** Zero when nuvio-libass's libass can't be found. `small` for a device short of memory. */
    @JvmStatic
    external fun create(small: Boolean): Long

    /** False when the GPU can't draw into the window, and the CPU blends into it instead. */
    @JvmStatic
    external fun setWindow(handle: Long, surface: Surface?, width: Int, height: Int): Boolean

    /**
     * The earliest start of the events libass got for `track` since the last call, or
     * [Long.MAX_VALUE] when none: what's queued from then on is stale. Under the AssHandler's lock.
     */
    @JvmStatic
    external fun newEventsFrom(handle: Long, track: Long): Long

    /**
     * The rendering thread's: renders with the AssHandler's raw libass pointers, under its lock,
     * onto the end of the queue, a picture of masks copied out of libass. libass's frame is pinned
     * to `frameWidth` by `frameHeight` (the window's buffers) and its storage to the video's size
     * (0 when unknown). 1 when the moment differs from the one before it, 0 when it doesn't, -1 when
     * it couldn't be made.
     */
    @JvmStatic
    external fun queue(
        handle: Long,
        renderer: Long,
        track: Long,
        timeMs: Long,
        frameWidth: Int,
        frameHeight: Int,
        videoWidth: Int,
        videoHeight: Int
    ): Int

    /** Whether the queue holds fewer moments, and its pictures fewer bytes, than these. */
    @JvmStatic
    external fun room(handle: Long, moments: Int, bytes: Long): Boolean

    /** Drops the queued moments from `timeMs` on. */
    @JvmStatic
    external fun dropFrom(handle: Long, timeMs: Long)

    /**
     * The showing thread's: takes the queued moment for `timeMs`, dropping those before it. Waits up
     * to `waitMs` for it to be queued; when it still isn't and `fallbackMs` > 0, the newest moment
     * queued before it, at most that much older, is taken instead. -1 when nothing was taken, 1 when
     * the moment differs from what shows, 0 when it doesn't, [TAKEN_FALLBACK] / [TAKEN_FALLBACK_SAME]
     * when the fallback was taken and differs / doesn't.
     */
    @JvmStatic
    external fun take(handle: Long, timeMs: Long, waitMs: Int, fallbackMs: Int): Int

    const val TAKEN_FALLBACK = 2
    const val TAKEN_FALLBACK_SAME = 3

    /** The showing thread's: draws the moment taken last, for the screen to show at `atNanos`, or at once when 0. */
    @JvmStatic
    external fun post(handle: Long, atNanos: Long): Boolean

    /** Under the AssHandler's lock: libass picks its fonts again, as after fonts were added. */
    @JvmStatic
    external fun reloadFonts(renderer: Long): Boolean

    /** Whether a posted picture carries the time its video frame shows at. */
    @JvmStatic
    external fun stamped(handle: Long): Boolean

    @JvmStatic
    external fun release(handle: Long)
}
