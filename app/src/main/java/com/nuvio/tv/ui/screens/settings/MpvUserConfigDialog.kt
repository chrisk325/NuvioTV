@file:OptIn(ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.screens.settings

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Border
import com.nuvio.tv.ui.components.tv.Button
import androidx.tv.material3.ButtonDefaults
import com.nuvio.tv.ui.components.tv.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.theme.NuvioTheme

/** Free-form mpv.conf lines, applied by the mpv player after its own options. */
@Composable
internal fun MpvUserConfigDialog(
    config: String,
    onSave: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var draft by remember(config) { mutableStateOf(config) }
    var isInputFocused by remember { mutableStateOf(false) }
    val inputFocusRequester = remember { FocusRequester() }
    val fieldShape = RoundedCornerShape(10.dp)
    val buttonColors = ButtonDefaults.colors(
        containerColor = NuvioTheme.colors.BackgroundElevated,
        contentColor = NuvioTheme.colors.TextPrimary,
        focusedContainerColor = NuvioTheme.colors.FocusBackground,
        focusedContentColor = NuvioTheme.colors.Primary
    )

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.playback_mpv_user_config_title),
        subtitle = stringResource(R.string.playback_mpv_user_config_hint),
        width = 700.dp,
        suppressFirstKeyUp = false
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md)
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
                        shape = fieldShape
                    ),
                    focusedBorder = Border(
                        border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                        shape = fieldShape
                    )
                ),
                shape = CardDefaults.shape(fieldShape),
                scale = CardDefaults.scale(focusedScale = 1f)
            ) {
                Box(modifier = Modifier.padding(horizontal = 14.dp, vertical = NuvioTheme.spacing.md)) {
                    BasicTextField(
                        value = draft,
                        onValueChange = { draft = it },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 140.dp, max = 260.dp)
                            .focusRequester(inputFocusRequester),
                        singleLine = false,
                        minLines = 6,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii),
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            color = NuvioTheme.colors.TextPrimary,
                            fontFamily = FontFamily.Monospace
                        ),
                        cursorBrush = SolidColor(if (isInputFocused) NuvioTheme.colors.Primary else Color.Transparent),
                        decorationBox = { innerTextField ->
                            if (draft.isEmpty()) {
                                Text(
                                    text = "deband=yes\nscale=ewa_lanczossharp",
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFamily = FontFamily.Monospace),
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
                    colors = buttonColors,
                    shape = ButtonDefaults.shape(fieldShape)
                ) {
                    Text(stringResource(R.string.action_cancel))
                }
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
                Button(
                    onClick = { draft = "" },
                    colors = buttonColors,
                    shape = ButtonDefaults.shape(fieldShape)
                ) {
                    Text(stringResource(R.string.action_none))
                }
                Spacer(modifier = Modifier.width(NuvioTheme.spacing.sm))
                Button(
                    onClick = { onSave(draft) },
                    colors = buttonColors,
                    shape = ButtonDefaults.shape(fieldShape)
                ) {
                    Text(stringResource(R.string.action_save))
                }
            }
        }
    }
}
