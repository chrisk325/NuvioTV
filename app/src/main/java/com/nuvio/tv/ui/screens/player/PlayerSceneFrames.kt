package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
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
import kotlin.math.roundToInt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/** Wide enough for small faces; the server finds nobody else in a larger picture. */
private const val SCENE_FRAME_WIDTH_PX = 1600

private const val SCENE_FRAME_JPEG_QUALITY = 85

private const val LOG_TAG = "Player/SceneCast"

/**
 * Pictures of the paused video. The paused one is read off the player's own video surface, so neither
 * the controls nor the pause screen can be in it. The ones around it come from opening the stream
 * once more, as the seek preview does; [streamUrl] is null when that is not wanted.
 */
internal class PlayerSceneFrames(
    private val videoSurface: View?,
    private val streamUrl: String?,
    private val headers: Map<String, String>
) : SceneFrames {
    private var source: SeekPreviewFrameSource? = null
    private var opened = false

    /** The picture on screen, or null when the surface cannot be read (protected or tunneled video). */
    suspend fun onScreen(): SceneFrame? = try {
        videoSurface?.captureVideoJpeg()?.let { SceneFrame(it, exact = true) }
    } catch (error: CancellationException) {
        throw error
    } catch (error: Throwable) {
        InAppLogger.warn(LOG_TAG, "frame capture failed: ${InAppLogger.throwableSummary(error)}")
        null
    }

    override suspend fun near(positionMs: Long): SceneFrame? = withContext(Dispatchers.IO) {
        try {
            if (!opened) {
                opened = true
                source = streamUrl?.let { openSeekPreviewFrameSource(it, headers) }
            }
            source?.frameAt(positionMs, SCENE_FRAME_WIDTH_PX)?.asAndroidBitmap()?.toJpeg()
                ?.let { SceneFrame(it, exact = false) }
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

private suspend fun View.captureVideoJpeg(): ByteArray? {
    val bitmap = withContext(Dispatchers.Main) {
        if (width <= 0 || height <= 0) return@withContext null
        val targetHeight = (SCENE_FRAME_WIDTH_PX * height / width.toFloat()).roundToInt().coerceAtLeast(1)
        when (val surface = this@captureVideoJpeg) {
            is SurfaceView -> {
                val target = Bitmap.createBitmap(SCENE_FRAME_WIDTH_PX, targetHeight, Bitmap.Config.ARGB_8888)
                target.takeIf { surface.copyInto(it) }
            }
            is TextureView -> if (surface.isAvailable) surface.getBitmap(SCENE_FRAME_WIDTH_PX, targetHeight) else null
            else -> null
        }
    } ?: return null
    return withContext(Dispatchers.Default) {
        try {
            if (bitmap.isBlank()) null else bitmap.toJpeg()
        } finally {
            bitmap.recycle()
        }
    }
}

private suspend fun SurfaceView.copyInto(target: Bitmap): Boolean {
    if (holder.surface?.isValid != true) return false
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
