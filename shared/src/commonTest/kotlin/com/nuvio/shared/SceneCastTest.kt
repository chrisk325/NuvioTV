package com.nuvio.shared

import com.nuvio.shared.model.MetaCastMember
import com.nuvio.shared.tmdb.TmdbService
import com.nuvio.shared.xray.SceneCastFinder
import com.nuvio.shared.xray.SceneCastState
import com.nuvio.shared.xray.SceneFrame
import com.nuvio.shared.xray.SceneFrameAnswer
import com.nuvio.shared.xray.SceneFrames
import com.nuvio.shared.xray.SceneIds
import com.nuvio.shared.xray.ScenePeople
import com.nuvio.shared.xray.XrayClient
import com.nuvio.shared.xray.personNameKey
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.HttpTimeout
import io.ktor.http.HttpStatusCode
import io.ktor.http.content.TextContent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SceneCastTest {
    private val requests = mutableListOf<Pair<String, String>>()

    private val people = object : ScenePeople {
        override suspend fun ids() = SceneIds(imdbId = "tt1", tmdbId = 7, tvdbId = 9)
        override suspend fun cast(ids: SceneIds) = listOf(
            MetaCastMember("Zoë Kravitz", "Selina", "zoe.jpg", 1), MetaCastMember("Robert Pattinson", "Bruce", "rob.jpg", 2))
        override suspend fun find(name: String): MetaCastMember? = null
    }

    private class Stills(val picture: String?) : SceneFrames {
        val asked = mutableListOf<Long>()
        var closed = false
        override fun near(positionMs: Long, answer: SceneFrameAnswer) { asked += positionMs; answer.give(picture) }
        override fun close() { closed = true }
    }

    private fun TestScope.finder(isMovie: Boolean = true, answer: (host: String, path: String, count: Int) -> Pair<Int, String>): SceneCastFinder {
        val http = HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            requests += "${request.url.host}$path" to (request.body as TextContent).text
            val (status, body) = answer(request.url.host, path.substringAfterLast('/'), requests.size)
            respond(body, HttpStatusCode.fromValue(status))
        }) { install(HttpTimeout) }
        val client = XrayClient(http, XrayClient.servers("https://a.test/api/, https://b.test/api", "KEY"), StandardTestDispatcher(testScheduler))
        return SceneCastFinder(isMovie, 1, 2, emptyList(), client, people, this)
    }

    private suspend fun TestScope.run(finder: SceneCastFinder, frames: Stills, exact: Boolean = true): List<SceneCastState> {
        val states = mutableListOf<SceneCastState>()
        finder.start(60_000, 100_000, SceneFrame("PIC", exact), frames) { states += it }
        // The client answers on its own threads.
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (!frames.closed) delay(5) } }
        return states
    }

    @Test
    fun namesThePeopleInTheScene() = runTest {
        val finder = finder { _, path, _ ->
            200 to if (path == "cast") """{"title":"T","people":[{"name":"Robert Pattinson","role":"x","photo":""}],"spots":[[100,58,["Robert Pattinson"],2]]}"""
            else """{"people":[{"name":"Zoe Kravitz"},{"name":"Someone","sure":false},{"name":"New Face","role":"Guard","photo":""}],"faces":2,"more":false}"""
        }
        val frames = Stills("NEAR")
        val states = run(finder, frames)
        assertTrue(states.first().searching && states.first().cast.size == 2)
        assertTrue(states.any { s -> s.inScene.map { it.name } == listOf("Robert Pattinson") }, "a spot others found shows first")
        val last = states.last()
        assertFalse(last.searching)
        assertEquals(listOf("Zoë Kravitz", "New Face"), last.inScene.map { it.name })
        assertEquals("zoe.jpg", last.inScene[0].photo)
        assertEquals("Guard" to null, last.inScene[1].let { it.character to it.photo })
        assertEquals(listOf(56_000L, 64_000L), frames.asked)
        assertTrue(frames.closed)
        assertEquals("a.test/api/KEY/cast", requests[0].first)
        assertFalse("season" in requests[0].second || "Tvdb" in requests[0].second, "a film has neither")
        assertEquals("""{"title":"T","image":"PIC","at":60.0,"length":100}""", requests[1].second)
        assertEquals("""{"title":"T","image":"NEAR","length":100}""", requests[2].second)
    }

    @Test
    fun movesToTheBackupServer() = runTest {
        val finder = finder(isMovie = false) { host, path, _ ->
            if (host == "a.test") 503 to "" else 200 to if (path == "cast") """{"title":"B"}""" else """{"people":[],"faces":0}"""
        }
        val last = run(finder, Stills(null), exact = false).last()
        assertTrue(last.inScene.isEmpty() && last.cast.size == 2 && !last.searching)
        assertEquals(listOf("a.test/api/KEY/cast", "b.test/api/KEY/cast", "b.test/api/KEY/look"), requests.map { it.first })
        assertEquals("""{"ids":{"Imdb":"tt1","Tvdb":"9","Tmdb":"7"},"season":1,"episode":2,"length":100}""", requests[1].second)
        assertFalse("\"at\"" in requests[2].second, "only an exact picture has a place")
    }

    @Test
    fun keepsTheCastWhenNobodyAnswers() = runTest {
        val states = run(finder { _, _, _ -> 500 to "" }, Stills("NEAR"))
        assertEquals(listOf(true, false), states.map { it.searching })
        assertEquals(2, states.last().cast.size)
    }

    @Test
    fun sendsAgainWhileTheServerLearns() = runTest {
        val finder = finder { _, path, count ->
            200 to when {
                path == "cast" -> """{"title":"T"}"""
                count == 2 -> """{"people":[],"faces":1,"more":true}"""
                else -> """{"people":[{"name":"Robert Pattinson"}],"faces":1,"more":true}"""
            }
        }
        assertEquals(listOf("Robert Pattinson"), run(finder, Stills(null)).last().inScene.map { it.name })
        assertEquals(3, requests.size)
    }

    @Test
    fun cartoonsAskForNoFaces() = runTest {
        run(finder { _, _, _ -> 200 to """{"title":"T","voices":true}""" }, Stills("NEAR"))
        assertEquals(1, requests.size)
    }

    @Test
    fun builtInServersUnlessReplaced() {
        assertEquals(2, XrayClient.servers("", "").size)
        assertTrue(XrayClient.servers("", "").all { it.startsWith("https://") && "/api/" in it })
        assertEquals(listOf("https://x/api/K"), XrayClient.servers("https://x/api/K", "K"))
    }

    @Test
    fun namesMatchWithoutAccents() {
        assertEquals(personNameKey("Zoe Kravitz"), personNameKey("ZOË  Kravitz"))
        assertEquals("oshea", personNameKey("O'Shea"))
    }

    @Test
    fun episodeCastAndIntroduction() = runTest {
        val tmdb = TmdbService(HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            when {
                path.endsWith("/episode/2/credits") -> respond("""{"cast":[{"id":1,"name":"A","character":"X","profile_path":"/a.jpg"}],"guest_stars":[{"id":2,"name":"B"},{"id":1,"name":"A"}]}""")
                path.endsWith("/episode/3/credits") -> respond("""{"cast":[]}""")
                path.endsWith("/aggregate_credits") -> respond("""{"cast":[{"id":3,"name":"C","roles":[{"character":"Z"}]}]}""")
                path.endsWith("/person/1") -> respond("""{"birthday":"1988-09-22","combined_credits":{"cast":[
                    {"id":7,"title":"Playing","poster_path":"/p.jpg","vote_count":999},{"id":8,"title":"Small","poster_path":"/s.jpg","vote_count":5,"media_type":"movie"},
                    {"id":9,"name":"Big","poster_path":"/b.jpg","vote_count":50,"media_type":"tv"},{"id":10,"name":"Talk","poster_path":"/t.jpg","vote_count":80,"genre_ids":[10767]},
                    {"id":11,"title":"Doc","poster_path":"/d.jpg","vote_count":70,"character":"Self"}]}}""")
                else -> respond("", HttpStatusCode.NotFound)
            }
        }), "key")
        assertEquals(listOf("A" to "X", "B" to null), tmdb.sceneCast(5, true, 1, 2, "").map { it.name to it.character })
        assertEquals(listOf("C" to "Z"), tmdb.sceneCast(5, true, 1, 3, "").map { it.name to it.character })
        val intro = tmdb.personIntro(1, 7, "")!!
        assertEquals(listOf("Big", "Small"), intro.knownFor.map { it.title })
        assertEquals("1988-09-22", intro.birthday)
    }
}
