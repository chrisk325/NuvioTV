package com.nuvio.tv.core.streams

data class StreamBadgeSettings(
    val rules: StreamBadgeRules = StreamBadgeRules(),
    val showFileSizeBadges: Boolean = true,
    val showAddonLogo: Boolean = true,
    val badgePlacement: StreamBadgePlacement = StreamBadgePlacement.BOTTOM,
    val showInPlayer: Boolean = false,
    val playerBadgeSource: String = "",
    val showStreamSearch: Boolean = true,
    val showBestMatchCard: Boolean = true,
    val showQualityEdge: Boolean = true,
    val cardTextScalePercent: Int = DEFAULT_CARD_TEXT_SCALE_PERCENT
) {
    companion object {
        const val MIN_CARD_TEXT_SCALE_PERCENT = 70
        const val MAX_CARD_TEXT_SCALE_PERCENT = 160
        const val CARD_TEXT_SCALE_STEP_PERCENT = 5
        const val DEFAULT_CARD_TEXT_SCALE_PERCENT = 100
    }
}

enum class StreamBadgePlacement {
    TOP,
    BOTTOM
}
