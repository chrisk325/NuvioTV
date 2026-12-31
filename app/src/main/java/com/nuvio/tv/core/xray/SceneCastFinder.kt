package com.nuvio.tv.core.xray

import com.nuvio.tv.core.aiometadata.InAppLogger
import com.nuvio.tv.core.aiometadata.AioIds
import com.nuvio.tv.core.aiometadata.AioPeople
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.json.JsonObject
import kotlin.math.abs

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
    val credit: String? = null,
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
    /** Where the face is in the paused picture, in thousandths; null for somebody seen a moment before or after. */
    val box: List<Int>? = null,
)

/** A face from the scene and who it could be, the likeliest first. */
data class SceneDoubt(
    val heading: String?,
    /** The address of its picture, or null when it is in [cutOut]. */
    val face: String?,
    val options: List<MetaCastMember>,
    /** The face as a JPEG, cut out of the paused picture by the app. */
    val cutOut: ByteArray? = null,
)

/** What is playing: for an episode, [id] and [known] belong to its show. */
internal data class SceneTitle(
    val isMovie: Boolean,
    val id: String,
    val known: AioIds = AioIds(),
    val season: Int? = null,
    val episode: Int? = null,
    /** The cast the app already has, for when AIOMetadata finds none. */
    val cast: List<MetaCastMember> = emptyList(),
)

/** A picture of the video itself, without the player's controls or its pause screen. */
internal class SceneFrame(
    val jpeg: ByteArray,
    /** Where in the video it really is: a stream is opened at the closest picture it can start from. */
    val atMs: Long,
)

internal fun interface SceneFrames {
    /** The picture at or close to [positionMs], or null when there is no way to take it. */
    suspend fun at(positionMs: Long, widthPx: Int): SceneFrame?
}

/** Where names, faces and roles come from: AIOMetadata, in the viewer's language. */
internal interface ScenePeople {
    suspend fun ids(title: SceneTitle): AioIds
    suspend fun cast(title: SceneTitle, ids: AioIds): List<MetaCastMember>
    suspend fun find(name: String): MetaCastMember?
}

internal object AioScenePeople : ScenePeople {
    override suspend fun ids(title: SceneTitle): AioIds = AioPeople.ids(title.isMovie, title.id, title.known)

    override suspend fun cast(title: SceneTitle, ids: AioIds): List<MetaCastMember> =
        ids.tmdbId?.let { AioPeople.cast(title.isMovie, it, title.season, title.episode) }.orEmpty()

    override suspend fun find(name: String): MetaCastMember? = AioPeople.find(name)
}

/**
 * Finds out who is in a paused scene. The XrayDB server compares the faces with the cast and decides
 * which pictures it needs for that; everything shown about the people it names comes from AIOMetadata.
 * Kept for as long as one title plays, so a later pause does not ask for its cast again.
 */
internal class SceneCastFinder(
    private val title: SceneTitle,
    private val language: String = xrayLanguage(),
    private val client: XrayClient = XrayClient.default,
    private val people: ScenePeople = AioScenePeople,
    private val cutOut: suspend (jpeg: ByteArray, box: List<Int>) -> ByteArray? = ::cutOutFace,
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
        fun mainPicture(): ByteArray? =
            pictures.filter { it.jpeg != null }.minByOrNull { abs(it.second - atMs / 1000.0) }?.jpeg
    }

    /** A face that is not who the server said. It keeps its place in the row, with who it could be instead. */
    private class WrongFace(
        val box: List<Int>,
        val index: Int,
        /** Who it is not. */
        val names: MutableSet<String>,
        val face: String?,
    ) {
        /** The face as the app cut it out. */
        var cutOut: ByteArray? = null

        /** What the server says about this face now, if anything. */
        var guess: ScenePerson? = null

        /** Who the card offered when somebody was picked: the list does not move under the pick. */
        var offered: List<MetaCastMember>? = null

        fun isAt(other: List<Int>?): Boolean =
            other != null && box.indices.all { abs(box[it] - other[it]) <= SameBoxReach }
    }

    private var ids: AioIds? = null
    private var cast: List<MetaCastMember> = emptyList()
    private var pause: Pause? = null
    /** The server in use; the next one takes over when it is gone or busy. */
    private var server = 0
    private val byName = mutableMapOf<String, MetaCastMember>()

    /**
     * Tells the server what is playing, so that it knows the cast by the time somebody pauses. The app
     * gets its own list too, so that the cards are there at once.
     */
    suspend fun prepare(lengthMs: Long) {
        quietly { cast() }
        val video = video(lengthMs) ?: return
        quietly { ask(video) }
    }

    /**
     * Names the people in the scene paused at [atMs], telling [onState] whenever there is more to
     * show. [pressed] is a button of a card from this very scene: its cards stay until there are new ones.
     */
    suspend fun find(
        atMs: Long,
        lengthMs: Long,
        frames: SceneFrames,
        pressed: SceneButton? = null,
        onState: (SceneCastState) -> Unit,
    ) {
        val pause = this.pause?.takeIf { pressed != null && it.atMs == atMs }
            ?: Pause(atMs).also { it.shown = cast(); this.pause = it }
        fun show(state: SceneCastState) {
            pause.shown = state
            onState(state)
        }
        val video = video(lengthMs)
        if (video == null) {
            show(pause.shown)
            return
        }
        // What the viewer said shows at once; the server only leaves the name out.
        pressed?.let {
            pause.unsent += it.send
            reject(pause, it)
        }
        show(pause.shown.copy(searching = true, inScene = arrange(pause)))
        quietly {
            for (round in 1..MaxRounds) {
                val send = pause.unsent.firstOrNull()
                val answer = askPatiently(video, atMs / 1000.0, pause.pictures, send)
                if (send != null) pause.unsent -= send
                answer.hint?.let {
                    InAppLogger.info(LogTag, "server hint: $it (at ${atMs / 1000.0} of ${video.lengthSeconds} s)")
                }
                val next = answer.next
                pause.cards = answer.cards
                val inScene = arrange(pause)
                show(
                    pause.shown.copy(
                        searching = next != null,
                        inScene = inScene,
                        // Without cards of its own, the heading says that nobody was found.
                        heading = answer.heading.takeIf { answer.cards.isNotEmpty() || inScene.isEmpty() },
                        credit = answer.credit ?: pause.shown.credit,
                    ),
                )
                if (next == null) {
                    if (pause.unsent.isNotEmpty()) continue
                    break
                }
                takePictures(next, pause, frames)
            }
        }
        show(pause.shown.copy(searching = false))
    }

    /** The cast from AIOMetadata, which needs no server and no picture. */
    private suspend fun cast(): SceneCastState {
        val titleIds = titleIds()
        if (cast.isEmpty()) cast = people.cast(title, titleIds).ifEmpty { title.cast }.distinctBy { it.castKey }
        return SceneCastState(
            cast = cast.map { ScenePerson(key = "cast:${it.castKey}", person = it) },
            titleTmdbId = titleIds.tmdbId,
        )
    }

    private val MetaCastMember.castKey: String get() = tmdbId?.toString() ?: name

    private suspend fun titleIds(): AioIds = ids ?: people.ids(title).also { ids = it }

    /** Null when there is no server, or it could not know what this is. */
    private suspend fun video(lengthMs: Long): XrayVideo? {
        if (client.serverCount == 0) return null
        val titleIds = titleIds()
        return XrayVideo(
            imdbId = titleIds.imdbId,
            tvdbId = titleIds.tvdbId?.toString()?.takeUnless { title.isMovie },
            tmdbId = titleIds.tmdbId?.toString(),
            season = title.season?.takeUnless { title.isMovie },
            episode = title.episode?.takeUnless { title.isMovie },
            lengthSeconds = lengthMs / 1000.0,
            language = language,
        ).takeIf { it.isKnown && it.lengthSeconds in LengthsKnown }
    }

    /** Takes the pictures the server asks for, during the wait it asks for. */
    private suspend fun takePictures(next: XrayNext, pause: Pause, frames: SceneFrames) = coroutineScope {
        launch { delay(if (next.pictures.isEmpty()) next.waitMs.coerceAtLeast(MinWaitMs) else next.waitMs) }
        for (second in next.pictures) {
            if (pause.pictures.size >= MaxPictures) break
            val frame = frames.at((second * 1000).toLong(), next.width)
            pause.pictures += XrayPicture(frame?.let { it.atMs / 1000.0 } ?: second, frame?.jpeg)
        }
    }

    /** Both servers can have too much to do for a moment. */
    private suspend fun askPatiently(
        video: XrayVideo,
        atSeconds: Double,
        pictures: List<XrayPicture>,
        send: JsonObject?,
    ): XrayAnswer {
        repeat(BusyAttempts - 1) {
            try {
                return ask(video, atSeconds, pictures, send)
            } catch (error: XrayException) {
                if (!error.isBusy) throw error
            }
            delay(BusyWaitMs)
        }
        return ask(video, atSeconds, pictures, send)
    }

    /** Asks the server in use, and the others when that one does not answer or is busy. */
    private suspend fun ask(
        video: XrayVideo,
        atSeconds: Double? = null,
        pictures: List<XrayPicture> = emptyList(),
        send: JsonObject? = null,
    ): XrayAnswer {
        var failure: Throwable? = null
        repeat(client.serverCount) {
            try {
                return client.look(server, video, atSeconds, pictures, send)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if ((error as? XrayException)?.isWrongQuestion == true) throw error
                failure = error
                server = (server + 1) % client.serverCount
            }
        }
        throw failure ?: IllegalStateException("no XrayDB server")
    }

    private suspend fun quietly(block: suspend () -> Unit) {
        try {
            block()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            // Never the message: it can carry the server's address, and that ends in the key.
            val status = (error as? XrayException)?.status
            InAppLogger.warn(LogTag, "lookup failed: ${error::class.simpleName}${status?.let { " $it" }.orEmpty()}")
        }
    }

    /**
     * Somebody was picked on [card]. When the server's own guess for that face does not have them among
     * its people, the guess is wrong: then this is what tells the server, to be pressed like any button.
     */
    fun pick(card: ScenePerson, person: MetaCastMember): SceneButton? {
        // On an ordinary doubtful face everybody to pick is one of the server's own.
        val face = pause?.wrongFaces?.firstOrNull { it.isAt(card.box) } ?: return null
        face.offered = card.doubt?.options
        val guess = face.guess ?: return null
        val given = guess.doubt?.options ?: listOf(guess.person)
        if (given.any { AioPeople.sameName(it.name, person.name) }) return null
        return guess.buttons.firstOrNull()
    }

    /** Remembers that the card with this button is wrong: about its face, or about somebody being there. */
    private suspend fun reject(pause: Pause, pressed: SceneButton) {
        val index = pause.shown.inScene.indexOfFirst { pressed in it.buttons }
        val card = pause.shown.inScene.getOrNull(index) ?: return
        val names = (card.doubt?.options ?: listOf(card.person)).map { AioPeople.nameKey(it.name) }
        val box = card.box
        // Nor should the same name come back as somebody seen a moment before or after.
        if (card.doubt == null) pause.wrongNames += names
        if (box == null) return
        val known = pause.wrongFaces.firstOrNull { it.isAt(box) }
        if (known != null) {
            known.names += names
            return
        }
        val face = WrongFace(box, index, names.toMutableSet(), card.doubt?.face)
        pause.wrongFaces += face
        quietly { face.cutOut = pause.mainPicture()?.let { cutOut(it, box) } }
    }

    /** The server's cards, with those the viewer said are wrong turned into who it could be instead. */
    private suspend fun arrange(pause: Pause): List<ScenePerson> {
        val (wrong, others) = introduce(pause.cards).partition { card -> pause.wrongFaces.any { it.isAt(card.box) } }
        val right = others.filterNot { it.box == null && AioPeople.nameKey(it.person.name) in pause.wrongNames }
        val result = right.toMutableList()
        for (face in pause.wrongFaces.sortedBy { it.index }) {
            val guess = wrong.firstOrNull { face.isAt(it.box) }
            face.guess = guess
            val options = face.offered ?: whoItCouldBe(face, guess, right)
            if (options.isEmpty()) continue
            result.add(
                face.index.coerceAtMost(result.size),
                ScenePerson(
                    key = "wrong:${face.box.joinToString("-")}",
                    person = MetaCastMember(name = "", photo = guess?.takeIf { it.doubt != null }?.person?.photo),
                    doubt = SceneDoubt(
                        heading = guess?.doubt?.heading,
                        face = guess?.doubt?.face ?: face.face.takeIf { face.cutOut == null },
                        options = options,
                        cutOut = face.cutOut,
                    ),
                    box = face.box,
                ),
            )
        }
        return result
    }

    /** The server's next guess first, then who else is in the scene, then the rest of the cast. */
    private fun whoItCouldBe(face: WrongFace, guess: ScenePerson?, right: List<ScenePerson>): List<MetaCastMember> {
        // Nobody is in the picture twice.
        val taken = right.filter { it.doubt == null && it.box != null }.map { AioPeople.nameKey(it.person.name) }
        val nearby = right.filter { it.doubt == null && it.box == null }.map { it.person }
        return (guess?.let { it.doubt?.options ?: listOf(it.person) }.orEmpty() + nearby + cast)
            .distinctBy { AioPeople.nameKey(it.name) }
            .filter { person -> AioPeople.nameKey(person.name).let { it !in face.names && it !in taken } }
    }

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
                box = card.box,
            )
        }
    }

    private suspend fun introduce(card: XrayCard): MetaCastMember = byName.getOrPut(AioPeople.nameKey(card.name)) {
        val known = cast.firstOrNull { it.tmdbId != null && it.tmdbId == card.tmdbId }
            ?: cast.firstOrNull { AioPeople.sameName(it.name, card.name) }
            ?: if (card.tmdbId == null) people.find(card.name) else null
        MetaCastMember(
            name = known?.name ?: card.name,
            character = known?.character?.takeIf { it.isNotBlank() } ?: card.line,
            photo = known?.photo ?: card.picture,
            tmdbId = known?.tmdbId ?: card.tmdbId,
        )
    }

    private companion object {
        const val LogTag = "Player/SceneCast"
        /** The server ends it much earlier; this is for one that never does. */
        const val MaxRounds = 20
        const val MinWaitMs = 1_000L
        /** The server leaves out any other length, and without one nothing gets onto its list. */
        val LengthsKnown = 60.0..86_400.0
        /** The server takes no more in one question. */
        const val MaxPictures = 5
        const val BusyAttempts = 3
        const val BusyWaitMs = 5_000L
        /** The same face, in thousandths of the picture. */
        const val SameBoxReach = 15
    }
}

/** Whether there is a server to ask at all. */
internal val isSceneCastServerAvailable: Boolean get() = XrayClient.default.serverCount > 0
