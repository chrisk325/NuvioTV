package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.Surface
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import androidx.compose.ui.graphics.asAndroidBitmap
import com.nuvio.tv.core.aiometadata.InAppLogger
import com.nuvio.tv.core.xray.SceneFrame
import com.nuvio.tv.core.xray.SceneFrames
import com.nuvio.tv.ui.screens.player.seekpreview.SeekPreviewFrameSource
import com.nuvio.tv.ui.screens.player.seekpreview.openSeekPreviewFrameSource
import java.io.ByteArrayOutputStream
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val SCENE_FRAME_JPEG_QUALITY = 80

/** From how close to the pause a picture is the one on screen. */
private const val ON_SCREEN_REACH_MS = 100L

/** How far the player's position may be from the pause for the picture on screen to still be the paused one. */
private const val SAME_PLACE_REACH_MS = 500L

/** How long a seek may take before the picture is taken from the stream instead. */
private const val PICTURE_WAIT_MS = 10_000L
private const val PICTURE_POLL_MS = 100L

private const val LOG_TAG = "Player/SceneCast"

/** The player whose video is on screen. */
internal interface ScenePicture {
    /** Where the player is, or null when it has nothing on screen. */
    val positionMs: Long?

    /** False while the player seeks or loads: it already tells the new position, over the old picture. */
    val isUp: Boolean

    /** The video alone as a JPEG [widthPx] wide, or null when it cannot be read. */
    suspend fun jpeg(widthPx: Int): ByteArray?
}

/**
 * What [player] shows, once that is the picture of [pausedAtMs]. Null when the player is somewhere else, or went
 * there in the meantime: a picture of another moment is worse than none.
 */
internal suspend fun pausedPicture(player: ScenePicture, pausedAtMs: Long, widthPx: Int): ByteArray? {
    fun isThere() = player.positionMs?.let { abs(it - pausedAtMs) <= SAME_PLACE_REACH_MS } == true
    withTimeoutOrNull(PICTURE_WAIT_MS) {
        while (isThere() && !player.isUp) delay(PICTURE_POLL_MS)
    }
    if (!isThere() || !player.isUp) return null
    return player.jpeg(widthPx)?.takeIf { isThere() && player.isUp }
}

/**
 * Pictures of the video paused at [pausedAtMs]. The paused one is read off the player's own video surface, so neither
 * the controls nor the pause screen can be in it. The ones around it come from opening the stream
 * once more, as the seek preview does; [streamUrl] is null when that is not wanted.
 */
internal class PlayerSceneFrames(
    private val player: ScenePicture,
    private val streamUrl: String?,
    private val headers: Map<String, String>,
    private val pausedAtMs: Long
) : SceneFrames {
    private var source: SeekPreviewFrameSource? = null
    private var opened = false

    override suspend fun at(positionMs: Long, widthPx: Int): SceneFrame? {
        val onScreen = if (abs(positionMs - pausedAtMs) <= ON_SCREEN_REACH_MS) onScreen(widthPx) else null
        val frame = onScreen ?: fromStream(positionMs, widthPx)
        val from = if (onScreen != null) "the screen" else "the stream"
        InAppLogger.info(
            LOG_TAG,
            if (frame == null) "no picture of $positionMs ms"
            else "picture of $positionMs ms from $from: ${frame.atMs} ms, ${frame.jpeg.size / 1024} KB"
        )
        return frame
    }

    /** The picture on screen, or null when it cannot be read (protected or tunneled video) or is not the paused one. */
    private suspend fun onScreen(widthPx: Int): SceneFrame? = try {
        // The player is only to be asked on the main thread.
        withContext(Dispatchers.Main) { pausedPicture(player, pausedAtMs, widthPx) }?.let { SceneFrame(it, pausedAtMs) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        InAppLogger.warn(LOG_TAG, "frame capture failed: ${InAppLogger.throwableSummary(error)}")
        null
    }

    private suspend fun fromStream(positionMs: Long, widthPx: Int): SceneFrame? = withContext(Dispatchers.IO) {
        try {
            if (!opened) {
                opened = true
                source = streamUrl?.let { openSeekPreviewFrameSource(it, headers) }
            }
            source?.let { opened ->
                opened.frameAt(positionMs, widthPx)?.asAndroidBitmap()?.toJpeg()
                    ?.let { SceneFrame(it, opened.lastFramePositionMs?.coerceAtLeast(0L) ?: positionMs) }
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.info(LOG_TAG, "no picture from the stream: ${error::class.simpleName}")
            null
        }
    }

    /** Lets go of the second connection. */
    suspend fun close() = withContext(NonCancellable + Dispatchers.IO) {
        runCatching { source?.close() }
        source = null
    }
}

/** What this video view shows. */
internal suspend fun View.captureVideoJpeg(widthPx: Int): ByteArray? {
    if (width <= 0 || height <= 0) return null
    val aspect = width / height.toFloat()
    return when (this) {
        is SurfaceView -> holder.surface?.captureVideoJpeg(widthPx, aspect)
        is TextureView -> if (isAvailable) getBitmap(widthPx, heightFor(widthPx, aspect))?.toVideoJpeg() else null
        else -> null
    }
}

/** What was last drawn into this surface, in the shape the video is shown in. */
internal suspend fun Surface.captureVideoJpeg(widthPx: Int, aspect: Float): ByteArray? {
    if (!isValid || !(aspect > 0f)) return null
    val target = Bitmap.createBitmap(widthPx, heightFor(widthPx, aspect), Bitmap.Config.ARGB_8888)
    return if (copyInto(target)) target.toVideoJpeg() else null
}

private fun heightFor(widthPx: Int, aspect: Float): Int = (widthPx / aspect).roundToInt().coerceAtLeast(1)

private suspend fun Bitmap.toVideoJpeg(): ByteArray? = withContext(Dispatchers.Default) {
    try {
        if (isBlank()) null else toJpeg()
    } finally {
        recycle()
    }
}

private suspend fun Surface.copyInto(target: Bitmap): Boolean {
    return suspendCancellableCoroutine { continuation ->
        val requested = runCatching {
            PixelCopy.request(
                this,
                target,
                { result -> if (continuation.isActive) continuation.resume(result == PixelCopy.SUCCESS) },
                Handler(Looper.getMainLooper())
            )
        }.isSuccess
        if (!requested && continuation.isActive) continuation.resume(false)
    }
}

/** True when every sampled pixel is pure black: the copy of a protected surface, not a picture. */
private fun Bitmap.isBlank(): Boolean {
    val stepX = (width / 12).coerceAtLeast(1)
    val stepY = (height / 12).coerceAtLeast(1)
    for (y in stepY / 2 until height step stepY) {
        for (x in stepX / 2 until width step stepX) {
            if (getPixel(x, y) and 0x00FFFFFF != 0) return false
        }
    }
    return true
}

private fun Bitmap.toJpeg(): ByteArray? {
    val out = ByteArrayOutputStream()
    return if (compress(Bitmap.CompressFormat.JPEG, SCENE_FRAME_JPEG_QUALITY, out)) out.toByteArray() else null
}
