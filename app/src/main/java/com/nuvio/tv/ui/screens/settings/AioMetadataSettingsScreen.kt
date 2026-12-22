@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import android.view.KeyEvent
import android.widget.Toast
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import com.nuvio.tv.ui.components.tv.Button
import androidx.tv.material3.ButtonDefaults
import com.nuvio.tv.ui.components.tv.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.aiometadata.AioAgeRating
import com.nuvio.tv.core.aiometadata.AioAnimeEpisodeDates
import com.nuvio.tv.core.aiometadata.AioAnimeIdProvider
import com.nuvio.tv.core.aiometadata.AioAnimeProvider
import com.nuvio.tv.core.aiometadata.AioAnimeSearchProvider
import com.nuvio.tv.core.aiometadata.AioArtChoice
import com.nuvio.tv.core.aiometadata.AioArtSource
import com.nuvio.tv.core.aiometadata.AioCatalogs
import com.nuvio.tv.core.aiometadata.AioContentKind
import com.nuvio.tv.core.aiometadata.AioCustomList
import com.nuvio.tv.core.aiometadata.AioListSource
import com.nuvio.tv.core.aiometadata.AioMetadataRepository
import com.nuvio.tv.core.aiometadata.AioMetadataSettings
import com.nuvio.tv.core.aiometadata.AioMovieProvider
import com.nuvio.tv.core.aiometadata.AioPlacement
import com.nuvio.tv.core.aiometadata.AioPosterRatingProvider
import com.nuvio.tv.core.aiometadata.AioSearchProvider
import com.nuvio.tv.core.aiometadata.AioPeopleSearchProvider
import com.nuvio.tv.core.aiometadata.AioKeyKind
import com.nuvio.tv.core.aiometadata.AioCatalogRefresh
import com.nuvio.tv.core.aiometadata.hasKeyFor
import com.nuvio.tv.core.aiometadata.AioSeasonNumbering
import com.nuvio.tv.core.aiometadata.AioSeriesProvider
import com.nuvio.tv.core.aiometadata.AioStreamingServices
import com.nuvio.tv.core.aiometadata.AioTrailerProvider
import com.nuvio.tv.core.aiometadata.AioTvdbSeasonType
import com.nuvio.tv.core.aiometadata.AioTvdbShowInfo
import com.nuvio.tv.core.aiometadata.AioTvdbShows
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** A pick from a list of labelled options, shown as a single-choice dialog. */
private class AioChoice(
    val title: String,
    val subtitle: String?,
    val labels: List<String>,
    val selected: Int,
    val onSelect: (Int) -> Unit
)

/** A free-text value to type in, shown as a text dialog. */
internal class AioTextInput(
    val title: String,
    val subtitle: String?,
    val initial: String,
    val secret: Boolean,
    val onCommit: (String) -> Unit
) {
    /** Long values such as templates and expressions: Enter adds a line. */
    var multiline: Boolean = false
}

/** Where the settings page's dialogs are opened from. */
private class AioDialogs {
    var choice by mutableStateOf<AioChoice?>(null)
    var text by mutableStateOf<AioTextInput?>(null)
}

private fun aioUpdate(transform: (AioMetadataSettings) -> AioMetadataSettings) = AioMetadataRepository.update(transform)

/**
 * The settings of the built-in AIOMetadata addon, under Integrations: the same options as the
 * mobile app's page, laid out as TV rows that open pickers and text dialogs.
 */
@Composable
fun AioMetadataSettingsContent(
    initialFocusRequester: FocusRequester? = null
) {
    val settings by remember {
        AioMetadataRepository.ensureLoaded()
        AioMetadataRepository.settings
    }.collectAsStateWithLifecycle()
    val dialogs = remember { AioDialogs() }
    val listDraft = remember { AioListDraft() }

    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.settings_aiometadata_title),
            subtitle = stringResource(R.string.settings_integrations_aiometadata_description)
        )

        SettingsGroupCard(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            val listState = rememberLazyListState()
            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(bottom = NuvioTheme.spacing.sm),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    generalItems(settings, dialogs, initialFocusRequester)
                    metadataItems(settings, dialogs)
                    displayItems(settings, dialogs)
                    filterItems(settings, dialogs)
                    artworkItems(settings, dialogs)
                    ratingPosterItems(settings, dialogs)
                    searchItems(settings, dialogs)
                    apiKeyItems(settings, dialogs)
                    catalogItems(settings, dialogs)
                    catalogRefreshItems(settings, dialogs)
                    streamingItems(settings)
                    customListItems(settings, dialogs, listDraft)
                    catalogNameItems(settings, dialogs)
                }
                SettingsVerticalScrollIndicators(state = listState)
            }
        }
    }

    dialogs.choice?.let { choice ->
        SettingsSingleChoiceDialog(
            title = choice.title,
            subtitle = choice.subtitle,
            options = choice.labels.mapIndexed { index, label -> SettingsPickerOption(index, label) },
            selectedValue = choice.selected,
            onOptionSelected = { index ->
                dialogs.choice = null
                choice.onSelect(index)
            },
            onDismiss = { dialogs.choice = null },
            maxHeight = 420.dp
        )
    }
    dialogs.text?.let { input ->
        AioTextDialog(
            input = input,
            onDismiss = { dialogs.text = null },
            onCommit = { value ->
                dialogs.text = null
                input.onCommit(value)
            }
        )
    }
}

// ---------------------------------------------------------------------------------------------
// Sections

private fun LazyListScope.generalItems(
    settings: AioMetadataSettings,
    dialogs: AioDialogs,
    initialFocusRequester: FocusRequester?
) {
    item(key = "aio_enable") {
        SettingsToggleRow(
            title = stringResource(R.string.settings_aiometadata_enable),
            subtitle = stringResource(R.string.settings_aiometadata_enable_description),
            checked = settings.enabled,
            onToggle = { AioMetadataRepository.setEnabled(!settings.enabled) },
            expandSubtitleOnFocus = true,
            modifier = Modifier
                .padding(top = NuvioTheme.spacing.xxs)
                .then(initialFocusRequester?.let { Modifier.focusRequester(it) } ?: Modifier)
        )
    }
    aioToggle("aio_everywhere", R.string.settings_aiometadata_everywhere, R.string.settings_aiometadata_everywhere_description,
        settings.useEverywhere) { v -> aioUpdate { it.copy(useEverywhere = v) } }
    if (!settings.useEverywhere) {
        item(key = "aio_placement") {
            AioChoiceRow(
                dialogs = dialogs,
                title = stringResource(R.string.settings_aiometadata_placement),
                subtitle = stringResource(R.string.settings_aiometadata_placement_description),
                options = AioPlacement.entries,
                selected = settings.placement,
                label = {
                    when (it) {
                        AioPlacement.PRIMARY -> stringResource(R.string.settings_aiometadata_placement_primary)
                        AioPlacement.FALLBACK -> stringResource(R.string.settings_aiometadata_placement_fallback)
                    }
                },
                onSelect = { value -> aioUpdate { it.copy(placement = value) } }
            )
        }
    }
}

private fun LazyListScope.metadataItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_metadata", R.string.settings_aiometadata_section_metadata)
    item(key = "aio_language") {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_language),
            subtitle = stringResource(R.string.settings_aiometadata_language_description),
            value = settings.language,
            onCommit = { value -> if (value.isNotBlank()) aioUpdate { it.copy(language = value) } }
        )
    }
    item(key = "aio_movie_provider") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_movie_provider),
            subtitle = stringResource(R.string.settings_aiometadata_movie_provider_description),
            options = AioMovieProvider.entries,
            selected = settings.movieProvider,
            label = { providerLabel(it.name) },
            onSelect = { value -> aioUpdate { it.copy(movieProvider = value) } }
        )
    }
    item(key = "aio_series_provider") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_series_provider),
            subtitle = stringResource(R.string.settings_aiometadata_series_provider_description),
            options = AioSeriesProvider.entries,
            selected = settings.seriesProvider,
            label = { providerLabel(it.name) },
            onSelect = { value -> aioUpdate { it.copy(seriesProvider = value) } }
        )
    }
    item(key = "aio_tvdb_season_type") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_tvdb_season_type),
            subtitle = stringResource(R.string.settings_aiometadata_tvdb_season_type_description),
            options = AioTvdbSeasonType.entries,
            selected = settings.tvdbSeasonType,
            label = { tvdbOrderLabel(it) },
            onSelect = { value -> aioUpdate { it.copy(tvdbSeasonType = value) } }
        )
    }
    aioToggle("aio_tvdb_normalize", R.string.settings_aiometadata_tvdb_normalize_years, R.string.settings_aiometadata_tvdb_normalize_years_description,
        settings.tvdbNormalizeYearSeasons) { v -> aioUpdate { it.copy(tvdbNormalizeYearSeasons = v) } }
    tvdbShowItems(settings, dialogs)
    item(key = "aio_trailers") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_trailers),
            subtitle = stringResource(R.string.settings_aiometadata_trailers_description),
            options = AioTrailerProvider.entries,
            selected = settings.trailerProvider,
            label = {
                when (it) {
                    AioTrailerProvider.PROVIDER -> stringResource(R.string.settings_aiometadata_trailers_provider)
                    AioTrailerProvider.ADDON -> stringResource(R.string.settings_aiometadata_trailers_addon)
                }
            },
            onSelect = { value -> aioUpdate { it.copy(trailerProvider = value) } }
        )
    }
    if (settings.trailerProvider == AioTrailerProvider.ADDON) {
        item(key = "aio_trailer_addon_url") {
            AioTextRow(
                dialogs = dialogs,
                title = stringResource(R.string.settings_aiometadata_trailer_addon_url),
                subtitle = stringResource(R.string.settings_aiometadata_trailer_addon_url_description),
                value = settings.trailerAddonUrl,
                onCommit = { value -> aioUpdate { it.copy(trailerAddonUrl = value) } }
            )
        }
    }
    aioToggle("aio_scrape_imdb", R.string.settings_aiometadata_tmdb_scrape_imdb, R.string.settings_aiometadata_tmdb_scrape_imdb_description,
        settings.tmdbScrapeImdb) { v -> aioUpdate { it.copy(tmdbScrapeImdb = v) } }
    aioToggle("aio_latin_cast", R.string.settings_aiometadata_tmdb_latin_cast, R.string.settings_aiometadata_tmdb_latin_cast_description,
        settings.tmdbForceLatinCastNames) { v -> aioUpdate { it.copy(tmdbForceLatinCastNames = v) } }
    item(key = "aio_anime_provider") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_anime_provider),
            subtitle = stringResource(R.string.settings_aiometadata_anime_provider_description),
            options = AioAnimeProvider.entries,
            selected = settings.animeProvider,
            label = {
                if (it == AioAnimeProvider.OFF) stringResource(R.string.settings_aiometadata_off) else providerLabel(it.name)
            },
            onSelect = { value -> aioUpdate { it.copy(animeProvider = value) } }
        )
    }
    item(key = "aio_anime_id_provider") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_anime_id_provider),
            subtitle = stringResource(R.string.settings_aiometadata_anime_id_provider_description),
            options = AioAnimeIdProvider.entries,
            selected = settings.animeIdProvider,
            enabled = settings.animeMetadata,
            label = { if (it == AioAnimeIdProvider.RETAIN) "Retain requested ID" else providerLabel(it.name) },
            onSelect = { value -> aioUpdate { it.copy(animeIdProvider = value) } }
        )
    }
    aioToggle("aio_anime_imdb_id", R.string.settings_aiometadata_use_imdb_id, R.string.settings_aiometadata_use_imdb_id_description,
        settings.animeUseImdbIdForCatalogAndSearch, settings.animeMetadata) { v ->
        aioUpdate {
            it.copy(
                animeUseImdbIdForCatalogAndSearch = v,
                animeProvider = if (v && (it.animeProvider == AioAnimeProvider.MAL || it.animeProvider == AioAnimeProvider.KITSU)) {
                    AioAnimeProvider.IMDB
                } else {
                    it.animeProvider
                }
            )
        }
    }
    item(key = "aio_episode_dates") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_episode_dates),
            subtitle = stringResource(R.string.settings_aiometadata_episode_dates_description),
            options = AioAnimeEpisodeDates.entries,
            selected = settings.animeEpisodeDates,
            label = {
                when (it) {
                    AioAnimeEpisodeDates.PROVIDER -> stringResource(R.string.settings_aiometadata_episode_dates_provider)
                    AioAnimeEpisodeDates.EARLIEST -> stringResource(R.string.settings_aiometadata_episode_dates_earliest)
                    AioAnimeEpisodeDates.DUB -> stringResource(R.string.settings_aiometadata_episode_dates_dub)
                }
            },
            onSelect = { value -> aioUpdate { it.copy(animeEpisodeDates = value) } }
        )
    }
    aioToggle("aio_force_anime", R.string.settings_aiometadata_force_anime, R.string.settings_aiometadata_force_anime_description,
        settings.forceAnimeForDetectedImdb, settings.animeMetadata) { v -> aioUpdate { it.copy(forceAnimeForDetectedImdb = v) } }
    aioToggle("aio_skip_filler", R.string.settings_aiometadata_skip_filler, R.string.settings_aiometadata_skip_filler_description,
        settings.malSkipFiller) { v -> aioUpdate { it.copy(malSkipFiller = v) } }
    aioToggle("aio_skip_mixed", R.string.settings_aiometadata_skip_mixed, R.string.settings_aiometadata_skip_mixed_description,
        settings.malSkipFiller && settings.malSkipMixedFiller, settings.malSkipFiller) { v -> aioUpdate { it.copy(malSkipMixedFiller = v) } }
    aioToggle("aio_skip_recap", R.string.settings_aiometadata_skip_recap, R.string.settings_aiometadata_skip_recap_description,
        settings.malSkipRecap) { v -> aioUpdate { it.copy(malSkipRecap = v) } }
    aioToggle("aio_mark_episodes", R.string.settings_aiometadata_mark_episodes, R.string.settings_aiometadata_mark_episodes_description,
        settings.malMarkEpisodes) { v -> aioUpdate { it.copy(malMarkEpisodes = v) } }
}

/** A show's own TVDB episode order and season numbering, the per-show settings of AIOMetadata. */
private fun LazyListScope.tvdbShowItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    val shows = AioTvdbShows.shows(settings)
    item(key = "aio_tvdb_per_show_header") {
        AioNote(
            title = stringResource(R.string.settings_aiometadata_tvdb_per_show),
            text = stringResource(R.string.settings_aiometadata_tvdb_per_show_description)
        )
    }
    shows.forEach { id ->
        item(key = "aio_tvdb_show_$id") {
            AioTvdbShowRow(settings = settings, tvdbId = id, dialogs = dialogs)
        }
    }
    item(key = "aio_tvdb_add_show") {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val hasKey = settings.tvdbApiKey.isNotBlank()
        val title = stringResource(R.string.settings_aiometadata_tvdb_add_show_title)
        val hint = stringResource(R.string.settings_aiometadata_tvdb_show_id)
        val notFound = stringResource(R.string.settings_aiometadata_tvdb_not_found)
        val orderTitle = stringResource(R.string.settings_aiometadata_tvdb_episode_order)
        val defaultLabel = stringResource(R.string.settings_aiometadata_tvdb_default)
        val orderLabels = AioTvdbSeasonType.entries.associateWith { tvdbOrderLabel(it) }
        SettingsActionRow(
            title = title,
            subtitle = if (hasKey) hint else stringResource(R.string.settings_aiometadata_tvdb_needs_key),
            enabled = hasKey,
            onClick = {
                dialogs.text = AioTextInput(title, hint, "", secret = false) { typed ->
                    val id = typed.filter(Char::isDigit)
                    if (id.isBlank()) return@AioTextInput
                    scope.launch {
                        val info = AioTvdbShows.lookup(id)
                        if (info == null) {
                            Toast.makeText(context, notFound, Toast.LENGTH_SHORT).show()
                            return@launch
                        }
                        val orders = listOf<AioTvdbSeasonType?>(null) + info.orders
                        dialogs.choice = AioChoice(
                            title = "${info.displayName} · $orderTitle",
                            subtitle = null,
                            labels = orders.map { order -> order?.let { orderLabels.getValue(it) } ?: defaultLabel },
                            selected = orders.indexOf(settings.tvdbEpisodeOrders[info.tvdbId]).coerceAtLeast(0),
                            onSelect = { index -> AioTvdbShows.setOrder(info.tvdbId, orders[index], info.displayName) }
                        )
                    }
                }
            }
        )
    }
    item(key = "aio_tvdb_export") {
        val context = LocalContext.current
        val exported = stringResource(R.string.settings_aiometadata_tvdb_exported)
        SettingsActionRow(
            title = stringResource(R.string.settings_aiometadata_tvdb_export),
            subtitle = null,
            enabled = shows.isNotEmpty(),
            onClick = {
                val clipboard = context.getSystemService(android.content.ClipboardManager::class.java)
                clipboard?.setPrimaryClip(
                    android.content.ClipData.newPlainText("AIOMetadata TVDB", AioTvdbShows.exportJson(settings))
                )
                Toast.makeText(context, exported, Toast.LENGTH_SHORT).show()
            }
        )
    }
    item(key = "aio_tvdb_import") {
        val context = LocalContext.current
        val scope = rememberCoroutineScope()
        val title = stringResource(R.string.settings_aiometadata_tvdb_import)
        val hint = stringResource(R.string.settings_aiometadata_tvdb_import_hint)
        val importResult = stringResource(R.string.settings_aiometadata_tvdb_import_result)
        val importFailed = stringResource(R.string.settings_aiometadata_tvdb_import_failed)
        SettingsActionRow(
            title = title,
            subtitle = if (settings.tvdbApiKey.isNotBlank()) hint else stringResource(R.string.settings_aiometadata_tvdb_needs_key),
            enabled = settings.tvdbApiKey.isNotBlank(),
            onClick = {
                dialogs.text = AioTextInput(title, hint, "", secret = false) { text ->
                    if (text.isBlank()) return@AioTextInput
                    scope.launch {
                        val message = try {
                            val result = AioTvdbShows.importJson(text)
                            val skipped = result.skipped.take(5).joinToString(", ")
                            importResult.replace("%1\$d", result.applied.toString())
                                .replace("%2\$d", result.skipped.size.toString()) +
                                if (skipped.isNotEmpty()) " $skipped" else ""
                        } catch (error: CancellationException) {
                            throw error
                        } catch (error: Throwable) {
                            importFailed.replace("%1\$s", error.message ?: "unreadable JSON")
                        }
                        Toast.makeText(context, message, Toast.LENGTH_LONG).show()
                    }
                }
            }
        )
    }
}

@Composable
private fun AioTvdbShowRow(settings: AioMetadataSettings, tvdbId: String, dialogs: AioDialogs) {
    val hasKey = settings.tvdbApiKey.isNotBlank()
    var info by remember(tvdbId) { mutableStateOf<AioTvdbShowInfo?>(knownTvdbShows[tvdbId]) }
    LaunchedEffect(tvdbId, hasKey) {
        if (hasKey && info == null) {
            AioTvdbShows.lookup(tvdbId)?.let {
                knownTvdbShows[tvdbId] = it
                info = it
            }
        }
    }
    val name = info?.displayName ?: settings.tvdbShowNames[tvdbId] ?: "TVDB $tvdbId"
    val orders = listOf<AioTvdbSeasonType?>(null) + (info?.orders ?: AioTvdbSeasonType.entries)
    val yearSeasons = info?.yearSeasons ?: (tvdbId in settings.tvdbShowSeasonNumbering)
    val defaultLabel = stringResource(R.string.settings_aiometadata_tvdb_default)
    val orderTitle = stringResource(R.string.settings_aiometadata_tvdb_episode_order)
    val numberingTitle = stringResource(R.string.settings_aiometadata_tvdb_season_numbering)
    val removeLabel = stringResource(R.string.settings_aiometadata_tvdb_remove_show)
    val orderLabels = orders.map { order -> order?.let { tvdbOrderLabel(it) } ?: defaultLabel }
    val numberings = listOf<AioSeasonNumbering?>(null) + AioSeasonNumbering.entries
    val numberingLabels = numberings.map { numbering ->
        when (numbering) {
            null -> defaultLabel
            AioSeasonNumbering.SEQUENTIAL -> stringResource(R.string.settings_aiometadata_tvdb_numbering_sequential)
            AioSeasonNumbering.YEARS -> stringResource(R.string.settings_aiometadata_tvdb_numbering_years)
        }
    }
    val order = settings.tvdbEpisodeOrders[tvdbId]
    val numbering = settings.tvdbShowSeasonNumbering[tvdbId]
    val orderLabel = orderLabels[orders.indexOf(order).coerceAtLeast(0)]
    val summary = if (yearSeasons) {
        stringResource(
            R.string.settings_aiometadata_tvdb_show_settings_numbering,
            orderLabel,
            numberingLabels[numberings.indexOf(numbering).coerceAtLeast(0)]
        )
    } else {
        stringResource(R.string.settings_aiometadata_tvdb_show_settings, orderLabel)
    }

    SettingsActionRow(
        title = name,
        subtitle = summary,
        onClick = {
            val actions = buildList {
                add(orderTitle)
                if (yearSeasons) add(numberingTitle)
                add(removeLabel)
            }
            dialogs.choice = AioChoice(name, null, actions, -1) { index ->
                when (actions[index]) {
                    orderTitle -> dialogs.choice = AioChoice(
                        "$name · $orderTitle", null, orderLabels, orders.indexOf(order).coerceAtLeast(0)
                    ) { picked -> AioTvdbShows.setOrder(tvdbId, orders[picked], info?.displayName) }
                    numberingTitle -> dialogs.choice = AioChoice(
                        "$name · $numberingTitle", null, numberingLabels, numberings.indexOf(numbering).coerceAtLeast(0)
                    ) { picked -> AioTvdbShows.setNumbering(tvdbId, numberings[picked], info?.displayName) }
                    else -> AioTvdbShows.remove(tvdbId)
                }
            }
        }
    )
}

/** Shows looked up on TVDB while the settings are open, so rows keep their names on recomposition. */
private val knownTvdbShows = mutableStateMapOf<String, AioTvdbShowInfo>()

private fun LazyListScope.displayItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_display", R.string.settings_aiometadata_section_display)
    item(key = "aio_cast_count") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_cast_count),
            subtitle = stringResource(R.string.settings_aiometadata_cast_count_description),
            options = listOf(0, 5, 10, 15, 20, 30, 50).let { if (settings.castCount in it) it else (it + settings.castCount).sorted() },
            selected = settings.castCount,
            label = { it.toString() },
            onSelect = { value -> aioUpdate { it.copy(castCount = value) } }
        )
    }
    aioToggle("aio_show_prefix", R.string.settings_aiometadata_show_prefix, R.string.settings_aiometadata_show_prefix_description,
        settings.showPrefix) { v -> aioUpdate { it.copy(showPrefix = v) } }
    aioToggle("aio_attribution", R.string.settings_aiometadata_attribution, R.string.settings_aiometadata_attribution_description,
        settings.showMetaProviderAttribution) { v -> aioUpdate { it.copy(showMetaProviderAttribution = v) } }
    aioToggle("aio_display_age_rating", R.string.settings_aiometadata_display_age_rating, R.string.settings_aiometadata_display_age_rating_description,
        settings.displayAgeRating) { v -> aioUpdate { it.copy(displayAgeRating = v) } }
    item(key = "aio_rating_country") {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_rating_country),
            subtitle = stringResource(R.string.settings_aiometadata_rating_country_description),
            value = settings.contentRatingCountry,
            onCommit = { value -> aioUpdate { it.copy(contentRatingCountry = value) } }
        )
    }
    aioToggle("aio_blur_thumbs", R.string.settings_aiometadata_blur_thumbs, R.string.settings_aiometadata_blur_thumbs_description,
        settings.blurThumbs) { v -> aioUpdate { it.copy(blurThumbs = v) } }
}

private fun LazyListScope.filterItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_filters", R.string.settings_aiometadata_section_filters)
    item(key = "aio_age_rating") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_age_rating),
            subtitle = stringResource(R.string.settings_aiometadata_age_rating_description),
            options = AioAgeRating.entries,
            selected = settings.ageRating,
            label = { it.label },
            onSelect = { value -> aioUpdate { it.copy(ageRating = value) } }
        )
    }
    aioToggle("aio_include_adult", R.string.settings_aiometadata_include_adult, R.string.settings_aiometadata_include_adult_description,
        settings.includeAdult) { v -> aioUpdate { it.copy(includeAdult = v) } }
    aioToggle("aio_sfw", R.string.settings_aiometadata_sfw, R.string.settings_aiometadata_sfw_description,
        settings.sfw) { v -> aioUpdate { it.copy(sfw = v) } }
    aioToggle("aio_hide_digital", R.string.settings_aiometadata_hide_unreleased_digital, R.string.settings_aiometadata_hide_unreleased_digital_description,
        settings.hideUnreleasedDigital) { v -> aioUpdate { it.copy(hideUnreleasedDigital = v) } }
    aioToggle("aio_hide_shows", R.string.settings_aiometadata_hide_unreleased_shows, R.string.settings_aiometadata_hide_unreleased_shows_description,
        settings.hideUnreleasedShows) { v -> aioUpdate { it.copy(hideUnreleasedShows = v) } }
}

private fun LazyListScope.artworkItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_artwork", R.string.settings_aiometadata_section_artwork)
    val standardSources = listOf(AioArtSource.META, AioArtSource.TMDB, AioArtSource.TVDB, AioArtSource.FANART, AioArtSource.IMDB)
    val animeSources = listOf(
        AioArtSource.META, AioArtSource.MAL, AioArtSource.ANILIST, AioArtSource.KITSU,
        AioArtSource.TMDB, AioArtSource.TVDB, AioArtSource.FANART, AioArtSource.IMDB
    )
    AioContentKind.entries.forEach { kind ->
        val sources = if (kind == AioContentKind.ANIME) animeSources else standardSources
        val choice = settings.artFor(kind)
        val store: (AioArtChoice) -> Unit = { next ->
            aioUpdate {
                when (kind) {
                    AioContentKind.MOVIE -> it.copy(movieArt = next)
                    AioContentKind.SERIES -> it.copy(seriesArt = next)
                    AioContentKind.ANIME -> it.copy(animeArt = next)
                }
            }
        }
        val slots = listOf(
            Triple(R.string.settings_aiometadata_poster_source, R.string.settings_aiometadata_art_source_description, choice.poster),
            Triple(R.string.settings_aiometadata_background_source, R.string.settings_aiometadata_background_source_description, choice.background),
            Triple(R.string.settings_aiometadata_logo_source, R.string.settings_aiometadata_logo_source_description, choice.logo)
        )
        slots.forEachIndexed { slot, (titleRes, descriptionRes, selected) ->
            item(key = "aio_art_${kind.name}_$slot") {
                AioChoiceRow(
                    dialogs = dialogs,
                    title = "${kindLabel(kind)} · ${stringResource(titleRes)}",
                    subtitle = stringResource(descriptionRes),
                    options = sources,
                    selected = selected,
                    label = { artLabel(it) },
                    onSelect = { value ->
                        store(
                            when (slot) {
                                0 -> choice.copy(poster = value)
                                1 -> choice.copy(background = value)
                                else -> choice.copy(logo = value)
                            }
                        )
                    }
                )
            }
        }
    }
    aioToggle("aio_english_art", R.string.settings_aiometadata_english_art, R.string.settings_aiometadata_english_art_description,
        settings.englishArtOnly) { v -> aioUpdate { it.copy(englishArtOnly = v) } }
    aioToggle("aio_original_lang_art", R.string.settings_aiometadata_original_lang_art, R.string.settings_aiometadata_original_lang_art_description,
        settings.originalLangFallback) { v -> aioUpdate { it.copy(originalLangFallback = v) } }
}

private fun LazyListScope.ratingPosterItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_rating_posters", R.string.settings_aiometadata_section_rating_posters)
    item(key = "aio_rating_provider") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_rating_provider),
            subtitle = stringResource(R.string.settings_aiometadata_rating_provider_description),
            options = AioPosterRatingProvider.entries,
            selected = settings.posterRatingProvider,
            label = {
                when (it) {
                    AioPosterRatingProvider.NONE -> stringResource(R.string.settings_aiometadata_off)
                    AioPosterRatingProvider.RPDB -> "RPDB"
                    AioPosterRatingProvider.TOP -> "TOP Posters"
                    AioPosterRatingProvider.CUSTOM -> stringResource(R.string.settings_aiometadata_custom)
                }
            },
            onSelect = { value -> aioUpdate { it.copy(posterRatingProvider = value) } }
        )
    }
    item(key = "aio_patterns_note") {
        AioNote(title = null, text = stringResource(R.string.settings_aiometadata_patterns_description))
    }
    aioPattern("aio_pattern_poster", R.string.settings_aiometadata_pattern_poster, settings.customPosterUrlPattern, dialogs) { v -> aioUpdate { it.copy(customPosterUrlPattern = v) } }
    aioPattern("aio_pattern_background", R.string.settings_aiometadata_pattern_background, settings.customBackgroundUrlPattern, dialogs) { v -> aioUpdate { it.copy(customBackgroundUrlPattern = v) } }
    aioPattern("aio_pattern_landscape", R.string.settings_aiometadata_pattern_landscape, settings.customLandscapeUrlPattern, dialogs) { v -> aioUpdate { it.copy(customLandscapeUrlPattern = v) } }
    aioPattern("aio_pattern_logo", R.string.settings_aiometadata_pattern_logo, settings.customLogoUrlPattern, dialogs) { v -> aioUpdate { it.copy(customLogoUrlPattern = v) } }
    aioPattern("aio_pattern_thumbnail", R.string.settings_aiometadata_pattern_thumbnail, settings.customThumbnailUrlPattern, dialogs) { v -> aioUpdate { it.copy(customThumbnailUrlPattern = v) } }
}

private fun LazyListScope.searchItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_search", R.string.settings_aiometadata_search)
    aioToggle("aio_search", R.string.settings_aiometadata_search, R.string.settings_aiometadata_search_description,
        settings.searchEnabled) { v -> aioUpdate { it.copy(searchEnabled = v) } }
    item(key = "aio_movie_search") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_movie_search),
            subtitle = stringResource(R.string.settings_aiometadata_search_provider_description),
            options = settings.searchProviderOptions().filter { it != AioSearchProvider.TVMAZE },
            selected = settings.movieSearch.takeIf { it in settings.searchProviderOptions() } ?: AioSearchProvider.TMDB,
            enabled = settings.searchEnabled,
            label = { providerLabel(it.name) },
            onSelect = { value -> aioUpdate { it.copy(movieSearch = value) } }
        )
    }
    item(key = "aio_series_search") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_series_search),
            subtitle = stringResource(R.string.settings_aiometadata_search_provider_description),
            options = settings.searchProviderOptions(),
            selected = settings.seriesSearch.takeIf { it in settings.searchProviderOptions() } ?: AioSearchProvider.TMDB,
            enabled = settings.searchEnabled,
            label = { providerLabel(it.name) },
            onSelect = { value -> aioUpdate { it.copy(seriesSearch = value) } }
        )
    }
    item(key = "aio_anime_search") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_anime_search),
            subtitle = stringResource(R.string.settings_aiometadata_anime_search_provider_description),
            options = AioAnimeSearchProvider.entries,
            selected = settings.animeSearch,
            enabled = settings.searchEnabled && settings.animeMetadata,
            label = { providerLabel(it.name) },
            onSelect = { value -> aioUpdate { it.copy(animeSearch = value) } }
        )
    }
    item(key = "aio_anime_movie_search") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_anime_movie_search),
            subtitle = stringResource(R.string.settings_aiometadata_anime_search_provider_description),
            options = AioAnimeSearchProvider.entries,
            selected = settings.animeMovieSearchProvider,
            enabled = settings.searchEnabled && settings.animeMetadata,
            label = { providerLabel(it.name) },
            onSelect = { value -> aioUpdate { it.copy(animeMovieSearch = value) } }
        )
    }
    aioToggle("aio_people_search", R.string.settings_aiometadata_people_search, R.string.settings_aiometadata_people_search_description,
        settings.peopleSearch, settings.searchEnabled) { v -> aioUpdate { it.copy(peopleSearch = v) } }
    if (settings.lumiereApiBase.isNotBlank()) {
        item(key = "aio_people_search_provider") {
            AioChoiceRow(
                dialogs = dialogs,
                title = stringResource(R.string.settings_aiometadata_people_search_provider),
                subtitle = stringResource(R.string.settings_aiometadata_people_search_provider_description),
                options = AioPeopleSearchProvider.entries,
                selected = settings.peopleSearchProvider,
                enabled = settings.searchEnabled && settings.peopleSearch,
                label = { providerLabel(it.name) },
                onSelect = { value -> aioUpdate { it.copy(peopleSearchProvider = value) } }
            )
        }
    }
    aioToggle("aio_ai_search", R.string.settings_aiometadata_ai_search, R.string.settings_aiometadata_ai_search_description,
        settings.aiSearch, settings.searchEnabled) { v -> aioUpdate { it.copy(aiSearch = v) } }
    item(key = "aio_ai_model") {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_ai_model),
            subtitle = stringResource(R.string.settings_aiometadata_ai_model_description),
            value = settings.aiModel,
            onCommit = { value -> if (value.isNotBlank()) aioUpdate { it.copy(aiModel = value) } }
        )
    }
}

private fun LazyListScope.apiKeyItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_api_keys", R.string.settings_aiometadata_section_api_keys)
    aioKey("aio_key_tmdb", R.string.settings_aiometadata_tmdb_key, R.string.settings_aiometadata_tmdb_key_description, settings.tmdbApiKey, dialogs) { v -> aioUpdate { it.copy(tmdbApiKey = v) } }
    aioKey("aio_key_tvdb", R.string.settings_aiometadata_tvdb_key, R.string.settings_aiometadata_tvdb_key_description, settings.tvdbApiKey, dialogs) { v -> aioUpdate { it.copy(tvdbApiKey = v) } }
    aioKey("aio_key_fanart", R.string.settings_aiometadata_fanart_key, R.string.settings_aiometadata_fanart_key_description, settings.fanartApiKey, dialogs) { v -> aioUpdate { it.copy(fanartApiKey = v) } }
    aioKey("aio_key_rpdb", R.string.settings_aiometadata_rpdb_key, R.string.settings_aiometadata_rpdb_key_description, settings.rpdbApiKey, dialogs) { v -> aioUpdate { it.copy(rpdbApiKey = v) } }
    aioKey("aio_key_top", R.string.settings_aiometadata_top_key, R.string.settings_aiometadata_top_key_description, settings.topPosterApiKey, dialogs) { v -> aioUpdate { it.copy(topPosterApiKey = v) } }
    aioKey("aio_key_mdblist", R.string.settings_aiometadata_mdblist_key, R.string.settings_aiometadata_mdblist_key_description, settings.mdblistApiKey, dialogs) { v -> aioUpdate { it.copy(mdblistApiKey = v) } }
    aioKey("aio_key_gemini", R.string.settings_aiometadata_gemini_key, R.string.settings_aiometadata_gemini_key_description, settings.geminiApiKey, dialogs) { v -> aioUpdate { it.copy(geminiApiKey = v) } }
    item(key = "aio_lumiere_url") {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_lumiere_url),
            subtitle = stringResource(R.string.settings_aiometadata_lumiere_url_description),
            value = settings.lumiereApiBase,
            onCommit = { value -> aioUpdate { it.copy(lumiereApiBase = value) } }
        )
    }
}

private fun LazyListScope.catalogItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_catalogs", R.string.settings_aiometadata_section_catalogs)
    item(key = "aio_catalogs_note") {
        AioNote(title = null, text = stringResource(R.string.settings_aiometadata_section_catalogs_description))
    }
    AioCatalogs.all.forEach { catalog ->
        item(key = "aio_catalog_${catalog.key}") {
            val missingKey = !settings.hasKeyFor(catalog.needsKey)
            val unavailable = (catalog.type == "anime" && !settings.animeMetadata) || missingKey
            val kind = when (catalog.type) {
                "movie" -> stringResource(R.string.settings_aiometadata_kind_movies)
                "series" -> stringResource(R.string.settings_aiometadata_kind_series)
                else -> stringResource(R.string.settings_aiometadata_kind_anime)
            }
            AioChoiceRow(
                dialogs = dialogs,
                title = settings.catalogNames[AioCatalogs.nameKey(catalog.id, catalog.type)] ?: catalog.name,
                subtitle = if (missingKey) {
                    "$kind · " + when (catalog.needsKey) {
                        AioKeyKind.LUMIERE -> stringResource(R.string.settings_aiometadata_needs_lumiere)
                        else -> stringResource(R.string.settings_aiometadata_needs_tvdb)
                    }
                } else {
                    kind
                },
                options = listOf(true, false),
                selected = catalog.key in settings.enabledCatalogs,
                enabled = settings.enabled && !unavailable,
                label = { onHome ->
                    stringResource(
                        if (onHome) R.string.settings_aiometadata_catalog_show_on_home
                        else R.string.settings_aiometadata_catalog_discover_only
                    )
                },
                onSelect = { onHome -> AioMetadataRepository.setCatalogOnHome(catalog.key, onHome) }
            )
        }
    }
}

/**
 * When the built-in catalogs are fetched again on their own, and refreshing them by hand: all of
 * them, or one at a time from the list of catalogs the addon offers.
 */
private fun LazyListScope.catalogRefreshItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_catalog_refresh", R.string.settings_aiometadata_section_catalog_refresh)
    item(key = "aio_catalog_refresh_note") {
        AioNote(title = null, text = stringResource(R.string.settings_aiometadata_section_catalog_refresh_description))
    }
    item(key = "aio_catalog_refresh_interval") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_catalog_refresh_interval),
            subtitle = stringResource(R.string.settings_aiometadata_catalog_refresh_interval_description),
            options = AioCatalogs.refreshHourOptions,
            selected = settings.catalogRefreshHours,
            enabled = settings.enabled,
            label = { hours -> stringResource(R.string.settings_aiometadata_catalog_refresh_hours, hours) },
            onSelect = { value -> aioUpdate { it.copy(catalogRefreshHours = value) } }
        )
    }
    item(key = "aio_catalog_refresh_all") {
        val refreshing by AioCatalogRefresh.refreshing.collectAsStateWithLifecycle()
        SettingsActionRow(
            title = stringResource(R.string.settings_aiometadata_catalog_refresh_all),
            subtitle = stringResource(R.string.settings_aiometadata_catalog_refresh_all_description),
            value = if (refreshing.isNotEmpty()) stringResource(R.string.settings_aiometadata_catalog_refreshing) else null,
            enabled = settings.enabled && refreshing.isEmpty(),
            onClick = { AioCatalogRefresh.refreshAll() }
        )
    }
    // Search catalogs answer a query; there is nothing to refresh.
    val catalogs = com.nuvio.tv.core.aiometadata.AioMetadataAddon.catalogs(settings)
        .filterNot { catalog -> catalog.extra.any { it.name == "search" && it.isRequired } }
    catalogs.forEach { catalog ->
        val key = AioCatalogs.nameKey(catalog.id, catalog.type)
        item(key = "aio_catalog_refresh_$key") {
            val refreshing by AioCatalogRefresh.refreshing.collectAsStateWithLifecycle()
            val isRefreshing = key in refreshing
            SettingsActionRow(
                title = stringResource(R.string.settings_aiometadata_catalog_refresh_one, catalog.name),
                subtitle = when (catalog.type) {
                    "movie" -> stringResource(R.string.settings_aiometadata_kind_movies)
                    "series" -> stringResource(R.string.settings_aiometadata_kind_series)
                    else -> stringResource(R.string.settings_aiometadata_kind_anime)
                },
                value = if (isRefreshing) stringResource(R.string.settings_aiometadata_catalog_refreshing) else null,
                enabled = settings.enabled && !isRefreshing,
                onClick = { AioCatalogRefresh.refresh(catalog.type, catalog.id) }
            )
        }
    }
}

/** Search providers offered: LumiereDB once its address is set, as AIOMetadata hides it without one. */
private fun AioMetadataSettings.searchProviderOptions(): List<AioSearchProvider> =
    AioSearchProvider.entries.filter { it != AioSearchProvider.LUMIERE || lumiereApiBase.isNotBlank() }

/**
 * Renaming, as AIOMetadata's catalog names: every catalog the addon offers now (its own, streaming
 * services, lists and search) under the name it shows, which a blank name returns to its own.
 */
private fun LazyListScope.catalogNameItems(settings: AioMetadataSettings, dialogs: AioDialogs) {
    sectionHeader("aio_section_catalog_names", R.string.settings_aiometadata_section_catalog_names)
    item(key = "aio_catalog_names_note") {
        AioNote(title = null, text = stringResource(R.string.settings_aiometadata_section_catalog_names_description))
    }
    val catalogs = com.nuvio.tv.core.aiometadata.AioMetadataAddon.defaultNamedCatalogs(settings)
    if (catalogs.isEmpty()) {
        item(key = "aio_catalog_names_empty") {
            AioNote(title = null, text = stringResource(R.string.settings_aiometadata_catalog_names_empty))
        }
    }
    catalogs.forEach { catalog ->
        val key = AioCatalogs.nameKey(catalog.id, catalog.type)
        item(key = "aio_catalog_name_$key") {
            val custom = settings.catalogNames[key].orEmpty()
            val kind = when (catalog.type) {
                "movie" -> stringResource(R.string.settings_aiometadata_kind_movies)
                "series" -> stringResource(R.string.settings_aiometadata_kind_series)
                else -> stringResource(R.string.settings_aiometadata_kind_anime)
            }
            AioTextRow(
                dialogs = dialogs,
                title = custom.ifBlank { catalog.name },
                subtitle = if (custom.isBlank()) {
                    kind
                } else {
                    stringResource(R.string.settings_aiometadata_catalog_name_original, kind, catalog.name)
                },
                value = custom,
                onCommit = { value ->
                    aioUpdate { current ->
                        val name = value.trim().take(AioCatalogs.MAX_NAME_LENGTH)
                        current.copy(
                            catalogNames = if (name.isEmpty() || name == catalog.name) {
                                current.catalogNames - key
                            } else {
                                current.catalogNames + (key to name)
                            }
                        )
                    }
                }
            )
        }
    }
    if (settings.catalogNames.isNotEmpty()) {
        item(key = "aio_catalog_names_reset") {
            SettingsActionRow(
                title = stringResource(R.string.settings_aiometadata_catalog_names_reset),
                subtitle = null,
                enabled = settings.enabled,
                onClick = { aioUpdate { it.copy(catalogNames = emptyMap()) } }
            )
        }
    }
}

private fun LazyListScope.streamingItems(settings: AioMetadataSettings) {
    sectionHeader("aio_section_streaming", R.string.settings_aiometadata_section_streaming)
    item(key = "aio_streaming_note") {
        AioNote(title = null, text = stringResource(R.string.settings_aiometadata_section_streaming_description))
    }
    AioStreamingServices.all.forEach { service ->
        item(key = "aio_streaming_${service.id}") {
            val checked = service.id in settings.streamingServices
            SettingsToggleRow(
                title = service.name,
                subtitle = service.country.ifBlank { stringResource(R.string.settings_aiometadata_any_region) },
                checked = checked,
                enabled = settings.enabled,
                onToggle = {
                    aioUpdate {
                        it.copy(
                            streamingServices = if (!checked) {
                                (it.streamingServices + service.id).distinct()
                            } else {
                                it.streamingServices - service.id
                            }
                        )
                    }
                }
            )
        }
    }
}

/** The list being added on the custom lists section, kept while the page is open. */
private class AioListDraft {
    var source by mutableStateOf(AioListSource.MDBLIST)
    var type by mutableStateOf("all")
    var reference by mutableStateOf("")
    var name by mutableStateOf("")
}

private fun LazyListScope.customListItems(settings: AioMetadataSettings, dialogs: AioDialogs, draft: AioListDraft) {
    sectionHeader("aio_section_lists", R.string.settings_aiometadata_section_lists)
    item(key = "aio_lists_note") {
        AioNote(title = null, text = stringResource(R.string.settings_aiometadata_section_lists_description))
    }
    settings.customLists.forEach { list ->
        item(key = "aio_list_${list.id}") { AioCustomListRow(list, dialogs) }
    }
    item(key = "aio_list_add_header") {
        AioNote(title = stringResource(R.string.settings_aiometadata_list_add), text = null)
    }
    item(key = "aio_list_add_source") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_list_source),
            subtitle = stringResource(R.string.settings_aiometadata_list_source_description),
            options = AioListSource.entries,
            selected = draft.source,
            label = { listSourceLabel(it) },
            onSelect = { draft.source = it }
        )
    }
    item(key = "aio_list_add_type") {
        AioChoiceRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_list_type),
            subtitle = stringResource(R.string.settings_aiometadata_list_type_description),
            options = listOf("all", "movie", "series"),
            selected = draft.type,
            label = {
                when (it) {
                    "movie" -> stringResource(R.string.settings_aiometadata_kind_movies)
                    "series" -> stringResource(R.string.settings_aiometadata_kind_series)
                    else -> stringResource(R.string.settings_aiometadata_list_type_all)
                }
            },
            onSelect = { draft.type = it }
        )
    }
    item(key = "aio_list_add_reference") {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_list_reference),
            subtitle = null,
            value = draft.reference,
            onCommit = { draft.reference = it }
        )
    }
    item(key = "aio_list_add_name") {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(R.string.settings_aiometadata_list_name),
            subtitle = null,
            value = draft.name,
            onCommit = { draft.name = it }
        )
    }
    item(key = "aio_list_add_button") {
        SettingsActionRow(
            title = stringResource(R.string.settings_aiometadata_list_add_button),
            subtitle = null,
            enabled = draft.reference.isNotBlank() && draft.name.isNotBlank(),
            onClick = {
                val entry = AioCustomList(
                    id = (draft.source.name + draft.reference.trim()).hashCode().toUInt().toString(16),
                    source = draft.source,
                    reference = draft.reference.trim(),
                    name = draft.name.trim(),
                    type = draft.type
                )
                aioUpdate { current ->
                    current.copy(customLists = current.customLists.filterNot { it.id == entry.id } + entry)
                }
                draft.reference = ""
                draft.name = ""
            }
        )
    }
}

@Composable
private fun AioCustomListRow(list: AioCustomList, dialogs: AioDialogs) {
    val toggleLabel = if (list.enabled) {
        stringResource(R.string.settings_aiometadata_list_disable)
    } else {
        stringResource(R.string.settings_aiometadata_list_enable)
    }
    val removeLabel = stringResource(R.string.settings_aiometadata_list_remove)
    SettingsActionRow(
        title = list.name,
        subtitle = "${listSourceLabel(list.source)} · ${list.reference}",
        value = if (list.enabled) {
            stringResource(R.string.settings_aiometadata_list_enabled)
        } else {
            stringResource(R.string.settings_aiometadata_list_disabled)
        },
        onClick = {
            dialogs.choice = AioChoice(list.name, null, listOf(toggleLabel, removeLabel), -1) { index ->
                if (index == 0) {
                    aioUpdate { settings ->
                        settings.copy(customLists = settings.customLists.map { if (it.id == list.id) it.copy(enabled = !it.enabled) else it })
                    }
                } else {
                    aioUpdate { settings -> settings.copy(customLists = settings.customLists.filterNot { it.id == list.id }) }
                }
            }
        }
    )
}

// ---------------------------------------------------------------------------------------------
// Rows

private fun LazyListScope.sectionHeader(key: String, titleRes: Int) {
    item(key = key) {
        Text(
            text = stringResource(titleRes).uppercase(),
            style = MaterialTheme.typography.labelMedium,
            color = NuvioTheme.colors.TextTertiary,
            modifier = Modifier.padding(start = NuvioTheme.spacing.sm, top = NuvioTheme.spacing.md)
        )
    }
}

private fun LazyListScope.aioToggle(
    key: String,
    titleRes: Int,
    descriptionRes: Int,
    checked: Boolean,
    enabled: Boolean = true,
    onChange: (Boolean) -> Unit
) {
    item(key = key) {
        SettingsToggleRow(
            title = stringResource(titleRes),
            subtitle = stringResource(descriptionRes),
            checked = checked,
            enabled = enabled,
            expandSubtitleOnFocus = true,
            onToggle = { onChange(!checked) }
        )
    }
}

private fun LazyListScope.aioKey(
    key: String,
    titleRes: Int,
    descriptionRes: Int,
    value: String,
    dialogs: AioDialogs,
    onCommit: (String) -> Unit
) {
    item(key = key) {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(titleRes),
            subtitle = stringResource(descriptionRes),
            value = value,
            secret = true,
            onCommit = onCommit
        )
    }
}

private fun LazyListScope.aioPattern(
    key: String,
    titleRes: Int,
    value: String,
    dialogs: AioDialogs,
    onCommit: (String) -> Unit
) {
    item(key = key) {
        AioTextRow(
            dialogs = dialogs,
            title = stringResource(titleRes),
            subtitle = stringResource(R.string.settings_aiometadata_pattern_description),
            value = value,
            onCommit = onCommit
        )
    }
}

@Composable
private fun <T> AioChoiceRow(
    dialogs: AioDialogs,
    title: String,
    subtitle: String?,
    options: List<T>,
    selected: T,
    enabled: Boolean = true,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit
) {
    val labels = options.map { label(it) }
    val selectedIndex = options.indexOf(selected)
    SettingsActionRow(
        title = title,
        subtitle = subtitle,
        value = labels.getOrNull(selectedIndex),
        enabled = enabled,
        onClick = {
            dialogs.choice = AioChoice(title, subtitle, labels, selectedIndex) { index -> onSelect(options[index]) }
        }
    )
}

@Composable
private fun AioTextRow(
    dialogs: AioDialogs,
    title: String,
    subtitle: String?,
    value: String,
    secret: Boolean = false,
    onCommit: (String) -> Unit
) {
    val trimmed = value.trim()
    val shown = when {
        trimmed.isBlank() -> stringResource(R.string.settings_aiometadata_not_set)
        secret -> if (trimmed.length <= 4) "••••" else "••••••${trimmed.takeLast(4)}"
        trimmed.length > 28 -> trimmed.take(27) + "…"
        else -> trimmed
    }
    SettingsActionRow(
        title = title,
        subtitle = subtitle,
        value = shown,
        onClick = { dialogs.text = AioTextInput(title, subtitle, value, secret, onCommit) }
    )
}

@Composable
private fun AioNote(title: String?, text: String?) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        if (title != null) {
            Text(text = title, style = MaterialTheme.typography.titleSmall, color = NuvioTheme.colors.TextPrimary)
        }
        if (text != null) {
            Text(text = text, style = MaterialTheme.typography.bodySmall, color = NuvioTheme.colors.TextSecondary)
        }
    }
}

/** A text field dialog: Cancel, Clear and Save, with the value trimmed when saved. */
@Composable
internal fun AioTextDialog(
    input: AioTextInput,
    onDismiss: () -> Unit,
    onCommit: (String) -> Unit
) {
    var value by remember(input) { mutableStateOf(input.initial) }
    var isInputFocused by remember { mutableStateOf(false) }
    val inputFocusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val shape = RoundedCornerShape(10.dp)

    LaunchedEffect(input) {
        runCatching { inputFocusRequester.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = input.title,
        subtitle = input.subtitle,
        width = 700.dp
    ) {
        Card(
            onClick = { inputFocusRequester.requestFocus() },
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { isInputFocused = it.isFocused || it.hasFocus },
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundElevated,
                focusedContainerColor = NuvioTheme.colors.BackgroundElevated
            ),
            border = CardDefaults.border(
                border = Border(
                    border = BorderStroke(NuvioTheme.spacing.hairline, NuvioTheme.colors.Border),
                    shape = shape
                ),
                focusedBorder = Border(
                    border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                    shape = shape
                )
            ),
            shape = CardDefaults.shape(shape),
            scale = CardDefaults.scale(focusedScale = 1f)
        ) {
            Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = NuvioTheme.spacing.md)) {
                BasicTextField(
                    value = value,
                    onValueChange = { value = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(inputFocusRequester)
                        .onKeyEvent { event ->
                            event.nativeKeyEvent.keyCode == KeyEvent.KEYCODE_DPAD_CENTER &&
                                event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN
                        },
                    singleLine = !input.multiline,
                    maxLines = if (input.multiline) 8 else 1,
                    visualTransformation = if (input.secret) PasswordVisualTransformation() else VisualTransformation.None,
                    keyboardOptions = KeyboardOptions(imeAction = if (input.multiline) ImeAction.Default else ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { keyboardController?.hide() }),
                    textStyle = MaterialTheme.typography.bodyMedium.copy(
                        color = NuvioTheme.colors.TextPrimary,
                        textDirection = TextDirection.Content
                    ),
                    cursorBrush = SolidColor(if (isInputFocused) NuvioTheme.colors.Primary else Color.Transparent),
                    decorationBox = { innerTextField ->
                        if (value.isEmpty()) {
                            Text(
                                text = stringResource(R.string.settings_aiometadata_text_placeholder),
                                style = MaterialTheme.typography.bodyMedium,
                                color = NuvioTheme.colors.TextTertiary
                            )
                        }
                        innerTextField()
                    }
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End
        ) {
            Button(
                onClick = onDismiss,
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundElevated,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.action_cancel))
            }
            Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
            Button(
                onClick = { onCommit("") },
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundElevated,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.action_clear))
            }
            Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
            Button(
                onClick = { onCommit(value.trim()) },
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.action_save))
            }
        }
    }
}

// ---------------------------------------------------------------------------------------------
// Labels

@Composable
private fun kindLabel(kind: AioContentKind): String = when (kind) {
    AioContentKind.MOVIE -> stringResource(R.string.settings_aiometadata_kind_movies)
    AioContentKind.SERIES -> stringResource(R.string.settings_aiometadata_kind_series)
    AioContentKind.ANIME -> stringResource(R.string.settings_aiometadata_kind_anime)
}

private fun providerLabel(name: String): String = when (name) {
    "TMDB" -> "TMDB"
    "TVDB" -> "TVDB"
    "TVMAZE" -> "TVmaze"
    "IMDB" -> "IMDb"
    "MAL" -> "MyAnimeList"
    "KITSU" -> "Kitsu"
    "SIMKL" -> "Simkl"
    "LUMIERE" -> "LumiereDB"
    else -> name
}

private fun tvdbOrderLabel(order: AioTvdbSeasonType): String = when (order) {
    AioTvdbSeasonType.DEFAULT -> "Aired order (default)"
    AioTvdbSeasonType.OFFICIAL -> "Official order"
    AioTvdbSeasonType.DVD -> "DVD order"
    AioTvdbSeasonType.ABSOLUTE -> "Absolute order"
    AioTvdbSeasonType.ALTERNATE -> "Alternate order"
    AioTvdbSeasonType.REGIONAL -> "Regional order"
    AioTvdbSeasonType.ALTERNATE_TWO -> "Alternate order 2"
    AioTvdbSeasonType.ALTERNATE_DVD -> "Alternate DVD order"
}

private fun artLabel(source: AioArtSource): String = when (source) {
    AioArtSource.META -> "Meta provider"
    AioArtSource.TMDB -> "TMDB"
    AioArtSource.TVDB -> "TVDB"
    AioArtSource.FANART -> "Fanart.tv"
    AioArtSource.IMDB -> "IMDb"
    AioArtSource.MAL -> "MyAnimeList"
    AioArtSource.ANILIST -> "AniList"
    AioArtSource.KITSU -> "Kitsu"
}

private fun listSourceLabel(source: AioListSource): String = when (source) {
    AioListSource.MDBLIST -> "MDBList"
    AioListSource.TMDB -> "TMDB"
    AioListSource.TRAKT -> "Trakt"
    AioListSource.LETTERBOXD -> "Letterboxd"
}
