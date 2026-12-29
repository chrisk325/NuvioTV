package com.nuvio.tv.core.xray

import com.nuvio.tv.core.aiometadata.InAppLogger
import com.nuvio.tv.core.aiometadata.AioIds
import com.nuvio.tv.core.aiometadata.AioPeople
import com.nuvio.tv.domain.model.MetaCastMember
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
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
    val titleTmdbId: Int? = null,
) {
    val isEmpty: Boolean get() = inScene.isEmpty() && cast.isEmpty()
}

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
    /** It is exactly the picture that is on screen, not the closest one the stream could be opened at. */
    val exact: Boolean,
)

internal fun interface SceneFrames {
    /** A picture from around [positionMs], or null when this stream should not be opened a second time. */
    suspend fun near(positionMs: Long): SceneFrame?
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
 * Finds out who is in a paused scene. XrayDB matches the faces in the picture with the cast; everything
 * shown about the people it names comes from AIOMetadata. Kept for as long as one title plays, so a
 * later pause does not ask for its cast again.
 */
internal class SceneCastFinder(
    private val title: SceneTitle,
    private val client: XrayClient = XrayClient.default,
    private val people: ScenePeople = AioScenePeople,
) {
    private var ids: AioIds? = null
    private var cast: List<MetaCastMember> = emptyList()
    private var xray: XrayCast? = null
    /** The server in use; the next one takes over when it is gone or busy. */
    private var server = 0
    private val byName = mutableMapOf<String, MetaCastMember>()

    /** The cast from AIOMetadata, which needs no server and no picture. */
    suspend fun cast(): SceneCastState {
        val titleIds = this.ids ?: people.ids(title).also { this.ids = it }
        if (cast.isEmpty()) cast = people.cast(title, titleIds).ifEmpty { title.cast.distinctBy { it.tmdbId ?: it.name } }
        return SceneCastState(cast = cast, titleTmdbId = titleIds.tmdbId)
    }

    /**
     * Names the people in the scene paused at [atMs], telling [onState] whenever there is more to
     * show. [paused] is the picture on screen, null when there is none.
     */
    suspend fun find(
        atMs: Long,
        lengthMs: Long,
        paused: SceneFrame?,
        frames: SceneFrames,
        onState: (SceneCastState) -> Unit,
    ) {
        var state = cast()
        val titleIds = this.ids ?: return
        val question = XrayTitle(
            imdbId = titleIds.imdbId,
            tvdbId = titleIds.tvdbId?.toString()?.takeUnless { title.isMovie },
            tmdbId = titleIds.tmdbId?.toString(),
            season = title.season?.takeUnless { title.isMovie },
            episode = title.episode?.takeUnless { title.isMovie },
        )
        if (client.serverCount == 0 || !question.isKnown) {
            onState(state)
            return
        }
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
                    look(question, paused, atMs.takeIf { paused.exact }, lengthSeconds) { answer ->
                        found.addSure(answer)
                        if (found.isNotEmpty() || !answer.more) {
                            state = state.copy(inScene = found.values.toList())
                            onState(state)
                        }
                    }
                }
                // One picture names only who faces the camera just then; a moment earlier and later adds
                // the others in the scene.
                for (offsetMs in NearbyOffsetsMs) {
                    val nearMs = atMs + offsetMs
                    if (nearMs < 0L || nearMs > lengthMs) continue
                    val nearby = frames.near(nearMs) ?: break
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
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            // Never the message: it can carry the server's address, and that ends in the key.
            val status = (error as? XrayException)?.status
            InAppLogger.warn(LogTag, "lookup failed: ${error::class.simpleName}${status?.let { " $it" }.orEmpty()}")
        }
        onState(state.copy(searching = false))
    }

    private suspend fun MutableMap<String, MetaCastMember>.addSure(answer: XrayLook) {
        for (person in answer.people) {
            val key = AioPeople.nameKey(person.name)
            if (person.sure && key !in this) this[key] = introduce(person)
        }
    }

    /** The title as the server in use knows it, from the next server when that one does not answer. */
    private suspend fun xrayCast(question: XrayTitle, lengthSeconds: Int): XrayCast {
        xray?.let { return it }
        while (true) {
            try {
                return client.cast(server, question, lengthSeconds).also { xray = it }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (!useNextServer(error)) throw error
            }
        }
    }

    /** False when [error] is not the server's trouble, or no other server is left to ask. */
    private fun useNextServer(error: Throwable): Boolean {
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
        frame: SceneFrame,
        atMs: Long?,
        lengthSeconds: Int,
        onAnswer: suspend (XrayLook) -> Unit,
    ) {
        for (attempt in 1..LookAttempts) {
            val known = xrayCast(question, lengthSeconds)
            val waitMs = try {
                val answer = client.look(known, frame.jpeg, atMs?.let { it / 1000.0 }, lengthSeconds)
                onAnswer(answer)
                if (!answer.more || answer.people.count { it.sure } >= answer.faces) return
                LearningWaitMs
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (attempt == LookAttempts) throw error
                val status = error as? XrayException
                when {
                    status?.isUnknownTitle == true -> {
                        xray = null
                        0L
                    }
                    status?.isTooOften == true -> TooOftenWaitMs
                    useNextServer(error) -> 0L
                    else -> throw error
                }
            }
            if (attempt < LookAttempts) delay(waitMs)
        }
    }

    private suspend fun introduce(person: XrayPerson): MetaCastMember = byName.getOrPut(AioPeople.nameKey(person.name)) {
        val known = cast.firstOrNull { AioPeople.sameName(it.name, person.name) } ?: people.find(person.name)
        MetaCastMember(
            name = known?.name ?: person.name,
            character = known?.character?.takeIf { it.isNotBlank() } ?: person.role,
            photo = known?.photo ?: person.photo,
            tmdbId = known?.tmdbId,
        )
    }

    private companion object {
        const val LogTag = "Player/SceneCast"
        const val LookAttempts = 4
        const val LearningWaitMs = 2_000L
        const val TooOftenWaitMs = 5_000L
        val NearbyOffsetsMs = listOf(-4_000L, 4_000L)
    }
}

/** Whether there is a server to ask at all. */
internal val isSceneCastServerAvailable: Boolean get() = XrayClient.default.serverCount > 0

/** Whom others found within [SpotReachSeconds] of [second], the closest first. */
internal fun XrayCast.peopleNear(second: Double): List<XrayPerson> {
    val byName = people.associateBy { it.name }
    return spots
        .filter { abs(it.second - second) <= SpotReachSeconds }
        .sortedBy { abs(it.second - second) }
        .flatMap { it.names }
        .distinct()
        .mapNotNull { byName[it] }
}

private const val SpotReachSeconds = 5.0
