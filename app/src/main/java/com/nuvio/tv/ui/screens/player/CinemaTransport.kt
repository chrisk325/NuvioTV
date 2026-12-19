package com.nuvio.tv.ui.screens.player

internal data class CinemaTransportSegments(val played: Float, val buffered: Float)

internal fun cinemaTransportSegments(playedMs: Long, bufferedMs: Long, durationMs: Long): CinemaTransportSegments {
    if (durationMs <= 0L) return CinemaTransportSegments(0f, 0f)
    val played = playedMs.coerceIn(0L, durationMs)
    val buffered = bufferedMs.coerceIn(played, durationMs)
    return CinemaTransportSegments(played.toFloat() / durationMs, buffered.toFloat() / durationMs)
}
