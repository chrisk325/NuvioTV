package com.nuvio.tv.ui.screens.player

import android.util.Log
import com.nuvio.tv.core.usenet.UsenetSidecar
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Playback that reached articles the engine is rebuilding from PAR2 waits for the repair, showing
 * its progress, then plays on from where it stopped with the rebuilt data. A failed repair resumes
 * the same way, and the engine then fills the gap or fails as it would have without waiting.
 *
 * ExoPlayer knows from the engine's answer: 503 with X-Usenet-Failure "repairing", which names the
 * repair. Returns whether playback waits; the caller then handles nothing else.
 */
internal fun PlayerRuntimeController.waitForUsenetRepairIfRepairing(
    responseCode: Int?,
    responseHeaders: Map<String, List<String>>
): Boolean {
    val url = currentStreamUrl
    if (!UsenetSidecar.isSessionUrl(url)) return false
    if (usenetRepairWaitJob?.isActive == true) return true
    if (responseCode != 503) return false
    fun header(name: String) = responseHeaders.entries.firstOrNull { it.key.equals(name, ignoreCase = true) }
        ?.value?.firstOrNull { it.isNotBlank() }?.trim()
    if (header("X-Usenet-Failure") != UsenetSidecar.REPAIRING) return false
    val key = header("X-Usenet-Repair") ?: return false
    awaitUsenetRepairThenReload(key)
    return true
}

/**
 * mpv does not show the engine's headers, so before an mpv error on a Usenet session is handled the
 * engine is asked whether the session's repair is still running. Returns whether the question was
 * asked: then playback waits for the repair, or [otherwise] handles the error as before.
 */
internal fun PlayerRuntimeController.checkUsenetRepairBeforeFailing(otherwise: () -> Unit): Boolean {
    val url = currentStreamUrl
    if (!UsenetSidecar.isSessionUrl(url)) return false
    if (usenetRepairWaitJob?.isActive == true) return true
    val sidecar = UsenetSidecar.peek() ?: return false
    usenetRepairWaitJob = scope.launch {
        val key = runCatching { sidecar.unfinishedRepair(url) }.getOrNull()
        if (key == null || url != currentStreamUrl) {
            usenetRepairWaitJob = null
            otherwise()
            return@launch
        }
        usenetRepairWaitJob = null
        awaitUsenetRepairThenReload(key)
    }
    return true
}

private fun PlayerRuntimeController.awaitUsenetRepairThenReload(key: String) {
    val url = currentStreamUrl
    val paused = userPausedManually
    val position = currentPlaybackPositionMs()?.takeIf { it > 0L } ?: _uiState.value.pendingSeekPosition
    usenetRepairWaitJob?.cancel()
    usenetRepairWaitJob = null
    val wait = scope.launch(start = CoroutineStart.LAZY) {
        val sidecar = UsenetSidecar.get(context)
        val progress = launch {
            sidecar.repairProgress.collect { state ->
                if (state != null && url == currentStreamUrl) {
                    setLoadingStatus("usenet_repair", state.message(context), progress = state.fraction, showOverlay = true)
                }
            }
        }
        val ok = try { sidecar.awaitRepair(key) } finally { progress.cancel() }
        Log.i(PlayerRuntimeController.TAG, "Usenet: PAR2 repair finished ok=$ok; playing on")
        if (url != currentStreamUrl) return@launch
        if (position != null && position > 0L) _uiState.update { it.copy(pendingSeekPosition = position) }
        reinitializeCurrentStream(startPaused = paused)
    }
    Log.i(PlayerRuntimeController.TAG, "Usenet: waiting for its PAR2 repair at position=${position ?: 0}ms")
    // The player would only keep asking for what is not there yet. Releasing it cancels the
    // player's jobs, so the wait starts after.
    releasePlayer(flushPlaybackState = false)
    usenetRepairWaitJob = wait
    _uiState.update {
        it.copy(error = null, isBuffering = true, showLoadingOverlay = true, showPauseOverlay = false)
    }
    wait.start()
}
