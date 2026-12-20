package com.nuvio.tv.ui.components

import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.screens.ambient.AmbientDialogEffect
import android.view.KeyEvent as AndroidKeyEvent
import android.view.WindowManager
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Info
import androidx.compose.runtime.Composable
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.nuvio.tv.ui.components.NuvioDialogWindow
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.contentTextDirection
import java.lang.ref.WeakReference

/** Starts playback of a catalog title from any screen. Null where nothing can be played. */
val LocalPlayPoster = staticCompositionLocalOf<((MetaPreview, String) -> Unit)?> { null }

/** The card that had focus last, which is the one a long press opened the menu for. */
internal object CinemaMenuAnchor {
    interface Card {
        val hasFocus: Boolean
        fun windowBounds(): Rect?
        fun pulse()
    }

    private var card: WeakReference<Card>? = null

    /** The left edge of the focused card, so a row title knows when the raised card reaches it. */
    val focusedLeft = androidx.compose.runtime.mutableFloatStateOf(0f)

    fun set(value: Card) {
        card = WeakReference(value)
        value.windowBounds()?.let { focusedLeft.floatValue = it.left }
    }

    fun clear(value: Card) {
        if (card?.get() === value) card = null
    }

    fun current(): Card? = card?.get()
}

@Immutable
class CinemaMenuItem(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    val onClick: () -> Unit
)

internal object CinemaMenuIcons {
    val Play = CinemaGlyphs.Play
    val Details = CinemaGlyphs.Info
    val Add = CinemaGlyphs.Plus
    val Added = CinemaGlyphs.Tick
    val Remove = CinemaGlyphs.Close
    val Restart = CinemaGlyphs.Replay
}

private val MenuWidth = 292.dp
private val MenuGap = 18.dp
private val ScreenEdge = 28.dp

/**
 * The menu a held Select opens. It grows out of the card it belongs to, over a dimmed screen. It is
 * its own window, so focus cannot leave it and Back closes it.
 */
@Composable
fun CinemaContextMenu(
    title: String,
    items: List<CinemaMenuItem>,
    onDismiss: () -> Unit
) {
    val anchor = remember { CinemaMenuAnchor.current()?.windowBounds() }
    val glass = rememberGlassSnapshot(active = true)
    LaunchedEffect(Unit) { CinemaMenuAnchor.current()?.pulse() }

    NuvioDialogWindow(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            // The scrim below fades in with the menu; the system one would appear in one step.
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(0)
        }
        AmbientDialogEffect(onDismiss)

        val scale = remember { Animatable(0.82f) }
        val fade = remember { Animatable(0f) }
        LaunchedEffect(Unit) { scale.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 620f)) }
        LaunchedEffect(Unit) { fade.animateTo(1f, CinemaTokens.libraryFade) }
        val firstItem = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { firstItem.requestFocus() } }

        // The Select that opened the menu is still held down, so ignore it until it is pressed again.
        var ready by remember { mutableStateOf(false) }
        var origin by remember { mutableStateOf(TransformOrigin.Center) }

        Box(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind { drawRect(Color.Black, alpha = 0.45f * fade.value) }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    val select = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
                        native.keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
                        native.keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
                    if (select && native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0) {
                        ready = true
                    }
                    select && !ready
                }
        ) {
            Column(
                modifier = Modifier
                    .layout { measurable, constraints ->
                        val edge = ScreenEdge.roundToPx()
                        val gap = MenuGap.roundToPx()
                        val width = MenuWidth.roundToPx()
                        val screenWidth = constraints.maxWidth
                        val screenHeight = constraints.maxHeight
                        val menu = measurable.measure(
                            Constraints(
                                minWidth = width,
                                maxWidth = width,
                                maxHeight = (screenHeight - edge * 2).coerceAtLeast(0)
                            )
                        )
                        val rightOfCard = anchor == null || anchor.right + gap + width + edge <= screenWidth
                        val x = when {
                            anchor == null -> (screenWidth - width) / 2
                            rightOfCard -> anchor.right.toInt() + gap
                            else -> anchor.left.toInt() - gap - width
                        }.coerceIn(edge, (screenWidth - edge - width).coerceAtLeast(edge))
                        val centre = anchor?.center?.y ?: (screenHeight / 2f)
                        val y = (centre - menu.height / 2f).toInt()
                            .coerceIn(edge, (screenHeight - edge - menu.height).coerceAtLeast(edge))
                        origin = if (anchor == null) {
                            TransformOrigin.Center
                        } else {
                            TransformOrigin(
                                if (rightOfCard) 0f else 1f,
                                ((centre - y) / menu.height.coerceAtLeast(1)).coerceIn(0f, 1f)
                            )
                        }
                        layout(screenWidth, screenHeight) { menu.place(x, y) }
                    }
                    .graphicsLayer {
                        alpha = fade.value
                        scaleX = scale.value
                        scaleY = scale.value
                        transformOrigin = origin
                    }
                    .glassPanel(glass, RoundedCornerShape(24.dp))
                    .padding(10.dp)
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.labelLarge.copy(textDirection = title.contentTextDirection()),
                    color = CinemaTokens.TextSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 14.dp, end = 14.dp, top = 6.dp, bottom = 8.dp)
                )
                val firstEnabled = items.indexOfFirst { it.enabled }
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    items.forEachIndexed { index, item ->
                        MenuRow(item, if (index == firstEnabled) Modifier.focusRequester(firstItem) else Modifier)
                    }
                }
            }
        }
    }
}

@Composable
private fun MenuRow(item: CinemaMenuItem, modifier: Modifier) {
    var focused by remember { mutableStateOf(false) }
    val fill = animateFloatAsState(if (focused) 1f else 0f, CinemaTokens.menuFocus(focused), label = "menuRowFill")
    val tint by animateColorAsState(
        when {
            focused -> CinemaTokens.TextOnLight
            item.enabled -> CinemaTokens.TextPrimary
            else -> CinemaTokens.TextSecondary
        },
        tween(if (focused) 75 else 150, easing = if (focused) CinemaTokens.easeIn else CinemaTokens.easeOut),
        label = "menuRowTint"
    )
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(46.dp)
            .graphicsLayer { val g = 1f + (4.dp.toPx() / size.width) * fill.value; scaleX = g; scaleY = g }
            .clip(RoundedCornerShape(23.dp))
            .drawBehind { if (fill.value > 0f) drawRect(CinemaTokens.GlassFocused, alpha = fill.value) }
            .onFocusChanged { focused = it.isFocused }
            .cinemaFocusShape(RoundedCornerShape(23.dp))
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = item.enabled,
                role = Role.Button,
                onClick = item.onClick
            )
            .padding(horizontal = 14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = item.label,
            style = MaterialTheme.typography.titleMedium.copy(fontWeight = FontWeight.Medium),
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        Icon(item.icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
    }
}

/** The long-press menu of a catalog poster. */
@Composable
internal fun CinemaPosterMenu(
    title: String,
    onPlay: (() -> Unit)?,
    isInLibrary: Boolean,
    isLibraryPending: Boolean,
    showManageLists: Boolean,
    isWatched: Boolean,
    isWatchedPending: Boolean,
    onDismiss: () -> Unit,
    onDetails: () -> Unit,
    onToggleLibrary: () -> Unit,
    onToggleWatched: () -> Unit,
    onManageLists: (() -> Unit)? = null
) {
    val play = stringResource(R.string.hero_play)
    val details = stringResource(R.string.cw_action_go_to_details)
    val library = stringResource(
        if (isInLibrary) R.string.hero_remove_from_library else R.string.hero_add_to_library
    )
    val manageLists = stringResource(R.string.library_manage_lists)
    val watched = stringResource(if (isWatched) R.string.hero_mark_unwatched else R.string.hero_mark_watched)
    CinemaContextMenu(
        title = title,
        onDismiss = onDismiss,
        items = buildList {
            if (onPlay != null) add(CinemaMenuItem(play, CinemaMenuIcons.Play, onClick = onPlay))
            add(CinemaMenuItem(details, CinemaMenuIcons.Details, onClick = onDetails))
            add(
                CinemaMenuItem(
                    label = library,
                    icon = if (isInLibrary) CinemaMenuIcons.Remove else CinemaMenuIcons.Add,
                    enabled = !isLibraryPending,
                    onClick = onToggleLibrary
                )
            )
            if (showManageLists && onManageLists != null) {
                add(CinemaMenuItem(manageLists, CinemaMenuIcons.Details, onClick = onManageLists))
            }
            add(
                CinemaMenuItem(
                    label = watched,
                    icon = if (isWatched) CinemaMenuIcons.Remove else CinemaMenuIcons.Added,
                    enabled = !isWatchedPending,
                    onClick = onToggleWatched
                )
            )
        }
    )
}
