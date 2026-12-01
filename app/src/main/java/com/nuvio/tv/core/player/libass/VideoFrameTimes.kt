package com.nuvio.tv.core.player.libass

import java.util.concurrent.ConcurrentSkipListSet

/**
 * The times of the video frames the extractor has read, ahead of the player, so an overlay can
 * render their subtitles before they show. In the time Media3's frame callbacks give, as the
 * extractor's sample times are. Recorded only while an overlay [enabled] it.
 */
class VideoFrameTimes {
    private val times = ConcurrentSkipListSet<Long>()

    /** The extractor's thread's. */
    private var added = 0

    @Volatile
    var enabled = false
        set(value) {
            field = value
            if (!value) times.clear()
        }

    fun add(timeUs: Long) {
        if (!enabled) return
        times.add(timeUs)
        // Nothing trims them while the player doesn't show frames; keep a bound all the same. The
        // set counts itself by walking, so only now and then.
        if (++added % CHECK_EVERY == 0) {
            var over = times.size - MAX_TIMES
            while (over-- > 0) times.pollFirst() ?: break
        }
    }

    /** The first frame after `timeUs`, or null if none is read yet. */
    fun after(timeUs: Long): Long? = times.higher(timeUs)

    /** Forgets the frames before `timeUs`. */
    fun trim(timeUs: Long) = times.headSet(timeUs).clear()

    fun clear() = times.clear()

    private companion object {
        /** About 20 minutes of 24 fps video. */
        const val MAX_TIMES = 30_000
        const val CHECK_EVERY = 1024
    }
}
