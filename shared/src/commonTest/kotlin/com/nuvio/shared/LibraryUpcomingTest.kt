package com.nuvio.shared

import com.nuvio.shared.model.SavedItem
import com.nuvio.shared.model.WatchProgress
import com.nuvio.shared.storage.InMemoryStore
import com.nuvio.shared.util.currentTimeMillis
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Every library title still to come is in the Upcoming row, watched or not. */
class LibraryUpcomingTest {
    private val metas = mapOf(
        "movie/tt1" to """{"id":"tt1","type":"movie","name":"Future Film","released":"2099-03-01T00:00:00.000Z"}""",
        "movie/tt2" to """{"id":"tt2","type":"movie","name":"Old Film","released":"1999-03-01T00:00:00.000Z"}""",
        "series/tt3" to """{"id":"tt3","type":"series","name":"Never Started","videos":[
            {"id":"tt3:1:1","title":"One","season":1,"episode":1,"released":"2020-01-01T00:00:00.000Z"},
            {"id":"tt3:0:1","title":"Special","season":0,"episode":1,"released":"2098-01-01T00:00:00.000Z"},
            {"id":"tt3:3:2","title":"Later","season":3,"episode":2,"released":"2099-01-22T00:00:00.000Z"},
            {"id":"tt3:3:1","title":"Premiere","season":3,"episode":1,"released":"2099-01-15T00:00:00.000Z"}]}""",
        "series/tt4" to """{"id":"tt4","type":"series","name":"Over","status":"Ended","videos":[
            {"id":"tt4:1:1","title":"One","season":1,"episode":1,"released":"2010-01-01T00:00:00.000Z"}]}"""
    )
    private var asked = 0

    private fun client() = HttpClient(MockEngine { request ->
        val url = request.url.toString()
        val key = metas.keys.firstOrNull { url == "${Fixtures.CINEMETA}/meta/$it.json" }
        val json = headersOf("Content-Type", "application/json")
        when {
            url.startsWith("${Fixtures.CINEMETA}/manifest.json") -> respond(Fixtures.cinemetaManifest, HttpStatusCode.OK, json)
            key != null -> { asked++; respond("""{"meta":${metas[key]}}""", HttpStatusCode.OK, json) }
            else -> respond("not found", HttpStatusCode.NotFound)
        }
    })

    private fun saved(id: String, type: String) = SavedItem(id = id, type = type, name = id, savedAtMs = 1)

    @Test
    fun everythingStillToComeIsListedSoonestFirst() = runTest {
        val core = NuvioCore(InMemoryStore(), client(), StandardTestDispatcher(testScheduler))
        core.refreshAddons()
        listOf(saved("tt1", "movie"), saved("tt2", "movie"), saved("tt3", "series"), saved("tt4", "series"))
            .forEach { core.library.toggle(it) }
        core.refreshLibraryUpcoming()
        assertEquals(listOf("tt3:3:1", "tt1"), core.upcoming().map { it.videoId })
        assertTrue(core.upcoming().all { core.isUpcoming(it) })
        // Only the Upcoming row: Continue Watching doesn't fill with the library.
        assertTrue(core.continueWatching().isEmpty())

        // Nothing is due again right away.
        asked = 0
        core.refreshLibraryUpcoming()
        assertEquals(0, asked)

        // Being in the middle of a show doesn't take its next episode away.
        core.watchProgress.update(WatchProgress(contentId = "tt3", contentType = "series", videoId = "tt3:1:1",
            name = "Never Started", season = 1, episode = 1, positionMs = 900_000, durationMs = 3_000_000,
            updatedAtMs = currentTimeMillis()))
        assertEquals(listOf("tt3:3:1", "tt1"), core.upcoming().map { it.videoId })
        core.close()
    }

    @Test
    fun removedAndHiddenTitlesLeaveAndStayAway() = runTest {
        val store = InMemoryStore()
        val core = NuvioCore(store, client(), StandardTestDispatcher(testScheduler))
        core.refreshAddons()
        listOf(saved("tt1", "movie"), saved("tt3", "series")).forEach { core.library.toggle(it) }
        core.refreshLibraryUpcoming()
        core.hideUpcoming(core.upcoming().first { it.contentId == "tt1" })
        assertEquals(listOf("tt3"), core.upcoming().map { it.contentId })
        // Kept across launches.
        val again = NuvioCore(store, client(), StandardTestDispatcher(testScheduler))
        assertEquals(listOf("tt3"), again.upcoming().map { it.contentId })
        core.library.toggle(saved("tt3", "series"))
        core.refreshLibraryUpcoming()
        assertTrue(core.upcoming().isEmpty())
        again.close()
        core.close()
    }

    @Test
    fun checksAreSpacedByWhatCanStillChange() {
        val day = 86_400_000L
        val now = 1_795_564_800_000L
        assertEquals(now + 1000, nextLibraryCheck(true, false, now + 1000, now))
        assertEquals(now + day, nextLibraryCheck(false, false, now + 90 * day, now))
        assertEquals(now + 30 * day, nextLibraryCheck(true, true, null, now))
        assertTrue(nextLibraryCheck(false, false, now - day, now) > now + 3000 * day)
    }
}
