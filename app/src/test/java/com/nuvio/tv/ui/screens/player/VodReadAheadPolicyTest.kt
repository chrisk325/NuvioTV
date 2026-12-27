package com.nuvio.tv.ui.screens.player

import androidx.media3.common.util.UnstableApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@UnstableApi
class VodReadAheadPolicyTest {

    private val limitMs = VodReadAhead.ramLimitMs(VodReadAhead.DEFAULT_START_BUFFER_SECONDS)

    private fun mayDownload(
        aheadMs: Long,
        was: Boolean = false,
        paused: Boolean = false,
        ramFull: Boolean = false
    ) = VodReadAhead.mayDownload(was, paused, ramFull, aheadMs, limitMs)

    @Test
    fun `memory holds ten seconds by default and never less`() {
        assertEquals(10_000L, limitMs)
        assertEquals(10_000L, VodReadAhead.ramLimitMs(0))
        assertEquals(30_000L, VodReadAhead.ramLimitMs(30))
    }

    @Test
    fun `storage takes over before memory reaches its limit`() {
        assertFalse(mayDownload(aheadMs = 5_000))
        assertTrue(VodReadAhead.startAboveMs(limitMs) < limitMs)
        assertTrue(mayDownload(aheadMs = 9_000))
    }

    @Test
    fun `a byte budget that fills early still starts storage`() {
        assertFalse(mayDownload(aheadMs = 6_000))
        assertTrue(mayDownload(aheadMs = 6_000, ramFull = true))
    }

    @Test
    fun `once running it stands aside only when memory runs low`() {
        assertTrue(mayDownload(aheadMs = 5_000, was = true))
        assertFalse(mayDownload(aheadMs = 3_000, was = true))
        assertTrue(mayDownload(aheadMs = 0, paused = true))
    }

    @Test
    fun `memory buffers normally again when storage cannot carry the rest`() {
        assertTrue(VodReadAhead.storageCarries(canRun = false, sinceStartMs = 1_000, failuresInARow = 0))
        assertFalse(VodReadAhead.storageCarries(canRun = false, sinceStartMs = 20_000, failuresInARow = 0))
        assertTrue(VodReadAhead.storageCarries(canRun = true, sinceStartMs = 20_000, failuresInARow = 2))
        assertFalse(VodReadAhead.storageCarries(canRun = true, sinceStartMs = 20_000, failuresInARow = 3))
    }
}
