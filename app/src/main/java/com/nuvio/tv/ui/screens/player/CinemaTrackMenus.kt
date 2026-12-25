package com.nuvio.tv.ui.screens.player

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.R
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.data.local.NightMode
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncPreferences
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncStatusIndicator
import com.nuvio.tv.ui.theme.CinemaTokens
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.util.languageCodeToName
import kotlin.math.roundToInt

private fun BoxScope.menuPlace(fromEnd: Int) = Modifier
    .align(Alignment.BottomEnd)
    .padding(end = cinemaMenuInset(fromEnd), bottom = CinemaMenuLift)

private fun onOff(on: Boolean) = if (on) R.string.subtitle_style_on else R.string.subtitle_style_off

/** Holding the key covers long distances. */
private fun heldSteps(repeat: Int) = when {
    repeat > 40 -> 10
    repeat > 12 -> 4
    else -> 1
}

/** Audio tracks, with delay, boost, centre level and night mode below them. */
@Composable
internal fun CinemaAudioMenu(uiState: PlayerUiState, onEvent: (PlayerEvent) -> Unit, modifier: Modifier) {
    val visible = uiState.showAudioOverlay
    PlayerOverlayScaffold(
        asPanel = true,
        visible = visible,
        onDismiss = { onEvent(PlayerEvent.OnDismissTransientOverlay) },
        modifier = modifier,
        captureKeys = false,
        dismissOnBackgroundClick = true
    ) {
        var nightPage by remember { mutableStateOf(false) }
        BackHandler(enabled = visible && nightPage) { nightPage = false }
        val tracks = uiState.serverAudioTracks.ifEmpty { uiState.audioTracks }
        val selected = uiState.serverAudioTracks.firstOrNull { it.isSelected }?.index ?: uiState.selectedAudioTrackIndex
        val rows = mutableListOf<CinemaMenuRow>()
        if (nightPage) {
            NightMode.entries.forEach { mode ->
                rows += CinemaMenuRow.Choice("night:$mode", nightModeLevelLabel(mode), uiState.nightMode == mode) {
                    onEvent(PlayerEvent.OnSetNightMode(mode))
                    nightPage = false
                }
            }
        } else {
            tracks.forEach { track ->
                val language = track.language?.takeIf { it.isNotBlank() && it != "und" }?.let { languageCodeToName(it) }
                rows += CinemaMenuRow.Choice(
                    key = "track:${track.index}",
                    label = track.name,
                    checked = track.index == selected,
                    detail = listOfNotNull(
                        language?.takeUnless { track.name.contains(it, ignoreCase = true) },
                        track.codec,
                        track.channelCount?.let { "$it ch" }
                    ).joinToString(" · "),
                    onClick = { onEvent(PlayerEvent.OnSelectAudioTrack(track.index)) }
                )
            }
            if (tracks.isEmpty()) rows += CinemaMenuRow.Note("none", stringResource(R.string.audio_lang_default))
            rows += CinemaMenuRow.Divider("line")
            rows += CinemaMenuRow.Stepper(
                "delay",
                stringResource(R.string.audio_delay_label),
                formatAudioDelay(uiState.audioDelayMs)
            ) { side, repeat ->
                val next = uiState.audioDelayMs + side * heldSteps(repeat) * AUDIO_DELAY_STEP_MS
                onEvent(PlayerEvent.OnSetAudioDelayMs(next.coerceIn(AUDIO_DELAY_MIN_MS, AUDIO_DELAY_MAX_MS)))
            }
            if (uiState.isAudioAmplificationAvailable) {
                rows += CinemaMenuRow.Stepper(
                    "boost",
                    stringResource(R.string.audio_mix_label),
                    stringResource(R.string.audio_mix_value_db, uiState.audioAmplificationDb)
                ) { side, _ ->
                    val next = (uiState.audioAmplificationDb + side)
                        .coerceIn(AUDIO_AMPLIFICATION_MIN_DB, AUDIO_AMPLIFICATION_MAX_DB)
                    onEvent(PlayerEvent.OnSetAudioAmplificationDb(next))
                }
            }
            if (uiState.isCenterMixAvailable) {
                rows += CinemaMenuRow.Stepper(
                    "center",
                    stringResource(R.string.audio_center_mix_label),
                    stringResource(R.string.audio_center_mix_value_db, uiState.centerMixLevelDb)
                ) { side, _ ->
                    val next = (uiState.centerMixLevelDb + side).coerceIn(CENTER_MIX_LEVEL_MIN_DB, CENTER_MIX_LEVEL_MAX_DB)
                    onEvent(PlayerEvent.OnSetCenterMixLevelDb(next))
                }
            }
            if (uiState.isNightModeAvailable) {
                rows += CinemaMenuRow.Open(
                    "night",
                    stringResource(R.string.audio_night_mode),
                    nightModeLevelLabel(uiState.nightMode)
                ) { nightPage = true }
            }
            rows += CinemaMenuRow.Choice(
                key = "persist",
                label = stringResource(R.string.cinema_player_keep_audio),
                detail = stringResource(onOff(uiState.persistAudioAmplification)),
                onClick = { onEvent(PlayerEvent.OnSetPersistAudioAmplification(!uiState.persistAudioAmplification)) }
            )
        }
        CinemaPlayerMenu(
            title = stringResource(if (nightPage) R.string.audio_night_mode else R.string.audio_dialog_title),
            page = nightPage,
            rows = rows,
            open = visible,
            startKey = "track:$selected",
            modifier = menuPlace(1)
        )
    }
}

private enum class SubtitlePage { ROOT, LANGUAGE, TRACK, STYLE }

/** On or off first, then language, the subtitle itself, its look and its timing, each on its own page. */
@Composable
internal fun CinemaSubtitleMenu(uiState: PlayerUiState, onEvent: (PlayerEvent) -> Unit, modifier: Modifier) {
    val visible = uiState.showSubtitleOverlay
    val dismiss: () -> Unit = { onEvent(PlayerEvent.OnDismissTransientOverlay) }
    PlayerOverlayScaffold(
        asPanel = true,
        visible = visible,
        onDismiss = dismiss,
        modifier = modifier,
        captureKeys = false,
        dismissOnBackgroundClick = true
    ) {
        val autoSync by AutoSyncPreferences.enabled.collectAsState()
        val unknown = stringResource(R.string.subtitle_language_unknown)
        val builtIn = stringResource(R.string.subtitle_built_in)
        val forced = stringResource(R.string.sub_forced_lang)
        val off = stringResource(R.string.subtitle_off)
        val style = uiState.editableSubtitleStyle
        val tracks = uiState.serverSubtitleTracks.ifEmpty { uiState.subtitleTracks }
        val addons = uiState.addonSubtitles
        val addon = uiState.selectedAddonSubtitle
        val trackIndex = if (uiState.serverSubtitleTracks.isEmpty()) {
            uiState.selectedSubtitleTrackIndex
        } else {
            uiState.serverSubtitleTracks.firstOrNull { it.isSelected }?.index ?: -1
        }
        val language = remember(tracks, addon, trackIndex) { selectedSubtitleLanguageKey(tracks, trackIndex, addon) }
        val option = remember(tracks, addon, trackIndex) { selectedSubtitleOptionId(tracks, trackIndex, addon) }
        val languages = remember(tracks, addons, language, style) {
            buildSubtitleLanguageRailItems(
                internalTracks = tracks,
                addonSubtitles = addons,
                preferredLanguage = style.preferredLanguage,
                secondaryPreferredLanguage = style.secondaryPreferredLanguage,
                showOnlyPreferredLanguages = style.showOnlyPreferredLanguages,
                currentLanguageKey = language,
                noneLabel = off,
                unknownLabel = unknown
            ).filter { it.key != SubtitleOffLanguageKey }
        }
        var page by remember { mutableStateOf(SubtitlePage.ROOT) }
        var browsing by remember { mutableStateOf(language) }
        // The row to come back to when a page is left again.
        var cameFrom by remember { mutableStateOf<String?>(null) }
        val isOn = language != SubtitleOffLanguageKey

        fun options(of: String) = buildSubtitleOptionRailItems(
            selectedLanguageKey = of,
            internalTracks = tracks,
            addonSubtitles = addons,
            installedAddonOrder = uiState.installedSubtitleAddonOrder,
            selectedOptionId = option,
            builtInLabel = builtIn,
            forcedLabel = forced,
            unknownLabel = unknown
        )

        fun open(next: SubtitlePage, from: String) {
            cameFrom = from
            page = next
        }

        fun choose(item: SubtitleOptionRailItem) {
            val index = item.internalTrackIndex
            if (index != null) {
                onEvent(PlayerEvent.OnSelectSubtitleTrack(index))
            } else {
                item.addonSubtitle?.let { onEvent(PlayerEvent.OnSelectAddonSubtitle(it)) }
            }
            dismiss()
        }

        val syncOpen = uiState.showSubtitleTimingDialog
        BackHandler(enabled = visible && !syncOpen && page != SubtitlePage.ROOT) { page = SubtitlePage.ROOT }

        val rows = mutableListOf<CinemaMenuRow>()
        when (page) {
            SubtitlePage.ROOT -> {
                rows += CinemaMenuRow.Choice("on", stringResource(R.string.subtitle_style_on), isOn) {
                    val first = if (isOn) null else languages.firstOrNull()?.let { options(it.key).firstOrNull() }
                    if (first != null) choose(first) else dismiss()
                }
                rows += CinemaMenuRow.Choice("off", off, !isOn) {
                    onEvent(PlayerEvent.OnDisableSubtitles)
                    dismiss()
                }
                rows += CinemaMenuRow.Divider("line")
                val loading = uiState.isLoadingAddonSubtitles && languages.isEmpty()
                rows += CinemaMenuRow.Open(
                    "language",
                    stringResource(R.string.cinema_player_language),
                    if (loading) {
                        stringResource(R.string.cinema_player_loading)
                    } else {
                        languages.firstOrNull { it.key == language }?.label ?: off
                    }
                ) { open(SubtitlePage.LANGUAGE, "language") }
                if (isOn) {
                    val current = options(language).firstOrNull { it.isSelected }
                    rows += CinemaMenuRow.Open(
                        "track",
                        stringResource(R.string.cinema_player_subtitle),
                        current?.let { "${it.title} · ${it.sourceLabel}" }
                    ) {
                        browsing = language
                        open(SubtitlePage.TRACK, "track")
                    }
                }
                rows += CinemaMenuRow.Open("style", stringResource(R.string.subtitle_tab_style), "${style.size}%") {
                    open(SubtitlePage.STYLE, "style")
                }
                rows += CinemaMenuRow.Open(
                    "delay",
                    stringResource(R.string.subtitle_tab_delay),
                    formatAudioDelay(uiState.subtitleDelayMs)
                ) { onEvent(PlayerEvent.OnShowSubtitleDelayOverlay) }
                if (addon != null && autoSync) {
                    rows += CinemaMenuRow.Open("sync", stringResource(R.string.subtitle_timing_sync_button)) {
                        onEvent(PlayerEvent.OnShowSubtitleTimingDialog)
                    }
                }
            }
            SubtitlePage.LANGUAGE -> {
                languages.forEach { item ->
                    rows += CinemaMenuRow.Choice(
                        key = "lang:${item.key}",
                        label = item.label,
                        checked = item.key == language,
                        onClick = {
                            val found = options(item.key)
                            if (found.size == 1) {
                                choose(found.first())
                            } else {
                                browsing = item.key
                                open(SubtitlePage.TRACK, "language")
                            }
                        }
                    )
                }
                if (uiState.isLoadingAddonSubtitles) {
                    rows += CinemaMenuRow.Note("loading", stringResource(R.string.cinema_player_loading))
                }
                // Somewhere for focus to rest while nothing has been found.
                if (languages.isEmpty()) rows += CinemaMenuRow.Choice("off", off, true, onClick = dismiss)
            }
            SubtitlePage.TRACK -> options(browsing).distinctBy { it.id }.forEach { item ->
                rows += CinemaMenuRow.Choice(
                    key = item.id,
                    label = item.title,
                    checked = item.isSelected,
                    detail = listOfNotNull(item.sourceLabel, item.formatBadge, item.meta).joinToString(" · "),
                    onClick = { choose(item) }
                )
            }
            SubtitlePage.STYLE -> subtitleStyleRows(uiState, rows, onEvent)
        }
        CinemaPlayerMenu(
            title = when (page) {
                SubtitlePage.ROOT -> stringResource(R.string.subtitle_dialog_title)
                SubtitlePage.LANGUAGE -> stringResource(R.string.cinema_player_language)
                SubtitlePage.TRACK -> languages.firstOrNull { it.key == browsing }?.label
                    ?: stringResource(R.string.cinema_player_subtitle)
                SubtitlePage.STYLE -> stringResource(R.string.subtitle_tab_style)
            },
            page = page,
            rows = rows,
            open = visible && !syncOpen,
            shown = visible,
            startKey = cameFrom.takeIf { page == SubtitlePage.ROOT },
            modifier = menuPlace(if (uiState.audioTracks.isNotEmpty()) 2 else 1)
        )
        AutoSyncStatusIndicator(
            subtitleUrl = addon?.url,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(CinemaTokens.SideMargin)
        )
    }
}

@Composable
private fun subtitleStyleRows(
    uiState: PlayerUiState,
    rows: MutableList<CinemaMenuRow>,
    onEvent: (PlayerEvent) -> Unit
) {
    val style = uiState.editableSubtitleStyle
    val fonts = rememberSubtitleFonts()
    rows += CinemaMenuRow.Stepper("size", stringResource(R.string.subtitle_style_font_size), "${style.size}%") { side, _ ->
        onEvent(PlayerEvent.OnSetSubtitleSize(style.size + side * 10))
    }
    // Subtitles that bring their own look only take a size.
    if (uiState.isAssSubtitleStyleActive) return

    val fontIds = subtitleFontIds(fonts)
    rows += CinemaMenuRow.Stepper("font", stringResource(R.string.sub_font), subtitleFontLabel(style.fontId, fonts)) { side, _ ->
        val at = fontIds.indexOf(style.fontId).coerceAtLeast(0)
        onEvent(PlayerEvent.OnSetSubtitleFont(fontIds[(at + side + fontIds.size) % fontIds.size]))
    }
    rows += CinemaMenuRow.Choice(
        "bold",
        stringResource(R.string.subtitle_style_bold),
        detail = stringResource(onOff(style.bold)),
        onClick = { onEvent(PlayerEvent.OnSetSubtitleBold(!style.bold)) }
    )
    val hdr = uiState.isEditingHdrSubtitleStyle
    val text = Color(style.textColor)
    rows += colorRow(
        "color",
        stringResource(if (hdr) R.string.subtitle_style_text_color_hdr else R.string.subtitle_style_text_color),
        SubtitleTextColorPresets,
        style.textColor
    ) { onEvent(PlayerEvent.OnSetSubtitleTextColor(it)) }
    rows += percentRow(
        "opacity",
        stringResource(if (hdr) R.string.subtitle_style_text_opacity_hdr else R.string.subtitle_style_text_opacity),
        text.alpha
    ) { onEvent(PlayerEvent.OnSetSubtitleTextColor(text.copy(alpha = it).toArgb())) }
    if (hdr) {
        rows += CinemaMenuRow.Stepper(
            "hdr",
            stringResource(R.string.subtitle_style_brightness_hdr),
            "${style.hdrBrightness}%"
        ) { side, _ -> onEvent(PlayerEvent.OnSetSubtitleHdrBrightness(style.hdrBrightness + side * 10)) }
    }
    rows += CinemaMenuRow.Choice(
        "outline",
        stringResource(R.string.subtitle_style_outline),
        detail = stringResource(onOff(style.outlineEnabled)),
        onClick = { onEvent(PlayerEvent.OnSetSubtitleOutlineEnabled(!style.outlineEnabled)) }
    )
    if (style.outlineEnabled) {
        rows += colorRow(
            "outlineColor",
            stringResource(R.string.cinema_player_outline_color),
            SubtitleOutlineColorPresets,
            style.outlineColor
        ) { onEvent(PlayerEvent.OnSetSubtitleOutlineColor(it)) }
    }
    val back = Color(style.backgroundColor)
    rows += colorRow(
        "background",
        stringResource(R.string.sub_background),
        SubtitleBackgroundColorPresets,
        selectedSubtitleBackgroundPreset(style.backgroundColor)
    ) {
        onEvent(PlayerEvent.OnSetSubtitleBackgroundColor(subtitleBackgroundColorFor(Color(it), style.backgroundColor)))
    }
    rows += percentRow("backgroundOpacity", stringResource(R.string.cinema_player_background_opacity), back.alpha) {
        onEvent(PlayerEvent.OnSetSubtitleBackgroundColor(back.copy(alpha = it).toArgb()))
    }
    if (back.alpha > 0f) {
        rows += CinemaMenuRow.Stepper(
            "round",
            stringResource(R.string.sub_bg_roundness),
            style.backgroundRadius.toString()
        ) { side, _ -> onEvent(PlayerEvent.OnSetSubtitleBackgroundRadius(style.backgroundRadius + side * 2)) }
    }
    rows += CinemaMenuRow.Choice(
        "shadow",
        stringResource(R.string.sub_shadow),
        detail = stringResource(onOff(style.shadowEnabled)),
        onClick = { onEvent(PlayerEvent.OnSetSubtitleShadowEnabled(!style.shadowEnabled)) }
    )
    if (style.shadowEnabled) {
        rows += CinemaMenuRow.Stepper(
            "shadowOpacity",
            stringResource(R.string.cinema_player_shadow_opacity),
            "${style.shadowOpacity}%"
        ) { side, _ -> onEvent(PlayerEvent.OnSetSubtitleShadowOpacity(style.shadowOpacity + side * 10)) }
        rows += CinemaMenuRow.Stepper(
            "shadowSize",
            stringResource(R.string.cinema_player_shadow_size),
            style.shadowSize.toString()
        ) { side, _ -> onEvent(PlayerEvent.OnSetSubtitleShadowSize(style.shadowSize + side)) }
    }
    rows += CinemaMenuRow.Stepper(
        "offset",
        stringResource(R.string.subtitle_style_bottom_offset),
        style.verticalOffset.toString()
    ) { side, _ -> onEvent(PlayerEvent.OnSetSubtitleVerticalOffset(style.verticalOffset + side * 5)) }
    rows += CinemaMenuRow.Divider("line")
    rows += CinemaMenuRow.Choice("reset", stringResource(R.string.subtitle_reset_defaults)) {
        onEvent(PlayerEvent.OnResetSubtitleDefaults)
    }
}

private fun colorRow(
    key: String,
    label: String,
    presets: List<Color>,
    selected: Int,
    onPick: (Int) -> Unit
): CinemaMenuRow {
    // Opacity has a row of its own, so it plays no part in finding the current preset.
    val at = presets.indexOfFirst { (it.toArgb() and 0xFFFFFF) == (selected and 0xFFFFFF) }
    val shown = Color(selected).copy(alpha = 1f)
    return CinemaMenuRow.Stepper(key, label, overlaySwatchColorLabel(shown), swatch = shown) { side, _ ->
        val next = if (at < 0) 0 else (at + side + presets.size) % presets.size
        onPick(presets[next].toArgb())
    }
}

private fun percentRow(key: String, label: String, alpha: Float, onPick: (Float) -> Unit): CinemaMenuRow {
    val percent = (alpha * 100f).roundToInt()
    return CinemaMenuRow.Stepper(key, label, "$percent%") { side, _ ->
        onPick((percent + side * 10).coerceIn(0, 100) / 100f)
    }
}

/** Sources of this title, in the same menu as audio and subtitles. Add-on filter is its own page. */
@Composable
internal fun CinemaSourceMenu(
    uiState: PlayerUiState,
    onEvent: (PlayerEvent) -> Unit,
    onDismiss: () -> Unit,
    onExpand: () -> Unit,
    modifier: Modifier
) {
    val visible = uiState.showSourcesPanel
    PlayerOverlayScaffold(
        asPanel = true,
        visible = visible,
        onDismiss = onDismiss,
        modifier = modifier,
        captureKeys = false,
        dismissOnBackgroundClick = true
    ) {
        var addonPage by remember { mutableStateOf(false) }
        BackHandler(enabled = visible && addonPage) { addonPage = false }
        androidx.compose.runtime.LaunchedEffect(visible) { if (visible) onExpand() }
        val addons = remember(uiState.sourceAvailableAddons, uiState.sourceChips) {
            buildList {
                addAll(uiState.sourceAvailableAddons)
                uiState.sourceChips.forEach { if (it.name !in this) add(it.name) }
            }
        }
        val current = uiState.currentStreamUrl
        val rows = mutableListOf<CinemaMenuRow>()
        if (addonPage) {
            rows += CinemaMenuRow.Choice("addon:all", "All", uiState.sourceSelectedAddonFilter == null) {
                onEvent(PlayerEvent.OnSourceAddonFilterSelected(null)); addonPage = false
            }
            addons.forEach { name ->
                rows += CinemaMenuRow.Choice("addon:$name", name, uiState.sourceSelectedAddonFilter == name) {
                    onEvent(PlayerEvent.OnSourceAddonFilterSelected(name)); addonPage = false
                }
            }
        } else {
            if (addons.size > 1) {
                rows += CinemaMenuRow.Open("addons", "Add-on", uiState.sourceSelectedAddonFilter ?: "All") { addonPage = true }
                rows += CinemaMenuRow.Divider("line")
            }
            rows += remember(uiState.sourceFilteredStreams, current) {
                streamMenuRows(uiState.sourceFilteredStreams, current, "stream") { onEvent(PlayerEvent.OnSourceStreamSelected(it)) }
            }
            if (uiState.sourceFilteredStreams.isEmpty()) {
                rows += CinemaMenuRow.Note(
                    "empty",
                    uiState.sourceStreamsError ?: stringResource(R.string.stream_finding_source)
                )
            }
        }
        CinemaPlayerMenu(
            title = if (addonPage) "Add-on" else "Sources",
            page = addonPage,
            rows = rows,
            open = visible,
            modifier = menuPlace(uiState.sourcesFromEnd())
        )
    }
}

private fun streamMenuRows(
    streams: List<com.nuvio.tv.domain.model.Stream>,
    current: String?,
    prefix: String,
    onPick: (com.nuvio.tv.domain.model.Stream) -> Unit
): List<CinemaMenuRow> = com.nuvio.tv.ui.screens.stream.orderedForMenu(streams).mapIndexed { index, stream ->
    val url = stream.getStreamUrl()
    val label = stream.title?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
        ?: stream.name?.lineSequence()?.map { it.trim() }?.firstOrNull { it.isNotEmpty() }
        ?: stream.addonName
    val height = com.nuvio.tv.core.streams.StreamRankingFacts.parse(
        listOfNotNull(stream.behaviorHints?.filename, stream.name, stream.title, stream.description).joinToString(" ")
    ).resolution.takeIf { it > 0 } ?: stream.qualityValue
    val quality = when { height >= 2160 -> "4K"; height > 0 -> "${height}p"; else -> null }
    val size = stream.behaviorHints?.videoSize?.takeIf { it > 0 }?.let {
        if (it >= 1_073_741_824L) "%.1f GB".format(it / 1_073_741_824.0) else "${it / 1_048_576L} MB"
    }
    CinemaMenuRow.Choice(
        key = "$prefix:$index:${url ?: label}",
        label = label,
        checked = url != null && url == current,
        detail = listOfNotNull(quality, size, stream.addonName).joinToString(" · "),
        onClick = { onPick(stream) }
    )
}

/** Episodes with a preview of each, by season, then the sources of the one picked, in the player menu style. */
@Composable
internal fun CinemaEpisodesMenu(uiState: PlayerUiState, onEvent: (PlayerEvent) -> Unit, modifier: Modifier) {
    val visible = uiState.showEpisodesPanel && !uiState.showEpisodeAutoPlayLoadingOverlay
    PlayerOverlayScaffold(
        asPanel = true,
        visible = visible,
        onDismiss = { onEvent(PlayerEvent.OnDismissEpisodesPanel) },
        modifier = modifier,
        captureKeys = false,
        dismissOnBackgroundClick = true
    ) {
        var seasonPage by remember { mutableStateOf(false) }
        BackHandler(enabled = visible && seasonPage) { seasonPage = false }
        val seasons = uiState.episodesAvailableSeasons.sorted()
        val rows = mutableListOf<CinemaMenuRow>()
        var title = "Episodes"
        var startKey: String? = null
        if (uiState.showEpisodeStreams) {
            title = "Sources"
            rows += remember(uiState.episodeFilteredStreams, uiState.currentStreamUrl) {
                streamMenuRows(uiState.episodeFilteredStreams, uiState.currentStreamUrl, "estream") {
                    onEvent(PlayerEvent.OnEpisodeStreamSelected(it))
                }
            }
            if (rows.isEmpty()) {
                rows += CinemaMenuRow.Note("empty", stringResource(R.string.stream_finding_source))
            }
        } else if (seasonPage) {
            title = "Season"
            seasons.forEach { season ->
                rows += CinemaMenuRow.Choice(
                    "season:$season", if (season == 0) "Specials" else "Season $season",
                    uiState.episodesSelectedSeason == season
                ) {
                    onEvent(PlayerEvent.OnEpisodeSeasonSelected(season)); seasonPage = false
                }
            }
        } else {
            if (seasons.size > 1) {
                val selected = uiState.episodesSelectedSeason
                rows += CinemaMenuRow.Open(
                    "seasons", "Season",
                    if (selected == 0) "Specials" else "Season ${selected ?: seasons.first()}"
                ) { seasonPage = true }
                rows += CinemaMenuRow.Divider("line")
            }
            uiState.episodes.forEach { video ->
                val current = video.season == uiState.currentSeason && video.episode == uiState.currentEpisode
                val key = "ep:${video.id}"
                if (current) startKey = key
                rows += CinemaMenuRow.Choice(
                    key = key,
                    label = video.title.ifBlank { "Episode ${video.episode ?: ""}" },
                    checked = current,
                    detail = listOfNotNull(
                        video.episode?.let { "E$it" },
                        video.runtime?.let { "$it min" }
                    ).joinToString(" · "),
                    thumbnail = video.thumbnail,
                    onClick = { onEvent(PlayerEvent.OnEpisodeSelected(video)) }
                )
            }
            if (uiState.episodes.isEmpty()) {
                rows += CinemaMenuRow.Note(
                    "empty",
                    uiState.episodesError ?: stringResource(R.string.stream_finding_source)
                )
            }
        }
        CinemaPlayerMenu(
            title = title,
            page = if (uiState.showEpisodeStreams) 2 else if (seasonPage) 1 else 0,
            rows = rows,
            open = visible,
            startKey = startKey,
            width = if (uiState.showEpisodeStreams || seasonPage) 360.dp else 440.dp,
            modifier = menuPlace(uiState.episodesFromEnd())
        )
    }
}

/** Where a button's menu sits, counted from the end: More is 0, then audio, subtitles, episodes, sources. */
private fun PlayerUiState.episodesFromEnd() =
    1 + (if (audioTracks.isNotEmpty()) 1 else 0) + (if (hasSubtitleChoice()) 1 else 0)

private fun PlayerUiState.sourcesFromEnd() =
    episodesFromEnd() + (if (currentSeason != null && currentEpisode != null) 1 else 0)


/** Whether the chosen subtitle is ASS/SSA, which brings its own styling. */
private val PlayerUiState.isAssSubtitleSelected: Boolean
    get() {
        selectedAddonSubtitle?.let {
            return PlayerSubtitleUtils.mimeTypeFromUrl(it.url) == androidx.media3.common.MimeTypes.TEXT_SSA
        }
        val codec = subtitleTracks.getOrNull(selectedSubtitleTrackIndex)?.codec?.lowercase(java.util.Locale.US) ?: return false
        return codec.contains("ass") || codec.contains("ssa")
    }

/** ASS styling wins when the player renders it itself (mpv, or libass on ExoPlayer). */
private val PlayerUiState.isAssSubtitleStyleActive: Boolean
    get() = isAssSubtitleSelected && (internalPlayerEngine == InternalPlayerEngine.MVP_PLAYER || useLibass)
