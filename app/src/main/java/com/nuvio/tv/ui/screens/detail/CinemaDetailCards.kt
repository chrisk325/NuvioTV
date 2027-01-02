package com.nuvio.tv.ui.screens.detail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.request.transformations
import com.nuvio.tv.R
import com.nuvio.tv.core.util.firstGraphemeOrNull
import com.nuvio.tv.domain.model.MetaCastMember
import com.nuvio.tv.domain.model.MetaPreview
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.ui.components.LightweightBoxCard
import com.nuvio.tv.ui.components.PosterCardStyle
import com.nuvio.tv.ui.components.RewatchMarker
import com.nuvio.tv.ui.components.WatchedMarker
import com.nuvio.tv.ui.screens.home.cinema.CardPicture
import com.nuvio.tv.ui.screens.home.cinema.CinemaRowKind
import com.nuvio.tv.ui.screens.home.cinema.cardArtRequest
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.screens.home.cinema.rememberHoldKeys
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.glass.BlurTransformation
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import java.util.Locale
import kotlinx.coroutines.flow.collectLatest

private val EpisodeShape = RoundedCornerShape(10.dp)
private val TimeStyle = cinemaText(10.5f, 13f)
private val TimeShade = Brush.verticalGradient(0.55f to Color.Transparent, 1f to Color.Black.copy(alpha = 0.6f))

@Composable
private fun TimeLabel(text: String, focused: () -> Boolean, modifier: Modifier) {
    val ink = if (focused()) Color.White else Color.White.copy(alpha = 0.72f)
    Row(modifier, Arrangement.spacedBy(4.5.dp), Alignment.CenterVertically) {
        Icon(CinemaIcons.Play, null, tint = ink, modifier = Modifier.size(8.dp))
        if (text.isNotEmpty()) Text(text, style = TimeStyle, color = ink, maxLines = 1)
    }
}

/** An episode: its picture, which plays it, and below it what happens, which opens its options. */
@Composable
internal fun CinemaEpisode(
    episode: Video,
    progress: WatchProgress?,
    rating: Double?,
    watched: Boolean,
    rewatched: Boolean,
    blurUnwatched: Boolean,
    focusEnabled: Boolean,
    focusRequester: FocusRequester,
    upFocusRequester: FocusRequester?,
    onFocused: () -> Unit,
    onFocusRestored: (() -> Unit)?,
    onPlay: () -> Unit,
    onOptions: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var pictureFocused by remember { mutableStateOf(false) }
    var textFocused by remember { mutableStateOf(false) }
    val seen = watched || progress?.isCompleted() == true
    val hidden = blurUnwatched && !seen
    val unavailable = episode.available == false
    val request = remember(episode.thumbnail, density, hidden) {
        with(density) {
            val w = CinemaDetailSize.EpisodeWidth.roundToPx()
            val h = CinemaDetailSize.EpisodeHeight.roundToPx()
            if (hidden) {
                ImageRequest.Builder(context).data(episode.thumbnail).crossfade(false).size(w, h)
                    .transformations(BlurTransformation()).build()
            } else {
                cardArtRequest(context, episode.thumbnail, w, h, shadeFrom = 0.55f, shadeTo = 0.6f).newBuilder().crossfade(200).build()
            }
        }
    }
    val title = remember(episode.title) { episode.title.localizeEpisodeTitle(context) }
    val label = episodeLabel(episode)
    Column(Modifier.width(CinemaDetailSize.EpisodeWidth)) {
        LightweightBoxCard(
            onClick = onPlay,
            shape = EpisodeShape,
            containerColor = com.nuvio.tv.ui.screens.home.cinema.CardBlank,
            cinemaScale = 1.1f,
            modifier = Modifier
                .size(CinemaDetailSize.EpisodeWidth, CinemaDetailSize.EpisodeHeight)
                .focusRequester(focusRequester)
                .onFocusChanged {
                    pictureFocused = it.isFocused
                    if (it.isFocused) {
                        onFocused()
                        onFocusRestored?.invoke()
                    }
                }
                .then(rememberHoldKeys(onOptions))
                .focusProperties {
                    canFocus = focusEnabled
                    if (upFocusRequester != null) up = upFocusRequester
                }
                .semantics { contentDescription = "$label, $title" }
        ) {
            CardPicture(request.takeUnless { episode.thumbnail.isNullOrBlank() }, null)
            val started = progress?.isInProgress() == true
            val time = when {
                unavailable -> stringResource(R.string.episodes_unavailable)
                started && progress != null && progress.duration > progress.position ->
                    stringResource(R.string.cinema_detail_left, minutes((progress.duration - progress.position) / 60_000))
                else -> episode.runtime?.takeIf { it > 0 }?.let { minutes(it.toLong()) }.orEmpty()
            }
            Column(Modifier.align(Alignment.BottomStart).padding(start = 9.dp, end = 9.dp, bottom = 7.dp)) {
                TimeLabel(time, { pictureFocused }, Modifier)
                if (started && progress != null) {
                    val played = progress.progressPercentage
                    Box(
                        Modifier.padding(top = 4.dp).fillMaxWidth().height(2.5.dp).drawBehind {
                            val round = CornerRadius(size.height / 2)
                            drawRoundRect(Color.White.copy(alpha = 0.3f), cornerRadius = round)
                            drawRoundRect(Color.White, size = Size(size.width * played, size.height), cornerRadius = round)
                        }
                    )
                }
            }
            if (seen) {
                Row(Modifier.align(Alignment.TopEnd).padding(7.dp), Arrangement.spacedBy(3.dp)) {
                    if (rewatched) RewatchMarker(size = 17.dp, iconSize = 15.dp)
                    WatchedMarker(size = 17.dp, iconSize = 15.dp)
                }
            }
        }
        // Keep the row height fixed. Only the actual description moves and
        // highlights, with clearance for the zoomed image or the zoomed text.
        val separation = rememberFocusMotion(9f, CinemaTokens::cardFocus) { pictureFocused || textFocused }
        Box(Modifier.size(CinemaDetailSize.EpisodeWidth, CinemaDetailSize.EpisodeTextHeight + 11.dp)) {
            CinemaTextPanel(
                onClick = onOptions,
                episode = true,
                modifier = Modifier
                    .graphicsLayer { translationY = (2f + separation.value).dp.toPx() }
                    .fillMaxWidth()
                    .onFocusChanged {
                        textFocused = it.isFocused
                        if (it.isFocused) onFocused()
                    }
                    .focusProperties { canFocus = focusEnabled }
            ) {
                val ink = Color.White.copy(alpha = if (textFocused) 0.78f else 0.5f)
                Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 9.dp)) {
                    Text(label.uppercase(Locale.getDefault()), style = EpisodeNumber, color = ink, maxLines = 1)
                    Text(
                        title, style = EpisodeTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        episode.overview?.trim().orEmpty(), style = EpisodeText, color = ink,
                        maxLines = 4, overflow = TextOverflow.Ellipsis
                    )
                    // Air date and IMDb rating stand out from the description: brighter, bolder,
                    // and the rating carries the IMDb logo as elsewhere in the app.
                    val date = remember(episode.released) { episode.released?.let(::cinemaDate) }
                    val score = remember(rating) {
                        rating?.takeIf { it > 0 }?.let { String.format(Locale.getDefault(), "%.1f", it) }
                    }
                    if (date != null || score != null) {
                        val strong = Color.White.copy(alpha = if (textFocused) 1f else 0.85f)
                        Row(
                            Modifier.padding(top = 1.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            if (date != null) {
                                Text(date, style = EpisodeFact, color = strong, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            if (date != null && score != null) {
                                Text("·", style = EpisodeFact, color = ink, maxLines = 1)
                            }
                            if (score != null) {
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(5.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    com.nuvio.tv.ui.components.ImdbRatingSourceLabel(
                                        logoModifier = Modifier.width(30.dp).height(15.dp),
                                        textStyle = EpisodeFact,
                                        textColor = strong
                                    )
                                    Text(score, style = EpisodeFact, color = strong, maxLines = 1)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private val EpisodeNumber = cinemaText(11.5f, 16f)
private val EpisodeTitle = cinemaText(15.5f, 19f, FontWeight.SemiBold)
private val EpisodeText = cinemaText(12.5f, 17f)
private val EpisodeFact = cinemaText(12.5f, 17f, FontWeight.SemiBold)

@Composable
private fun episodeLabel(episode: Video): String {
    val name = stringResource(R.string.episodes_episode)
    return episode.episode?.let { "$name $it" } ?: name
}

internal fun minutes(total: Long): String = when {
    total >= 60 && total % 60 == 0L -> "${total / 60}h"
    total >= 60 -> "${total / 60}h ${total % 60}m"
    else -> "${total.coerceAtLeast(1)}m"
}

/** A trailer: the picture with its name on it. */
@Composable
internal fun CinemaTrailer(
    item: MetaPreview,
    focusRequester: FocusRequester,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var focused by remember { mutableStateOf(false) }
    val request = remember(item.poster, density) {
        with(density) {
            cardArtRequest(
                context, item.poster,
                CinemaDetailSize.TrailerWidth.roundToPx(), CinemaDetailSize.TrailerHeight.roundToPx(),
                shadeFrom = 0.5f, shadeTo = 0.5f, frost = true
            ).newBuilder().crossfade(200).build()
        }
    }
    LightweightBoxCard(
        onClick = onClick,
        shape = EpisodeShape,
        containerColor = com.nuvio.tv.ui.screens.home.cinema.CardBlank,
        cinemaScale = 1.1f,
        modifier = Modifier
            .size(CinemaDetailSize.TrailerWidth, CinemaDetailSize.TrailerHeight)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) onFocused()
            }
    ) {
        CardPicture(request.takeUnless { item.poster.isNullOrBlank() }, null)
        Column(Modifier.align(Alignment.BottomStart).padding(start = 9.dp, end = 9.dp, bottom = 7.dp)) {
            Text(
                item.name, style = cinemaText(13f, 16f, FontWeight.SemiBold), color = Color.White,
                maxLines = 2, overflow = TextOverflow.Ellipsis
            )
            TimeLabel(item.releaseInfo.orEmpty(), { focused }, Modifier.padding(top = 3.dp))
        }
    }
}

/** Someone in the cast: a round picture that grows, pushing the name down a little. */
@Composable
internal fun CinemaPerson(
    member: MetaCastMember,
    role: String?,
    modifier: Modifier,
    onFocused: () -> Unit,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val density = LocalDensity.current
    var focused by remember { mutableStateOf(false) }
    val drop = rememberFocusMotion(1f, { CinemaTokens.cardLift }) { focused }
    val request = remember(member.photo, density) {
        val side = with(density) { CinemaDetailSize.Person.roundToPx() }
        cardArtRequest(context, member.photo, side, side)
    }
    Column(Modifier.width(CinemaDetailSize.Person), horizontalAlignment = Alignment.CenterHorizontally) {
        LightweightBoxCard(
            onClick = onClick,
            shape = CircleShape,
            containerColor = Color.Transparent,
            cinemaScale = 1.15f,
            modifier = modifier
                .size(CinemaDetailSize.Person)
                .onFocusChanged {
                    focused = it.isFocused
                    if (it.isFocused) onFocused()
                }
                .semantics { contentDescription = listOfNotNull(member.name, role).joinToString(", ") }
        ) {
            if (member.photo.isNullOrBlank()) {
                Box(Modifier.fillMaxSize().background(Color(0xFF6A6C6B)), Alignment.Center) {
                    Text(
                        member.name.split(' ').filter { it.isNotBlank() }.let { parts ->
                            listOfNotNull(parts.firstOrNull(), parts.drop(1).lastOrNull())
                                .joinToString("") { it.firstGraphemeOrNull().orEmpty() }
                        }.uppercase(Locale.getDefault()),
                        style = cinemaText(36f, 42f, FontWeight.SemiBold), color = Color.White
                    )
                }
            } else {
                CardPicture(request, null)
            }
        }
        Column(
            Modifier.padding(top = 10.dp).graphicsLayer { translationY = 10.dp.toPx() * drop.value },
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                member.name, style = cinemaText(14f, 17f), color = Color.White, textAlign = TextAlign.Center,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
            if (!role.isNullOrBlank()) {
                PersonRole(role) { focused }
            }
        }
    }
}

/** Looks for the focus itself, so that nothing else of the card is composed again for it. */
@Composable
private fun PersonRole(role: String, focused: () -> Boolean) = Text(
    role, style = cinemaText(12f, 15f),
    color = if (focused()) Color.White else Color.White.copy(alpha = 0.5f),
    textAlign = TextAlign.Center, maxLines = 1, overflow = TextOverflow.Ellipsis
)

/**
 * From 0 to [lifted] while [focused] says so, and back. That is followed from here instead of being read by the
 * card, which would be composed again each time the focus comes and goes.
 */
@Composable
internal fun rememberFocusMotion(
    lifted: Float,
    spec: (Boolean) -> AnimationSpec<Float>,
    focused: () -> Boolean
): State<Float> {
    val motion = remember { Animatable(0f) }
    val latest = rememberUpdatedState(focused)
    LaunchedEffect(motion) {
        snapshotFlow { latest.value() }.collectLatest { now ->
            val target = if (now) lifted else 0f
            if (motion.value != target) motion.animateTo(target, spec(now))
        }
    }
    return remember(motion) { motion.asState() }
}

/** Posters on the title page are the same size as on Home. */
internal val CinemaDetailPoster = PosterCardStyle(
    width = 130.dp,
    height = 195.dp,
    cornerRadius = 11.dp,
    focusedBorderWidth = 0.dp,
    focusedScale = 1f
)

/**
 * Shows a landscape item as a portrait poster. A preview that already has a portrait poster
 * (AIOMetadata's art, or a custom poster pattern) keeps it: [MetaPreview.rawPosterUrl] then holds
 * the source's own poster, which would undo the addon art.
 */
internal fun MetaPreview.asPoster(): MetaPreview =
    if (posterShape == PosterShape.POSTER || rawPosterUrl.isNullOrBlank()) this
    else copy(poster = rawPosterUrl, posterShape = PosterShape.POSTER)

/**
 * Whether a related or collection row shows AIOMetadata's landscape art: while it is used
 * everywhere and at least one title has a picture from it.
 */
internal fun List<MetaPreview>.usesAioLandscape(aioEverywhere: Boolean): Boolean =
    aioEverywhere && any { !it.landscapePoster.isNullOrBlank() || !it.background.isNullOrBlank() }

/**
 * One title in a related or collection row of the Cinema page: AIOMetadata's landscape poster
 * when [landscape], else the portrait poster. A dedicated landscape poster carries the title's
 * lettering, so the name is only written over plain background art.
 */
@Composable
internal fun CinemaDetailTitleCard(
    item: MetaPreview,
    landscape: Boolean,
    isWatched: Boolean,
    onFocus: () -> Unit,
    onClick: () -> Unit,
    onHold: () -> Unit,
    focusRequester: FocusRequester,
    posterStyle: PosterCardStyle = CinemaDetailPoster,
    landscapeWidth: Dp = com.nuvio.tv.ui.screens.home.cinema.CinemaCardSize.LandscapeWidth
) {
    if (landscape) {
        val dedicated = item.landscapePoster?.takeIf { it.isNotBlank() && it != item.background }
        com.nuvio.tv.ui.screens.home.cinema.CinemaWideCard(
            name = if (dedicated != null) "" else item.name,
            picture = dedicated ?: item.background ?: item.landscapePoster ?: item.poster,
            badge = null,
            detail = null,
            onFocus = onFocus,
            onClick = onClick,
            onHold = onHold,
            focusRequester = focusRequester,
            isWatched = isWatched,
            width = landscapeWidth,
            height = landscapeWidth * (9f / 16f),
            // A smaller lift: the larger card would otherwise crowd its neighbours.
            scale = 1.05f
        )
    } else {
        com.nuvio.tv.ui.screens.home.cinema.CinemaCatalogCard(
            item = remember(item) { item.asPoster() },
            kind = CinemaRowKind.GROWING,
            rank = 0,
            posterStyle = posterStyle,
            isWatched = isWatched,
            onFocus = { onFocus() },
            onClick = onClick,
            onHold = onHold,
            focusRequester = focusRequester
        )
    }
}
