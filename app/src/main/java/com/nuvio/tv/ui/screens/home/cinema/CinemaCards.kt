package com.nuvio.tv.ui.screens.home.cinema

import android.content.Context
import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import com.nuvio.tv.core.image.rememberImageRevalidationKey
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PLACEHOLDER_IMAGE_URL
import com.nuvio.tv.ui.components.LightweightBoxCard
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.WatchedMarker
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.InterFamily
import com.nuvio.tv.ui.util.localizedContentType
import com.nuvio.tv.ui.util.localizedGenreLabel
import com.nuvio.tv.ui.util.rememberLongPressKeyTracker
import kotlin.math.roundToInt

/** The kinds of catalogue row on the Cinema home. */
internal enum class CinemaRowKind {
    /** Posters that grow taller under focus and say what they are. */
    GROWING,
    /** A ranking: a large number on the poster, its genre along the bottom. */
    NUMBERED,
    /** Three large cards to a screen, with the title's own lettering. */
    FEATURE,
    /** Posters with their release date along the bottom. */
    DATED,
    /** Wide pictures with the name on them. */
    WIDE;

    fun cardWidth(poster: PosterCardStyle): Dp = when (this) {
        FEATURE -> CinemaCardSize.FeatureWidth
        WIDE -> CinemaCardSize.WideWidth
        else -> poster.width
    }

    fun cardHeight(poster: PosterCardStyle): Dp = when (this) {
        FEATURE -> CinemaCardSize.FeatureHeight
        WIDE -> CinemaCardSize.WideHeight
        else -> poster.height
    }
}

internal object CinemaCardSize {
    val FeatureWidth = 280.dp
    val FeatureHeight = 349.5.dp
    val WideWidth = 205.dp
    val WideHeight = 139.5.dp
    /** Landscape posters (Related, collection, Discover, Library): larger, and 16:9 like the art. */
    val LandscapeWidth = 320.dp
    val LandscapeHeight = 180.dp
    const val POSTER_SCALE = 1.0875f
    const val FEATURE_SCALE = 1.0625f
    const val WIDE_SCALE = 1.085f
    const val CONTINUE_SCALE = 1.125f
    /** How much taller a growing poster gets before it is scaled. */
    const val GROWTH = 26f / 390f
}

/**
 * The columns of a Cinema grid that is [available] wide, and the width its cards need to fill it:
 * as near as possible to [wanted], whatever the screen's width.
 */
internal fun fitCinemaCards(available: Dp, wanted: Dp): Pair<Int, Dp> {
    val gap = CinemaTokens.CardGap
    val columns = ((available + gap) / (wanted + gap)).roundToInt().coerceAtLeast(1)
    return columns to (available - gap * (columns - 1)) / columns
}

internal fun cinemaText(size: Float, line: Float, weight: FontWeight = FontWeight.Medium) = TextStyle(
    fontFamily = InterFamily,
    fontSize = size.sp,
    lineHeight = line.sp,
    fontWeight = weight
)

internal val CardCaption = cinemaText(10.5f, 14f)
internal val CardTitle = cinemaText(12.5f, 16.5f)
private val CaptionColor = Color.White.copy(alpha = 0.62f)
internal val CardBlank = Color(0xFF3A3B3B)
private val CardPlaceholder = ColorPainter(CardBlank)

private val CaptionShade = Brush.verticalGradient(
    0f to Color.Transparent,
    0.6f to Color.Black.copy(alpha = 0.6f),
    1f to Color.Black.copy(alpha = 0.9f)
)
private val GrownShade = Brush.verticalGradient(
    0f to Color.Transparent,
    0.45f to Color.Black.copy(alpha = 0.35f),
    1f to Color.Black.copy(alpha = 0.78f)
)
/** The number sits over a shaded corner. Its lower half picks up the artwork beneath it. */
@Composable
private fun BoxScope.PosterRank(rank: Int) {
    val density = LocalDensity.current
    val style = remember(density) {
        with(density) {
            TextStyle(
                brush = Brush.verticalGradient(
                    0f to Color.White.copy(alpha = 0.9f),
                    0.5f to Color.White.copy(alpha = 0.9f),
                    1f to Color.White.copy(alpha = 0.12f)
                ),
                fontFamily = InterFamily,
                fontSize = 38.sp,
                lineHeight = 48.sp,
                fontWeight = FontWeight.Bold,
                shadow = Shadow(Color.Black.copy(alpha = 0.20f), Offset(0f, 3.dp.toPx()), 6.dp.toPx())
            )
        }
    }
    Box(Modifier.fillMaxWidth().height(94.dp).drawWithCache {
        val shade = android.graphics.RadialGradient(
            0.06921f, 0.04614f, 0.57697f,
            intArrayOf(0x66000000, 0x3D000000, 0x33000000, 0x1A000000, 0x05000000, 0),
            floatArrayOf(0f, 0.20275f, 0.39889f, 0.59841f, 0.79883f, 1f),
            android.graphics.Shader.TileMode.CLAMP
        )
        val matrix = android.graphics.Matrix()
        matrix.setValues(floatArrayOf(
            0.46915f, -1.88563f, 0.124f,
            0.58877f, 0.66786f, -0.025f,
            0f, 0f, 1f
        ))
        matrix.postScale(size.width, size.height)
        if (layoutDirection == androidx.compose.ui.unit.LayoutDirection.Rtl) {
            matrix.postScale(-1f, 1f, size.width / 2f, 0f)
        }
        shade.setLocalMatrix(matrix)
        val paint = android.graphics.Paint().apply { shader = shade }
        onDrawBehind { drawContext.canvas.nativeCanvas.drawRect(0f, 0f, size.width, size.height, paint) }
    })
    val locale = androidx.compose.ui.platform.LocalConfiguration.current.locales[0]
    Text(
        text = remember(rank, locale) { java.text.NumberFormat.getIntegerInstance(locale).format(rank) },
        style = style,
        maxLines = 1,
        modifier = Modifier.align(Alignment.TopStart).padding(horizontal = 10.dp)
    )
}

/** A held Select (or Menu) opens the options; the release after it is not a click. */
@Composable
internal fun rememberHoldKeys(onHold: (() -> Unit)?): Modifier {
    if (onHold == null) return Modifier
    val tracker = rememberLongPressKeyTracker()
    val held = remember { booleanArrayOf(false) }
    return Modifier.onPreviewKeyEvent { event ->
        val native = event.nativeKeyEvent
        val up = native.action == AndroidKeyEvent.ACTION_UP
        if (!up && native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
            held[0] = true
            onHold()
            return@onPreviewKeyEvent true
        }
        if (tracker.handle(native, ::isSelect) { held[0] = true; onHold() }) {
            if (up) held[0] = false
            return@onPreviewKeyEvent true
        }
        if (up && held[0] && (isSelect(native.keyCode) || native.keyCode == AndroidKeyEvent.KEYCODE_MENU)) {
            held[0] = false
            return@onPreviewKeyEvent true
        }
        false
    }
}

private fun isSelect(code: Int) = code == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
    code == AndroidKeyEvent.KEYCODE_ENTER || code == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER

/**
 * Grows the card's own box by [amount] about its centre while the row keeps the resting size, so
 * only this card is measured again as it grows.
 */
private fun Modifier.growTaller(amount: State<Float>): Modifier = layout { measurable, constraints ->
    val extra = (constraints.maxHeight * CinemaCardSize.GROWTH * amount.value).roundToInt()
    val placeable = measurable.measure(
        Constraints.fixed(constraints.maxWidth, constraints.maxHeight + extra)
    )
    layout(constraints.maxWidth, constraints.maxHeight) { placeable.place(0, -extra / 2) }
}

/** One catalogue card in whichever form its row asks for. */
@Composable
internal fun CinemaCatalogCard(
    item: MetaPreview,
    kind: CinemaRowKind,
    rank: Int,
    posterStyle: PosterCardStyle,
    isWatched: Boolean,
    onFocus: (MetaPreview) -> Unit,
    onClick: () -> Unit,
    onHold: (() -> Unit)?,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier
) {
    val placeholder = item.poster == PLACEHOLDER_IMAGE_URL
    when (kind) {
        CinemaRowKind.FEATURE ->
            FeatureCard(item, placeholder, onFocus, onClick, onHold, focusRequester, modifier)
        CinemaRowKind.WIDE -> CinemaWideCard(
            name = item.name,
            picture = (item.background ?: item.landscapePoster ?: item.poster).takeUnless { placeholder },
            badge = remember(item.releaseInfo) {
                item.releaseInfo?.take(4)?.takeIf { it.length == 4 && it.all(Char::isDigit) }
            },
            detail = null,
            onFocus = { onFocus(item) },
            onClick = onClick,
            onHold = onHold,
            focusRequester = focusRequester,
            modifier = modifier,
            isWatched = isWatched
        )
        else -> PosterCard(
            remember(item) {
                if (item.posterShape == com.nuvio.tv.domain.model.PosterShape.LANDSCAPE && !item.rawPosterUrl.isNullOrBlank()) {
                    item.copy(poster = item.rawPosterUrl, posterShape = com.nuvio.tv.domain.model.PosterShape.POSTER)
                } else item
            },
            kind, rank, posterStyle, placeholder, isWatched, onFocus, onClick, onHold, focusRequester, modifier
        )
    }
}

@Composable
private fun PosterCard(
    item: MetaPreview,
    kind: CinemaRowKind,
    rank: Int,
    style: PosterCardStyle,
    placeholder: Boolean,
    isWatched: Boolean,
    onFocus: (MetaPreview) -> Unit,
    onClick: () -> Unit,
    onHold: (() -> Unit)?,
    focusRequester: FocusRequester,
    modifier: Modifier
) {
    var focused by remember { mutableStateOf(false) }
    val context = LocalContext.current
    val grows = kind == CinemaRowKind.GROWING
    val resizeOnFocus = grows && !com.nuvio.tv.ui.theme.CinemaDevice.isLowEnd(context)
    val growth = animateFloatAsState(if (grows && focused) 1f else 0f, CinemaTokens.cardFocus(grows && focused), label = "posterGrowth")
    val (widthPx, heightPx) = rememberPosterPixels(style)
    val revision = rememberImageRevalidationKey(item.poster)
    val request = remember(item.poster, widthPx, heightPx, revision) {
        posterRequest(context, item, widthPx, heightPx, revision)
    }
    val shape = remember(style.cornerRadius) { RoundedCornerShape(style.cornerRadius) }
    Box(modifier.size(style.width, style.height)) {
        LightweightBoxCard(
            onClick = onClick,
            shape = shape,
            containerColor = CardBlank,
            cinemaScale = CinemaCardSize.POSTER_SCALE,
            modifier = Modifier
                .then(if (resizeOnFocus) Modifier.growTaller(growth) else Modifier.fillMaxSize())
                .onFocusChanged {
                    if (focused != it.isFocused) {
                        focused = it.isFocused
                        if (it.isFocused) onFocus(item)
                    }
                }
                .then(rememberHoldKeys(onHold))
                .focusRequester(focusRequester)
        ) {
            CardPicture(request.takeUnless { placeholder || item.poster.isNullOrBlank() }, item.name)
            when (kind) {
                CinemaRowKind.NUMBERED -> {
                    PosterRank(rank)
                    if (!placeholder) {
                        val genre = remember(item, context) {
                            item.genres.firstOrNull()?.let { localizedGenreLabel(context, it) }.orEmpty()
                        }
                        if (genre.isNotBlank()) {
                            Text(
                                text = genre,
                                style = CardCaption,
                                color = Color.White.copy(alpha = 0.88f),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .background(CaptionShade)
                                    .padding(start = 5.dp, end = 5.dp, top = 24.dp, bottom = 7.5.dp)
                            )
                        }
                    }
                }
                CinemaRowKind.DATED ->
                    if (!placeholder) CardCaptionBar(remember(item, context) { releaseLine(context, item) }, focused)
                else -> if (focused && !placeholder) {
                    Text(
                        text = remember(item, context) { kindAndGenre(context, item, 1) },
                        style = GrownCaption,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .graphicsLayer { alpha = growth.value }
                            .background(GrownShade)
                            .padding(start = 5.dp, end = 5.dp, top = 40.dp, bottom = 6.5.dp)
                    )
                }
            }
            if (isWatched) {
                WatchedMarker(Modifier.align(Alignment.TopEnd).padding(7.dp), size = 17.dp, iconSize = 15.dp)
            }
        }
    }
}

private val GrownCaption = cinemaText(11f, 14.5f)
    .copy(color = Color.White.copy(alpha = 0.85f), textAlign = TextAlign.Center)

/** The pixel size posters are decoded at: their size when focused. */
@Composable
internal fun rememberPosterPixels(style: PosterCardStyle): Pair<Int, Int> {
    val density = LocalDensity.current
    return remember(style.width, style.height, density) {
        with(density) {
            (style.width.toPx() * CinemaCardSize.POSTER_SCALE).roundToInt().coerceAtLeast(1) to
                (style.height.toPx() * CinemaCardSize.POSTER_SCALE).roundToInt().coerceAtLeast(1)
        }
    }
}

@Composable
internal fun CardPicture(request: ImageRequest?, description: String?, modifier: Modifier = Modifier) {
    if (request == null) {
        Box(modifier.fillMaxSize().background(CardBlank).semantics {
            if (description != null) contentDescription = description
        }, contentAlignment = Alignment.Center) {
            if (!description.isNullOrBlank()) {
                Text(
                    text = description,
                    style = cinemaText(13f, 16f, FontWeight.SemiBold),
                    color = Color.White.copy(alpha = 0.88f),
                    maxLines = 4,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 10.dp)
                )
            }
        }
        return
    }
    AsyncImage(
        model = request,
        contentDescription = description,
        placeholder = CardPlaceholder,
        error = CardPlaceholder,
        contentScale = ContentScale.Crop,
        modifier = modifier.fillMaxSize()
    )
}

@Composable
private fun BoxScope.CardCaptionBar(text: String?, focused: Boolean) {
    if (text.isNullOrBlank()) return
    Text(
        text = text,
        style = CardCaption,
        color = if (focused) Color.White else CaptionColor,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .background(CaptionShade)
            .padding(start = 5.dp, end = 5.dp, top = 35.dp, bottom = 7.5.dp)
    )
}

@Composable
private fun FeatureCard(
    item: MetaPreview,
    placeholder: Boolean,
    onFocus: (MetaPreview) -> Unit,
    onClick: () -> Unit,
    onHold: (() -> Unit)?,
    focusRequester: FocusRequester,
    modifier: Modifier
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    val picture = item.backdropUrl
    val request = remember(picture, density) {
        with(density) {
            cardArtRequest(
                context, picture,
                CinemaCardSize.FeatureWidth.roundToPx(), CinemaCardSize.FeatureHeight.roundToPx(),
                shadeFrom = 0.5f, shadeTo = 0.9f
            )
        }
    }
    LightweightBoxCard(
        onClick = onClick,
        shape = FeatureShape,
        containerColor = CardBlank,
        cinemaScale = CinemaCardSize.FEATURE_SCALE,
        modifier = modifier
            .size(CinemaCardSize.FeatureWidth, CinemaCardSize.FeatureHeight)
            .onFocusChanged { if (it.isFocused) onFocus(item) }
            .then(rememberHoldKeys(onHold))
            .focusRequester(focusRequester)
    ) {
        CardPicture(request.takeUnless { placeholder || picture.isNullOrBlank() }, item.name)
        if (!placeholder) {
            Column(Modifier.align(Alignment.BottomStart).padding(start = 20.dp, end = 20.dp, bottom = 18.dp)) {
                TitleArt(item.name, item.logo, maxWidth = 160.dp, maxHeight = 55.dp, fontSize = 23f)
                Text(
                    text = remember(item, context) { kindAndGenre(context, item, 2) },
                    style = CardTitle.copy(fontWeight = FontWeight.Normal),
                    color = Color.White,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
        }
    }
}

private val FeatureShape = RoundedCornerShape(16.dp)
private val WideShape = RoundedCornerShape(11.dp)
private val BadgeShape = RoundedCornerShape(6.dp)

/** The title's own lettering, or its name where there is none. */
@Composable
internal fun TitleArt(
    name: String,
    logo: String?,
    maxWidth: Dp,
    maxHeight: Dp,
    fontSize: Float,
    modifier: Modifier = Modifier,
    alignment: Alignment = Alignment.BottomStart
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var failed by remember(logo) { mutableStateOf(false) }
    if (!logo.isNullOrBlank() && !failed) {
        val request = remember(logo, maxWidth, maxHeight, density) {
            with(density) {
                ImageRequest.Builder(context).data(logo).size(maxWidth.roundToPx(), maxHeight.roundToPx()).build()
            }
        }
        AsyncImage(
            model = request,
            contentDescription = null,
            onError = { failed = true },
            contentScale = ContentScale.Fit,
            alignment = alignment,
            modifier = modifier.widthIn(max = maxWidth).fillMaxWidth().height(maxHeight)
        )
    } else {
        Text(
            text = name,
            style = cinemaText(fontSize, fontSize * 1.1f, FontWeight.Bold),
            color = Color.White,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = modifier
        )
    }
}

/** A wide picture with its name, and optionally a badge or a second line. */
@Composable
internal fun CinemaWideCard(
    name: String,
    picture: String?,
    badge: String?,
    detail: String?,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onHold: (() -> Unit)?,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    detailIcon: ImageVector? = null,
    scale: Float = CinemaCardSize.WIDE_SCALE,
    isWatched: Boolean = false,
    width: Dp = CinemaCardSize.WideWidth,
    height: Dp = CinemaCardSize.WideHeight
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var focused by remember { mutableStateOf(false) }
    val request = remember(picture, density, width, height) {
        with(density) {
            cardArtRequest(
                context, picture,
                width.roundToPx(), height.roundToPx(),
                shadeFrom = 0.48f, shadeTo = 0.75f
            )
        }
    }
    LightweightBoxCard(
        onClick = onClick,
        shape = WideShape,
        containerColor = CardBlank,
        cinemaScale = scale,
        modifier = modifier
            .size(width, height)
            .onFocusChanged {
                if (focused != it.isFocused) {
                    focused = it.isFocused
                    if (it.isFocused) onFocus()
                }
            }
            .then(rememberHoldKeys(onHold))
            .focusRequester(focusRequester)
    ) {
        CardPicture(request.takeUnless { picture.isNullOrBlank() }, name)
        if (isWatched) {
            WatchedMarker(Modifier.align(Alignment.TopEnd).padding(9.dp), size = 17.dp, iconSize = 15.dp)
        }
        if (badge != null) {
            Text(
                text = badge,
                style = cinemaText(10.5f, 16.5f, FontWeight.SemiBold),
                color = Color.White,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(9.dp)
                    .background(Color(0xA6283240), BadgeShape)
                    .padding(horizontal = 5.dp)
            )
        }
        Column(Modifier.align(Alignment.BottomStart).padding(start = 9.dp, end = 9.dp, bottom = 7.dp)) {
            Text(name, style = CardTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (detail != null) {
                val ink = if (focused) Color.White else Color.White.copy(alpha = 0.6f)
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.5.dp)
                ) {
                    if (detailIcon != null) Icon(detailIcon, null, tint = ink, modifier = Modifier.size(10.dp))
                    Text(detail, style = CardCaption, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * The inside of a Continue Watching card: the picture, a play mark, how far along it is, and which
 * episode. The caller supplies the focusable card around it.
 */
@Composable
internal fun BoxScope.ContinueWatchingFace(
    picture: ImageRequest?,
    onPictureError: () -> Unit,
    name: String,
    progress: Float?,
    label: String,
    focused: Boolean
) {
    if (picture == null) {
        Box(Modifier.fillMaxSize().background(CardBlank))
    } else {
        AsyncImage(
            model = picture,
            contentDescription = name,
            placeholder = CardPlaceholder,
            error = CardPlaceholder,
            contentScale = ContentScale.Crop,
            onError = { onPictureError() },
            modifier = Modifier.fillMaxSize()
        )
    }
    val ink = if (focused) Color.White else Color.White.copy(alpha = 0.72f)
    Row(
        modifier = Modifier
            .align(Alignment.BottomStart)
            .fillMaxWidth()
            .background(CaptionShade)
            .padding(start = 8.dp, end = 8.dp, top = 38.dp, bottom = 6.5.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.5.dp)
    ) {
        Icon(CinemaIcons.Play, null, tint = ink, modifier = Modifier.size(8.5.dp))
        if (progress != null && progress > 0f) {
            Spacer(
                Modifier.size(18.dp, 2.5.dp).drawBehind {
                    val radius = CornerRadius(size.height / 2)
                    drawRoundRect(Color.White.copy(alpha = 0.35f), cornerRadius = radius)
                    drawRoundRect(
                        Color.White,
                        size = Size((size.width * progress).coerceAtLeast(size.height), size.height),
                        cornerRadius = radius
                    )
                }
            )
        }
        Text(label, style = CardCaption, color = ink, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** A coloured tile with a name: a genre, a mood, an add-on. */
@Composable
internal fun CinemaTile(
    name: String,
    style: PosterCardStyle,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    focusRequester: FocusRequester,
    modifier: Modifier = Modifier,
    content: @Composable BoxScope.() -> Unit
) {
    LightweightBoxCard(
        onClick = onClick,
        shape = remember(style.cornerRadius) { RoundedCornerShape(style.cornerRadius) },
        containerColor = CardBlank,
        cinemaScale = CinemaCardSize.POSTER_SCALE,
        modifier = modifier
            .size(style.width, style.height)
            .onFocusChanged { if (it.isFocused) onFocus() }
            .focusRequester(focusRequester)
            .semantics { contentDescription = name },
        content = content
    )
}

/** "TV Show · Drama" */
internal fun kindAndGenre(context: Context, item: MetaPreview, genres: Int): String =
    (listOf(localizedContentType(context, item.apiType)) +
        item.genres.take(genres).map { localizedGenreLabel(context, it) })
        .filter { it.isNotBlank() }
        .joinToString(" · ")

private fun releaseLine(context: Context, item: MetaPreview): String? {
    val day = item.released?.take(10)?.let { runCatching { java.time.LocalDate.parse(it) }.getOrNull() }
    if (day != null) {
        return day.format(
            java.time.format.DateTimeFormatter.ofLocalizedDate(java.time.format.FormatStyle.MEDIUM)
        )
    }
    return listOfNotNull(localizedContentType(context, item.apiType), item.releaseInfo)
        .filter { it.isNotBlank() }
        .joinToString(" ")
        .ifBlank { null }
}
