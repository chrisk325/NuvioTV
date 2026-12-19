package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

class CinemaTransportTest {
    @Test fun unknownDurationDoesNotPaintProgress() {
        assertEquals(CinemaTransportSegments(0f, 0f), cinemaTransportSegments(400, 500, 0))
    }

    @Test fun separatesPlayedAndBufferedTime() {
        assertEquals(CinemaTransportSegments(0.25f, 0.75f), cinemaTransportSegments(250, 750, 1000))
    }

    @Test fun staleBufferAfterSeekCannotCoverPlayedContent() {
        assertEquals(CinemaTransportSegments(0.8f, 0.8f), cinemaTransportSegments(800, 100, 1000))
    }

    @Test fun clampsBothEnds() {
        assertEquals(CinemaTransportSegments(0f, 1f), cinemaTransportSegments(-1, 1200, 1000))
        assertEquals(CinemaTransportSegments(1f, 1f), cinemaTransportSegments(1200, 0, 1000))
    }
}
