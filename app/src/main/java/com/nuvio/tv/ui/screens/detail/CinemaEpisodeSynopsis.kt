package com.nuvio.tv.ui.screens.detail

import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.ui.components.ImdbRatingSourceLabel
import com.nuvio.tv.ui.components.NuvioDialogWindow
import com.kyant.backdrop.backdrops.layerBackdrop
import com.nuvio.tv.ui.components.glassPanel
import com.nuvio.tv.ui.components.liquidGlass
import com.nuvio.tv.ui.components.pageStill
import com.nuvio.tv.ui.components.rememberGlassSnapshot
import com.nuvio.tv.ui.components.rememberLiquidGlassBackdrop
import com.nuvio.tv.ui.screens.ambient.AmbientDialogEffect
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.rememberSmoothScroller
import java.util.Locale

private val CardWidth = 720.dp
private val StillHeight = 270.dp
private val CardShape = RoundedCornerShape(28.dp)
private val Eyebrow = cinemaText(12.5f, 16f, FontWeight.SemiBold)
private val Headline = cinemaText(26f, 31f, FontWeight.Bold)
private val Fact = cinemaText(13.5f, 18f, FontWeight.SemiBold)
private val Body = cinemaText(16f, 25f)
private val Hint = cinemaText(11.5f, 15f)

/**
 * The whole description of an episode, in Cinema's glass: the episode's picture fills the screen
 * blurred, and a card of liquid glass carries the sharp still, the name, the air date, IMDb rating and
 * runtime, then the text. Up and Down scroll a long description; Back closes it.
 */
@Composable
internal fun CinemaEpisodeSynopsis(
    eyebrow: String,
    title: String,
    description: String,
    thumbnail: String?,
    released: String?,
    runtimeMinutes: Int?,
    imdbRating: Double?,
    onDismiss: () -> Unit
) {
    NuvioDialogWindow(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        val window = (LocalView.current.parent as? DialogWindowProvider)?.window
        SideEffect {
            window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window?.setWindowAnimations(0)
        }
        AmbientDialogEffect(onDismiss)

        val context = LocalContext.current
        val density = LocalDensity.current
        val configuration = LocalConfiguration.current
        val glass = rememberGlassSnapshot(active = true)
        val scale = remember { Animatable(0.92f) }
        val fade = remember { Animatable(0f) }
        LaunchedEffect(Unit) { scale.animateTo(1f, spring(dampingRatio = 0.8f, stiffness = 520f)) }
        LaunchedEffect(Unit) { fade.animateTo(1f, CinemaTokens.libraryFade) }

        val url = remember(thumbnail) { episodeOverlayBackdropUrl(thumbnail) }
        val (screenW, screenH) = remember(configuration, density) {
            with(density) {
                configuration.screenWidthDp.dp.roundToPx() to configuration.screenHeightDp.dp.roundToPx()
            }
        }
        val blurred = remember(url, screenW, screenH) {
            url?.let { episodeOverlayBackdropRequest(context, it, screenW, screenH, blur = true) }
        }
        val sharp = remember(url) {
            url?.let {
                with(density) {
                    episodeOverlayBackdropRequest(context, it, CardWidth.roundToPx(), StillHeight.roundToPx())
                }
            }
        }

        val liquid = rememberLiquidGlassBackdrop()
        val scrollState = rememberScrollState()
        val scroller = rememberSmoothScroller(scrollState)
        val textFocus = remember { FocusRequester() }
        LaunchedEffect(Unit) { runCatching { textFocus.requestFocus() } }

        Box(Modifier.fillMaxSize().graphicsLayer { alpha = fade.value }) {
            // The episode's own picture, blurred and dimmed, behind everything. Without one it is the
            // page. The card's glass is made from this layer.
            Box(Modifier.fillMaxSize().then(if (liquid != null) Modifier.layerBackdrop(liquid) else Modifier)) {
                if (blurred != null) {
                    AsyncImage(
                        model = blurred,
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier.fillMaxSize().graphicsLayer { alpha = 0.55f }
                    )
                } else {
                    Box(Modifier.fillMaxSize().pageStill(glass))
                }
                Box(
                    Modifier.fillMaxSize().drawBehind {
                        drawRect(
                            Brush.radialGradient(
                                listOf(Color.Black.copy(alpha = 0.35f), Color.Black.copy(alpha = 0.8f)),
                                center = center,
                                radius = size.maxDimension * 0.7f
                            )
                        )
                    }
                )
            }

            Column(
                Modifier
                    .align(Alignment.Center)
                    .width(CardWidth)
                    .heightIn(max = configuration.screenHeightDp.dp - 72.dp)
                    .graphicsLayer {
                        scaleX = scale.value
                        scaleY = scale.value
                    }
                    .then(
                        // Liquid glass over the picture. Where that is not available the card is a
                        // frosted pane of the still, or the app's glass over the page.
                        if (liquid != null) {
                            // Kept, as a new one would be blurred anew.
                            remember(liquid) {
                                Modifier.liquidGlass(liquid, CardShape, tint = Color.White.copy(alpha = 0.10f))
                            }
                        } else if (blurred != null) {
                            Modifier
                                .clip(CardShape)
                                .background(Color.White.copy(alpha = 0.07f))
                                .background(Color.Black.copy(alpha = 0.35f))
                                .border(1.5.dp, Color.White.copy(alpha = 0.18f), CardShape)
                        } else {
                            Modifier.glassPanel(glass, CardShape)
                        }
                    )
            ) {
                // The still, fading into the glass, with the episode's name over it.
                Box(Modifier.fillMaxWidth().height(if (sharp != null) StillHeight else 120.dp)) {
                    if (sharp != null) {
                        AsyncImage(
                            model = sharp,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier
                                .fillMaxSize()
                                .clip(RoundedCornerShape(topStart = 28.dp, topEnd = 28.dp))
                                .drawWithContent {
                                    drawContent()
                                    drawRect(
                                        Brush.verticalGradient(
                                            0f to Color.Transparent,
                                            0.45f to Color.Black.copy(alpha = 0.15f),
                                            1f to Color.Black.copy(alpha = 0.85f)
                                        )
                                    )
                                }
                        )
                    }
                    Column(
                        Modifier.align(Alignment.BottomStart).padding(horizontal = 30.dp, vertical = 18.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            eyebrow.uppercase(Locale.getDefault()),
                            style = Eyebrow,
                            color = Color.White.copy(alpha = 0.75f),
                            maxLines = 1
                        )
                        Text(
                            title,
                            style = Headline.copy(textDirection = title.contentTextDirection()),
                            color = Color.White,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                        SynopsisFacts(released, runtimeMinutes, imdbRating)
                    }
                }

                // The description, scrolled by Up and Down.
                Box(
                    Modifier
                        .weight(1f, fill = false)
                        .fillMaxWidth()
                        .scrollbar(scrollState)
                        .onPreviewKeyEvent { event ->
                            when {
                                event.type != KeyEventType.KeyDown -> false
                                event.key == Key.DirectionDown && scrollState.value < scrollState.maxValue -> {
                                    scroller.scrollBy(220f); true
                                }
                                event.key == Key.DirectionUp && scrollState.value > 0 -> {
                                    scroller.scrollBy(-220f); true
                                }
                                // Nothing else to move to: keep focus on the text.
                                event.key == Key.DirectionDown || event.key == Key.DirectionUp ||
                                    event.key == Key.DirectionLeft || event.key == Key.DirectionRight -> true
                                else -> false
                            }
                        }
                        .focusRequester(textFocus)
                        .focusable()
                        .verticalScroll(scrollState)
                ) {
                    Text(
                        description,
                        style = Body.copy(textDirection = description.contentTextDirection()),
                        color = Color.White.copy(alpha = 0.88f),
                        modifier = Modifier.padding(start = 30.dp, end = 36.dp, top = 18.dp, bottom = 8.dp)
                    )
                }
                Text(
                    stringResource(R.string.hero_synopsis_dismiss_hint),
                    style = Hint,
                    color = CinemaTokens.TextSecondary,
                    modifier = Modifier.padding(start = 30.dp, end = 30.dp, top = 6.dp, bottom = 18.dp)
                )
            }
        }
    }
}

@Composable
private fun SynopsisFacts(released: String?, runtimeMinutes: Int?, imdbRating: Double?) {
    val date = remember(released) { released?.let(::cinemaDate) }
    val score = remember(imdbRating) {
        imdbRating?.takeIf { it > 0 }?.let { String.format(Locale.getDefault(), "%.1f", it) }
    }
    val length = remember(runtimeMinutes) { runtimeMinutes?.takeIf { it > 0 }?.let { minutes(it.toLong()) } }
    if (date == null && score == null && length == null) return
    val strong = Color.White
    val dot = Color.White.copy(alpha = 0.5f)
    Row(
        Modifier.padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        var first = true
        fun separator(): Boolean = (!first).also { first = false }
        if (date != null) {
            separator()
            Text(date, style = Fact, color = strong, maxLines = 1)
        }
        if (score != null) {
            if (separator()) Text("·", style = Fact, color = dot)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                ImdbRatingSourceLabel(
                    logoModifier = Modifier.width(34.dp).height(17.dp),
                    textStyle = Fact,
                    textColor = strong
                )
                Text(score, style = Fact, color = strong, maxLines = 1)
            }
        }
        if (length != null) {
            if (separator()) Text("·", style = Fact, color = dot)
            Text(length, style = Fact, color = strong, maxLines = 1)
        }
    }
}

/** A thin bar on the right edge while the text is longer than the card. */
private fun Modifier.scrollbar(state: ScrollState): Modifier = drawWithContent {
    drawContent()
    val max = state.maxValue.toFloat()
    if (max <= 0f) return@drawWithContent
    val inset = 10.dp.toPx()
    val track = (size.height - inset * 2f).coerceAtLeast(0f)
    val thumb = (track * size.height / (size.height + max)).coerceIn(28.dp.toPx().coerceAtMost(track), track)
    val top = inset + (track - thumb) * (state.value / max)
    val x = size.width - 14.dp.toPx()
    drawLine(Color.White.copy(alpha = 0.08f), Offset(x, inset), Offset(x, size.height - inset), 2.dp.toPx(), StrokeCap.Round)
    drawLine(Color.White.copy(alpha = 0.45f), Offset(x, top), Offset(x, top + thumb), 2.5.dp.toPx(), StrokeCap.Round)
}
