package com.nuvio.shared

import com.nuvio.shared.data.parseMetaResponse
import com.nuvio.shared.storage.InMemoryStore
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class NextUpLocalTest {
    private val meta = parseMetaResponse("""
        {"meta":{"id":"tt9","type":"series","name":"Show","videos":[
          {"id":"tt9:1:1","title":"One","season":1,"episode":1,"released":"2020-01-01"},
          {"id":"tt9:1:2","title":"Two","season":1,"episode":2,"released":"2020-01-08"},
          {"id":"tt9:1:3","title":"Three","season":1,"episode":3,"released":"2020-01-15"}]}}
    """.trimIndent())!!

    private fun core(scope: kotlinx.coroutines.test.TestScope) = NuvioCore(
        InMemoryStore(), HttpClient(MockEngine { respond("", HttpStatusCode.NotFound) }), StandardTestDispatcher(scope.testScheduler)
    )

    @Test
    fun finishedEpisodeBecomesNextUp() = runTest {
        val core = core(this)
        val e1 = meta.videos[0]
        core.saveProgress(meta, e1.id, 1, 1, "One", positionMs = 2_700_000, durationMs = 3_000_000) // 90 %
        val cw = core.continueWatching()
        assertEquals(listOf("tt9:1:2"), cw.map { it.videoId })
        assertTrue(core.isUpNext(cw.single()))
        assertTrue(core.latestProgressFor("tt9")!!.isCompleted)
        core.close()
    }

    @Test
    fun watchedAfterMostOfItPlayedIsNotResumable() = runTest {
        val core = core(this)
        val e1 = meta.videos[0]
        core.saveProgress(meta, e1.id, 1, 1, "One", positionMs = 2_550_000, durationMs = 3_000_000) // 85 %
        assertEquals(listOf("tt9:1:1"), core.continueWatching().map { it.videoId })
        // A tracker (Trakt counts 80 %) or the episode card marks it watched.
        core.setWatched(meta, e1, true)
        assertEquals(listOf("tt9:1:2"), core.continueWatching().map { it.videoId })
        assertFalse(core.progressFor("tt9:1:1")?.isResumable == true)
        core.close()
    }

    @Test
    fun earlierWatchedPointFinishesTheEpisode() = runTest {
        val core = core(this)
        val e1 = meta.videos[0]
        core.settings.watchedThresholdPercent = 70
        core.saveProgress(meta, e1.id, 1, 1, "One", positionMs = 2_070_000, durationMs = 3_000_000) // 69 %
        assertEquals(listOf("tt9:1:1"), core.continueWatching().map { it.videoId })
        assertFalse(core.isWatched(meta, e1))
        core.saveProgress(meta, e1.id, 1, 1, "One", positionMs = 2_100_000, durationMs = 3_000_000) // 70 %
        assertTrue(core.isWatched(meta, e1))
        assertEquals(listOf("tt9:1:2"), core.continueWatching().map { it.videoId })
        // What is already watched stays so when the setting changes.
        core.settings.watchedThresholdPercent = 95
        assertTrue(core.latestProgressFor("tt9")!!.isCompleted)
        core.close()
    }

    @Test
    fun laterWatchedPointKeepsTheEpisodeResumable() = runTest {
        val core = core(this)
        val e1 = meta.videos[0]
        core.settings.watchedThresholdPercent = 95
        core.saveProgress(meta, e1.id, 1, 1, "One", positionMs = 2_790_000, durationMs = 3_000_000) // 93 %
        assertFalse(core.isWatched(meta, e1))
        assertTrue(core.progressFor("tt9:1:1")!!.isResumable)
        assertEquals(listOf("tt9:1:1"), core.continueWatching().map { it.videoId })
        // Marked watched by hand or a tracker: finished all the same.
        core.watched.mark("tt9:1:1", true)
        assertTrue(core.progressFor("tt9:1:1")!!.isCompleted)
        core.settings.watchedThresholdPercent = 10
        assertEquals(50, core.settings.watchedThresholdPercent)
        core.close()
    }

    @Test
    fun trackersFollowTheWatchedPoint() = runTest {
        val posted = mutableListOf<String>()
        val core = NuvioCore(InMemoryStore(), HttpClient(MockEngine { request ->
            val path = request.url.encodedPath
            if ("/scrobble/" in path) posted += path.substringAfterLast('/') + " " +
                (request.body as? io.ktor.http.content.TextContent)?.text.orEmpty().substringAfter("\"progress\":").trimEnd('}')
            val json = if (path == "/oauth/token/") """{"access_token":"t","refresh_token":"r","token_type":"Bearer","expires_in":3600}""" else "{}"
            respond(json, HttpStatusCode.OK, io.ktor.http.headersOf("Content-Type", "application/json"))
        }), StandardTestDispatcher(testScheduler))
        core.mdbListTracker.pollSignIn(com.nuvio.shared.tracking.DeviceSignIn("mdblist", "C", "u", "d", 5))
        suspend fun stop(video: Int, percent: Double): String {
            posted.clear()
            core.reportPlayback(meta, meta.videos[video], "stop", percent)
            // The client answers on its own threads.
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                kotlinx.coroutines.withTimeout(5_000) { while (posted.isEmpty()) { testScheduler.advanceUntilIdle(); kotlinx.coroutines.delay(10) } }
            }
            return posted.single()
        }
        core.settings.watchedThresholdPercent = 95
        assertEquals("pause 85", stop(0, 85.0).removeSuffix(".0"))
        assertEquals("stop 40", stop(0, 40.0).removeSuffix(".0"))
        assertEquals("stop 96", stop(0, 96.0).removeSuffix(".0"))
        core.settings.watchedThresholdPercent = 60
        assertEquals("stop 90", stop(1, 65.0).removeSuffix(".0"))
        core.close()
    }
}
