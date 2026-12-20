package com.nuvio.tv.ui.screens.home.cinema

import androidx.compose.animation.core.animateFloatAsState
import com.nuvio.tv.ui.components.cinemaVirtualFocus
import com.nuvio.tv.ui.components.cinemaFocusShape
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.AvatarPresets
import com.nuvio.tv.ui.components.NuvioDialog
import com.nuvio.tv.ui.components.ProfileAvatarCircle
import com.nuvio.tv.ui.components.glass
import com.nuvio.tv.ui.theme.CinemaTokens

private const val COLUMNS = 7

/** Pick a picture for the active profile, or go on to the profile screen. */
@Composable
internal fun CinemaAvatarPicker(profile: CinemaProfile, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val presets = remember(context) { AvatarPresets.catalog(context) }
    val initialLabel = stringResource(R.string.avatar_preset_initial)
    val defaultLabel = stringResource(R.string.sidebar_default_photo)
    data class Choice(val id: String?, val displayName: String, val imageUrl: String?)
    val choices = buildList {
        add(Choice(null, defaultLabel, profile.defaultImage))
        if (profile.defaultImage != null || profile.avatarId == "initial") {
            add(Choice("initial", initialLabel, null))
        }
        presets.forEach { add(Choice(it.id, it.displayName, it.imageUrl)) }
    }
    val selectedIndex = choices.indexOfFirst { it.id == profile.avatarId }
    val entryIndex = selectedIndex.coerceAtLeast(0)
    val entry = remember { FocusRequester() }
    LaunchedEffect(Unit) { runCatching { entry.requestFocus() } }

    NuvioDialog(
        onDismiss = onDismiss,
        title = stringResource(R.string.avatar_picker_title),
        width = 640.dp,
        usePlatformDefaultWidth = false
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(18.dp)) {
            choices.chunked(COLUMNS).forEachIndexed { rowIndex, row ->
                Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                    row.forEachIndexed { column, choice ->
                        val index = rowIndex * COLUMNS + column
                        PresetCircle(
                            label = choice.displayName,
                            profile = profile,
                            imageUrl = choice.imageUrl,
                            selected = index == selectedIndex,
                            modifier = if (index == entryIndex) Modifier.focusRequester(entry) else Modifier,
                            onClick = {
                                profile.onChooseAvatar(choice.id)
                                onDismiss()
                            }
                        )
                    }
                }
            }
        }
        SwitchProfileButton {
            onDismiss()
            profile.onSwitch()
        }
    }
}

@Composable
private fun PresetCircle(
    label: String,
    profile: CinemaProfile,
    imageUrl: String?,
    selected: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val lift = animateFloatAsState(if (focused) 1f else 0f, CinemaTokens.focusSpring, label = "presetLift")
    ProfileAvatarCircle(
        name = profile.name,
        colorHex = profile.colorHex,
        size = 66.dp,
        avatarImageUrl = imageUrl,
        imageCrossfade = false,
        modifier = modifier
            .semantics {
                contentDescription = label
                this.selected = selected
            }
            .onFocusChanged { focused = it.isFocused }
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .graphicsLayer {
                val scale = 1f + 0.16f * lift.value
                scaleX = scale
                scaleY = scale
                shadowElevation = 14.dp.toPx() * lift.value.coerceIn(0f, 1f)
                shape = CircleShape
            }
            // The lift scale comes after the clickable, so the outline is told from inside it.
            .cinemaVirtualFocus(focused, CircleShape)
            .drawWithContent {
                drawContent()
                val ring = if (selected) 1f else lift.value.coerceIn(0f, 1f)
                if (ring > 0f) {
                    val width = 3.dp.toPx()
                    drawCircle(
                        color = Color.White.copy(alpha = ring),
                        radius = (size.minDimension - width) / 2f,
                        style = Stroke(width)
                    )
                }
            }
    )
}

@Composable
private fun SwitchProfileButton(onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val fill = animateFloatAsState(if (focused) 1f else 0f, tween(160), label = "switchProfileFill")
    val scale = animateFloatAsState(
        if (focused) CinemaTokens.BUTTON_FOCUS_SCALE else 1f,
        CinemaTokens.focusSpring,
        label = "switchProfileScale"
    )
    Box(
        modifier = Modifier
            .graphicsLayer {
                scaleX = scale.value
                scaleY = scale.value
            }
            .onFocusChanged { focused = it.isFocused }
            .cinemaFocusShape(RoundedCornerShape(CinemaTokens.PillRadius))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                role = Role.Button,
                onClick = onClick
            )
            .glass(RoundedCornerShape(CinemaTokens.PillRadius), focusAmount = { fill.value })
            .padding(horizontal = 24.dp, vertical = 12.dp)
    ) {
        Text(
            text = stringResource(R.string.cinema_switch_profile),
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.SemiBold),
            color = if (focused) CinemaTokens.TextOnLight else CinemaTokens.TextPrimary
        )
    }
}
