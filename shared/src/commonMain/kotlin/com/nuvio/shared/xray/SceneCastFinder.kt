package com.nuvio.shared.xray

import com.nuvio.shared.CoreSubscription
import com.nuvio.shared.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.abs

/** Who the pause screen shows. */
data class SceneCastState(
    /** The server is still being asked. */
    val searching: Boolean = false,
    /** The people in the paused scene; empty until they are found, or when nobody was. */
    val inScene: List<MetaCastMember> = emptyList(),
    /** Everybody in the film or episode. */
    val cast: List<MetaCastMember> = emptyList(),
    /** TMDB's id of what is playing, so that it is left out of what its actors are known for. */
    val titleTmdbId: Int? = null
) {
    val isEmpty: Boolean get() = inScene.isEmpty() && cast.isEmpty()
}

/** One person as the pause screen introduces them (dates as TMDB gives them: ISO). */
data class ScenePersonIntro(
    val photo: String?,
    val birthday: String?,
    val deathday: String?,
    val knownFor: List<SceneKnownFor>
)

data class SceneKnownFor(val title: String, val poster: String)

/** A picture of the video itself as base64 JPEG, without the player's controls or its pause screen. */
class SceneFrame(
    val jpegBase64: String,
    /** It is exactly the picture on screen, not one taken from the stream near it. */
    val exact: Boolean
)

/** Takes the picture asked for in [SceneFrames.near]; null when there is none. Any thread. */
class SceneFrameAnswer internal constructor() {
    internal val picture = CompletableDeferred<String?>()
    fun give(jpegBase64: String?) { picture.complete(jpegBase64) }
}

/** Pictures from around the paused one, made by the player's screen. Called on the main thread. */
interface SceneFrames {
    /** Gives [answer] a picture from [positionMs], or null when the stream should not be opened again. */
    fun near(positionMs: Long, answer: SceneFrameAnswer)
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
 * Finds out who is in a paused scene (port of Android SceneCastFinder). XrayDB matches the faces in
 * the picture with the cast; everything shown about the people it names comes from TMDB. Kept for as
 * long as one title plays, so a later pause does not ask for its cast again.
 */
class SceneCastFinder internal constructor(
    private val isMovie: Boolean,
    private val season: Int?,
    private val episode: Int?,
    /** The cast the app already has, for when TMDB has none. */
    private val knownCast: List<MetaCastMember>,
    private val client: XrayClient,
    private val people: ScenePeople,
    private val scope: CoroutineScope
) {
    private var ids: SceneIds? = null
    private var cast: List<MetaCastMember> = emptyList()
    private var xray: XrayCast? = null
    /** The server in use; the next one takes over when it is gone or busy. */
    private var server = 0
    private val byName = mutableMapOf<String, MetaCastMember>()

    /**
     * Names the people in the scene paused at [atMs], telling [onState] whenever there is more to
     * show (searching is false in the last one). [paused] is the picture on screen, or null.
     */
    fun start(atMs: Long, lengthMs: Long, paused: SceneFrame?, frames: SceneFrames, onState: (SceneCastState) -> Unit): CoreSubscription {
        val job = scope.launch {
            try {
                find(atMs, lengthMs, paused, frames, onState)
            } finally {
                frames.close()
            }
        }
        return object : CoreSubscription { override fun cancel() = job.cancel() }
    }

    internal suspend fun find(atMs: Long, lengthMs: Long, paused: SceneFrame?, frames: SceneFrames, onState: (SceneCastState) -> Unit) {
        val titleIds = ids ?: people.ids().also { ids = it }
        if (cast.isEmpty()) cast = people.cast(titleIds).ifEmpty { knownCast.distinctBy { it.tmdbId ?: it.name } }
        var state = SceneCastState(cast = cast, titleTmdbId = titleIds.tmdbId)
        val question = XrayTitle(
            imdbId = titleIds.imdbId,
            tvdbId = titleIds.tvdbId?.toString()?.takeUnless { isMovie },
            tmdbId = titleIds.tmdbId?.toString(),
            season = season.takeUnless { isMovie },
            episode = episode.takeUnless { isMovie }
        )
        if (client.serverCount == 0 || !question.isKnown) return onState(state)
        state = state.copy(searching = true)
        onState(state)
        val lengthSeconds = (lengthMs / 1000).toInt()
        val found = LinkedHashMap<String, MetaCastMember>()
        try {
            val known = xrayCast(question, lengthSeconds)
            if (!known.onlyVoices) {
                // Somebody may have paused here before: their names can be up while the faces are compared.
                val early = known.peopleNear(atMs / 1000.0).map { introduce(it) }
                if (early.isNotEmpty()) {
                    state = state.copy(inScene = early)
                    onState(state)
                }
                if (paused != null) {
                    look(question, paused.jpegBase64, atMs.takeIf { paused.exact }, lengthSeconds) { answer ->
                        found.addSure(answer)
                        if (found.isNotEmpty() || !answer.more) {
                            state = state.copy(inScene = found.values.toList())
                            onState(state)
                        }
                    }
                }
                // One picture names only who faces the camera just then; a moment earlier and later
                // adds the others in the scene.
                for (offsetMs in NEARBY_OFFSETS_MS) {
                    val nearMs = atMs + offsetMs
                    if (nearMs < 0L || nearMs > lengthMs) continue
                    val nearby = picture(frames, nearMs) ?: break
                    look(question, nearby, null, lengthSeconds) { answer ->
                        val before = found.size
                        found.addSure(answer)
                        if (found.size > before) {
                            state = state.copy(inScene = found.values.toList())
                            onState(state)
                        }
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The cast is still shown. Nothing is logged: the address in the message ends in the key.
        }
        onState(state.copy(searching = false))
    }

    private suspend fun picture(frames: SceneFrames, positionMs: Long): String? {
        val answer = SceneFrameAnswer()
        frames.near(positionMs, answer)
        return withTimeoutOrNull(PICTURE_TIMEOUT_MS) { answer.picture.await() }
    }

    private suspend fun MutableMap<String, MetaCastMember>.addSure(answer: XrayLook) {
        for (person in answer.people) {
            val key = personNameKey(person.name)
            if (person.sure && key !in this) this[key] = introduce(person)
        }
    }

    /** The title as the server in use knows it, from the next server when that one does not answer. */
    private suspend fun xrayCast(question: XrayTitle, lengthSeconds: Int): XrayCast {
        xray?.let { return it }
        while (true) {
            try {
                return client.cast(server, question, lengthSeconds).also { xray = it }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (!useNextServer(e)) throw e
            }
        }
    }

    /** False when [error] is not the server's trouble, or no other server is left to ask. */
    private fun useNextServer(error: Exception): Boolean {
        if (error is XrayException && !error.isServerTrouble) return false
        // A title only means something to the server that gave it.
        xray = null
        if (server + 1 >= client.serverCount) {
            // The next pause starts with the first one again.
            server = 0
            return false
        }
        server += 1
        return true
    }

    /** Sends one picture, again while the server is learning this cast's faces. */
    private suspend fun look(
        question: XrayTitle,
        jpegBase64: String,
        atMs: Long?,
        lengthSeconds: Int,
        onAnswer: suspend (XrayLook) -> Unit
    ) {
        for (attempt in 1..LOOK_ATTEMPTS) {
            val known = xrayCast(question, lengthSeconds)
            val waitMs = try {
                val answer = client.look(known, jpegBase64, atMs?.let { it / 1000.0 }, lengthSeconds)
                onAnswer(answer)
                if (!answer.more || answer.people.count { it.sure } >= answer.faces) return
                LEARNING_WAIT_MS
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (attempt == LOOK_ATTEMPTS) throw e
                val status = e as? XrayException
                when {
                    status?.isUnknownTitle == true -> { xray = null; 0L }
                    status?.isTooOften == true -> TOO_OFTEN_WAIT_MS
                    useNextServer(e) -> 0L
                    else -> throw e
                }
            }
            if (attempt < LOOK_ATTEMPTS) delay(waitMs)
        }
    }

    private suspend fun introduce(person: XrayPerson): MetaCastMember {
        val key = personNameKey(person.name)
        byName[key]?.let { return it }
        val known = cast.firstOrNull { personNameKey(it.name) == key } ?: people.find(person.name)
        return MetaCastMember(
            name = known?.name ?: person.name,
            character = known?.character?.takeIf { it.isNotBlank() } ?: person.role,
            photo = known?.photo ?: person.photo,
            tmdbId = known?.tmdbId
        ).also { byName[key] = it }
    }

    private companion object {
        const val LOOK_ATTEMPTS = 4
        const val LEARNING_WAIT_MS = 2_000L
        const val TOO_OFTEN_WAIT_MS = 5_000L
        const val PICTURE_TIMEOUT_MS = 20_000L
        val NEARBY_OFFSETS_MS = listOf(-4_000L, 4_000L)
    }
}

/** Whom others found within a few seconds of [second], the closest first. */
internal fun XrayCast.peopleNear(second: Double): List<XrayPerson> {
    val byName = people.associateBy { it.name }
    return spots
        .filter { abs(it.second - second) <= SPOT_REACH_SECONDS }
        .sortedBy { abs(it.second - second) }
        .flatMap { it.names }
        .distinct()
        .mapNotNull { byName[it] }
}

private const val SPOT_REACH_SECONDS = 5.0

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
