package com.nuvio.tv.core.player.libass

import org.junit.Assert.assertEquals
import org.junit.Test

class LibassCachesTest {
    private val gib = 1024L * 1024 * 1024

    @Test
    fun lowRamDevicesKeepSmallCaches() {
        assertEquals(LibassCaches.Limits(10_000, 64), LibassCaches.limitsFor(4 * gib, lowRamDevice = true))
        assertEquals(LibassCaches.Limits(10_000, 64), LibassCaches.limitsFor(gib, lowRamDevice = false))
    }

    @Test
    fun twoGbClassKeepsTheLibraryDefaults() {
        assertEquals(LibassCaches.Limits(10_000, 128), LibassCaches.limitsFor(2 * gib, lowRamDevice = false))
    }

    @Test
    fun unknownRamKeepsTheLibraryDefaults() {
        assertEquals(LibassCaches.Limits(10_000, 128), LibassCaches.limitsFor(0, lowRamDevice = false))
    }

    @Test
    fun biggerDevicesKeepMore() {
        // A "4 GB" box reports a little under 4 GiB.
        assertEquals(LibassCaches.Limits(20_000, 192), LibassCaches.limitsFor(3_800L * 1024 * 1024, lowRamDevice = false))
        assertEquals(LibassCaches.Limits(20_000, 256), LibassCaches.limitsFor(8 * gib, lowRamDevice = false))
    }
}
