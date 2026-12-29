package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.foundation.layout.fillMaxHeight
import com.nuvio.tv.ui.components.overVideoPanel
import com.nuvio.tv.ui.theme.NuvioTheme
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.rememberCoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import com.nuvio.tv.ui.components.tv.Surface
import androidx.tv.material3.Text
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.components.CinemaMenuScroll
import com.nuvio.tv.ui.components.tv.menuRowLit
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.lazy.LazyListState
import com.nuvio.tv.ui.components.drawMenuFill
import com.nuvio.tv.ui.components.menuGrowth
import com.nuvio.tv.ui.components.rememberMenuGrowth
import com.nuvio.tv.ui.theme.CinemaTokens

/** One line of a player menu. */
internal sealed interface CinemaMenuRow {
    val key: String

    /** Something to pick, with a tick when it is the current one, or a plain command. */
    class Choice(
        override val key: String,
        val label: String,
        val checked: Boolean = false,
        val detail: String? = null,
        val thumbnail: String? = null,
        val onClick: () -> Unit
    ) : CinemaMenuRow

    /** Leads to another page of the menu. */
    class Open(
        override val key: String,
        val label: String,
        val value: String? = null,
        val onClick: () -> Unit
    ) : CinemaMenuRow

    /** Left and right change the value; OK takes the next one. [onStep] gets ±1 and the key repeat count. */
    class Stepper(
        override val key: String,
        val label: String,
        val value: String,
        val swatch: Color? = null,
        val onStep: (direction: Int, repeat: Int) -> Unit
    ) : CinemaMenuRow

    class Note(override val key: String, val text: String) : CinemaMenuRow

    class Divider(override val key: String) : CinemaMenuRow
}

/** Menus sit this far up, just above the round buttons. */
internal val CinemaMenuLift = 147.dp

/** Distance from the right edge for the menu of the [fromEnd]th round button, counted from the end. */
internal fun cinemaMenuInset(fromEnd: Int): Dp = 22.dp + 45.dp * fromEnd

/** Side panels in the player: wide enough for full source, track and episode names. */
internal val PlayerSidePanelWidth = 600.dp

@Composable
internal fun Modifier.playerSideSheet(): Modifier {
    val cinema = com.nuvio.tv.ui.theme.LocalCinemaStyle.current
    val shape = if (cinema) RoundedCornerShape(CinemaTokens.PanelRadius)
        else RoundedCornerShape(topStart = NuvioTheme.spacing.lg, bottomStart = NuvioTheme.spacing.lg)
    return this.then(if (cinema) Modifier.padding(vertical = 18.dp).padding(end = 22.dp) else Modifier)
        .fillMaxHeight().width(PlayerSidePanelWidth).clip(shape)
        .overVideoPanel(NuvioTheme.colors.BackgroundElevated, shape)
}

private val MenuFill = Color(0xF01B1D21)
private val MenuMuted = Color(0xFF8D8F8E)
private val MenuCorner = 25.dp

private fun CinemaMenuRow.takesFocus() = this !is CinemaMenuRow.Note && this !is CinemaMenuRow.Divider

/**
 * The menu that opens above a round player button. A change of [page] swaps the rows and puts focus
 * on [startKey], or on the ticked row, or on the first one. Focus cannot leave while [open].
 */
@Composable
internal fun CinemaPlayerMenu(
    title: String,
    page: Any,
    rows: List<CinemaMenuRow>,
    open: Boolean,
    modifier: Modifier = Modifier,
    startKey: String? = null,
    width: Dp = 360.dp,
    /** The point of the menu that it grows out of. */
    growsFrom: TransformOrigin = TransformOrigin(0.9f, 1f),
    /** False closes it. True without [open] keeps it on screen beneath a dialog that has the focus. */
    shown: Boolean = open
) {
    val isOpen by rememberUpdatedState(open)
    val growth = rememberMenuGrowth(shown, growsFrom)
    Column(
        modifier = modifier
            .width(width)
            .menuGrowth(growth, MenuCorner, rim = Color.White.copy(alpha = 0.06f)) { drawMenuFill(MenuFill) }
            .padding(8.dp)
            .focusProperties { onExit = { if (isOpen) cancelFocusChange() } }
            .focusGroup()
    ) {
        Text(
            text = title,
            style = TextStyle(fontSize = 11.25.sp, lineHeight = 15.sp, fontWeight = FontWeight.Medium),
            color = MenuMuted,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = 14.dp, top = 3.dp, bottom = 4.dp)
        )
        key(page) {
            val reveal = remember { androidx.compose.animation.core.Animatable(0f) }
            LaunchedEffect(Unit) {
                reveal.animateTo(1f, CinemaTokens.libraryFade)
            }
            val start = remember {
                listOf(
                    rows.indexOfFirst { it.key == startKey },
                    rows.indexOfFirst { it is CinemaMenuRow.Choice && it.checked },
                    rows.indexOfFirst { it.takesFocus() }
                ).firstOrNull { it >= 0 } ?: 0
            }
            val listState = rememberLazyListState(initialFirstVisibleItemIndex = (start - 3).coerceAtLeast(0))
            var focusedKey by remember { mutableStateOf(rows.getOrNull(start)?.key) }
            val requester = remember { FocusRequester() }
            val requesters = remember { HashMap<String, FocusRequester>() }
            val moveScope = rememberCoroutineScope()
            var cursor by remember { mutableIntStateOf(start) }
            var moveJob by remember { mutableStateOf<Job?>(null) }
            LaunchedEffect(open) {
                if (open) requester.requestFocusAfterFrames(frames = 1)
            }
            // The focused row can go away, as a subtitle list does while it is still loading.
            val keys = rows.filter { it.takesFocus() }.map { it.key }
            LaunchedEffect(keys) {
                if (focusedKey !in keys) {
                    focusedKey = keys.firstOrNull()
                    if (open) requester.requestFocusAfterFrames(frames = 1)
                }
            }
            CinemaMenuScroll(beneath = true) {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.heightIn(max = 330.dp).onPreviewKeyEvent { event ->
                        // One row per key press, in order: a held key never jumps over rows that are not on screen yet.
                        val native = event.nativeKeyEvent
                        val dir = when (native.keyCode) {
                            KeyEvent.KEYCODE_DPAD_DOWN -> 1
                            KeyEvent.KEYCODE_DPAD_UP -> -1
                            else -> return@onPreviewKeyEvent false
                        }
                        if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent true
                        var i = cursor.coerceIn(0, (rows.size - 1).coerceAtLeast(0)) + dir
                        while (i in rows.indices && !rows[i].takesFocus()) i += dir
                        if (i !in rows.indices) return@onPreviewKeyEvent true
                        cursor = i
                        moveJob?.cancel()
                        moveJob = moveScope.launch {
                            listState.reveal(i)
                            requesters.getOrPut(rows[i].key) { FocusRequester() }.requestFocusAfterFrames(frames = 1)
                        }
                        true
                    }.graphicsLayer {
                        alpha = reveal.value
                        translationY = (1f - reveal.value) * 8.dp.toPx()
                    }
                ) {
                    items(rows, key = { it.key }) { row ->
                        val focus = Modifier
                            .then(if (row.key == focusedKey) Modifier.focusRequester(requester) else Modifier)
                            .focusRequester(requesters.getOrPut(row.key) { FocusRequester() })
                            .onFocusChanged {
                                if (it.isFocused) {
                                    focusedKey = row.key
                                    if (moveJob?.isActive != true) cursor = rows.indexOfFirst { r -> r.key == row.key }
                                }
                            }
                        when (row) {
                            is CinemaMenuRow.Choice -> MenuLine(
                                label = row.label,
                                small = row.detail,
                                thumbnail = row.thumbnail,
                                ticked = row.checked,
                                onClick = row.onClick,
                                modifier = focus
                            )
                            is CinemaMenuRow.Open -> MenuLine(
                                label = row.label,
                                small = row.value,
                                chevron = true,
                                onClick = row.onClick,
                                modifier = focus
                            )
                            is CinemaMenuRow.Stepper -> MenuLine(
                                label = row.label,
                                small = row.value,
                                swatch = row.swatch,
                                onClick = { row.onStep(1, 0) },
                                onSide = row.onStep,
                                modifier = focus
                            )
                            is CinemaMenuRow.Note -> Text(
                                text = row.text,
                                style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                                color = MenuMuted,
                                modifier = Modifier.padding(start = 35.dp, end = 12.dp, top = 6.dp, bottom = 6.dp)
                            )
                            is CinemaMenuRow.Divider -> Box(
                                Modifier
                                    .padding(horizontal = 14.dp, vertical = 6.dp)
                                    .fillMaxWidth()
                                    .height(1.dp)
                                    .background(Color.White.copy(alpha = 0.1f))
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Brings row [index] to where it can take focus. The rows next to the edge only have to show
 * themselves: focus scrolls the rest of the way smoothly, where a jump would break the glide.
 */
private suspend fun LazyListState.reveal(index: Int) {
    var tries = 4
    while (tries-- > 0) {
        val info = layoutInfo
        val first = info.visibleItemsInfo.firstOrNull() ?: break
        val last = info.visibleItemsInfo.last()
        val by = when {
            index > last.index -> (last.offset + last.size - info.viewportEndOffset).coerceAtLeast(0) + 1f
            index < first.index -> -((info.viewportStartOffset - first.offset).coerceAtLeast(0) + 1f)
            else -> return
        }
        if (scrollBy(by) == 0f) break
    }
    if (layoutInfo.visibleItemsInfo.none { it.index == index }) scrollToItem((index - 2).coerceAtLeast(0))
}

@Composable
private fun MenuLine(
    label: String,
    small: String?,
    onClick: () -> Unit,
    modifier: Modifier,
    onSide: ((Int, Int) -> Unit)? = null,
    ticked: Boolean = false,
    chevron: Boolean = false,
    swatch: Color? = null,
    thumbnail: String? = null
) {
    var focused by remember { mutableStateOf(false) }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val tall = !small.isNullOrBlank()
    Surface(
        onClick = onClick,
        modifier = modifier
            .fillMaxWidth()
            .height(if (thumbnail != null) 60.dp else if (tall) 45.dp else 35.dp)
            .onFocusChanged { focused = it.isFocused }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val side = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> if (rtl) 1 else -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> if (rtl) -1 else 1
                    else -> return@onPreviewKeyEvent false
                }
                if (native.action == KeyEvent.ACTION_DOWN) onSide?.invoke(side, native.repeatCount)
                true
            },
        shape = ClickableSurfaceDefaults.shape(RoundedCornerShape(22.5.dp)),
        colors = ClickableSurfaceDefaults.colors(
            containerColor = Color.Transparent,
            contentColor = Color.White,
            focusedContainerColor = CinemaTokens.GlassFocused,
            focusedContentColor = CinemaTokens.TextOnLight,
            pressedContainerColor = CinemaTokens.GlassFocused,
            pressedContentColor = CinemaTokens.TextOnLight
        ),
        scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 1f)
    ) {
        if (ticked) SideIcon(CinemaGlyphs.Tick, Modifier.align(Alignment.CenterStart).padding(start = 10.dp).size(16.dp))
        if (thumbnail != null) {
            coil3.compose.AsyncImage(
                model = thumbnail,
                contentDescription = null,
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                modifier = Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 34.dp)
                    .size(width = 80.dp, height = 45.dp)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.08f))
            )
        }
        if (swatch != null) {
            Box(
                Modifier
                    .align(Alignment.CenterStart)
                    .padding(start = 11.dp)
                    .size(14.dp)
                    .clip(CircleShape)
                    .background(swatch)
                    .border(1.dp, MenuMuted, CircleShape)
            )
        }
        Column(
            modifier = Modifier
                .align(Alignment.CenterStart)
                .padding(
                    start = if (thumbnail != null) 124.dp else 35.dp,
                    end = when {
                        onSide != null -> 48.dp
                        chevron -> 30.dp
                        else -> 12.dp
                    }
                )
        ) {
            Text(
                text = label,
                style = TextStyle(fontSize = 12.75.sp, lineHeight = 16.sp, fontWeight = FontWeight.Medium),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (tall) {
                Text(
                    text = small.orEmpty(),
                    style = TextStyle(fontSize = 11.sp, lineHeight = 15.sp),
                    color = if (menuRowLit(focused)) Color(0xFF5E605F) else MenuMuted,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (onSide != null) {
            SideIcon(CinemaGlyphs.ChevronLeft, Modifier.align(Alignment.CenterEnd).padding(end = 30.dp).size(11.dp))
        }
        if (chevron || onSide != null) {
            SideIcon(CinemaGlyphs.ChevronRight, Modifier.align(Alignment.CenterEnd).padding(end = 12.dp).size(12.dp))
        }
    }
}

@Composable
private fun SideIcon(icon: ImageVector, modifier: Modifier) {
    Icon(imageVector = icon, contentDescription = null, modifier = modifier)
}
