package com.nuvio.shared.model

import kotlinx.serialization.Serializable

/** Playback position for one video, persisted on device. */
@Serializable
data class WatchProgress(
    val contentId: String,
    val contentType: String,
    val videoId: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val logo: String? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
    val positionMs: Long,
    val durationMs: Long,
    val updatedAtMs: Long,
    /** Up next only: when the episode airs (epoch ms), if the tracker says. */
    val releasedAtMs: Long? = null,
    /** Episode still (series), for Continue Watching cards. */
    val thumbnail: String? = null,
    /**
     * Whether this counted as finished when it was saved, by the user's "Mark as watched at"
     * setting. Null (older entries, other devices): decided by [COMPLETED_THRESHOLD].
     */
    val finished: Boolean? = null
) {
    val fraction: Double
        get() = if (durationMs <= 0) 0.0 else (positionMs.toDouble() / durationMs).coerceIn(0.0, 1.0)

    val isCompleted: Boolean
        get() = durationMs > 0 && (finished ?: (fraction >= COMPLETED_THRESHOLD))

    /** Worth offering "Resume" for: past the opening seconds and not finished. */
    val isResumable: Boolean
        get() = positionMs >= MIN_RESUME_MS && !isCompleted

    companion object {
        /** Finished (watched, no "Resume") unless the user set another point, as on Android: 90 %. */
        const val COMPLETED_THRESHOLD = 0.90
        /**
         * Marked watched (by hand or by a tracker, which may count from 80 %) after at least this
         * much was played here: finished too, so "Resume" isn't offered for it.
         */
        const val WATCHED_FINISHED_FRACTION = 0.80
        const val MIN_RESUME_MS = 30_000L
    }
}

/** A title the user saved to their on-device library. */
@Serializable
data class SavedItem(
    val id: String,
    val type: String,
    val name: String,
    val poster: String? = null,
    val background: String? = null,
    val posterShape: String = "poster",
    val savedAtMs: Long
) {
    fun toPreview(): MetaPreview = MetaPreview(
        id = id,
        type = ContentType.fromString(type),
        rawType = type,
        name = name,
        poster = poster,
        posterShape = PosterShape.fromString(posterShape),
        background = background,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList()
    )
}
