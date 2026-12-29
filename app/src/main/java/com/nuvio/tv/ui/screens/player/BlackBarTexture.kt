package com.nuvio.tv.ui.screens.player

import android.graphics.SurfaceTexture
import android.util.Log
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.nuvio.tv.R

private const val TAG = "BlackBarTexture"
/** Lets the first frame reach the screen before the view behind it goes. */
private const val FIRST_FRAME_SETTLE_MS = 60L
/** The old picture goes after this even when no new frame arrives, e.g. at the end of the video. */
private const val HAND_BACK_TIMEOUT_MS = 1_500L

/**
 * Shows ExoPlayer's video in a [TextureView], as trailers do, while the black bars are zoomed away.
 *
 * A SurfaceView is a display layer of its own. Enlarged, that layer reaches past the screen, and
 * projectors with keystone correction then put it in the wrong place. A TextureView is drawn into
 * the app's window, so whatever the zoom pushes past the edge is simply not drawn.
 *
 * Only for frames the GPU can read; see [gpuMayMisreadFrames] for the rest.
 */
internal class BlackBarTexture(
    private val playerView: PlayerView,
    val player: ExoPlayer,
    private val surfaceView: SurfaceView,
    private val container: ViewGroup
) {
    val view = TextureView(playerView.context)

    /** The video is on screen in [view], and the SurfaceView is gone. */
    var isReady = false
        private set

    private var hasPlayer = false
    private var released = false

    private val firstFrameListener = object : Player.Listener {
        override fun onRenderedFirstFrame() {
            if (!hasPlayer) return
            view.postDelayed({
                if (!released && !isReady) {
                    isReady = true
                    surfaceView.visibility = View.INVISIBLE
                }
            }, FIRST_FRAME_SETTLE_MS)
        }
    }

    init {
        player.addListener(firstFrameListener)
        view.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(surface: SurfaceTexture, width: Int, height: Int) {
                if (released) return
                // The player installs a listener of its own.
                view.surfaceTextureListener = null
                hasPlayer = true
                player.setVideoTextureView(view)
                Log.i(TAG, "attached ${width}x$height")
            }

            override fun onSurfaceTextureSizeChanged(surface: SurfaceTexture, width: Int, height: Int) = Unit
            override fun onSurfaceTextureDestroyed(surface: SurfaceTexture): Boolean = true
            override fun onSurfaceTextureUpdated(surface: SurfaceTexture) = Unit
        }
        // Over the SurfaceView, under the shutter.
        container.addView(
            view,
            container.indexOfChild(surfaceView) + 1,
            FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        )
    }

    /**
     * Takes the TextureView away. With [givePlayerBackItsView] the player draws into the SurfaceView
     * again, and the last picture stays until it does; leave it out when the player goes away or
     * gets another output.
     */
    fun release(givePlayerBackItsView: Boolean) {
        if (released) return
        released = true
        player.removeListener(firstFrameListener)
        surfaceView.visibility = View.VISIBLE
        if (!hasPlayer) {
            removeView()
            return
        }
        if (!givePlayerBackItsView) {
            runCatching { player.clearVideoTextureView(view) }
            removeView()
            return
        }
        if (surfaceView.holder.surface?.isValid == true) {
            handBack()
            return
        }
        surfaceView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                holder.removeCallback(this)
                handBack()
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) = Unit
            override fun surfaceDestroyed(holder: SurfaceHolder) = Unit
        })
    }

    private fun handBack() {
        // Zoomed again, or another player took the view, in the meantime.
        if (playerView.player !== player || playerView.blackBarTexture() != null) {
            removeView()
            return
        }
        player.addListener(object : Player.Listener {
            override fun onRenderedFirstFrame() {
                player.removeListener(this)
                view.postDelayed({ removeView() }, FIRST_FRAME_SETTLE_MS)
            }
        })
        view.postDelayed({ removeView() }, HAND_BACK_TIMEOUT_MS)
        player.setVideoSurfaceView(surfaceView)
        Log.i(TAG, "detached")
    }

    private fun removeView() {
        if (view.parent === container) container.removeView(view)
    }
}

private val TEN_BIT_CODEC = Regex("^(hvc1|hev1)\\.[A-C]?[24]\\.|^vp09\\.0?[23]\\.")

/**
 * HDR, Dolby Vision and other video of more than 8 bits. TV chips decode it into buffers of their own
 * layout that only the display hardware understands; drawn by the GPU, as a TextureView is, they come
 * out as green stripes. It is zoomed in the compositor instead, with [VideoLayerCrop].
 */
internal fun Format.gpuMayMisreadFrames(): Boolean {
    if ((colorInfo?.lumaBitdepth ?: Format.NO_VALUE) > 8) return true
    if (TEN_BIT_CODEC.containsMatchIn(codecs.orEmpty().trim())) return true
    if (sampleMimeType == MimeTypes.VIDEO_AV1 && (av1BitDepth(this) ?: 8) > 8) return true
    return isHdrVideoFormat()
}

/** The format being decoded, or the one about to be; null until the tracks are known. */
internal fun ExoPlayer.playingVideoFormat(): Format? = videoFormat ?: currentTracks.groups
    .firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.isSelected }
    ?.let { group -> (0 until group.length).firstOrNull { group.isTrackSelected(it) }?.let { group.getTrackFormat(it) } }

internal fun PlayerView.blackBarTexture(): BlackBarTexture? =
    getTag(R.id.player_view_black_bar_texture_tag) as? BlackBarTexture

/** The texture showing [player]'s video in this view, made on first use. */
internal fun PlayerView.obtainBlackBarTexture(player: ExoPlayer): BlackBarTexture? {
    blackBarTexture()?.let { existing ->
        if (existing.player === player) return existing
        releaseBlackBarTexture(givePlayerBackItsView = false)
    }
    val surfaceView = videoSurfaceView as? SurfaceView ?: return null
    val container = surfaceView.parent as? ViewGroup ?: return null
    return BlackBarTexture(this, player, surfaceView, container).also {
        setTag(R.id.player_view_black_bar_texture_tag, it)
    }
}

internal fun PlayerView.releaseBlackBarTexture(givePlayerBackItsView: Boolean) {
    val texture = blackBarTexture() ?: return
    setTag(R.id.player_view_black_bar_texture_tag, null)
    texture.release(givePlayerBackItsView)
}
