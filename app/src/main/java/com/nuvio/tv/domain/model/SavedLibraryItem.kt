package com.nuvio.tv.domain.model

import com.nuvio.tv.core.tracking.TrackingListStatus

data class SavedLibraryItem(
    val id: String,
    val type: String,
    val name: String,
    val poster: String?,
    val posterShape: PosterShape,
    val background: String?,
    val description: String?,
    val releaseInfo: String?,
    val imdbRating: Float?,
    val genres: List<String>,
    val addonBaseUrl: String?,
    val logo: String? = null,
    val addedAt: Long = 0L,
    /** The title's status in the Nuvio library, as its wire value (see [TrackingListStatus]); null when never set. */
    val status: String? = null,
    /** When [status] last changed, so the newer of two devices' statuses wins on sync. */
    val statusUpdatedAt: Long = 0L
) {
    val libraryStatus: TrackingListStatus?
        get() = TrackingListStatus.fromWireValue(status)

    /** A title saved before statuses existed counts as one to watch. */
    val effectiveStatus: TrackingListStatus
        get() = libraryStatus ?: TrackingListStatus.PLAN_TO_WATCH

    fun toMetaPreview(): MetaPreview {
        return MetaPreview(
            id = id,
            type = ContentType.fromString(type),
            rawType = type,
            name = name,
            poster = poster,
            posterShape = posterShape,
            background = background,
            logo = logo,
            description = description,
            releaseInfo = releaseInfo,
            imdbRating = imdbRating,
            genres = genres
        )
    }
}
