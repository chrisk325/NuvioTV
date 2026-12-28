package com.nuvio.tv.ui.util

private val TmdbLargeSize = Regex("(image\\.tmdb\\.org/t/p/)(?:original|w1280)/")
private val MetahubLargeSize = Regex("(images\\.metahub\\.space/background/)(?:medium|large|big)/")
private val TvdbBackground = Regex("(artworks\\.thetvdb\\.com/banners/\\S*(?:/backgrounds/|fanart/original/)[^/?]+?)(?<!_t)\\.jpg$")
private val ImdbId = Regex("\\btt\\d{5,}")

/** The address of a smaller, faster copy of the artwork at [url], where its server has one. */
internal fun smallArtworkUrl(url: String): String? = when {
    TmdbLargeSize.containsMatchIn(url) -> TmdbLargeSize.replace(url, "$1w780/")
    MetahubLargeSize.containsMatchIn(url) -> MetahubLargeSize.replace(url, "$1small/")
    TvdbBackground.containsMatchIn(url) -> TvdbBackground.replace(url, "$1_t.jpg")
    else -> null
}

/** Metahub's background artwork of the title that has an IMDb id among [ids]. It bears no text. */
internal fun metahubBackground(ids: List<String?>): String? =
    ids.firstNotNullOfOrNull { id -> id?.let { ImdbId.find(it)?.value } }
        ?.let { "https://images.metahub.space/background/medium/$it/img" }
