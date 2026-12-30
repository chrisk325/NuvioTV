package com.nuvio.tv.ui.screens.player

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

/**
 * How long a pause lasts before anybody is asked about it. The shortest ones cost the server nothing,
 * and the names can still be there by the time the pause screen comes up.
 */
private const val SCENE_ASK_DELAY_MS = 1_000L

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
 * Finds out who is in the paused scene, for the cards on the pause screen. Called whenever the pause
 * timer starts over: a scene that was already looked at is not asked about again.
 */
internal fun PlayerRuntimeController.findSceneCast() {
    sceneCastJob?.cancel()
    val state = _uiState.value
    if (!state.pauseSceneCastEnabled || state.isLive) {
        sceneCastFoundFor = null
        _uiState.update { it.copy(sceneCast = SceneCastState()) }
        return
    }
    sceneCastJob = scope.launch {
        _uiState.first { !it.isBuffering }
        delay(SCENE_FRAME_SETTLE_MS)
        val finder = currentSceneCastFinder()
        val atMs = currentPlaybackPositionMs() ?: return@launch
        val lengthMs = currentPlaybackDurationMs().takeIf { it > 0L } ?: return@launch
        val scene = sceneCastFinderTitle to atMs / 1000L
        if (sceneCastFoundFor == scene) return@launch
        sceneCastFoundFor = null
        _uiState.update { it.copy(sceneCast = SceneCastState()) }
        if (finder == null) return@launch
        delay(SCENE_ASK_DELAY_MS)
        // Pictures are only for a paused video.
        if (_uiState.value.isPlaying) return@launch
        sceneCastPausedAt = atMs to lengthMs
        askSceneCast(finder, atMs, lengthMs, pressed = null)
        sceneCastFoundFor = scene
    }
}

/** A button on one of the cards, such as "That's not them": the same scene is asked about again. */
internal fun PlayerRuntimeController.pressSceneCastButton(button: SceneButton) {
    val finder = sceneCastFinder ?: return
    val (atMs, lengthMs) = sceneCastPausedAt ?: return
    val scene = sceneCastFinderTitle to atMs / 1000L
    sceneCastJob?.cancel()
    sceneCastJob = scope.launch {
        askSceneCast(finder, atMs, lengthMs, button)
        sceneCastFoundFor = scene
    }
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
        videoSurface = if (isUsingMpvEngine()) mpvView else exoPlayerView?.videoSurfaceView,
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

/** Playback goes on: nobody needs the names any more. */
internal fun PlayerRuntimeController.cancelSceneCast() {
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
