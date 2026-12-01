package com.nuvio.tv.core.player.libass

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import android.os.SystemClock
import android.system.Os
import android.util.Log
import com.nuvio.tv.libass.Ass
import com.nuvio.tv.libass.media.AssHandlerConfig
import java.io.File

/**
 * libass's caches, kept warm across playbacks.
 *
 * **Font cache on disk.** nuvio-libass's `nativeAssRenderInit` writes its fontconfig setup to
 * `$TMPDIR/fonts.conf` (the system font dirs, the `sans-serif` → Roboto/Noto Sans/Droid Sans
 * fallback) with `<cachedir>$TMPDIR/fontconfig</cachedir>`, then builds the font list. Without
 * `TMPDIR` it uses `/data/local/tmp`, which an app can't write: the config isn't written, so
 * fontconfig falls back to its built-in config (no `sans-serif` alias) and an unwritable cache
 * dir, and every renderer (every playback) scans every font in /system/fonts again. On a TV box
 * that is hundreds of files, with CJK collections of tens of MB, before the first subtitle shows.
 * Android sets `TMPDIR` to the app's cache dir only from a later release, so older boxes, the
 * slow ones, have none. [ensureTempDir] sets it where it's missing or unwritable, and the cache
 * then persists across playbacks and launches (fontconfig revalidates it against the font dirs'
 * mtimes, so a system update that changes fonts rebuilds it).
 *
 * **Warm-up.** [warmUpInBackground] builds that cache once, in the background, when it isn't there
 * yet (first launch, cleared cache), so the first playback doesn't pay for the scan.
 *
 * **Cache limits.** [handlerConfig] sizes libass's glyph and bitmap caches for the device: the
 * Laskco fork trims entries no frame used for ~5 s down to a warm floor, so the limit matters on
 * dense typesetting, where a working set above it re-rasterizes every frame. Bigger devices keep
 * more of it (repeated OP/ED signs, karaoke); 1 GB-class devices keep less, so libass's native
 * memory doesn't push the app towards the low-memory killer.
 */
object LibassCaches {
    private const val TAG = "LibassCaches"

    /** Delay before the warm-up, so it doesn't compete with app start. */
    private const val WARM_UP_DELAY_MS = 6_000L

    @Volatile
    private var warmUpStarted = false

    /**
     * Points `TMPDIR` at the app's cache dir if it's unset, empty or unwritable. Call once, early in
     * Application.onCreate, before any libass renderer exists: setenv is not safe while other
     * threads read the environment.
     */
    fun ensureTempDir(context: Context) {
        try {
            val current = Os.getenv("TMPDIR")
            if (!current.isNullOrEmpty() && File(current).let { it.isDirectory && it.canWrite() }) return
            val cacheDir = context.cacheDir ?: return
            if (!cacheDir.isDirectory && !cacheDir.mkdirs()) return
            Os.setenv("TMPDIR", cacheDir.absolutePath, true)
            Log.i(TAG, "TMPDIR was ${current ?: "unset"}; set to the cache dir for libass's font cache")
        } catch (t: Throwable) {
            Log.w(TAG, "could not set TMPDIR; libass will rescan system fonts on each playback", t)
        }
    }

    /** True when fontconfig has written a cache file under `$TMPDIR/fontconfig`. */
    private fun fontCacheExists(): Boolean {
        val tmp = Os.getenv("TMPDIR")?.takeIf { it.isNotEmpty() } ?: return false
        return File(tmp, "fontconfig").listFiles()?.any { it.isFile && it.name.contains(".cache-") } == true
    }

    /**
     * Builds libass's font cache on a background thread, once per process, if there's none yet:
     * creates a libass library and renderer (which scans the system fonts and writes the cache) and
     * releases them. A playback starting meanwhile is safe: each renderer has its own fontconfig
     * setup, and fontconfig writes its cache files atomically.
     */
    fun warmUpInBackground(context: Context) {
        if (warmUpStarted) return
        warmUpStarted = true
        val appContext = context.applicationContext
        Thread({
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                Thread.sleep(WARM_UP_DELAY_MS)
                if (fontCacheExists()) return@Thread
                // Without a writable TMPDIR the cache can't be written: warming would be wasted.
                val tmp = Os.getenv("TMPDIR")
                if (tmp.isNullOrEmpty() || !File(tmp).canWrite()) return@Thread
                val start = SystemClock.elapsedRealtime()
                val ass = Ass()
                try {
                    ass.createRender().release()
                } finally {
                    ass.release()
                }
                Log.i(
                    TAG,
                    "font cache built in ${SystemClock.elapsedRealtime() - start} ms " +
                        "(cached=${fontCacheExists()}, ${appContext.packageName})"
                )
            } catch (_: InterruptedException) {
                Thread.currentThread().interrupt()
            } catch (t: Throwable) {
                // libasskt missing or failing: playback creates its renderer as before.
                Log.w(TAG, "font cache warm-up failed", t)
            }
        }, "LibassFontCacheWarmUp").apply { isDaemon = true }.start()
    }

    /** Glyph count and bitmap cache size (MB) for libass, by the device's RAM. */
    internal data class Limits(val glyphs: Int, val bitmapMb: Int)

    internal fun limitsFor(totalRamBytes: Long, lowRamDevice: Boolean): Limits {
        val gb = totalRamBytes / GIB
        return when {
            lowRamDevice || (totalRamBytes > 0 && gb < 1.5) -> Limits(glyphs = 10_000, bitmapMb = 64)
            // Unknown RAM keeps nuvio-libass's own defaults.
            totalRamBytes <= 0 || gb < 3.0 -> Limits(glyphs = 10_000, bitmapMb = 128)
            gb < 5.0 -> Limits(glyphs = 20_000, bitmapMb = 192)
            else -> Limits(glyphs = 20_000, bitmapMb = 256)
        }
    }

    private const val GIB = 1024.0 * 1024.0 * 1024.0

    /** The AssHandler config for this device: libass's cache limits sized by [limitsFor]. */
    fun handlerConfig(context: Context, useCpuBlend: Boolean): AssHandlerConfig {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val info = ActivityManager.MemoryInfo()
        val total = try {
            am?.getMemoryInfo(info)
            info.totalMem
        } catch (_: Throwable) {
            0L
        }
        val limits = limitsFor(total, am?.isLowRamDevice == true)
        return AssHandlerConfig(
            glyphSize = limits.glyphs,
            cacheSize = limits.bitmapMb,
            useCpuBlend = useCpuBlend
        )
    }
}
