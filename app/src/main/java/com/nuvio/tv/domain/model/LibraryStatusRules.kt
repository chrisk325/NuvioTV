package com.nuvio.tv.domain.model

import com.nuvio.tv.core.tracking.LibrarySeriesTypes
import com.nuvio.tv.core.tracking.TrackingListStatus

/**
 * Moves Nuvio library titles between statuses as they are watched: a film watched to the end is
 * Completed, a show with any episode started or watched is Watching, and a show watched in full is
 * Completed. A status the user picked by hand after the last time the title was watched is kept.
 */
object LibraryStatusRules {
    fun changes(
        items: List<SavedLibraryItem>,
        progress: List<WatchProgress>,
        watched: List<WatchedItem>,
        fullyWatchedSeriesIds: Set<String>
    ): List<LibraryStatusChange> {
        if (items.isEmpty()) return emptyList()
        val progressById = progress.groupBy(WatchProgress::contentId)
        val watchedById = watched.groupBy(WatchedItem::contentId)
        return items.mapNotNull { item ->
            change(
                item = item,
                progress = progressById[item.id].orEmpty(),
                watched = watchedById[item.id].orEmpty(),
                isSeriesFullyWatched = item.id in fullyWatchedSeriesIds
            )
        }
    }

    /** The status a title gets when it is saved, from what has already been watched of it. */
    fun initialStatus(
        item: SavedLibraryItem,
        progress: List<WatchProgress>,
        watched: List<WatchedItem>,
        fullyWatchedSeriesIds: Set<String>
    ): TrackingListStatus =
        changes(
            items = listOf(item.copy(status = null, statusUpdatedAt = 0L)),
            progress = progress,
            watched = watched,
            fullyWatchedSeriesIds = fullyWatchedSeriesIds
        ).firstOrNull()?.status ?: TrackingListStatus.PLAN_TO_WATCH

    private fun change(
        item: SavedLibraryItem,
        progress: List<WatchProgress>,
        watched: List<WatchedItem>,
        isSeriesFullyWatched: Boolean
    ): LibraryStatusChange? {
        val isMovie = item.type.equals("movie", ignoreCase = true)
        if (!isMovie && item.type.trim().lowercase() !in LibrarySeriesTypes) return null

        val lastCompletedAt = maxOf(
            watched.maxOfOrNull(WatchedItem::watchedAt) ?: 0L,
            progress.filter { entry -> entry.isCompleted() }
                .maxOfOrNull(WatchProgress::lastWatched) ?: 0L
        )
        val lastPlayedAt = progress.filter { entry -> entry.isInProgress() }
            .maxOfOrNull(WatchProgress::lastWatched) ?: 0L
        val lastActivityAt = maxOf(lastCompletedAt, lastPlayedAt)
        if (lastActivityAt <= 0L) return null

        val target = when {
            isMovie -> TrackingListStatus.COMPLETED.takeIf { lastCompletedAt >= lastPlayedAt }
            isSeriesFullyWatched -> TrackingListStatus.COMPLETED
            else -> TrackingListStatus.WATCHING
        } ?: return null
        if (target == item.effectiveStatus) return null

        val statusUpdatedAt = when {
            lastActivityAt > item.statusUpdatedAt -> lastActivityAt
            lastActivityAt == item.statusUpdatedAt &&
                item.effectiveStatus == TrackingListStatus.WATCHING &&
                target == TrackingListStatus.COMPLETED -> lastActivityAt + 1L
            else -> return null
        }
        return LibraryStatusChange(item.id, item.type, target, statusUpdatedAt)
    }
}
