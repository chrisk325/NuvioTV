package com.nuvio.tv.ui.screens.player

import androidx.media3.common.Player
import androidx.media3.ui.PlayerView
import com.nuvio.tv.core.aiometadata.AioIds
import com.nuvio.tv.core.xray.SceneButton
import com.nuvio.tv.core.xray.SceneCastFinder
import com.nuvio.tv.core.xray.SceneCastState
import com.nuvio.tv.core.xray.ScenePerson
import com.nuvio.tv.core.xray.SceneTitle
import com.nuvio.tv.core.xray.isSceneCastServerAvailable
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** Lets a pause or a seek settle, so the picture and its position belong together. */
private const val SCENE_FRAME_SETTLE_MS = 400L

/** How long a video plays before the server is told, so that opening the wrong one asks nothing. */
private const val SCENE_PREPARE_DELAY_MS = 2_000L

/** Lets the server get ready for what is playing, once for each film or episode. */
internal fun PlayerRuntimeController.prepareSceneCastWhenPlaying() {
    if (!isSceneCastServerAvailable) return
    scope.launch {
        _uiState
            .map { it.isPlaying && !it.isLive && it.pauseOverlayEnabled && it.pauseSceneCastEnabled }
            .distinctUntilChanged()
            .collectLatest { playing ->
                if (!playing) return@collectLatest
                delay(SCENE_PREPARE_DELAY_MS)
                val title = Triple(contentId, currentSeason, currentEpisode)
                val lengthMs = currentPlaybackDurationMs()
                if (sceneCastPreparedFor == title || lengthMs <= 0L) return@collectLatest
                currentSceneCastFinder()?.prepare(lengthMs)
                sceneCastPreparedFor = title
            }
    }
}

/**
 * Finds out who is in the paused scene, for the cards over the Cinema controls and on the pause screen.
 * Both show the same [PlayerUiState.sceneCast]. Called whenever the pause timer starts over: a scene
 * that was already looked at, or is being looked at, is not asked about again.
 */
internal fun PlayerRuntimeController.findSceneCast() {
    sceneCastSettleJob?.cancel()
    val state = _uiState.value
    if (!state.pauseSceneCastEnabled || state.isLive) {
        sceneCastJob?.cancel()
        clearSceneCast()
        return
    }
    // Names from an earlier pause go at once: the controls show them right away.
    if (!isSceneCastFor(sceneNow())) {
        sceneCastJob?.cancel()
        clearSceneCast()
    }
    sceneCastSettleJob = scope.launch {
        _uiState.first { !it.isBuffering }
        delay(SCENE_FRAME_SETTLE_MS)
        val finder = currentSceneCastFinder()
        val atMs = currentPlaybackPositionMs() ?: return@launch
        val lengthMs = currentPlaybackDurationMs().takeIf { it > 0L } ?: return@launch
        val scene = sceneCastFinderTitle to atMs / 1000L
        if (isSceneCastFor(scene)) return@launch
        sceneCastJob?.cancel()
        clearSceneCast()
        // Pictures are only for a paused video.
        if (finder == null || _uiState.value.isPlaying) return@launch
        lookAtScene(finder, scene, atMs, lengthMs, pressed = null)
    }
}

/** The scene the player is at, or null before anybody was asked about one. */
private fun PlayerRuntimeController.sceneNow(): Pair<SceneTitle?, Long>? {
    val atMs = currentPlaybackPositionMs() ?: return null
    currentSceneCastFinder() ?: return null
    return sceneCastFinderTitle to atMs / 1000L
}

/** Whether the names of [scene] are there, or on their way. */
private fun PlayerRuntimeController.isSceneCastFor(scene: Pair<SceneTitle?, Long>?): Boolean =
    scene != null && (sceneCastFoundFor == scene || sceneCastLookingFor == scene && sceneCastJob?.isActive == true)

private fun PlayerRuntimeController.clearSceneCast() {
    sceneCastFoundFor = null
    sceneCastLookingFor = null
    _uiState.update {
        if (it.sceneCast == SceneCastState()) it
        else it.copy(sceneCast = SceneCastState(), sceneCastScene = it.sceneCastScene + 1)
    }
}

private fun PlayerRuntimeController.lookAtScene(
    finder: SceneCastFinder,
    scene: Pair<SceneTitle?, Long>,
    atMs: Long,
    lengthMs: Long,
    pressed: SceneButton?
) {
    sceneCastJob?.cancel()
    sceneCastPausedAt = atMs to lengthMs
    sceneCastLookingFor = scene
    sceneCastJob = scope.launch {
        askSceneCast(finder, atMs, lengthMs, pressed)
        sceneCastFoundFor = scene
    }
}

/** A button on one of the cards, such as "That's not them": the same scene is asked about again. */
internal fun PlayerRuntimeController.pressSceneCastButton(button: SceneButton) {
    val finder = sceneCastFinder ?: return
    val (atMs, lengthMs) = sceneCastPausedAt ?: return
    lookAtScene(finder, sceneCastFinderTitle to atMs / 1000L, atMs, lengthMs, button)
}

/** Somebody was picked for a face; the server is told when that is nobody it had thought of. */
internal fun PlayerRuntimeController.pickSceneCast(card: ScenePerson, person: MetaCastMember) {
    sceneCastFinder?.pick(card, person)?.let { pressSceneCastButton(it) }
}

private suspend fun PlayerRuntimeController.askSceneCast(
    finder: SceneCastFinder,
    atMs: Long,
    lengthMs: Long,
    pressed: SceneButton?
) {
    val frames = PlayerSceneFrames(
        player = scenePicture(),
        // The same rule as for the seek preview, which opens the stream a second time too.
        streamUrl = currentStreamUrl.takeIf {
            it.isNotBlank() && _uiState.value.seekPreviewEnabled && !isTorrentStream
        },
        headers = currentHeaders,
        pausedAtMs = atMs
    )
    try {
        finder.find(atMs, lengthMs, frames, pressed) { cast -> _uiState.update { it.copy(sceneCast = cast) } }
    } finally {
        frames.close()
    }
}

/** The picture of the engine in use. */
private fun PlayerRuntimeController.scenePicture(): ScenePicture =
    if (isUsingMpvEngine()) MpvScenePicture(this) else ExoScenePicture(this)

private class MpvScenePicture(private val controller: PlayerRuntimeController) : ScenePicture {
    override val positionMs: Long? get() = controller.mpvView?.currentPositionMs()
    override val isUp: Boolean get() = controller.mpvView?.isSeekingNow() == false
    override suspend fun jpeg(widthPx: Int): ByteArray? = controller.mpvView?.captureVideoJpeg(widthPx)
}

private class ExoScenePicture(private val controller: PlayerRuntimeController) : ScenePicture {
    /** The view on screen, as long as it shows the very player that is asked where it is. */
    private val view: PlayerView? get() = controller.exoPlayerView?.takeIf { it.player != null && it.player === controller._exoPlayer }

    override val positionMs: Long? get() = view?.player?.currentPosition

    // The end has its last picture up as well.
    override val isUp: Boolean
        get() = view?.player?.playbackState.let { it == Player.STATE_READY || it == Player.STATE_ENDED }

    override suspend fun jpeg(widthPx: Int): ByteArray? {
        val view = view ?: return null
        val layer = view.videoLayerCrop()?.attachedSurface ?: return view.videoSurfaceView?.captureVideoJpeg(widthPx)
        // The layer has the whole frame, whatever the zoom makes of it.
        return layer.captureVideoJpeg(widthPx, controller.videoAspectRatio)
    }
}

/** Playback goes on: nobody needs the names any more. */
internal fun PlayerRuntimeController.cancelSceneCast() {
    sceneCastSettleJob?.cancel()
    sceneCastSettleJob = null
    sceneCastJob?.cancel()
    sceneCastJob = null
}

/** The finder of what is playing, the same one for every pause. Null for what is neither film nor show. */
private fun PlayerRuntimeController.currentSceneCastFinder(): SceneCastFinder? {
    val id = contentId?.takeIf { it.isNotBlank() }
    val type = contentType?.lowercase()
    val isMovie = type == "movie"
    val isEpisode = (type == "series" || type == "tv") && currentSeason != null && currentEpisode != null
    if (id == null || !isMovie && !isEpisode) {
        sceneCastFinder = null
        sceneCastFinderTitle = null
        return null
    }
    val imdbId = listOf(id, currentVideoId, metaRepository.getCachedMeta(type.orEmpty(), id)?.imdbId)
        .firstNotNullOfOrNull { known -> known?.substringBefore(':')?.takeIf { it.startsWith("tt") } }
    val title = SceneTitle(
        isMovie = isMovie,
        id = id,
        known = AioIds(imdbId = imdbId),
        season = currentSeason.takeUnless { isMovie },
        episode = currentEpisode.takeUnless { isMovie },
        cast = _uiState.value.castMembers
    )
    sceneCastFinder?.let { if (sceneCastFinderTitle == title) return it }
    return SceneCastFinder(title).also {
        sceneCastFinder = it
        sceneCastFinderTitle = title
    }
}
