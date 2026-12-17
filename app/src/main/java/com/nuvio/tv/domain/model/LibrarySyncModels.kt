package com.nuvio.tv.domain.model

data class LibrarySyncKey(
    val contentId: String,
    val contentType: String
)

data class LibraryDeltaEvent(
    val eventId: Long,
    val operation: String,
    val item: SavedLibraryItem
)

data class LibrarySyncState(
    val items: List<SavedLibraryItem> = emptyList(),
    val deltaCursorEventId: Long = 0L,
    val deltaInitialized: Boolean = false,
    val pendingUpsertKeys: List<LibrarySyncKey> = emptyList(),
    val pendingDeleteKeys: List<LibrarySyncKey> = emptyList(),
    val mutationRevision: Long = 0L,
    /** Bumped when a full pull is needed again to pick up fields older pulls did not carry (statuses). */
    val snapshotVersion: Int = 0
) {
    val hasPendingMutations: Boolean
        get() = pendingUpsertKeys.isNotEmpty() || pendingDeleteKeys.isNotEmpty()

    val needsSnapshot: Boolean
        get() = !deltaInitialized || snapshotVersion < LIBRARY_SNAPSHOT_VERSION
}

const val LIBRARY_SNAPSHOT_VERSION = 1

data class LibraryStatusChange(
    val contentId: String,
    val contentType: String,
    val status: com.nuvio.tv.core.tracking.TrackingListStatus,
    val statusUpdatedAt: Long
)

data class LibrarySnapshotApplyResult(
    val state: LibrarySyncState,
    val preservedLocalItems: Boolean
)

data class LibraryStatusApplyResult(
    val state: LibrarySyncState,
    val affectedCount: Int
)

data class LibraryDeltaApplyResult(
    val state: LibrarySyncState,
    val appliedUpserts: Int,
    val appliedDeletes: Int
)

fun SavedLibraryItem.toLibrarySyncKey(): LibrarySyncKey {
    return LibrarySyncKey(
        contentId = id,
        contentType = type
    )
}

fun librarySyncIdentity(contentId: String, contentType: String): String {
    return "${contentType.trim().lowercase()}:${contentId.trim()}"
}
