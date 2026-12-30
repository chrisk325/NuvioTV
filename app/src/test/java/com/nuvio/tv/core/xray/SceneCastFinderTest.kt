package com.nuvio.tv.core.xray

import com.nuvio.tv.core.aiometadata.AioIds
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.test.runTest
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

class SceneCastFinderTest {
    private val asked = mutableListOf<Pair<String, JsonObject>>()
    private val states = mutableListOf<SceneCastState>()
    private val framesAsked = mutableListOf<Pair<Long, Int>>()
    private val cutOuts = mutableListOf<Pair<List<Byte>, List<Int>>>()

    private val people = object : ScenePeople {
        override suspend fun ids(title: SceneTitle) = AioIds(imdbId = "tt1520211", tmdbId = 1402, tvdbId = 153021)
        override suspend fun cast(title: SceneTitle, ids: AioIds) = listOf(
            MetaCastMember("Scott Wilson", "Hershel Greene", "https://tmdb/wilson.jpg", 6804),
            MetaCastMember("Lauren Cohan", "Maggie Greene", "https://tmdb/cohan.jpg", 1),
        )
        override suspend fun find(name: String): MetaCastMember? = null
    }

    /** The picture asked for is really from half a second earlier, except the one on screen. */
    private val frames = SceneFrames { positionMs, widthPx ->
        framesAsked += positionMs to widthPx
        when (positionMs) {
            300_000L -> SceneFrame(byteArrayOf(1, 2, 3), 300_000L)
            304_000L -> null
            else -> SceneFrame(byteArrayOf(4, 5, 6), positionMs - 500L)
        }
    }

    private fun finder(vararg answers: Pair<Int, String>): SceneCastFinder {
        val left = answers.toMutableList()
        val client = XrayClient(listOf("https://one/api/key", "https://two/api/key")) { url, body ->
            asked += url to Json.parseToJsonElement(body).jsonObject
            left.removeAt(0)
        }
        val title = SceneTitle(isMovie = false, id = "tt1520211", season = 3, episode = 4)
        return SceneCastFinder(title, language = "en", client = client, people = people) { jpeg, box ->
            cutOuts += jpeg.toList() to box
            byteArrayOf(9)
        }
    }

    private suspend fun SceneCastFinder.find(pressed: SceneButton? = null) =
        find(300_000L, 1_865_000L, frames, pressed) { states += it }

    private fun JsonObject.seconds() = this["pictures"]?.jsonArray?.map { it.jsonObject["at"]?.jsonPrimitive?.content }

    @Test
    fun startingAVideoSendsOnlyWhatItIs() = runTest {
        finder(200 to """{"heading": "", "cards": []}""").prepare(1_865_000L)
        val (url, question) = asked.single()
        assertEquals("https://one/api/key/look", url)
        assertEquals("""{"Imdb":"tt1520211","Tvdb":"153021","Tmdb":"1402"}""", question["ids"].toString())
        assertEquals("3", question["season"].toString())
        assertEquals("4", question["episode"].toString())
        assertEquals(1865.0, question["length"]?.jsonPrimitive?.content?.toDouble())
        // Numbers, not text: the server leaves anything else out.
        assertFalse(question.getValue("length").jsonPrimitive.isString)
        assertFalse("at" in question)
        assertFalse("pictures" in question)
    }

    @Test
    fun doesWhatNextSaysUntilThereIsNone() = runTest {
        finder(
            200 to """{"heading": "Looking…", "cards": [], "next": {"pictures": [300.0], "width": 1600}}""",
            200 to """{"heading": "In this scene", "credit": "Cast: TMDB, TVmaze", "cards": [$WILSON],
                "next": {"pictures": [296.0, 304.0], "width": 1280, "wait": 2}}""",
            200 to """{"heading": "In this scene", "credit": "Cast: TMDB, TVmaze", "cards": [$WILSON, $DOUBT, $DOUBT]}""",
        ).find()

        assertEquals(listOf(300_000L to 1600, 296_000L to 1280, 304_000L to 1280), framesAsked)
        assertNull(asked[0].second.seconds())
        assertTrue(asked.all { it.second.getValue("at").toString() == "300.0" })
        assertEquals(listOf("300.0"), asked[1].second.seconds())
        // Each with the second it really shows, and one that could not be taken without an image.
        assertEquals(listOf("300.0", "295.5", "304.0"), asked[2].second.seconds())
        val sent = asked[2].second.getValue("pictures").jsonArray.map { it.jsonObject }
        assertEquals("AQID", sent[0].getValue("image").jsonPrimitive.content)
        assertFalse("image" in sent[2])

        assertTrue(states[1].searching)
        val last = states.last()
        assertFalse(last.searching)
        assertEquals("Cast: TMDB, TVmaze", last.credit)
        assertEquals(2, last.cast.size)
        // Photo and role from AIOMetadata, found by TMDB's number.
        assertEquals("https://tmdb/wilson.jpg", last.inScene[0].person.photo)
        assertEquals("That's not them", last.inScene[0].buttons.single().name)
    }

    @Test
    fun aDoubtfulFaceKeepsItsPictureAndWhoItCouldBe() = runTest {
        finder(200 to """{"cards": [$DOUBT, $DOUBT]}""").find()
        val (first, second) = states.last().inScene
        assertEquals("https://one/api/key/look?face=faded", first.person.photo)
        assertEquals("https://one/api/key/look?face=clear", first.doubt?.face)
        assertEquals("Could be", first.doubt?.heading)
        assertEquals(listOf("Sarah Wayne Callies", "Lauren Cohan"), first.doubt?.options?.map { it.name })
        assertTrue(first.key != second.key)
    }

    @Test
    fun theOtherServerAnswersWhenOneIsGone() = runTest {
        val finder = finder(500 to "", 200 to """{"cards": [$WILSON]}""", 200 to "{}")
        finder.find()
        assertEquals(listOf("https://one/api/key/look", "https://two/api/key/look"), asked.map { it.first })
        assertEquals("Scott Wilson", states.last().inScene.single().person.name)
        // It stays in use.
        finder.find()
        assertEquals("https://two/api/key/look", asked.last().first)
    }

    @Test
    fun waitsWhenBothAreBusy() = runTest {
        finder(503 to "", 429 to "", 200 to """{"cards": [$WILSON]}""").find()
        assertEquals("https://one/api/key/look", asked.last().first)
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
    fun aPressedButtonAsksAgainWithTheSamePictures() = runTest {
        val finder = finder(
            200 to """{"cards": [], "next": {"pictures": [300.0], "width": 1600}}""",
            200 to """{"cards": [$WILSON]}""",
            200 to """{"heading": "There's a face, but I don't know whose.", "cards": []}""",
        )
        finder.find()
        val button = states.last().inScene.single().buttons.single()
        states.clear()
        finder.find(pressed = button)
        assertEquals("5f0c", asked[2].second["report"]?.jsonPrimitive?.content)
        assertEquals(listOf("300.0"), asked[2].second.seconds())
        assertEquals(1, framesAsked.size)
        // The face stays, at once and after the answer, with the others it could be.
        assertEquals(listOf(listOf<Byte>(1, 2, 3) to listOf(652, 151, 57, 146)), cutOuts)
        for (state in listOf(states.first(), states.last())) {
            val card = state.inScene.single()
            assertEquals(listOf("Lauren Cohan"), card.doubt?.options?.map { it.name })
            assertEquals(listOf<Byte>(9), card.doubt?.cutOut?.toList())
        }
        assertNull(states.last().heading)
    }

    @Test
    fun aRejectedNameDoesNotComeBackForThatFace() = runTest {
        val finder = finder(
            200 to """{"cards": [$WILSON]}""",
            200 to """{"cards": [$WILSON]}""",
        )
        finder.find()
        finder.find(pressed = states.last().inScene.single().buttons.single())
        assertEquals(listOf("Lauren Cohan"), states.last().inScene.single().doubt?.options?.map { it.name })
    }

    /** The face is not Scott Wilson, and then the server thinks of the two in [DOUBT]. */
    private suspend fun findWithANewGuess(vararg later: Pair<Int, String>): Pair<SceneCastFinder, ScenePerson> {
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
        val report = finder.pick(card, MetaCastMember("Emily Kinney"))
        finder.find(pressed = report)
        assertEquals("77aa", asked.last().second["report"]?.jsonPrimitive?.content)
        // The names stay where they were.
        assertEquals(card.doubt?.options, states.last().inScene.single().doubt?.options)
        assertNull(finder.pick(card, MetaCastMember("Emily Kinney")))
    }

    @Test
    fun aReportThatDidNotArriveGoesAlongLater() = runTest {
        val finder = finder(
            200 to """{"cards": [$WILSON]}""",
            500 to "", 500 to "",
            200 to """{"cards": []}""", 200 to """{"cards": []}""",
        )
        finder.find()
        finder.find(pressed = states.last().inScene.single().buttons.single())
        finder.find(pressed = SceneButton("None of them", JsonObject(mapOf("report" to JsonPrimitive("77aa")))))
        assertEquals(listOf("5f0c", "77aa"), asked.takeLast(2).map { it.second["report"]?.jsonPrimitive?.content })
    }

    @Test
    fun aVideoTheServerCannotPlaceIsNotAskedAbout() = runTest {
        finder().prepare(45_000L)
        assertTrue(asked.isEmpty())
    }

    @Test
    fun somebodyWhoseFaceIsNotInThePictureJustLeaves() = runTest {
        val nearby = WILSON.replace("\"box\": [652, 151, 57, 146],", "")
        val finder = finder(200 to """{"cards": [$nearby]}""", 200 to """{"cards": []}""")
        finder.find()
        finder.find(pressed = states.last().inScene.single().buttons.single())
        assertTrue(states.last().inScene.isEmpty())
        assertTrue(cutOuts.isEmpty())
    }

    @Test
    fun theFaceIsCutOutWithSomeRoomAndInsideThePicture() {
        assertEquals(Triple(425, 300, 300), faceSquare(1000, 1000, listOf(525, 350, 100, 200)))
        assertEquals(Triple(0, 0, 150), faceSquare(1000, 1000, listOf(0, 0, 50, 100)))
        assertEquals(Triple(152, 0, 720), faceSquare(1280, 720, listOf(200, 100, 400, 900)))
    }

    @Test
    fun addressesGetTheKeyOnce() {
        assertEquals(
            listOf("https://one/api/key", "https://two/api/key"),
            xrayServers("https://one/api/, https://two/api/key", "key"),
        )
        assertTrue(xrayServers("", "key").isEmpty())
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
