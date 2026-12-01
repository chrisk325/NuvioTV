package com.nuvio.tv.core.player.libass

import android.app.ActivityManager
import android.content.Context
import android.graphics.PixelFormat
import android.os.Handler
import android.os.HandlerThread
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import com.nuvio.tv.libass.media.AssHandler
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

/**
 * The Overlay (GPU Blend) libass render mode, beside nuvio-libass's AssCpuBlendSurfaceView and laid
 * out the same way: a SurfaceView over the video. As AIOStreams' ExoPlayer overlay does, one thread
 * owns libass and renders the moments of the video frames [frameTimes] has seen the extractor read,
 * up to [AHEAD_US] ahead of the frame showing, into a queue, so a costly moment is ready when its
 * frame shows; another takes each frame's moment as the frame is released and posts it. The images
 * become masks in an atlas that the GPU blends as tinted quads, and each buffer carries the time its
 * video frame shows at, so the compositor shows both together. HDR output is kept, like the other
 * overlay modes. Where GL can't start, the masks are blended on the CPU instead. Without frame times
 * (a stream whose extractor doesn't report them) each frame's moment is rendered as it's asked for.
 */
class AssGpuBlendSurfaceView(
    context: Context,
    private val assHandler: AssHandler,
    private val frameTimes: VideoFrameTimes? = null
) : SurfaceView(context), SurfaceHolder.Callback {

    @Volatile
    private var nativeHandle = 0L

    private var renderThread: HandlerThread? = null

    @Volatile
    private var renderHandler: Handler? = null
    private var showThread: HandlerThread? = null

    @Volatile
    private var showHandler: Handler? = null

    /** Changes made on other threads, which the rendering thread applies before it renders. */
    private val pending = ConcurrentLinkedQueue<Runnable>()
    private val stepping = AtomicBoolean(false)
    private val showScheduled = AtomicBoolean(false)

    /** The video frame showing, as a subtitle time (delays applied), and when the screen shows it. */
    @Volatile
    private var frameUs = 0L

    @Volatile
    private var atNanos = 0L

    /** A frame has been asked for since the window came, so there's a time to render ahead from. */
    @Volatile
    private var haveFrame = false

    /** A moment the showing thread waits for, in the subtitles' milliseconds. */
    private val asked = AtomicLong(NONE)

    /** libass's frame size: the window's buffers. Set on the showing thread, read on the rendering thread. */
    @Volatile
    private var bufferWidth = 0

    @Volatile
    private var bufferHeight = 0

    // The rendering thread's.
    private val pacer = LibassRenderPacer()
    private var stale = false
    private var renderedWidth = 0
    private var renderedHeight = 0
    private var renderedTrack = 0L
    private var seenTrack: Any? = null
    private var renderedOffsetUs = 0L
    private var seenFontGeneration = LibassFontReload.fontGeneration

    /** The last video frame rendered ahead, in the extractor's time. */
    private var aheadRawUs = Long.MIN_VALUE
    private var aheadMoments = AHEAD_MOMENTS
    private var aheadBytes = AHEAD_BYTES

    // The showing thread's.
    private var attachedWidth = 0
    private var attachedHeight = 0
    private var mustDraw = false
    private var shownMs = NONE
    private var stamped = false

    @Volatile
    var renderCount = 0L
        private set

    @Volatile
    var changedRenderCount = 0L
        private set

    @Volatile
    var gpuActive = false
        private set

    @Volatile
    var missedMoments = 0L
        private set

    @Volatile
    var skippedMoments = 0L
        private set

    init {
        // Normally on since the player was built for this mode; from now on otherwise.
        frameTimes?.enabled = true
        setZOrderMediaOverlay(true)
        holder.setFormat(PixelFormat.TRANSLUCENT)
        holder.addCallback(this)
    }

    /**
     * Shows what shows at `presentationTimeUs` (the video frame's time with the AssHandler's delays
     * applied), for the frame the screen shows at `releaseTimeNs`. On the playback thread.
     */
    fun requestRender(presentationTimeUs: Long, releaseTimeNs: Long) {
        frameUs = presentationTimeUs
        atNanos = if (releaseTimeNs > 0) releaseTimeNs else 0L
        haveFrame = true
        frameTimes?.trim(presentationTimeUs + offsetUs() - KEPT_FRAMES_US)
        scheduleShow()
        // The frame moved on, which may leave room ahead.
        step(front = false)
    }

    /** Renders the moment showing again, as after a layout or style change. */
    fun invalidateSubtitles() {
        atNanos = 0
        queueChange { stale = true }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        val frame = holder.surfaceFrame
        assHandler.setOverlaySurfaceSize(frame.width(), frame.height())
        val small = isLowMemoryDevice(context)
        aheadMoments = if (small) SMALL_AHEAD_MOMENTS else AHEAD_MOMENTS
        aheadBytes = if (small) SMALL_AHEAD_BYTES else AHEAD_BYTES
        val shows = HandlerThread("$TAG-show", Process.THREAD_PRIORITY_DISPLAY).also { it.start() }
        val renders = HandlerThread(TAG, LibassWorker.PRIORITY).also { it.start() }
        showThread = shows
        renderThread = renders
        val created = CountDownLatch(1)
        Handler(renders.looper).post {
            if (!AssGpuBlendNative.loaded) {
                Log.e(TAG, "libnuvio_ass_gpu is missing")
            } else {
                nativeHandle = AssGpuBlendNative.create(small)
                if (nativeHandle == 0L) Log.e(TAG, "libass is missing from nuvio-libass")
            }
            created.countDown()
        }
        // surfaceChanged follows with the window's size, which attaches it once the handle is made.
        created.await(2, TimeUnit.SECONDS)
        showHandler = Handler(shows.looper)
        renderHandler = Handler(renders.looper)
        Log.i(TAG, "surfaceCreated ${frame.width()}x${frame.height()} small=$small frameTimes=${frameTimes != null}")
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        assHandler.setOverlaySurfaceSize(width, height)
        showHandler?.post {
            val handle = nativeHandle
            if (handle == 0L) return@post
            if (attachedWidth == width && attachedHeight == height) {
                invalidateSubtitles()
            } else {
                attachWindow(handle, holder, width, height)
            }
        }
    }

    // The surface is gone once this returns, so the window has to be let go of first.
    override fun surfaceDestroyed(holder: SurfaceHolder) {
        val shows = showThread
        val renders = renderThread
        // Taken now: a new surface may make another before the threads are done with this one.
        val handle = nativeHandle
        nativeHandle = 0L
        val released = CountDownLatch(1)
        showHandler = null
        renderHandler = null
        val showing = shows?.let { Handler(it.looper) }
        if (showing == null) {
            released.countDown()
        } else {
            showing.post {
                if (handle != 0L) AssGpuBlendNative.setWindow(handle, null, 0, 0)
                attachedWidth = 0
                attachedHeight = 0
                // Neither thread uses the handle once libass's has stopped.
                renders?.quitSafely()
                renders?.join()
                if (handle != 0L) AssGpuBlendNative.release(handle)
                shows.quitSafely()
                released.countDown()
            }
        }
        // Both threads done, so a surface made next doesn't share them; libass may be mid-render.
        if (!released.await(RELEASE_WAIT_MS, TimeUnit.MILLISECONDS)) Log.w(TAG, "subtitle threads still busy")
        showThread = null
        renderThread = null
        haveFrame = false
        Log.i(
            TAG,
            "surfaceDestroyed renders=$renderCount posts=$changedRenderCount missed=$missedMoments " +
                "skipped=$skippedMoments"
        )
    }

    /** The showing thread's. Buffers are libass's frame size, which the compositor scales to the view. */
    private fun attachWindow(handle: Long, holder: SurfaceHolder, width: Int, height: Int) {
        val scale = renderScale()
        val scaledWidth = if (scale == 1f) width else (width * scale).roundToInt()
        val scaledHeight = if (scale == 1f) height else (height * scale).roundToInt()
        if (scaledWidth <= 0 || scaledHeight <= 0) return
        gpuActive = AssGpuBlendNative.setWindow(handle, holder.surface, scaledWidth, scaledHeight)
        stamped = gpuActive && AssGpuBlendNative.stamped(handle)
        attachedWidth = width
        attachedHeight = height
        bufferWidth = scaledWidth
        bufferHeight = scaledHeight
        mustDraw = true
        Log.i(TAG, "window ${width}x$height buffers=${scaledWidth}x$scaledHeight gpu=$gpuActive stamped=$stamped")
        invalidateSubtitles()
    }

    private fun offsetUs(): Long =
        assHandler.subtitleDelayUs - assHandler.audioDelayUs + assHandler.calibratedOffsetUs

    private fun momentMs(subtitleUs: Long) = Math.floorDiv(subtitleUs, 1000L)

    private fun queueChange(change: Runnable) {
        pending += change
        step(front = false)
    }

    /** The showing thread's: how long a frame's missing moment is waited for, until about when it shows. */
    private fun askWaitMs(force: Boolean): Int {
        val at = atNanos
        if (force || at == 0L) return MAX_ASK_WAIT_MS
        val untilShownMs = (at - System.nanoTime() - REFRESH_NANOS) / 1_000_000
        return untilShownMs.coerceIn(MIN_ASK_WAIT_MS.toLong(), MAX_ASK_WAIT_MS.toLong()).toInt()
    }

    private val stepRunnable = Runnable {
        stepping.set(false)
        step()
    }

    private val askedRunnable = Runnable { step() }

    /** Runs [step] on libass's thread soon, or before its other work when the showing thread waits. */
    private fun step(front: Boolean) {
        val handler = renderHandler ?: return
        if (front) {
            handler.postAtFrontOfQueue(askedRunnable)
        } else if (stepping.compareAndSet(false, true)) {
            handler.post(stepRunnable)
        }
    }

    /**
     * The rendering thread's: applies what changed, renders the moment showing again when something
     * other than time changed it, a moment the showing thread asked for, then the next frame's ahead
     * if the queue has room.
     */
    private fun step() {
        val handle = nativeHandle
        if (handle == 0L) return
        while (true) pending.poll()?.run() ?: break
        // A track picked, changed or turned off: what shows goes.
        val track = assHandler.track
        if (track !== seenTrack) {
            seenTrack = track
            stale = true
        }
        val fonts = LibassFontReload.fontGeneration
        if (fonts != seenFontGeneration) {
            seenFontGeneration = fonts
            stale = true
        }
        if (bufferWidth != renderedWidth || bufferHeight != renderedHeight) {
            renderedWidth = bufferWidth
            renderedHeight = bufferHeight
            stale = true
        }
        if (renderedWidth <= 0 || renderedHeight <= 0) return
        val offset = offsetUs()
        if (offset != renderedOffsetUs) {
            // Moments are kept by subtitle time, so those queued still hold; only where ahead starts moves.
            renderedOffsetUs = offset
            aheadRawUs = Long.MIN_VALUE
        }
        val nowUs = frameUs
        val nowRawUs = nowUs + offset
        if (stale) {
            stale = false
            AssGpuBlendNative.dropFrom(handle, Long.MIN_VALUE)
            aheadRawUs = Long.MIN_VALUE
            render(handle, momentMs(nowUs))
            showHandler?.post { show(force = true) }
        }

        // libass's threads take the cores the stream's loader needs: after a long render the next waits.
        val nowMs = SystemClock.uptimeMillis()
        val waitMs = pacer.waitMs(nowMs)
        if (waitMs > 0) {
            renderHandler?.let { handler ->
                handler.removeCallbacks(stepRunnable)
                stepping.set(true)
                handler.postAtTime(stepRunnable, nowMs + waitMs)
            }
            return
        }

        val asked = asked.getAndSet(NONE)
        // Asked for a frame that has shown by now: rendering it would only hold up the frames to come,
        // which rendering ahead from the one showing covers.
        if (asked != NONE && asked >= momentMs(nowUs)) {
            // What was rendered ahead was elsewhere, as after a seek.
            render(handle, asked)
            aheadRawUs = nowRawUs
            // The showing thread stopped waiting for it, or showed an earlier moment meanwhile.
            scheduleShow()
            step(front = false)
            return
        }

        val frames = frameTimes ?: return
        if (!haveFrame || track == null) return
        // Past the window, as after a seek back: start again from the frame showing.
        if (aheadRawUs > nowRawUs + AHEAD_US) aheadRawUs = Long.MIN_VALUE
        if (!AssGpuBlendNative.room(handle, aheadMoments, aheadBytes)) return
        val next = frames.after(maxOf(aheadRawUs, nowRawUs - 1)) ?: return
        if (next - nowRawUs > AHEAD_US) return
        render(handle, momentMs(next - offset))
        aheadRawUs = next
        step(front = false)
    }

    /** The rendering thread's: queues the moment at `timeMs`. As AssRender.cpuBlendRenderAndPost, libass is used under the lock its Ass shares with its tracks. */
    private fun render(handle: Long, timeMs: Long) {
        val render = assHandler.render ?: return
        if (render.released) return
        val access = LibassAccess.instance ?: return
        val start = SystemClock.uptimeMillis()
        val lock = access.lock(render)
        lock.lock()
        try {
            if (render.released) return
            val nativeRender = access.nativeRender(render)
            if (nativeRender == 0L) return
            val track = access.track(render)
            val nativeTrack = if (track != null && !track.released) {
                access.drainPendingChunks(track)
                track.nativeAssTrack
            } else {
                0L
            }
            linesFrom(handle, AssGpuBlendNative.newEventsFrom(handle, nativeTrack), nativeTrack)
            val videoSize = assHandler.videoSize
            AssGpuBlendNative.queue(
                handle, nativeRender, nativeTrack, timeMs,
                renderedWidth, renderedHeight, videoSize.width, videoSize.height
            )
            renderCount++
        } finally {
            lock.unlock()
            val end = SystemClock.uptimeMillis()
            pacer.rendered(start, end)
            pacer.report(end)?.let { Log.i(TAG, "$it missed=$missedMoments skipped=$skippedMoments") }
        }
    }

    /**
     * Lines from `startMs` on came in, or the track changed: the moments queued for them are stale,
     * and if one already shows, it's drawn again.
     */
    private fun linesFrom(handle: Long, startMs: Long, track: Long) {
        if (track != renderedTrack) {
            renderedTrack = track
            AssGpuBlendNative.dropFrom(handle, Long.MIN_VALUE)
            aheadRawUs = Long.MIN_VALUE
            stale = true
            step(front = false)
            return
        }
        if (startMs == Long.MAX_VALUE) return
        if (startMs <= momentMs(frameUs)) {
            stale = true
            step(front = false)
            return
        }
        AssGpuBlendNative.dropFrom(handle, startMs)
        aheadRawUs = minOf(aheadRawUs, startMs * 1000 + renderedOffsetUs - 1)
    }

    private fun scheduleShow() {
        if (showScheduled.compareAndSet(false, true)) {
            showHandler?.post(showRunnable) ?: showScheduled.set(false)
        }
    }

    private val showRunnable = Runnable {
        showScheduled.set(false)
        show(force = false)
    }

    /** The showing thread's: shows the moment of the frame showing, rendered ahead or asked for now. */
    private fun show(force: Boolean) {
        val handle = nativeHandle
        if (handle == 0L || attachedWidth == 0) return
        val ms = momentMs(frameUs)
        if (ms == shownMs && !force && !mustDraw) return
        // No track: the forced redraw that followed turning it off cleared what showed.
        if (assHandler.track == null && !force && !mustDraw) return
        var taken = AssGpuBlendNative.take(handle, ms, 0, 0)
        if (taken < 0) {
            missedMoments++
            asked.set(ms)
            step(front = true)
            // Never past the frame's own deadline: waiting longer held every frame after it back too,
            // so subtitles froze and trailed the video whenever libass fell behind. Not ready by then,
            // the newest moment before it shows, and this one once it's rendered.
            taken = AssGpuBlendNative.take(handle, ms, askWaitMs(force), FALLBACK_MS)
            if (taken < 0) {
                skippedMoments++
                return
            }
            // Rendered ahead meanwhile, it needn't be again.
            if (taken < AssGpuBlendNative.TAKEN_FALLBACK) asked.compareAndSet(ms, NONE)
        }
        val fallback = taken >= AssGpuBlendNative.TAKEN_FALLBACK
        // A fallback stands in for this moment, which is still to show.
        shownMs = if (fallback) NONE else ms
        // Taking it made room ahead.
        step(front = false)
        val changed = taken == 1 || taken == AssGpuBlendNative.TAKEN_FALLBACK
        if (!changed && !force && !mustDraw) return
        mustDraw = false
        // Something other than time changed: held for the next video frame, a slide would move by frames.
        val at = if (force) 0L else atNanos
        if (!stamped && at != 0L) {
            // Posted a refresh ahead of the video frame, so both show together.
            val wait = at - System.nanoTime() - REFRESH_NANOS
            if (wait > 0) SystemClock.sleep(wait / 1_000_000)
        }
        if (AssGpuBlendNative.post(handle, at)) changedRenderCount++
    }

    private companion object {
        const val TAG = "AssGpuBlend"
        const val NONE = Long.MIN_VALUE

        /** How far ahead of the frame showing moments are rendered, at most. */
        const val AHEAD_US = 2_500_000L
        const val AHEAD_MOMENTS = 64
        const val AHEAD_BYTES = 48L shl 20
        const val SMALL_AHEAD_MOMENTS = 32
        const val SMALL_AHEAD_BYTES = 16L shl 20

        /**
         * How long the showing thread waits for a moment it asked for, as a frame shows: until the
         * frame shows, within these.
         */
        const val MIN_ASK_WAIT_MS = 2
        const val MAX_ASK_WAIT_MS = 50

        /** How much older than a missing moment the one shown in its place may be. */
        const val FALLBACK_MS = 500

        /** About a 120 Hz refresh: a picture posted this far ahead of its frame shows with it. */
        const val REFRESH_NANOS = 8_000_000L

        /** Frames' times kept from before the one showing, for a seek back. */
        const val KEPT_FRAMES_US = 5_000_000L

        /** A heavy render, then the release: the window has to be let go of before the surface goes. */
        const val RELEASE_WAIT_MS = 2500L

        /** AssHandler.setRenderScale's, which sizes libass's frame. */
        fun renderScale(): Float = runCatching {
            val config = Class.forName("com.nuvio.tv.libass.media.widget.AssAtlasPipelineConfig")
            val instance = config.getField("INSTANCE").get(null)
            config.getMethod("getRenderScale\$nuvio_libass_release").invoke(instance) as Float
        }.getOrDefault(1f).takeIf { it > 0f } ?: 1f

        fun isLowMemoryDevice(context: Context): Boolean {
            val activityManager = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
                ?: return true
            if (activityManager.isLowRamDevice) return true
            val info = ActivityManager.MemoryInfo()
            activityManager.getMemoryInfo(info)
            return info.totalMem < 3L * 1024 * 1024 * 1024
        }
    }
}
