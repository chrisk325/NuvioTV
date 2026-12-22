package com.nuvio.tv.core.player

import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode

object StreamAutoPlayPolicy {
    fun isEffectivelyEnabled(playerSettings: PlayerSettings): Boolean {
        if (playerSettings.streamReuseLastLinkEnabled) return true

        return when (playerSettings.streamAutoPlayMode) {
            StreamAutoPlayMode.MANUAL -> false
            StreamAutoPlayMode.FIRST_STREAM,
            StreamAutoPlayMode.SMART -> true
            StreamAutoPlayMode.REGEX_MATCH -> isRegexSelectionConfigured(playerSettings.streamAutoPlayRegex)
        }
    }

    /**
     * Whether a title opened again may start on the release group it last played from. Only while
     * auto-play picks streams: with it off, play, resume and episodes open the stream list.
     */
    fun reusesBingeGroup(playerSettings: PlayerSettings): Boolean =
        playerSettings.streamAutoPlayMode != StreamAutoPlayMode.MANUAL &&
            playerSettings.streamAutoPlayPreferBingeGroupForNextEpisode &&
            playerSettings.streamAutoPlayReuseBingeGroup

    fun isRegexSelectionConfigured(regexPattern: String): Boolean {
        val pattern = regexPattern.trim()
        if (pattern.isEmpty() || !pattern.any { it.isLetterOrDigit() }) return false
        return runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.isSuccess
    }
}
