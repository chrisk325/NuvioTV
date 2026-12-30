package com.nuvio.shared

import com.nuvio.shared.model.MetaCastMember
import com.nuvio.shared.tmdb.TmdbService
import com.nuvio.shared.xray.SceneButton
import com.nuvio.shared.xray.SceneCastFinder
import com.nuvio.shared.xray.SceneCastState
import com.nuvio.shared.xray.SceneFaceAnswer
import com.nuvio.shared.xray.SceneFaceBox
import com.nuvio.shared.xray.SceneFaceSquare
import com.nuvio.shared.xray.SceneFrameAnswer
import com.nuvio.shared.xray.SceneFrames
import com.nuvio.shared.xray.SceneIds
import com.nuvio.shared.xray.ScenePeople
import com.nuvio.shared.xray.ScenePerson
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
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class SceneCastTest {
    private val asked = mutableListOf<Pair<String, JsonObject>>()
    private val states = mutableListOf<SceneCastState>()
    private val framesAsked = mutableListOf<Pair<Long, Int>>()
    private val cutOuts = mutableListOf<Pair<String, SceneFaceBox>>()
    private var closed = false

    private var castsAsked = 0
    private val people = object : ScenePeople {
        override suspend fun ids() = SceneIds(imdbId = "tt1520211", tmdbId = 1402, tvdbId = 153021)
        override suspend fun cast(ids: SceneIds): List<MetaCastMember> {
            castsAsked += 1
            return listOf(
                MetaCastMember("Scott Wilson", "Hershel Greene", "https://tmdb/wilson.jpg", 6804),
                MetaCastMember("Lauren Cohan", "Maggie Greene", "https://tmdb/cohan.jpg", 1))
        }
        override suspend fun find(name: String): MetaCastMember? = null
    }

    /** The picture asked for is really from half a second earlier, except the one on screen. */
    private val frames = object : SceneFrames {
        override fun at(positionMs: Long, widthPx: Int, answer: SceneFrameAnswer) {
            framesAsked += positionMs to widthPx
            when (positionMs) {
                300_000L -> answer.give("PAUSED", 300_000L)
                304_000L -> answer.give(null, positionMs)
                else -> answer.give("NEAR", positionMs - 500L)
            }
        }
        override fun face(jpegBase64: String, box: SceneFaceBox, answer: SceneFaceAnswer) {
            cutOuts += jpegBase64 to box
            answer.give("FACE")
        }
        override fun close() { closed = true }
    }

    private fun TestScope.finder(vararg answers: Pair<Int, String>, isMovie: Boolean = false): SceneCastFinder {
        val left = answers.toMutableList()
        val http = HttpClient(MockEngine { request ->
            asked += request.url.toString() to Json.parseToJsonElement((request.body as TextContent).text).jsonObject
            val (status, body) = left.removeAt(0)
            respond(body, HttpStatusCode.fromValue(status))
        }) { install(HttpTimeout) }
        val client = XrayClient(http, XrayClient.servers("https://one.test/api/, https://two.test/api", "KEY"))
        return SceneCastFinder(isMovie, 3, 4, emptyList(), client, people, this)
    }

    private suspend fun SceneCastFinder.find(pressed: SceneButton? = null) = find(300_000L, 1_865_000L, frames, pressed) { states += it }

    private fun JsonObject.seconds() = this["pictures"]?.jsonArray?.map { it.jsonObject["at"]?.jsonPrimitive?.content?.toDouble() }

    @Test
    fun startingAVideoSendsOnlyWhatItIs() = runTest {
        finder(200 to """{"heading": "", "cards": []}""").getReady(1_865_000L)
        val (url, question) = asked.single()
        assertEquals("https://one.test/api/KEY/look", url)
        assertEquals("""{"Imdb":"tt1520211","Tvdb":"153021","Tmdb":"1402"}""", question["ids"].toString())
        assertEquals("3", question["season"].toString())
        assertEquals("4", question["episode"].toString())
        assertEquals("en", question["language"]?.jsonPrimitive?.content)
        assertEquals(1865.0, question["length"]?.jsonPrimitive?.content?.toDouble())
        // Numbers, not text: the server leaves anything else out.
        assertFalse(question.getValue("length").jsonPrimitive.isString)
        assertFalse("at" in question || "pictures" in question)
    }

    @Test
    fun theCastIsReadyBeforeAnybodyPauses() = runTest {
        val finder = finder(200 to "{}", 200 to "{}")
        finder.getReady(1_865_000L)
        assertEquals(1, castsAsked)
        finder.find()
        assertEquals(1, castsAsked)
        assertEquals(2, states.first().cast.size)
    }

    @Test
    fun aFilmHasNoShowIdsAndNoEpisode() = runTest {
        finder(200 to "{}", isMovie = true).getReady(6_000_000L)
        assertEquals("""{"Imdb":"tt1520211","Tmdb":"1402"}""", asked.single().second["ids"].toString())
        assertFalse("season" in asked.single().second)
    }

    @Test
    fun doesWhatNextSaysUntilThereIsNone() = runTest {
        finder(
            200 to """{"heading": "Looking…", "cards": [], "next": {"pictures": [300.0], "width": 1600}}""",
            200 to """{"heading": "In this scene", "credit": "Cast: TMDB, TVmaze", "cards": [$WILSON],
                "next": {"pictures": [296.0, 304.0], "width": 1280, "wait": 2}}""",
            200 to """{"heading": "In this scene", "credit": "Cast: TMDB, TVmaze", "cards": [$WILSON, $DOUBT, $DOUBT]}"""
        ).find()
        assertEquals(listOf(300_000L to 1600, 296_000L to 1280, 304_000L to 1280), framesAsked)
        assertNull(asked[0].second.seconds())
        assertEquals("300.0", asked[0].second["at"].toString())
        assertEquals(listOf<Double?>(300.0), asked[1].second.seconds())
        // Each with the second it really shows, and one that could not be taken without an image.
        assertEquals(listOf<Double?>(300.0, 295.5, 304.0), asked[2].second.seconds())
        val sent = asked[2].second.getValue("pictures").jsonArray.map { it.jsonObject }
        assertEquals("PAUSED", sent[0].getValue("image").jsonPrimitive.content)
        assertFalse("image" in sent[2])

        assertTrue(states[0].searching && states[0].cast.size == 2)
        val last = states.last()
        assertFalse(last.searching)
        assertEquals(1, states.count { !it.searching })
        assertEquals("Cast: TMDB, TVmaze", last.credit)
        // Photo and role from TMDB, found by its number.
        assertEquals("https://tmdb/wilson.jpg" to "Hershel Greene", last.inScene[0].person.let { it.photo to it.character })
        assertEquals("That's not them", last.inScene[0].buttons.single().name)
    }

    @Test
    fun aDoubtfulFaceKeepsItsPictureAndWhoItCouldBe() = runTest {
        finder(200 to """{"cards": [$DOUBT, $DOUBT]}""").find()
        val (first, second) = states.last().inScene
        assertEquals("https://one.test/api/KEY/look?face=faded", first.person.photo)
        assertEquals("https://one.test/api/KEY/look?face=clear", first.doubt?.face)
        assertEquals("Could be", first.doubt?.heading)
        assertEquals(listOf("Sarah Wayne Callies", "Lauren Cohan"), first.doubt?.options?.map { it.name })
        assertTrue(first.key != second.key)
    }

    @Test
    fun theOtherServerAnswersWhenOneIsGone() = runTest {
        val finder = finder(500 to "", 200 to """{"cards": [$WILSON]}""", 200 to "{}")
        finder.find()
        assertEquals(listOf("https://one.test/api/KEY/look", "https://two.test/api/KEY/look"), asked.map { it.first })
        assertEquals("Scott Wilson", states.last().inScene.single().person.name)
        // It stays in use.
        finder.find()
        assertEquals("https://two.test/api/KEY/look", asked.last().first)
    }

    @Test
    fun waitsWhenBothAreBusy() = runTest {
        finder(503 to "", 429 to "", 200 to """{"cards": [$WILSON]}""").find()
        assertEquals("https://one.test/api/KEY/look", asked.last().first)
        assertEquals(1, states.last().inScene.size)
    }

    @Test
    fun aWrongQuestionIsNotAskedTwice() = runTest {
        finder(400 to """{"error": "wrong question"}""").find()
        assertEquals(1, asked.size)
        assertFalse(states.last().searching)
        assertEquals(2, states.last().cast.size)
    }

    @Test
    fun noLongerSaysItIsLookingOnceItGaveUp() = runTest {
        finder(200 to """{"heading": "Looking…", "next": {"pictures": [300.0]}}""", 500 to "", 500 to "").find()
        assertFalse(states.last().searching)
        assertNull(states.last().heading)
    }

    @Test
    fun aPressedButtonAsksAgainWithTheSamePictures() = runTest {
        val finder = finder(
            200 to """{"cards": [], "next": {"pictures": [300.0], "width": 1600}}""",
            200 to """{"cards": [$WILSON]}""",
            200 to """{"heading": "There's a face, but I don't know whose.", "cards": []}"""
        )
        finder.find()
        val button = states.last().inScene.single().buttons.single()
        states.clear()
        finder.find(pressed = button)
        assertEquals("5f0c", asked[2].second["report"]?.jsonPrimitive?.content)
        assertEquals(listOf<Double?>(300.0), asked[2].second.seconds())
        assertEquals(1, framesAsked.size)
        // The face stays, at once and after the answer, with the others it could be.
        assertEquals(listOf("PAUSED" to SceneFaceBox(652, 151, 57, 146)), cutOuts)
        for (state in listOf(states.first(), states.last())) {
            val card = state.inScene.single()
            assertEquals(listOf("Lauren Cohan"), card.doubt?.options?.map { it.name })
            assertEquals("FACE", card.doubt?.cutOut)
        }
        assertNull(states.last().heading)
    }

    @Test
    fun aRejectedNameDoesNotComeBackForThatFace() = runTest {
        // Placed a little differently the second time.
        val finder = finder(200 to """{"cards": [$WILSON]}""", 200 to """{"cards": [${WILSON.replace("652", "660")}]}""")
        finder.find()
        finder.find(pressed = states.last().inScene.single().buttons.single())
        assertEquals(listOf("Lauren Cohan"), states.last().inScene.single().doubt?.options?.map { it.name })
    }

    /** The face is not Scott Wilson, and then the server thinks of the two in [DOUBT]. */
    private suspend fun TestScope.findWithANewGuess(vararg later: Pair<Int, String>): Pair<SceneCastFinder, ScenePerson> {
        val doubt = DOUBT.replaceFirst("\"line\"", "\"box\": [652, 151, 57, 146], \"line\"")
        val finder = finder(200 to """{"cards": [$WILSON]}""", 200 to """{"cards": [$doubt]}""", *later)
        finder.find()
        finder.find(pressed = states.last().inScene.single().buttons.single())
        return finder to states.last().inScene.single()
    }

    @Test
    fun pickingOneOfTheServersOwnReportsNothing() = runTest {
        val (finder, card) = findWithANewGuess()
        assertNull(finder.pick(card, MetaCastMember("Lauren Cohan")))
    }

    @Test
    fun pickingSomebodyElseReportsTheGuess() = runTest {
        val (finder, card) = findWithANewGuess(200 to """{"cards": []}""")
        finder.find(pressed = finder.pick(card, MetaCastMember("Emily Kinney"))!!)
        assertEquals("77aa", asked.last().second["report"]?.jsonPrimitive?.content)
        // The names stay where they were.
        assertEquals(card.doubt?.options, states.last().inScene.single().doubt?.options)
        assertNull(finder.pick(card, MetaCastMember("Emily Kinney")))
    }

    @Test
    fun aReportThatDidNotArriveGoesAlongLater() = runTest {
        val finder = finder(200 to """{"cards": [$WILSON]}""", 500 to "", 500 to "", 200 to """{"cards": []}""", 200 to """{"cards": []}""")
        finder.find()
        finder.find(pressed = states.last().inScene.single().buttons.single())
        finder.find(pressed = SceneButton("None of them", JsonObject(mapOf("report" to JsonPrimitive("77aa")))))
        assertEquals(listOf("5f0c", "77aa"), asked.takeLast(2).map { it.second["report"]?.jsonPrimitive?.content })
        assertFalse(states.last().searching)
    }

    @Test
    fun aVideoTheServerCannotPlaceIsNotAskedAbout() = runTest {
        finder().getReady(45_000L)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun theServersNextGuessComesFirst() = runTest {
        val (_, card) = findWithANewGuess()
        assertEquals(listOf("Sarah Wayne Callies", "Lauren Cohan"), card.doubt?.options?.map { it.name })
        assertEquals("https://one.test/api/KEY/look?face=clear", card.doubt?.face)
    }

    @Test
    fun somebodyWhoseFaceIsNotInThePictureJustLeaves() = runTest {
        val nearby = WILSON.replace("\"box\": [652, 151, 57, 146],", "")
        val finder = finder(200 to """{"cards": [$nearby]}""", 200 to """{"cards": [$nearby]}""")
        finder.find()
        finder.find(pressed = states.last().inScene.single().buttons.single())
        assertTrue(states.last().inScene.isEmpty())
        assertTrue(cutOuts.isEmpty())
    }

    @Test
    fun theFaceIsCutOutWithSomeRoomAndInsideThePicture() {
        assertEquals(SceneFaceSquare(425, 300, 300), SceneFaceBox(525, 350, 100, 200).square(1000, 1000))
        assertEquals(SceneFaceSquare(0, 0, 150), SceneFaceBox(0, 0, 50, 100).square(1000, 1000))
        assertEquals(SceneFaceSquare(152, 0, 720), SceneFaceBox(200, 100, 400, 900).square(1280, 720))
    }

    @Test
    fun letsGoOfThePicturesInTheEnd() = runTest {
        finder(200 to """{"cards": [$WILSON]}""").start(300_000L, 1_865_000L, frames, null) { states += it }
        // The client answers on its own threads.
        withContext(Dispatchers.Default) { withTimeout(10_000) { while (!closed) delay(5) } }
        assertEquals(1, states.last().inScene.size)
    }

    @Test
    fun addressesGetTheKeyOnce() {
        assertEquals(listOf("https://one/api/K", "https://two/api/K"), XrayClient.servers("https://one/api/, https://two/api/K", "K"))
        val builtIn = XrayClient.servers(XrayClient.URLS, XrayClient.KEY)
        assertEquals(2, builtIn.size)
        assertTrue(builtIn.all { it.startsWith("https://") && it.endsWith("/api/${XrayClient.KEY}") })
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

    private companion object {
        const val WILSON = """{"picture": "https://tvmaze/wilson.jpg", "name": "Scott Wilson", "line": "Hershel",
            "ids": {"Tmdb": "6804"}, "box": [652, 151, 57, 146],
            "buttons": [{"name": "That's not them", "send": {"report": "5f0c"}}]}"""
        const val DOUBT = """{"picture": "/look?face=faded", "name": "Sarah Wayne Callies?", "line": "Lori Grimes",
            "buttons": [{"name": "None of them", "send": {"report": "77aa"}}],
            "open": {"heading": "Could be", "picture": "/look?face=clear", "cards": [
                {"picture": "https://tvmaze/callies.jpg", "name": "Sarah Wayne Callies", "line": "Lori Grimes"},
                {"picture": "https://tvmaze/cohan.jpg", "name": "Lauren Cohan", "line": "Maggie Greene"}]}}"""
    }
}
