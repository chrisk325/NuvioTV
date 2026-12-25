package com.nuvio.tv.ui.components.posteroptions

import com.nuvio.tv.ui.components.menuArtwork
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Divider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.components.tv.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingMembershipRemovalImpact
import com.nuvio.tv.core.tracking.TrackingMembershipRemovalConfirmation
import com.nuvio.tv.core.tracking.localLibraryStatusTabs
import com.nuvio.tv.core.tracking.providerId
import com.nuvio.tv.core.tracking.supportsMembershipFor
import com.nuvio.tv.domain.model.LibraryListTab
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.domain.model.localizedMembershipTitle
import com.nuvio.tv.domain.model.localizedTitle
import com.nuvio.tv.core.tracking.TrackingProviderId
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.semantics.selected
import com.nuvio.tv.domain.model.LibrarySourceMode
import com.nuvio.tv.ui.components.NuvioDialog

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterOptionsDialog(
    title: String,
    isInLibrary: Boolean,
    isLibraryPending: Boolean,
    showManageLists: Boolean,
    isWatched: Boolean,
    isWatchedPending: Boolean,
    onDismiss: () -> Unit,
    onDetails: () -> Unit,
    onToggleLibrary: () -> Unit,
    onToggleWatched: () -> Unit,
    extraOptions: @Composable () -> Unit = {},
    /** Opens the list picker: the Nuvio library's statuses and any connected tracker's lists. */
    onManageLists: () -> Unit = {},
    onPlay: (() -> Unit)? = null,
    /** The poster a held card shows enlarged. */
    artwork: String? = null
) {
    if (com.nuvio.tv.ui.theme.LocalCinemaStyle.current) {
        com.nuvio.tv.ui.components.CinemaPosterMenu(
            title = title,
            onPlay = onPlay,
            isInLibrary = isInLibrary,
            isLibraryPending = isLibraryPending,
            showManageLists = showManageLists,
            isWatched = isWatched,
            isWatchedPending = isWatchedPending,
            onDismiss = onDismiss,
            onDetails = onDetails,
            onToggleLibrary = onToggleLibrary,
            onToggleWatched = onToggleWatched,
            onManageLists = onManageLists,
            artwork = artwork
        )
        return
    }
    val primaryFocusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        primaryFocusRequester.requestFocus()
    }

    NuvioDialog(
        menuBounce = true,
        onDismiss = onDismiss,
        title = title,
        subtitle = stringResource(R.string.home_poster_dialog_subtitle)
    ) {
        Button(
            onClick = onDetails,
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(primaryFocusRequester),
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextPrimary
            )
        ) {
            Text(stringResource(R.string.cw_action_go_to_details))
        }

        Button(
            onClick = onToggleLibrary,
            enabled = !isLibraryPending,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextPrimary
            )
        ) {
            Text(
                if (isInLibrary) {
                    stringResource(R.string.hero_remove_from_library)
                } else {
                    stringResource(R.string.hero_add_to_library)
                }
            )
        }

        if (showManageLists) {
            Button(
                onClick = onManageLists,
                modifier = Modifier.fillMaxWidth(),
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.library_manage_lists))
            }
        }

        Button(
            onClick = onToggleWatched,
            enabled = !isWatchedPending,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextPrimary
            )
        ) {
            Text(
                if (isWatched) {
                    stringResource(R.string.hero_mark_unwatched)
                } else {
                    stringResource(R.string.hero_mark_watched)
                }
            )
        }

        extraOptions()
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PosterListPickerDialog(
    title: String,
    tabs: List<LibraryListTab>,
    membership: Map<String, Boolean>,
    isPending: Boolean,
    error: String?,
    onToggle: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    /** The library source in use; its lists are focused first. Null for the Nuvio library. */
    preferredProviderId: String? = null
) {
    val primaryFocusRequester = remember { FocusRequester() }
    // Lists grouped by where they live (the Nuvio library first), each under its own heading
    // when more than one source is shown.
    val sources = remember(tabs) {
        tabs.filter { it.isMembershipDestination }.groupBy { it.trackingProviderId }.toList()
    }
    val showSourceTitles = sources.size > 1
    val preferredSource = sources.firstOrNull { (providerId, _) -> providerId == preferredProviderId }
        ?: sources.firstOrNull()
    val focusedKey = preferredSource?.second?.firstOrNull()?.key
    val preferredIndex = remember(sources, preferredProviderId) {
        val sourceIndex = preferredSource?.let { source -> sources.indexOf(source) } ?: -1
        if (!showSourceTitles || sourceIndex <= 0) {
            0
        } else {
            sources.take(sourceIndex).sumOf { (_, sourceTabs) -> sourceTabs.size + 1 }
        }
    }
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = preferredIndex)

    LaunchedEffect(Unit) {
        runCatching { primaryFocusRequester.requestFocus() }
    }

    NuvioDialog(
        onDismiss = onDismiss,
        title = title,
        subtitle = stringResource(R.string.detail_lists_subtitle),
        width = 500.dp
    ) {
        if (!error.isNullOrBlank()) {
            Text(
                text = error,
                style = MaterialTheme.typography.bodyMedium,
                color = Color(0xFFFFB6B6)
            )
        }

        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 300.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            sources.forEach { (providerId, sourceTabs) ->
                if (showSourceTitles) {
                    item(key = "source:${providerId ?: "nuvio"}") {
                        Text(
                            text = trackingSourceTitle(providerId),
                            style = MaterialTheme.typography.labelLarge,
                            color = NuvioTheme.colors.TextSecondary,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                    }
                }
                items(sourceTabs, key = { it.key }) { tab ->
                    val selected = membership[tab.key] == true
                    val isChoice = tab.selectionGroup != null
                    Button(
                        onClick = { onToggle(tab.key) },
                        enabled = !isPending,
                        modifier = (if (tab.key == focusedKey) {
                            Modifier
                                .fillMaxWidth()
                                .focusRequester(primaryFocusRequester)
                        } else {
                            Modifier.fillMaxWidth()
                        }).semantics {
                            if (isChoice) {
                                role = Role.RadioButton
                                this.selected = selected
                            } else {
                                role = Role.Checkbox
                                toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
                            }
                        },
                        colors = ButtonDefaults.colors(
                            containerColor = NuvioTheme.colors.BackgroundCard,
                            contentColor = NuvioTheme.colors.TextPrimary
                        )
                    ) {
                        Text(
                            text = if (showSourceTitles) tab.localizedTitle() else tab.localizedMembershipTitle(),
                            modifier = Modifier.weight(1f),
                            fontWeight = if (selected) FontWeight.SemiBold else null,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        if (selected) {
                            Icon(
                                imageVector = Icons.Default.Check,
                                contentDescription = null,
                                modifier = Modifier
                                    .padding(start = 12.dp)
                                    .size(20.dp)
                            )
                        }
                    }
                }
            }
        }

        Divider(color = NuvioTheme.colors.Border, thickness = NuvioTheme.spacing.hairline)

        Box(modifier = Modifier.fillMaxWidth(), contentAlignment = Alignment.CenterEnd) {
            Button(
                onClick = onSave,
                enabled = !isPending,
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(if (isPending) stringResource(R.string.action_saving) else stringResource(R.string.action_save))
            }
        }
    }
}

@Composable
fun PosterOptionsHost(
    state: PosterOptionsState,
    controller: PosterOptionsController,
    onNavigateToDetail: (id: String, type: String, addonBaseUrl: String) -> Unit
) {
    val target = state.target
    if (target != null) {
        val isSeries = isSeriesLikeType(target.apiType)
        val playPoster = com.nuvio.tv.ui.components.LocalPlayPoster.current
        PosterOptionsDialog(
            title = target.name,
            artwork = target.menuArtwork(),
            onPlay = playPoster?.let { play ->
                {
                    controller.dismiss()
                    play(target, state.addonBaseUrl)
                }
            },
            isInLibrary = state.isInLibrary,
            isLibraryPending = state.isLibraryPending,
            showManageLists = true,
            isWatched = state.isWatched,
            isWatchedPending = state.isWatchedPending,
            onDismiss = { controller.dismiss() },
            onDetails = {
                onNavigateToDetail(target.id, target.apiType, state.addonBaseUrl)
                controller.dismiss()
            },
            onToggleLibrary = {
                controller.toggleLibrary()
                controller.dismiss()
            },
            onManageLists = { controller.openListPicker() },
            onToggleWatched = {
                if (isSeries) {
                    controller.toggleSeriesWatched()
                } else {
                    controller.toggleMovieWatched()
                }
                controller.dismiss()
            },
            extraOptions = {
                ServerFavoriteOption(
                    item = target,
                    aliases = listOf(state.originalItemId),
                    onSelected = { controller.dismiss() }
                )
            }
        )
    }

    if (state.listPickerActive) {
        val contentType = state.listPickerContentType.orEmpty()
        val destinationTabs = state.libraryListTabs.filter { tab ->
            tab.supportsMembershipFor(contentType)
        }
        PosterListPickerDialog(
            title = state.listPickerTitle.orEmpty(),
            tabs = localLibraryStatusTabs(contentType) + destinationTabs,
            preferredProviderId = state.librarySourceMode.providerId?.storageId,
            membership = state.listPickerMembership,
            isPending = state.listPickerPending,
            error = state.listPickerError,
            onToggle = { key -> controller.toggleListMembership(key) },
            onSave = { controller.saveListPicker() },
            onDismiss = { controller.dismissListPicker() }
        )
    }

    val confirmations = state.removalConfirmations
    if (confirmations.isNotEmpty()) {
        TrackingRemovalConfirmationDialog(
            itemTitle = state.listPickerTitle.orEmpty(),
            confirmations = confirmations,
            isPending = state.listPickerPending,
            onConfirm = controller::confirmDestructiveRemoval,
            onDismiss = controller::cancelDestructiveRemoval
        )
    }
}

@Composable
fun TrackingRemovalConfirmationDialog(
    itemTitle: String,
    confirmations: List<TrackingMembershipRemovalConfirmation>,
    isPending: Boolean,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val providers = confirmations.joinToString { confirmation ->
        confirmation.providerId.storageId.replaceFirstChar(Char::uppercase)
    }
    val impacts = confirmations.flatMapTo(linkedSetOf()) { confirmation -> confirmation.impacts }
    val impact = when (impacts) {
        setOf(TrackingMembershipRemovalImpact.WATCHED_HISTORY) ->
            stringResource(R.string.tracking_removal_impact_history)
        setOf(TrackingMembershipRemovalImpact.RATING) ->
            stringResource(R.string.tracking_removal_impact_rating)
        else -> stringResource(R.string.tracking_removal_impact_history_rating)
    }
    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.tracking_removal_title, providers),
        subtitle = stringResource(R.string.tracking_removal_message, itemTitle, providers, impact),
        width = 560.dp,
        suppressFirstKeyUp = false
    ) {
        Button(
            onClick = onConfirm,
            enabled = !isPending,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(stringResource(R.string.action_remove_anyway))
        }
        Button(
            onClick = onDismiss,
            modifier = Modifier.fillMaxWidth(),
            colors = ButtonDefaults.colors(
                containerColor = NuvioTheme.colors.BackgroundCard,
                contentColor = NuvioTheme.colors.TextPrimary
            )
        ) {
            Text(stringResource(R.string.action_cancel))
        }
    }
}

@Composable
private fun trackingSourceTitle(providerId: String?): String =
    when (TrackingProviderId.fromStorage(providerId)) {
        TrackingProviderId.TRAKT -> stringResource(R.string.trakt_name)
        TrackingProviderId.SIMKL -> stringResource(R.string.simkl_name)
        TrackingProviderId.MDBLIST -> stringResource(R.string.mdblist_name)
        TrackingProviderId.ANILIST -> stringResource(R.string.anilist_name)
        null -> stringResource(R.string.trakt_library_source_nuvio)
    }
