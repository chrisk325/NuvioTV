package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.nuvio.tv.R
import com.nuvio.tv.ui.screens.stream.CinemaSourceSort
import com.nuvio.tv.ui.screens.stream.SmartAudio
import com.nuvio.tv.ui.screens.stream.SmartCodec
import com.nuvio.tv.ui.screens.stream.SmartHdrFilter
import com.nuvio.tv.ui.screens.stream.SmartResolution
import com.nuvio.tv.ui.screens.stream.SmartResolutionLimit
import com.nuvio.tv.ui.screens.stream.SmartSource
import com.nuvio.tv.ui.screens.stream.SmartStreamFilters
import com.nuvio.tv.ui.screens.stream.SmartStreamSettingsStore
import com.nuvio.tv.ui.screens.stream.sortName

private enum class SmartStreamDialog { SORT, LIMIT, RESOLUTION, HDR, VIDEO, AUDIO, SOURCE, SIZE }

/** The Smart Streams rows under Stream Selection: the default sort, the picture limit and the filters. */
@Composable
internal fun SmartStreamPreferences() {
    val store = SmartStreamSettingsStore.get(LocalContext.current)
    val settings by store.state.collectAsStateWithLifecycle()
    var dialog by rememberSaveable { mutableStateOf<SmartStreamDialog?>(null) }
    val filters = settings.filters
    val any = stringResource(R.string.cinema_filter_any)
    val setFilters: ((SmartStreamFilters) -> SmartStreamFilters) -> Unit = { change ->
        store.update { it.copy(filters = change(it.filters)) }
    }

    SettingsSectionLabel(
        text = stringResource(R.string.smart_streams_preferences_title),
        description = stringResource(R.string.smart_streams_preferences_description)
    )
    SettingsActionRow(
        title = stringResource(R.string.smart_streams_default_sort),
        subtitle = stringResource(R.string.smart_streams_default_sort_description),
        value = sortName(settings.sort),
        enabled = settings.smartSorting,
        onClick = { dialog = SmartStreamDialog.SORT }
    )
    SettingsActionRow(
        title = stringResource(R.string.smart_streams_highest_resolution),
        subtitle = stringResource(R.string.smart_streams_highest_resolution_description),
        value = limitName(settings.resolutionLimit),
        onClick = { dialog = SmartStreamDialog.LIMIT }
    )
    SettingsToggleRow(
        title = stringResource(R.string.smart_streams_remember),
        subtitle = stringResource(R.string.smart_streams_remember_description),
        checked = settings.rememberChoices,
        onToggle = { store.update { it.copy(rememberChoices = !it.rememberChoices) } }
    )

    FilterRow(R.string.cinema_filter_resolution, filters.resolutions.sortedByDescending { it.lines }.map { it.label }, any) {
        dialog = SmartStreamDialog.RESOLUTION
    }
    FilterRow(R.string.cinema_filter_hdr, filters.hdr.map { it.label }, any) { dialog = SmartStreamDialog.HDR }
    FilterRow(R.string.cinema_filter_video, filters.codecs.map { it.label }, any) { dialog = SmartStreamDialog.VIDEO }
    FilterRow(R.string.cinema_filter_audio, filters.audio.map { it.label }, any) { dialog = SmartStreamDialog.AUDIO }
    FilterRow(R.string.cinema_filter_source, filters.sources.sortedByDescending { it.rank }.map { it.label }, any) {
        dialog = SmartStreamDialog.SOURCE
    }
    FilterRow(R.string.cinema_filter_file_size, listOfNotNull(filters.maxSizeGb?.let { sizeName(it) }), any) {
        dialog = SmartStreamDialog.SIZE
    }
    SettingsToggleRow(
        title = stringResource(R.string.cinema_filter_instant_only),
        subtitle = stringResource(R.string.smart_streams_instant_only_description),
        checked = filters.instantOnly,
        onToggle = { setFilters { it.copy(instantOnly = !it.instantOnly) } }
    )
    SettingsToggleRow(
        title = stringResource(R.string.cinema_filter_hide_low_quality),
        subtitle = stringResource(R.string.smart_streams_hide_low_quality_description),
        checked = filters.hideLowQuality,
        onToggle = { setFilters { it.copy(hideLowQuality = !it.hideLowQuality) } }
    )
    // Always there, so it does not take the focus with it when it is pressed.
    SettingsActionRow(
        title = stringResource(R.string.smart_streams_reset_filters),
        subtitle = null,
        enabled = filters.activeCount > 0,
        onClick = { setFilters { SmartStreamFilters() } }
    )

    val close = { dialog = null }
    when (dialog) {
        null -> Unit
        SmartStreamDialog.SORT -> SettingsSingleChoiceDialog(
            title = stringResource(R.string.smart_streams_default_sort),
            options = CinemaSourceSort.entries.map { SettingsPickerOption(it, sortName(it)) },
            selectedValue = settings.sort,
            onOptionSelected = { sort ->
                store.update { it.copy(sort = sort) }
                close()
            },
            onDismiss = close
        )
        SmartStreamDialog.LIMIT -> SettingsSingleChoiceDialog(
            title = stringResource(R.string.smart_streams_highest_resolution),
            options = SmartResolutionLimit.entries.map { SettingsPickerOption(it, limitName(it)) },
            selectedValue = settings.resolutionLimit,
            onOptionSelected = { limit ->
                store.update { it.copy(resolutionLimit = limit) }
                close()
            },
            onDismiss = close
        )
        SmartStreamDialog.RESOLUTION -> FilterDialog(
            R.string.cinema_filter_resolution, any, SmartResolution.entries.reversed(), filters.resolutions, { it.label },
            onSaved = { chosen -> setFilters { it.copy(resolutions = chosen) } }, onDismiss = close
        )
        SmartStreamDialog.HDR -> FilterDialog(
            R.string.cinema_filter_hdr, any, SmartHdrFilter.entries, filters.hdr, { it.label },
            onSaved = { chosen -> setFilters { it.copy(hdr = chosen) } }, onDismiss = close
        )
        SmartStreamDialog.VIDEO -> FilterDialog(
            R.string.cinema_filter_video, any, listOf(SmartCodec.HEVC, SmartCodec.H264, SmartCodec.AV1), filters.codecs, { it.label },
            onSaved = { chosen -> setFilters { it.copy(codecs = chosen) } }, onDismiss = close
        )
        SmartStreamDialog.AUDIO -> FilterDialog(
            R.string.cinema_filter_audio, any, SmartAudio.entries, filters.audio, { it.label },
            onSaved = { chosen -> setFilters { it.copy(audio = chosen) } }, onDismiss = close
        )
        SmartStreamDialog.SOURCE -> FilterDialog(
            R.string.cinema_filter_source, any,
            listOf(SmartSource.REMUX, SmartSource.BLURAY, SmartSource.WEBDL, SmartSource.WEBRIP), filters.sources, { it.label },
            onSaved = { chosen -> setFilters { it.copy(sources = chosen) } }, onDismiss = close
        )
        SmartStreamDialog.SIZE -> SettingsSingleChoiceDialog(
            title = stringResource(R.string.cinema_filter_file_size),
            options = listOf(SettingsPickerOption<Int?>(null, any)) +
                SmartStreamFilters.SizeChoicesGb.map { SettingsPickerOption<Int?>(it, sizeName(it)) },
            selectedValue = filters.maxSizeGb,
            onOptionSelected = { gb ->
                setFilters { it.copy(maxSizeGb = gb) }
                close()
            },
            onDismiss = close
        )
    }
}

@Composable
private fun FilterRow(title: Int, chosen: List<String>, any: String, onClick: () -> Unit) {
    SettingsActionRow(
        title = stringResource(title),
        subtitle = null,
        value = if (chosen.isEmpty()) any else chosen.joinToString(", "),
        onClick = onClick
    )
}

@Composable
private fun <T> FilterDialog(
    title: Int,
    any: String,
    options: List<T>,
    selected: Set<T>,
    label: (T) -> String,
    onSaved: (Set<T>) -> Unit,
    onDismiss: () -> Unit
) {
    StreamAutoPlayProviderSelectionDialog(
        title = stringResource(title),
        allLabel = any,
        items = options.map(label),
        selectedItems = selected.mapTo(mutableSetOf(), label),
        onSelectionSaved = { names -> onSaved(options.filterTo(mutableSetOf()) { label(it) in names }) },
        onDismiss = onDismiss
    )
}

@Composable
private fun sizeName(gb: Int): String = stringResource(R.string.cinema_filter_under_gb, gb)

@Composable
private fun limitName(limit: SmartResolutionLimit): String = when (limit) {
    SmartResolutionLimit.AUTO -> stringResource(R.string.smart_streams_limit_auto)
    SmartResolutionLimit.P1080 -> SmartResolution.FHD1080.label
    SmartResolutionLimit.P4K -> SmartResolution.UHD4K.label
}
