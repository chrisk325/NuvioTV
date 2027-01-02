package com.nuvio.tv.ui.screens.detail

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.graphics.TransformOrigin
import com.nuvio.tv.ui.components.animatedMinHeight
import com.nuvio.tv.ui.components.animatedHeightFromBottom
import com.nuvio.tv.ui.v2.components.nuvioControlSurface
import com.nuvio.tv.ui.theme.CinemaGlyphs

import com.nuvio.tv.ui.components.cinemaGlassBorder
import com.nuvio.tv.ui.components.cinemaEnter
import androidx.compose.ui.graphics.graphicsLayer
import com.nuvio.tv.ui.theme.CinemaIcons
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.theme.LocalCinemaStyle
import com.nuvio.tv.ui.components.buttonBlur
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import com.nuvio.tv.core.util.formatRuntimeMinutes
import com.nuvio.tv.ui.theme.NuvioMotion

import android.view.KeyEvent as AndroidKeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.ContentScale
import kotlin.math.roundToInt
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.geometry.isUnspecified
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.tv.material3.Border
import com.nuvio.tv.ui.components.tv.Button
import androidx.tv.material3.ButtonDefaults
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import com.nuvio.tv.ui.components.tv.IconButton
import androidx.tv.material3.IconButtonDefaults
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import android.util.Log
import com.nuvio.tv.R
import com.nuvio.tv.core.tracking.TrackingRatingState
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.MDBListRatings
import com.nuvio.tv.domain.model.Video
import com.nuvio.tv.domain.model.NextToWatch
import com.nuvio.tv.domain.model.isWatchedAsOneItem
import com.nuvio.tv.ui.components.ImdbRatingSourceLabel
import com.nuvio.tv.ui.components.MDBListRatingsRow
import com.nuvio.tv.ui.components.SynopsisDescription
import com.nuvio.tv.ui.theme.NuvioTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.graphics.painter.Painter
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.ui.util.localizedGenreLabel
import com.nuvio.tv.ui.util.rememberLongPressKeyTracker
import com.nuvio.tv.ui.util.contentTextDirection
import com.nuvio.tv.ui.util.rememberRawSvgPainter
import java.util.Locale

private const val MAX_VISIBLE_HERO_GENRES = 6

/** Where Up goes from the hero buttons: nowhere, unless a synopsis above them can be opened. */
internal val LocalHeroActionUp = staticCompositionLocalOf { FocusRequester.Cancel }

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
fun HeroContentSection(
    meta: Meta,
    nextEpisode: Video?,
    nextToWatch: NextToWatch?,
    onPlayClick: () -> Unit,
    isPlayEnabled: Boolean = true,
    onPlayLongPress: (() -> Unit)? = null,
    isInLibrary: Boolean,
    onToggleLibrary: () -> Unit,
    onLibraryLongPress: () -> Unit,
    isMovieWatched: Boolean,
    isMovieWatchedPending: Boolean,
    onToggleMovieWatched: () -> Unit,
    ratingState: TrackingRatingState = TrackingRatingState(),
    onRateClick: () -> Unit = {},
    trailerAvailable: Boolean = false,
    onTrailerClick: () -> Unit = {},
    trailerSoundAvailable: Boolean = false,
    isTrailerMuted: Boolean = false,
    onToggleTrailerSound: () -> Unit = {},
    showRandomEpisodeButton: Boolean = false,
    episodeShuffle: com.nuvio.tv.domain.model.EpisodeShuffleSettings = com.nuvio.tv.domain.model.EpisodeShuffleSettings(),
    shuffleActionPending: Boolean = false,
    onRandomEpisodeClick: () -> Unit = {},
    randomEpisodeFocusRequester: FocusRequester? = null,
    hideLogoDuringTrailer: Boolean = false,
    mdbListRatings: MDBListRatings? = null,
    mdbListRatingOrder: List<String> = com.nuvio.tv.domain.model.MDBListSettings.DEFAULT_RATING_ORDER,
    hideMetaInfoImdb: Boolean = false,
    tmdbRating: Float? = null,
    showFullReleaseDate: Boolean = true,
    isTrailerPlaying: Boolean = false,
    playButtonFocusRequester: FocusRequester? = null,
    restorePlayFocusToken: Int = 0,
    onHeroActionFocused: () -> Unit = {},
    onPlayFocusRestored: () -> Unit = {},
    onShowFullDescription: () -> Unit = {},
    onTruncationChanged: (Boolean) -> Unit = {}
) {
    val context = LocalContext.current
    val cinema = LocalCinemaStyle.current
    val isSeriesApi = remember(meta.apiType) {
        meta.apiType.equals("series", ignoreCase = true) || meta.apiType.equals("tv", ignoreCase = true)
    }
    val logoModel = remember(context, meta.logo) {
        meta.logo?.let { logo ->
            ImageRequest.Builder(context)
                .data(logo)
                .crossfade(true)
                .build()
        }
    }
    var logoLoadFailed by remember(meta.logo) { mutableStateOf(false) }
    // Width, in px, of the logo as drawn (or of the text title) so the tagline can center under it.
    var logoBoxSize by remember(meta.logo) { mutableStateOf(IntSize.Zero) }
    var logoIntrinsicSize by remember(meta.logo) { mutableStateOf(Size.Unspecified) }
    var titleTextWidthPx by remember(meta.name) { mutableIntStateOf(0) }
    val shouldShowLogo =
        !meta.logo.isNullOrBlank() &&
            !logoLoadFailed &&
            !(isTrailerPlaying && hideLogoDuringTrailer)
    val libraryAddPainter = rememberRawSvgPainter(rawIconRes = com.nuvio.tv.R.raw.library_add_plus)
    val trailerPainter = rememberRawSvgPainter(rawIconRes = com.nuvio.tv.R.raw.trailer_play_button)
    val strCreator = stringResource(R.string.hero_creator)
    val strDirector = stringResource(R.string.hero_director)
    val strWriter = stringResource(R.string.hero_writer)
    val creditLine = remember(meta.director, meta.writer, isSeriesApi) {
        val directorLine = meta.director.takeIf { it.isNotEmpty() }?.joinToString(", ")
        val writerLine = meta.writer.takeIf { it.isNotEmpty() }?.joinToString(", ")
        when {
            !directorLine.isNullOrBlank() -> {
                if (isSeriesApi) strCreator.format(directorLine) else strDirector.format(directorLine)
            }
            !writerLine.isNullOrBlank() -> strWriter.format(writerLine)
            else -> null
        }
    }

    // Animate logo properties for trailer mode. The logo is laid out in the size it ends up with and only
    // drawn in the one on the way there: the column around it animates its own size, and would start that
    // again for each frame in which the logo changes.
    val settledLogoHeight = if (isTrailerPlaying) 76.dp else 136.dp
    val settledLogoPadding = if (isTrailerPlaying) NuvioTheme.spacing.xl else NuvioTheme.spacing.lg
    val settledLogoWidth = if (isTrailerPlaying) 0.32f else 0.52f
    val logoStartEdge = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else 0f
    val logoHeight by animateDpAsState(
        targetValue = settledLogoHeight,
        animationSpec = tween(600),
        label = "logoHeight"
    )
    val logoBottomPadding by animateDpAsState(
        targetValue = settledLogoPadding,
        animationSpec = tween(600),
        label = "logoPadding"
    )
    val logoMaxWidth by animateFloatAsState(
        targetValue = settledLogoWidth,
        animationSpec = tween(600),
        label = "logoWidth"
    )
    // During a trailer the hero fills the screen so the logo sits at the bottom
    // on screens taller than the hero (lower-density TV boxes).
    val screenHeight = LocalConfiguration.current.screenHeightDp.dp
    val page = LocalCinemaPage.current
    val heroRest = if (cinema) screenHeight - CinemaDetailSize.HeroShort else 540.dp
    val settledHeroHeight = if (isTrailerPlaying) maxOf(540.dp, screenHeight) else heroRest
    val heroHeight by animateDpAsState(
        targetValue = settledHeroHeight,
        animationSpec = tween(600),
        label = "heroHeight"
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            // A minimum, not a fixed height: a long tagline or synopsis grows the hero instead
            // of squeezing the meta row at its bottom (the age/status badge got clipped).
            .then(
                if (cinema) {
                    Modifier.animatedHeightFromBottom(settledHeroHeight) { heroHeight }
                } else {
                    Modifier.animatedMinHeight { heroHeight }
                }
            )
            .then(
                if (page == null) Modifier else Modifier.graphicsLayer {
                    // In by the card's own margin while the page is a card, and gone once the rows are up.
                    // In a slide the words leave with their card.
                    translationX = 40.dp.toPx() * (1f - page.wide.value) - page.paging.value * framePitch(size.width)
                    alpha = (1f - page.low.value) * (1f - 2f * kotlin.math.abs(page.paging.value)).coerceAtLeast(0f)
                    // The hero is as large as the screen, and would otherwise fade through a buffer of that size.
                    compositingStrategy = androidx.compose.ui.graphics.CompositingStrategy.ModulateAlpha
                }
            ),
        verticalArrangement = Arrangement.Bottom
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .animateContentSize(
                    animationSpec = tween(600)
                )
                .padding(
                    start = if (cinema) CinemaTokens.SideMargin else NuvioTheme.spacing.xxxl,
                    end = if (cinema) CinemaTokens.SideMargin else NuvioTheme.spacing.xxxl,
                    bottom = if (cinema && !isTrailerPlaying) CinemaDetailSize.ButtonsBottom else NuvioTheme.spacing.lg
                ),
            verticalArrangement = Arrangement.Bottom
        ) {
            // Logo/Title — always visible during trailer, animates size
            if (shouldShowLogo) {
                AsyncImage(
                    model = logoModel,
                    contentDescription = meta.name,
                    onError = { logoLoadFailed = true },
                    onSuccess = { logoIntrinsicSize = it.painter.intrinsicSize },
                    modifier = Modifier
                        .cinemaEnter(0)
                        .then(
                            if (cinema) {
                                Modifier
                                    .padding(bottom = if (isTrailerPlaying) NuvioTheme.spacing.xl else 14.dp)
                                    .height(if (isTrailerPlaying) 80.dp else 110.dp)
                                    .width(if (isTrailerPlaying) 300.dp else 420.dp)
                            } else {
                                Modifier
                                    .height(settledLogoHeight)
                                    .fillMaxWidth(settledLogoWidth)
                                    .padding(bottom = settledLogoPadding)
                                    .graphicsLayer {
                                        val shown = Size(
                                            size.width * logoMaxWidth / settledLogoWidth,
                                            (logoHeight - logoBottomPadding).toPx()
                                        )
                                        val scale = logoScale(settled = size, shown = shown, intrinsic = logoIntrinsicSize)
                                        scaleX = scale
                                        scaleY = scale
                                        translationY = (shown.height - size.height) / 2f
                                        transformOrigin = TransformOrigin(logoStartEdge, 0.5f)
                                    }
                            }
                        )
                        .onSizeChanged { logoBoxSize = it },
                    contentScale = ContentScale.Fit,
                    alignment = if (cinema) Alignment.BottomStart else Alignment.CenterStart
                )
            } else {
                // Text title hides entirely during trailer
                AnimatedVisibility(
                    visible = !isTrailerPlaying,
                    enter = fadeIn(tween(NuvioMotion.tokens.durations.overlay)),
                    exit = fadeOut(tween(NuvioMotion.tokens.durations.overlay))
                ) {
                    Text(
                        text = meta.name,
                        style = if (cinema) {
                            com.nuvio.tv.ui.screens.home.cinema.cinemaText(54f, 60f, FontWeight.Bold)
                        } else {
                            MaterialTheme.typography.displayMedium
                        },
                        color = NuvioTheme.colors.TextPrimary,
                        modifier = Modifier.cinemaEnter(0).padding(bottom = if (cinema) 14.dp else NuvioTheme.spacing.sm)
                            .onSizeChanged { titleTextWidthPx = it.width }
                    )
                }
            }

            // Everything below the logo fades out during trailer
            AnimatedVisibility(
                visible = isTrailerPlaying && !hideLogoDuringTrailer,
                enter = fadeIn(tween(600)),
                exit = fadeOut(tween(300))
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(bottom = NuvioTheme.spacing.sm)
                ) {
                    TrailerSoundPill(muted = isTrailerMuted)
                    Text(
                        text = stringResource(R.string.hero_press_back_trailer),
                        style = MaterialTheme.typography.labelMedium,
                        color = NuvioTheme.colors.TextTertiary
                    )
                }
            }

            // Everything below the logo fades out during trailer
            AnimatedVisibility(
                visible = !isTrailerPlaying,
                enter = fadeIn(tween(NuvioMotion.tokens.durations.overlay)),
                exit = fadeOut(tween(NuvioMotion.tokens.durations.overlay))
            ) {
                Column {
                    val actions: @Composable () -> Unit = {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(if (cinema) CinemaDetailSize.ButtonGap else NuvioTheme.spacing.md),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            PlayButton(
                                text = if (isPlayEnabled) nextToWatch?.displayText else stringResource(R.string.playback_unavailable),
                                enabled = isPlayEnabled,
                                onClick = onPlayClick,
                                onLongPress = onPlayLongPress,
                                focusRequester = playButtonFocusRequester,
                                restoreFocusToken = restorePlayFocusToken,
                                onFocusRestored = {
                                    onHeroActionFocused()
                                    onPlayFocusRestored()
                                }
                            )

                            if (cinema && trailerAvailable) {
                                PlayButton(
                                    text = stringResource(R.string.detail_tab_trailer),
                                    onClick = onTrailerClick,
                                    onFocusRestored = onHeroActionFocused,
                                    showIcon = false
                                )
                            }

                            ActionIconButton(
                                icon = if (cinema) {
                                    if (isInLibrary) CinemaIcons.Tick else CinemaIcons.Plus
                                } else if (isInLibrary) {
                                    CinemaGlyphs.Bookmark
                                } else {
                                    null
                                },
                                painter = if (!isInLibrary && !cinema) {
                                    libraryAddPainter
                                } else {
                                    null
                                },
                                contentDescription = if (isInLibrary) stringResource(R.string.hero_remove_from_library) else stringResource(R.string.hero_add_to_library),
                                onClick = onToggleLibrary,
                                onLongPress = onLibraryLongPress,
                                onFocused = onHeroActionFocused
                            )

                            if (cinema) {
                                ActionIconButton(
                                    icon = CinemaIcons.Page,
                                    contentDescription = stringResource(R.string.hero_synopsis_read_more),
                                    onClick = onShowFullDescription,
                                    onFocused = onHeroActionFocused
                                )
                            }

                            if (meta.isWatchedAsOneItem()) {
                                ActionIconButton(
                                    icon = if (isMovieWatched) {
                                        CinemaGlyphs.Eye
                                    } else {
                                        CinemaGlyphs.EyeOff
                                    },
                                    contentDescription = if (isMovieWatched) {
                                        stringResource(R.string.hero_mark_unwatched)
                                    } else {
                                        stringResource(R.string.hero_mark_watched)
                                    },
                                    onClick = onToggleMovieWatched,
                                    enabled = !isMovieWatchedPending,
                                    selected = isMovieWatched,
                                    toggleable = true,
                                    selectedContainerColor = Color.White,
                                    selectedContentColor = Color.Black,
                                    onFocused = onHeroActionFocused
                                )
                            }

                            if (ratingState.isAvailable) {
                                RatingActionButton(
                                    rating = ratingState.rating,
                                    onClick = onRateClick,
                                    onFocused = onHeroActionFocused
                                )
                            }

                            if (trailerAvailable && !cinema) {
                                ActionIconButtonPainter(
                                    painter = trailerPainter,
                                    contentDescription = stringResource(R.string.hero_play_trailer),
                                    onClick = onTrailerClick,
                                    onFocused = onHeroActionFocused
                                )
                            }

                            if (showRandomEpisodeButton) {
                                ActionIconButton(
                                    icon = if (episodeShuffle.enabled) CinemaGlyphs.Stop else CinemaGlyphs.Shuffle,
                                    contentDescription = stringResource(
                                        if (episodeShuffle.enabled) R.string.shuffle_stop else R.string.random_episode_title
                                    ),
                                    onClick = { if (!shuffleActionPending) onRandomEpisodeClick() },
                                    focusRequester = randomEpisodeFocusRequester,
                                    onFocused = onHeroActionFocused
                                )
                            }

                            // Last, so the other buttons stay put when the trailer starts or ends.
                            var soundButtonFocused by remember { mutableStateOf(false) }
                            LaunchedEffect(trailerSoundAvailable) {
                                if (!trailerSoundAvailable && soundButtonFocused) {
                                    runCatching { playButtonFocusRequester?.requestFocus() }
                                }
                            }
                            // Kept until focus has moved off it, so the end of the trailer does not drop focus.
                            if (trailerSoundAvailable || soundButtonFocused) {
                                Box(Modifier.onFocusChanged { soundButtonFocused = it.hasFocus }) {
                                    ActionIconButton(
                                        icon = if (isTrailerMuted) CinemaGlyphs.VolumeOff else CinemaGlyphs.Volume,
                                        contentDescription = stringResource(
                                            if (isTrailerMuted) R.string.hero_trailer_sound_on else R.string.hero_trailer_sound_off
                                        ),
                                        onClick = onToggleTrailerSound,
                                        onFocused = onHeroActionFocused
                                    )
                                }
                            }
                        }
                    }
                    if (cinema) {
                        // Reads top to bottom: facts, synopsis, then the buttons.
                        CinemaKindLine(
                            meta = meta,
                            imdb = meta.imdbRating.takeUnless { hideMetaInfoImdb },
                            tmdb = tmdbRating,
                            modifier = Modifier.cinemaEnter(1)
                        )
                        Spacer(modifier = Modifier.height(10.dp))
                        if (mdbListRatings?.isEmpty() == false) {
                            MDBListRatingsRow(
                                ratings = mdbListRatings,
                                order = mdbListRatingOrder,
                                iconSize = 36.dp,
                                textStyle = com.nuvio.tv.ui.screens.home.cinema.cinemaText(15f, 19f, FontWeight.SemiBold),
                                textColor = Color.White
                            )
                            Spacer(modifier = Modifier.height(14.dp))
                        }

                        // The hero has a fixed height: with the ratings row shown, the tagline and
                        // synopsis give up a line each so the buttons stay on screen.
                        val roomy = mdbListRatings?.isEmpty() != false
                        // The title's catchphrase, as on the Modern page, above the synopsis.
                        meta.tagline?.trim()?.takeIf { it.isNotEmpty() }?.let { tagline ->
                            Text(
                                text = tagline,
                                style = com.nuvio.tv.ui.screens.home.cinema.cinemaText(21f, 27f, FontWeight.Bold)
                                    .copy(
                                        fontStyle = androidx.compose.ui.text.font.FontStyle.Italic,
                                        textDirection = tagline.contentTextDirection(),
                                        shadow = androidx.compose.ui.graphics.Shadow(
                                            Color.Black.copy(alpha = 0.6f),
                                            androidx.compose.ui.geometry.Offset(0f, 2f),
                                            6f
                                        )
                                    ),
                                color = Color.White,
                                maxLines = if (roomy) 2 else 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.cinemaEnter(2, "tagline").width(620.dp).padding(bottom = 8.dp)
                            )
                        }

                        // The whole text is behind the page button, so this is only ever read.
                        meta.description?.takeIf { it.isNotBlank() }?.let { description ->
                            Text(
                                text = description,
                                style = com.nuvio.tv.ui.screens.home.cinema.cinemaText(17.5f, 24f, FontWeight.Medium)
                                    .copy(textDirection = description.contentTextDirection()),
                                color = Color.White.copy(alpha = 0.92f),
                                maxLines = if (roomy) 3 else 2,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.cinemaEnter(2, "synopsis").width(620.dp)
                            )
                        }

                        val strReturning = stringResource(R.string.series_status_continuing)
                        CinemaDateLine(
                            parts = remember(meta, showFullReleaseDate) {
                                listOfNotNull(
                                    meta.released?.takeIf { showFullReleaseDate && meta.type == ContentType.MOVIE }
                                        ?.let(::cinemaDate) ?: formatYearRange(meta.releaseInfo),
                                    meta.runtime?.let { formatRuntime(it) },
                                    strReturning.takeIf {
                                        meta.status?.trim()?.lowercase() in setOf("continuing", "returning series")
                                    }
                                )
                            },
                            badges = listOfNotNull(
                                meta.ageRating?.trim()?.takeIf { it.isNotBlank() },
                                meta.language?.trim()?.takeIf { it.length in 2..3 }?.uppercase()
                            ),
                            modifier = Modifier.cinemaEnter(2, "date").padding(top = 9.dp)
                        )
                        // The next episode still to air, for a running series, as on the Modern page.
                        DetailNextEpisodePill(
                            meta = meta,
                            textStyle = com.nuvio.tv.ui.screens.home.cinema.cinemaText(15f, 19f, FontWeight.SemiBold),
                            iconSize = 20.dp,
                            modifier = Modifier.cinemaEnter(2, "next").padding(top = 12.dp)
                        )
                        Spacer(modifier = Modifier.height(16.5.dp))
                        Box(Modifier.cinemaEnter(3).fillMaxWidth(), contentAlignment = Alignment.BottomStart) {
                            CinemaStarring(
                                meta,
                                Modifier.align(Alignment.BottomEnd).graphicsLayer {
                                    translationX = -(25.dp.toPx() + 92.5.dp.toPx() * (1f - (page?.wide?.value ?: 1f)))
                                }
                            )
                            CompositionLocalProvider(
                                LocalHeroActionUp provides FocusRequester.Cancel
                            ) { actions() }
                        }
                    } else {
                        if (!meta.tagline.isNullOrBlank()) {
                            val titleWidthPx = if (shouldShowLogo) {
                                drawnLogoWidthPx(logoBoxSize, logoIntrinsicSize)
                            } else {
                                titleTextWidthPx
                            }
                            CenteredUnderTitle(
                                titleWidthPx = titleWidthPx,
                                modifier = Modifier.padding(bottom = NuvioTheme.spacing.md)
                            ) {
                                DetailTagline(tagline = meta.tagline)
                            }
                        }

                        actions()

                        Spacer(modifier = Modifier.height(NuvioTheme.spacing.lg))

                        // The next episode still to air, for a running series.
                        DetailNextEpisodePill(
                            meta = meta,
                            modifier = Modifier.padding(bottom = NuvioTheme.spacing.md)
                        )

                        // Director/Writer line above description
                        if (!creditLine.isNullOrBlank()) {
                            Text(
                                text = creditLine,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    textDirection = creditLine.contentTextDirection()
                                ),
                                color = NuvioTheme.extendedColors.textSecondary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.fillMaxWidth(0.6f)
                            )
                            Spacer(modifier = Modifier.height(NuvioTheme.spacing.md))
                        }

                        if (mdbListRatings?.isEmpty() == false) {
                            MDBListRatingsRow(ratings = mdbListRatings, order = mdbListRatingOrder)
                            Spacer(modifier = Modifier.height(14.dp))
                        }

                        meta.description?.let { description ->
                            SynopsisDescription(
                                description = description,
                                onShowFullDescription = onShowFullDescription,
                                upFocusRequester = playButtonFocusRequester,
                                onFocused = onHeroActionFocused,
                                onTruncationChanged = onTruncationChanged,
                                modifier = Modifier
                                    .fillMaxWidth(0.6f)
                                    .padding(bottom = NuvioTheme.spacing.md)
                            )
                        }

                        MetaInfoRow(
                            meta = meta,
                            hideImdbRating = hideMetaInfoImdb,
                            showFullReleaseDate = showFullReleaseDate,
                            tmdbRating = tmdbRating
                        )
                    }
                }
            }
        }
    }
}

/**
 * The sound button of a full-screen trailer preview. It is only drawn here: the page takes every key
 * while the preview plays, and OK toggles the sound.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun TrailerSoundPill(muted: Boolean) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier
            .background(CinemaTokens.GlassFocused, CircleShape)
            .padding(horizontal = NuvioTheme.spacing.lg, vertical = NuvioTheme.spacing.sm)
    ) {
        Icon(
            imageVector = if (muted) CinemaGlyphs.VolumeOff else CinemaGlyphs.Volume,
            contentDescription = null,
            tint = CinemaTokens.TextOnLight,
            modifier = Modifier.size(20.dp)
        )
        Text(
            text = stringResource(if (muted) R.string.hero_press_ok_sound_on else R.string.hero_press_ok_sound_off),
            style = MaterialTheme.typography.labelMedium,
            color = CinemaTokens.TextOnLight
        )
    }
}

/** How much larger the logo is in a box of [shown] than in the one it is laid out in, [settled]. */
private fun logoScale(settled: Size, shown: Size, intrinsic: Size): Float {
    if (intrinsic.isUnspecified || intrinsic.width <= 0f || intrinsic.height <= 0f) return 1f
    if (settled.width <= 0f || settled.height <= 0f) return 1f
    fun fit(box: Size) = minOf(box.width / intrinsic.width, box.height / intrinsic.height)
    return fit(shown) / fit(settled)
}

/** Width of a ContentScale.Fit image as drawn in [box]; the box's width until the image is known. */
private fun drawnLogoWidthPx(box: IntSize, intrinsic: Size): Int {
    if (box.width <= 0 || box.height <= 0) return 0
    if (intrinsic.isUnspecified || intrinsic.width <= 0f || intrinsic.height <= 0f) return box.width
    val scale = minOf(box.width / intrinsic.width, box.height / intrinsic.height)
    return (intrinsic.width * scale).roundToInt().coerceAtMost(box.width)
}

/**
 * Places [content] centered under a start-aligned title [titleWidthPx] wide. The block is
 * at most 60% of the row (and at least 36%, so a narrow logo doesn't make it a sliver);
 * when it is wider than the title it can't center without passing the start edge, so it
 * stays as near center as that edge allows.
 */
@Composable
private fun CenteredUnderTitle(
    titleWidthPx: Int,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Layout(content = content, modifier = modifier.fillMaxWidth()) { measurables, constraints ->
        val rowWidth = constraints.maxWidth
        val maxWidth = if (titleWidthPx > 0) {
            titleWidthPx.coerceIn((rowWidth * 0.36f).toInt(), (rowWidth * 0.6f).toInt())
        } else {
            (rowWidth * 0.6f).toInt()
        }
        val placeable = measurables.first().measure(
            constraints.copy(minWidth = 0, maxWidth = maxWidth, minHeight = 0)
        )
        val center = if (titleWidthPx > 0) titleWidthPx / 2 else placeable.width / 2
        val x = (center - placeable.width / 2).coerceIn(0, (rowWidth - placeable.width).coerceAtLeast(0))
        layout(rowWidth, placeable.height) { placeable.placeRelative(x, 0) }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
internal fun PlayButton(
    text: String?,
    enabled: Boolean = true,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onLongPress: (() -> Unit)? = null,
    focusRequester: FocusRequester? = null,
    restoreFocusToken: Int = 0,
    onFocusRestored: () -> Unit = {},
    showIcon: Boolean = true
) {
    val framed = LocalCinemaPage.current?.framed == true
    var longPressTriggered by remember { mutableStateOf(false) }
    val longPressKeyTracker = rememberLongPressKeyTracker()
    val upTarget = LocalHeroActionUp.current
    val cinema = LocalCinemaStyle.current
    val playFallbackLabel = stringResource(R.string.hero_play)

    LaunchedEffect(restoreFocusToken) {
        if (restoreFocusToken > 0 && focusRequester != null) {
            focusRequester.requestFocusAfterFrames()
        }
    }
    val playPainter = rememberRawSvgPainter(rawIconRes = com.nuvio.tv.R.raw.ic_player_play)

    Button(
        enabled = enabled,
        onClick = {
            if (longPressTriggered) {
                longPressTriggered = false
            } else {
                onClick()
            }
        },
        modifier = modifier
            .then(if (cinema) Modifier.height(CinemaDetailSize.Button).buttonBlur(RoundedCornerShape(NuvioTheme.spacing.xxl)) else Modifier)
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .onFocusChanged {
                if (it.isFocused) {
                    onFocusRestored()
                }
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0 && isSelectKey(native.keyCode)) {
                    longPressTriggered = false
                }
                if (enabled && onLongPress != null && native.action == AndroidKeyEvent.ACTION_DOWN) {
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        longPressTriggered = true
                        if (native.repeatCount == 0) onLongPress()
                        return@onPreviewKeyEvent true
                    }
                }
                if (enabled && onLongPress != null &&
                    longPressKeyTracker.handle(native, ::isSelectKey) {
                        longPressTriggered = true
                        onLongPress()
                    }
                ) {
                    if (native.action == AndroidKeyEvent.ACTION_UP) {
                        longPressTriggered = false
                    }
                    return@onPreviewKeyEvent true
                }

                if (native.action == AndroidKeyEvent.ACTION_UP && longPressTriggered) {
                    if (isSelectOrMenuKey(native.keyCode)) {
                        longPressTriggered = false
                        return@onPreviewKeyEvent true
                    }
                }
                false
            }
            .focusProperties { up = upTarget }
            .then(
                if (text == null) {
                    Modifier.semantics { this.contentDescription = playFallbackLabel }
                } else {
                    Modifier
                }
            ),
        colors = ButtonDefaults.colors(
            containerColor = if (cinema) CinemaTokens.PlayResting else androidx.compose.ui.graphics.Color.White,
            focusedContainerColor = if (framed) CinemaTokens.PlayResting else if (cinema) CinemaTokens.GlassFocused else androidx.compose.ui.graphics.Color.White,
            contentColor = if (cinema) CinemaTokens.TextPrimary else androidx.compose.ui.graphics.Color.Black,
            focusedContentColor = if (framed) CinemaTokens.TextPrimary else androidx.compose.ui.graphics.Color.Black
        ),
        shape = ButtonDefaults.shape(
            shape = RoundedCornerShape(NuvioTheme.spacing.xxl)
        ),
        border = if (cinema) {
            ButtonDefaults.border(
                border = cinemaGlassBorder(RoundedCornerShape(NuvioTheme.spacing.xxl)),
                focusedBorder = if (framed) cinemaGlassBorder(RoundedCornerShape(NuvioTheme.spacing.xxl)) else Border.None
            )
        } else ButtonDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = RoundedCornerShape(NuvioTheme.spacing.xxl)
            )
        ),
        scale = if (cinema) {
            ButtonDefaults.scale(focusedScale = if (framed) 1f else CinemaTokens.BUTTON_FOCUS_SCALE, pressedScale = CinemaTokens.PRESSED_SCALE)
        } else {
            ButtonDefaults.scale()
        },
        contentPadding = if (cinema) PaddingValues(horizontal = CinemaDetailSize.PillPadding) else PaddingValues(horizontal = NuvioTheme.spacing.xl, vertical = 14.dp)
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
            modifier = Modifier.animateContentSize(
                animationSpec = tween(
                    durationMillis = NuvioMotion.tokens.durations.fast,
                    easing = NuvioMotion.tokens.easings.standard
                )
            )
        ) {
            if (cinema) {
                if (showIcon) Icon(CinemaIcons.Play, null, modifier = Modifier.size(CinemaDetailSize.PlayIcon))
            } else Icon(
                painter = playPainter,
                contentDescription = null,
                modifier = Modifier.size(18.dp)
            )
            AnimatedVisibility(
                visible = text != null,
                enter = fadeIn(animationSpec = tween(NuvioMotion.tokens.durations.fast)),
                exit = fadeOut(animationSpec = tween(NuvioMotion.tokens.durations.quick))
            ) {
                Text(
                    text = text ?: "",
                    style = if (cinema) com.nuvio.tv.ui.screens.home.cinema.cinemaText(17f, 21f, FontWeight.SemiBold)
                    else MaterialTheme.typography.labelLarge
                )
            }
        }
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun ActionIconButtonPainter(
    painter: Painter,
    contentDescription: String,
    onClick: () -> Unit,
    onFocused: () -> Unit = {},
    enabled: Boolean = true
) {
    val upTarget = LocalHeroActionUp.current
    val cinema = LocalCinemaStyle.current
    IconButton(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .size(if (cinema) CinemaDetailSize.Button else NuvioTheme.spacing.xxxl)
            .buttonBlur(CircleShape)
            .onFocusChanged { state ->
                if (state.isFocused) onFocused()
            }
            .focusProperties { up = upTarget }
            .then(if (cinema) Modifier else Modifier.nuvioControlSurface(CircleShape)),
        colors = IconButtonDefaults.colors(
            containerColor = if (cinema) CinemaTokens.GlassControl else NuvioTheme.colors.BackgroundCard,
            focusedContainerColor = if (cinema) CinemaTokens.GlassFocused else NuvioTheme.colors.Secondary,
            contentColor = NuvioTheme.colors.TextPrimary,
            focusedContentColor = if (cinema) CinemaTokens.TextOnLight else NuvioTheme.colors.OnSecondary
        ).let { if (cinema) it else v2IconButtonColors(it) },
        border = if (cinema) {
            IconButtonDefaults.border(border = cinemaGlassBorder(CircleShape), focusedBorder = Border.None)
        } else v2IconButtonBorder(IconButtonDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = CircleShape
            )
        )),
        scale = if (cinema) {
            IconButtonDefaults.scale(focusedScale = 1f + 4f / 33f, pressedScale = CinemaTokens.PRESSED_SCALE)
        } else {
            IconButtonDefaults.scale()
        },
        shape = IconButtonDefaults.shape(
            shape = CircleShape
        )
    ) {
        Icon(
            painter = painter,
            contentDescription = contentDescription,
            modifier = Modifier.size(if (cinema) CinemaDetailSize.ButtonIcon else 22.dp)
        )
    }
}

@OptIn(ExperimentalTvMaterial3Api::class, ExperimentalComposeUiApi::class)
@Composable
private fun ActionIconButton(
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null,
    painter: Painter? = null,
    contentDescription: String,
    onClick: () -> Unit,
    onLongPress: (() -> Unit)? = null,
    enabled: Boolean = true,
    selected: Boolean = false,
    // When true this icon button is a state toggle (watched/unwatched) and announces itself as
    // such; the library add/remove button is a plain action and leaves this off.
    toggleable: Boolean = false,
    selectedContainerColor: Color = Color(0xFF7CFF9B),
    selectedContentColor: Color = Color.Black,
    onFocused: () -> Unit = {},
    focusRequester: FocusRequester? = null
) {
    var longPressTriggered by remember { mutableStateOf(false) }
    val longPressKeyTracker = rememberLongPressKeyTracker()
    val upTarget = LocalHeroActionUp.current
    val cinema = LocalCinemaStyle.current

    IconButton(
        onClick = {
            if (longPressTriggered) {
                longPressTriggered = false
            } else {
                onClick()
            }
        },
        enabled = enabled,
        modifier = Modifier
            .then(if (focusRequester != null) Modifier.focusRequester(focusRequester) else Modifier)
            .size(if (cinema) CinemaDetailSize.Button else NuvioTheme.spacing.xxxl)
            .buttonBlur(CircleShape)
            .onFocusChanged { state ->
                if (state.isFocused) onFocused()
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                if (native.action == AndroidKeyEvent.ACTION_DOWN && native.repeatCount == 0 && isSelectKey(native.keyCode)) {
                    longPressTriggered = false
                }
                if (onLongPress != null && native.action == AndroidKeyEvent.ACTION_DOWN) {
                    if (native.keyCode == AndroidKeyEvent.KEYCODE_MENU) {
                        longPressTriggered = true
                        if (native.repeatCount == 0) onLongPress()
                        return@onPreviewKeyEvent true
                    }
                }
                if (onLongPress != null &&
                    longPressKeyTracker.handle(native, ::isSelectKey) {
                        longPressTriggered = true
                        onLongPress()
                    }
                ) {
                    if (native.action == AndroidKeyEvent.ACTION_UP) {
                        longPressTriggered = false
                    }
                    return@onPreviewKeyEvent true
                }

                if (native.action == AndroidKeyEvent.ACTION_UP && longPressTriggered) {
                    if (isSelectOrMenuKey(native.keyCode)) {
                        longPressTriggered = false
                        return@onPreviewKeyEvent true
                    }
                }
                false
            }
            .focusProperties { up = upTarget }
            .semantics {
                if (toggleable) {
                    role = Role.Checkbox
                    toggleableState = if (selected) ToggleableState.On else ToggleableState.Off
                }
            }
            .then(if (cinema || selected) Modifier else Modifier.nuvioControlSurface(CircleShape)),
        colors = IconButtonDefaults.colors(
            containerColor = when {
                cinema && selected -> CinemaTokens.GlassFillStrong
                cinema -> CinemaTokens.GlassControl
                selected -> selectedContainerColor
                else -> NuvioTheme.colors.BackgroundCard
            },
            focusedContainerColor = if (cinema) CinemaTokens.GlassFocused else NuvioTheme.colors.Secondary,
            contentColor = if (selected && !cinema) selectedContentColor else NuvioTheme.colors.TextPrimary,
            focusedContentColor = if (cinema) CinemaTokens.TextOnLight else NuvioTheme.colors.OnSecondary
        ).let { if (cinema || selected) it else v2IconButtonColors(it) },
        border = if (cinema) {
            IconButtonDefaults.border(border = cinemaGlassBorder(CircleShape), focusedBorder = Border.None)
        } else v2IconButtonBorder(IconButtonDefaults.border(
            focusedBorder = Border(
                border = NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs),
                shape = CircleShape
            )
        )),
        scale = if (cinema) {
            IconButtonDefaults.scale(focusedScale = 1f + 4f / 33f, pressedScale = CinemaTokens.PRESSED_SCALE)
        } else {
            IconButtonDefaults.scale()
        },
        shape = IconButtonDefaults.shape(
            shape = CircleShape
        )
    ) {
        when {
            painter != null -> Icon(
                painter = painter,
                contentDescription = contentDescription,
                modifier = Modifier.size(if (cinema) CinemaDetailSize.ButtonIcon else 22.dp)
            )
            icon != null -> Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                modifier = Modifier.size(if (cinema) CinemaDetailSize.ButtonIcon else NuvioTheme.spacing.xl)
            )
        }
    }
}

/** A title's release status in the app's language; one we don't know is shown as the provider wrote it. */
@Composable
internal fun metaStatusLabel(status: String?, isSeries: Boolean): String? {
    val raw = status?.trim()?.takeIf { it.isNotBlank() } ?: return null
    val label = when (raw.lowercase()) {
        "ended" -> if (isSeries) R.string.series_status_ended else R.string.movie_status_ended
        "continuing", "returning series" -> if (isSeries) R.string.series_status_continuing else R.string.movie_status_continuing
        "current" -> if (isSeries) R.string.series_status_current else R.string.movie_status_current
        "cancelled", "canceled" -> if (isSeries) R.string.series_status_cancelled else R.string.movie_status_cancelled
        "released" -> if (isSeries) R.string.series_status_released else R.string.movie_status_released
        "planned" -> if (isSeries) R.string.series_status_planned else R.string.movie_status_planned
        "rumored" -> if (isSeries) R.string.series_status_rumored else R.string.movie_status_rumored
        "in production" -> if (isSeries) R.string.series_status_in_production else R.string.movie_status_in_production
        "post production" -> if (isSeries) R.string.series_status_post_production else R.string.movie_status_post_production
        else -> return raw
    }
    return stringResource(label)
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MetaInfoRow(
    meta: Meta,
    hideImdbRating: Boolean,
    showFullReleaseDate: Boolean = true,
    tmdbRating: Float? = null
) {
    val context = LocalContext.current
    val genresText = remember(meta.genres) {
        meta.genres
            .take(MAX_VISIBLE_HERO_GENRES)
            .joinToString(" • ") { localizedGenreLabel(context, it) }
    }
    val runtimeText = remember(meta.runtime) { meta.runtime?.let { formatRuntime(it) } }
    val yearText = remember(meta.releaseInfo, meta.released, meta.type, showFullReleaseDate) {
        if (showFullReleaseDate && meta.type == ContentType.MOVIE) {
            formatFullReleaseDate(meta.released)
                ?: formatYearRange(meta.releaseInfo)
        } else {
            formatYearRange(meta.releaseInfo)
        }
    }
    val imdbRating = if (hideImdbRating) null else meta.imdbRating
    val reserveImdbRatingHeight = meta.imdbRating != null
    val shouldShowImdbRating = imdbRating != null
    val shouldShowTmdbRating = tmdbRating != null
    val tmdbModel = remember(context) {
        ImageRequest.Builder(context)
            .data(com.nuvio.tv.R.raw.mdblist_tmdb)
            .build()
    }
    val ageRatingBadge = remember(meta.ageRating) {
        meta.ageRating?.trim()?.takeIf { it.isNotBlank() }
    }
    val isSeries = meta.type == ContentType.SERIES || meta.type == ContentType.TV
    val statusBadge = metaStatusLabel(meta.status, isSeries)?.uppercase()
    Log.d("HeroBadge", "name=${meta.name} ageRating=${meta.ageRating} status=${meta.status} ageRatingBadge=$ageRatingBadge statusBadge=$statusBadge")
    val secondaryItems = remember(runtimeText, meta.country, meta.language) {
        buildList<String> {
            runtimeText?.takeIf { it.isNotBlank() }?.let { add(it) }
            meta.country?.trim()?.takeIf { it.isNotBlank() }?.let { add(normalizeCountryLabel(it)) }
            meta.language?.trim()?.takeIf { it.isNotBlank() }?.let { add(it.uppercase()) }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
        // Primary row: Genres, Release, Ratings
        Row(
            modifier = if (reserveImdbRatingHeight) Modifier.height(30.dp) else Modifier,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (meta.genres.isNotEmpty()) {
                Text(
                    text = genresText,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.labelLarge,
                    color = NuvioTheme.extendedColors.textSecondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (yearText != null || shouldShowImdbRating || shouldShowTmdbRating) {
                    MetaInfoDivider()
                }
            }

            yearText?.let { year ->
                Text(
                    text = year,
                    style = MaterialTheme.typography.labelLarge,
                    color = NuvioTheme.extendedColors.textSecondary
                )
                if (shouldShowImdbRating || shouldShowTmdbRating) {
                    MetaInfoDivider()
                }
            }

            imdbRating?.let { rating ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
                ) {
                    ImdbRatingSourceLabel(
                        logoModifier = Modifier.size(30.dp),
                        textStyle = MaterialTheme.typography.labelLarge,
                        textColor = NuvioTheme.extendedColors.textSecondary
                    )
                    val ratingText = remember(rating) { String.format("%.1f", rating) }
                    Text(
                        text = ratingText,
                        style = MaterialTheme.typography.labelLarge,
                        color = NuvioTheme.extendedColors.textSecondary
                    )
                }
            }

            tmdbRating?.let { rating ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs)
                ) {
                    AsyncImage(
                        model = tmdbModel,
                        contentDescription = null,
                        modifier = Modifier.size(NuvioTheme.spacing.xl),
                        contentScale = ContentScale.Fit
                    )
                    val ratingText = remember(rating) { (rating * 10).toInt().toString() }
                    Text(
                        text = ratingText,
                        style = MaterialTheme.typography.labelLarge,
                        color = NuvioTheme.extendedColors.textSecondary
                    )
                }
            }
        }

        // Secondary row: Runtime, Age Rating, Status, Country, Language
        if (ageRatingBadge != null || statusBadge != null || secondaryItems.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (ageRatingBadge != null && statusBadge != null) {
                    CombinedMetaBadge(
                        leftText = ageRatingBadge,
                        leftColor = NuvioTheme.colors.TextSecondary,
                        rightText = statusBadge,
                        rightColor = NuvioTheme.colors.TextPrimary
                    )
                } else {
                    ageRatingBadge?.let { badge ->
                        HeroMetaBadge(text = badge)
                    }
                    statusBadge?.let { badge ->
                        HeroMetaBadge(
                            text = badge,
                            contentColor = NuvioTheme.colors.TextPrimary
                        )
                    }
                }
                if ((ageRatingBadge != null || statusBadge != null) && secondaryItems.isNotEmpty()) {
                    MetaInfoDivider()
                }
                secondaryItems.forEachIndexed { index, value ->
                    Text(
                        text = value,
                        style = MaterialTheme.typography.labelMedium,
                        color = NuvioTheme.colors.TextPrimary
                    )
                    if (index < secondaryItems.lastIndex) {
                        MetaInfoDivider()
                    }
                }
            }
        }
    }
}

@Composable
private fun HeroMetaBadge(
    text: String,
    contentColor: Color = NuvioTheme.colors.TextSecondary
) {
    Box(
        modifier = Modifier
            .border(
                border = BorderStroke(NuvioTheme.spacing.hairline, contentColor.copy(alpha = 0.55f)),
                shape = RoundedCornerShape(6.dp)
            )
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            maxLines = 1
        )
    }
}

@Composable
private fun CombinedMetaBadge(
    leftText: String,
    leftColor: Color = NuvioTheme.colors.TextSecondary,
    rightText: String,
    rightColor: Color = NuvioTheme.colors.TextPrimary
) {
    val dividerColor = leftColor.copy(alpha = 0.55f)
    Row(
        modifier = Modifier
            .border(
                border = BorderStroke(NuvioTheme.spacing.hairline, dividerColor),
                shape = RoundedCornerShape(6.dp)
            )
            .padding(horizontal = NuvioTheme.spacing.sm, vertical = NuvioTheme.spacing.xs),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)
    ) {
        Text(
            text = leftText,
            style = MaterialTheme.typography.labelMedium,
            color = leftColor,
            maxLines = 1
        )
        Box(
            modifier = Modifier
                .width(NuvioTheme.spacing.hairline)
                .height(NuvioTheme.spacing.md)
                .background(dividerColor)
        )
        Text(
            text = rightText,
            style = MaterialTheme.typography.labelMedium,
            color = rightColor,
            maxLines = 1
        )
    }
}

internal fun normalizeCountryLabel(raw: String): String {
    val displayLocale = Locale.getDefault()
    return raw
        .split(",")
        .joinToString(", ") { part ->
            val code = part.trim()
            if (code.matches(Regex("[A-Za-z]{2}"))) {
                Locale("", code).getDisplayCountry(displayLocale).takeIf { it.isNotBlank() } ?: code
            } else {
                code
            }
        }
}

private fun isSelectKey(keyCode: Int): Boolean {
    return keyCode == AndroidKeyEvent.KEYCODE_DPAD_CENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_ENTER ||
        keyCode == AndroidKeyEvent.KEYCODE_NUMPAD_ENTER
}

private fun isSelectOrMenuKey(keyCode: Int): Boolean {
    return isSelectKey(keyCode) || keyCode == AndroidKeyEvent.KEYCODE_MENU
}


internal fun formatYearRange(releaseInfo: String?): String? {
    if (releaseInfo.isNullOrBlank()) return null
    return releaseInfo.trim()
}

/**
 * Null when the runtime is zero or unparseable-as-positive.
 *
 * TMDB answers with runtime 0, not null, for a title whose length it does not know yet, so
 * every branch below could reach the end with a total of zero and render a literal "0m" in the
 * metadata row. The caller already drops a null.
 */
internal fun formatRuntime(runtime: String): String? {
    val trimmed = runtime.trim()
    // Already in "Xh Ym" or "Xh" format
    if (trimmed.contains('h') || trimmed.contains('m')) {
        val hours = Regex("(\\d+)\\s*h").find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val mins = Regex("(\\d+)\\s*m").find(trimmed)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        val total = hours * 60 + mins
        if (total > 0) return if (total >= 60) {
            val h = total / 60; val m = total % 60
            if (m > 0) "${h}h ${m}m" else "${h}h"
        } else "${total}m"
    }
    // "H:MM" or "HH:MM" format
    if (trimmed.contains(':')) {
        val parts = trimmed.split(':')
        val hours = parts.getOrNull(0)?.toIntOrNull() ?: 0
        val mins = parts.getOrNull(1)?.toIntOrNull() ?: 0
        val total = hours * 60 + mins
        if (total > 0) return if (total >= 60) {
            val m = total % 60
            if (m > 0) "${hours}h ${m}m" else "${hours}h"
        } else "${total}m"
    }
    // Plain number (minutes)
    val minutes = trimmed.filter { it.isDigit() }.toIntOrNull() ?: return runtime
    if (minutes <= 0) return null
    return if (minutes >= 60) {
        val hours = minutes / 60
        val mins = minutes % 60
        if (mins > 0) "${hours}h ${mins}m" else "${hours}h"
    } else {
        "${minutes}m"
    }
}

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun MetaInfoDivider() {
    Text(
        text = "•",
        style = MaterialTheme.typography.labelLarge,
        color = NuvioTheme.extendedColors.textTertiary
    )
}

/** Nuvio V2: glass body (from nuvioControlSurface) shows through; focus is the accent bloom. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun v2IconButtonColors(original: androidx.tv.material3.ButtonColors): androidx.tv.material3.ButtonColors =
    if (com.nuvio.tv.ui.v2.appearance.LocalV2Appearance.current == null) original else IconButtonDefaults.colors(
        containerColor = Color.Transparent,
        focusedContainerColor = NuvioTheme.colors.Secondary.copy(alpha = .24f),
        contentColor = NuvioTheme.colors.TextPrimary,
        focusedContentColor = NuvioTheme.colors.TextPrimary
    )

@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
private fun v2IconButtonBorder(original: androidx.tv.material3.ButtonBorder): androidx.tv.material3.ButtonBorder =
    if (com.nuvio.tv.ui.v2.appearance.LocalV2Appearance.current == null) original
    else IconButtonDefaults.border(border = Border.None, focusedBorder = Border.None)
