package com.nuvio.tv.core.vpn

/**
 * A WireGuard `.conf` file of the kind VPN services give out (wg-quick format), read only as
 * far as the app needs: to say what is wrong with one before saving it, to show where it
 * connects, and to turn it into the tunnel the app runs for itself.
 */
object WireGuardConfigText {
    /** Far more than any real file; a paste of something else is refused early. */
    const val MAX_LENGTH = 16 * 1024

    data class Summary(
        val endpoint: String,
        val addresses: List<String>,
        val peers: Int,
    )

    enum class Problem {
        EMPTY,
        TOO_LONG,
        NO_INTERFACE,
        NO_PRIVATE_KEY,
        NO_ADDRESS,
        NO_PEER,
        NO_PUBLIC_KEY,
        NO_ENDPOINT,
        NO_ALLOWED_IPS,
    }

    sealed interface Check {
        data class Valid(val summary: Summary) : Check
        data class Invalid(val problem: Problem) : Check
    }

    /**
     * Every IPv4 address but the private ranges (10/8, 172.16/12, 192.168/16), link-local
     * (169.254/16) and multicast and reserved (224/3), so the local network stays reachable.
     */
    val PUBLIC_IPV4_RANGES: List<String> = listOf(
        "0.0.0.0/5", "8.0.0.0/7", "11.0.0.0/8", "12.0.0.0/6", "16.0.0.0/4", "32.0.0.0/3",
        "64.0.0.0/2", "128.0.0.0/3", "160.0.0.0/5", "168.0.0.0/8", "169.0.0.0/9", "169.128.0.0/10",
        "169.192.0.0/11", "169.224.0.0/12", "169.240.0.0/13", "169.248.0.0/14", "169.252.0.0/15", "169.255.0.0/16",
        "170.0.0.0/7", "172.0.0.0/12", "172.32.0.0/11", "172.64.0.0/10", "172.128.0.0/9", "173.0.0.0/8",
        "174.0.0.0/7", "176.0.0.0/4", "192.0.0.0/9", "192.128.0.0/11", "192.160.0.0/13", "192.169.0.0/16",
        "192.170.0.0/15", "192.172.0.0/14", "192.176.0.0/12", "192.192.0.0/10", "193.0.0.0/8", "194.0.0.0/7",
        "196.0.0.0/6", "200.0.0.0/5", "208.0.0.0/4",
    )

    /** wg-quick's own keys, which only its script reads; the tunnel library refuses them. */
    private val WG_QUICK_ONLY_KEYS = setOf(
        "preup", "postup", "predown", "postdown", "table", "saveconfig", "fwmark",
    )

    private val APPLICATION_KEYS = setOf("includedapplications", "excludedapplications")

    private enum class Section { NONE, INTERFACE, PEER, OTHER }

    private data class Line(val raw: String, val section: Section, val key: String?, val value: String)

    private fun lines(text: String): List<Line> {
        var section = Section.NONE
        return text.lineSequence().map { raw ->
            val content = raw.substringBefore('#').trim()
            if (content.startsWith('[') && content.endsWith(']')) {
                section = when (content.substring(1, content.length - 1).trim().lowercase()) {
                    "interface" -> Section.INTERFACE
                    "peer" -> Section.PEER
                    else -> Section.OTHER
                }
                Line(raw, section, null, "")
            } else {
                val separator = content.indexOf('=')
                if (separator <= 0) {
                    Line(raw, section, null, "")
                } else {
                    Line(
                        raw = raw,
                        section = section,
                        key = content.substring(0, separator).trim().lowercase(),
                        value = content.substring(separator + 1).trim(),
                    )
                }
            }
        }.toList()
    }

    private fun splitList(value: String): List<String> =
        value.split(',').map(String::trim).filter(String::isNotEmpty)

    fun check(text: String): Check {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) return Check.Invalid(Problem.EMPTY)
        if (trimmed.length > MAX_LENGTH) return Check.Invalid(Problem.TOO_LONG)
        val parsed = lines(trimmed)
        val headers = parsed.filter { it.key == null && it.raw.trim().startsWith('[') }
        if (headers.none { it.section == Section.INTERFACE }) return Check.Invalid(Problem.NO_INTERFACE)
        val interfaceKeys = parsed.filter { it.section == Section.INTERFACE && it.key != null }
        if (interfaceKeys.none { it.key == "privatekey" && it.value.isNotEmpty() }) {
            return Check.Invalid(Problem.NO_PRIVATE_KEY)
        }
        val addresses = interfaceKeys.filter { it.key == "address" }.flatMap { splitList(it.value) }
        if (addresses.isEmpty()) return Check.Invalid(Problem.NO_ADDRESS)

        val peers = peerBlocks(parsed)
        if (peers.isEmpty()) return Check.Invalid(Problem.NO_PEER)
        if (peers.any { peer -> peer.none { it.key == "publickey" && it.value.isNotEmpty() } }) {
            return Check.Invalid(Problem.NO_PUBLIC_KEY)
        }
        val endpoints = peers.mapNotNull { peer -> peer.firstOrNull { it.key == "endpoint" }?.value?.takeIf(String::isNotEmpty) }
        // The app dials out; a peer it cannot find on its own is of no use to it.
        if (endpoints.size != peers.size) return Check.Invalid(Problem.NO_ENDPOINT)
        if (peers.any { peer -> peer.none { it.key == "allowedips" && splitList(it.value).isNotEmpty() } }) {
            return Check.Invalid(Problem.NO_ALLOWED_IPS)
        }
        return Check.Valid(Summary(endpoint = endpoints.first(), addresses = addresses, peers = peers.size))
    }

    private fun peerBlocks(parsed: List<Line>): List<List<Line>> {
        val blocks = mutableListOf<MutableList<Line>>()
        parsed.forEach { line ->
            if (line.key == null && line.section == Section.PEER && line.raw.trim().startsWith('[')) {
                blocks += mutableListOf<Line>()
            } else if (line.section == Section.PEER && line.key != null) {
                blocks.lastOrNull()?.add(line)
            }
        }
        return blocks
    }

    /**
     * The file as the app's tunnel uses it:
     * - only [packageName]'s traffic enters it (the file's own application lists are dropped),
     * - wg-quick's script-only keys are dropped,
     * - with [bypassLocalNetwork], a peer that takes all IPv4 traffic leaves the local network
     *   out, but keeps the file's DNS servers in, so names are still looked up through it.
     */
    fun forApp(text: String, packageName: String, bypassLocalNetwork: Boolean): String {
        val parsed = lines(text.trim())
        val dnsV4 = parsed
            .filter { it.section == Section.INTERFACE && it.key == "dns" }
            .flatMap { splitList(it.value) }
            .filter(::isIpv4)
        val output = StringBuilder()
        parsed.forEach { line ->
            val key = line.key
            when {
                key == null -> {
                    output.appendLine(line.raw.trimEnd())
                    if (line.section == Section.INTERFACE && line.raw.trim().startsWith('[')) {
                        output.appendLine("IncludedApplications = $packageName")
                    }
                }
                line.section == Section.INTERFACE && (key in APPLICATION_KEYS || key in WG_QUICK_ONLY_KEYS) -> Unit
                line.section == Section.PEER && key == "allowedips" && bypassLocalNetwork -> {
                    val ranges = splitList(line.value)
                    if (ranges.any { it == "0.0.0.0/0" }) {
                        val rewritten = (ranges.filter { it != "0.0.0.0/0" } +
                            PUBLIC_IPV4_RANGES +
                            dnsV4.map { "$it/32" }).distinct()
                        output.appendLine("AllowedIPs = ${rewritten.joinToString(", ")}")
                    } else {
                        output.appendLine(line.raw.trimEnd())
                    }
                }
                else -> output.appendLine(line.raw.trimEnd())
            }
        }
        return output.toString()
    }

    private fun isIpv4(value: String): Boolean {
        val parts = value.split('.')
        return parts.size == 4 && parts.all { part -> part.toIntOrNull()?.let { it in 0..255 } == true && part.isNotEmpty() }
    }
}
