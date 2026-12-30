package com.nuvio.tv.ui.screens.player

import androidx.compose.ui.zIndex
import com.nuvio.tv.ui.components.cinemaFocusShape
import com.nuvio.tv.ui.screens.player.seekpreview.SeekPreviewController
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.nuvio.tv.ui.theme.CinemaGlyphs

import android.view.KeyEvent
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.animateContentSize
import androidx.compose.foundation.layout.absolutePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.times
import androidx.tv.material3.ClickableSurfaceDefaults
import androidx.tv.material3.Icon
import com.nuvio.tv.ui.components.tv.Surface
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.data.local.InternalPlayerEngine
import com.nuvio.tv.domain.model.StreamBadge
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.localizeEpisodeTitle
import kotlinx.coroutines.delay

/** What the Cinema controls can do. Every action is the one the standard controls call. */
internal class CinemaPlayerActions(
    val playPause: () -> Unit,
    val playNext: () -> Unit,
    val seekTo: (Long) -> Unit,
    val subtitles: () -> Unit,
    val toggleSubtitles: () -> Unit,
    val audio: () -> Unit,
    val more: () -> Unit,
    val setSpeed: (Float) -> Unit,
    val aspect: () -> Unit,
    val switchEngine: () -> Unit,
    val external: (() -> Unit)?,
    val streamInfo: () -> Unit,
    val report: () -> Unit,
    val chapters: () -> Unit,
    val episodes: () -> Unit,
    val sources: () -> Unit,
    val discTitles: () -> Unit,
    val party: (() -> Unit)?,
    val resetHideTimer: () -> Unit,
    val hide: () -> Unit
)

/** Skip and next-episode pills sit this far up while the controls are showing. */
internal val CinemaPillLift = 155.dp

/** From the bottom of the screen to the bottom of the times. */
private val TimelineBottom = 63.dp
// Transport segments are painted side by side, so transparency does not stack.
private val Played = Color(0xFFF4F4F4).copy(alpha = 0.56f)
private val Buffered = Color(0xFFEBEBEB).copy(alpha = 0.40f)
private val Remaining = Color(0xFFECECEC).copy(alpha = 0.26f)
private val ControlFill = Color(0xD1202121)
private val ControlOpen = Color(0xE6787979)

private enum class PlayerMenu { SUBTITLES, AUDIO, MORE }

/**
 * Title and round buttons above the time line. OK on the time line plays and pauses, so it is where
 * focus starts; up goes to the buttons and from there to the skip pill; down opens the player trays.
 */
@Composable
internal fun CinemaPlayerControls(
    onResumeTitle: (com.nuvio.tv.domain.model.WatchProgress) -> Unit,
    uiState: PlayerUiState,
    badges: List<StreamBadge>,
    viewModel: PlayerViewModel,
    actions: CinemaPlayerActions,
    scrubberFocus: FocusRequester,
    playPauseFocus: FocusRequester,
    pillFocus: FocusRequester?,
    sceneCastSelection: SceneCastSelection,
    /** Puts the cards of who is in the scene at the bottom right of the screen. */
    sceneCastModifier: Modifier,
    modifier: Modifier = Modifier,
    seekPreview: SeekPreviewController? = null
) {
    val timeline = viewModel.playbackTimeline.collectAsState()
    val isLive by remember { derivedStateOf { timeline.value.isLive } }
    val firstButton = remember { FocusRequester() }
    val trayFocus = remember { FocusRequester() }
    var onTray by remember { mutableStateOf(false) }
    val menuButtons = remember { PlayerMenu.entries.associateWith { FocusRequester() } }
    var scrubbing by remember { mutableStateOf(false) }
    var onButtons by remember { mutableStateOf(false) }
    var trayOpen by remember { mutableStateOf(false) }
    val sceneCastFocus = remember { FocusRequester() }

    val menu = when {
        uiState.showMoreDialog -> PlayerMenu.MORE
        uiState.showAudioOverlay -> PlayerMenu.AUDIO
        uiState.showSubtitleOverlay -> PlayerMenu.SUBTITLES
        else -> null
    }
    // A menu that closes hands focus back to its own button.
    var lastMenu by remember { mutableStateOf<PlayerMenu?>(null) }
    LaunchedEffect(menu) {
        if (menu != null) {
            lastMenu = menu
        } else {
            lastMenu?.let { menuButtons.getValue(it).requestFocusAfterFrames(frames = 1) }
            lastMenu = null
        }
    }

    val titleRoom = LocalConfiguration.current.screenWidthDp.dp - CinemaTokens.SideMargin * 2 - PauseSceneCastWidth - 24.dp
    val showsSceneCast = uiState.showsSceneCastInControls && !scrubbing && !trayOpen && menu == null

    // The time line always runs left to right, and the buttons keep their place beside it.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Column(
            modifier = modifier
                .padding(start = CinemaTokens.SideMargin, end = CinemaTokens.SideMargin, bottom = if (isLive) TimelineBottom else 0.dp)
        ) {
            val titleAlpha = animateFloatAsState(if (scrubbing) 0f else 1f, tween(200), label = "playerTitle")
            Row(
                // Above the scrubber, so the hint under a focused button is drawn over it.
                modifier = Modifier.fillMaxWidth().zIndex(1f).graphicsLayer { alpha = titleAlpha.value },
                horizontalArrangement = Arrangement.spacedBy(24.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                PlayerTitle(
                    uiState,
                    badges,
                    Modifier.padding(start = 3.dp).weight(1f).then(
                        // A long line of details ends before the cards.
                        if (showsSceneCast) Modifier.wrapContentWidth(Alignment.Start).widthIn(max = titleRoom) else Modifier
                    )
                )
                RoundButtons(
                    uiState = uiState,
                    actions = actions,
                    isLive = isLive,
                    open = menu,
                    firstFocus = firstButton,
                    playPauseFocus = playPauseFocus,
                    menuFocus = menuButtons,
                    keys = Modifier.playerKeys(
                        onUp = { if (showsSceneCast) sceneCastFocus.tryFocus() else pillFocus?.tryFocus() },
                        onDown = { if (isLive) actions.hide() else scrubberFocus.tryFocus() },
                        onFocused = actions.resetHideTimer
                    ),
                    modifier = Modifier.onFocusChanged { onButtons = it.hasFocus }
                )
            }
            Spacer(Modifier.height(11.5.dp))
            if (isLive) {
                LiveWatchedTime(timeline)
            } else {
                Scrubber(
                    viewModel = viewModel,
                    chapters = uiState.chapters,
                    showChapterTitle = uiState.showChapterTitle,
                    paused = !uiState.isPlaying && !uiState.isBuffering,
                    dimmed = onTray || onButtons || menu != null,
                    scrubbing = scrubbing,
                    onScrubbing = { scrubbing = it },
                    focus = scrubberFocus,
                    playPauseFocus = playPauseFocus,
                    actions = actions,
                    onUp = { firstButton.tryFocus() },
                    onDown = { trayFocus.tryFocus() },
                    seekPreview = seekPreview
                )
                PlayerTrays(
                    uiState, viewModel, trayFocus, scrubberFocus, onResumeTitle,
                    onOpenChange = { trayOpen = it },
                    modifier = Modifier.onFocusChanged { onTray = it.hasFocus }
                )
            }
        }
    }
    ControlsSceneCast(
        uiState = uiState,
        viewModel = viewModel,
        selection = sceneCastSelection,
        visible = showsSceneCast,
        focus = sceneCastFocus,
        onUp = if (pillFocus == null) null else ({ pillFocus.tryFocus() }),
        onDown = { firstButton.tryFocus() },
        onResume = {
            // The cards go away with the pause.
            scrubberFocus.tryFocus()
            actions.playPause()
        },
        onFocused = actions.resetHideTimer,
        onFocusLost = { scrubberFocus.requestFocusAfterFrames(frames = 1) },
        modifier = sceneCastModifier
    )
}

/** From the bottom of the screen to the cards: just over the round buttons. */
private val SceneCastLift = CinemaPillLift + 5.dp

/** Whether the Cinema controls have who is in the scene to show, as soon as the video is paused. */
internal val PlayerUiState.showsSceneCastInControls: Boolean
    get() = !sceneCast.isEmpty && pauseOverlayEnabled && pauseSceneCastEnabled && !isLive &&
        !isPlaying && !isBuffering && !playbackEnded &&
        // These open where the cards are.
        !showEpisodesPanel && !showSourcesPanel && postPlayMode !is PostPlayMode.AutoPlay

/**
 * The pause screen's cards over the controls: the same people, found once. Up from the round buttons
 * leads here; the keys do what they do on the pause screen, and down goes back to the buttons.
 */
@Composable
private fun ControlsSceneCast(
    uiState: PlayerUiState,
    viewModel: PlayerViewModel,
    selection: SceneCastSelection,
    visible: Boolean,
    focus: FocusRequester,
    /** Null when there is nothing over the cards. */
    onUp: (() -> Unit)?,
    onDown: () -> Unit,
    onResume: () -> Unit,
    onFocused: () -> Unit,
    onFocusLost: suspend () -> Unit,
    modifier: Modifier
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    var focused by remember { mutableStateOf(false) }
    // Whether the remote is still here as far as the viewer knows, when the cards go away under it.
    val holdsFocus = remember { booleanArrayOf(false) }
    val latestFocusLost by rememberUpdatedState(onFocusLost)
    LaunchedEffect(visible) {
        if (!visible && holdsFocus[0]) {
            holdsFocus[0] = false
            latestFocusLost()
        }
    }
    fun leave(to: () -> Unit) {
        holdsFocus[0] = false
        to()
    }
    Box(
        modifier
            .absolutePadding(right = CinemaTokens.SideMargin, bottom = SceneCastLift)
            .focusRequester(focus)
            .onFocusChanged {
                focused = it.isFocused
                if (it.isFocused) {
                    holdsFocus[0] = true
                    onFocused()
                }
            }
            .onPreviewKeyEvent { event ->
                val key = event.nativeKeyEvent
                val confirms = key.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || key.keyCode == KeyEvent.KEYCODE_ENTER ||
                    key.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                val moves = key.keyCode == KeyEvent.KEYCODE_DPAD_UP || key.keyCode == KeyEvent.KEYCODE_DPAD_DOWN ||
                    key.keyCode == KeyEvent.KEYCODE_DPAD_LEFT || key.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                if (!confirms && !moves) return@onPreviewKeyEvent false
                if (key.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent true
                val used = selection.onKey(
                    keyCode = key.keyCode,
                    isRepeat = key.repeatCount > 0,
                    state = uiState.sceneCast,
                    isRtl = isRtl,
                    onButton = viewModel.controller::pressSceneCastButton,
                    onPick = viewModel.controller::pickSceneCast
                )
                if (!used) {
                    when {
                        confirms -> if (key.repeatCount == 0) leave(onResume)
                        key.keyCode == KeyEvent.KEYCODE_DPAD_UP -> onUp?.let { leave(it) }
                        key.keyCode == KeyEvent.KEYCODE_DPAD_DOWN -> leave(onDown)
                    }
                }
                true
            }
            .focusable(enabled = visible)
    ) {
        PauseSceneCast(
            state = uiState.sceneCast,
            selection = selection,
            // The video behind is on its own surface, which glass cannot bend.
            backdrop = null,
            visible = visible,
            focused = focused
        )
    }
}

@Composable
private fun LiveWatchedTime(timeline: State<PlaybackTimelineState>) {
    val watched by remember(timeline) { derivedStateOf { formatTime(timeline.value.watchedDurationMs) } }
    Text(
        text = stringResource(R.string.player_live_watched, watched),
        style = TimeText,
        color = Color.White,
        modifier = Modifier.padding(top = 10.5.dp)
    )
}

@Composable
private fun PlayerTitle(uiState: PlayerUiState, badges: List<StreamBadge>, modifier: Modifier) {
    val season = uiState.currentSeason
    val episode = uiState.currentEpisode
    val context = LocalContext.current
    val isEpisode = season != null && episode != null
    Column(modifier = modifier) {
        val line = if (season != null && episode != null) {
            listOfNotNull(
                stringResource(R.string.season_episode_format, season, episode),
                uiState.currentEpisodeTitle?.takeIf { it.isNotBlank() }?.localizeEpisodeTitle(context)
            ).joinToString(" · ")
        } else {
            ""
        }
        val metadata = listOfNotNull(
            line.takeIf { it.isNotBlank() } ?: uiState.releaseYear?.takeIf { it.isNotBlank() },
            uiState.currentStreamAddonName?.takeIf { it.isNotBlank() },
            "HDR".takeIf { uiState.isHdrVideo && badges.isEmpty() },
            "${uiState.playbackSpeed}×".takeIf { uiState.playbackSpeed != 1f }
        ).joinToString("  ·  ")
        if (metadata.isNotEmpty() || badges.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (metadata.isNotEmpty()) {
                    Text(
                        text = metadata,
                        style = TextStyle(fontSize = 13.sp, lineHeight = 17.sp, fontWeight = FontWeight.Medium),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false).background(ControlFill, CircleShape)
                            .padding(horizontal = 10.dp, vertical = 3.dp)
                    )
                }
                if (badges.isNotEmpty()) PlayerBadges(badges = badges, modifier = Modifier.widthIn(max = 220.dp))
            }
        }
        val name = if (isEpisode) uiState.contentName ?: uiState.title else uiState.title
        val logo = uiState.logo?.takeIf { it.isNotBlank() }
        var logoFailed by remember(logo) { mutableStateOf(false) }
        if (logo != null && !logoFailed) {
            AsyncImage(
                model = remember(context, logo) {
                    ImageRequest.Builder(context)
                        .data(logo)
                        .memoryCacheKey(logo)
                        .crossfade(true)
                        .build()
                },
                contentDescription = name,
                contentScale = ContentScale.Fit,
                alignment = Alignment.BottomStart,
                onError = { logoFailed = true },
                modifier = Modifier
                    .padding(top = 6.dp)
                    .height(LogoHeight)
                    .widthIn(max = LogoMaxWidth)
            )
        } else {
            Text(
                text = name,
                style = TextStyle(fontSize = 28.sp, lineHeight = 36.sp, fontWeight = FontWeight.Bold),
                color = Color.White,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private val LogoHeight = 64.dp
private val LogoMaxWidth = 360.dp

@Composable
private fun RoundButtons(
    uiState: PlayerUiState,
    actions: CinemaPlayerActions,
    isLive: Boolean,
    open: PlayerMenu?,
    firstFocus: FocusRequester,
    playPauseFocus: FocusRequester,
    menuFocus: Map<PlayerMenu, FocusRequester>,
    keys: Modifier,
    modifier: Modifier
) {
    Row(
        modifier = modifier.padding(bottom = 1.5.dp),
        horizontalArrangement = Arrangement.spacedBy(16.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (isLive) {
            val canPause = uiState.isPlaying || uiState.isBuffering
            RoundButton(
                icon = if (canPause) CinemaGlyphs.Pause else CinemaGlyphs.Play,
                label = stringResource(if (canPause) R.string.cd_pause else R.string.cd_play),
                onClick = actions.playPause,
                modifier = Modifier.focusRequester(playPauseFocus).then(keys),
                expands = false
            )
        }
        RoundButton(
            CinemaGlyphs.Layers,
            stringResource(R.string.cd_sources),
            actions.sources,
            Modifier.focusRequester(firstFocus).then(keys)
        )
        if (uiState.currentSeason != null && uiState.currentEpisode != null) {
            RoundButton(CinemaGlyphs.Episodes, stringResource(R.string.cd_episodes), actions.episodes, keys)
        }
        if (uiState.hasSubtitleChoice()) {
            RoundButton(
                CinemaGlyphs.Captions,
                stringResource(R.string.cd_subtitles),
                actions.subtitles,
                Modifier.focusRequester(menuFocus.getValue(PlayerMenu.SUBTITLES)).then(keys),
                onLongClick = actions.toggleSubtitles,
                open = open == PlayerMenu.SUBTITLES
            )
        }
        if (uiState.audioTracks.isNotEmpty()) {
            RoundButton(
                CinemaGlyphs.AudioRing,
                stringResource(R.string.cd_audio_tracks),
                actions.audio,
                Modifier.focusRequester(menuFocus.getValue(PlayerMenu.AUDIO)).then(keys),
                open = open == PlayerMenu.AUDIO
            )
        }
        RoundButton(
            CinemaGlyphs.More,
            stringResource(R.string.cd_more_actions),
            actions.more,
            Modifier.focusRequester(menuFocus.getValue(PlayerMenu.MORE)).then(keys),
            open = open == PlayerMenu.MORE
        )
    }
}

internal fun PlayerUiState.hasSubtitleChoice() =
    subtitleTracks.isNotEmpty() || serverSubtitleTracks.isNotEmpty() || addonSubtitles.isNotEmpty() || isLoadingAddonSubtitles

/** Everything that has no button of its own. */
@Composable
internal fun CinemaMoreMenu(
    uiState: PlayerUiState,
    isLive: Boolean,
    actions: CinemaPlayerActions,
    partyActive: Boolean,
    reportCodeVisible: Boolean,
    modifier: Modifier
) {
    val open = uiState.showMoreDialog
    var speeds by remember { mutableStateOf(false) }
    LaunchedEffect(open) { if (open) speeds = false }
    BackHandler(enabled = open && speeds) { speeds = false }
    val grow = animateFloatAsState(if (open) 1f else 0f, if (open) CinemaTokens.menuOpen else CinemaTokens.menuClose, label = "moreMenu")
    val showing by remember { derivedStateOf { grow.value > 0f } }
    if (!open && !showing) return

    val rows = mutableListOf<CinemaMenuRow>()
    // The menu goes first, so that a panel opening next does not have to share the screen with it.
    fun command(key: String, label: String, detail: String? = null, action: () -> Unit) {
        rows += CinemaMenuRow.Choice(key, label, detail = detail) {
            actions.more()
            action()
        }
    }
    if (speeds) {
        PLAYBACK_SPEEDS.forEach { speed ->
            rows += CinemaMenuRow.Choice("speed:$speed", formatSpeedLabel(speed), speed == uiState.playbackSpeed) {
                actions.setSpeed(speed)
                speeds = false
            }
        }
    } else {
        if (!isLive) {
            command("start", stringResource(R.string.cinema_player_from_beginning)) { actions.seekTo(0L) }
        }
        val canPlayNext = uiState.nextEpisode?.hasAired == true &&
            (uiState.postPlayMode as? PostPlayMode.AutoPlay)?.let { !it.searching && it.countdownSec == null } != false
        if (canPlayNext) command("next", stringResource(R.string.next_episode_label), action = actions.playNext)
        if (uiState.chapters.isNotEmpty() && !isLive) {
            command("chapters", stringResource(R.string.player_chapters), action = actions.chapters)
        }
        if (uiState.discTitles.size > 1 && uiState.internalPlayerEngine != InternalPlayerEngine.MVP_PLAYER) {
            command("disc", stringResource(R.string.player_disc_titles), action = actions.discTitles)
        }
        rows += CinemaMenuRow.Open(
            "speed",
            stringResource(R.string.cinema_player_speed),
            formatSpeedLabel(uiState.playbackSpeed)
        ) { speeds = true }
        rows += CinemaMenuRow.Choice(
            key = "aspect",
            label = stringResource(R.string.cinema_player_picture_size),
            detail = stringResource(uiState.aspectMode.labelResId),
            onClick = actions.aspect
        )
        command("stream", stringResource(R.string.cinema_player_stream_details), action = actions.streamInfo)
        actions.party?.let {
            val state = if (partyActive) stringResource(R.string.subtitle_style_on) else null
            command("party", stringResource(R.string.party_title), state, it)
        }
        rows += CinemaMenuRow.Divider("line")
        command("engine", stringResource(R.string.cd_switch_player_engine), action = actions.switchEngine)
        actions.external?.let { command("external", stringResource(R.string.cd_open_external_player), action = it) }
        if (uiState.playbackIssueReportsEnabled) {
            val idle = uiState.playbackIssueReportStatus != PlaybackIssueReportStatus.Sending &&
                uiState.playbackIssueReportStatus != PlaybackIssueReportStatus.Sent
            rows += CinemaMenuRow.Choice(
                key = "report",
                label = stringResource(R.string.player_report_issue),
                detail = when {
                    reportCodeVisible -> uiState.playbackIssueReportId
                    uiState.playbackIssueReportStatus == PlaybackIssueReportStatus.Sending ->
                        stringResource(R.string.player_report_issue_sending_button)
                    uiState.playbackIssueReportStatus == PlaybackIssueReportStatus.Sent ->
                        stringResource(R.string.player_report_issue_sent_button)
                    else -> null
                },
                onClick = { if (idle) actions.report() }
            )
        }
    }
    CinemaPlayerMenu(
        title = stringResource(if (speeds) R.string.cinema_player_speed else R.string.cinema_player_more),
        page = speeds,
        rows = rows,
        open = open,
        startKey = if (speeds) null else "start",
        modifier = modifier
            .padding(end = cinemaMenuInset(0), bottom = CinemaMenuLift)
            .graphicsLayer { alpha = grow.value }
    )
}

@Composable
private fun Scrubber(
    viewModel: PlayerViewModel,
    chapters: List<PlayerChapter>,
    showChapterTitle: Boolean,
    paused: Boolean,
    dimmed: Boolean,
    scrubbing: Boolean,
    onScrubbing: (Boolean) -> Unit,
    focus: FocusRequester,
    playPauseFocus: FocusRequester,
    actions: CinemaPlayerActions,
    onUp: () -> Unit,
    onDown: () -> Unit,
    seekPreview: SeekPreviewController?
) {
    val timeline = viewModel.playbackTimeline.collectAsState()
    val label = stringResource(R.string.cd_seek_bar)
    val duration by remember(timeline) { derivedStateOf { timeline.value.duration } }
    val act by rememberUpdatedState(actions)
    // Every step restarts the wait; the bar settles a moment after the last one.
    var steps by remember { mutableIntStateOf(0) }
    LaunchedEffect(steps) {
        if (steps > 0) {
            delay(1_600)
            onScrubbing(false)
        }
    }
    Timeline(
        viewModel = viewModel,
        timeline = timeline,
        chapters = chapters,
        showChapterTitle = showChapterTitle,
        paused = paused,
        dimmed = dimmed,
        scrubbing = scrubbing,
        seekPreview = seekPreview,
        onChapterClick = act.chapters,
        chapterKeys = Modifier.playerKeys(
            onUp = { focus.tryFocus() },
            onDown = onDown,
            onFocused = act.resetHideTimer
        ),
        modifier = Modifier
            .focusRequester(focus)
            .focusRequester(playPauseFocus)
            .onFocusChanged { if (it.isFocused) act.resetHideTimer() }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val down = native.action == KeyEvent.ACTION_DOWN
                when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (down) {
                            onScrubbing(true)
                            steps++
                            viewModel.onEvent(
                                PlayerEvent.OnPreviewSeekBy(
                                    PlayerScrubRates.deltaMsForKeyRepeat(
                                        repeatCount = native.repeatCount,
                                        forward = native.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT
                                    )
                                )
                            )
                        } else {
                            viewModel.onEvent(PlayerEvent.OnCommitPreviewSeek)
                        }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                        // Holding OK must not toggle over and over.
                        if (down && native.repeatCount == 0) act.playPause()
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (down) { onScrubbing(false); onUp() }
                        true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (down) { onScrubbing(false); onDown() }
                        true
                    }
                    else -> false
                }
            }
            .cinemaFocusShape(RoundedCornerShape(50))
            .focusable()
            .pointerInput(duration) {
                detectTapGestures { if (duration > 0) act.seekTo((duration * (it.x / size.width)).toLong()) }
            }
            .semantics {
                contentDescription = label
                progressBarRangeInfo = ProgressBarRangeInfo(
                    if (duration > 0) (timeline.value.currentPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f,
                    0f..1f
                )
            }
    )
}

/** The bar alone, for left and right while the controls are hidden. */
@Composable
internal fun CinemaSeekTimeline(
    viewModel: PlayerViewModel,
    chapters: List<PlayerChapter>,
    showChapterTitle: Boolean,
    seekPreview: SeekPreviewController? = null
) {
    val timeline = viewModel.playbackTimeline.collectAsState()
    val state = viewModel.uiState.collectAsState()
    val playing by remember(state) { derivedStateOf { state.value.isPlaying } }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        Box(
            Modifier
                .fillMaxWidth()
                .padding(start = CinemaTokens.SideMargin, end = CinemaTokens.SideMargin, bottom = TimelineBottom)
        ) {
            Timeline(
                viewModel = viewModel,
                timeline = timeline,
                chapters = chapters,
                showChapterTitle = showChapterTitle,
                paused = !playing,
                dimmed = false,
                scrubbing = true,
                seekPreview = seekPreview,
                modifier = Modifier
            )
        }
    }
}

private val PlaybackTimelineState.progress: Float
    get() = if (duration > 0) (currentPosition.toFloat() / duration).coerceIn(0f, 1f) else 0f

/**
 * A thick quiet bar with a thin white head; the elapsed time travels under the head. The position
 * is read only where it is drawn, so playback does not run the controls again on every tick.
 */
@Composable
private fun Timeline(
    viewModel: PlayerViewModel,
    timeline: State<PlaybackTimelineState>,
    chapters: List<PlayerChapter>,
    showChapterTitle: Boolean,
    paused: Boolean,
    dimmed: Boolean,
    scrubbing: Boolean,
    seekPreview: SeekPreviewController?,
    modifier: Modifier,
    onChapterClick: (() -> Unit)? = null,
    chapterKeys: Modifier = Modifier
) {
    val durationMs by remember(timeline) { derivedStateOf { timeline.value.duration } }
    val headHeight = animateDpAsState(
        if (scrubbing) 19.dp else if (dimmed) 7.dp else 8.dp, tween(150), label = "playheadHeight"
    )
    val timesAlpha = animateFloatAsState(if (dimmed) 0.5f else 1f, tween(150), label = "playerTimes")
    Column(Modifier.fillMaxWidth()) {
        // Only while seeking: the preview can open a second decoder on the stream, which competes with playback.
        if (durationMs > 0L && scrubbing) {
            TimelinePreview(viewModel, timeline, seekPreview)
        }
        Box(
            modifier
                .fillMaxWidth()
                .height(7.dp)
                .drawWithCache {
                    val bar = Path().apply {
                        addRoundRect(RoundRect(0f, 0f, size.width, size.height, CornerRadius(size.height / 2f)))
                    }
                    val mark = (if (dimmed) 0.5.dp else 1.dp).toPx().coerceAtLeast(1f)
                    onDrawBehind {
                        val now = timeline.value
                        val at = size.width * now.progress
                        // The played fill follows the head while seeking, so the line moves with every step.
                        val segments = cinemaTransportSegments(now.currentPosition, now.bufferedPosition, now.duration)
                        clipPath(bar) {
                            val played = size.width * segments.played
                            val buffered = size.width * segments.buffered
                            drawRect(if (dimmed) Buffered else Played, size = Size(played, size.height))
                            drawRect(Buffered, Offset(played, 0f), Size(buffered - played, size.height))
                            drawRect(Remaining, Offset(buffered, 0f), Size(size.width - buffered, size.height))
                            if (durationMs > 0) {
                                for (chapter in chapters) {
                                    val x = size.width * (chapter.startMs.toFloat() / durationMs)
                                    if (x > mark && x < size.width - mark) {
                                        drawRect(
                                            Color.Black.copy(alpha = 0.45f),
                                            Offset(x - mark / 2f, 0f),
                                            Size(mark, size.height)
                                        )
                                    }
                                }
                            }
                        }
                        drawRect(
                            Color.White,
                            Offset((at - mark / 2f).coerceIn(0f, (size.width - mark).coerceAtLeast(0f)),
                                if (scrubbing) size.height - headHeight.value.toPx() else (size.height - headHeight.value.toPx()) / 2f),
                            Size(mark, headHeight.value.toPx())
                        )
                    }
                }
        )
        Box(
            Modifier
                .padding(top = 3.5.dp)
                .fillMaxWidth()
                .height(17.dp)
                .graphicsLayer { alpha = timesAlpha.value }
        ) {
            Row(
                // Centred under the head, and never over the ends.
                modifier = Modifier.layout { measurable, constraints ->
                    val text = measurable.measure(constraints.copy(minWidth = 0))
                    layout(constraints.maxWidth, text.height) {
                        val x = (constraints.maxWidth * timeline.value.progress - text.width / 2f)
                            .coerceIn(3.dp.toPx(), (constraints.maxWidth - text.width - 76.dp.toPx()).coerceAtLeast(3.dp.toPx()))
                        text.place(x.toInt(), 0)
                    }
                },
                horizontalArrangement = Arrangement.spacedBy(7.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ElapsedTime(timeline)
                if (paused) Icon(CinemaGlyphs.PauseRing, null, Modifier.size(15.dp), tint = Color.White)
            }
            if (showChapterTitle) {
                val index by remember(timeline, chapters) {
                    derivedStateOf { PlayerChapters.indexAt(chapters, timeline.value.currentPosition) }
                }
                if (index >= 0 && onChapterClick != null) {
                    // Level with the tray pills, so right from the last pill lands on it.
                    ChapterButton(
                        title = chapters[index].title ?: stringResource(R.string.player_chapter_number, index + 1),
                        onClick = onChapterClick,
                        modifier = chapterKeys
                            .align(Alignment.Center)
                            .offset(y = 30.dp)
                            .widthIn(max = 360.dp)
                    )
                } else if (index >= 0) {
                    Text(
                        text = chapters[index].title ?: stringResource(R.string.player_chapter_number, index + 1),
                        style = TimeText.copy(fontWeight = FontWeight.Medium),
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .offset(y = 20.dp)
                            .padding(horizontal = 120.dp)
                    )
                }
            }
            RemainingTime(timeline, Modifier.align(Alignment.CenterEnd).padding(end = 3.dp))
        }
    }
}

@Composable
private fun TimelinePreview(
    viewModel: PlayerViewModel,
    timeline: State<PlaybackTimelineState>,
    seekPreview: SeekPreviewController?
) {
    val now = timeline.value
    CinemaScrubPreview(viewModel, now.currentPosition, now.duration, now.progress, seekPreview = seekPreview)
}

@Composable
private fun ElapsedTime(timeline: State<PlaybackTimelineState>) {
    val text by remember(timeline) { derivedStateOf { formatTime(timeline.value.currentPosition) } }
    Text(text, style = TimeText, color = Color.White, maxLines = 1)
}

@Composable
private fun RemainingTime(timeline: State<PlaybackTimelineState>, modifier: Modifier) {
    val text by remember(timeline) {
        derivedStateOf {
            val now = timeline.value
            "-" + formatTime((now.duration - now.currentPosition).coerceAtLeast(0L))
        }
    }
    Text(text, style = TimeText, color = Color.White, maxLines = 1, modifier = modifier)
}

/** The chapter under the time line: plain text until focused, then lit like the tray pills; OK opens the chapters. */
@Composable
private fun ChapterButton(title: String, onClick: () -> Unit, modifier: Modifier) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val light = animateFloatAsState(if (focused) 1f else 0f, CinemaTokens.buttonFocus(focused), label = "chapterFocus")
    Box(
        modifier = modifier
            .height(33.dp)
            .graphicsLayer {
                val grow = 1f + 4.dp.toPx() / size.width.coerceAtLeast(1f) * light.value
                scaleX = grow
                scaleY = grow
            }
            .cinemaFocusShape(RoundedCornerShape(16.5.dp))
            .clip(RoundedCornerShape(16.5.dp))
            .background(CinemaTokens.GlassFocused.copy(alpha = CinemaTokens.GlassFocused.alpha * light.value))
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = 13.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = title,
            style = TimeText.copy(fontWeight = FontWeight.Medium),
            color = androidx.compose.ui.graphics.lerp(Color.White, CinemaTokens.TextOnLight, light.value),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

private val TimeText = TextStyle(
    fontSize = 12.25.sp,
    lineHeight = 17.sp,
    fontWeight = FontWeight.Bold,
    fontFeatureSettings = "tnum"
)

@Composable
private fun RoundButton(
    icon: ImageVector,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier,
    onLongClick: (() -> Unit)? = null,
    open: Boolean = false,
    /** Whether the button widens to show its label while focused. */
    expands: Boolean = true
) {
    val interactions = remember { MutableInteractionSource() }
    val pressed by interactions.collectIsPressedAsState()
    var focused by remember { mutableStateOf(false) }
    val lift = animateFloatAsState(
        if (pressed) CinemaTokens.PRESSED_SCALE else if (focused) 1.12f else 1f,
        if (pressed) CinemaTokens.cardPress(true) else CinemaTokens.buttonFocus(focused),
        label = "playerPill"
    )
    WithPlayerButtonHint(label, focused) {
        Surface(
            onClick = onClick,
            onLongClick = onLongClick,
            interactionSource = interactions,
            modifier = modifier
                .height(46.dp).widthIn(min = 46.dp, max = 190.dp)
                .onFocusChanged { focused = it.isFocused }
                .graphicsLayer { scaleX = lift.value; scaleY = lift.value }
                .then(if (open) Modifier else Modifier.border(1.dp, Color.White.copy(alpha = 0.07f), CircleShape)),
            shape = ClickableSurfaceDefaults.shape(CircleShape),
            colors = ClickableSurfaceDefaults.colors(
                containerColor = if (open) ControlOpen else ControlFill,
                contentColor = Color.White,
                focusedContainerColor = CinemaTokens.GlassFocused,
                focusedContentColor = CinemaTokens.TextOnLight,
                pressedContainerColor = CinemaTokens.GlassFocused,
                pressedContentColor = CinemaTokens.TextOnLight
            ),
            scale = ClickableSurfaceDefaults.scale(focusedScale = 1f, pressedScale = 1f)
        ) {
            Row(
                Modifier.align(Alignment.Center).animateContentSize(
                    androidx.compose.animation.core.spring(dampingRatio = 0.82f, stiffness = 150f)
                ).padding(horizontal = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Icon(icon, contentDescription = label, modifier = Modifier.size(23.dp))
                if (focused && expands) {
                    Text(label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/** Up and down leave the row the same way every time, whatever sits nearest. */
private fun Modifier.playerKeys(onUp: () -> Unit, onDown: () -> Unit, onFocused: () -> Unit) = this
    .onPreviewKeyEvent { event ->
        val action = when (event.nativeKeyEvent.keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> onUp
            KeyEvent.KEYCODE_DPAD_DOWN -> onDown
            else -> return@onPreviewKeyEvent false
        }
        if (event.nativeKeyEvent.action == KeyEvent.ACTION_DOWN) action()
        true
    }
    .onFocusChanged { if (it.isFocused) onFocused() }

private fun FocusRequester.tryFocus(): Boolean = runCatching { requestFocus() }.isSuccess
