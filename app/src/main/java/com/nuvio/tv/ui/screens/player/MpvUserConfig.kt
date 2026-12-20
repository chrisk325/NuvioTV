package com.nuvio.tv.ui.screens.player

/**
 * The mpv.conf lines a user typed in settings, read the way mpv reads its own config file:
 * `key=value` (an optional leading `--`), a bare `flag` meaning `flag=yes`, `no-flag` meaning
 * `flag=no`, values in single or double quotes, and `#` comments. Each entry is handed to libmpv
 * as an option after the app's own, so the user's value wins.
 *
 * Profile sections (`[name]`) can only be defined by a real config file, so their lines are
 * skipped; `profile=name` still applies one of mpv's built-in profiles.
 */
internal data class MpvUserConfig(
    val options: List<Pair<String, String>>,
    val skippedLines: List<String>,
) {
    companion object {
        fun parse(text: String): MpvUserConfig {
            val options = mutableListOf<Pair<String, String>>()
            val skipped = mutableListOf<String>()
            var inProfileSection = false
            text.lineSequence().forEach { rawLine ->
                val line = stripComment(rawLine).trim()
                if (line.isEmpty()) return@forEach
                if (line.startsWith("[") && line.endsWith("]")) {
                    inProfileSection = line.substring(1, line.length - 1).trim() != "default"
                    if (inProfileSection) skipped += line
                    return@forEach
                }
                if (inProfileSection) {
                    skipped += line
                    return@forEach
                }
                val entry = parseEntry(line)
                if (entry == null) skipped += line else options += entry
            }
            return MpvUserConfig(options, skipped)
        }

        private fun parseEntry(line: String): Pair<String, String>? {
            val body = line.removePrefix("--")
            val separator = body.indexOf('=')
            if (separator < 0) {
                val flag = body.trim()
                if (!flag.isOptionName()) return null
                return if (flag.startsWith("no-") && flag.length > 3) {
                    flag.removePrefix("no-") to "no"
                } else {
                    flag to "yes"
                }
            }
            val key = body.substring(0, separator).trim()
            if (!key.isOptionName()) return null
            return key to unquote(body.substring(separator + 1).trim())
        }

        private fun String.isOptionName(): Boolean =
            isNotEmpty() && all { it.isLetterOrDigit() || it == '-' || it == '_' || it == '/' || it == '.' }

        private fun unquote(value: String): String =
            if (value.length >= 2 && (value.first() == '"' || value.first() == '\'') && value.last() == value.first()) {
                value.substring(1, value.length - 1)
            } else {
                value
            }

        /** Cuts a `#` comment, keeping a `#` inside a value that starts with a quote. */
        private fun stripComment(line: String): String {
            var searchFrom = 0
            val separator = line.indexOf('=')
            if (separator >= 0 && line.indexOf('#') !in 0 until separator) {
                val valueStart = (separator + 1 until line.length).firstOrNull { !line[it].isWhitespace() }
                val quote = valueStart?.let(line::get)
                if (valueStart != null && (quote == '"' || quote == '\'')) {
                    val closing = line.indexOf(quote, valueStart + 1)
                    searchFrom = if (closing < 0) line.length else closing + 1
                }
            }
            val comment = line.indexOf('#', searchFrom)
            return if (comment < 0) line else line.substring(0, comment)
        }
    }
}
