package com.nuvio.tv.ui.components

import android.view.WindowManager
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.*
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.LocalTextStyle
import com.nuvio.tv.ui.screens.ambient.AmbientDialogEffect
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.contentTextDirection
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private val TabText = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 14.sp, lineHeight = 18.sp)
private val SmallText = TextStyle(fontSize = 11.sp, lineHeight = 14.sp)
private val ValueText = TextStyle(fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 19.sp)

internal data class CinemaFilterOption(
    val label: String,
    val value: String,
    /** A smaller second line under the label. */
    val detail: String? = null
)

@Composable
internal fun CinemaLibraryTab(
    title: String,
    symbol: ImageVector,
    chosen: Boolean,
    modifier: Modifier,
    onClick: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val light = animateFloatAsState(if (focused) 1f else 0f, CinemaTokens.buttonFocus(focused), label = "tabFocus")
    val ink = remember(light) { { lerp(Color.White, CinemaTokens.TextOnLight, light.value) } }
    val scale = animateFloatAsState(
        if (pressed) 0.96f else if (focused) 1.06f else 1f,
        if (pressed) CinemaTokens.choicePress else CinemaTokens.choiceRelease, label = "tabPress"
    )
    Row(
        modifier.graphicsLayer { scaleX = scale.value; scaleY = scaleX }
            .glass(RoundedCornerShape(50), if (chosen) CinemaTokens.GlassFillStrong else CinemaTokens.GlassFill) { light.value }
            .onFocusChanged { focused = it.isFocused }
            .semantics { selected = chosen }
            .cinemaFocusShape(RoundedCornerShape(50))
            .clickable(interaction, indication = null, role = Role.Tab, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(7.dp)
    ) {
        PillIcon(symbol, ink, Modifier.size(16.dp))
        PillText(title, LocalTextStyle.current.merge(TabText), ink, maxLines = 1)
    }
}

/**
 * A pill that opens its choices in a glass menu over it. With [wrapValue] the pill is as wide as
 * its value needs, up to the room it has; otherwise it fills the width it is given.
 * [overArtwork] makes it dark glass where pictures behind it cannot be blurred, to stay readable.
 */
@Composable
internal fun CinemaFilterPicker(
    title: String,
    symbol: ImageVector,
    value: String,
    selectedValue: String?,
    expanded: Boolean,
    options: List<CinemaFilterOption>,
    onExpandedChange: (Boolean) -> Unit,
    onSelect: (CinemaFilterOption) -> Unit,
    blockFocus: Boolean,
    modifier: Modifier,
    wrapValue: Boolean = false,
    overArtwork: Boolean = false,
    minMenuWidth: Dp = 160.dp
) {
    var bounds by remember { mutableStateOf(Rect.Zero) }
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val light = animateFloatAsState(
        if (focused && !expanded) 1f else 0f, CinemaTokens.buttonFocus(focused), label = "filterFocus"
    )
    val scale = animateFloatAsState(
        if (pressed) 0.96f else if (focused && !expanded) 1.035f else 1f,
        if (pressed) CinemaTokens.choicePress else CinemaTokens.choiceRelease, label = "filterPress"
    )
    val ink = remember(light) { { lerp(Color.White, CinemaTokens.TextOnLight, light.value) } }
    Box(modifier.onGloballyPositioned { bounds = it.boundsInWindow() }) {
        Row(
            (if (wrapValue) Modifier else Modifier.fillMaxWidth())
                .graphicsLayer { scaleX = scale.value; scaleY = scaleX }
                .glass(
                    RoundedCornerShape(50),
                    if (overArtwork && LocalArtworkPage.current?.backdrop == null) CinemaTokens.GlassControl
                    else CinemaTokens.GlassFill
                ) { light.value }
                .onFocusChanged { focused = it.isFocused }
                .focusProperties { canFocus = !blockFocus }
                .cinemaFocusShape(RoundedCornerShape(50))
                .clickable(interaction, indication = null, enabled = options.isNotEmpty(), role = Role.Button) {
                    onExpandedChange(true)
                }
                .padding(horizontal = 17.dp, vertical = 9.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(11.dp)
        ) {
            PillIcon(symbol, ink, Modifier.size(20.dp))
            Column(Modifier.weight(1f, fill = !wrapValue)) {
                val base = LocalTextStyle.current
                PillText(title, base.merge(SmallText), ink, alpha = if (overArtwork) 0.85f else 0.68f,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                PillText(value, base.merge(ValueText), ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            PillIcon(CinemaGlyphs.ChevronDown, ink, Modifier.size(15.dp))
        }
        if (expanded && options.isNotEmpty()) {
            FilterChoices(title, options, selectedValue, bounds, { onExpandedChange(false) }, onSelect, minMenuWidth)
        }
    }
}

/**
 * The glass menu of a filter pill at [anchor] (its bounds in the window), unfolding from it: over
 * the pill, or with [dropDown] under it, lined up with its leading edge.
 */
@Composable
internal fun FilterChoices(
    title: String,
    options: List<CinemaFilterOption>,
    selectedValue: String?,
    anchor: Rect,
    onDismiss: () -> Unit,
    onSelect: (CinemaFilterOption) -> Unit,
    minWidth: Dp = 160.dp,
    dropDown: Boolean = false
) {
    val glass = rememberGlassSnapshot(true)
    val initial = options.indexOfFirst { it.value == selectedValue }.coerceAtLeast(0)
    var pending by remember { mutableStateOf<CinemaFilterOption?>(null) }
    var closing by remember { mutableStateOf(false) }
    val dismiss = { if (!closing) closing = true }
    // Keep the dialog alive through confirmation and collapse, consuming duplicate OK events.
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val growth = remember {
        if (dropDown) MenuGrowth(TransformOrigin(if (rtl) 1f else 0f, 0f)) else MenuGrowth()
    }
    LaunchedEffect(closing) {
        if (!closing) growth.open()
        else {
            if (pending != null) delay(150)
            growth.close()
            val choice = pending
            if (choice == null) onDismiss() else onSelect(choice)
        }
    }
    NuvioDialogWindow(dismiss, DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(0)
        }
        AmbientDialogEffect(dismiss)
        val density = LocalDensity.current
        val start = remember { FocusRequester() }
        val state = rememberLazyListState(initialFirstVisibleItemIndex = initial)
        LaunchedEffect(initial) { start.requestFocusAfterFrames() }
        BoxWithConstraints(
            Modifier.fillMaxSize().drawBehind { drawRect(Color.Black, alpha = 0.36f * growth.value.coerceIn(0f, 1f)) }
                .onPreviewKeyEvent { closing }
        ) {
            val width = with(density) { anchor.width.toDp() }.coerceIn(minWidth.coerceAtMost(maxWidth), maxWidth)
            val cap = minOf(300.dp, maxHeight - 32.dp)
            // Centred on the pill, but a menu wider than its pill stays on the screen.
            val slack = ((constraints.maxWidth - with(density) { (width + 32.dp).roundToPx() }) / 2).coerceAtLeast(0)
            val centred = anchor.center.x.roundToInt() - constraints.maxWidth / 2
            val x = when {
                dropDown -> {
                    val half = with(density) { width.toPx() } / 2f
                    val middle = if (rtl) anchor.right - half else anchor.left + half
                    (middle.roundToInt() - constraints.maxWidth / 2).coerceIn(-slack, slack)
                }
                width.value > with(density) { anchor.width.toDp() }.value -> centred.coerceIn(-slack, slack)
                else -> centred
            }
            val y = anchor.top.roundToInt().coerceIn(0, constraints.maxHeight - with(density) { cap.roundToPx() })
            // Under the pill as far as the menu's own height leaves room.
            var menuHeight by remember { mutableIntStateOf(0) }
            val below = anchor.bottom.roundToInt() + with(density) { 8.dp.roundToPx() }
            val lowest = constraints.maxHeight - with(density) { 16.dp.roundToPx() }
            LazyColumn(
                state = state,
                modifier = Modifier.align(Alignment.TopCenter).absoluteOffset {
                    IntOffset(x, if (dropDown) below.coerceAtMost(lowest - menuHeight).coerceAtLeast(0) else y)
                }
                    .width(width).heightIn(max = cap)
                    .onSizeChanged { menuHeight = it.height }
                    .semantics { paneTitle = title }
                    .glassMenuPanel(glass, 27.dp, growth),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                itemsIndexed(options, key = { index, item -> "$index-${item.value}" }) { index, option ->
                    FilterChoiceRow(
                        option, option.value == (pending?.value ?: selectedValue),
                        { CinemaTokens.choiceCheckAlpha(growth.value) },
                        if (index == initial) Modifier.focusRequester(start) else Modifier
                    ) {
                        if (!closing) {
                            pending = option
                            closing = true
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FilterChoiceRow(
    option: CinemaFilterOption,
    checked: Boolean,
    checkAlpha: () -> Float,
    modifier: Modifier,
    choose: () -> Unit
) {
    var focused by remember { mutableStateOf(false) }
    val interaction = remember { MutableInteractionSource() }
    val pressed by interaction.collectIsPressedAsState()
    val press = animateFloatAsState(
        if (pressed) 0.95f else 1f,
        if (pressed) CinemaTokens.choicePress else CinemaTokens.choiceRelease, label = "choicePress"
    )
    val light = animateFloatAsState(
        if (focused) 1f else 0f, CinemaTokens.menuFocus(focused), label = "choiceFocus"
    )
    val ink = remember(light) { { lerp(Color.White, CinemaTokens.TextOnLight, light.value) } }
    Row(
        modifier.fillMaxWidth().heightIn(min = 33.dp)
            .graphicsLayer {
                scaleX = press.value * (1f + 4.dp.toPx() / size.width.coerceAtLeast(1f) * light.value)
                scaleY = press.value * (1f + 4.dp.toPx() / size.height.coerceAtLeast(1f) * light.value)
            }
            .drawBehind {
                drawRoundRect(CinemaTokens.GlassFocused, cornerRadius = CornerRadius(size.height / 2f), alpha = light.value)
            }
            .onFocusChanged { focused = it.isFocused }
            .semantics { selected = checked }
            .cinemaFocusShape(RoundedCornerShape(50))
            .clickable(interaction, indication = null, role = Role.RadioButton, onClick = choose)
            .padding(end = 12.dp, top = 5.dp, bottom = 5.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(33.dp), contentAlignment = Alignment.Center) {
            if (checked) PillIcon(CinemaGlyphs.Tick, ink, Modifier.size(15.dp).graphicsLayer { alpha = checkAlpha() })
        }
        Column(Modifier.weight(1f)) {
            PillText(option.label,
                TextStyle(
                    fontSize = 14.sp, lineHeight = 18.sp,
                    fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                    textDirection = option.label.contentTextDirection()
                ),
                ink, maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (option.detail != null) {
                PillText(option.detail, LocalTextStyle.current.merge(SmallText), ink, alpha = 0.68f,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
