package com.nuvio.shared.thememusic

import com.nuvio.shared.util.decomposed

// Port of the Android app's data/thememusic/SoundtrackMatcher.kt.

internal data class ITunesTrack(
    val trackName: String? = null,
    val collectionName: String? = null,
    val previewUrl: String? = null,
    val genre: String? = null,
    val releaseDate: String? = null
)

private val soundtrackAlbum =
    Regex("""\b(soundtrack|score|ost|motion picture|music from|music for)\b""")

/** Words that mark a re-recording rather than the title's own music, in an album or track name. */
private val imitation =
    Regex("""\b(tribute|karaoke|covers?|lullaby|lullabies|made famous|in the style of|inspired by|""" +
        """piano|harp|orgel|music box|lo ?fi|epic version|live|remix|remixes)\b""")

/**
 * What may come between a title and the soundtrack wording. Any other word means the album belongs
 * to a different title: "Alien: Covenant (Original Motion Picture Soundtrack)" is not "Alien".
 */
private val albumQualifier = Regex(
    """^(the |a |an |vol \d+ |volume \d+ |season \d+ |series \d+ |netflix |hbo |amazon |apple tv |disney |tv |""" +
        """collectors edition |special edition |(\d+th )?anniversary edition )*""" +
        """(original|music|soundtrack|motion picture|score|ost|deluxe|expanded|complete|television|main|theme)\b"""
)

private val themeTrack = Regex("""\b(main titles?|main theme|title theme|opening titles?|theme)\b""")
private val vocalTrack = Regex("""\b(feat|ft|vocals?|lyrics?|dialogue)\b""")

private const val MAX_YEARS_AFTER_FILM = 2

/** The track that best serves as [title]'s theme, or null when no album is clearly its soundtrack. */
internal fun pickThemeTrack(
    tracks: List<ITunesTrack>,
    title: String,
    year: Int?,
    isMovie: Boolean
): ITunesTrack? {
    val wanted = normalizeTitle(title)
    if (wanted.isEmpty()) return null
    return tracks
        .filter { !it.previewUrl.isNullOrBlank() && isSoundtrackOf(it, wanted, year, isMovie) }
        // The first of equals wins, which keeps the store's own relevance order.
        .maxByOrNull { themeScore(it, wanted) }
}

private fun isSoundtrackOf(track: ITunesTrack, wanted: String, year: Int?, isMovie: Boolean): Boolean {
    val album = normalizeTitle(track.collectionName.orEmpty())
    if (!album.startsWith("$wanted ")) return false
    if (imitation.containsMatchIn(normalizeTitle(track.trackName.orEmpty()))) return false
    val rest = album.removePrefix("$wanted ")
    if (!soundtrackAlbum.containsMatchIn(rest) || imitation.containsMatchIn(rest)) return false
    if (!albumQualifier.containsMatchIn(rest)) return false

    val released = track.releaseDate?.take(4)?.toIntOrNull()
    if (year == null || released == null) return true
    // Tells remakes of one name apart. A show's album can follow many seasons after it began.
    return released >= year - 1 && (!isMovie || released <= year + MAX_YEARS_AFTER_FILM)
}

private fun themeScore(track: ITunesTrack, wanted: String): Int {
    val name = normalizeTitle(track.trackName.orEmpty())
    val album = normalizeTitle(track.collectionName.orEmpty())
    var score = 0
    if (themeTrack.containsMatchIn(name)) score += 50
    if (name == wanted) score += 40
    if (name.contains("instrumental")) score += 30
    if (album.contains("score")) score += 15
    if (track.genre == "Soundtrack" || track.genre == "Original Score") score += 10
    if (vocalTrack.containsMatchIn(name)) score -= 40
    return score
}

internal fun normalizeTitle(value: String): String {
    val plain = StringBuilder()
    for (char in decomposed(value).lowercase().replace("&", " and ")) {
        when {
            char.category == CharCategory.NON_SPACING_MARK || char == '\'' || char == '’' -> Unit
            char.isLetter() || char.category in numbers -> plain.append(char)
            else -> plain.append(' ')
        }
    }
    return plain.split(' ').filter { it.isNotEmpty() }.joinToString(" ")
}

private val numbers = setOf(CharCategory.DECIMAL_DIGIT_NUMBER, CharCategory.LETTER_NUMBER, CharCategory.OTHER_NUMBER)
