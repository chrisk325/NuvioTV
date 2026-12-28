package com.nuvio.tv.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStoreFile
import com.nuvio.tv.ui.screens.player.AspectMode
import com.nuvio.tv.ui.screens.player.PICTURE_BOOST_LEVELS
import com.nuvio.tv.ui.screens.player.PlayerZoomMode
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Device-local player preferences that are NOT tied to any profile.
 * These values stay on the device and are never synced across devices or profiles.
 *
 * Currently stores:
 *  - aspectMode  (player aspect ratio mode)
 *  - zoomMode  (the player's zoom switcher: remove black bars, stretch, fill, zoom)
 *  - pictureBoostLevel  (the player's picture boost switcher: 0 to 20 in steps of 5)
 *  - transparentLetterbox  (true-black bars; device compositor behavior)
 *  - tunneledSurfaceFill  (ExoPlayer surface fill while tunneling; does not affect aspectMode)
 *  - playerStatsHudButtonEnabled  (whether stats overlay button is available in stream info)
 *  - playerStatsHudActive  (whether playback stats HUD is turned on by the user)
 *  - releaseDecoderOnBackground  (free the hardware decoder when the app leaves the foreground)
 *  - keepZoomInsideScreen  (zoom ExoPlayer video on the GPU so it stays inside the screen)
 *  - layerCropZoom  (zoom ExoPlayer video by cropping its compositor layer, keeping HDR)
 */
@Singleton
class DeviceLocalPlayerPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val store: DataStore<Preferences> = PreferenceDataStoreFactory.create(
        corruptionHandler = androidx.datastore.core.handlers.ReplaceFileCorruptionHandler {
            androidx.datastore.preferences.core.emptyPreferences()
        }
    ) {
        context.preferencesDataStoreFile("device_local_player_prefs")
    }

    private val aspectModeKey = stringPreferencesKey("aspect_mode")
    private val zoomModeKey = stringPreferencesKey("player_zoom_mode")
    /** From when removing black bars was a button of its own; read until a mode is picked. */
    private val blackBarZoomKey = booleanPreferencesKey("black_bar_zoom")
    private val pictureBoostLevelKey = intPreferencesKey("player_picture_boost_level")
    private val transparentLetterboxKey = booleanPreferencesKey("transparent_letterbox")
    private val tunneledSurfaceFillKey = booleanPreferencesKey("tunneled_surface_fill")
    private val playerStatsHudButtonEnabledKey = booleanPreferencesKey("player_stats_hud_enabled")
    private val playerStatsHudActiveKey = booleanPreferencesKey("player_stats_hud_active")
    private val releaseDecoderOnBackgroundKey = booleanPreferencesKey("release_decoder_on_background")
    private val keepZoomInsideScreenKey = booleanPreferencesKey("keep_zoom_inside_screen")
    private val layerCropZoomKey = booleanPreferencesKey("layer_crop_zoom")

    val aspectMode: Flow<AspectMode> = store.data.map { prefs ->
        prefs[aspectModeKey]?.let {
            runCatching { AspectMode.valueOf(it) }.getOrDefault(AspectMode.ORIGINAL)
        } ?: AspectMode.ORIGINAL
    }

    suspend fun setAspectMode(mode: AspectMode) {
        store.edit { prefs ->
            prefs[aspectModeKey] = mode.name
        }
    }

    val pictureBoostLevel: Flow<Int> = store.data.map { prefs ->
        prefs[pictureBoostLevelKey]?.takeIf { it in PICTURE_BOOST_LEVELS } ?: 0
    }

    suspend fun setPictureBoostLevel(level: Int) {
        store.edit { prefs ->
            prefs[pictureBoostLevelKey] = level
        }
    }

    val zoomMode: Flow<PlayerZoomMode> = store.data.map { prefs ->
        val saved = prefs[zoomModeKey]
        when {
            saved != null -> runCatching { PlayerZoomMode.valueOf(saved) }.getOrDefault(PlayerZoomMode.OFF)
            prefs[blackBarZoomKey] == true -> PlayerZoomMode.REMOVE_BLACK_BARS
            else -> PlayerZoomMode.OFF
        }
    }

    suspend fun setZoomMode(mode: PlayerZoomMode) {
        store.edit { prefs ->
            prefs[zoomModeKey] = mode.name
        }
    }

    val transparentLetterbox: Flow<Boolean> = store.data.map { prefs ->
        prefs[transparentLetterboxKey] ?: false
    }

    suspend fun setTransparentLetterbox(enabled: Boolean) {
        store.edit { prefs ->
            prefs[transparentLetterboxKey] = enabled
        }
    }

    val tunneledSurfaceFill: Flow<Boolean> = store.data.map { prefs ->
        prefs[tunneledSurfaceFillKey] ?: false
    }

    suspend fun setTunneledSurfaceFill(fill: Boolean) {
        store.edit { prefs ->
            prefs[tunneledSurfaceFillKey] = fill
        }
    }

    val playerStatsHudButtonEnabled: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudButtonEnabledKey] ?: false
    }

    /**
     * Alias for [playerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    val playerStatsHudEnabled: Flow<Boolean> = playerStatsHudButtonEnabled

    val playerStatsHudActive: Flow<Boolean> = store.data.map { prefs ->
        prefs[playerStatsHudActiveKey] ?: false
    }

    suspend fun setPlayerStatsHudButtonEnabled(enabled: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudButtonEnabledKey] = enabled
            if (!enabled) {
                // Disabling advanced setting option will disable HUD regardless of previous state
                prefs[playerStatsHudActiveKey] = false
            }
        }
    }

    /**
     * Alias for [setPlayerStatsHudButtonEnabled] for backward compatibility with settings UI.
     */
    suspend fun setPlayerStatsHudEnabled(enabled: Boolean) {
        setPlayerStatsHudButtonEnabled(enabled)
    }

    suspend fun setPlayerStatsHudActive(active: Boolean) {
        store.edit { prefs ->
            prefs[playerStatsHudActiveKey] = active
        }
    }

    val releaseDecoderOnBackground: Flow<Boolean> = store.data.map { prefs ->
        prefs[releaseDecoderOnBackgroundKey] ?: false
    }

    suspend fun setReleaseDecoderOnBackground(enabled: Boolean) {
        store.edit { prefs ->
            prefs[releaseDecoderOnBackgroundKey] = enabled
        }
    }

    val keepZoomInsideScreen: Flow<Boolean> = store.data.map { prefs ->
        prefs[keepZoomInsideScreenKey] ?: false
    }

    suspend fun setKeepZoomInsideScreen(enabled: Boolean) {
        store.edit { prefs ->
            prefs[keepZoomInsideScreenKey] = enabled
        }
    }

    val layerCropZoom: Flow<Boolean> = store.data.map { prefs ->
        prefs[layerCropZoomKey] ?: false
    }

    suspend fun setLayerCropZoom(enabled: Boolean) {
        store.edit { prefs ->
            prefs[layerCropZoomKey] = enabled
        }
    }
}
