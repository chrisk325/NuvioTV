package com.nuvio.shared.xray

import com.nuvio.shared.CoreSubscription
import com.nuvio.shared.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs
import kotlin.math.roundToInt

/** Who the pause screen shows. */
data class SceneCastState(
    /** The server is still being asked. */
    val searching: Boolean = false,
    /** The people in the paused scene; empty until they are found, or when nobody was. */
    val inScene: List<ScenePerson> = emptyList(),
    /** Everybody in the film or episode. */
    val cast: List<ScenePerson> = emptyList(),
    /** TMDB's id of what is playing, so that it is left out of what its actors are known for. */
    val titleTmdbId: Int? = null,
    /** What the server says above [inScene], or to the viewer when that is empty. */
    val heading: String? = null,
    /** Where the names in the scene are from; shown with them. */
    val credit: String? = null
) {
    val isEmpty: Boolean get() = inScene.isEmpty() && cast.isEmpty()
}

/** Somebody on a card. */
data class ScenePerson(
    /** Tells the cards of one list apart. */
    val key: String,
    val person: MetaCastMember,
    /** Set for a face the server is not sure about; [person] then only has its picture with the "?". */
    val doubt: SceneDoubt? = null,
    val buttons: List<SceneButton> = emptyList(),
    /** Where the face is in the paused picture; null for somebody seen a moment before or after. */
    val box: SceneFaceBox? = null
)

/** A face from the scene and who it could be, the likeliest first. */
data class SceneDoubt(
    val heading: String?,
    /** The address of its picture, or null when it is in [cutOut]. */
    val face: String?,
    val options: List<MetaCastMember>,
    /** The face as base64 JPEG, cut out of the paused picture by the app. */
    val cutOut: String? = null
)

/** Where a face is in a picture, in thousandths of it. */
data class SceneFaceBox(val left: Int, val top: Int, val width: Int, val height: Int) {
    /** The same face again: the server may place it a little differently. */
    internal fun isAt(other: SceneFaceBox?): Boolean = other != null && abs(left - other.left) <= REACH &&
        abs(top - other.top) <= REACH && abs(width - other.width) <= REACH && abs(height - other.height) <= REACH

    /** A square one and a half times as large as the face, inside the picture. */
    fun square(pictureWidth: Int, pictureHeight: Int): SceneFaceSquare {
        val x = left * pictureWidth / 1000f
        val y = top * pictureHeight / 1000f
        val w = width * pictureWidth / 1000f
        val h = height * pictureHeight / 1000f
        val largest = minOf(pictureWidth, pictureHeight)
        val side = (maxOf(w, h) * 1.5f).roundToInt().coerceIn(minOf(8, largest), largest)
        return SceneFaceSquare(
            left = (x + w / 2 - side / 2f).roundToInt().coerceIn(0, pictureWidth - side),
            top = (y + h / 2 - side / 2f).roundToInt().coerceIn(0, pictureHeight - side),
            side = side
        )
    }

    private companion object { const val REACH = 15 }
}

/** In pixels. */
data class SceneFaceSquare(val left: Int, val top: Int, val side: Int)

/** One person as the pause screen introduces them (dates as TMDB gives them: ISO). */
data class ScenePersonIntro(
    val photo: String?,
    val birthday: String?,
    val deathday: String?,
    val knownFor: List<SceneKnownFor>
)

data class SceneKnownFor(val title: String, val poster: String)

/** A picture of the video itself, without the player's controls or its pause screen. */
internal class SceneFrame(
    val jpegBase64: String,
    /** Where in the video it really is. */
    val atMs: Long
)

/** Takes the picture asked for in [SceneFrames.at]. Any thread. */
class SceneFrameAnswer internal constructor() {
    internal val frame = CompletableDeferred<SceneFrame?>()
    /** [atMs] is where in the video the picture really is; null when there is no way to take one. */
    fun give(jpegBase64: String?, atMs: Long) { frame.complete(jpegBase64?.let { SceneFrame(it, atMs) }) }
}

/** Takes the face asked for in [SceneFrames.face] as base64 JPEG; null when it can't be cut out. Any thread. */
class SceneFaceAnswer internal constructor() {
    internal val face = CompletableDeferred<String?>()
    fun give(jpegBase64: String?) { face.complete(jpegBase64) }
}

/** Pictures of the paused video, made by the player's screen. Called on the main thread. */
interface SceneFrames {
    /** Gives [answer] the picture at or close to [positionMs]. */
    fun at(positionMs: Long, widthPx: Int, answer: SceneFrameAnswer)
    /** Gives [answer] the face at [box] cut out of a picture from [at]. */
    fun face(jpegBase64: String, box: SceneFaceBox, answer: SceneFaceAnswer)
    /** No more pictures are needed. */
    fun close()
}

/** Every id a title is known by. */
internal data class SceneIds(val imdbId: String? = null, val tmdbId: Int? = null, val tvdbId: Int? = null)

/** Where names, faces and roles come from: TMDB, in the viewer's language. */
internal interface ScenePeople {
    suspend fun ids(): SceneIds
    suspend fun cast(ids: SceneIds): List<MetaCastMember>
    suspend fun find(name: String): MetaCastMember?
}

/**
 * Finds out who is in a paused scene (port of Android SceneCastFinder). The XrayDB server compares the
 * faces with the cast and decides which pictures it needs for that; everything shown about the people
 * it names comes from TMDB. Kept for as long as one title plays, so a later pause does not ask for its
 * cast again.
 */
class SceneCastFinder internal constructor(
    private val isMovie: Boolean,
    private val season: Int?,
    private val episode: Int?,
    /** The cast the app already has, for when TMDB has none. */
    private val knownCast: List<MetaCastMember>,
    private val client: XrayClient,
    private val people: ScenePeople,
    private val scope: CoroutineScope,
    /** The app's own language: the server's buttons and sentences stand between its words. */
    private val language: String = "en"
) {
    /** One paused moment and the pictures taken for it, which go along with every question about it. */
    private class Pause(val atMs: Long) {
        val pictures = mutableListOf<XrayPicture>()
        var shown = SceneCastState()

        /** The server's latest cards, before what the viewer said about them. */
        var cards: List<XrayCard> = emptyList()
        val wrongFaces = mutableListOf<WrongFace>()
        /** Whom the viewer does not see here: they are not named again without a face to show for it. */
        val wrongNames = mutableSetOf<String>()
        /** What pressed buttons send, until the server has it. */
        val unsent = mutableListOf<JsonObject>()

        /** The picture the boxes of the cards are about: the server takes the closest to the pause. */
        fun mainPicture(): String? =
            pictures.filter { it.jpegBase64 != null }.minByOrNull { abs(it.second - atMs / 1000.0) }?.jpegBase64
    }

    /** A face that is not who the server said. It keeps its place in the row, with who it could be instead. */
    private class WrongFace(
        val box: SceneFaceBox,
        val index: Int,
        /** Who it is not. */
        val names: MutableSet<String>,
        val face: String?
    ) {
        /** The face as the app cut it out. */
        var cutOut: String? = null
        /** What the server says about this face now, if anything. */
        var guess: ScenePerson? = null
        /** Who the card offered when somebody was picked: the list does not move under the pick. */
        var offered: List<MetaCastMember>? = null
    }

    private var ids: SceneIds? = null
    private var cast: List<MetaCastMember> = emptyList()
    private var pause: Pause? = null
    /** The server in use; the next one takes over when it is gone or busy. */
    private var server = 0
    private val byName = mutableMapOf<String, MetaCastMember>()

    /**
     * Tells the server what is playing, so that it knows the cast by the time somebody pauses. The app
     * gets its own list too, so that the cards are there at once.
     */
    fun prepare(lengthMs: Long) {
        scope.launch { getReady(lengthMs) }
    }

    internal suspend fun getReady(lengthMs: Long) {
        quietly { wholeCast() }
        quietly { video(lengthMs)?.let { ask(it) } }
    }

    /**
     * Names the people in the scene paused at [atMs], telling [onState] whenever there is more to
     * show (searching is false in the last one). [pressed] is a button of a card from this very scene:
     * its cards stay until there are new ones.
     */
    fun start(atMs: Long, lengthMs: Long, frames: SceneFrames, pressed: SceneButton?, onState: (SceneCastState) -> Unit): CoreSubscription {
        val job = scope.launch {
            try {
                find(atMs, lengthMs, frames, pressed, onState)
            } finally {
                frames.close()
            }
        }
        return object : CoreSubscription { override fun cancel() = job.cancel() }
    }

    internal suspend fun find(atMs: Long, lengthMs: Long, frames: SceneFrames, pressed: SceneButton?, onState: (SceneCastState) -> Unit) {
        val pause = this.pause?.takeIf { pressed != null && it.atMs == atMs }
            ?: Pause(atMs).also { it.shown = wholeCast(); this.pause = it }
        fun show(state: SceneCastState) {
            pause.shown = state
            onState(state)
        }
        val video = video(lengthMs) ?: return show(pause.shown)
        // What the viewer said shows at once; the server only leaves the name out.
        pressed?.let {
            pause.unsent += it.send
            reject(pause, it, frames)
        }
        show(pause.shown.copy(searching = true, inScene = arrange(pause)))
        var done = false
        quietly {
            for (round in 1..MAX_ROUNDS) {
                val send = pause.unsent.firstOrNull()
                val answer = askPatiently(video, atMs / 1000.0, pause.pictures, send)
                if (send != null) pause.unsent -= send
                val next = answer.next
                done = next == null && pause.unsent.isEmpty()
                pause.cards = answer.cards
                val inScene = arrange(pause)
                show(pause.shown.copy(
                    searching = !done,
                    inScene = inScene,
                    // Without cards of its own, the heading says that nobody was found.
                    heading = answer.heading.takeIf { answer.cards.isNotEmpty() || inScene.isEmpty() },
                    credit = answer.credit ?: pause.shown.credit
                ))
                if (done) break
                if (next != null) takePictures(next, pause, frames)
            }
        }
        // Cut short: what the server said was about looking, not about what it found.
        if (!done) show(pause.shown.copy(searching = false, heading = pause.shown.heading.takeIf { pause.shown.inScene.isNotEmpty() }))
    }

    /** The cast from TMDB, which needs no server and no picture. */
    private suspend fun wholeCast(): SceneCastState {
        val titleIds = titleIds()
        if (cast.isEmpty()) cast = people.cast(titleIds).ifEmpty { knownCast }.distinctBy { it.castKey }
        return SceneCastState(cast = cast.map { ScenePerson("cast:${it.castKey}", it) }, titleTmdbId = titleIds.tmdbId)
    }

    private val MetaCastMember.castKey: String get() = tmdbId?.toString() ?: name

    private suspend fun titleIds(): SceneIds = ids ?: people.ids().also { ids = it }

    /** Null when there is no server, or it could not know what this is. */
    private suspend fun video(lengthMs: Long): XrayVideo? {
        if (client.serverCount == 0) return null
        val titleIds = titleIds()
        return XrayVideo(
            imdbId = titleIds.imdbId,
            tvdbId = titleIds.tvdbId?.toString()?.takeUnless { isMovie },
            tmdbId = titleIds.tmdbId?.toString(),
            season = season.takeUnless { isMovie },
            episode = episode.takeUnless { isMovie },
            lengthSeconds = lengthMs / 1000.0,
            language = language
        ).takeIf { it.isKnown && it.lengthSeconds in LENGTHS_KNOWN }
    }

    /** Takes the pictures the server asks for, during the wait it asks for. */
    private suspend fun takePictures(next: XrayNext, pause: Pause, frames: SceneFrames) = coroutineScope {
        launch { delay(if (next.pictures.isEmpty()) next.waitMs.coerceAtLeast(MIN_WAIT_MS) else next.waitMs) }
        for (second in next.pictures) {
            if (pause.pictures.size >= MAX_PICTURES) break
            val answer = SceneFrameAnswer()
            frames.at((second * 1000).toLong(), next.width, answer)
            val frame = withTimeoutOrNull(PICTURE_TIMEOUT_MS) { answer.frame.await() }
            pause.pictures += XrayPicture(frame?.let { it.atMs / 1000.0 } ?: second, frame?.jpegBase64)
        }
    }

    /** Both servers can have too much to do for a moment. */
    private suspend fun askPatiently(video: XrayVideo, atSeconds: Double, pictures: List<XrayPicture>, send: JsonObject?): XrayAnswer {
        repeat(BUSY_ATTEMPTS - 1) {
            try {
                return ask(video, atSeconds, pictures, send)
            } catch (e: XrayException) {
                if (!e.isBusy) throw e
            }
            delay(BUSY_WAIT_MS)
        }
        return ask(video, atSeconds, pictures, send)
    }

    /** Asks the server in use, and the others when that one does not answer or is busy. */
    private suspend fun ask(
        video: XrayVideo, atSeconds: Double? = null, pictures: List<XrayPicture> = emptyList(), send: JsonObject? = null
    ): XrayAnswer {
        var failure: Exception? = null
        repeat(client.serverCount) {
            try {
                return client.look(server, video, atSeconds, pictures, send)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if ((e as? XrayException)?.isWrongQuestion == true) throw e
                failure = e
                server = (server + 1) % client.serverCount
            }
        }
        throw failure ?: IllegalStateException("no XrayDB server")
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The cast is still shown. Nothing is logged: the address in the message ends in the key.
        }
    }

    /**
     * Somebody was picked on [card]. When the server's own guess for that face does not have them among
     * its people, the guess is wrong: then this is what tells the server, to be pressed like any button.
     */
    fun pick(card: ScenePerson, person: MetaCastMember): SceneButton? {
        val box = card.box ?: return null
        // On an ordinary doubtful face everybody to pick is one of the server's own.
        val face = pause?.wrongFaces?.firstOrNull { it.box.isAt(box) } ?: return null
        face.offered = card.doubt?.options
        val guess = face.guess ?: return null
        val given = guess.doubt?.options ?: listOf(guess.person)
        return if (given.any { it.key == person.key }) null else guess.buttons.firstOrNull()
    }

    /** Remembers that the card with this button is wrong: about its face, or about somebody being there. */
    private suspend fun reject(pause: Pause, pressed: SceneButton, frames: SceneFrames) {
        val index = pause.shown.inScene.indexOfFirst { pressed in it.buttons }
        val card = pause.shown.inScene.getOrNull(index) ?: return
        val names = (card.doubt?.options ?: listOf(card.person)).map { it.key }
        // Nor should the same name come back as somebody seen a moment before or after.
        if (card.doubt == null) pause.wrongNames += names
        val box = card.box ?: return
        val known = pause.wrongFaces.firstOrNull { it.box.isAt(box) }
        if (known != null) {
            known.names += names
            return
        }
        val face = WrongFace(box, index, names.toMutableSet(), card.doubt?.face)
        pause.wrongFaces += face
        val picture = pause.mainPicture() ?: return
        val answer = SceneFaceAnswer()
        frames.face(picture, box, answer)
        face.cutOut = withTimeoutOrNull(CUT_OUT_TIMEOUT_MS) { answer.face.await() }
    }

    /** The server's cards, with those the viewer said are wrong turned into who it could be instead. */
    private suspend fun arrange(pause: Pause): List<ScenePerson> {
        val (wrong, others) = introduce(pause.cards).partition { card -> pause.wrongFaces.any { it.box.isAt(card.box) } }
        val right = others.filterNot { it.box == null && it.person.key in pause.wrongNames }
        val result = right.toMutableList()
        for (face in pause.wrongFaces.sortedBy { it.index }) {
            val guess = wrong.firstOrNull { face.box.isAt(it.box) }
            face.guess = guess
            val options = face.offered ?: whoItCouldBe(face, guess, right)
            if (options.isEmpty()) continue
            result.add(face.index.coerceAtMost(result.size), ScenePerson(
                key = "wrong:${face.box.left}-${face.box.top}-${face.box.width}-${face.box.height}",
                person = MetaCastMember(name = "", photo = guess?.takeIf { it.doubt != null }?.person?.photo),
                doubt = SceneDoubt(
                    heading = guess?.doubt?.heading,
                    face = guess?.doubt?.face ?: face.face.takeIf { face.cutOut == null },
                    options = options,
                    cutOut = face.cutOut
                ),
                box = face.box
            ))
        }
        return result
    }

    /** The server's next guess first, then who else is in the scene, then the rest of the cast. */
    private fun whoItCouldBe(face: WrongFace, guess: ScenePerson?, right: List<ScenePerson>): List<MetaCastMember> {
        val sure = right.filter { it.doubt == null }
        // Nobody is in the picture twice.
        val taken = sure.filter { it.box != null }.map { it.person.key }
        val nearby = sure.filter { it.box == null }.map { it.person }
        return (guess?.let { it.doubt?.options ?: listOf(it.person) }.orEmpty() + nearby + cast)
            .distinctBy { it.key }
            .filter { it.key !in face.names && it.key !in taken }
    }

    /** Tells people apart by name, which is all that some of them have. */
    private val MetaCastMember.key: String get() = personNameKey(name).ifEmpty { name }

    private suspend fun introduce(cards: List<XrayCard>): List<ScenePerson> {
        val keys = mutableMapOf<String, Int>()
        return cards.map { card ->
            val doubt = card.open?.takeIf { it.cards.isNotEmpty() }?.let { open ->
                open.picture?.let { face -> SceneDoubt(open.heading, face, open.cards.map { introduce(it) }) }
            }
            val name = (if (doubt != null) "doubt:" else "scene:") + card.name
            // Two faces can both look like the same person.
            val count = (keys[name] ?: 0) + 1
            keys[name] = count
            ScenePerson(
                key = if (count == 1) name else "$name#$count",
                person = if (doubt != null) MetaCastMember(name = card.name, photo = card.picture) else introduce(card),
                doubt = doubt,
                buttons = card.buttons,
                box = card.box
            )
        }
    }

    private suspend fun introduce(card: XrayCard): MetaCastMember {
        val key = personNameKey(card.name).ifEmpty { card.name }
        byName[key]?.let { return it }
        val known = cast.firstOrNull { it.tmdbId != null && it.tmdbId == card.tmdbId }
            ?: cast.firstOrNull { personNameKey(it.name) == key }
            ?: if (card.tmdbId == null) people.find(card.name) else null
        return MetaCastMember(
            name = known?.name ?: card.name,
            character = known?.character?.takeIf { it.isNotBlank() } ?: card.line,
            photo = known?.photo ?: card.picture,
            tmdbId = known?.tmdbId ?: card.tmdbId
        ).also { byName[key] = it }
    }

    private companion object {
        /** The server ends it much earlier; this is for one that never does. */
        const val MAX_ROUNDS = 20
        const val MIN_WAIT_MS = 1_000L
        /** The server leaves out any other length, and without one nothing gets onto its list. */
        val LENGTHS_KNOWN = 60.0..86_400.0
        /** The server takes no more in one question. */
        const val MAX_PICTURES = 5
        const val PICTURE_TIMEOUT_MS = 20_000L
        const val CUT_OUT_TIMEOUT_MS = 5_000L
        const val BUSY_ATTEMPTS = 3
        const val BUSY_WAIT_MS = 5_000L
    }
}

/** The same for one person in two sources, whatever the case, accents and punctuation. */
internal fun personNameKey(name: String): String = buildString {
    for (c in name.lowercase()) {
        val plain = FOLDED[c]
        if (plain != null) append(plain) else if (c.isLetterOrDigit()) append(c)
    }
}

private val FOLDED: Map<Char, String> = buildMap {
    fun fold(letters: String, plain: String) = letters.forEach { put(it, plain) }
    fold("àáâãäåāăą", "a"); fold("çćĉċč", "c"); fold("ďđð", "d"); fold("èéêëēĕėęě", "e")
    fold("ĝğġģ", "g"); fold("ìíîïĩīĭįı", "i"); fold("ķ", "k"); fold("ĺļľł", "l"); fold("ñńņň", "n")
    fold("òóôõöøōŏő", "o"); fold("ŕŗř", "r"); fold("śŝşšș", "s"); fold("ţťț", "t")
    fold("ùúûüũūŭůűų", "u"); fold("ýÿ", "y"); fold("źżž", "z"); fold("ß", "ss"); fold("æ", "ae"); fold("œ", "oe")
}
