package com.nuvio.shared.usenet

import io.ktor.http.URLBuilder
import io.ktor.http.Url
import io.ktor.http.decodeURLQueryComponent
import io.ktor.http.takeFrom

/**
 * What Torznab adds to Newznab (Android's TorznabProtocol): torrents instead of NZBs. Releases are
 * read by [NewznabProtocol.releases]; this reads their links and info hashes.
 */
object TorznabProtocol {
    /** Where a release is downloaded from and, when its link says, its info hash and magnet. */
    data class Link(val download: String, val infoHash: String?, val magnet: String?)

    fun isTorrentEnclosure(type: String, url: String): Boolean =
        type.contains("bittorrent", ignoreCase = true) || url.startsWith("magnet:", ignoreCase = true) ||
            (type.isBlank() && url.isNotBlank())

    /**
     * The release's link: its magnet when it has one (it identifies the torrent with no further request),
     * otherwise its .torrent download, resolved against [endpoint]. Null when it has neither.
     */
    fun link(endpoint: Url?, magnetUrl: String?, enclosureUrl: String?, link: String?): Link? {
        val candidates = listOfNotNull(magnetUrl, enclosureUrl, link).map { it.trim() }.filter { it.isNotEmpty() }
        candidates.firstOrNull { it.startsWith("magnet:", ignoreCase = true) }?.let { magnet ->
            val hash = magnetInfoHash(magnet)
            if (hash != null) return Link(magnet, hash, magnet)
        }
        val download = candidates.firstNotNullOfOrNull { candidate ->
            if (candidate.startsWith("magnet:", ignoreCase = true)) null else resolve(endpoint, candidate)
        } ?: return null
        return Link(download, null, null)
    }

    /** [link] against [base], as an http(s) URL; null for anything else. */
    internal fun resolve(base: Url?, link: String): String? {
        val url = runCatching {
            if (link.startsWith("http://", true) || link.startsWith("https://", true) || base == null) Url(link).toString()
            else URLBuilder(base).takeFrom(link).buildString()
        }.getOrNull() ?: return null
        return url.takeIf { it.startsWith("http://", true) || it.startsWith("https://", true) }
    }

    /** A Torznab infohash attribute as lowercase hex, or null when it is no valid hash. */
    fun infoHash(value: String?): String? = value?.trim()?.let(::normalizeHash)

    /** The BitTorrent v1 info hash a magnet link names (hex or base32), as lowercase hex. */
    fun magnetInfoHash(magnet: String): String? {
        if (!magnet.startsWith("magnet:", ignoreCase = true)) return null
        val query = magnet.substringAfter('?', "")
        return query.split('&').firstNotNullOfOrNull { part ->
            val pieces = part.split('=', limit = 2)
            if (pieces.size != 2 || !pieces[0].equals("xt", ignoreCase = true)) return@firstNotNullOfOrNull null
            val value = decode(pieces[1])
            if (!value.startsWith("urn:btih:", ignoreCase = true)) return@firstNotNullOfOrNull null
            normalizeHash(value.substring(9))
        }
    }

    /** The trackers a magnet link lists, in its order. */
    fun magnetTrackers(magnet: String?): List<String> {
        val query = magnet?.substringAfter('?', "") ?: return emptyList()
        return query.split('&').mapNotNull { part ->
            val pieces = part.split('=', limit = 2)
            if (pieces.size != 2 || !pieces[0].equals("tr", ignoreCase = true)) return@mapNotNull null
            decode(pieces[1]).trim().takeIf { it.isNotEmpty() }
        }.distinct()
    }

    private fun decode(value: String): String = runCatching { value.decodeURLQueryComponent(plusIsSpace = true) }.getOrDefault(value)

    /** 40 hex digits or 32 base32 letters, as lowercase hex. */
    private fun normalizeHash(value: String): String? {
        val text = value.trim()
        if (text.length == 40 && text.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return text.lowercase()
        if (text.length == 32) return base32ToHex(text.uppercase())
        return null
    }

    private fun base32ToHex(text: String): String? {
        val alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
        val out = StringBuilder(40)
        var buffer = 0L
        var bits = 0
        for (char in text) {
            val index = alphabet.indexOf(char).takeIf { it >= 0 } ?: return null
            buffer = (buffer shl 5) or index.toLong()
            bits += 5
            while (bits >= 4) {
                bits -= 4
                out.append("0123456789abcdef"[((buffer shr bits) and 0xF).toInt()])
            }
        }
        return out.toString().takeIf { it.length == 40 }
    }

    /**
     * The info hash of a .torrent file: the SHA-1 of its bencoded info dictionary, exactly as stored.
     * Null when [torrent] is no valid torrent file.
     */
    fun torrentInfoHash(torrent: ByteArray): String? = try {
        val reader = Bencode(torrent)
        if (reader.peek() != 'd'.code) null else {
            var range: IntRange? = null
            reader.pos++
            while (reader.peek() != 'e'.code) {
                val key = reader.string()
                val start = reader.pos
                reader.skip()
                if (key.contentEquals(INFO_KEY)) range = start until reader.pos
            }
            range?.let { info ->
                Sha1.digest(torrent.copyOfRange(info.first, info.last + 1))
                    .joinToString("") { (it.toInt() and 0xff).toString(16).padStart(2, '0') }
            }
        }
    } catch (_: Exception) { null }

    private val INFO_KEY = "info".encodeToByteArray()

    /** Just enough of bencode to find the info dictionary's bytes; nesting is bounded. */
    private class Bencode(val data: ByteArray) {
        var pos = 0
        fun peek(): Int = if (pos < data.size) data[pos].toInt() and 0xFF else error("Truncated torrent")

        fun string(): ByteArray {
            var length = 0L
            while (peek() != ':'.code) {
                val digit = peek() - '0'.code
                require(digit in 0..9) { "Invalid torrent" }
                length = length * 10 + digit
                require(length <= data.size) { "Invalid torrent" }
                pos++
            }
            pos++
            val end = pos + length.toInt()
            require(end <= data.size) { "Truncated torrent" }
            return data.copyOfRange(pos, end).also { pos = end }
        }

        fun skip(depth: Int = 0) {
            require(depth < 64) { "Torrent nested too deeply" }
            when (peek()) {
                'i'.code -> { while (peek() != 'e'.code) pos++; pos++ }
                'l'.code -> { pos++; while (peek() != 'e'.code) skip(depth + 1); pos++ }
                'd'.code -> { pos++; while (peek() != 'e'.code) { string(); skip(depth + 1) }; pos++ }
                else -> string()
            }
        }
    }
}

/** SHA-1, for torrent info hashes (no platform crypto in common code). */
internal object Sha1 {
    fun digest(input: ByteArray): ByteArray {
        var h0 = 0x67452301; var h1 = 0xEFCDAB89.toInt(); var h2 = 0x98BADCFE.toInt(); var h3 = 0x10325476; var h4 = 0xC3D2E1F0.toInt()
        val bitLength = input.size.toLong() * 8
        val padded = ((input.size + 9 + 63) / 64) * 64
        val message = ByteArray(padded)
        input.copyInto(message)
        message[input.size] = 0x80.toByte()
        for (i in 0 until 8) message[padded - 1 - i] = (bitLength ushr (8 * i)).toByte()
        val w = IntArray(80)
        for (block in 0 until padded / 64) {
            for (t in 0 until 16) {
                val o = block * 64 + t * 4
                w[t] = ((message[o].toInt() and 0xff) shl 24) or ((message[o + 1].toInt() and 0xff) shl 16) or
                    ((message[o + 2].toInt() and 0xff) shl 8) or (message[o + 3].toInt() and 0xff)
            }
            for (t in 16 until 80) w[t] = (w[t - 3] xor w[t - 8] xor w[t - 14] xor w[t - 16]).rotateLeft(1)
            var a = h0; var b = h1; var c = h2; var d = h3; var e = h4
            for (t in 0 until 80) {
                val (f, k) = when {
                    t < 20 -> ((b and c) or (b.inv() and d)) to 0x5A827999
                    t < 40 -> (b xor c xor d) to 0x6ED9EBA1
                    t < 60 -> ((b and c) or (b and d) or (c and d)) to 0x8F1BBCDC.toInt()
                    else -> (b xor c xor d) to 0xCA62C1D6.toInt()
                }
                val temp = a.rotateLeft(5) + f + e + k + w[t]
                e = d; d = c; c = b.rotateLeft(30); b = a; a = temp
            }
            h0 += a; h1 += b; h2 += c; h3 += d; h4 += e
        }
        val out = ByteArray(20)
        for ((i, h) in intArrayOf(h0, h1, h2, h3, h4).withIndex()) {
            out[i * 4] = (h ushr 24).toByte(); out[i * 4 + 1] = (h ushr 16).toByte()
            out[i * 4 + 2] = (h ushr 8).toByte(); out[i * 4 + 3] = h.toByte()
        }
        return out
    }
}
