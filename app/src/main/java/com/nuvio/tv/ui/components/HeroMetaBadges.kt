package com.nuvio.tv.ui.components

/**
 * Normalizes a raw age rating (e.g. "PG-13") for display as a hero badge, or null when blank.
 */
internal fun heroAgeRatingBadgeText(ageRating: String?): String? =
    ageRating?.trim()?.takeIf { it.isNotBlank() }
