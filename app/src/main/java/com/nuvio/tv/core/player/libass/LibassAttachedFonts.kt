package com.nuvio.tv.core.player.libass

import android.net.Uri
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.nuvio.tv.libass.media.AssHandler
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.atomic.AtomicInteger

/** Which Matroska attachments are fonts libass can use. */
internal object LibassFontFiles {
    private val extensions = setOf("ttf", "otf", "ttc", "otc", "woff", "woff2", "pfb", "pfa")

    /**
     * The most one attached font may hold. CJK faces that fansub releases attach run past 16 MB,
     * which nuvio-libass's own limit dropped, so libass drew those lines in the system fallback.
     */
    const val MAX_FONT_BYTES = 64 shl 20

    /**
     * The most a file's attached fonts may hold together. Typeset releases attach 30-100+ MB of
     * fonts; nuvio-libass stopped at 32 MB, so every font after that was skipped and its lines
     * fell back to Roboto while the earlier ones rendered right. libass copies each font once.
     */
    const val MAX_TOTAL_FONT_BYTES = 256L shl 20

    /**
     * Whether an attachment that [isFont] doesn't recognise could still be one: muxers also store
     * fonts with no type, a generic binary type, or an odd one (`application/x-font`), under a
     * name with no font extension. Pictures and text are never fonts. Such an attachment is read
     * and kept only if [looksLikeFont].
     */
    fun mayBeFont(name: String?, mime: String?): Boolean {
        val type = mime?.lowercase()?.trim().orEmpty()
        if (type.startsWith("image/") || type.startsWith("text/") || type.startsWith("video/") ||
            type.startsWith("audio/")
        ) return false
        val extension = name?.substringAfterLast('.', "")?.lowercase().orEmpty()
        if (extension in nonFontExtensions) return false
        return type.isEmpty() || type == "application/octet-stream" || type == "binary/octet-stream" ||
            type == "application/binary" || type.startsWith("application/x-")
    }

    private val nonFontExtensions = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "txt", "nfo", "xml", "json", "ass", "ssa", "srt",
        "md5", "sfv", "pdf", "zip", "7z", "rar",
    )

    /** Whether [data] starts as a font file FreeType reads: TrueType, OpenType, a collection, WOFF/WOFF2 or Type 1. */
    fun looksLikeFont(data: ByteArray): Boolean {
        if (data.size < 4) return false
        val tag = ((data[0].toInt() and 0xFF) shl 24) or ((data[1].toInt() and 0xFF) shl 16) or
            ((data[2].toInt() and 0xFF) shl 8) or (data[3].toInt() and 0xFF)
        return when (tag) {
            0x00010000, // TrueType outlines
            0x4F54544F, // "OTTO": OpenType with CFF outlines
            0x74727565, // "true": Apple TrueType
            0x74797031, // "typ1"
            0x74746366, // "ttcf": TrueType/OpenType collection
            0x774F4646, // "wOFF"
            0x774F4632, // "wOF2"
            -> true
            else -> {
                // Type 1: PFB starts 0x80 0x01, PFA with "%!PS-AdobeFont" or "%!FontType1".
                (data[0].toInt() and 0xFF) == 0x80 && data[1].toInt() == 0x01 ||
                    data.size >= 11 && String(data, 0, 11, Charsets.US_ASCII).let {
                        it.startsWith("%!PS-AdobeF") || it.startsWith("%!FontType1")
                    }
            }
        }
    }

    /**
     * Any type that names a font (`font/ttf`, `font/collection`, `application/x-truetype-font`,
     * `application/vnd.ms-opentype`, `application/x-font-otf`, ...), or a font's file extension, as
     * muxers also store fonts as `application/octet-stream`.
     */
    fun isFont(name: String?, mime: String?): Boolean {
        val type = mime?.lowercase()
        if (type != null && ("font" in type || "truetype" in type || "opentype" in type || "sfnt" in type)) return true
        val extension = name?.substringAfterLast('.', "")?.lowercase() ?: return false
        return extension in extensions
    }
}

/**
 * Lets libass pick fonts again. libass keeps the face it chose for each font name, so a font added
 * after a line has rendered (fonts read from the end of the file, or reached after the first
 * cluster) would otherwise never replace the fallback it got. Runs under the renderer's lock.
 */
internal object LibassFontReload {
    private val generation = AtomicInteger()

    /** Changes on each reload, so an overlay that renders ahead knows what it rendered is stale. */
    val fontGeneration: Int get() = generation.get()

    fun reload(assHandler: AssHandler) {
        if (!AssGpuBlendNative.loaded) return
        val render = assHandler.render ?: return
        val access = LibassAccess.instance ?: return
        val lock = access.lock(render)
        lock.lock()
        try {
            if (render.released) return
            val nativeRender = access.nativeRender(render)
            if (nativeRender == 0L) return
            if (AssGpuBlendNative.reloadFonts(nativeRender)) generation.incrementAndGet()
        } finally {
            lock.unlock()
        }
    }
}

/**
 * The fonts a Matroska file attaches where the extractor doesn't reach them in order: after the
 * Clusters, as `mkvpropedit` appends them, which only the SeekHead points to. They're read on a
 * connection of their own, so the picture doesn't wait behind them, and handed to libass, which
 * then picks its fonts again. A large set waits for playback to start, so it doesn't take the link
 * from the first frames.
 *
 * One per player: [reset] at each new media item, as the AssHandler clears its fonts then.
 */
@OptIn(UnstableApi::class)
internal class LibassFontSession(
    private val assHandler: AssHandler,
    private val dataSourceFactory: DataSource.Factory
) {
    @Volatile
    var firstFrameShown = false

    @Volatile
    private var generation = 0

    private val claimed = HashSet<String>()

    /** A new media item: loads in flight stop, and its files' fonts may be read again. */
    @Synchronized
    fun reset() {
        generation++
        claimed.clear()
        firstFrameShown = false
    }

    /**
     * Reads the Attachments element at `position` of `uri`, unless this media item's fonts from
     * there are read already (an extractor made again after a load error asks again).
     */
    fun fetch(uri: Uri, position: Long) {
        val started: Int
        synchronized(this) {
            if (!claimed.add("$uri@$position")) return
            started = generation
        }
        Thread({ load(uri, position, started) }, TAG).apply { isDaemon = true }.start()
    }

    private fun current(started: Int) = generation == started

    private fun load(uri: Uri, position: Long, started: Int) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
        try {
            val content = read(uri, position, HEADER_BYTES) { input ->
                if (input.id() != ID_ATTACHMENTS) return@read null
                val size = input.size()
                input.at until input.at + size
            } ?: run {
                Log.w(TAG, "no Attachments element at $position")
                return
            }
            val bytes = content.last + 1 - content.first
            // No connection stays open meanwhile, which the server would fill.
            while (bytes > SMALL_FONTS_BYTES && !firstFrameShown) {
                if (!current(started)) return
                Thread.sleep(WAIT_MS)
            }
            if (!current(started)) return
            var added = 0
            read(uri, content.first, bytes) { input ->
                while (input.at <= content.last && current(started)) {
                    val id = input.id()
                    val size = input.size()
                    if (id == ID_ATTACHED_FILE) {
                        if (attachedFile(input, input.at + size, started)) added++
                    } else {
                        input.skip(size)
                    }
                }
            }
            if (added == 0 || !current(started)) return
            LibassFontReload.reload(assHandler)
            Log.i(TAG, "added $added fonts from the end of the file ($bytes bytes)")
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: Exception) {
            if (current(started)) Log.w(TAG, "couldn't read the attached fonts", e)
        }
    }

    /** Hands the attachment to libass if it's a font; true when it was. */
    private fun attachedFile(input: Input, end: Long, started: Int): Boolean {
        var name: String? = null
        var mime: String? = null
        var data: ByteArray? = null
        while (input.at < end) {
            val id = input.id()
            val size = input.size()
            when (id) {
                ID_FILE_NAME -> name = input.text(size)
                ID_FILE_MIME_TYPE -> mime = input.text(size)
                // Read only once it's known to be a font; the name and type come first.
                // Read only once it's known to be a font, or may be one; the name and type come first.
                ID_FILE_DATA -> {
                    val wanted = data == null && size <= MAX_FONT_BYTES
                    if (wanted && LibassFontFiles.isFont(name, mime)) {
                        data = input.bytes(size)
                    } else if (wanted && LibassFontFiles.mayBeFont(name, mime)) {
                        data = input.bytes(size).takeIf(LibassFontFiles::looksLikeFont)
                    } else {
                        input.skip(size)
                    }
                }
                else -> input.skip(size)
            }
        }
        val font = data ?: return false
        if (!current(started)) return false
        assHandler.addFont(name ?: "attachment", font)
        return true
    }

    private fun <T> read(uri: Uri, position: Long, length: Long, block: (Input) -> T): T {
        val source = dataSourceFactory.createDataSource()
        try {
            source.open(DataSpec.Builder().setUri(uri).setPosition(position).setLength(length).build())
            return block(Input(source, position))
        } finally {
            runCatching { source.close() }
        }
    }

    /** EBML read in order off the connection. */
    private class Input(private val source: DataSource, var at: Long) {
        private val buffer = ByteArray(64 * 1024)
        private var filled = 0
        private var next = 0

        fun id(): Int = vint(keepMarker = true).let { if (it > Int.MAX_VALUE) -1 else it.toInt() }

        fun size(): Long = vint(keepMarker = false).also {
            if (it == UNKNOWN_SIZE) throw IOException("an attachment of unknown size")
        }

        fun text(size: Long) = String(bytes(size), Charsets.UTF_8).trimEnd('\u0000')

        fun bytes(size: Long): ByteArray {
            if (size > MAX_FONT_BYTES) throw IOException("an attachment too large to hold: $size bytes")
            val out = ByteArray(size.toInt())
            var copied = 0
            while (copied < out.size) {
                if (next == filled) fill()
                val n = minOf(out.size - copied, filled - next)
                System.arraycopy(buffer, next, out, copied, n)
                copied += n
                next += n
                at += n
            }
            return out
        }

        fun skip(size: Long) {
            var left = size
            while (left > 0) {
                if (next == filled) fill()
                val n = minOf(left, (filled - next).toLong()).toInt()
                next += n
                at += n
                left -= n
            }
        }

        private fun byte(): Int {
            if (next == filled) fill()
            at++
            return buffer[next++].toInt() and 0xFF
        }

        private fun vint(keepMarker: Boolean): Long {
            val first = byte()
            var length = 0
            for (i in 0 until 8) {
                if (first and (0x80 ushr i) != 0) {
                    length = i + 1
                    break
                }
            }
            if (length == 0) throw IOException("not a Matroska number")
            var value = (if (keepMarker) first else first and (0xFF ushr length)).toLong()
            repeat(length - 1) { value = (value shl 8) or byte().toLong() }
            if (!keepMarker && value == (1L shl (7 * length)) - 1) return UNKNOWN_SIZE
            return value
        }

        private fun fill() {
            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
            val n = source.read(buffer, 0, buffer.size)
            if (n == C.RESULT_END_OF_INPUT) throw EOFException()
            filled = n
            next = 0
        }
    }

    companion object {
        private const val TAG = "LibassAttachedFonts"

        const val ID_ATTACHMENTS = 0x1941A469
        private const val ID_ATTACHED_FILE = 0x61A7
        private const val ID_FILE_NAME = 0x466E
        private const val ID_FILE_MIME_TYPE = 0x4660
        private const val ID_FILE_DATA = 0x465C

        /** An element's id and size. */
        private const val HEADER_BYTES = 12L
        private const val UNKNOWN_SIZE = -1L

        /** Fonts read at once; a larger set waits for the first frame. */
        private const val SMALL_FONTS_BYTES = 8L shl 20
        private const val MAX_FONT_BYTES = LibassFontFiles.MAX_FONT_BYTES.toLong()
        private const val WAIT_MS = 250L
    }
}
