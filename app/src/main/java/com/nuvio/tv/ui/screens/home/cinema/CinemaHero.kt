package com.nuvio.tv.ui.screens.home.cinema

import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.draw.drawWithContent
import kotlin.math.roundToInt
import coil3.toBitmap
import coil3.transform.Transformation
import coil3.request.transformations
import coil3.request.SuccessResult
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.CompositingStrategy
import android.os.Build
import android.graphics.Shader
import android.graphics.RectF
import android.graphics.Paint
import android.graphics.LinearGradient
import android.graphics.Bitmap
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.Immutable
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import com.nuvio.tv.ui.theme.CinemaGlyphs
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.SingletonImageLoader
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.R
import com.nuvio.tv.data.mediaserver.ServerItemRef
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.core.player.BackgroundTrailerRequest
import com.nuvio.tv.core.player.LocalBackgroundTrailerController
import com.nuvio.tv.core.player.LocalTrailerPlayerPool
import com.nuvio.tv.ui.components.BackgroundTrailerRequestEffect
import com.nuvio.tv.ui.components.PillIcon
import com.nuvio.tv.ui.components.PillText
import com.nuvio.tv.ui.components.glass
import com.nuvio.tv.ui.components.heroAgeRatingBadgeText
import com.nuvio.tv.ui.theme.CinemaDevice
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.StableList
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.formatHeroRuntime
import com.nuvio.tv.ui.util.localizedContentType
import com.nuvio.tv.ui.util.localizedGenreLabel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import androidx.compose.runtime.snapshotFlow

internal const val CINEMA_PREVIEW_OWNER = "cinema_home_hero"
private const val AUTO_ADVANCE_MS = 10_000L
private const val TRAILER_LOOKUP_DELAY_MS = 500L
private const val TRAILER_START_TIMEOUT_MS = 20_000L
/** How far a banner picture travels while the edge between two of them crosses the screen. */
private const val PICTURE_DRIFT = 0.19f
private const val BACKDROP_REQUEST_WIDTH = 1280
private const val BACKDROP_REQUEST_HEIGHT = 720
private val YEAR_REGEX = Regex("""\b(19|20)\d{2}\b""")

private const val BUTTON_PLAY = 0
private const val BUTTON_LIBRARY = 1
private const val BUTTON_DETAILS = 2
private const val BUTTON_NEXT = 3
private const val BUTTON_PROFILE = 4

/** The active profile as shown in the corner of the hero. */
@Immutable
class CinemaProfile(
    val name: String,
    val colorHex: String,
    val avatarImageUrl: String?,
    val avatarId: String?,
    val defaultImage: String?,
    val onChooseAvatar: (String?) -> Unit,
    val onSwitch: () -> Unit,
    val onOpenSidebar: () -> Unit
)

/** What a page tells the place label in the corner of the screen. */
class CinemaPlace {
    /** The page has scrolled on or opened something of its own, so the label steps aside. */
    var hidden by mutableStateOf(false)
    /** Focus is on the label. */
    var labelFocused by mutableStateOf(false)
}

val LocalCinemaPlace = androidx.compose.runtime.staticCompositionLocalOf { CinemaPlace() }

/** Null when the app has no profile to show. */
val LocalCinemaProfile = compositionLocalOf<CinemaProfile?> { null }

/**
 * The full-screen carousel at the top of the Cinema home. Only the text, buttons and page dots are
 * here; the picture is [CinemaHeroBackdrop], which stays behind the rows while they scroll.
 *
 * The whole hero is one focus target and tracks which button is highlighted itself. Moving past the
 * last button pages to the next title, moving before the first pages back, and Left on the first
 * title is left unhandled so the sidebar opens. Up reaches the place label in the corner, which the
 * sidebar draws.
 */
@Composable
internal fun CinemaHero(
    items: StableList<MetaPreview>,
    height: Dp,
    initialActiveIndex: Int,
    showImdbRatings: Boolean,
    isInLibrary: (MetaPreview) -> Boolean,
    scrollFraction: State<Float>,
    tmdbTrailersEnabled: Boolean,
    trailerPreviewUrls: Map<String, String>,
    trailerPreviewAudioUrls: Map<String, String>,
    onRequestTrailerPreview: (MetaPreview) -> Unit,
    onPlay: (MetaPreview) -> Unit,
    onToggleLibrary: (MetaPreview) -> Unit,
    onOpenDetails: (MetaPreview) -> Unit,
    onItemFocus: (MetaPreview) -> Unit,
    onActiveItemChanged: (MetaPreview) -> Unit,
    onFocusChanged: (Boolean) -> Unit,
    focusRequester: FocusRequester?,
    modifier: Modifier = Modifier
) {
    if (items.isEmpty()) return

    var activeIndex by remember { mutableIntStateOf(initialActiveIndex.coerceIn(0, items.size - 1)) }
    val index = activeIndex.coerceIn(0, items.size - 1)
    val item = items[index]
    var selectedButton by remember { mutableIntStateOf(BUTTON_PLAY) }
    var focused by remember { mutableStateOf(false) }
    var pressed by remember { mutableStateOf(false) }
    // Set while the sidebar is open from the picture, so closing it comes back here.
    var returnToProfile by remember { mutableStateOf(false) }
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val profile = LocalCinemaProfile.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val trailerController = LocalBackgroundTrailerController.current
    val trailerDelaySeconds = LocalTrailerPlayerPool.current?.startDelaySeconds?.collectAsState()?.value ?: 0
    // Focus has rested on the title long enough to look its trailer up, and then to play it.
    var trailerWanted by remember(item.id) { mutableStateOf(false) }
    var trailerReady by remember(item.id) { mutableStateOf(false) }
    var trailerEnded by remember(item.id) { mutableStateOf(false) }

    val latestItem by rememberUpdatedState(item)
    val latestOnPlay by rememberUpdatedState(onPlay)
    val latestOnToggleLibrary by rememberUpdatedState(onToggleLibrary)
    val latestOnOpenDetails by rememberUpdatedState(onOpenDetails)
    val latestOnItemFocus by rememberUpdatedState(onItemFocus)
    val latestOnActiveItemChanged by rememberUpdatedState(onActiveItemChanged)

    LaunchedEffect(index, items) { latestOnActiveItemChanged(item) }
    LaunchedEffect(item.id, focused, selectedButton, trailerDelaySeconds) {
        trailerWanted = false
        trailerReady = false
        if (!focused || selectedButton == BUTTON_PROFILE) return@LaunchedEffect
        delay(TRAILER_LOOKUP_DELAY_MS)
        trailerWanted = true
        delay((trailerDelaySeconds * 1000L - TRAILER_LOOKUP_DELAY_MS).coerceAtLeast(0L))
        trailerReady = true
    }
    val latestOnRequestTrailerPreview by rememberUpdatedState(onRequestTrailerPreview)
    val directTrailerUrl = remember(item) {
        (item.trailers.firstNotNullOfOrNull { it.url?.trim()?.takeIf(String::isNotEmpty) }
            ?: item.trailerUrls.firstOrNull { it.startsWith("http", ignoreCase = true) })
            ?.takeIf { it.startsWith("http", ignoreCase = true) }
    }
    // With TMDB's trailers on, the title's trailer is looked up there first; the lookup itself falls
    // back to the title's own trailers, so the direct one isn't started while it runs.
    val lookUpTrailer = tmdbTrailersEnabled && !ServerItemRef.isServerId(item.id)
    val lookedUpTrailerUrl = if (lookUpTrailer) trailerPreviewUrls[item.id] else null
    LaunchedEffect(item.id, lookUpTrailer, trailerWanted, lookedUpTrailerUrl == null) {
        if (lookUpTrailer && trailerWanted && lookedUpTrailerUrl == null) latestOnRequestTrailerPreview(latestItem)
    }
    val trailerUrl = if (lookUpTrailer) lookedUpTrailerUrl else directTrailerUrl
    val trailerAudioUrl = if (lookUpTrailer) trailerPreviewAudioUrls[item.id] else null
    val trailerRequest = remember(item.id, trailerUrl, trailerAudioUrl, trailerReady, trailerEnded, focused, selectedButton) {
        if (trailerReady && !trailerEnded && focused && selectedButton != BUTTON_PROFILE && trailerUrl != null) {
            BackgroundTrailerRequest(
                videoUrl = trailerUrl,
                audioUrl = trailerAudioUrl,
                muted = true,
                alpha = { 1f },
                onEnded = { trailerEnded = true }
            )
        } else null
    }
    if (trailerController != null) {
        BackgroundTrailerRequestEffect(trailerController, CINEMA_PREVIEW_OWNER, trailerRequest)
    }
    val playing = trailerRequest != null && trailerController?.isRenderingFor(CINEMA_PREVIEW_OWNER) == true
    val foreground = animateFloatAsState(
        if (playing && selectedButton == BUTTON_PLAY) 0f else 1f,
        tween(300, delayMillis = if (playing && selectedButton == BUTTON_PLAY) 3_000 else 0),
        label = "previewForeground"
    )
    // A trailer that never gets a picture on screen must not hold the hero on its title.
    LaunchedEffect(trailerRequest, playing) {
        if (trailerRequest == null || playing) return@LaunchedEffect
        delay(TRAILER_START_TIMEOUT_MS)
        trailerEnded = true
    }
    // The title has a trailer that is playing or still waiting for its delay to pass.
    val awaitingTrailer by rememberUpdatedState(trailerController != null && trailerUrl != null && !trailerEnded)
    LaunchedEffect(index, focused) { if (focused) latestOnItemFocus(item) }
    LaunchedEffect(index, focused, items.size, selectedButton == BUTTON_PROFILE) {
        if (!focused || selectedButton == BUTTON_PROFILE || items.size <= 1) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            delay(AUTO_ADVANCE_MS)
            snapshotFlow { awaitingTrailer }.first { !it }
            activeIndex = (index + 1) % items.size
        }
    }

    fun runSelected(button: Int) {
        when (button) {
            BUTTON_PLAY -> latestOnPlay(latestItem)
            BUTTON_LIBRARY -> latestOnToggleLibrary(latestItem)
            BUTTON_NEXT -> activeIndex = (index + 1) % items.size
            BUTTON_PROFILE -> profile?.let {
                returnToProfile = true
                it.onOpenSidebar()
            }
            else -> latestOnOpenDetails(latestItem)
        }
    }

    /** Returns false when there is nowhere to go, so the key reaches the sidebar handler. */
    fun move(delta: Int): Boolean {
        // Nothing sits beside the profile picture; toward the start still opens the sidebar.
        if (selectedButton == BUTTON_PROFILE) return delta > 0
        val next = selectedButton + delta
        return when {
            next in BUTTON_PLAY..(if (items.size > 1) BUTTON_NEXT else BUTTON_DETAILS) -> { selectedButton = next; true }
            delta > 0 -> {
                if (items.size > 1) {
                    activeIndex = (index + 1) % items.size
                }
                true
            }
            index > 0 -> { activeIndex = index - 1; true }
            else -> false
        }
    }

    val playLabel = stringResource(R.string.hero_play)
    val inLibrary = isInLibrary(item)
    val libraryLabel = stringResource(
        if (inLibrary) R.string.hero_remove_from_library else R.string.hero_add_to_library
    )
    val profileLabel = stringResource(R.string.cinema_switch_profile)
    val place = LocalCinemaPlace.current
    LaunchedEffect(place, focused, selectedButton) { place.labelFocused = focused && selectedButton == BUTTON_PROFILE }
    androidx.compose.runtime.DisposableEffect(place) { onDispose { place.labelFocused = false } }
    // The buttons go out and come back with the text when the title changes.
    val buttonsIn = remember { Animatable(1f) }
    var buttonsFor by remember { mutableStateOf(item.id) }
    LaunchedEffect(item.id) {
        if (buttonsFor == item.id) return@LaunchedEffect
        buttonsFor = item.id
        buttonsIn.animateTo(0f, tween(120))
        buttonsIn.animateTo(1f, tween(350, delayMillis = 180))
    }
    val detailsLabel = stringResource(R.string.cw_action_go_to_details)

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    if (!it.isFocused) {
                        pressed = false
                        if (selectedButton == BUTTON_PROFILE) selectedButton = BUTTON_PLAY
                    } else if (returnToProfile) {
                        returnToProfile = false
                        selectedButton = BUTTON_PROFILE
                    }
                    onFocusChanged(it.isFocused)
                }
            }
            .onKeyEvent { event ->
                val native = event.nativeKeyEvent
                val down = native.action == AndroidKeyEvent.ACTION_DOWN
                when (native.keyCode) {
                    AndroidKeyEvent.KEYCODE_DPAD_RIGHT -> down && move(if (isRtl) -1 else 1)
                    AndroidKeyEvent.KEYCODE_DPAD_LEFT -> down && move(if (isRtl) 1 else -1)
                    AndroidKeyEvent.KEYCODE_DPAD_UP -> if (down && profile != null && selectedButton != BUTTON_PROFILE) {
                        selectedButton = BUTTON_PROFILE
                        profile.onOpenSidebar()
                        true
                    } else {
                        false
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_DOWN -> if (down && selectedButton == BUTTON_PROFILE) {
                        selectedButton = BUTTON_PLAY
                        true
                    } else {
                        false
                    }
                    AndroidKeyEvent.KEYCODE_DPAD_CENTER,
                    AndroidKeyEvent.KEYCODE_ENTER,
                    AndroidKeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        if (down) {
                            if (native.repeatCount == 0) pressed = true
                        } else if (pressed) {
                            // Only a press that began here counts, not one released onto the hero.
                            pressed = false
                            runSelected(selectedButton)
                        }
                        true
                    }
                    else -> false
                }
            }
            .focusable()
            .semantics {
                role = Role.Button
                contentDescription = item.name
                onClick(label = playLabel) { latestOnPlay(latestItem); true }
                customActions = listOfNotNull(
                    profile?.let { CustomAccessibilityAction(profileLabel) { it.onSwitch(); true } },
                    CustomAccessibilityAction(libraryLabel) { latestOnToggleLibrary(latestItem); true },
                    CustomAccessibilityAction(detailsLabel) { latestOnOpenDetails(latestItem); true }
                )
            }
            .graphicsLayer {
                alpha = foreground.value
                // Leaves with the picture, which moves a little faster than the rows.
                translationY = -60.dp.toPx() * scrollFraction.value.coerceAtMost(1f)
            }
    ) {
        Column(
            modifier = Modifier
                .align(Alignment.BottomStart)
                .padding(start = CinemaTokens.SideMargin, end = CinemaTokens.SideMargin, bottom = 51.5.dp)
        ) {
            AnimatedContent(
                targetState = item,
                contentKey = { it.id },
                transitionSpec = {
                    fadeIn(tween(350, delayMillis = 300))
                        .togetherWith(fadeOut(tween(120)))
                        .using(SizeTransform(clip = false) { _, _ -> tween(0) })
                },
                contentAlignment = Alignment.BottomStart,
                label = "cinemaHeroText"
            ) { shown -> HeroText(shown, showImdbRatings) }

            Spacer(Modifier.height(16.5.dp))
            Row(
                modifier = Modifier.graphicsLayer {
                    alpha = buttonsIn.value
                    compositingStrategy = CompositingStrategy.ModulateAlpha
                },
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                HeroButton(CinemaGlyphs.Play, playLabel, focused && selectedButton == BUTTON_PLAY, pressed)
                HeroButton(
                    if (inLibrary) CinemaGlyphs.Tick else CinemaGlyphs.Plus,
                    null,
                    focused && selectedButton == BUTTON_LIBRARY,
                    pressed
                )
                HeroButton(CinemaGlyphs.Info, null, focused && selectedButton == BUTTON_DETAILS, pressed)
                if (items.size > 1) NextArrow(focused && selectedButton == BUTTON_NEXT, pressed)
            }
        }
        if (items.size > 1) {
            PageDots(
                count = items.size,
                active = index,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(bottom = 16.dp)
            )
        }
    }
}

@Composable
private fun HeroText(item: MetaPreview, showImdbRatings: Boolean) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var logoFailed by remember(item.logo) { mutableStateOf(false) }
    val logoModel = remember(item.logo, density) {
        item.logo?.takeIf { it.isNotBlank() }?.let { url ->
            with(density) {
                ImageRequest.Builder(context)
                    .data(url)
                    .crossfade(false)
                    .size(260.dp.roundToPx(), 85.dp.roundToPx())
                    .build()
            }
        }
    }
    val meta = remember(item, showImdbRatings, context) {
        listOfNotNull(
            localizedContentType(context, item.apiType).takeIf { it.isNotBlank() },
            item.genres.firstOrNull()?.takeIf { it.isNotBlank() }?.let { localizedGenreLabel(context, it) },
            item.releaseInfo?.let { YEAR_REGEX.find(it)?.value },
            formatHeroRuntime(item.runtime),
            item.imdbRating?.takeIf { showImdbRatings }?.let { String.format(java.util.Locale.US, "IMDb %.1f", it) }
        ).joinToString(" · ")
    }
    val ageRating = remember(item.ageRating) { heroAgeRatingBadgeText(item.ageRating) }

    Column(modifier = Modifier.width(380.dp)) {
        if (logoModel != null && !logoFailed) {
            AsyncImage(
                model = logoModel,
                contentDescription = item.name,
                onError = { logoFailed = true },
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                modifier = Modifier
                    .widthIn(max = 260.dp)
                    .fillMaxWidth()
                    .height(85.dp)
            )
        } else {
            Text(
                text = item.name,
                style = cinemaText(37f, 40f, FontWeight.Bold).copy(
                    textDirection = item.name.contentTextDirection()
                ),
                color = CinemaTokens.TextPrimary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(Modifier.height(9.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = meta,
                style = cinemaText(12.5f, 16f),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false)
            )
            if (ageRating != null) {
                Spacer(Modifier.width(10.dp))
                Text(
                    text = ageRating,
                    style = MaterialTheme.typography.labelSmall,
                    color = CinemaTokens.TextPrimary,
                    maxLines = 1,
                    modifier = Modifier
                        .glass(RoundedCornerShape(5.dp))
                        .padding(horizontal = 7.dp, vertical = 2.dp)
                )
            }
        }
        item.description?.takeIf { it.isNotBlank() }?.let { description ->
            Spacer(Modifier.height(9.dp))
            Text(
                text = description,
                style = cinemaText(12.5f, 16.5f, FontWeight.Normal).copy(
                    textDirection = description.contentTextDirection()
                ),
                color = Color.White.copy(alpha = 0.6f),
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.width(320.dp)
            )
        }
    }
}

private val HeroButtonText = cinemaText(13.5f, 17f, FontWeight.Bold)

/** Clear glass at rest, white and a step larger under focus. */
@Composable
private fun HeroButton(icon: ImageVector, label: String?, highlighted: Boolean, pressed: Boolean) {
    CinemaPill(
        highlighted = highlighted,
        pressed = highlighted && pressed,
        modifier = if (label != null) Modifier.padding(horizontal = 22.dp) else Modifier.width(33.dp),
        virtualFocus = true
    ) { ink ->
        PillIcon(icon, ink, Modifier.size(if (label != null) 15.dp else 17.dp))
        if (label != null) {
            Spacer(Modifier.width(8.dp))
            PillText(label, HeroButtonText, ink, maxLines = 1)
        }
    }
}

@Composable
private fun NextArrow(highlighted: Boolean, pressed: Boolean) {
    CinemaPill(
        highlighted = highlighted,
        pressed = highlighted && pressed,
        modifier = Modifier.width(33.dp),
        virtualFocus = true
    ) { ink ->
        PillIcon(CinemaGlyphs.ChevronRight, ink, Modifier.size(17.dp))
    }
}

/** Page dots drawn in one canvas; the active one widens without any layout work. */
@Composable
private fun PageDots(count: Int, active: Int, modifier: Modifier = Modifier) {
    val dots = count.coerceAtMost(12)
    // Animate only the old and new dots, including the wrap from the last card to the first.
    val weights = List(dots) { index ->
        animateFloatAsState(if (index == active % dots) 1f else 0f, CinemaTokens.heroDot, label = "heroDot")
    }
    Canvas(modifier.size(width = (dots * 13 + 14).dp, height = 6.dp)) {
        val dot = 6.dp.toPx()
        val extra = 14.dp.toPx()
        val gap = 7.dp.toPx()
        var x = 0f
        for (i in 0 until dots) {
            val nearness = weights[i].value
            val width = dot + extra * nearness
            drawRoundRect(
                color = Color.White,
                alpha = lerp(0.35f, 1f, nearness),
                topLeft = Offset(x, 0f),
                size = Size(width, dot),
                cornerRadius = CornerRadius(dot / 2)
            )
            x += width + gap
        }
    }
}

/** The picture on screen, the one it is replacing, and the side it comes from (1 right, -1 left). */
@Immutable
private class HeroPictures(val current: ImageBitmap?, val previous: ImageBitmap?, val side: Int = 1)

/**
 * The hero picture. It fills the screen at rest, then goes up with the page, a little faster than
 * the rows, and gives up its lowest part to the page as they arrive.
 *
 * TV graphics chips have little to spare for full-screen layers, so the shading is painted into the
 * picture once, off the main thread. Changing titles slides an edge across the screen with one
 * picture on each side of it, so every pixel is still painted only once. At rest nothing
 * here asks for a new frame.
 */
@Composable
internal fun CinemaHeroBackdrop(
    activeItem: () -> MetaPreview?,
    nextItem: () -> MetaPreview?,
    scrollFraction: State<Float>,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val requestSize = remember(context) {
        if (CinemaDevice.isLowEnd(context)) 960 to 540 else BACKDROP_REQUEST_WIDTH to BACKDROP_REQUEST_HEIGHT
    }
    var pictures by remember { mutableStateOf(HeroPictures(null, null)) }
    // The picture at rest and where it lies, for a title opened from here to blend out of.
    var shownPicture by remember { mutableStateOf<Pair<String?, ImageBitmap?>>(null to null) }
    var heroBounds by remember { mutableStateOf<androidx.compose.ui.geometry.Rect?>(null) }
    androidx.compose.runtime.SideEffect {
        com.nuvio.tv.ui.navigation.HeroExpand.show(shownPicture.first, shownPicture.second, heroBounds)
    }
    androidx.compose.runtime.DisposableEffect(Unit) {
        onDispose { com.nuvio.tv.ui.navigation.HeroExpand.clear() }
    }
    val slide = remember { Animatable(1f) }
    // The lists behind these change when add-ons refresh, while the collector below lives on.
    val latestActive by rememberUpdatedState(activeItem)
    val latestNext by rememberUpdatedState(nextItem)

    LaunchedEffect(isRtl) {
        val loader = SingletonImageLoader.get(context)
        val shading = HeroShading(requestSize.first, requestSize.second, HERO_SHADE, isRtl)
        suspend fun load(url: String): ImageBitmap? {
            val request = ImageRequest.Builder(context)
                .data(url)
                .crossfade(false)
                .size(requestSize.first, requestSize.second)
                .transformations(shading)
                .build()
            return (loader.execute(request) as? SuccessResult)?.image?.toBitmap()?.asImageBitmap()
        }

        var shownUrl: String? = null
        var expectedNext: String? = null
        snapshotFlow { latestActive()?.backdropUrl to latestNext()?.backdropUrl }
            .collectLatest { (current, next) ->
                if (current != shownUrl) {
                    val picture = current?.takeIf { it.isNotBlank() }?.let { load(it) }
                    val forward = shownUrl == null || current == expectedNext
                    shownUrl = current
                    slide.snapTo(if (pictures.current == null) 1f else 0f)
                    pictures = HeroPictures(picture, pictures.current, if (forward != isRtl) 1 else -1)
                }
                expectedNext = next
                if (slide.value < 1f) slide.animateTo(1f, CinemaTokens.stage)
                pictures = HeroPictures(pictures.current, null)
                shownPicture = shownUrl to pictures.current
                // Ready the next one once the change is over, so decoding does not compete with it.
                if (!next.isNullOrBlank() && next != current) {
                    delay(if (CinemaDevice.isLowEnd(context)) 1800L else 600L)
                    if (scrollFraction.value <= 0f) load(next)
                }
            }
    }

    val travelPx = with(density) { 337.dp.toPx() }
    val trimPx = with(density) { 60.dp.toPx() }
    // Reuse the artwork display list while the shelf moves. Only the clip and
    // layer position change on vertical scroll, independently of banner slides.
    Canvas(modifier.fillMaxSize().onGloballyPositioned {
        heroBounds = it.boundsInWindow()
    }.drawWithContent {
        val fraction = scrollFraction.value
        val bottom = size.height - (travelPx * fraction).roundToInt() - trimPx * fraction.coerceAtMost(1f)
        if (bottom > 0f) clipRect(bottom = bottom) { this@drawWithContent.drawContent() }
    }.graphicsLayer {
        translationY = -(travelPx * scrollFraction.value).roundToInt().toFloat()
    }) {
        val target = IntSize(size.width.roundToInt(), size.height.roundToInt())
        val progress = slide.value.coerceIn(0f, 1f)
        val shown = pictures
        fun part(picture: ImageBitmap?, from: Float, to: Float, shift: Float) {
            if (picture == null || to <= from) return
            clipRect(from, 0f, to, size.height) {
                drawImage(picture, dstOffset = IntOffset(shift.roundToInt(), 0), dstSize = target)
            }
        }
        if (progress >= 1f) {
            part(shown.current, 0f, size.width, 0f)
        } else {
            val drift = size.width * PICTURE_DRIFT * shown.side
            val edge = if (shown.side > 0) size.width * (1f - progress) else size.width * progress
            val (oldLeft, oldRight) = if (shown.side > 0) 0f to edge else edge to size.width
            val (newLeft, newRight) = if (shown.side > 0) edge to size.width else 0f to edge
            part(shown.previous, oldLeft, oldRight, -drift * progress)
            part(shown.current, newLeft, newRight, drift * (1f - progress))
        }
    }
}

private const val HERO_SHADE = 0xFF08090B.toInt()

/** Crops the picture to the screen's shape and paints the shading the text and rows sit on. */
private class HeroShading(
    private val width: Int,
    private val height: Int,
    private val background: Int,
    private val isRtl: Boolean
) : Transformation() {
    override val cacheKey = "cinemaHero-$width-$height-$background-$isRtl"

    override suspend fun transform(input: Bitmap, size: coil3.size.Size): Bitmap {
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(output)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG or Paint.DITHER_FLAG)
        val scale = maxOf(width / input.width.toFloat(), height / input.height.toFloat())
        val left = (width - input.width * scale) / 2f
        canvas.drawColor(background)
        canvas.drawBitmap(input, null, RectF(left, 0f, left + input.width * scale, input.height * scale), paint)

        fun shade(alpha: Float) = (background and 0x00FFFFFF) or ((alpha * 255).roundToInt() shl 24)
        val w = width.toFloat()
        val h = height.toFloat()
        paint.shader = LinearGradient(
            if (isRtl) w else 0f, 0f, if (isRtl) 0f else w, 0f,
            intArrayOf(shade(0.82f), shade(0.35f), shade(0f)), floatArrayOf(0f, 0.42f, 0.66f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        paint.shader = LinearGradient(
            0f, 0f, 0f, h,
            intArrayOf(shade(0f), shade(0.72f), shade(1f)), floatArrayOf(0.44f, 0.76f, 0.96f), Shader.TileMode.CLAMP
        )
        canvas.drawRect(0f, 0f, w, h, paint)
        // Kept in graphics memory: no copy on the Java side and no upload on the first frame.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            output.copy(Bitmap.Config.HARDWARE, false)?.let { output.recycle(); return it }
        }
        return output
    }
}
