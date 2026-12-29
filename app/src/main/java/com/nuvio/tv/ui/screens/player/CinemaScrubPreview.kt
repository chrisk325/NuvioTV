package com.nuvio.tv.ui.screens.player

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.PixelCopy
import android.view.SurfaceView
import android.view.TextureView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.tv.material3.Text
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.screens.player.seekpreview.SeekPreviewController
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.compose.foundation.layout.padding
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.CinemaTokens
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.math.roundToInt

// A short-lived decoder, separate from playback. Never queue an extraction per
// remote repeat or keep a disk cache of video frames.
private val previewDecoder = Mutex()

@Composable
internal fun CinemaScrubPreview(
    viewModel: PlayerViewModel,
    position: Long,
    durationMs: Long,
    progress: Float,
    visible: Boolean = true,
    seekPreview: SeekPreviewController? = null
) {
    val context = LocalContext.current.applicationContext
    val controller = viewModel.controller
    val player by viewModel.uiState.collectAsState()
    val url = controller.getCurrentStreamUrl()
    val uri = remember(url) { Uri.parse(url) }
    val target = rememberUpdatedState(player.pendingPreviewSeekPosition ?: position)
    val pending = player.pendingPreviewSeekPosition != null
    val remote = uri.scheme == "http" || uri.scheme == "https"
    val protected = controller.currentClearKeys != null
    var frame by remember(url) { mutableStateOf<Bitmap?>(null) }
    val canDecode = !protected && url.isNotBlank()
    val latestPending = rememberUpdatedState(pending)
    val shown = rememberUpdatedState(visible)
    // The shared seek-preview thumbnailer (the one the standard controls use) comes first;
    // the decoders below are only a fallback for when it is off or cannot open the stream.
    val native = seekPreview?.takeUnless { it.isUnavailable }
    val nativeTarget = target.value.coerceIn(0L, durationMs.coerceAtLeast(0L))
    val nativeScrubbing = native != null && visible && pending && durationMs > 0L
    LaunchedEffect(native, nativeScrubbing, nativeTarget, durationMs) {
        if (nativeScrubbing) native?.request(nativeTarget, durationMs)
    }
    LaunchedEffect(native, nativeScrubbing) {
        if (!nativeScrubbing) native?.endScrub()
    }
    DisposableEffect(native) { onDispose { native?.endScrub() } }

    // Follow the actual playback surface after release. Two alternating buffers
    // keep the displayed frame intact while the next copy is in flight.
    LaunchedEffect(url, pending, player.isBuffering, protected, visible) {
        if (!visible || pending || protected || player.isBuffering) return@LaunchedEffect
        val handler = Handler(Looper.getMainLooper())
        var spare: Bitmap? = null
        while (isActive) {
            delay(80)
            val actual = controller.currentPlaybackPositionMs() ?: continue
            if (kotlin.math.abs(actual - target.value) > 2000L) continue
            val surface = (controller.mpvView ?: controller.exoPlayerView?.videoSurfaceView) as? SurfaceView
                ?: return@LaunchedEffect
            // The video is in a texture while black bars are zoomed away.
            val texture = controller.exoPlayerView?.blackBarTexture()?.takeIf { it.isReady }?.view
            // Or in a layer of its own, which leaves the SurfaceView empty.
            val layer = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                controller.exoPlayerView?.videoLayerCrop()?.surface
            } else {
                null
            }
            val source = layer ?: surface.holder.surface
            if (texture == null && !source.isValid) continue
            val output = spare ?: Bitmap.createBitmap(400, 225, Bitmap.Config.ARGB_8888)
            val copied = CompletableDeferred<Boolean>()
            try {
                if (texture != null) {
                    texture.getBitmap(output)
                    copied.complete(true)
                } else {
                    PixelCopy.request(source, output, { copied.complete(it == PixelCopy.SUCCESS) }, handler)
                }
            } catch (_: IllegalArgumentException) {
                continue
            }
            if (copied.await()) {
                spare = frame
                frame = output
                if (!player.isPlaying) break
            } else spare = output
        }
    }
    LaunchedEffect(url, pending, canDecode, native) {
        if (pending || !canDecode) frame = null
        if (!pending || !canDecode || remote || native != null) return@LaunchedEffect
        if (Build.VERSION.SDK_INT < 27) return@LaunchedEffect
        try {
            withContext(Dispatchers.IO) {
                previewDecoder.withLock {
                    val decoder = MediaMetadataRetriever()
                    try {
                        when (uri.scheme) {
                            "content", "file" -> decoder.setDataSource(context, uri)
                            null -> decoder.setDataSource(url)
                            else -> return@withLock
                        }
                        snapshotFlow { target.value.coerceAtLeast(0L) }.conflate().collect { millis ->
                            ensureActive()
                            val image = decoder.getScaledFrameAtTime(
                                millis * 1000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 400, 225
                            )
                            withContext(Dispatchers.Main.immediate) { frame = image }
                            delay(60)
                        }
                    } finally {
                        decoder.release()
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Non-seekable sources retain the time label.
        }
    }
    val shape = RoundedCornerShape(12.5.dp)
    val fade = remember { androidx.compose.animation.core.Animatable(0f) }
    LaunchedEffect(visible) { if (visible) fade.animateTo(1f, CinemaTokens.libraryFade) else fade.snapTo(0f) }
    Box(
        Modifier.layout { measurable, constraints ->
            val w = minOf(200.dp.roundToPx(), constraints.maxWidth)
            val h = (w * 9f / 16f).roundToInt()
            val preview = measurable.measure(Constraints.fixed(w, h))
            val x = (constraints.maxWidth * progress - w / 2f).roundToInt().coerceIn(0, constraints.maxWidth - w)
            layout(constraints.maxWidth, 0) { preview.place(x, -h - 12.dp.roundToPx()) }
        }.graphicsLayer { alpha = fade.value }
            .clip(shape).background(CinemaTokens.GlassPanelFallback)
            .border(0.5.dp, Color.White.copy(alpha = 0.1f), shape),
        contentAlignment = Alignment.Center
    ) {
        Icon(CinemaGlyphs.Film, null, Modifier.size(24.dp), tint = CinemaTokens.TextSecondary)
        // Keep the decoder attached across key-up and direction reversals.
        if (native == null && remote && canDecode) key(url) { NetworkPreview(viewModel, url, target, latestPending, shown) }
        native?.frame?.let { thumb ->
            Image(thumb.bitmap, null, Modifier.fillMaxSize().background(Color.Black), contentScale = ContentScale.Fit)
        }
        frame?.let { bitmap ->
            Image(bitmap.asImageBitmap(), null, Modifier.fillMaxSize().background(Color.Black), contentScale = ContentScale.Fit)
        }
        Text(formatTime(target.value), color = Color.White, style = cinemaText(11f, 15f),
            modifier = Modifier.align(Alignment.BottomCenter).padding(bottom = 5.dp)
                .background(Color.Black.copy(alpha = .76f), RoundedCornerShape(5.dp))
                .padding(horizontal = 6.dp, vertical = 1.dp))
    }
}

// A muted, paused decoder follows the latest seek target, including HLS and DASH.
@Composable
private fun NetworkPreview(model: PlayerViewModel, url: String, target: State<Long>, pending: State<Boolean>, shown: State<Boolean>) {
    val context = LocalContext.current
    val texture = remember(url) { TextureView(context).apply { isOpaque = false } }
    AndroidView(factory = { texture }, modifier = Modifier.fillMaxSize())
    LaunchedEffect(texture) {
        if (url != model.getCurrentStreamUrl()) return@LaunchedEffect
        var decoder: ExoPlayer? = null
        try {
            val http = PlayerPlaybackNetworking.createHttpDataSourceFactory(model.getCurrentHeaders())
            val preview = ExoPlayer.Builder(context.applicationContext)
                .setMediaSourceFactory(DefaultMediaSourceFactory(http))
                .setLoadControl(DefaultLoadControl.Builder()
                    .setBufferDurationsMs(250, 1000, 0, 0)
                    .setTargetBufferBytes(2 * 1024 * 1024).build())
                .build()
            decoder = preview
            preview.volume = 0f
            preview.playWhenReady = false
            preview.trackSelectionParameters = preview.trackSelectionParameters.buildUpon()
                .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .setMaxVideoSize(480, 270)
                .setForceLowestBitrate(true)
                .build()
            preview.setScrubbingModeEnabled(true)
            preview.setSeekParameters(SeekParameters.CLOSEST_SYNC)
            preview.setVideoTextureView(texture)
            var requested = target.value.coerceAtLeast(0)
            val media = MediaItem.Builder().setUri(url).setMimeType(model.controller.currentStreamMimeType).build()
            preview.setMediaItem(media, requested)
            preview.prepare()
            // Media3 coalesces seeks in scrubbing mode. Drop intermediate remote
            // repeats and send a final target even when release precedes buffering.
            var wasPending = pending.value
            snapshotFlow { Triple(target.value, pending.value, shown.value) }.conflate().collect { (position, moving, _) ->
                if (!shown.value || preview.playerError != null) return@collect
                val next = position.coerceAtLeast(0L)
                if (next != requested && (moving || wasPending || kotlin.math.abs(next - requested) >= 2000L)) {
                    preview.seekTo(next)
                    requested = next
                    delay(65)
                }
                wasPending = moving
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Some TVs only support one concurrent decoder. Leave playback intact.
        } finally {
            decoder?.release()
        }
    }
}
