package com.nuvio.tv.core.usenet

import org.junit.Assert.assertEquals
import org.junit.Test

class UsenetEngineMemoryTest {

    private fun targets(deviceMemoryMb: Int) = listOf("low-memory", "balanced", "throughput")
        .map { UsenetEngineMemory.memoryMiB(it, deviceMemoryMb) }

    @Test
    fun `2 GB and unknown devices keep the small targets`() {
        assertEquals(listOf(96, 144, 224), targets(0))
        assertEquals(listOf(96, 144, 224), targets(1_950))
    }

    @Test
    fun `a 3 GB device, which reports less, gets the middle targets`() {
        assertEquals(listOf(128, 224, 256), targets(2_850))
    }

    @Test
    fun `larger devices keep the large targets`() {
        assertEquals(listOf(128, 320, 320), targets(3_072))
        assertEquals(listOf(128, 320, 512), targets(4_096))
    }
}
