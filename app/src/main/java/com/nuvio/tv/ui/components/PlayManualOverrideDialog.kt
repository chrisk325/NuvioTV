package com.nuvio.tv.ui.components

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.res.stringResource
import com.nuvio.tv.ui.components.tv.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.theme.NuvioTheme

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun PlayManualOverrideDialog(
    title: String,
    subtitle: String?,
    onDismiss: () -> Unit,
    showPlayManually: Boolean = true,
    onPlayManually: () -> Unit,
    showStartFromBeginning: Boolean = false,
    onStartFromBeginning: () -> Unit = {}
) {
    // Cinema mode: the glass pop-up menu a held poster opens.
    if (com.nuvio.tv.ui.theme.LocalCinemaStyle.current) {
        val manualLabel = stringResource(R.string.play_manually)
        val restartLabel = stringResource(R.string.cw_action_start_from_beginning)
        CinemaContextMenu(
            title = listOfNotNull(title, subtitle).filter { it.isNotBlank() }.joinToString(" · "),
            items = buildList {
                if (showPlayManually) add(CinemaMenuItem(manualLabel, com.nuvio.tv.ui.theme.CinemaGlyphs.Play, onClick = onPlayManually))
                if (showStartFromBeginning) add(CinemaMenuItem(restartLabel, com.nuvio.tv.ui.theme.CinemaGlyphs.Replay, onClick = onStartFromBeginning))
            },
            onDismiss = onDismiss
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
        subtitle = subtitle
    ) {
        if (showPlayManually) {
            Button(
                onClick = onPlayManually,
                modifier = Modifier
                    .fillMaxWidth()
                    .focusRequester(primaryFocusRequester),
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.play_manually))
            }
        }

        if (showStartFromBeginning) {
            Button(
                onClick = onStartFromBeginning,
                modifier = Modifier
                    .fillMaxWidth()
                    .then(if (!showPlayManually) Modifier.focusRequester(primaryFocusRequester) else Modifier),
                colors = ButtonDefaults.colors(
                    containerColor = NuvioTheme.colors.BackgroundCard,
                    contentColor = NuvioTheme.colors.TextPrimary
                )
            ) {
                Text(stringResource(R.string.cw_action_start_from_beginning))
            }
        }
    }
}
