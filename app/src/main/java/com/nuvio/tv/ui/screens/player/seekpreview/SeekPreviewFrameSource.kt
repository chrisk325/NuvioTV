package com.nuvio.tv.ui.screens.player.seekpreview

import androidx.compose.ui.graphics.ImageBitmap

internal interface SeekPreviewFrameSource {
    fun frameAt(positionMs: Long, maxWidthPx: Int): ImageBitmap?

    /** Where in the video the last picture from [frameAt] really is, or null when that is not known. */
    val lastFramePositionMs: Long? get() = null

    fun cancel() = Unit

    fun close()
}

internal interface SeekPreviewFeed {
    fun want(positionMs: Long, showingMs: Long?)

    fun prepare()

    fun close()
}
