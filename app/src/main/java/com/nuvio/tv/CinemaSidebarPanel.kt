package com.nuvio.tv

import androidx.activity.compose.BackHandler
import com.nuvio.tv.ui.components.cinemaVirtualFocus
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.updateTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageShader
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import com.nuvio.tv.ui.components.GlassSnapshot
import com.nuvio.tv.ui.components.LightweightBoxCard
import com.nuvio.tv.ui.components.PillIcon
import com.nuvio.tv.ui.components.PillText
import com.nuvio.tv.ui.components.ProfileAvatarCircle
import com.nuvio.tv.ui.components.glassPanel
import com.nuvio.tv.ui.components.rememberGlassSnapshot
import com.nuvio.tv.ui.navigation.Screen
import com.nuvio.tv.ui.screens.home.cinema.CinemaAvatarPicker
import com.nuvio.tv.ui.screens.home.cinema.CinemaPlace
import com.nuvio.tv.ui.screens.home.cinema.CinemaProfile
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.InterFamily

// Everything below is placed from the corner of the screen, in dp.
private val LabelLeft = 30.dp
private val LabelTop = 29.5.dp
private val LabelHeight = 30.dp
private val LabelTextLeft = 62.5.dp
private val PanelLeft = 18.dp
private val PanelTop = 18.dp

/** How much larger the open menu is than its original drawing. The label is not affected. */
private const val MenuScale = 1.3f

/** A size inside the open menu. */
private val Float.menu: Dp get() = (this * MenuScale).dp

/** A place inside the open menu, across or down: it grows away from the panel's corner. */
private fun menuAt(at: Float): Dp = PanelLeft + (at - PanelLeft.value).menu

private val PanelWidth = 178f.menu
private val PanelRadius = 25f.menu
private val FirstItemTop = menuAt(87f)
private val ItemStep = 38f.menu

// The picture at the start of the label, which grows into the one at the top of the menu.
private val PictureAt = 32.dp
private val PictureSize = 25.dp

private val LabelTint = Color(0x6E1B1B1B)
private val LabelLit = Color(0xFFE6E6E6)
private val ItemInk = Color(0xFFD5D5D3)
private val ItemInkLit = Color(0xFF050505)
private val ItemLit = Color(0xFFE8E8E8)

private fun text(size: Float, line: Float, weight: FontWeight) =
    TextStyle(fontFamily = InterFamily, fontSize = size.sp, lineHeight = line.sp, fontWeight = weight)

private val LabelStyle = text(14.5f, 18f, FontWeight.Bold)

/** Text inside the open menu. */
private fun menuText(size: Float, line: Float, weight: FontWeight) = text(size * MenuScale, line * MenuScale, weight)

private val ItemStyle = menuText(12.5f, 16f, FontWeight.Medium).copy(letterSpacing = (-0.17f * MenuScale).sp)

/**
 * The place label in the corner and the sidebar it opens into. They are one piece of glass: the
 * label's outline grows into the panel's while the entries scale up inside it, so opening is one
 * rounded rectangle and one layer, with nothing measured again.
 */
@Composable
internal fun CinemaSidebar(
    progress: () -> Float,
    expanded: Boolean,
    place: CinemaPlace,
    drawerItems: List<DrawerItem>,
    selectedDrawerRoute: String?,
    /** Index into [drawerItems]; the profile entry is `drawerItems.size`. */
    focusedIndex: Int,
    focusEnabled: Boolean,
    glass: State<GlassSnapshot?>,
    drawerItemFocusRequesters: Map<String, FocusRequester>,
    onDrawerItemFocused: (Int) -> Unit,
    onDrawerItemClick: (String) -> Unit,
    profile: CinemaProfile?,
    switcherOpen: Boolean,
    hasOtherProfiles: Boolean,
    onOpenSwitcher: () -> Unit,
    onCloseSwitcher: () -> Unit
) {
    val density = LocalDensity.current
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val section = drawerItems.firstOrNull { it.route == selectedDrawerRoute } ?: return
    val title = if (switcherOpen) stringResource(R.string.cinema_switch_profile) else section.label
    val titleStyle = if (switcherOpen) LabelStyle.copy(fontWeight = FontWeight.Medium) else LabelStyle
    val measurer = rememberTextMeasurer()
    val labelWidth = remember(title, titleStyle, density) {
        with(density) { measurer.measure(title, titleStyle).size.width.toDp() } + 46.5.dp
    }
    val panelHeight = FirstItemTop - PanelTop + ItemStep * drawerItems.size + 2.5f.menu
    val shape = remember(labelWidth, panelHeight, rtl) { GrowingShape(progress, labelWidth.value, panelHeight.value) }

    // While a title is closing onto the page, the page has not yet said whether it is scrolled.
    var settled by remember {
        mutableStateOf(android.os.SystemClock.uptimeMillis() >= com.nuvio.tv.ui.components.CinemaCardRest.until)
    }
    LaunchedEffect(Unit) {
        kotlinx.coroutines.delay(com.nuvio.tv.ui.components.CinemaCardRest.until + 100 - android.os.SystemClock.uptimeMillis())
        settled = true
    }
    val visible = expanded || switcherOpen || (settled && !place.hidden)
    val shown = animateFloatAsState(if (visible) 1f else 0f, CinemaTokens.sidebar, label = "placeShown")
    val lit = animateFloatAsState(
        if (place.labelFocused && !expanded && !switcherOpen) 1f else 0f, tween(140), label = "placeLit"
    )
    val glassIn = animateFloatAsState(if (glass.value != null) 1f else 0f, tween(90), label = "sidebarGlass")
    val profileFocused = expanded && focusedIndex == drawerItems.size
    // The label says where you are; the open sidebar shows who is watching.
    val showAvatar = animateFloatAsState(
        if (profile != null && !switcherOpen && expanded) 1f else 0f,
        tween(200),
        label = "placeAvatar"
    )

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer {
                val amount = shown.value.coerceIn(0f, 1f)
                alpha = amount
                scaleX = amount
                scaleY = amount
                transformOrigin = TransformOrigin(if (rtl) 1f - 44.dp.toPx() / size.width else 44.dp.toPx() / size.width, 44.dp.toPx() / size.height)
            }
    ) {
        Box(
            Modifier
                .fillMaxSize()
                // The hero's profile button lights this label; the outline goes round the label.
                .cinemaVirtualFocus(place.labelFocused && !expanded && !switcherOpen, shape)
                .drawWithCache {
                    val still = glass.value
                    val brush = still?.let {
                        val matrix = android.graphics.Matrix().apply {
                            setScale(it.screenWidth / it.image.width.toFloat(), it.screenHeight / it.image.height.toFloat())
                        }
                        ShaderBrush(ImageShader(it.image).apply { setLocalMatrix(matrix) })
                    }
                    val rim = Stroke(0.75.dp.toPx())
                    val chevron = Path().apply {
                        val x = if (rtl) size.width - 21.5.dp.toPx() else 21.5.dp.toPx()
                        val way = if (rtl) -1 else 1
                        moveTo(x + way * 5.dp.toPx(), 38.dp.toPx())
                        lineTo(x + way * 1.75.dp.toPx(), 44.5.dp.toPx())
                        lineTo(x + way * 5.dp.toPx(), 51.dp.toPx())
                    }
                    val line = Stroke(1.8.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    onDrawBehind {
                        val p = progress()
                        val frame = shape.frame(size, this, layoutDirection)
                        val corner = frame.topLeftCornerRadius
                        val at = Offset(frame.left, frame.top)
                        val extent = Size(frame.width, frame.height)
                        val ready = if (brush != null) glassIn.value else 0f
                        if (ready < 1f) {
                            drawRoundRect(LabelTint, at, extent, corner)
                            if (p > 0f) drawRoundRect(CinemaTokens.GlassPanelFallback, at, extent, corner, alpha = p * (1f - ready))
                        }
                        if (brush != null && ready > 0f) drawRoundRect(brush, at, extent, corner, alpha = ready)
                        if (lit.value > 0f) drawRoundRect(LabelLit, at, extent, corner, alpha = lit.value * (1f - p))
                        drawRoundRect(Color.White, at, extent, corner, alpha = 0.1f, style = rim)
                        if (p < 1f && !switcherOpen) drawPath(chevron, Color.White, alpha = 1f - p, style = line)
                    }
                }
        )

        // The entries, seen through the growing outline.
        Box(
            Modifier
                .size(PanelLeft + PanelWidth, PanelTop + panelHeight)
                .graphicsLayer {
                    this.shape = shape
                    clip = true
                    alpha = ((progress() - 0.2f) / 0.6f).coerceIn(0f, 1f)
                }
        ) {
            Box(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        val scale = lerp(0.61f, 1f, progress())
                        scaleX = scale
                        scaleY = scale
                        val x = menuAt(38f).toPx() / size.width
                        transformOrigin = TransformOrigin(if (rtl) 1f - x else x, menuAt(83f).toPx() / size.height)
                    }
            ) {
                drawerItems.forEachIndexed { index, item ->
                    SidebarEntry(
                        label = item.label,
                        icon = sidebarIcon(item),
                        focused = expanded && index == focusedIndex,
                        current = item.route == selectedDrawerRoute,
                        focusEnabled = focusEnabled,
                        onFocused = { onDrawerItemFocused(index) },
                        onClick = { onDrawerItemClick(item.route) },
                        modifier = Modifier
                            .offset(x = menuAt(25f), y = FirstItemTop + ItemStep * index - 3.5f.menu)
                            .focusRequester(drawerItemFocusRequesters.getValue(item.route))
                    )
                }
            }
        }

        if (profile != null) {
            SidebarName(profile.name, progress, expanded, profileFocused)
        }
        SidebarClock(progress, hidden = profileFocused)

        // Both are drawn at the size they rest at, so neither is blurred by the change of size.
        val pictureShift = menuAt(PictureAt.value + PictureSize.value / 2) - (PictureAt + PictureSize / 2)
        Box(
            Modifier
                .offset(x = PictureAt, y = PictureAt)
                .size(PictureSize)
                .graphicsLayer {
                    val p = progress()
                    val scale = lerp(1f, MenuScale, p)
                    scaleX = scale
                    scaleY = scale
                    translationX = pictureShift.toPx() * p * if (rtl) -1 else 1
                    translationY = pictureShift.toPx() * p
                }
        ) {
            Box(
                Modifier.fillMaxSize()
                    .graphicsLayer { alpha = 1f - showAvatar.value }
                    .drawBehind {
                        drawCircle(Color.White, alpha = 0.2f * (1f - lit.value))
                        if (lit.value > 0f) drawCircle(Color.Black, alpha = 0.11f * lit.value)
                    },
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (switcherOpen) CinemaIcons.Person else sidebarIcon(section),
                    contentDescription = null,
                    tint = if (place.labelFocused && !expanded) ItemInkLit else Color.White,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
        if (profile != null) {
            Box(
                Modifier
                    .offset(x = menuAt(PictureAt.value), y = menuAt(PictureAt.value))
                    .size(PictureSize.value.menu)
                    .graphicsLayer {
                        val back = 1f - progress()
                        val scale = lerp(1f, 1f / MenuScale, back)
                        scaleX = scale
                        scaleY = scale
                        translationX = -pictureShift.toPx() * back * if (rtl) -1 else 1
                        translationY = -pictureShift.toPx() * back
                    }
            ) {
                val ring = animateFloatAsState(if (profileFocused) 1f else 0f, CinemaTokens.cardFocus(profileFocused), label = "profileRing")
                val switchLabel = stringResource(R.string.cinema_switch_profile)
                LightweightBoxCard(
                    onClick = onOpenSwitcher,
                    shape = CircleShape,
                    containerColor = Color.Transparent,
                    cinemaLift = false,
                    modifier = Modifier
                        .fillMaxSize()
                        .onFocusChanged { if (it.isFocused) onDrawerItemFocused(drawerItems.size) }
                        .focusProperties { canFocus = focusEnabled }
                        .semantics { contentDescription = "$switchLabel, ${profile.name}" }
                        .graphicsLayer {
                            alpha = showAvatar.value
                            val scale = 1f + 0.12f * ring.value
                            scaleX = scale
                            scaleY = scale
                        }
                        .drawWithContent {
                            drawContent()
                            if (ring.value > 0f) {
                                val width = 2.dp.toPx()
                                drawCircle(
                                    Color.White, radius = (size.minDimension + width) / 2, alpha = ring.value, style = Stroke(width)
                                )
                            }
                        }
                ) {
                    ProfileAvatarCircle(
                        name = profile.name,
                        colorHex = profile.colorHex,
                        size = PictureSize.value.menu,
                        avatarImageUrl = profile.avatarImageUrl,
                        imageCrossfade = false
                    )
                }
            }
        }

        Text(
            text = title,
            style = titleStyle,
            color = when {
                switcherOpen -> Color.White.copy(alpha = 0.55f)
                place.labelFocused && !expanded -> Color(0xFF0C0D10)
                else -> Color.White
            },
            maxLines = 1,
            softWrap = false,
            modifier = Modifier
                .offset(x = LabelTextLeft, y = LabelTop + 6.dp)
                .graphicsLayer { alpha = (1f - progress() * 3f).coerceIn(0f, 1f) }
        )

        val switcher = updateTransition(switcherOpen, label = "profileSwitcher")
        val grow = switcher.animateFloat(
            transitionSpec = { if (targetState) CinemaTokens.sidebar else CinemaTokens.profileClose },
            label = "profileScale"
        ) { if (it) 1f else 0f }
        if ((switcherOpen || switcher.currentState) && profile != null) {
            ProfileSwitcher(profile, hasOtherProfiles, onCloseSwitcher, switcherOpen, grow)
        }
    }
}

/** The rounded rectangle that is the label at 0 and the panel at 1. */
private class GrowingShape(
    private val progress: () -> Float,
    private val labelWidth: Float,
    private val panelHeight: Float
) : Shape {
    fun frame(size: Size, density: Density, direction: LayoutDirection): RoundRect = with(density) {
        val p = progress()
        val left = lerp(LabelLeft.value, PanelLeft.value, p).dp.toPx()
        val top = lerp(LabelTop.value, PanelTop.value, p).dp.toPx()
        val width = lerp(labelWidth, PanelWidth.value, p).dp.toPx()
        val height = lerp(LabelHeight.value, panelHeight, p).dp.toPx()
        val x = if (direction == LayoutDirection.Rtl) size.width - left - width else left
        RoundRect(
            Rect(Offset(x, top), Size(width, height)),
            CornerRadius(lerp(LabelHeight.value / 2, PanelRadius.value, p).dp.toPx())
        )
    }

    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        Outline.Rounded(frame(size, density, layoutDirection))
}

private fun sidebarIcon(item: DrawerItem): ImageVector = when (item.route) {
    Screen.Home.route -> CinemaIcons.SideHome
    Screen.Search.route -> CinemaIcons.SideSearch
    Screen.Library.route -> CinemaIcons.SideLibrary
    Screen.Settings.route -> CinemaIcons.SideSettings
    com.nuvio.tv.ui.screens.calendar.RELEASE_CALENDAR_ROUTE -> CinemaGlyphs.Calendar
    com.nuvio.tv.reshaped.livetv.LIVE_TV_ROUTE -> CinemaGlyphs.LiveTv
    else -> CinemaGlyphs.Compass
}

private val EntryShape = RoundedCornerShape(18.5f.menu)
private val EntryDisc = Color.White.copy(alpha = 0.1f)
private val EntryDiscLit = Color.Black.copy(alpha = 0.11f)

/** Keep the row centres fixed while each selection pill grows from its resting bounds. */
@Composable
private fun SidebarEntry(
    label: String,
    icon: ImageVector,
    focused: Boolean,
    current: Boolean,
    focusEnabled: Boolean,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    modifier: Modifier
) {
    // Read while drawing only, so moving along the menu never composes an entry per frame.
    val light = animateFloatAsState(
        if (focused) 1f else 0f, CinemaTokens.menuFocus(focused), label = "sidebarFocus"
    )
    val ink = remember(light, current) {
        { androidx.compose.ui.graphics.lerp(if (current) Color.White else ItemInk, ItemInkLit, light.value) }
    }
    LightweightBoxCard(
        onClick = onClick,
        shape = EntryShape,
        containerColor = Color.Transparent,
        cinemaLift = false,
        modifier = modifier
            .size(164f.menu, 37f.menu)
            .onFocusChanged { if (it.isFocused) onFocused() }
            .focusProperties { canFocus = focusEnabled }
            .semantics {
                contentDescription = label
                role = Role.Tab
                selected = current
            }
            .drawBehind {
                val inset = 2.dp.toPx() * (1f - light.value)
                drawRoundRect(
                    ItemLit,
                    topLeft = Offset(inset, inset),
                    size = Size(size.width - inset * 2, size.height - inset * 2),
                    cornerRadius = CornerRadius(size.height / 2 - inset),
                    alpha = lerp(if (current) 0.115f else 0f, 1f, light.value)
                )
            }
    ) {
        Row(Modifier.fillMaxSize().graphicsLayer {
            // The pill grows by a fortieth; icon and label grow with it, as in the reference.
            val grow = 1f + 0.025f * light.value
            scaleX = grow
            scaleY = grow
        }.padding(start = 7f.menu, end = 7f.menu), verticalAlignment = Alignment.CenterVertically) {
            Box(
                Modifier.size(22f.menu).drawBehind {
                    drawRoundRect(
                        androidx.compose.ui.graphics.lerp(EntryDisc, EntryDiscLit, light.value),
                        cornerRadius = CornerRadius(size.minDimension / 2)
                    )
                },
                contentAlignment = Alignment.Center
            ) { PillIcon(icon, ink, Modifier.size(13f.menu)) }
            Spacer(Modifier.width(7.5f.menu))
            PillText(label, ItemStyle, ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Whether the menu is open at all, without composing the caller again on each frame of the way. */
@Composable
private fun isOpening(progress: () -> Float): Boolean {
    val latest by rememberUpdatedState(progress)
    val opening by remember { derivedStateOf { latest() > 0f } }
    return opening
}

/** The profile's name, with what pressing it does underneath while it has focus. */
@Composable
private fun SidebarName(name: String, progress: () -> Float, expanded: Boolean, focused: Boolean) {
    val lift = animateFloatAsState(
        if (focused) 1f else 0f, tween(180, delayMillis = if (focused) 200 else 0), label = "profileName"
    )
    val hint = animateFloatAsState(
        if (focused) 1f else 0f, tween(if (focused) 200 else 80, delayMillis = if (focused) 260 else 0), label = "profileHint"
    )
    if (!expanded && !isOpening(progress)) return
    Box(
        Modifier
            .offset(x = menuAt(LabelTextLeft.value), y = menuAt(LabelTop.value))
            .size(if (focused) 115f.menu else 72f.menu, LabelHeight.value.menu)
            .graphicsLayer { alpha = ((progress() - 0.2f) / 0.6f).coerceIn(0f, 1f) }
            .clipToBounds()
    ) {
        Text(
            name,
            style = menuText(13f, 16f, FontWeight.Medium).copy(letterSpacing = (-0.2f * MenuScale).sp),
            color = if (focused) Color.White else Color(0xFFACACA9),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.align(Alignment.CenterStart).graphicsLayer { translationY = -6.5f.menu.toPx() * lift.value }
        )
        Text(
            stringResource(R.string.cinema_switch_profile),
            style = menuText(10f, 12f, FontWeight.Medium),
            color = Color.White.copy(alpha = 0.4f),
            maxLines = 1,
            modifier = Modifier.align(Alignment.BottomStart).graphicsLayer { alpha = hint.value }
        )
    }
}

/** The time, refreshed as each minute turns, only while the sidebar is open. */
@Composable
private fun SidebarClock(progress: () -> Float, hidden: Boolean) {
    if (hidden || !isOpening(progress)) return
    val format = android.text.format.DateFormat.getTimeFormat(LocalContext.current)
    var time by remember { mutableStateOf(format.format(java.util.Date())) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(60_000L - System.currentTimeMillis() % 60_000L)
            time = format.format(java.util.Date())
        }
    }
    Box(
        Modifier
            .offset(x = PanelLeft, y = menuAt(LabelTop.value))
            .size(162f.menu, LabelHeight.value.menu)
            .graphicsLayer {
                alpha = ((progress() - 0.4f) / 0.6f).coerceIn(0f, 1f)
                translationX = (1f - progress()) * -44.dp.toPx()
            },
        contentAlignment = Alignment.CenterEnd
    ) {
        Text(time, style = menuText(11.75f, 15f, FontWeight.Normal), color = Color.White.copy(alpha = 0.4f), maxLines = 1)
    }
}

/**
 * Who is watching: the profile in use, whose picture can be changed here, and the way on to the
 * others.
 */
@Composable
private fun BoxScope.ProfileSwitcher(
    profile: CinemaProfile,
    hasOthers: Boolean,
    onClose: () -> Unit,
    active: Boolean,
    grow: State<Float>
) {
    var choosingPicture by remember { mutableStateOf(false) }
    var focusedIndex by remember { mutableIntStateOf(0) }
    val requesters = remember { List(2) { FocusRequester() } }
    val glass = rememberGlassSnapshot(active = true)
    BackHandler(enabled = active && !choosingPicture) { onClose() }
    LaunchedEffect(active, choosingPicture) {
        if (choosingPicture || !active) return@LaunchedEffect
        repeat(6) {
            withFrameNanos { }
            if (runCatching { requesters[focusedIndex].requestFocus() }.getOrDefault(false)) return@LaunchedEffect
        }
    }
    Row(
        Modifier
            .align(Alignment.TopStart)
            .offset(x = 26.dp, y = 65.dp)
            .graphicsLayer {
                alpha = grow.value.coerceIn(0f, 1f)
                val scale = 0.5f + 0.5f * grow.value
                scaleX = scale
                scaleY = scale
                transformOrigin = TransformOrigin(0.05f, 0f)
            }
            .glassPanel(glass, RoundedCornerShape(28.dp))
            .onPreviewKeyEvent { event ->
                if (!active) return@onPreviewKeyEvent false
                // Focus stays in the panel until it is closed.
                val step = when (event.key) {
                    Key.DirectionLeft -> -1
                    Key.DirectionRight -> 1
                    Key.DirectionUp, Key.DirectionDown -> 0
                    else -> return@onPreviewKeyEvent false
                }
                if (event.type == KeyEventType.KeyDown && step != 0) {
                    requesters.getOrNull(focusedIndex + step)?.requestFocus()
                }
                true
            }
            .padding(start = 6.dp, end = 6.dp, top = 12.dp)
            .height(114.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        SwitcherCircle(profile.name, focusedIndex == 0, true, requesters[0], { focusedIndex = 0 }, { choosingPicture = true }) {
            ProfileAvatarCircle(
                name = profile.name,
                colorHex = profile.colorHex,
                size = 80.dp,
                avatarImageUrl = profile.avatarImageUrl,
                imageCrossfade = false
            )
        }
        SwitcherCircle(
            stringResource(if (hasOthers) R.string.cinema_switch_profile else R.string.cinema_add_profile),
            focusedIndex == 1,
            false,
            requesters[1],
            { focusedIndex = 1 },
            { onClose(); profile.onSwitch() }
        ) {
            Box(
                Modifier.fillMaxSize().background(Color.White.copy(alpha = 0.16f), CircleShape),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    if (hasOthers) CinemaIcons.Person else CinemaIcons.Plus, null,
                    tint = Color.White, modifier = Modifier.size(34.dp)
                )
            }
        }
    }
    if (choosingPicture) {
        CinemaAvatarPicker(profile = profile, onDismiss = { choosingPicture = false })
    }
}

@Composable
private fun SwitcherCircle(
    name: String,
    focused: Boolean,
    current: Boolean,
    requester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit,
    content: @Composable BoxScope.() -> Unit
) {
    val lift = animateFloatAsState(if (focused) 1f else 0f, CinemaTokens.cardFocus(focused), label = "switcherCircle")
    Column(Modifier.width(90.dp).padding(top = 1.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(
            Modifier
                .size(80.dp)
                .graphicsLayer {
                    val scale = 1f + 0.1125f * lift.value
                    scaleX = scale
                    scaleY = scale
                }
        ) {
            LightweightBoxCard(
                onClick = onClick,
                shape = CircleShape,
                containerColor = Color.Transparent,
                cinemaLift = false,
                modifier = Modifier
                    .fillMaxSize()
                    .focusRequester(requester)
                    .onFocusChanged { if (it.isFocused) onFocused() }
                    .semantics { contentDescription = name; selected = current },
                content = content
            )
            if (current) {
                // Apple-style selection badge: a small check seated in a ring of the
                // panel colour, so it reads as a crisp inset badge rather than a flat
                // green blob stuck on the avatar's edge.
                Box(
                    Modifier.align(Alignment.TopEnd).offset(x = 1.dp, y = (-1).dp).size(19.dp)
                        .background(Color(0xFF1C1C1E), CircleShape)
                        .padding(2.dp)
                        .background(Color(0xFF30D158), CircleShape),
                    contentAlignment = Alignment.Center
                ) { Icon(CinemaIcons.Tick, null, tint = Color.White, modifier = Modifier.size(9.5.dp)) }
            }
        }
        Text(
            name,
            style = text(11.5f, 14f, FontWeight.Medium),
            color = if (focused) Color.White else Color.White.copy(alpha = 0.5f),
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp).graphicsLayer { translationY = 4.5.dp.toPx() * lift.value }
        )
    }
}
