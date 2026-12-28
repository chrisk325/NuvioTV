package com.nuvio.tv.ui.screens.player

import android.media.MediaCodecList
import android.util.Log
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import com.nuvio.tv.R
import com.nuvio.tv.data.local.InternalPlayerEngine
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

private const val INDICATOR_MS = 1_500L

/** Loads the saved level once; after that the switcher is the only one to change it. */
internal fun PlayerRuntimeController.loadPictureBoostLevel() {
    scope.launch { currentPictureBoostLevel() }
}

private suspend fun PlayerRuntimeController.currentPictureBoostLevel(): Int {
    pictureBoostLevel?.let { return it }
    val saved = deviceLocalPlayerPreferences.pictureBoostLevel.first()
    // A press while the store was read wins.
    pictureBoostLevel?.let { return it }
    pictureBoostLevel = saved
    _uiState.update { it.copy(pictureBoostLevel = saved) }
    return saved
}

internal suspend fun PlayerRuntimeController.shouldBuildWithPictureBoost(
    internalPlayerEngine: InternalPlayerEngine
): Boolean {
    if (pictureBoostStreamUrl != currentStreamUrl) {
        pictureBoostStreamUrl = currentStreamUrl
        pictureBoostBlockedForCurrentStream = false
    }
    return currentPictureBoostLevel() > 0 &&
        !pictureBoostBlockedForCurrentStream &&
        !dv5HdrProfile5ForCurrentStream &&
        internalPlayerEngine != InternalPlayerEngine.MVP_PLAYER
}

/** The next picture boost level, or the one before with a [direction] of -1. */
internal fun PlayerRuntimeController.cyclePictureBoost(direction: Int) {
    if (_uiState.value.internalPlayerEngine == InternalPlayerEngine.MVP_PLAYER) return
    val index = PICTURE_BOOST_LEVELS.indexOf(_uiState.value.pictureBoostLevel).coerceAtLeast(0)
    val level = PICTURE_BOOST_LEVELS[(index + direction).mod(PICTURE_BOOST_LEVELS.size)]
    // The running effect picks the level up with its next frame.
    pictureBoostLevel = level
    _uiState.update { it.copy(pictureBoostLevel = level) }
    scope.launch { deviceLocalPlayerPreferences.setPictureBoostLevel(level) }

    val unavailable = pictureBoostBlockedForCurrentStream || dv5HdrProfile5ForCurrentStream ||
        dolbyVisionP5Renderer != null || currentVideoDecoderName?.let(::pictureBoostCannotUse) == true
    showPictureBoostIndicator(
        when {
            level == 0 -> context.getString(R.string.player_picture_boost_off)
            unavailable -> context.getString(R.string.player_picture_boost_unavailable)
            else -> context.getString(R.string.player_picture_boost_level, level)
        }
    )
    if (level == 0 || unavailable || pictureBoostActive) return
    if (keystoneZoomSwitchInFlight || libassPipelineSwitchInFlight) return
    // Video effects have to be set before the player prepares.
    rebuildPlayerForVideoEffects()
}

/** Plays the current stream without the boost, rebuilding the player when it was built with it. */
internal fun PlayerRuntimeController.dropPictureBoostForCurrentStream(reason: String): Boolean {
    pictureBoostBlockedForCurrentStream = true
    if (!pictureBoostActive || keystoneZoomSwitchInFlight) return false
    Log.w(PlayerRuntimeController.TAG, "Picture boost off for this stream: $reason")
    if ((_uiState.value.pictureBoostLevel) > 0) {
        showPictureBoostIndicator(context.getString(R.string.player_picture_boost_unavailable))
    }
    return rebuildPlayerForVideoEffects()
}

/** Dolby Vision frames come out of a Dolby Vision decoder in a form video effects show in wrong colors. */
internal fun PlayerRuntimeController.maybeDropPictureBoostForDecoder(decoderName: String) {
    if (!pictureBoostActive) return
    if (isDolbyVisionDecoder(decoderName)) dropPictureBoostForCurrentStream("decoder $decoderName")
}

/** Frame processing failed with the boost in the pipeline: true once playback restarts without it. */
internal fun PlayerRuntimeController.recoverFromPictureBoostError(errorCode: Int): Boolean {
    if (!pictureBoostActive) return false
    if (errorCode != PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSOR_INIT_FAILED &&
        errorCode != PlaybackException.ERROR_CODE_VIDEO_FRAME_PROCESSING_FAILED
    ) {
        return false
    }
    return dropPictureBoostForCurrentStream("frame processing error $errorCode")
}

/** The FFmpeg video renderer ignores video effects, and Dolby Vision decoders don't suit them. */
private fun pictureBoostCannotUse(decoderName: String): Boolean =
    FfmpegVideoFallback.isFfmpegVideoDecoderName(decoderName) || isDolbyVisionDecoder(decoderName)

private fun isDolbyVisionDecoder(decoderName: String): Boolean = runCatching {
    MediaCodecList(MediaCodecList.ALL_CODECS).codecInfos.any { info ->
        !info.isEncoder && info.name == decoderName &&
            info.supportedTypes.any { it.equals(MimeTypes.VIDEO_DOLBY_VISION, ignoreCase = true) }
    }
}.getOrDefault(false)

private fun PlayerRuntimeController.showPictureBoostIndicator(text: String) {
    _uiState.update { it.copy(showAspectRatioIndicator = true, aspectRatioIndicatorText = text) }
    hideAspectRatioIndicatorJob?.cancel()
    hideAspectRatioIndicatorJob = scope.launch {
        delay(INDICATOR_MS)
        _uiState.update { it.copy(showAspectRatioIndicator = false) }
    }
}
