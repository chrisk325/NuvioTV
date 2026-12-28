package com.nuvio.tv.ui.util

private val TmdbLargeSize = Regex("(image\\.tmdb\\.org/t/p/)(?:original|w1280)/")
private val MetahubLargeSize = Regex("(images\\.metahub\\.space/background/)(?:medium|large|big)/")

/** The address of a smaller, faster copy of the artwork at [url], where its server has one. */
internal fun smallArtworkUrl(url: String): String? = when {
    TmdbLargeSize.containsMatchIn(url) -> TmdbLargeSize.replace(url, "$1w780/")
    MetahubLargeSize.containsMatchIn(url) -> MetahubLargeSize.replace(url, "$1small/")
    else -> null
}
