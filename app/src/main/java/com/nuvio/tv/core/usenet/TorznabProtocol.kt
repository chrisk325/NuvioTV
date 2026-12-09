package com.nuvio.tv.core.usenet

import java.net.URLDecoder
import java.security.MessageDigest
import java.util.Locale
import okhttp3.HttpUrl

/**
 * What Torznab adds to Newznab: torrents instead of NZBs. Releases are read by
 * [NewznabProtocol.releases]; this reads their links and info hashes. Independent of Android.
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
    fun link(endpoint: HttpUrl, magnetUrl: String?, enclosureUrl: String?, link: String?): Link? {
        val candidates = listOfNotNull(magnetUrl, enclosureUrl, link).map { it.trim() }.filter { it.isNotEmpty() }
        candidates.firstOrNull { it.startsWith("magnet:", ignoreCase = true) }?.let { magnet ->
            val hash = magnetInfoHash(magnet) ?: return@let
            return Link(magnet, hash, magnet)
        }
        val download = candidates.firstNotNullOfOrNull { candidate ->
            if (candidate.startsWith("magnet:", ignoreCase = true)) null else endpoint.resolve(candidate)?.toString()
        } ?: return null
        return Link(download, null, null)
    }

    /** A Torznab infohash attribute as lowercase hex, or null when it is no valid hash. */
    fun infoHash(value: String?): String? = value?.trim()?.let(::normalizeHash)

    /** The BitTorrent v1 info hash a magnet link names (hex or base32), as lowercase hex. */
    fun magnetInfoHash(magnet: String): String? {
        if (!magnet.startsWith("magnet:", ignoreCase = true)) return null
        val query = magnet.substringAfter('?', "")
        return query.split('&').firstNotNullOfOrNull { part ->
            val (key, raw) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@firstNotNullOfOrNull null
            if (!key.equals("xt", ignoreCase = true)) return@firstNotNullOfOrNull null
            val value = runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrDefault(raw)
            if (!value.startsWith("urn:btih:", ignoreCase = true)) return@firstNotNullOfOrNull null
            normalizeHash(value.substring(9))
        }
    }

    /** The trackers a magnet link lists, in its order. */
    fun magnetTrackers(magnet: String?): List<String> {
        val query = magnet?.substringAfter('?', "") ?: return emptyList()
        return query.split('&').mapNotNull { part ->
            val (key, raw) = part.split('=', limit = 2).takeIf { it.size == 2 } ?: return@mapNotNull null
            if (!key.equals("tr", ignoreCase = true)) return@mapNotNull null
            runCatching { URLDecoder.decode(raw, "UTF-8") }.getOrNull()?.trim()?.takeIf { it.isNotEmpty() }
        }.distinct()
    }

    /** 40 hex digits or 32 base32 letters, as lowercase hex. */
    private fun normalizeHash(value: String): String? {
        val text = value.trim()
        if (text.length == 40 && text.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' }) return text.lowercase(Locale.ROOT)
        if (text.length == 32) return base32ToHex(text.uppercase(Locale.ROOT))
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
                MessageDigest.getInstance("SHA-1").digest(torrent.copyOfRange(info.first, info.last + 1))
                    .joinToString("") { "%02x".format(it) }
            }
        }
    } catch (_: Exception) { null }

    private val INFO_KEY = "info".toByteArray()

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
