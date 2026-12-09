package com.nuvio.tv.core.vpn

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class WireGuardConfigTextTest {
    private val provider = """
        [Interface]
        # Device: test
        PrivateKey = yAnz5TF+lXXJte14tji3zlMNq+hd2rYUIgJBgB3fBmk=
        Address = 10.64.0.2/32, fc00:bbbb::2/128
        DNS = 10.64.0.1, example.internal
        PostUp = iptables -A OUTPUT -j DROP
        ExcludedApplications = com.example.other

        [Peer]
        PublicKey = xTIBA5rboUvnH4htodjb6e697QjLERt1NAB4mZqp8Dg=
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = vpn.example.com:51820
        PersistentKeepalive = 25
    """.trimIndent()

    @Test
    fun acceptsAProviderFile() {
        val check = WireGuardConfigText.check(provider)
        check as WireGuardConfigText.Check.Valid
        assertEquals("vpn.example.com:51820", check.summary.endpoint)
        assertEquals(listOf("10.64.0.2/32", "fc00:bbbb::2/128"), check.summary.addresses)
        assertEquals(1, check.summary.peers)
    }

    @Test
    fun namesWhatIsMissing() {
        fun problem(text: String) = (WireGuardConfigText.check(text) as WireGuardConfigText.Check.Invalid).problem
        assertEquals(WireGuardConfigText.Problem.EMPTY, problem("  "))
        assertEquals(WireGuardConfigText.Problem.NO_INTERFACE, problem("[Peer]\nPublicKey = x"))
        assertEquals(WireGuardConfigText.Problem.NO_PRIVATE_KEY, problem(provider.replace(Regex("PrivateKey.*"), "")))
        assertEquals(WireGuardConfigText.Problem.NO_ADDRESS, problem(provider.replace(Regex("Address.*"), "")))
        assertEquals(WireGuardConfigText.Problem.NO_PEER, problem(provider.substringBefore("[Peer]")))
        assertEquals(WireGuardConfigText.Problem.NO_ENDPOINT, problem(provider.replace(Regex("Endpoint.*"), "")))
        assertEquals(WireGuardConfigText.Problem.NO_ALLOWED_IPS, problem(provider.replace(Regex("AllowedIPs.*"), "")))
        assertEquals(WireGuardConfigText.Problem.TOO_LONG, problem(provider + "#".repeat(WireGuardConfigText.MAX_LENGTH)))
    }

    @Test
    fun onlyThisAppUsesTheTunnel() {
        val result = WireGuardConfigText.forApp(provider, "com.nuvio.tv", bypassLocalNetwork = false)
        assertTrue("IncludedApplications = com.nuvio.tv" in result)
        assertFalse("ExcludedApplications" in result)
        assertFalse("PostUp" in result)
        assertTrue("AllowedIPs = 0.0.0.0/0, ::/0" in result)
    }

    @Test
    fun keepsTheLocalNetworkOutsideButDnsInside() {
        val result = WireGuardConfigText.forApp(provider, "com.nuvio.tv", bypassLocalNetwork = true)
        val allowed = result.lineSequence().first { it.startsWith("AllowedIPs") }
            .substringAfter('=').split(',').map(String::trim)
        assertFalse("0.0.0.0/0" in allowed)
        assertTrue("::/0" in allowed)
        assertTrue("10.64.0.1/32" in allowed)
        assertTrue(WireGuardConfigText.PUBLIC_IPV4_RANGES.all { it in allowed })
    }

    @Test
    fun publicRangesLeaveOutExactlyThePrivateOnes() {
        fun covered(address: String): Boolean {
            fun value(ip: String) = ip.split('.').fold(0L) { acc, part -> acc * 256 + part.toLong() }
            val target = value(address)
            return WireGuardConfigText.PUBLIC_IPV4_RANGES.any { range ->
                val (network, bits) = range.split('/')
                val size = 1L shl (32 - bits.toInt())
                target >= value(network) && target < value(network) + size
            }
        }
        listOf("10.1.2.3", "172.16.0.1", "172.31.255.255", "192.168.1.10", "169.254.1.1", "239.255.255.250")
            .forEach { assertFalse(covered(it), it) }
        listOf("1.1.1.1", "8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.0.1", "100.64.0.1", "203.0.113.5")
            .forEach { assertTrue(covered(it), it) }
    }

    @Test
    fun leavesSplitTunnelsAlone() {
        val split = provider.replace("AllowedIPs = 0.0.0.0/0, ::/0", "AllowedIPs = 10.0.0.0/8")
        val result = WireGuardConfigText.forApp(split, "com.nuvio.tv", bypassLocalNetwork = true)
        assertTrue("AllowedIPs = 10.0.0.0/8" in result)
    }
}
