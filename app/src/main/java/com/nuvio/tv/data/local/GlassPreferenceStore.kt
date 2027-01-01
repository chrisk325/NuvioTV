package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.handlers.ReplaceFileCorruptionHandler
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.nuvio.tv.ui.glass.GlassQuality
import com.nuvio.tv.ui.glass.GlassTuning
import java.io.IOException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

// What a device can draw is a matter of that device: kept out of profile sync, as the look of V2 is.
private val Context.glassDataStore by preferencesDataStore(
    name = "glass_tuning",
    corruptionHandler = ReplaceFileCorruptionHandler { emptyPreferences() }
)

object GlassPreferenceStore {
    private val enabled = booleanPreferencesKey("enabled")
    private val quality = stringPreferencesKey("quality")
    private val blur = floatPreferencesKey("blur")
    private val bend = floatPreferencesKey("bend")
    private val edge = floatPreferencesKey("edge")
    private val rainbow = floatPreferencesKey("rainbow")
    private val colour = floatPreferencesKey("colour")
    private val tint = floatPreferencesKey("tint")
    private val light = floatPreferencesKey("light")
    private val grain = floatPreferencesKey("grain")

    internal fun decode(p: Preferences): GlassTuning {
        val usual = GlassTuning.Default
        return GlassTuning(
            enabled = p[enabled] ?: usual.enabled,
            quality = GlassQuality.entries.firstOrNull { it.name == p[quality] } ?: usual.quality,
            blur = p[blur] ?: usual.blur,
            bend = p[bend] ?: usual.bend,
            edge = p[edge] ?: usual.edge,
            rainbow = p[rainbow] ?: usual.rainbow,
            colour = p[colour] ?: usual.colour,
            tint = p[tint] ?: usual.tint,
            light = p[light] ?: usual.light,
            grain = p[grain] ?: usual.grain
        ).sanitized()
    }

    internal fun encode(p: MutablePreferences, next: GlassTuning) {
        p[enabled] = next.enabled
        p[quality] = next.quality.name
        p[blur] = next.blur
        p[bend] = next.bend
        p[edge] = next.edge
        p[rainbow] = next.rainbow
        p[colour] = next.colour
        p[tint] = next.tint
        p[light] = next.light
        p[grain] = next.grain
    }

    private val writing = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val restoring = Mutex()
    private var restored = false

    /** Brings back what was set the last time. Only once: from then on [GlassTuning.current] is what counts. */
    suspend fun restore(context: Context) = restoring.withLock {
        if (restored) return@withLock
        val stored = context.applicationContext.glassDataStore.data
            .catch { if (it is IOException) emit(emptyPreferences()) else throw it }
            .first()
        GlassTuning.current = decode(stored)
        restored = true
    }

    /** All glass follows at once. Written down is whatever is set by then, so the last change always is. */
    fun set(context: Context, next: GlassTuning) {
        GlassTuning.current = next.sanitized()
        val store = context.applicationContext.glassDataStore
        writing.launch {
            runCatching { store.edit { p -> encode(p, GlassTuning.current) } }
        }
    }
}
