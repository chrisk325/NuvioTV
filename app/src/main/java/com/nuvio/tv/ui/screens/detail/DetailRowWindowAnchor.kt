package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot

internal fun previewRowLazyKey(index: Int, id: String, name: String): String =
    "$id|$name|$index"

@Composable
fun LazyListState.keepDetailRowWindow(
    itemIds: List<String>,
    lazyKeyAt: (Int) -> Any?,
    resetKey: String? = null,
    /** Whether the caller is composed again with each item that the row comes to start with, for what this returns. */
    follow: Boolean = false,
): String? {
    var anchorId by rememberSaveable(resetKey) { mutableStateOf<String?>(null) }
    var appliedReset by rememberSaveable { mutableStateOf(resetKey) }
    var seenIds by remember { mutableStateOf<List<String>?>(null) }
    var handledInitial by remember { mutableStateOf(false) }
    if (appliedReset != resetKey) {
        appliedReset = resetKey
        anchorId = null
        seenIds = null
        handledInitial = false
    }

    val idsState = rememberUpdatedState(itemIds)
    val lazyKeyAtState = rememberUpdatedState(lazyKeyAt)
    LaunchedEffect(this) {
        snapshotFlow {
            val ids = idsState.value
            val index = firstVisibleItemIndex
            val measured = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index }?.key
            val matches = index in ids.indices &&
                measured != null &&
                measured == lazyKeyAtState.value(index)
            if (matches) ids[index] else null
        }.collect { id ->
            if (id != null && anchorId != id) anchorId = id
        }
    }

    if (itemIds.isNotEmpty()) {
        // Neither is observed, or the whole row would be composed again for every card it scrolls by.
        val index = Snapshot.withoutReadObservation { firstVisibleItemIndex }
        val anchor = Snapshot.withoutReadObservation { anchorId }
        val idsChanged = handledInitial && seenIds != itemIds
        if (!handledInitial || idsChanged) {
            if (handledInitial || anchor != null) {
                val target = anchor?.let { id -> itemIds.indexOf(id).takeIf { it >= 0 } }
                if (target != null && target != index) {
                    requestScrollToItem(target)
                } else if (target == null) {
                    anchorId = null
                }
            }
            handledInitial = true
            seenIds = itemIds
        }
    }

    if (!follow) return null
    return anchorId?.takeIf { id -> itemIds.contains(id) }
}
