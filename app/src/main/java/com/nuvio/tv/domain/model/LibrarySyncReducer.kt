package com.nuvio.tv.domain.model

import com.nuvio.tv.data.mediaserver.ServerItemRef

object LibrarySyncReducer {
    fun sanitize(state: LibrarySyncState): LibrarySyncState {
        val items = state.items.toItemMap()
        val pendingUpserts = state.pendingUpsertKeys.toKeyMap()
        val pendingDeletes = state.pendingDeleteKeys.toKeyMap()

        pendingUpserts.keys.retainAll(items.keys)
        pendingUpserts.keys.forEach(pendingDeletes::remove)
        pendingDeletes.keys.forEach(items::remove)

        return state.copy(
            items = items.values.toList(),
            deltaCursorEventId = state.deltaCursorEventId.coerceAtLeast(0L),
            pendingUpsertKeys = pendingUpserts.values.toList(),
            pendingDeleteKeys = pendingDeletes.values.toList(),
            mutationRevision = state.mutationRevision.coerceAtLeast(0L)
        )
    }

    fun upsertLocal(
        state: LibrarySyncState,
        item: SavedLibraryItem,
        nowEpochMs: Long
    ): LibrarySyncState {
        val current = sanitize(state)
        if (item.id.isBlank() || item.type.isBlank()) return current

        val savedItem = if (item.addedAt == 0L) {
            item.copy(addedAt = nowEpochMs)
        } else {
            item
        }
        val identity = librarySyncIdentity(savedItem.id, savedItem.type)
        val items = current.items.toItemMap()
        val storedItem = savedItem.withLocalStatus(items[identity])
        val pendingUpserts = current.pendingUpsertKeys.toKeyMap()
        val pendingDeletes = current.pendingDeleteKeys.toKeyMap()

        items[identity] = storedItem
        pendingUpserts[identity] = storedItem.toLibrarySyncKey()
        pendingDeletes.remove(identity)

        return current.copy(
            items = items.values.toList(),
            pendingUpsertKeys = pendingUpserts.values.toList(),
            pendingDeleteKeys = pendingDeletes.values.toList(),
            mutationRevision = current.mutationRevision + 1L
        )
    }

    fun deleteLocal(
        state: LibrarySyncState,
        contentId: String,
        contentType: String
    ): LibrarySyncState {
        val current = sanitize(state)
        val identity = librarySyncIdentity(contentId, contentType)
        val items = current.items.toItemMap()
        val removed = items.remove(identity) ?: return current
        val pendingUpserts = current.pendingUpsertKeys.toKeyMap()
        val pendingDeletes = current.pendingDeleteKeys.toKeyMap()

        pendingUpserts.remove(identity)
        pendingDeletes[identity] = removed.toLibrarySyncKey()

        return current.copy(
            items = items.values.toList(),
            pendingUpsertKeys = pendingUpserts.values.toList(),
            pendingDeleteKeys = pendingDeletes.values.toList(),
            mutationRevision = current.mutationRevision + 1L
        )
    }

    /**
     * Sets the statuses of titles already in the library. A change older than the title's current
     * status, or one to the status it already has, is skipped.
     */
    fun setStatuses(
        state: LibrarySyncState,
        changes: kotlin.collections.Collection<LibraryStatusChange>
    ): LibraryStatusApplyResult {
        val current = sanitize(state)
        val items = current.items.toItemMap()
        val pendingUpserts = current.pendingUpsertKeys.toKeyMap()
        var affected = 0
        changes.forEach { change ->
            val identity = librarySyncIdentity(change.contentId, change.contentType)
            val existing = items[identity] ?: return@forEach
            if (existing.libraryStatus == change.status || change.statusUpdatedAt <= existing.statusUpdatedAt) {
                return@forEach
            }
            items[identity] = existing.copy(
                status = change.status.wireValue,
                statusUpdatedAt = change.statusUpdatedAt
            )
            pendingUpserts[identity] = existing.toLibrarySyncKey()
            affected += 1
        }
        if (affected == 0) return LibraryStatusApplyResult(current, 0)
        return LibraryStatusApplyResult(
            state = current.copy(
                items = items.values.toList(),
                pendingUpsertKeys = pendingUpserts.values.toList(),
                mutationRevision = current.mutationRevision + 1L
            ),
            affectedCount = affected
        )
    }

    fun queueAllItemsForPush(state: LibrarySyncState): LibrarySyncState {
        val current = sanitize(state)
        val pendingUpserts = current.pendingUpsertKeys.toKeyMap()
        val pendingDeletes = current.pendingDeleteKeys.toKeyMap()
        val beforeUpserts = pendingUpserts.toMap()
        val beforeDeletes = pendingDeletes.toMap()

        current.items.forEach { item ->
            val identity = librarySyncIdentity(item.id, item.type)
            pendingUpserts[identity] = item.toLibrarySyncKey()
            pendingDeletes.remove(identity)
        }

        if (pendingUpserts == beforeUpserts && pendingDeletes == beforeDeletes) {
            return current
        }

        return current.copy(
            pendingUpsertKeys = pendingUpserts.values.toList(),
            pendingDeleteKeys = pendingDeletes.values.toList(),
            mutationRevision = current.mutationRevision + 1L
        )
    }

    fun applySnapshot(
        state: LibrarySyncState,
        remoteItems: kotlin.collections.Collection<SavedLibraryItem>,
        cursorEventId: Long
    ): LibrarySnapshotApplyResult {
        val current = sanitize(state)
        val localItems = current.items.toItemMap()
        val remoteItemsByKey = linkedMapOf<String, SavedLibraryItem>()
        remoteItems.forEach { remoteItem ->
            if (remoteItem.id.isBlank() || remoteItem.type.isBlank()) return@forEach
            val identity = librarySyncIdentity(remoteItem.id, remoteItem.type)
            remoteItemsByKey[identity] = remoteItem
                .withPreservedLogo(localItems[identity])
                .withPreservedLocalStatus(localItems[identity])
        }
        val pendingUpserts = current.pendingUpsertKeys.toKeyMap()
        val pendingDeletes = current.pendingDeleteKeys.toKeyMap()
        val beforeUpserts = pendingUpserts.toMap()
        val migrateLegacyLocal =
            !current.deltaInitialized &&
                remoteItemsByKey.isEmpty() &&
                localItems.isNotEmpty()

        val reconciledItems = if (migrateLegacyLocal) {
            localItems
        } else {
            pendingDeletes.keys.forEach(remoteItemsByKey::remove)
            pendingUpserts.keys.forEach { identity ->
                localItems[identity]?.let { localItem ->
                    remoteItemsByKey[identity] = localItem.withNewerStatusFrom(remoteItemsByKey[identity])
                }
            }
            localItems.filterValues { ServerItemRef.isServerId(it.id) }.forEach(remoteItemsByKey::putIfAbsent)
            remoteItemsByKey
        }

        if (migrateLegacyLocal) {
            localItems.forEach { (identity, item) ->
                pendingUpserts[identity] = item.toLibrarySyncKey()
            }
        }

        val pendingChanged = pendingUpserts != beforeUpserts
        return LibrarySnapshotApplyResult(
            state = current.copy(
                items = reconciledItems.values.toList(),
                deltaCursorEventId = cursorEventId.coerceAtLeast(0L),
                deltaInitialized = true,
                pendingUpsertKeys = pendingUpserts.values.toList(),
                pendingDeleteKeys = pendingDeletes.values.toList(),
                mutationRevision = current.mutationRevision + if (pendingChanged) 1L else 0L,
                // Pulled again until the server sends statuses, so titles saved elsewhere get theirs.
                snapshotVersion = if (remoteItems.all { it.status != null }) {
                    LIBRARY_SNAPSHOT_VERSION
                } else {
                    current.snapshotVersion
                }
            ),
            preservedLocalItems =
                migrateLegacyLocal ||
                    pendingUpserts.isNotEmpty() ||
                    pendingDeletes.isNotEmpty()
        )
    }

    fun applyDelta(
        state: LibrarySyncState,
        events: kotlin.collections.Collection<LibraryDeltaEvent>
    ): LibraryDeltaApplyResult {
        val current = sanitize(state)
        val items = current.items.toItemMap()
        val pendingUpserts = current.pendingUpsertKeys.toKeyMap()
        val pendingDeletes = current.pendingDeleteKeys.toKeyMap()
        var appliedUpserts = 0
        var appliedDeletes = 0

        events.sortedBy(LibraryDeltaEvent::eventId).forEach { event ->
            val identity = librarySyncIdentity(event.item.id, event.item.type)
            val operation = event.operation.trim().lowercase()
            if (identity in pendingDeletes) return@forEach
            if (identity in pendingUpserts) {
                // The local edit still wins, but a newer status from another device is kept.
                if (operation == "upsert") {
                    items[identity]?.let { local -> items[identity] = local.withNewerStatusFrom(event.item) }
                }
                return@forEach
            }

            when (operation) {
                "upsert" -> {
                    items[identity] = event.item
                        .withPreservedLogo(items[identity])
                        .withPreservedLocalStatus(items[identity])
                    appliedUpserts += 1
                }
                "delete" -> {
                    items.remove(identity)
                    appliedDeletes += 1
                }
            }
        }

        val cursor = maxOf(
            current.deltaCursorEventId,
            events.maxOfOrNull(LibraryDeltaEvent::eventId) ?: current.deltaCursorEventId
        )
        return LibraryDeltaApplyResult(
            state = current.copy(
                items = items.values.toList(),
                deltaCursorEventId = cursor,
                deltaInitialized = true
            ),
            appliedUpserts = appliedUpserts,
            appliedDeletes = appliedDeletes
        )
    }

    fun acknowledgePush(
        state: LibrarySyncState,
        expectedMutationRevision: Long
    ): LibrarySyncState? {
        val current = sanitize(state)
        if (current.mutationRevision != expectedMutationRevision) return null

        return current.copy(
            pendingUpsertKeys = emptyList(),
            pendingDeleteKeys = emptyList(),
            mutationRevision = current.mutationRevision + 1L
        )
    }

    fun pendingUpsertItems(state: LibrarySyncState): List<SavedLibraryItem> {
        val current = sanitize(state)
        val items = current.items.toItemMap()
        return current.pendingUpsertKeys.mapNotNull { key ->
            items[librarySyncIdentity(key.contentId, key.contentType)]
        }
    }
}

private fun kotlin.collections.Collection<SavedLibraryItem>.toItemMap(): LinkedHashMap<String, SavedLibraryItem> {
    val result = linkedMapOf<String, SavedLibraryItem>()
    forEach { item ->
        if (item.id.isNotBlank() && item.type.isNotBlank()) {
            result[librarySyncIdentity(item.id, item.type)] = item
        }
    }
    return result
}

private fun kotlin.collections.Collection<LibrarySyncKey>.toKeyMap(): LinkedHashMap<String, LibrarySyncKey> {
    val result = linkedMapOf<String, LibrarySyncKey>()
    forEach { key ->
        if (key.contentId.isNotBlank() && key.contentType.isNotBlank()) {
            result[librarySyncIdentity(key.contentId, key.contentType)] = key
        }
    }
    return result
}

private fun SavedLibraryItem.withPreservedLogo(localItem: SavedLibraryItem?): SavedLibraryItem {
    return if (logo == null && localItem?.logo != null) {
        copy(logo = localItem.logo)
    } else {
        this
    }
}

/** A title saved with no status keeps the one it had, else starts with its own (to watch by default). */
private fun SavedLibraryItem.withLocalStatus(existing: SavedLibraryItem?): SavedLibraryItem =
    when {
        status == null && existing?.status != null ->
            copy(status = existing.status, statusUpdatedAt = existing.statusUpdatedAt)
        status == null || statusUpdatedAt == 0L ->
            copy(status = effectiveStatus.wireValue, statusUpdatedAt = addedAt)
        else -> this
    }

private fun SavedLibraryItem.withPreservedLocalStatus(localItem: SavedLibraryItem?): SavedLibraryItem =
    if (status == null && localItem?.status != null) {
        copy(status = localItem.status, statusUpdatedAt = localItem.statusUpdatedAt)
    } else {
        this
    }

private fun SavedLibraryItem.withNewerStatusFrom(remoteItem: SavedLibraryItem?): SavedLibraryItem {
    val remoteStatus = remoteItem?.status ?: return this
    return if (remoteItem.statusUpdatedAt > statusUpdatedAt) {
        copy(status = remoteStatus, statusUpdatedAt = remoteItem.statusUpdatedAt)
    } else {
        this
    }
}
