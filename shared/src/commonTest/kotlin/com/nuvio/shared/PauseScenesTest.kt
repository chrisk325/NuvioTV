package com.nuvio.shared

import com.nuvio.shared.tmdb.TmdbService
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The stills on the player's pause screen: backdrops without lettering, each once. */
class PauseScenesTest {
    private fun service(body: String, status: HttpStatusCode = HttpStatusCode.OK) =
        TmdbService(HttpClient(MockEngine { respond(body, status) }), "key")

    @Test
    fun keepsOnlyBackdropsWithoutLettering() = runTest {
        val scenes = service(
            """{"backdrops":[{"file_path":"/a.jpg","iso_639_1":null},{"file_path":"/en.jpg","iso_639_1":"en"},
                {"file_path":"/b.jpg","iso_639_1":null},{"file_path":"/a.jpg","iso_639_1":null},{"iso_639_1":null}]}"""
        ).scenes(42, isShow = false)
        assertEquals(listOf("a.jpg", "b.jpg"), scenes.map { it.substringAfterLast('/') })
    }

    @Test
    fun emptyWhenTmdbHasNone() = runTest {
        assertEquals(emptyList(), service("{}").scenes(42, isShow = true))
        assertEquals(emptyList(), service("", HttpStatusCode.NotFound).scenes(42, isShow = true))
    }
}
