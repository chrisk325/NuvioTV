package com.nuvio.tv.ui.screens.stream

import android.content.Context
import com.nuvio.tv.core.debrid.StreamTextSizeParser
import com.nuvio.tv.core.streams.StreamRankingFacts
import com.nuvio.tv.domain.model.Stream

/** How the stream list is ordered. [ADDON_ORDER] is the list as it always was: grouped by addon. */
enum class StreamSortMode { HIGHEST_QUALITY, SMALLEST_FILE, LARGEST_FILE, ADDON_ORDER }

/**
 * Orders [this] for display. Every sort is stable, so streams that tie keep their addon order,
 * and streams whose size or quality is unknown go after the ones that say.
 */
internal fun List<Stream>.sortedForDisplay(mode: StreamSortMode): List<Stream> {
    if (size < 2) return this
    return when (mode) {
        StreamSortMode.ADDON_ORDER -> this
        StreamSortMode.HIGHEST_QUALITY -> {
            val keys = associateWith(::qualityKey)
            sortedWith(compareByDescending<Stream> { keys.getValue(it).resolution }
                .thenByDescending { keys.getValue(it).hdr }
                .thenByDescending { keys.getValue(it).size ?: -1L })
        }
        StreamSortMode.SMALLEST_FILE -> {
            val sizes = associateWith(StreamTextSizeParser::effectiveSizeBytes)
            sortedWith(compareBy<Stream> { sizes[it] == null }.thenBy { sizes[it] ?: 0L })
        }
        StreamSortMode.LARGEST_FILE -> {
            val sizes = associateWith(StreamTextSizeParser::effectiveSizeBytes)
            sortedWith(compareBy<Stream> { sizes[it] == null }.thenByDescending { sizes[it] ?: 0L })
        }
    }
}

private class QualityKey(val resolution: Int, val hdr: Int, val size: Long?)

/** 4K first, then HDR (Dolby Vision above plain HDR), then 1080p and down; larger files break ties. */
private fun qualityKey(stream: Stream): QualityKey {
    val text = listOfNotNull(stream.name, stream.title, stream.description, stream.behaviorHints?.filename)
        .joinToString(" ")
    val facts = StreamRankingFacts.parse(text).let { stream.remuxDb?.applyTo(it) ?: it }
    val resolution = facts.resolution.takeIf { it > 0 } ?: stream.qualityValue.coerceAtLeast(0)
    val hdr = when {
        "DV" in facts.visual -> 2
        facts.visual.any { it.startsWith("HDR") || it == "HLG" } -> 1
        else -> 0
    }
    return QualityKey(resolution, hdr, StreamTextSizeParser.effectiveSizeBytes(stream))
}

/** The sort, and the addon filter, kept for every title once "Use for every title" is on. */
internal class StreamSortPreferences(context: Context) {
    private val preferences = context.getSharedPreferences("stream_sort", Context.MODE_PRIVATE)

    val rememberForEveryTitle: Boolean get() = preferences.getBoolean(KEY_REMEMBER, false)

    val sortMode: StreamSortMode
        get() = preferences.getString(KEY_MODE, null)
            ?.let { name -> StreamSortMode.entries.firstOrNull { it.name == name } }
            ?: StreamSortMode.ADDON_ORDER

    val addonFilter: String? get() = preferences.getString(KEY_FILTER, null)

    fun save(remember: Boolean, mode: StreamSortMode, addonFilter: String?) {
        preferences.edit().apply {
            putBoolean(KEY_REMEMBER, remember)
            if (remember) {
                putString(KEY_MODE, mode.name)
                if (addonFilter == null) remove(KEY_FILTER) else putString(KEY_FILTER, addonFilter)
            } else {
                remove(KEY_MODE)
                remove(KEY_FILTER)
            }
        }.apply()
    }

    private companion object {
        const val KEY_REMEMBER = "remember_for_every_title"
        const val KEY_MODE = "sort_mode"
        const val KEY_FILTER = "addon_filter"
    }
}
