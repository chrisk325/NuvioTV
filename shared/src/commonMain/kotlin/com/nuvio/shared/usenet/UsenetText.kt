package com.nuvio.shared.usenet

import com.nuvio.shared.util.currentTimeMillis

/** SHA-256 in common code (state keys and remembered releases are kept as hashes, never as URLs or keys). */
internal object Sha256 {
    private val K = longArrayOf(
        0x428a2f98L, 0x71374491L, 0xb5c0fbcfL, 0xe9b5dba5L, 0x3956c25bL, 0x59f111f1L, 0x923f82a4L, 0xab1c5ed5L,
        0xd807aa98L, 0x12835b01L, 0x243185beL, 0x550c7dc3L, 0x72be5d74L, 0x80deb1feL, 0x9bdc06a7L, 0xc19bf174L,
        0xe49b69c1L, 0xefbe4786L, 0x0fc19dc6L, 0x240ca1ccL, 0x2de92c6fL, 0x4a7484aaL, 0x5cb0a9dcL, 0x76f988daL,
        0x983e5152L, 0xa831c66dL, 0xb00327c8L, 0xbf597fc7L, 0xc6e00bf3L, 0xd5a79147L, 0x06ca6351L, 0x14292967L,
        0x27b70a85L, 0x2e1b2138L, 0x4d2c6dfcL, 0x53380d13L, 0x650a7354L, 0x766a0abbL, 0x81c2c92eL, 0x92722c85L,
        0xa2bfe8a1L, 0xa81a664bL, 0xc24b8b70L, 0xc76c51a3L, 0xd192e819L, 0xd6990624L, 0xf40e3585L, 0x106aa070L,
        0x19a4c116L, 0x1e376c08L, 0x2748774cL, 0x34b0bcb5L, 0x391c0cb3L, 0x4ed8aa4aL, 0x5b9cca4fL, 0x682e6ff3L,
        0x748f82eeL, 0x78a5636fL, 0x84c87814L, 0x8cc70208L, 0x90befffaL, 0xa4506cebL, 0xbef9a3f7L, 0xc67178f2L
    ).map { it.toInt() }.toIntArray()

    fun digest(input: ByteArray): ByteArray {
        val h = longArrayOf(0x6a09e667L, 0xbb67ae85L, 0x3c6ef372L, 0xa54ff53aL, 0x510e527fL, 0x9b05688cL, 0x1f83d9abL, 0x5be0cd19L).map { it.toInt() }.toIntArray()
        val bitLength = input.size.toLong() * 8
        val padded = ((input.size + 9 + 63) / 64) * 64
        val message = ByteArray(padded)
        input.copyInto(message)
        message[input.size] = 0x80.toByte()
        for (i in 0 until 8) message[padded - 1 - i] = (bitLength ushr (8 * i)).toByte()
        val w = IntArray(64)
        for (block in 0 until padded / 64) {
            for (t in 0 until 16) {
                val o = block * 64 + t * 4
                w[t] = ((message[o].toInt() and 0xff) shl 24) or ((message[o + 1].toInt() and 0xff) shl 16) or
                    ((message[o + 2].toInt() and 0xff) shl 8) or (message[o + 3].toInt() and 0xff)
            }
            for (t in 16 until 64) {
                val s0 = w[t - 15].rotateRight(7) xor w[t - 15].rotateRight(18) xor (w[t - 15] ushr 3)
                val s1 = w[t - 2].rotateRight(17) xor w[t - 2].rotateRight(19) xor (w[t - 2] ushr 10)
                w[t] = w[t - 16] + s0 + w[t - 7] + s1
            }
            var a = h[0]; var b = h[1]; var c = h[2]; var d = h[3]
            var e = h[4]; var f = h[5]; var g = h[6]; var hh = h[7]
            for (t in 0 until 64) {
                val s1 = e.rotateRight(6) xor e.rotateRight(11) xor e.rotateRight(25)
                val ch = (e and f) xor (e.inv() and g)
                val t1 = hh + s1 + ch + K[t] + w[t]
                val s0 = a.rotateRight(2) xor a.rotateRight(13) xor a.rotateRight(22)
                val maj = (a and b) xor (a and c) xor (b and c)
                val t2 = s0 + maj
                hh = g; g = f; f = e; e = d + t1; d = c; c = b; b = a; a = t1 + t2
            }
            h[0] += a; h[1] += b; h[2] += c; h[3] += d; h[4] += e; h[5] += f; h[6] += g; h[7] += hh
        }
        val out = ByteArray(32)
        for (i in 0 until 8) for (j in 0 until 4) out[i * 4 + j] = (h[i] ushr (24 - 8 * j)).toByte()
        return out
    }

    fun hex(value: String): String = digest(value.encodeToByteArray()).joinToString("") {
        val v = it.toInt() and 0xff
        HEX[v shr 4].toString() + HEX[v and 15]
    }

    private const val HEX = "0123456789abcdef"
}

/** A small, tolerant XML reader for Newznab answers (RSS results, caps, errors). No DTDs or entities beyond the standard ones. */
internal class XmlElement(val name: String, val attributes: Map<String, String>) {
    val children = mutableListOf<XmlElement>()
    val text = StringBuilder()

    /** The local name, without a namespace prefix (newznab:attr → attr). */
    val localName: String get() = name.substringAfter(':')

    fun attr(name: String): String = attributes[name] ?: attributes.entries.firstOrNull { it.key.substringAfter(':') == name }?.value.orEmpty()

    /** Descendants with [local] as their local name, in document order. */
    fun all(local: String): List<XmlElement> {
        val out = mutableListOf<XmlElement>()
        fun walk(e: XmlElement) { for (c in e.children) { if (c.localName == local) out += c; walk(c) } }
        walk(this)
        return out
    }

    fun first(local: String): XmlElement? = all(local).firstOrNull()

    /** Direct child's text, like DOM getElementsByTagName(tag).item(0).textContent for an RSS item. */
    fun childText(local: String): String = first(local)?.textContent()?.trim().orEmpty()

    fun textContent(): String = buildString {
        append(text)
        for (c in children) append(c.textContent())
    }
}

internal object MiniXml {
    fun parse(xml: String): XmlElement {
        require(!xml.contains("<!DOCTYPE", true) && !xml.contains("<!ENTITY", true)) { "Invalid indexer XML" }
        var i = 0
        val n = xml.length
        val stack = ArrayDeque<XmlElement>()
        var root: XmlElement? = null
        while (i < n) {
            val lt = xml.indexOf('<', i)
            if (lt < 0) { stack.lastOrNull()?.text?.append(decode(xml.substring(i))); break }
            if (lt > i) stack.lastOrNull()?.text?.append(decode(xml.substring(i, lt)))
            when {
                xml.startsWith("<!--", lt) -> { val end = xml.indexOf("-->", lt + 4); i = if (end < 0) n else end + 3 }
                xml.startsWith("<![CDATA[", lt) -> {
                    val end = xml.indexOf("]]>", lt + 9)
                    val content = if (end < 0) xml.substring(lt + 9) else xml.substring(lt + 9, end)
                    stack.lastOrNull()?.text?.append(content)
                    i = if (end < 0) n else end + 3
                }
                xml.startsWith("<?", lt) -> { val end = xml.indexOf("?>", lt + 2); i = if (end < 0) n else end + 2 }
                xml.startsWith("<!", lt) -> { val end = xml.indexOf('>', lt + 2); i = if (end < 0) n else end + 1 }
                xml.startsWith("</", lt) -> {
                    val end = xml.indexOf('>', lt + 2); require(end >= 0) { "Invalid indexer XML" }
                    val name = xml.substring(lt + 2, end).trim()
                    // Tolerate stray closing tags: pop to the matching element.
                    val index = stack.indexOfLast { it.name == name }
                    if (index >= 0) while (stack.size > index) stack.removeLast()
                    i = end + 1
                }
                else -> {
                    var j = lt + 1
                    while (j < n && !xml[j].isWhitespace() && xml[j] != '>' && xml[j] != '/') j++
                    val name = xml.substring(lt + 1, j)
                    require(name.isNotEmpty()) { "Invalid indexer XML" }
                    val attributes = LinkedHashMap<String, String>()
                    var selfClosing = false
                    while (j < n) {
                        while (j < n && xml[j].isWhitespace()) j++
                        if (j >= n) break
                        if (xml[j] == '>') { j++; break }
                        if (xml[j] == '/') { selfClosing = true; j++; continue }
                        val start = j
                        while (j < n && xml[j] != '=' && !xml[j].isWhitespace() && xml[j] != '>' && xml[j] != '/') j++
                        val key = xml.substring(start, j)
                        while (j < n && xml[j].isWhitespace()) j++
                        if (j < n && xml[j] == '=') {
                            j++
                            while (j < n && xml[j].isWhitespace()) j++
                            if (j < n && (xml[j] == '"' || xml[j] == '\'')) {
                                val quote = xml[j]
                                val end = xml.indexOf(quote, j + 1)
                                require(end >= 0) { "Invalid indexer XML" }
                                attributes[key] = decode(xml.substring(j + 1, end))
                                j = end + 1
                            } else {
                                val s = j
                                while (j < n && !xml[j].isWhitespace() && xml[j] != '>') j++
                                attributes[key] = decode(xml.substring(s, j))
                            }
                        } else if (key.isNotEmpty()) attributes[key] = ""
                    }
                    val element = XmlElement(name, attributes)
                    val parent = stack.lastOrNull()
                    if (parent != null) parent.children += element else if (root == null) root = element
                    if (!selfClosing) stack.addLast(element)
                    i = j
                }
            }
        }
        return root ?: error("Invalid indexer XML")
    }

    fun decode(value: String): String {
        if ('&' !in value) return value
        val out = StringBuilder(value.length)
        var i = 0
        while (i < value.length) {
            val c = value[i]
            if (c == '&') {
                val end = value.indexOf(';', i)
                if (end > i && end - i <= 10) {
                    val entity = value.substring(i + 1, end)
                    val decoded = when {
                        entity == "amp" -> "&"; entity == "lt" -> "<"; entity == "gt" -> ">"
                        entity == "quot" -> "\""; entity == "apos" -> "'"
                        entity.startsWith("#x") || entity.startsWith("#X") -> entity.drop(2).toIntOrNull(16)?.let(::codePoint)
                        entity.startsWith("#") -> entity.drop(1).toIntOrNull()?.let(::codePoint)
                        else -> null
                    }
                    if (decoded != null) { out.append(decoded); i = end + 1; continue }
                }
            }
            out.append(c); i++
        }
        return out.toString()
    }

    private fun codePoint(cp: Int): String = when {
        cp < 0 || cp > 0x10FFFF -> ""
        cp < 0x10000 -> cp.toChar().toString()
        else -> {
            val v = cp - 0x10000
            charArrayOf((0xD800 + (v shr 10)).toChar(), (0xDC00 + (v and 0x3FF)).toChar()).concatToString()
        }
    }
}

/** Release-name spelling without java.text.Normalizer: Latin letters lose their accents. */
internal object LatinText {
    private val ACCENTED: Map<Char, Char> = buildMap {
        fun add(base: Char, chars: String) { for (c in chars) put(c, base) }
        add('a', "àáâãäåāăąǎȁȃȧạảấầẩẫậắằẳẵặ"); add('A', "ÀÁÂÃÄÅĀĂĄǍȀȂȦẠẢẤẦẨẪẬẮẰẲẴẶ")
        add('c', "çćĉċč"); add('C', "ÇĆĈĊČ")
        add('d', "ďḍ"); add('D', "ĎḌ")
        add('e', "èéêëēĕėęěȅȇẹẻẽếềểễệ"); add('E', "ÈÉÊËĒĔĖĘĚȄȆẸẺẼẾỀỂỄỆ")
        add('g', "ĝğġģǧ"); add('G', "ĜĞĠĢǦ")
        add('h', "ĥḥ"); add('H', "ĤḤ")
        add('i', "ìíîïĩīĭįǐȉȋịỉ"); add('I', "ÌÍÎÏĨĪĬĮİǏȈȊỊỈ")
        add('j', "ĵ"); add('J', "Ĵ")
        add('k', "ķǩ"); add('K', "ĶǨ")
        add('l', "ĺļľŀ"); add('L', "ĹĻĽĿ")
        add('n', "ñńņňǹṇ"); add('N', "ÑŃŅŇǸṆ")
        add('o', "òóôõöōŏőơǒȍȏọỏốồổỗộớờởỡợ"); add('O', "ÒÓÔÕÖŌŎŐƠǑȌȎỌỎỐỒỔỖỘỚỜỞỠỢ")
        add('r', "ŕŗřȑȓ"); add('R', "ŔŖŘȐȒ")
        add('s', "śŝşšșṣ"); add('S', "ŚŜŞŠȘṢ")
        add('t', "ţťțṭ"); add('T', "ŢŤȚṬ")
        add('u', "ùúûüũūŭůűųưǔǖǘǚǜȕȗụủứừửữự"); add('U', "ÙÚÛÜŨŪŬŮŰŲƯǓǕǗǙǛȔȖỤỦỨỪỬỮỰ")
        add('w', "ŵẁẃẅ"); add('W', "ŴẀẂẄ")
        add('y', "ýÿŷỳỹỷỵ"); add('Y', "ÝŸŶỲỸỶỴ")
        add('z', "źżžẓ"); add('Z', "ŹŻŽẒ")
    }

    /** Combining marks (U+0300–U+036F) after a Latin letter are dropped, as NFD + mark removal would. */
    fun withoutAccents(value: String): String = buildString {
        var afterLatin = false
        for (c in value) {
            if (c.code in 0x0300..0x036F) { if (!afterLatin) append(c); continue }
            val base = ACCENTED[c]
            append(base ?: c)
            afterLatin = isLatinLetter(c)
        }
    }

    fun isLatinLetter(c: Char): Boolean = c.isLetter() &&
        (c.code < 0x0250 || c.code in 0x1E00..0x1EFF || c.code in 0x2C60..0x2C7F || c.code in 0xA720..0xA7FF || c.code in 0xFF21..0xFF5A)
}

/** Dates as indexers write them: RFC 1123 (pubDate), ISO 8601, or epoch seconds / milliseconds. */
internal object UsenetDates {
    private val MONTHS = listOf("jan", "feb", "mar", "apr", "may", "jun", "jul", "aug", "sep", "oct", "nov", "dec")
    private val RFC = Regex("""(?:[A-Za-z]{3},\s*)?(\d{1,2})\s+([A-Za-z]{3})\s+(\d{4})\s+(\d{1,2}):(\d{2})(?::(\d{2}))?\s*([+-]\d{4}|[A-Za-z]{1,5})?""")
    private val ISO = Regex("""(\d{4})-(\d{2})-(\d{2})[T ](\d{2}):(\d{2})(?::(\d{2})(?:\.\d+)?)?\s*(Z|[+-]\d{2}:?\d{2})?""")

    fun parse(text: String): Long? {
        val value = text.trim()
        if (value.isEmpty()) return null
        RFC.matchEntire(value)?.let { m ->
            val month = MONTHS.indexOf(m.groupValues[2].lowercase()).takeIf { it >= 0 } ?: return null
            return epoch(m.groupValues[3].toInt(), month + 1, m.groupValues[1].toInt(), m.groupValues[4].toInt(),
                m.groupValues[5].toInt(), m.groupValues[6].toIntOrNull() ?: 0, zone(m.groupValues[7]))
        }
        ISO.matchEntire(value)?.let { m ->
            return epoch(m.groupValues[1].toInt(), m.groupValues[2].toInt(), m.groupValues[3].toInt(), m.groupValues[4].toInt(),
                m.groupValues[5].toInt(), m.groupValues[6].toIntOrNull() ?: 0, zone(m.groupValues[7]))
        }
        return value.toLongOrNull()?.takeIf { it > 0 && it < Long.MAX_VALUE / 1000 }?.let { if (it < 100000000000L) it * 1000 else it }
    }

    /** An HTTP Retry-After: seconds or an RFC 1123 date; milliseconds from now, null when absent or past. */
    fun retryAfterMs(value: String?): Long? {
        val text = value?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        text.toLongOrNull()?.let { return if (it > 0) it * 1000 else null }
        return parse(text)?.minus(currentTimeMillis())?.takeIf { it > 0 }
    }

    private fun zone(text: String): Long {
        val z = text.trim()
        if (z.isEmpty() || z.equals("GMT", true) || z.equals("UTC", true) || z.equals("UT", true) || z == "Z") return 0
        val m = Regex("""([+-])(\d{2}):?(\d{2})""").matchEntire(z) ?: return when (z.uppercase()) {
            "EST" -> -5 * 3600_000L; "EDT" -> -4 * 3600_000L; "CST" -> -6 * 3600_000L; "CDT" -> -5 * 3600_000L
            "MST" -> -7 * 3600_000L; "MDT" -> -6 * 3600_000L; "PST" -> -8 * 3600_000L; "PDT" -> -7 * 3600_000L
            else -> 0
        }
        val ms = (m.groupValues[2].toLong() * 60 + m.groupValues[3].toLong()) * 60_000L
        return if (m.groupValues[1] == "-") -ms else ms
    }

    private fun epoch(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int, offsetMs: Long): Long {
        // Days from civil (Howard Hinnant's algorithm).
        val y = if (month <= 2) year - 1 else year
        val era = (if (y >= 0) y else y - 399) / 400
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        val days = era.toLong() * 146097 + doe - 719468
        return ((days * 24 + hour) * 60 + minute) * 60_000L + second * 1000L - offsetMs
    }
}
