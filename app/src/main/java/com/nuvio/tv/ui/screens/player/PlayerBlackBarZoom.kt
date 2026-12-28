package com.nuvio.tv.ui.screens.player

import android.os.Build
import android.util.Log
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.nuvio.tv.R
import com.nuvio.tv.core.player.LetterboxDetector
import com.nuvio.tv.core.player.LetterboxTracker
import com.nuvio.tv.core.player.LetterboxVote
import com.nuvio.tv.core.player.VideoSurfaceLetterboxSampler
import kotlin.math.abs
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/*
 * The player's own black bar button. It does what the details page does with a background trailer
 * (see TrailerPlayer): look at the frames being shown, find the bars above and below the picture,
 * and scale the whole video evenly until the picture reaches the top and bottom of the screen.
 *
 * It is separate from the aspect modes. While it is on the video is laid out as Fit and scaled from
 * there, whatever aspect mode is chosen. Like a trailer, zoomed video is drawn into the app's window
 * (see BlackBarTexture), so it never reaches outside the screen.
 */

private const val BLACK_BAR_TAG = "BlackBarZoom"
private const val SLOW_SAMPLE_INTERVAL_MS = 1_000L
/** Samples taken at the trailer's pace before slowing down on a video that shows no bars. */
private const val FAST_SAMPLES = 25
/** Readable frames without bars before the user is told there are none. */
private const val FRAMES_WITHOUT_BARS = 20
/** Samples after which a video that cannot be read back is reported as having no bars found. */
private const val SAMPLES_WITHOUT_ANSWER = 75
/** How long the zoom waits for the video to show up in its texture. */
private const val TEXTURE_TIMEOUT_MS = 1_500L
private const val VISIBLE_ZOOM = 1.01f
private const val INDICATOR_MS = 2_000L
private val ZoomAnimation = tween<Float>(durationMillis = 400)

/**
 * How far a video laid out as Fit is scaled for its picture to reach the top and bottom of the
 * player. [pictureAspect] is the picture inside baked-in bars; null when the frame has none.
 */
internal fun blackBarZoomScale(frameAspect: Float?, pictureAspect: Float?, viewAspect: Float): Float {
    val frame = frameAspect?.takeIf { it > 0f } ?: return 1f
    if (viewAspect <= 0f) return 1f
    val picture = pictureAspect?.takeIf { it > frame } ?: frame
    val fit = aspectModeVideoFraction(AspectMode.ORIGINAL, frame, viewAspect)
    val pictureHeight = fit.scaleY * frame / picture
    // A sliver of a bar is not worth taking the video off its own layer for.
    return (1f / pictureHeight).takeIf { it > VISIBLE_ZOOM } ?: 1f
}

/**
 * Finds the bars the way trailers do, with a few equal samples in a row. A dark scene of a film can
 * pass for bars, so the frames after that are counted too: they confirm the bars, or take the zoom
 * back and start over.
 */
internal class BlackBarFinder {
    private var tracker = LetterboxTracker()
    private var check: LetterboxVote? = null

    /** The bar above and below the picture, as a fraction of the frame's height; 0 while none is found. */
    var bar = 0f
        private set

    /** The bars are confirmed; no more samples are needed. */
    var isSettled = false
        private set

    fun onSample(sample: Float?) {
        if (isSettled) return
        val vote = check
        if (vote == null) {
            val zoom = sample?.let(tracker::onSample) ?: return
            bar = (1f - 1f / zoom) / 2f
            check = LetterboxVote()
            return
        }
        val agreed = vote.onSample(sample)
        when {
            agreed == null -> isSettled = vote.isExhausted
            agreed > 0f -> {
                bar = agreed
                isSettled = true
            }
            else -> {
                bar = 0f
                tracker = LetterboxTracker()
                check = null
            }
        }
    }
}

/** Reads back the frame on screen from wherever the decoder draws it. */
internal suspend fun PlayerView.sampleLetterbox(
    sampler: VideoSurfaceLetterboxSampler
): VideoSurfaceLetterboxSampler.Sample {
    blackBarTexture()?.let { texture ->
        return if (texture.isReady) sampler.sample(texture.view) else VideoSurfaceLetterboxSampler.Failed
    }
    // The layer crop takes the frames off the SurfaceView, which then has nothing to copy.
    val layerSurface = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        videoLayerCrop()?.surface
    } else {
        null
    }
    if (layerSurface != null) return sampler.sample(layerSurface)
    return videoSurfaceView?.let { sampler.sample(it) } ?: VideoSurfaceLetterboxSampler.Failed
}

/** A tunneled decoder's frames can be neither read back nor shown in a texture. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
private fun PlayerRuntimeController.turnTunnelingOffForBlackBars() {
    blackBarTunnelingOff = true
    trackSelector?.let { selector ->
        if (selector.parameters.tunnelingEnabled) {
            selector.setParameters(selector.buildUponParameters().setTunnelingEnabled(false))
        }
    }
    if (_uiState.value.tunnelingEnabled) _uiState.update { it.copy(tunnelingEnabled = false) }
}

private fun PlayerRuntimeController.blackBarPictureAspectFor(key: LetterboxKey): Float? =
    blackBarPictureAspect.takeIf { blackBarKey == key }

/**
 * Drives [PlayerRuntimeController.blackBarScale] for an ExoPlayer surface and calls [applyScale]
 * whenever it changes. The bars found are kept on [controller], so they survive a player rebuild.
 */
internal suspend fun runBlackBarZoom(
    player: Player,
    playerView: PlayerView,
    controller: PlayerRuntimeController,
    enabled: Boolean,
    applyScale: () -> Unit
) {
    fun show(scale: Float?) {
        if (controller.blackBarScale == scale) return
        controller.blackBarScale = scale
        applyScale()
    }
    val scale = Animatable(controller.blackBarScale ?: 1f)
    if (!enabled) {
        controller.blackBarKey = null
        controller.blackBarPictureAspect = null
        if (controller.blackBarScale == null) return
        if (controller._uiState.value.aspectMode == AspectMode.ORIGINAL) {
            scale.animateTo(1f, ZoomAnimation) { show(value) }
        }
        controller.blackBarOnTexture = false
        show(null)
        return
    }
    controller.turnTunnelingOffForBlackBars()
    show(scale.value)
    val target = MutableStateFlow(scale.value)
    coroutineScope {
        launch {
            target.collectLatest { goal ->
                if (goal > 1f) {
                    controller.blackBarOnTexture = true
                    applyScale()
                    withTimeoutOrNull(TEXTURE_TIMEOUT_MS) {
                        while (playerView.blackBarTexture()?.isReady == false) delay(16)
                    }
                }
                scale.animateTo(goal, ZoomAnimation) { show(value) }
                if (goal == 1f && controller.blackBarOnTexture) {
                    // Nothing to cut off, so the video goes back to its own layer, and HDR with it.
                    controller.blackBarOnTexture = false
                    applyScale()
                }
            }
        }
        val sampler = VideoSurfaceLetterboxSampler()
        var shownKey: LetterboxKey? = null
        var finder = BlackBarFinder()
        val search = BlackBarSearch(controller)
        while (true) {
            val size = player.videoSize
            var pictureAspect: Float? = null
            if (size.width > 0 && size.height > 0) {
                val key = LetterboxKey(controller.currentStreamUrl, size.width, size.height)
                if (key != shownKey) {
                    shownKey = key
                    finder = BlackBarFinder()
                    search.restart()
                }
                val frameAspect = size.width * size.pixelWidthHeightRatio / size.height
                // Dolby Vision metadata, or the bars most frames of this stream agreed on.
                pictureAspect = controller.letterboxPictureAspectFor(player)
                if (pictureAspect == null) {
                    val foundBeforeRebuild = finder.bar == 0f && controller.blackBarPictureAspectFor(key) != null
                    // A GPU zoom scales the frame inside the surface, so its bars are not the source's.
                    val readable = controller.keystoneZoomEffect?.isIdentity != false
                    if (player.isPlaying && readable && !foundBeforeRebuild && !finder.isSettled) {
                        val sample = playerView.sampleLetterbox(sampler)
                        search.onSample(sample)
                        val streamUnchanged = controller.currentStreamUrl == key.streamUrl && player.videoSize == size
                        if (streamUnchanged && sample is VideoSurfaceLetterboxSampler.Copied) {
                            val barBefore = finder.bar
                            finder.onSample(sample.bar)
                            if (finder.bar != barBefore) {
                                controller.blackBarKey = key
                                controller.blackBarPictureAspect = letterboxPictureAspect(frameAspect, finder.bar)
                                Log.i(BLACK_BAR_TAG, "bar=${finder.bar} frame=${size.width}x${size.height}")
                            }
                        }
                    }
                    pictureAspect = controller.blackBarPictureAspectFor(key)
                }
                target.value = blackBarZoomScale(
                    frameAspect = frameAspect,
                    pictureAspect = pictureAspect,
                    viewAspect = readViewAspectRatio(playerView.width, playerView.height)
                )
            }
            search.report(target.value)
            delay(if (pictureAspect != null) SLOW_SAMPLE_INTERVAL_MS else search.intervalMs)
        }
    }
}

/**
 * The same for mpv, which draws the video, its bars and the subtitles into one surface. The video is
 * zoomed inside mpv, so subtitles stay whole and on screen.
 */
internal suspend fun runMpvBlackBarZoom(
    view: NuvioMpvSurfaceView,
    controller: PlayerRuntimeController,
    enabled: Boolean
) {
    val zoom = Animatable(view.videoZoom)
    if (!enabled) {
        if (view.videoZoom != 1f) zoom.animateTo(1f, ZoomAnimation) { view.setVideoZoom(value) }
        return
    }
    val target = MutableStateFlow(zoom.value)
    coroutineScope {
        launch {
            target.collectLatest { goal -> zoom.animateTo(goal, ZoomAnimation) { view.setVideoZoom(value) } }
        }
        val sampler = VideoSurfaceLetterboxSampler()
        var streamUrl: String? = null
        var tracker = LetterboxTracker()
        var letterboxZoom = 1f
        val search = BlackBarSearch(controller)
        while (true) {
            if (controller.currentStreamUrl != streamUrl) {
                streamUrl = controller.currentStreamUrl
                tracker = LetterboxTracker()
                letterboxZoom = 1f
                search.restart()
            }
            val frameZoom = view.frameBlackBarZoom()
            // Once zoomed the bars are off the surface, so they are only looked for before that.
            val barsVisible = letterboxZoom == 1f && !zoom.isRunning && abs(zoom.value - frameZoom) < 0.001f
            if (barsVisible && view.isPlayingNow()) {
                val sample = sampler.sample(view)
                search.onSample(sample)
                val bar = (sample as? VideoSurfaceLetterboxSampler.Copied)?.bar
                if (bar != null && controller.currentStreamUrl == streamUrl) {
                    tracker.onSample(bar)?.let {
                        letterboxZoom = it
                        Log.i(BLACK_BAR_TAG, "mpv zoom=$it")
                    }
                }
            }
            target.value = frameZoom * letterboxZoom
            // mpv starts over without a zoom when it is set up again.
            if (!zoom.isRunning && view.videoZoom != zoom.value) view.setVideoZoom(zoom.value)
            search.report(target.value)
            delay(if (letterboxZoom != 1f) SLOW_SAMPLE_INTERVAL_MS else search.intervalMs)
        }
    }
}

/** Paces the search for bars and answers the button press once the outcome is known. */
private class BlackBarSearch(private val controller: PlayerRuntimeController) {
    private var samples = 0
    private var readableSamples = 0

    val intervalMs: Long
        get() = if (samples < FAST_SAMPLES) LetterboxDetector.SAMPLE_INTERVAL_MS else SLOW_SAMPLE_INTERVAL_MS

    fun restart() {
        samples = 0
        readableSamples = 0
    }

    fun onSample(sample: VideoSurfaceLetterboxSampler.Sample) {
        samples++
        if (sample is VideoSurfaceLetterboxSampler.Copied && sample.bar != null) readableSamples++
    }

    fun report(zoom: Float) {
        if (!controller.blackBarAnswerPending) return
        val message = when {
            zoom > VISIBLE_ZOOM -> R.string.player_black_bars_removed
            readableSamples >= FRAMES_WITHOUT_BARS || samples >= SAMPLES_WITHOUT_ANSWER ->
                R.string.player_black_bars_none
            else -> return
        }
        controller.blackBarAnswerPending = false
        controller.showBlackBarIndicator(message)
    }
}

/** The aspect mode the video is laid out in: Fit while the black bar button is on. */
internal val PlayerUiState.layoutAspectMode: AspectMode
    get() = if (blackBarZoom) AspectMode.ORIGINAL else aspectMode

internal fun PlayerRuntimeController.toggleBlackBarZoom() {
    val enabled = !_uiState.value.blackBarZoom
    setBlackBarZoom(enabled)
    blackBarAnswerPending = enabled
    showBlackBarIndicator(if (enabled) R.string.player_black_bars_searching else R.string.player_black_bars_shown)
}

internal fun PlayerRuntimeController.setBlackBarZoom(enabled: Boolean) {
    blackBarAnswerPending = false
    if (_uiState.value.blackBarZoom == enabled) return
    Log.d(BLACK_BAR_TAG, "black bar zoom -> $enabled")
    _uiState.update { it.copy(blackBarZoom = enabled) }
    scope.launch { deviceLocalPlayerPreferences.setBlackBarZoom(enabled) }
}

private fun PlayerRuntimeController.showBlackBarIndicator(messageResId: Int) {
    _uiState.update {
        it.copy(showAspectRatioIndicator = true, aspectRatioIndicatorText = context.getString(messageResId))
    }
    hideAspectRatioIndicatorJob?.cancel()
    hideAspectRatioIndicatorJob = scope.launch {
        delay(INDICATOR_MS)
        _uiState.update { it.copy(showAspectRatioIndicator = false) }
    }
}
