package com.nuvio.tv.ui.components

import com.nuvio.tv.ui.glass.glassPanel
import com.nuvio.tv.ui.glass.rememberGlassSnapshot
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.contentTextDirection

import android.os.SystemClock
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.ui.screens.ambient.AmbientDialogEffect
import com.nuvio.tv.ui.v2.components.GlassRole
import com.nuvio.tv.ui.v2.components.nuvioGlass

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun NuvioDialog(
    onDismiss: () -> Unit,
    title: String,
    subtitle: String? = null,
    width: Dp = 520.dp,
    titleTextAlign: TextAlign = TextAlign.Start,
    suppressFirstKeyUp: Boolean = true,
    usePlatformDefaultWidth: Boolean = true,
    containerBrush: Brush? = null,
    containerBorderColor: Color? = null,
    containerBorderWidth: Dp = NuvioTheme.spacing.hairline,
    containerCornerRadius: Dp = NuvioTheme.radii.xl,
    contentPadding: Dp = NuvioTheme.spacing.xl,
    contentSpacing: Dp = NuvioTheme.spacing.lg,
    /** For dialogs that are menus or pickers: open with the bounce of a pop-up menu. */
    menuBounce: Boolean = false,
    backgroundContent: @Composable BoxScope.() -> Unit = {},
    content: @Composable ColumnScope.() -> Unit
) {
    var isReady by remember { mutableStateOf(!suppressFirstKeyUp) }
    val maxDialogHeight = (LocalConfiguration.current.screenHeightDp.dp - NuvioTheme.spacing.xxxl).coerceAtLeast(320.dp)
    val cinema = com.nuvio.tv.ui.theme.LocalCinemaStyle.current
    val containerShape = RoundedCornerShape(
        if (cinema) com.nuvio.tv.ui.theme.CinemaTokens.PanelRadius else containerCornerRadius
    )
    val v2 = com.nuvio.tv.ui.v2.appearance.LocalV2Appearance.current != null
    // Blurred glass in every layout, except where a dialog brings a background of its own.
    val glassy = cinema || (!v2 && containerBrush == null)
    val glass = rememberGlassSnapshot(active = glassy)
    val backgroundModifier = if (glassy) {
        Modifier.glassPanel(glass, containerShape)
    } else if (containerBrush == null) {
        // Nuvio V2: dialogs use the modal glass material of the selected visual style.
        Modifier.nuvioGlass(GlassRole.MODAL, shape = containerShape)
    } else {
        Modifier.background(containerBrush, containerShape)
    }

    NuvioDialogWindow(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = usePlatformDefaultWidth)
    ) {
        AmbientDialogEffect(onDismiss)
        // A dialog is its own window: the page backdrop cannot be sampled from here.
        // It also covers the settings picture, so its rows keep their own descriptions.
        androidx.compose.runtime.CompositionLocalProvider(
            com.nuvio.tv.ui.v2.components.LocalGlassBackdrop provides null,
            com.nuvio.tv.ui.screens.settings.LocalSettingsHelp provides null
        ) {
        Box(
            modifier = Modifier
                // The window is only as large as its content, so the bounce needs room inside it.
                .then(if (menuBounce) Modifier.padding(MenuDialogRoom) else Modifier)
                .width(width)
                .heightIn(max = maxDialogHeight)
                .then(if (menuBounce) Modifier.menuPopIn() else Modifier.cinemaPopIn())
                .then(if (glassy) Modifier else Modifier.clip(containerShape))
                .then(backgroundModifier)
                .then(
                    if (cinema || containerBorderColor == null && (v2 || glassy)) {
                        Modifier
                    } else {
                        Modifier.border(
                            containerBorderWidth,
                            containerBorderColor ?: NuvioTheme.colors.Border,
                            containerShape
                        )
                    }
                )
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    if (isSelectKey(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0) {
                            isReady = true
                        }
                        if (!isReady) {
                            return@onPreviewKeyEvent true
                        }
                    }
                    false
                }
        ) {
            backgroundContent()
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(contentPadding),
                verticalArrangement = Arrangement.spacedBy(contentSpacing)
            ) {
                if (title.isNotBlank()) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge.copy(
                            textDirection = title.contentTextDirection()
                        ),
                        color = NuvioTheme.colors.TextPrimary,
                        modifier = Modifier.fillMaxWidth(),
                        textAlign = titleTextAlign,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                if (subtitle != null) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodyMedium,
                        color = NuvioTheme.colors.TextSecondary
                    )
                }

                content()
            }
        }
        }
    }
}

private val MenuDialogRoom = 20.dp

@Composable
internal fun NuvioDialogWindow(
    onDismissRequest: () -> Unit,
    properties: DialogProperties = DialogProperties(),
    content: @Composable () -> Unit
) {
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        // A window of its own: the artwork of the page beneath cannot be sampled from here.
        CompositionLocalProvider(LocalArtworkPage provides null, LocalAmbientPage provides false) { CinemaMenuScroll(content = content) }
    }
}

@Composable
internal fun menuInk(focused: Boolean): Color =
    if (!focused) NuvioTheme.colors.TextPrimary
    else if (com.nuvio.tv.ui.theme.LocalCinemaStyle.current) com.nuvio.tv.ui.theme.CinemaTokens.TextOnLight
    else NuvioTheme.colors.OnSecondary

@Composable
internal fun menuFill(focused: Boolean, selected: Boolean = false): Color {
    val cinema = com.nuvio.tv.ui.theme.LocalCinemaStyle.current
    return when {
        focused -> if (cinema) com.nuvio.tv.ui.theme.CinemaTokens.GlassFocused else NuvioTheme.colors.Secondary
        selected -> if (cinema) com.nuvio.tv.ui.theme.CinemaTokens.GlassFillStrong else NuvioTheme.colors.FocusBackground
        else -> Color.Transparent
    }
}

/** The popup window owns its blur. Capture the activity, never the menu's own text. */
@Composable
internal fun NuvioDropdownMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    offset: androidx.compose.ui.unit.DpOffset = androidx.compose.ui.unit.DpOffset.Zero,
    content: @Composable ColumnScope.() -> Unit
) {
    val cinema = com.nuvio.tv.ui.theme.LocalCinemaStyle.current
    val corner = if (cinema) com.nuvio.tv.ui.theme.CinemaTokens.PanelRadius else 14.dp
    CinemaMenuScroll(beneath = true) {
        MenuPopup(expanded = expanded, onDismissRequest = onDismissRequest, offset = offset) { growth ->
            // Taken here, so that it lasts until the menu has finished closing.
            val glass = rememberGlassSnapshot(true)
            Column(
                modifier = modifier
                    .glassMenuPanel(glass, corner, growth)
                    // As wide as the longest row, so that rows can fill the width.
                    .width(IntrinsicSize.Max)
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 8.dp),
                content = content
            )
        }
    }
}

private fun isSelectKey(keyCode: Int): Boolean {
    return keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
}
