package com.nuvio.tv.ui.components

import kotlinx.coroutines.launch
import kotlinx.coroutines.delay
import kotlinx.coroutines.coroutineScope
import kotlin.math.roundToInt
import com.nuvio.tv.domain.model.PosterShape
import coil3.request.crossfade
import coil3.request.ImageRequest
import coil3.compose.AsyncImage
import androidx.compose.ui.util.lerp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.geometry.Size
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.background
import androidx.compose.foundation.Image
import android.view.View
import android.os.Build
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
        /** The corner radius it is drawn with, in pixels. */
        fun cornerRadius(): Float
        /** The root view of the window it is in. */
        val root: View?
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

    // Focused elements that are not cards: buttons, tabs, avatars. Those of a dialog come and go on
    // top of the one that keeps the focus in the page beneath, so the last one alive is wanted.
    private val surfaces = ArrayList<WeakReference<Card>>()

    fun addSurface(value: Card) {
        removeSurface(value)
        surfaces += WeakReference(value)
    }

    fun removeSurface(value: Card) {
        surfaces.removeAll { it.get().let { surface -> surface == null || surface === value } }
    }

    /** The element that has focus right now, card or not: the one a held Select belongs to. */
    fun held(): Card? = current()?.takeIf { it.hasFocus }
        ?: surfaces.lastOrNull { it.get()?.let { surface -> surface.hasFocus && surface.windowBounds() != null } == true }?.get()
}

@Immutable
class CinemaMenuItem(
    val label: String,
    val icon: ImageVector,
    val enabled: Boolean = true,
    /** Sets this item and those after it apart from the ones above. */
    val startsGroup: Boolean = false,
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
 * The menu a held Select opens. The held card grows where it stands, over a blurred and dimmed
 * still of the screen, and the menu opens on the side of it that has room. It is its own window, so
 * focus cannot leave it and Back closes it.
 *
 * [artwork] is the picture of a plain poster card, loaded again at the size the card grows to. Every
 * other card is shown from what was on screen.
 */
@Composable
fun CinemaContextMenu(
    title: String,
    items: List<CinemaMenuItem>,
    onDismiss: () -> Unit,
    artwork: String? = null
) {
    val activity = LocalContext.current.findActivity()
    val held = remember {
        // A card inside another dialog is not in the activity's window, so it cannot be copied from it.
        CinemaMenuAnchor.held()?.takeIf { it.root != null && it.root === activity?.window?.peekDecorView() }
    }
    val border = with(LocalDensity.current) { CinemaFocusBorderWidth.toPx() }
    val anchor = remember {
        val bounds = (held ?: CinemaMenuAnchor.current())?.windowBounds()?.takeUnless { it.isEmpty }
        // Leaves the focus border behind: the menu has the focus now.
        if (held == null) bounds else bounds?.deflate(border)?.takeIf { it.width > 1f && it.height > 1f }
    }
    val poster = artwork?.takeIf { !it.isBlank() && anchor != null && anchor.height > anchor.width * 1.2f }
    val lifts = held != null && anchor != null && (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O || poster != null)
    val corner = remember { if (held == null) 0f else (held.cornerRadius() - border).coerceAtLeast(0f) }
    val glass = rememberGlassSnapshot(active = true)
    var still by remember { mutableStateOf<ImageBitmap?>(null) }
    val grow = remember { Animatable(0f) }
    LaunchedEffect(Unit) {
        if (lifts && anchor != null && activity != null) {
            still = captureRegion(activity, anchor)
            // Only now, or the copy would catch the card mid-squeeze.
            held?.pulse()
            grow.animateTo(1f, CardGrowSpring)
        } else {
            CinemaMenuAnchor.current()?.pulse()
        }
    }

    // Back closes through the window, which is outside the content that animates the closing.
    val onBack = remember { arrayOf(onDismiss) }
    NuvioDialogWindow(
        onDismissRequest = { onBack[0]() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            // The scrim below fades in with the menu; the system one would appear in one step.
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(0)
        }
        AmbientDialogEffect(onDismiss)

        val scope = rememberCoroutineScope()
        val scale = remember { Animatable(0.82f) }
        val fade = remember { Animatable(0f) }
        LaunchedEffect(Unit) { scale.animateTo(1f, spring(dampingRatio = 0.78f, stiffness = 620f)) }
        LaunchedEffect(Unit) { fade.animateTo(1f, CinemaTokens.libraryFade) }
        val pageBlur = animateFloatAsState(if (glass.value != null) 1f else 0f, tween(160), label = "menuPageBlur")
        val firstItem = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { firstItem.requestFocus() } }

        // The Select that opened the menu is still held down, so ignore it until it is pressed again.
        var ready by remember { mutableStateOf(false) }
        var origin by remember { mutableStateOf(TransformOrigin.Center) }
        var closing by remember { mutableStateOf(false) }

        // Puts the card back before the menu goes, then does what was asked.
        fun close(action: () -> Unit) {
            if (closing) return
            closing = true
            scope.launch {
                coroutineScope {
                    launch { grow.animateTo(0f, CardReturn) }
                    launch { fade.animateTo(0f, CardReturn) }
                }
                action()
                // An action that keeps the menu open must not leave an invisible window with the focus.
                delay(400)
                closing = false
                launch { grow.animateTo(1f, CardGrowSpring) }
                fade.animateTo(1f, CinemaTokens.libraryFade)
            }
        }
        SideEffect { onBack[0] = { close(onDismiss) } }

        Layout(
            modifier = Modifier
                .fillMaxSize()
                .drawBehind {
                    val page = glass.value
                    if (page != null) {
                        drawImage(
                            image = page.image,
                            dstSize = IntSize(page.screenWidth, page.screenHeight),
                            alpha = fade.value * pageBlur.value,
                            filterQuality = FilterQuality.Low
                        )
                    }
                    drawRect(Color.Black, alpha = PageDim * fade.value)
                }
                .onPreviewKeyEvent { event ->
                    val native = event.nativeKeyEvent
                    val select = native.keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
                        native.keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
                        native.keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
                    if (select && native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0) {
                        ready = true
                    }
                    select && (!ready || closing)
                },
            content = {
                Column(
                    modifier = Modifier
                        .graphicsLayer {
                            alpha = fade.value
                            scaleX = scale.value
                            scaleY = scale.value
                            transformOrigin = origin
                        }
                        .glassPanel(glass, RoundedCornerShape(24.dp))
                        .padding(vertical = 10.dp)
                ) {
                    // The raised card says what the menu is for; without one the title has to.
                    if (!lifts) {
                        Text(
                            text = title,
                            style = MaterialTheme.typography.labelLarge.copy(textDirection = title.contentTextDirection()),
                            color = CinemaTokens.TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 6.dp, bottom = 8.dp)
                        )
                    }
                    val firstEnabled = items.indexOfFirst { it.enabled }
                    Column(Modifier.verticalScroll(rememberScrollState())) {
                        items.forEachIndexed { index, item ->
                            if (index > 0 && item.startsGroup) {
                                Spacer(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 6.dp)
                                        .height(6.dp)
                                        .background(GroupBand)
                                )
                            }
                            MenuRow(
                                item = item,
                                onClick = { close(item.onClick) },
                                modifier = if (index == firstEnabled) Modifier.focusRequester(firstItem) else Modifier
                            )
                        }
                    }
                }
                if (lifts) RaisedCard(still, poster, title)
            }
        ) { measurables, constraints ->
            val edge = ScreenEdge.toPx()
            val gap = MenuGap.toPx()
            val screen = Size(constraints.maxWidth.toFloat(), constraints.maxHeight.toFloat())
            val menu = measurables[0].measure(
                Constraints(
                    minWidth = MenuWidth.roundToPx(),
                    maxWidth = MenuWidth.roundToPx(),
                    maxHeight = (constraints.maxHeight - ScreenEdge.roundToPx() * 2).coerceAtLeast(0)
                )
            )
            val menuSize = Size(menu.width.toFloat(), menu.height.toFloat())
            if (anchor == null) {
                origin = TransformOrigin.Center
                return@Layout layout(constraints.maxWidth, constraints.maxHeight) {
                    menu.place((constraints.maxWidth - menu.width) / 2, (constraints.maxHeight - menu.height) / 2)
                }
            }
            val size = if (lifts) {
                enlargedCardSize(anchor.size, screen, menuSize.width, edge, gap, SmallCard.toPx())
            } else {
                anchor.size
            }
            val placement = placeCinemaMenu(screen, anchor.center, size, menuSize, edge, gap)
            origin = TransformOrigin(
                if (placement.menuOnRight) 0f else 1f,
                ((placement.card.center.y - placement.menu.y) / menuSize.height.coerceAtLeast(1f)).coerceIn(0f, 1f)
            )
            val card = measurables.getOrNull(1)?.measure(
                Constraints.fixed(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1))
            )
            layout(constraints.maxWidth, constraints.maxHeight) {
                menu.place(placement.menu.x.roundToInt(), placement.menu.y.roundToInt())
                card?.placeWithLayer(0, 0) {
                    val progress = grow.value
                    val rest = placement.card
                    scaleX = lerp(anchor.width / card.width, 1f, progress)
                    scaleY = lerp(anchor.height / card.height, 1f, progress)
                    transformOrigin = TransformOrigin(0f, 0f)
                    translationX = lerp(anchor.left, rest.left, progress)
                    translationY = lerp(anchor.top, rest.top, progress)
                    shape = RoundedCornerShape(corner * card.width / anchor.width)
                    clip = true
                    // Nothing to show until the copy or the poster is in.
                    alpha = if (still == null && progress == 0f) 0f else 1f
                    shadowElevation = 24.dp.toPx() * progress.coerceIn(0f, 1f)
                }
            }
        }
    }
}

/** The held card: what was on screen, with the poster loaded sharp over it where there is one. */
@Composable
private fun RaisedCard(still: ImageBitmap?, poster: String?, title: String) {
    Box {
        if (still != null) {
            Image(
                bitmap = still,
                contentDescription = title,
                contentScale = ContentScale.FillBounds,
                filterQuality = FilterQuality.High,
                modifier = Modifier.fillMaxSize()
            )
        }
        if (poster != null) {
            val context = LocalContext.current
            AsyncImage(
                model = remember(poster) {
                    // Sized from the box it fills, which is already the enlarged one.
                    ImageRequest.Builder(context).data(poster).crossfade(true).build()
                },
                contentDescription = null,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

private val CardGrowSpring = spring<Float>(dampingRatio = 0.86f, stiffness = 380f)
private val CardReturn = tween<Float>(170, easing = CinemaTokens.easeOut)
private val GroupBand = Color.Black.copy(alpha = 0.26f)
private val SmallCard = 64.dp

// Android 7 has no still of the page to blur, so there the dimming has to do it all.
private val PageDim = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) 0.4f else 0.8f

/** The poster [CinemaContextMenu] shows for this title: always the upright one. */
internal fun MetaPreview.menuArtwork(): String? =
    rawPosterUrl?.takeIf { it.isNotBlank() && posterShape == PosterShape.LANDSCAPE } ?: poster

@Composable
private fun MenuRow(item: CinemaMenuItem, onClick: () -> Unit, modifier: Modifier) {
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
        modifier = Modifier
            .padding(horizontal = 10.dp)
            .then(modifier)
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
                onClick = onClick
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
    onManageLists: (() -> Unit)? = null,
    artwork: String? = null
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
        artwork = artwork,
        onDismiss = onDismiss,
        items = buildList {
            if (onPlay != null) add(CinemaMenuItem(play, CinemaMenuIcons.Play, onClick = onPlay))
            add(CinemaMenuItem(details, CinemaMenuIcons.Details, onClick = onDetails))
            add(
                CinemaMenuItem(
                    label = library,
                    icon = if (isInLibrary) CinemaMenuIcons.Remove else CinemaMenuIcons.Add,
                    enabled = !isLibraryPending,
                    startsGroup = true,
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
