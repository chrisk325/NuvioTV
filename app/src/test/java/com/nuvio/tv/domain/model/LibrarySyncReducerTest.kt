package com.nuvio.tv.domain.model

import com.nuvio.tv.data.mediaserver.ServerItemRef
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LibrarySyncReducerTest {
    @Test
    fun deletingFinalItemCreatesExplicitDeleteMutation() {
        val state = LibrarySyncState(
            items = listOf(libraryItem("item")),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.deleteLocal(
            state = state,
            contentId = "item",
            contentType = "movie"
        )

        assertTrue(result.items.isEmpty())
        assertTrue(result.pendingUpsertKeys.isEmpty())
        assertEquals(listOf("item"), result.pendingDeleteKeys.map { it.contentId })
    }

    @Test
    fun snapshotOverlaysPendingMutationsOnRemoteState() {
        val localChanged = libraryItem("changed", addedAt = 30L)
        val state = LibrarySyncState(
            items = listOf(localChanged),
            pendingUpsertKeys = listOf(localChanged.toLibrarySyncKey()),
            pendingDeleteKeys = listOf(
                LibrarySyncKey(contentId = "deleted", contentType = "movie")
            ),
            deltaInitialized = false,
            mutationRevision = 2L
        )

        val result = LibrarySyncReducer.applySnapshot(
            state = state,
            remoteItems = listOf(
                libraryItem("changed", addedAt = 10L),
                libraryItem("kept", addedAt = 20L),
                libraryItem("deleted", addedAt = 15L)
            ),
            cursorEventId = 8L
        )

        assertEquals(
            setOf("changed", "kept"),
            result.state.items.mapTo(mutableSetOf(), SavedLibraryItem::id)
        )
        assertEquals(30L, result.state.items.first { it.id == "changed" }.addedAt)
        assertEquals(8L, result.state.deltaCursorEventId)
        assertTrue(result.preservedLocalItems)
    }

    @Test
    fun emptyLegacySnapshotQueuesEveryDesiredLocalItem() {
        val legacy = libraryItem("legacy")
        val newlyAdded = libraryItem("new")
        val state = LibrarySyncState(
            items = listOf(legacy, newlyAdded),
            pendingUpsertKeys = listOf(newlyAdded.toLibrarySyncKey()),
            deltaInitialized = false,
            mutationRevision = 1L
        )

        val result = LibrarySyncReducer.applySnapshot(
            state = state,
            remoteItems = emptyList(),
            cursorEventId = 12L
        )

        assertEquals(
            setOf("legacy", "new"),
            result.state.items.mapTo(mutableSetOf(), SavedLibraryItem::id)
        )
        assertEquals(
            setOf("legacy", "new"),
            result.state.pendingUpsertKeys.mapTo(mutableSetOf()) { it.contentId }
        )
        assertEquals(2L, result.state.mutationRevision)
        assertTrue(result.preservedLocalItems)
    }

    @Test
    fun deltaAppliesInEventOrderAndPreservesLocalLogo() {
        val existing = libraryItem("existing", logo = "local-logo")
        val remoteExisting = libraryItem("existing", addedAt = 2L)
        val added = libraryItem("added", addedAt = 3L)
        val state = LibrarySyncState(
            items = listOf(existing),
            deltaCursorEventId = 5L,
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.applyDelta(
            state = state,
            events = listOf(
                LibraryDeltaEvent(7L, "upsert", added),
                LibraryDeltaEvent(6L, "upsert", remoteExisting)
            )
        )

        assertEquals(setOf("existing", "added"), result.state.items.map { it.id }.toSet())
        assertEquals("local-logo", result.state.items.first { it.id == "existing" }.logo)
        assertEquals(7L, result.state.deltaCursorEventId)
        assertEquals(2, result.appliedUpserts)
    }

    @Test
    fun deltaPreservesPendingLocalMutationAndAdvancesCursor() {
        val local = libraryItem("local", addedAt = 20L)
        val state = LibrarySyncState(
            items = listOf(local),
            deltaCursorEventId = 10L,
            deltaInitialized = true,
            pendingUpsertKeys = listOf(local.toLibrarySyncKey()),
            mutationRevision = 1L
        )

        val result = LibrarySyncReducer.applyDelta(
            state = state,
            events = listOf(
                LibraryDeltaEvent(11L, "delete", local)
            )
        )

        assertEquals(listOf("local"), result.state.items.map { it.id })
        assertEquals(11L, result.state.deltaCursorEventId)
        assertEquals(0, result.appliedDeletes)
    }

    @Test
    fun stalePushAcknowledgementCannotClearNewerMutation() {
        val first = LibrarySyncReducer.upsertLocal(
            state = LibrarySyncState(deltaInitialized = true),
            item = libraryItem("first"),
            nowEpochMs = 1L
        )
        val second = LibrarySyncReducer.upsertLocal(
            state = first,
            item = libraryItem("second"),
            nowEpochMs = 2L
        )

        val acknowledged = LibrarySyncReducer.acknowledgePush(
            state = second,
            expectedMutationRevision = first.mutationRevision
        )

        assertNull(acknowledged)
        assertEquals(2, second.pendingUpsertKeys.size)
    }

    @Test
    fun sanitizingPersistedDeleteKeepsItemRemoved() {
        val state = LibrarySyncReducer.sanitize(
            LibrarySyncState(
                items = listOf(libraryItem("item")),
                pendingDeleteKeys = listOf(
                    LibrarySyncKey(contentId = "item", contentType = "movie")
                )
            )
        )

        assertTrue(state.items.isEmpty())
        assertFalse(state.pendingDeleteKeys.isEmpty())
    }

    @Test
    fun snapshotKeepsLocalServerTitles() {
        val serverItem = libraryItem(ServerItemRef("c1", "42").encode())
        val state = LibrarySyncState(
            items = listOf(serverItem, libraryItem("gone")),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.applySnapshot(
            state = state,
            remoteItems = listOf(libraryItem("remote")),
            cursorEventId = 3L
        )

        assertEquals(
            setOf("remote", serverItem.id),
            result.state.items.mapTo(mutableSetOf(), SavedLibraryItem::id)
        )
        assertFalse(result.preservedLocalItems)
    }

    @Test
    fun savingWithoutStatusStartsAsPlanToWatchAndKeepsAnEarlierStatus() {
        val first = LibrarySyncReducer.upsertLocal(
            state = LibrarySyncState(deltaInitialized = true),
            item = libraryItem("item", addedAt = 0L),
            nowEpochMs = 5L
        )
        assertEquals("plantowatch", first.items.single().status)
        assertEquals(5L, first.items.single().statusUpdatedAt)

        val completed = LibrarySyncReducer.setStatuses(
            state = first,
            changes = listOf(LibraryStatusChange("item", "movie", com.nuvio.tv.core.tracking.TrackingListStatus.COMPLETED, 9L))
        )
        assertEquals(1, completed.affectedCount)

        val resaved = LibrarySyncReducer.upsertLocal(
            state = completed.state,
            item = libraryItem("item", addedAt = 20L),
            nowEpochMs = 20L
        )
        assertEquals("completed", resaved.items.single().status)
        assertEquals(9L, resaved.items.single().statusUpdatedAt)
    }

    @Test
    fun olderStatusChangeIsIgnored() {
        val state = LibrarySyncState(
            items = listOf(libraryItem("item").copy(status = "watching", statusUpdatedAt = 50L)),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.setStatuses(
            state = state,
            changes = listOf(LibraryStatusChange("item", "movie", com.nuvio.tv.core.tracking.TrackingListStatus.DROPPED, 40L))
        )

        assertEquals(0, result.affectedCount)
        assertEquals("watching", result.state.items.single().status)
    }

    @Test
    fun snapshotKeepsLocalStatusWhenServerHasNoneAndTakesNewerRemoteStatusForPendingItems() {
        val unsent = libraryItem("pending").copy(status = "watching", statusUpdatedAt = 10L)
        val synced = libraryItem("synced").copy(status = "dropped", statusUpdatedAt = 3L)
        val state = LibrarySyncState(
            items = listOf(unsent, synced),
            pendingUpsertKeys = listOf(unsent.toLibrarySyncKey()),
            deltaInitialized = true
        )

        val result = LibrarySyncReducer.applySnapshot(
            state = state,
            remoteItems = listOf(
                libraryItem("pending").copy(status = "completed", statusUpdatedAt = 20L),
                libraryItem("synced")
            ),
            cursorEventId = 1L
        )

        val byId = result.state.items.associateBy { it.id }
        assertEquals("completed", byId.getValue("pending").status)
        assertEquals("dropped", byId.getValue("synced").status)
        // A server without statuses is asked for a full pull again next time.
        assertEquals(0, result.state.snapshotVersion)
    }

    private fun libraryItem(
        id: String,
        addedAt: Long = 1L,
        logo: String? = null
    ): SavedLibraryItem {
        return SavedLibraryItem(
            id = id,
            type = "movie",
            name = id,
            poster = null,
            posterShape = PosterShape.POSTER,
            background = null,
            description = null,
            releaseInfo = null,
            imdbRating = null,
            genres = emptyList(),
            addonBaseUrl = null,
            logo = logo,
            addedAt = addedAt
        )
    }
}
