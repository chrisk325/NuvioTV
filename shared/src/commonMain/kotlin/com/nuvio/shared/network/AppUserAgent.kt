package com.nuvio.shared.network

import com.nuvio.shared.storage.KeyValueStore
import kotlin.concurrent.Volatile

/**
 * Port of the Android app's AppUserAgentRepository: a User-Agent the user chose for the whole app
 * (Settings > About > Network) — add-on catalog, metadata and stream requests, Trakt / Jellyfin /
 * Live TV requests, artwork, add-on subtitles and playback (when a stream names no User-Agent of
 * its own). A User-Agent a request already sets, such as one an add-on supplies for its stream or
 * one a YouTube trailer link needs, is always kept. Device-wide; blank means none was chosen.
 */
object AppUserAgent {
    private const val KEY = "network.customUserAgent"

    @Volatile
    private var value: String = ""
    private var store: KeyValueStore? = null

    /** Loads the saved value; called before anything can make a request. */
    fun initialize(store: KeyValueStore) {
        this.store = store
        value = store.getString(KEY).orEmpty().trim().takeIf(::isValidAppUserAgent).orEmpty()
    }

    /** The chosen User-Agent, or "" when each part of the app sends its own default. */
    val userAgent: String get() = value

    /** The chosen User-Agent, or null to keep each request's built-in default. */
    val custom: String? get() = value.takeIf { it.isNotEmpty() }

    /** [custom] when one is chosen, else [fallback]. */
    fun orDefault(fallback: String): String = custom ?: fallback

    /** Saves [newValue]; blank restores the defaults. False, saving nothing, when it isn't a valid header value. */
    fun setUserAgent(newValue: String): Boolean {
        val trimmed = newValue.trim()
        if (!isValidAppUserAgent(trimmed)) return false
        if (value == trimmed) return true
        value = trimmed
        store?.putString(KEY, trimmed.ifEmpty { null })
        return true
    }
}

/** An HTTP header value: printable ASCII on one line, at most 256 characters. */
fun isValidAppUserAgent(value: String): Boolean = value.length <= 256 && value.all { it in ' '..'~' }
