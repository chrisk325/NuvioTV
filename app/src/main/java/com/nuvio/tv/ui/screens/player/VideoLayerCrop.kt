package com.nuvio.tv.ui.screens.player

import android.graphics.Canvas
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.util.Log
import android.view.Surface
import android.view.SurfaceControl
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.annotation.RequiresApi
import androidx.annotation.VisibleForTesting
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.nuvio.tv.R
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.math.ceil
import kotlin.math.roundToInt

private const val TAG = "VideoLayerCrop"

/** Below Android 12 the app cannot place a layer of its own for the zoom; see [VideoLayerCrop]. */
internal fun videoLayerCropSupported(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S

/**
 * Where the zoom layer goes, in the SurfaceView's coordinates: [crop] is the part of the
 * [width] x [height] video layer that stays visible, and [destination] the rectangle given to
 * [SurfaceControl.Transaction.setGeometry] so that the crop lands on screen at
 * `fraction * size`, centred.
 *
 * setGeometry crops in the layer's own space and puts the layer's origin, not the crop's, at
 * `destination.left/top` (Android 11 and 12 SurfaceComposerClient), so the destination is the
 * whole scaled layer and can start off the SurfaceView; only the crop is ever shown.
 */
@VisibleForTesting
internal data class VideoLayerGeometry(val crop: LayerRect, val destination: LayerRect)

/** A rectangle of whole pixels, kept apart from [Rect] so the geometry runs in plain JVM tests. */
internal data class LayerRect(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    fun toRect(): Rect = Rect(left, top, right, bottom)
}

@VisibleForTesting
internal fun videoLayerGeometry(width: Int, height: Int, fraction: AspectScale): VideoLayerGeometry? {
    if (width <= 0 || height <= 0) return null
    val scaleX = fraction.scaleX.takeIf { it.isFinite() && it > 0f } ?: return null
    val scaleY = fraction.scaleY.takeIf { it.isFinite() && it > 0f } ?: return null
    val left = (width - width * scaleX) / 2f
    val top = (height - height * scaleY) / 2f
    // Layer x maps to left + scaleX * x; keep only the x that land inside 0..width, rounding inwards.
    val cropLeft = if (scaleX > 1f) ceil(-left / scaleX).toInt().coerceIn(0, (width - 1) / 2) else 0
    val cropTop = if (scaleY > 1f) ceil(-top / scaleY).toInt().coerceIn(0, (height - 1) / 2) else 0
    val crop = LayerRect(cropLeft, cropTop, width - cropLeft, height - cropTop)
    val destination = LayerRect(
        left.roundToInt(),
        top.roundToInt(),
        (left + crop.width * scaleX).roundToInt(),
        (top + crop.height * scaleY).roundToInt()
    )
    return VideoLayerGeometry(crop, destination)
}

/**
 * Sends ExoPlayer's video into layers of its own under the [SurfaceView] and zooms it there, in the
 * compositor, so the zoomed picture never reaches outside the SurfaceView. Projectors whose keystone
 * correction misplaces a video surface larger than the screen then keep the picture where it
 * belongs, and the decoder's frames go to the display as they are, so HDR survives.
 *
 * Layers: the SurfaceView's layer > [zoomLayer] > [videoLayer].
 *  - [videoLayer] takes the decoder's buffers, scaled to the SurfaceView's size.
 *  - [zoomLayer] never gets a buffer and carries the zoom: scale, position and crop. On Android 12
 *    a layer with a buffer queue takes its position and scale from the queue and ignores the
 *    app's, so the zoom has to sit on a parent.
 * While attached, the SurfaceView's own surface gets no frames and stays empty, so nothing stale
 * shows around a picture smaller than the screen.
 */
@RequiresApi(Build.VERSION_CODES.S)
internal class VideoLayerCrop(
    val player: ExoPlayer,
    private val surfaceView: SurfaceView
) : SurfaceHolder.Callback {
    private var zoomLayer: SurfaceControl? = null
    private var videoLayer: SurfaceControl? = null
    private var videoSurface: Surface? = null
    private var videoHolder: LayerSurfaceHolder? = null
    private var fraction = AspectScale(scaleX = 1f, scaleY = 1f)
    private var layerWidth = 0
    private var layerHeight = 0
    private var released = false

    init {
        surfaceView.holder.addCallback(this)
        if (surfaceView.holder.surface?.isValid == true) attach()
    }

    /** The decoder draws into this object's layers now. */
    val isAttached: Boolean get() = videoSurface != null

    /** What the decoder draws into, to read the picture from: the SurfaceView's own surface has none. */
    val attachedSurface: Surface? get() = videoSurface

    fun isFor(player: ExoPlayer, surfaceView: SurfaceView): Boolean =
        this.player === player && this.surfaceView === surfaceView

    fun setVideoFraction(value: AspectScale) {
        if (value == fraction) return
        fraction = value
        applyGeometry()
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        attach()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        if (videoSurface == null) attach() else applyGeometry()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        // The parent layer goes; take the decoder off first, the way ExoPlayer does for its own surface.
        detach(givePlayerBackItsView = false)
    }

    /**
     * Removes the layers. With [givePlayerBackItsView] the player draws into the SurfaceView again;
     * leave it out when the caller is about to give the player another output itself.
     */
    fun release(givePlayerBackItsView: Boolean) {
        if (released) return
        released = true
        surfaceView.holder.removeCallback(this)
        detach(givePlayerBackItsView)
    }

    private fun attach() {
        if (released || videoSurface != null) return
        val parent = surfaceView.surfaceControl ?: return
        val width = surfaceView.width
        val height = surfaceView.height
        if (width <= 0 || height <= 0) return
        val created = runCatching {
            val zoom = SurfaceControl.Builder()
                .setName("NuvioVideoZoom")
                .setParent(parent)
                .build()
            val video = SurfaceControl.Builder()
                .setName("NuvioVideo")
                .setParent(zoom)
                .setBufferSize(width, height)
                .build()
            zoom to video
        }.onFailure { Log.w(TAG, "could not create the video layers", it) }.getOrNull() ?: return
        val (zoom, video) = created
        zoomLayer = zoom
        videoLayer = video
        layerWidth = width
        layerHeight = height
        SurfaceControl.Transaction().use { transaction ->
            transaction
                // Above the SurfaceView's own buffer layer, which is another child of its layer.
                .setLayer(zoom, 1)
                .setVisibility(zoom, true)
                .setVisibility(video, true)
            putGeometry(transaction)
            transaction.apply()
        }
        val surface = Surface(video)
        val holder = LayerSurfaceHolder(surface, width, height)
        videoSurface = surface
        videoHolder = holder
        // Through a holder, so the player learns the surface's size: video effects draw at it.
        player.setVideoSurfaceHolder(holder)
        Log.i(TAG, "attached ${width}x$height fraction=$fraction")
    }

    private fun applyGeometry() {
        if (zoomLayer == null) return
        SurfaceControl.Transaction().use { transaction ->
            putGeometry(transaction)
            transaction.apply()
        }
    }

    private fun putGeometry(transaction: SurfaceControl.Transaction) {
        val zoom = zoomLayer ?: return
        val video = videoLayer ?: return
        val width = surfaceView.width
        val height = surfaceView.height
        if (width <= 0 || height <= 0) return
        if (width != layerWidth || height != layerHeight) {
            layerWidth = width
            layerHeight = height
            transaction.setBufferSize(video, width, height)
            videoHolder?.resize(width, height)
        }
        val geometry = videoLayerGeometry(width, height, fraction) ?: return
        @Suppress("DEPRECATION")
        transaction.setGeometry(zoom, geometry.crop.toRect(), geometry.destination.toRect(), Surface.ROTATION_0)
    }

    private fun detach(givePlayerBackItsView: Boolean) {
        val surface = videoSurface
        val holder = videoHolder
        videoSurface = null
        videoHolder = null
        if (holder != null) {
            runCatching {
                if (givePlayerBackItsView) {
                    player.setVideoSurfaceView(surfaceView)
                } else {
                    player.clearVideoSurfaceHolder(holder)
                }
            }.onFailure { Log.w(TAG, "could not move the player off the video layers", it) }
        }
        val zoom = zoomLayer
        val video = videoLayer
        zoomLayer = null
        videoLayer = null
        if (zoom != null) {
            runCatching {
                SurfaceControl.Transaction().use { it.reparent(zoom, null).apply() }
            }
            zoom.release()
        }
        video?.release()
        surface?.release()
        if (surface != null) Log.i(TAG, "detached")
    }
}

internal fun PlayerView.videoLayerCrop(): VideoLayerCrop? =
    getTag(R.id.player_view_video_layer_crop_tag) as? VideoLayerCrop

/** The layer crop for [player] on this view's SurfaceView, made on first use; null where it can't be. */
internal fun PlayerView.obtainVideoLayerCrop(player: ExoPlayer): VideoLayerCrop? {
    if (!videoLayerCropSupported()) return null
    val surfaceView = videoSurfaceView as? SurfaceView ?: return null
    videoLayerCrop()?.let { existing ->
        if (existing.isFor(player, surfaceView)) return existing
        releaseVideoLayerCrop(givePlayerBackItsView = existing.player === this.player)
    }
    return VideoLayerCrop(player, surfaceView).also {
        setTag(R.id.player_view_video_layer_crop_tag, it)
    }
}

internal fun PlayerView.releaseVideoLayerCrop(givePlayerBackItsView: Boolean = true) {
    val crop = videoLayerCrop() ?: return
    setTag(R.id.player_view_video_layer_crop_tag, null)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        crop.release(givePlayerBackItsView)
    }
}

/**
 * Hands the video layer's [Surface] to ExoPlayer with its size. Given a bare Surface the player
 * cannot know the size, and Media3's video effects (libass drawn into the video) need it.
 */
private class LayerSurfaceHolder(
    private val surface: Surface,
    width: Int,
    height: Int
) : SurfaceHolder {
    private val callbacks = CopyOnWriteArrayList<SurfaceHolder.Callback>()
    private val frame = Rect(0, 0, width, height)

    fun resize(width: Int, height: Int) {
        frame.set(0, 0, width, height)
        callbacks.forEach { it.surfaceChanged(this, PixelFormat.RGBA_8888, width, height) }
    }

    override fun addCallback(callback: SurfaceHolder.Callback) {
        callbacks.addIfAbsent(callback)
    }

    override fun removeCallback(callback: SurfaceHolder.Callback) {
        callbacks.remove(callback)
    }

    override fun isCreating(): Boolean = false

    @Deprecated("Deprecated in Java")
    override fun setType(type: Int) = Unit

    override fun setFixedSize(width: Int, height: Int) = Unit

    override fun setSizeFromLayout() = Unit

    override fun setFormat(format: Int) = Unit

    override fun setKeepScreenOn(screenOn: Boolean) = Unit

    override fun lockCanvas(): Canvas? = null

    override fun lockCanvas(dirty: Rect?): Canvas? = null

    override fun unlockCanvasAndPost(canvas: Canvas) = Unit

    override fun getSurfaceFrame(): Rect = Rect(frame)

    override fun getSurface(): Surface = surface
}
