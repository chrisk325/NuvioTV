package com.nuvio.tv.core.usenet

/**
 * The proxy indexer traffic goes through, so indexers see one address, the proxy's,
 * instead of whichever network the device is on. Searches and NZB downloads use it;
 * Usenet providers are still reached directly.
 */
data class IndexerProxy(
    val type: Type,
    val host: String,
    val port: Int,
    val username: String = "",
    val password: String = "",
) {
    enum class Type(val scheme: String, val defaultPort: Int) {
        HTTP("http", 80),
        /** The proxy resolves names, so lookups never leave the device either. */
        SOCKS5("socks5h", 1080),
    }

    val hasCredentials: Boolean get() = username.isNotEmpty()

    /** The form the engine and storage use, credentials included. */
    fun url(): String = buildString {
        append(type.scheme).append("://")
        if (hasCredentials) {
            append(encode(username))
            if (password.isNotEmpty()) append(':').append(encode(password))
            append('@')
        }
        append(if (':' in host) "[$host]" else host).append(':').append(port)
    }

    /** Safe to show: never includes the credentials. */
    fun displayName(): String = "${type.scheme}://${if (':' in host) "[$host]" else host}:$port"

    companion object {
        /**
         * Reads `http://host:port`, `socks5://host:port` or `socks5h://...`, optionally with
         * `user:password@`; null for anything else. `socks5` is read as `socks5h`: the proxy
         * resolves names, so the indexer's name is not looked up from the device.
         */
        fun parse(raw: String): IndexerProxy? {
            val text = raw.trim()
            if (text.isEmpty() || text.length > 2048 || text.any { it <= ' ' || it == '\u007f' }) return null
            val schemeEnd = text.indexOf("://").takeIf { it > 0 } ?: return null
            val type = when (text.substring(0, schemeEnd).lowercase()) {
                "http" -> Type.HTTP
                "socks5", "socks5h" -> Type.SOCKS5
                else -> return null
            }
            var rest = text.substring(schemeEnd + 3).removeSuffix("/")
            if (rest.any { it == '/' || it == '?' || it == '#' }) return null
            var username = ""
            var password = ""
            val at = rest.lastIndexOf('@')
            if (at >= 0) {
                val info = rest.substring(0, at)
                rest = rest.substring(at + 1)
                val colon = info.indexOf(':')
                username = decode(if (colon >= 0) info.substring(0, colon) else info) ?: return null
                password = if (colon >= 0) decode(info.substring(colon + 1)) ?: return null else ""
                if (username.isEmpty() || (username + password).any { it < ' ' || it == '\u007f' }) return null
                if (username.length > 255 || password.length > 255) return null
            }
            val host: String
            val portText: String?
            if (rest.startsWith("[")) {
                val close = rest.indexOf(']').takeIf { it > 1 } ?: return null
                host = rest.substring(1, close)
                if (!host.all { it.isLetterOrDigit() || it == ':' || it == '.' } || ':' !in host) return null
                val after = rest.substring(close + 1)
                portText = when {
                    after.isEmpty() -> null
                    after.startsWith(":") -> after.substring(1)
                    else -> return null
                }
            } else {
                val colon = rest.lastIndexOf(':')
                host = (if (colon >= 0) rest.substring(0, colon) else rest).lowercase()
                portText = if (colon >= 0) rest.substring(colon + 1) else null
                if (host.isEmpty() || host.length > 253 || host.startsWith('.') || host.startsWith('-') ||
                    !host.all { it in 'a'..'z' || it in '0'..'9' || it == '.' || it == '-' || it == '_' }) return null
            }
            val port = when (portText) {
                null -> type.defaultPort
                else -> portText.takeIf { it.isNotEmpty() && it.length <= 5 && it.all(Char::isDigit) }?.toInt()
                    ?.takeIf { it in 1..65535 } ?: return null
            }
            return IndexerProxy(type, host, port, username, password)
        }

        private const val UNRESERVED = "-._~"

        private fun encode(value: String): String = buildString {
            for (byte in value.encodeToByteArray()) {
                val c = (byte.toInt() and 0xff).toChar()
                if (c in 'A'..'Z' || c in 'a'..'z' || c in '0'..'9' || c in UNRESERVED) append(c)
                else append('%').append(HEX[(byte.toInt() shr 4) and 0xf]).append(HEX[byte.toInt() and 0xf])
            }
        }

        private fun decode(value: String): String? {
            val bytes = ArrayList<Byte>(value.length)
            var i = 0
            while (i < value.length) {
                val c = value[i]
                if (c == '%') {
                    val hex = value.substring(i + 1, minOf(i + 3, value.length))
                    if (hex.length != 2) return null
                    bytes += (hex.toIntOrNull(16) ?: return null).toByte()
                    i += 3
                } else {
                    c.toString().encodeToByteArray().forEach { bytes += it }
                    i++
                }
            }
            return bytes.toByteArray().decodeToString()
        }

        private const val HEX = "0123456789ABCDEF"
    }
}
