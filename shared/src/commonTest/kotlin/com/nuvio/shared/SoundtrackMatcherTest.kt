package com.nuvio.shared.thememusic

import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.Test

class SoundtrackMatcherTest {

    private fun track(name: String, album: String, year: Int = 2010, preview: String? = "https://x/$name") =
        ITunesTrack(name, album, preview, "Soundtrack", "$year-07-13T07:00:00Z")

    private fun pick(title: String, year: Int?, isMovie: Boolean, vararg tracks: ITunesTrack) =
        pickThemeTrack(tracks.toList(), title, year, isMovie)?.trackName

    @Test
    fun theMainThemeIsPreferredOverOtherTracks() {
        val album = "Inception (Music from the Motion Picture)"
        assertEquals("Main Theme", pick("Inception", 2010, true, track("Dream", album), track("Main Theme", album)))
    }

    @Test
    fun anAlbumWithoutANamedThemeGivesItsMostRelevantTrack() {
        val album = "Inception (Music from the Motion Picture)"
        assertEquals("Time", pick("Inception", 2010, true, track("Time", album), track("Mombasa", album)))
    }

    @Test
    fun aLongerTitleOrASequelIsADifferentTitle() {
        assertNull(pick("Alien", null, true, track("Theme", "Alien: Covenant (Original Motion Picture Soundtrack)")))
        assertNull(pick("Iron Man", null, true, track("Theme", "Iron Man 2 (Original Motion Picture Score)")))
    }

    @Test
    fun aRemakesAlbumIsNotUsedForTheOlderFilm() {
        val remake = track("Theme", "Dune (Original Motion Picture Soundtrack)", year = 2021)
        assertNull(pick("Dune", 1984, true, remake))
        assertEquals("Theme", pick("Dune", 2021, true, remake))
    }

    @Test
    fun aShowsLaterSeasonAlbumStillMatches() {
        val album = "Stranger Things, Vol. 1 (A Netflix Original Series Soundtrack)"
        assertEquals("Stranger Things", pick("Stranger Things", 2016, false, track("Stranger Things", album, 2019)))
    }

    @Test
    fun tributesOrdinaryAlbumsAndTracksWithoutAPreviewAreIgnored() {
        assertNull(pick("Jaws", null, true, track("Theme", "Jaws (Tribute to the Original Soundtrack)")))
        assertNull(pick("Up", null, true, track("Theme", "Up")))
        assertNull(pick("Up", null, true, track("Theme", "Up (Original Motion Picture Soundtrack)", preview = null)))
    }

    @Test
    fun rerecordingsLoseToTheTitlesOwnAlbum() {
        assertNull(pick("Spirited Away", 2001, true, track("a", "Spirited Away Soundtrack Complete Piano Collections", 2001)))
        assertNull(pick("Oppenheimer", 2023, true, track("a", "Oppenheimer Soundtrack ([LoFi Edition]) - EP", 2023)))
    }

    @Test
    fun aCollectorsEditionIsTheTitlesOwnAlbum() {
        assertEquals("Main Title", pick("Jaws", 1975, true, track("Main Title", "Jaws (The Collector's Edition Soundtrack)", 1975)))
        val album = "The Dark Knight (Collectors Edition) [Original Motion Picture Soundtrack]"
        assertEquals("a", pick("The Dark Knight", 2008, true, track("a", album, 2008)))
    }

    @Test
    fun accentsApostrophesAndAmpersandsDoNotPreventAMatch() {
        assertEquals("a", pick("Amélie", null, true, track("a", "Amelie (Original Soundtrack)")))
        assertEquals("b", pick("Schindler's List", null, true, track("b", "Schindler’s List (Original Score)")))
        assertEquals("c", pick("Lilo & Stitch", null, true, track("c", "Lilo and Stitch (Original Soundtrack)")))
    }
}
