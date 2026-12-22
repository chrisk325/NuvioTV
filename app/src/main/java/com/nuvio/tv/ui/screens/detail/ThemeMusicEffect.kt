package com.nuvio.tv.ui.screens.detail

import android.content.Context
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
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Plays [url] once, quietly, behind the details page. [paused] holds it while another page covers
 * this one. [onFinished] is called when it ends or cannot be played.
 */
@Composable
internal fun ThemeMusicEffect(url: String?, paused: Boolean, onFinished: () -> Unit) {
    if (url == null) return
    val context = LocalContext.current
    val currentOnFinished by rememberUpdatedState(onFinished)
    val player = remember(url) { ThemeMusicPlayer(context.applicationContext, url) { currentOnFinished() } }
    LaunchedEffect(player, paused) { player.setPlaying(!paused) }
    DisposableEffect(player) {
        onDispose { player.release() }
    }
}

@OptIn(UnstableApi::class)
private class ThemeMusicPlayer(context: Context, url: String, onFinished: () -> Unit) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var fade: Job? = null
    private var released = false

    private val player = ExoPlayer.Builder(context)
        // A short audio clip needs a fraction of the default video-sized buffer.
        .setLoadControl(DefaultLoadControl.Builder().setTargetBufferBytes(BUFFER_BYTES).build())
        .build()
        .apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(C.USAGE_MEDIA)
                    .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                    .build(),
                /* handleAudioFocus = */ true
            )
            volume = 0f
            addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    if (playbackState == Player.STATE_ENDED && !released) onFinished()
                }

                override fun onPlayerError(error: PlaybackException) {
                    if (!released) onFinished()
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
        const val FADE_IN_MS = 1_500L
        const val FADE_OUT_MS = 400L
        const val FADE_STEP_MS = 40L
        const val BUFFER_BYTES = 2 * 1024 * 1024
    }
}
