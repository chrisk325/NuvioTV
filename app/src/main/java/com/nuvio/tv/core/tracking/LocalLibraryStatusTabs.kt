package com.nuvio.tv.core.tracking

import com.nuvio.tv.domain.model.LibraryListTab

/**
 * The Nuvio library sorts each saved title into one status: Watching, Plan to Watch, On Hold,
 * Completed or Dropped. Each status is a list in the list picker, and exactly one of them can be
 * picked at a time; picking none takes the title out of the library.
 */
const val LOCAL_LIBRARY_STATUS_GROUP = "local:status"

/** The "All" section of the Nuvio library screen, ahead of the status sections. */
const val LOCAL_LIBRARY_ALL_KEY = "local:all"

val LibrarySeriesTypes: Set<String> = setOf("series", "tv", "show", "tvshow", "anime")

/** Watching and On Hold only make sense for something with episodes. */
private val SeriesOnlyStatuses = setOf(TrackingListStatus.WATCHING, TrackingListStatus.ON_HOLD)

fun localLibraryStatusKey(status: TrackingListStatus): String =
    "$LOCAL_LIBRARY_STATUS_GROUP:${status.wireValue}"

fun isLocalLibraryStatusKey(key: String): Boolean =
    TrackingListStatus.entries.any { status -> localLibraryStatusKey(status) == key }

fun localLibraryStatusForKey(key: String): TrackingListStatus? =
    TrackingListStatus.entries.firstOrNull { status -> localLibraryStatusKey(status) == key }

/** English fallback titles; screens show the localized ones (see LibraryListTab.localizedTitle). */
val TrackingListStatus.defaultTitle: String
    get() = when (this) {
        TrackingListStatus.WATCHING -> "Watching"
        TrackingListStatus.PLAN_TO_WATCH -> "Plan to Watch"
        TrackingListStatus.ON_HOLD -> "On Hold"
        TrackingListStatus.COMPLETED -> "Completed"
        TrackingListStatus.DROPPED -> "Dropped"
    }

fun localLibraryStatusTabs(): List<LibraryListTab> =
    TrackingListStatus.entries.map { status ->
        LibraryListTab(
            key = localLibraryStatusKey(status),
            title = status.defaultTitle,
            type = if (status == TrackingListStatus.PLAN_TO_WATCH) {
                LibraryListTab.Type.WATCHLIST
            } else {
                LibraryListTab.Type.STATUS
            },
            trackingProviderId = null,
            selectionGroup = LOCAL_LIBRARY_STATUS_GROUP,
            supportedContentTypes = LibrarySeriesTypes.takeIf { status in SeriesOnlyStatuses }
        )
    }

/** The local status lists a title of [contentType] can be put in. */
fun localLibraryStatusTabs(contentType: String?): List<LibraryListTab> =
    localLibraryStatusTabs().filter { tab ->
        contentType.isNullOrBlank() || tab.supportsMembershipFor(contentType)
    }

fun localLibraryMembership(status: TrackingListStatus?): Map<String, Boolean> =
    TrackingListStatus.entries.associateTo(linkedMapOf()) { entry ->
        localLibraryStatusKey(entry) to (entry == status)
    }

fun selectedLocalLibraryStatus(membership: Map<String, Boolean>): TrackingListStatus? =
    TrackingListStatus.entries.firstOrNull { status -> membership[localLibraryStatusKey(status)] == true }
