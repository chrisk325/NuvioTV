@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import com.nuvio.tv.ui.screens.home.cinema.CinemaAvatarPicker
import com.nuvio.tv.ui.screens.home.cinema.LocalCinemaProfile
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.theme.NuvioTheme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import androidx.tv.material3.ExperimentalTvMaterial3Api
import com.nuvio.tv.R

@Composable
internal fun ProfileSettingsContent(
    onManageProfiles: () -> Unit,
    initialFocusRequester: FocusRequester? = null
) {
    // Null outside Cinema View, where there are no picture presets.
    val cinemaProfile = LocalCinemaProfile.current.takeIf { LocalCinemaStyle.current }
    var choosingPicture by remember { mutableStateOf(false) }
    if (choosingPicture && cinemaProfile != null) {
        CinemaAvatarPicker(profile = cinemaProfile, onDismiss = { choosingPicture = false })
    }
    Column(
        modifier = Modifier.fillMaxSize(),
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
    ) {
        SettingsDetailHeader(
            title = stringResource(R.string.profile_title),
            subtitle = stringResource(R.string.profile_subtitle)
        )
        SettingsGroupCard(modifier = Modifier.fillMaxWidth()) {
            SettingsActionRow(
                title = stringResource(R.string.profile_manage_button),
                subtitle = null,
                onClick = onManageProfiles,
                modifier = if (initialFocusRequester != null) {
                    Modifier.focusRequester(initialFocusRequester)
                } else {
                    Modifier
                }
            )
            if (cinemaProfile != null) {
                SettingsActionRow(
                    title = stringResource(R.string.avatar_picker_title),
                    subtitle = null,
                    onClick = { choosingPicture = true }
                )
            }
        }
    }
}
