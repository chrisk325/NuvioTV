package com.nuvio.tv.ui.screens.detail

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import com.nuvio.tv.data.thememusic.ThemeMusic
import com.nuvio.tv.data.trailer.YoutubeChunkedDataSourceFactory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** A full theme can run for minutes, too long to keep a trailer waiting. */
private const val MAX_TRAILER_WAIT_MS = 30_000L

/**
 * Loops [theme] quietly behind the details page. [paused] holds it while another page covers this
 * one. [onPlayedThrough] is called each time it reaches its end and starts over, and once it has
 * played long enough that a waiting trailer may take over; [onFailed] when it cannot be played.
 */
@Composable
internal fun ThemeMusicEffect(
    theme: ThemeMusic?,
    paused: Boolean,
    onPlayedThrough: () -> Unit,
    onFailed: (ThemeMusic) -> Unit
) {
    if (theme == null) return
    val context = LocalContext.current
    val currentOnPlayedThrough by rememberUpdatedState(onPlayedThrough)
    val currentOnFailed by rememberUpdatedState(onFailed)
    val player = remember(theme) {
        (ThemeMusicWarm.take(theme) ?: ThemeMusicPlayer(context.applicationContext, theme.url)).apply {
            this.onPlayedThrough = { currentOnPlayedThrough() }
            this.onFailed = { currentOnFailed(theme) }
        }
    }
    LaunchedEffect(player, paused) {
        player.setPlaying(!paused)
        if (!paused) {
            delay(MAX_TRAILER_WAIT_MS)
            currentOnPlayedThrough()
        }
    }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
}

/**
 * A theme that starts loading as the card of its title is pressed, so that it can be heard as soon as
 * the page opens. Silent until the page takes it over, and let go if none does. Main thread only.
 */
internal object ThemeMusicWarm {
    private const val KEEP_MS = 10_000L

    private val handler = Handler(Looper.getMainLooper())
    private val drop = Runnable { release() }
    private var theme: ThemeMusic? = null
    private var player: ThemeMusicPlayer? = null

    fun warm(context: Context, theme: ThemeMusic) {
        if (this.theme != theme || player?.failed != false) {
            release()
            this.theme = theme
            player = ThemeMusicPlayer(context.applicationContext, theme.url)
        }
        handler.removeCallbacks(drop)
        handler.postDelayed(drop, KEEP_MS)
    }

    fun take(theme: ThemeMusic): ThemeMusicPlayer? {
        val ready = player?.takeIf { this.theme == theme && !it.failed } ?: return null
        handler.removeCallbacks(drop)
        player = null
        this.theme = null
        return ready
    }

    private fun release() {
        handler.removeCallbacks(drop)
        player?.release()
        player = null
        theme = null
    }
}

@OptIn(UnstableApi::class)
internal class ThemeMusicPlayer(context: Context, url: String) {
    var onPlayedThrough: () -> Unit = {}
    var onFailed: () -> Unit = {}
    var failed = false
        private set

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var fade: Job? = null
    private var released = false

    private val player = ExoPlayer.Builder(context)
        // A short audio clip needs a fraction of the default video-sized buffer.
        // It starts on little: the rest arrives while it fades in.
        .setLoadControl(
            DefaultLoadControl.Builder()
                .setTargetBufferBytes(BUFFER_BYTES)
                .setBufferDurationsMs(15_000, 50_000, 250, 1_000)
                .build()
        )
        .apply {
            // YouTube slows down files that are not read in chunks.
            if ("googlevideo.com/videoplayback" in url) {
                setMediaSourceFactory(DefaultMediaSourceFactory(YoutubeChunkedDataSourceFactory()))
            }
        }
        .build()
        .apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            // Some themes only come with a picture, which is never shown.
            trackSelectionParameters = trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_VIDEO, true)
                .build()
            volume = 0f
            repeatMode = Player.REPEAT_MODE_ONE
            addListener(object : Player.Listener {
                override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT && !released) onPlayedThrough()
                }

                override fun onPlayerError(error: PlaybackException) {
                    failed = true
                    if (!released) onFailed()
                }
            })
            setMediaItem(MediaItem.fromUri(url))
            prepare()
        }

    fun setPlaying(playing: Boolean) {
        if (released) return
        fade?.cancel()
        fade = scope.launch {
            if (playing) {
                player.play()
                fadeTo(VOLUME, FADE_IN_MS)
            } else {
                fadeTo(0f, FADE_OUT_MS)
                player.pause()
            }
        }
    }

    /** Fades out before letting go, so leaving the page does not cut the music dead. */
    fun release() {
        if (released) return
        released = true
        fade?.cancel()
        scope.launch {
            if (player.isPlaying) fadeTo(0f, FADE_OUT_MS)
            player.release()
            scope.cancel()
        }
    }

    private suspend fun fadeTo(target: Float, durationMs: Long) {
        val start = player.volume
        val steps = (durationMs / FADE_STEP_MS).toInt()
        for (step in 1..steps) {
            delay(FADE_STEP_MS)
            player.volume = start + (target - start) * step / steps
        }
    }

    private companion object {
        const val VOLUME = 0.5f
        const val FADE_IN_MS = 400L
        const val FADE_OUT_MS = 400L
        const val FADE_STEP_MS = 40L
        const val BUFFER_BYTES = 2 * 1024 * 1024
    }
}
