package com.nuvio.tv.data.trailer

import java.net.URI

private val YOUTUBE_VIDEO_ID_REGEX = Regex("^[a-zA-Z0-9_-]{11}$")

/**
 * Returns the YouTube video id for a bare id or a YouTube link
 * (youtu.be, youtube.com/watch?v=, /embed/, /shorts/, /live/), or null otherwise.
 */
internal fun extractYouTubeVideoId(input: String): String? {
    val trimmed = input.trim()
    if (trimmed.matches(YOUTUBE_VIDEO_ID_REGEX)) return trimmed
    return extractYouTubeVideoIdFromUrl(trimmed)
}

/** Returns the YouTube video id when [url] is a YouTube link, or null for any other url. */
internal fun extractYouTubeVideoIdFromUrl(url: String): String? {
    return runCatching {
        val uri = URI(url.trim())
        val host = uri.host?.lowercase()?.removePrefix("www.") ?: return@runCatching null
        if (!isYouTubeUrl(url)) return@runCatching null
        when {
            host == "youtu.be" -> {
                val id = uri.path?.trim('/')?.substringBefore('/')?.trim().orEmpty()
                id.takeIf { it.matches(YOUTUBE_VIDEO_ID_REGEX) }
            }

            else -> {
                val path = uri.path.orEmpty()
                val query = uri.rawQuery.orEmpty()

                if (path.startsWith("/watch")) {
                    query.split("&")
                        .asSequence()
                        .mapNotNull { entry ->
                            val index = entry.indexOf('=')
                            if (index <= 0) return@mapNotNull null
                            val key = entry.substring(0, index)
                            val value = entry.substring(index + 1)
                            if (key == "v") value else null
                        }
                        .firstOrNull { it.matches(YOUTUBE_VIDEO_ID_REGEX) }
                } else {
                    val segments = path.trim('/').split("/")
                    val candidate = when (segments.firstOrNull()?.lowercase()) {
                        "embed", "shorts", "live", "v" -> segments.getOrNull(1)
                        else -> null
                    }
                    candidate?.takeIf { it.matches(YOUTUBE_VIDEO_ID_REGEX) }
                }
            }
        }
    }.getOrNull()
}

/** True when [url] points at a YouTube host, whether or not it names a video. */
internal fun isYouTubeUrl(url: String): Boolean {
    val host = runCatching { URI(url.trim()).host }.getOrNull()?.lowercase()?.removePrefix("www.")
        ?: return false
    return host == "youtu.be" ||
        host == "youtube.com" || host.endsWith(".youtube.com") ||
        host == "youtube-nocookie.com" || host.endsWith(".youtube-nocookie.com")
}
