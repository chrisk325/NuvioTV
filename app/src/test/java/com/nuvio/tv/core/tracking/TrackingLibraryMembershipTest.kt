package com.nuvio.tv.core.tracking

import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.LibraryEntry
import com.nuvio.tv.domain.model.LibraryEntryInput
import com.nuvio.tv.domain.model.ListMembershipChanges
import com.nuvio.tv.domain.model.ListMembershipSnapshot
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackingLibraryMembershipTest {
    private val watching = statusTab("watching", setOf("series"))
    private val planned = statusTab("planned", setOf("movie", "series"))
    private val completed = statusTab("completed", setOf("movie", "series"), false)
    private val tabs = listOf(watching, planned, completed)

    @Test
    fun `merge keeps local membership with provider destinations`() {
        val localPlanned = localLibraryStatusKey(TrackingListStatus.PLAN_TO_WATCH)
        val result = mergeTrackingMembershipWithTabs(
            tabs,
            mapOf(localPlanned to true, planned.key to true, "stale" to true)
        )

        assertTrue(result.getValue(localPlanned))
        assertFalse(result.getValue(localLibraryStatusKey(TrackingListStatus.COMPLETED)))
        assertTrue(result.getValue(planned.key))
        assertFalse(result.getValue(watching.key))
        assertFalse("stale" in result)
    }

    @Test
    fun `selecting one provider status clears its sibling`() {
        val result = toggleTrackingMembershipSelection(
            tabs = tabs,
            membership = mapOf(watching.key to true, planned.key to false),
            listKey = planned.key,
            contentType = "series"
        )

        assertEquals(false, result?.get(watching.key))
        assertEquals(true, result?.get(planned.key))
    }

    @Test
    fun `movie cannot select a series only status`() {
        val result = toggleTrackingMembershipSelection(
            tabs = tabs,
            membership = emptyMap(),
            listKey = watching.key,
            contentType = "movie"
        )

        assertNull(result)
    }

    @Test
    fun `read only provider status cannot be selected`() {
        val result = toggleTrackingMembershipSelection(
            tabs = tabs,
            membership = emptyMap(),
            listKey = completed.key,
            contentType = "movie"
        )

        assertNull(result)
    }

    @Test
    fun `local status toggles independently of provider lists`() {
        val localCompleted = localLibraryStatusKey(TrackingListStatus.COMPLETED)
        val result = toggleTrackingMembershipSelection(
            tabs = tabs,
            membership = mapOf(planned.key to true, localCompleted to false),
            listKey = localCompleted,
            contentType = "movie"
        )

        assertEquals(true, result?.get(localCompleted))
        assertEquals(true, result?.get(planned.key))
    }

    @Test
    fun `picking a local status clears the other local statuses`() {
        val localPlanned = localLibraryStatusKey(TrackingListStatus.PLAN_TO_WATCH)
        val localWatching = localLibraryStatusKey(TrackingListStatus.WATCHING)
        val result = toggleTrackingMembershipSelection(
            tabs = tabs,
            membership = localLibraryMembership(TrackingListStatus.PLAN_TO_WATCH),
            listKey = localWatching,
            contentType = "series"
        )

        assertEquals(TrackingListStatus.WATCHING, result?.let(::selectedLocalLibraryStatus))
        assertEquals(false, result?.get(localPlanned))
    }

    @Test
    fun `unpicking the local status leaves the title out of the library`() {
        val localPlanned = localLibraryStatusKey(TrackingListStatus.PLAN_TO_WATCH)
        val result = toggleTrackingMembershipSelection(
            tabs = tabs,
            membership = localLibraryMembership(TrackingListStatus.PLAN_TO_WATCH),
            listKey = localPlanned,
            contentType = "movie"
        )

        assertNull(result?.let(::selectedLocalLibraryStatus))
    }

    @Test
    fun `movie cannot be put in a series only local status`() {
        val result = toggleTrackingMembershipSelection(
            tabs = tabs,
            membership = emptyMap(),
            listKey = localLibraryStatusKey(TrackingListStatus.WATCHING),
            contentType = "movie"
        )

        assertNull(result)
    }

    @Test
    fun `membership dispatch attempts every provider and isolates failures`() = runTest {
        val trakt = FakeLibraryProvider(TrackingProviderId.TRAKT, failure = IllegalStateException("offline"))
        val simkl = FakeLibraryProvider(TrackingProviderId.SIMKL)
        val changes = ListMembershipChanges(mapOf("list" to true))

        val failures = dispatchTrackingMembershipChanges(
            item = LibraryEntryInput("tt123", "movie", "Movie"),
            providerChanges = listOf(trakt to changes, simkl to changes),
            confirmedRemovalProviders = setOf(TrackingProviderId.SIMKL)
        )

        assertEquals(1, trakt.applyCalls)
        assertEquals(1, simkl.applyCalls)
        assertEquals(listOf(TrackingProviderId.TRAKT), failures.map { it.providerId })
        assertFalse(trakt.lastConfirmed)
        assertTrue(simkl.lastConfirmed)
    }

    private fun statusTab(
        key: String,
        contentTypes: Set<String>,
        destination: Boolean = true
    ) = LibraryListTab(
        key = key,
        title = key,
        type = LibraryListTab.Type.STATUS,
        trackingProviderId = TrackingProviderId.SIMKL.storageId,
        selectionGroup = "simkl:status",
        supportedContentTypes = contentTypes,
        isMembershipDestination = destination
    )

    private class FakeLibraryProvider(
        override val providerId: TrackingProviderId,
        private val failure: Throwable? = null
    ) : TrackingLibraryProvider {
        override val isAuthenticated = flowOf(true)
        override val isRefreshing = flowOf(false)
        override val items = flowOf(emptyList<LibraryEntry>())
        override val tabs = flowOf(emptyList<LibraryListTab>())
        var applyCalls = 0
        var lastConfirmed = false

        override fun recognizesListKey(key: String): Boolean = true
        override fun observeMembership(itemId: String, itemType: String): Flow<Set<String>> =
            flowOf(emptySet())

        override fun toggledDefaultMembership(
            currentMembership: Map<String, Boolean>
        ): Map<String, Boolean> = currentMembership
        override suspend fun getMembershipSnapshot(item: LibraryEntryInput) = ListMembershipSnapshot()

        override suspend fun applyMembershipChanges(
            item: LibraryEntryInput,
            changes: ListMembershipChanges,
            destructiveRemovalConfirmed: Boolean
        ) {
            applyCalls += 1
            lastConfirmed = destructiveRemovalConfirmed
            failure?.let { throw it }
        }

        override suspend fun refresh(intent: TrackingRefreshIntent) = Unit
    }
}
