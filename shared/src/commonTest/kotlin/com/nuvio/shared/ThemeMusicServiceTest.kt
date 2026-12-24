package com.nuvio.shared

import com.nuvio.shared.thememusic.ThemeMusicService
import com.nuvio.shared.thememusic.ThemeMusicSource
import com.nuvio.shared.tmdb.TmdbService
import com.nuvio.shared.trailer.YouTubeExtractor
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class ThemeMusicServiceTest {
    private var time = 0L
    private val asked = mutableListOf<String>()

    private fun service(themerrStatus: HttpStatusCode = HttpStatusCode.OK): ThemeMusicService {
        val http = HttpClient(MockEngine { request ->
            val url = request.url.toString()
            asked += request.url.host
            when {
                url == "https://themerr.lizardbyte.dev/ThemerrDB/tv_shows/themoviedb/7.json" ->
                    respond("""{"id":7,"youtube_theme_url":"https://www.youtube.com/watch?v=abcdefghijk"}""", themerrStatus)
                url == "https://themerr.lizardbyte.dev/ThemerrDB/movie_collections/themoviedb/50.json" ->
                    respond("""{"id":50,"youtube_theme_url":"https://www.youtube.com/watch?v=abcdefghijk"}""")
                request.url.encodedPath == "/3/movie/9" -> respond("""{"id":9,"title":"Show 2","belongs_to_collection":{"id":50}}""")
                request.url.encodedPath == "/3/movie/10" -> respond("""{"id":10,"title":"Show","belongs_to_collection":null}""")
                "youtubei/v1/player" in url ->
                    respond("""{"playabilityStatus":{"status":"OK"},"streamingData":{"hlsManifestUrl":"https://yt.example/master.m3u8"}}""")
                url == "https://yt.example/master.m3u8" -> respond(
                    "#EXTM3U\n" +
                        "#EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID=\"a\",DEFAULT=YES,URI=\"https://yt.example/sound.m3u8\"\n" +
                        "#EXT-X-STREAM-INF:BANDWIDTH=100,CODECS=\"avc1.4d,mp4a.40.2\",RESOLUTION=640x360,AUDIO=\"a\"\n" +
                        "https://yt.example/video.m3u8\n"
                )
                url.startsWith("https://itunes.apple.com/search") -> respond(
                    """{"results":[{"trackName":"Main Theme","collectionName":"Show (Original Soundtrack)",
                        "previewUrl":"https://itunes.example/clip.m4a","primaryGenreName":"Soundtrack","releaseDate":"2020-01-01T00:00:00Z"}]}"""
                )
                else -> respond("", HttpStatusCode.NotFound)
            }
        })
        return ThemeMusicService(http, TmdbService(http, "key"), YouTubeExtractor(http) { time }) { time }
    }

    /** The test clock would run out every lookup's time at once. */
    private fun inRealTime(block: suspend CoroutineScope.() -> Unit) = runTest { withContext(Dispatchers.Default, block) }

    @Test
    fun fullThemeComesFirstAsSoundAlone() = inRealTime {
        val service = service()
        val theme = assertNotNull(service.find(7, true, "Show", 2020))
        assertEquals(ThemeMusicSource.THEMERR, theme.source)
        assertEquals("https://yt.example/sound.m3u8", theme.url)
        assertNotNull(theme.userAgent)
        asked.clear()
        assertEquals(theme, service.find(7, true, "Show", 2020))
        assertEquals(emptyList(), asked)
        // YouTube's link runs out.
        time += 4 * 3_600_000L
        assertEquals(theme, service.find(7, true, "Show", 2020))
        assertEquals(true, "yt.example" in asked)
    }

    @Test
    fun aThemeThatWontPlayGivesWayToThePreviewForAWhile() = inRealTime {
        val service = service()
        assertEquals("https://itunes.example/clip.m4a", service.find(7, true, "Show", 2020, setOf(ThemeMusicSource.THEMERR))?.url)
        assertEquals(ThemeMusicSource.ITUNES, service.find(7, true, "Show", 2020)?.source)
        time += 11 * 60_000L
        assertEquals(ThemeMusicSource.THEMERR, service.find(7, true, "Show", 2020)?.source)
        assertNull(service.find(7, true, "Show", 2020, ThemeMusicSource.entries.toSet()))
    }

    @Test
    fun unknownOrUnreachableFallsBack() = inRealTime {
        assertEquals(ThemeMusicSource.ITUNES, service().find(8, true, "Show", 2020)?.source)
        val down = service(HttpStatusCode.ServiceUnavailable)
        assertEquals(ThemeMusicSource.ITUNES, down.find(7, true, "Show", 2020)?.source)
        // Not taken for an answer: asked again at once.
        asked.clear()
        down.find(7, true, "Show", 2020)
        assertEquals(true, "themerr.lizardbyte.dev" in asked)
    }

    @Test
    fun aFilmWithoutItsOwnThemeUsesItsSeries() = inRealTime {
        assertEquals(ThemeMusicSource.THEMERR, service().find(9, false, "Show 2", 2020)?.source)
        assertEquals(ThemeMusicSource.ITUNES, service().find(10, false, "Show", 2020)?.source)
        // TMDB gives no answer: the preview plays, and the series is asked for again next time.
        val service = service()
        assertEquals(ThemeMusicSource.ITUNES, service.find(11, false, "Show", 2020)?.source)
        asked.clear()
        service.find(11, false, "Show", 2020)
        assertEquals(true, "themerr.lizardbyte.dev" in asked)
    }
}
