package com.nuvio.shared.usenet

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UsenetIndexerOverridesTest {
    private val indexer = UsenetIndexer(id = "i", name = "Geek", apiUrl = "https://indexer.example", apiKey = "k", apiPath = "/api")

    @Test
    fun categoriesDefaultAndOverride() {
        assertEquals("2000", indexer.categories(series = false))
        assertEquals("5000", indexer.categories(series = true))
        val custom = indexer.copy(movieCategories = " 2000, 2100,,2100 ", tvCategories = "5000,100040")
        assertEquals("2000,2100", custom.categories(series = false))
        assertEquals("5000,100040", custom.categories(series = true))
        val url = NewznabProtocol.searchUrl(custom, UsenetSearchRequest(imdbId = "tt0111161"), NewznabCapabilities())!!
        assertEquals("2000,2100", url.parameters["cat"])
    }

    @Test
    fun invalidValuesAreRejected() {
        assertFailsWith<IllegalArgumentException> { indexer.copy(movieCategories = "movies").validate() }
        assertFailsWith<IllegalArgumentException> { indexer.copy(searchUserAgent = "a\nb").validate() }
        assertFailsWith<IllegalArgumentException> { indexer.copy(timeoutSeconds = 0).validate() }
        indexer.copy(movieCategories = "2000,2040", searchUserAgent = "Custom/1.0", timeoutSeconds = 60).validate()
    }

    @Test
    fun searchAgentFallsBackToTheGlobalOne() {
        assertEquals("Global/1", indexer.searchAgent("Global/1"))
        assertEquals("Mine/2", indexer.copy(searchUserAgent = " Mine/2 ").searchAgent("Global/1"))
        assertEquals(25_000L, indexer.timeoutMillis)
        assertEquals(60_000L, indexer.copy(timeoutSeconds = 60).timeoutMillis)
    }

    @Test
    fun downloadAgentTravelsAsARequestHeader() {
        assertNull(BuiltInUsenetService.hints(null, null, " "))
        val hints = BuiltInUsenetService.hints("g", 10, "Grabber/1")!!
        assertEquals(mapOf("User-Agent" to "Grabber/1"), hints.proxyHeaders?.request)
        assertNull(BuiltInUsenetService.hints("g", 10)?.proxyHeaders)
    }

    @Test
    fun draftKeepsTheOverrides() {
        val draft = UsenetIndexerDraft(indexer.copy(downloadUserAgent = "D/1", timeoutSeconds = 45), false)
        assertEquals(45, draft.timeoutSeconds)
        draft.timeoutSeconds = -1
        draft.tvCategories = "5000, 5070"
        val built = draft.build()
        assertNull(built.timeoutSeconds)
        assertEquals("5000,5070", built.tvCategories)
        assertEquals("D/1", built.downloadUserAgent)
        assertTrue(UsenetIndexerDraft.isValidCategories("2000, 2100"))
    }

    @Test
    fun theDefaultFromBeforeTheRenameIsNotKeptAsAChoice() {
        val old = UsenetConfiguration(searchUserAgent = "nuviotvos/1.0.0", downloadUserAgent = "Mine/1").sanitized()
        assertEquals("", old.searchUserAgent)
        assertEquals("kuviotvos/1.0.0", old.searchAgent)
        assertEquals("Mine/1", old.downloadAgent)
    }
}
