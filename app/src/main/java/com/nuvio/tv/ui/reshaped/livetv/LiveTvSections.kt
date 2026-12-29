@file:OptIn(androidx.tv.material3.ExperimentalTvMaterial3Api::class)

package com.nuvio.tv.ui.reshaped.livetv

import com.nuvio.tv.ui.components.tv.menuRowLit
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.SportsSoccer
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.tv.material3.Border
import com.nuvio.tv.ui.components.rememberPosterGridState
import com.nuvio.tv.ui.components.rememberRowsListState
import com.nuvio.tv.ui.components.tv.Card
import androidx.tv.material3.CardDefaults
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.reshaped.livetv.LIVE_TV_SPORTS_FILTER_ALL
import com.nuvio.tv.reshaped.livetv.LIVE_TV_SPORTS_FILTER_LIVE
import com.nuvio.tv.reshaped.livetv.LiveTvChannel
import com.nuvio.tv.reshaped.livetv.LiveTvOnDemandRepository
import com.nuvio.tv.reshaped.livetv.LiveTvSportsCompetitor
import com.nuvio.tv.reshaped.livetv.LiveTvSportsEvent
import com.nuvio.tv.reshaped.livetv.LiveTvSportsRepository
import com.nuvio.tv.reshaped.livetv.LiveTvSportsState
import com.nuvio.tv.reshaped.livetv.LiveTvUiState
import com.nuvio.tv.reshaped.livetv.LiveTvVodEpisode
import com.nuvio.tv.reshaped.livetv.LiveTvVodEpisodesState
import com.nuvio.tv.reshaped.livetv.LiveTvVodItem
import com.nuvio.tv.reshaped.livetv.LiveTvVodKind
import com.nuvio.tv.reshaped.livetv.LiveTvVodPlayback
import com.nuvio.tv.reshaped.livetv.filterLiveTvVodItems
import com.nuvio.tv.reshaped.livetv.formatLiveTvSportsStart
import com.nuvio.tv.reshaped.livetv.liveTvSportsLeagues
import com.nuvio.tv.reshaped.livetv.matchSportsChannels
import com.nuvio.tv.reshaped.livetv.normalizeSportsName
import com.nuvio.tv.reshaped.livetv.vodSources
import com.nuvio.tv.ui.theme.NuvioTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What Live TV shows: the channels (guide or list), the sports scoreboard, or the provider's On Demand titles. */
internal enum class LiveTvSection { Channels, Sports, OnDemand }

private val SectionCardShape = RoundedCornerShape(12.dp)
private val SideColumnWidth = 236.dp

/** Channels · Sports · On Demand, at the top of the Sports and On Demand pages. */
@Composable
internal fun LiveTvSectionTabs(
    section: LiveTvSection,
    onSection: (LiveTvSection) -> Unit,
    selectedFocus: FocusRequester,
    modifier: Modifier = Modifier,
    trailing: @Composable () -> Unit = {},
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
    ) {
        LiveTvSection.entries.forEach { entry ->
            LiveTvPillButton(
                text = stringResource(entry.label()),
                selected = entry == section,
                onClick = { onSection(entry) },
                modifier = if (entry == section) Modifier.focusRequester(selectedFocus) else Modifier,
            )
        }
        Spacer(Modifier.weight(1f))
        trailing()
    }
}

private fun LiveTvSection.label(): Int = when (this) {
    LiveTvSection.Channels -> R.string.live_tv_section_channels
    LiveTvSection.Sports -> R.string.live_tv_section_sports
    LiveTvSection.OnDemand -> R.string.live_tv_section_on_demand
}

/** Focuses [target] once it is composed (a few frames at most). */
@Composable
private fun FocusOnEnter(target: FocusRequester) {
    LaunchedEffect(target) {
        repeat(10) {
            withFrameNanos { }
            if (runCatching { target.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
}

/** Back on a section page goes to the channels, rather than leaving Live TV. */
private fun Modifier.backToChannels(onBack: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    if (event.key != Key.Back && event.key != Key.Escape) return@onPreviewKeyEvent false
    if (event.type == KeyEventType.KeyUp) onBack()
    true
}

/** A row of the left column: a filter with its count. */
@Composable
private fun LiveTvSideFilter(
    label: String,
    count: Int?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(10.dp)
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        shape = CardDefaults.shape(shape),
        colors = CardDefaults.colors(
            containerColor = if (selected) NuvioTheme.colors.TextPrimary.copy(alpha = 0.12f) else Color.Transparent,
            focusedContainerColor = NuvioTheme.colors.TextPrimary,
        ),
        scale = CardDefaults.scale(focusedScale = 1.02f),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                color = if (focused) Color.Black else NuvioTheme.colors.TextPrimary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (count != null) {
                Text(
                    text = count.toString(),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (focused) Color.Black.copy(alpha = 0.6f) else NuvioTheme.colors.TextTertiary,
                    modifier = Modifier.padding(start = 8.dp),
                )
            }
        }
    }
}

/** A message in the middle of a page, with an optional action (try again). */
@Composable
private fun LiveTvSectionMessage(
    title: String,
    message: String?,
    action: String? = null,
    onAction: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxSize().padding(top = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            color = NuvioTheme.colors.TextPrimary,
        )
        if (!message.isNullOrBlank()) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary,
                modifier = Modifier.widthIn(max = 560.dp),
            )
        }
        if (action != null) {
            LiveTvPillButton(text = action, onClick = onAction, modifier = Modifier.padding(top = NuvioTheme.spacing.sm))
        }
    }
}

// region Sports

/**
 * Live and upcoming matches (ESPN), filtered by league on the left. OK on a match plays the
 * playlist channel that most likely carries it, or lets the viewer choose among several.
 */
@Composable
internal fun LiveTvSportsPage(
    uiState: LiveTvUiState,
    onSection: (LiveTvSection) -> Unit,
    onPlay: (LiveTvChannel) -> Unit,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val sports by LiveTvSportsRepository.uiState.collectAsStateWithLifecycle()
    // Kept fresh while shown: every minute with a match live, else every five.
    LaunchedEffect(Unit) {
        while (true) {
            LiveTvSportsRepository.refreshIfStale()
            delay(30_000L)
        }
    }
    var filter by rememberSaveable { mutableStateOf(LIVE_TV_SPORTS_FILTER_ALL) }
    var choosing by remember { mutableStateOf<Pair<LiveTvSportsEvent, List<LiveTvChannel>>?>(null) }
    val tabFocus = remember { FocusRequester() }
    FocusOnEnter(tabFocus)

    // Matched off the main thread: playlists can hold tens of thousands of channels.
    val matches by produceState(emptyMap<String, List<LiveTvChannel>>(), sports.events, uiState.shownChannels) {
        value = withContext(Dispatchers.Default) {
            val normalized = uiState.shownChannels.map { it to normalizeSportsName(it.name) }
            sports.events.associate { it.key to matchSportsChannels(it, normalized) }
        }
    }
    val leagues = remember(sports.events) {
        val present = sports.events.mapTo(HashSet()) { it.league.id }
        liveTvSportsLeagues.filter { it.id in present }
    }
    val hasLive = sports.events.any { it.state == LiveTvSportsState.Live }
    LaunchedEffect(leagues, hasLive) {
        val valid = filter == LIVE_TV_SPORTS_FILTER_ALL || (filter == LIVE_TV_SPORTS_FILTER_LIVE && hasLive) ||
            leagues.any { it.id == filter }
        if (!valid && sports.hasLoaded) filter = LIVE_TV_SPORTS_FILTER_ALL
    }
    val visible = remember(sports.events, filter) {
        sports.events.filter { event ->
            when (filter) {
                LIVE_TV_SPORTS_FILTER_ALL -> true
                LIVE_TV_SPORTS_FILTER_LIVE -> event.state == LiveTvSportsState.Live
                else -> event.league.id == filter
            }
        }
    }
    val now = System.currentTimeMillis()

    Column(modifier = modifier.fillMaxSize().backToChannels { onSection(LiveTvSection.Channels) }) {
        LiveTvSectionTabs(
            section = LiveTvSection.Sports,
            onSection = onSection,
            selectedFocus = tabFocus,
            trailing = {
                Text(
                    text = if (sports.isLoading) stringResource(R.string.live_tv_loading) else "",
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextSecondary,
                    modifier = Modifier.padding(end = NuvioTheme.spacing.sm),
                )
                LiveTvPillButton(
                    text = "",
                    icon = Icons.Filled.Refresh,
                    iconDescription = stringResource(R.string.live_tv_menu_reload),
                    onClick = { LiveTvSportsRepository.refresh() },
                )
            },
        )
        Spacer(Modifier.height(NuvioTheme.spacing.md))
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)) {
            if (sports.events.isNotEmpty()) {
                LazyColumn(
                    state = rememberRowsListState(),
                    modifier = Modifier.width(SideColumnWidth).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(bottom = NuvioTheme.spacing.lg),
                ) {
                    item(key = LIVE_TV_SPORTS_FILTER_ALL) {
                        LiveTvSideFilter(
                            label = stringResource(R.string.live_tv_sports_filter_all),
                            count = sports.events.size,
                            selected = filter == LIVE_TV_SPORTS_FILTER_ALL,
                            onClick = { filter = LIVE_TV_SPORTS_FILTER_ALL },
                        )
                    }
                    if (hasLive) {
                        item(key = LIVE_TV_SPORTS_FILTER_LIVE) {
                            LiveTvSideFilter(
                                label = stringResource(R.string.live_tv_sports_filter_live),
                                count = sports.events.count { it.state == LiveTvSportsState.Live },
                                selected = filter == LIVE_TV_SPORTS_FILTER_LIVE,
                                onClick = { filter = LIVE_TV_SPORTS_FILTER_LIVE },
                            )
                        }
                    }
                    items(leagues, key = { "league:" + it.id }) { league ->
                        LiveTvSideFilter(
                            label = league.label,
                            count = sports.events.count { it.league.id == league.id },
                            selected = filter == league.id,
                            onClick = { filter = league.id },
                        )
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when {
                    !sports.hasLoaded && sports.isLoading -> LiveTvSectionMessage(
                        title = stringResource(R.string.live_tv_loading),
                        message = null,
                    )
                    sports.events.isEmpty() && sports.errorMessage != null -> LiveTvSectionMessage(
                        title = stringResource(R.string.live_tv_sports_load_failed),
                        message = sports.errorMessage,
                        action = stringResource(R.string.live_tv_sports_retry),
                        onAction = { LiveTvSportsRepository.refresh() },
                    )
                    visible.isEmpty() && sports.hasLoaded -> LiveTvSectionMessage(
                        title = stringResource(R.string.live_tv_sports_empty_title),
                        message = stringResource(R.string.live_tv_sports_empty_message),
                    )
                    else -> LazyVerticalGrid(
                        state = rememberPosterGridState(),
                        columns = GridCells.Adaptive(300.dp),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                        contentPadding = PaddingValues(bottom = NuvioTheme.spacing.lg, top = 4.dp, start = 4.dp, end = 4.dp),
                    ) {
                        items(visible, key = { it.key }) { event ->
                            val channels = matches[event.key].orEmpty()
                            LiveTvSportsEventCard(
                                event = event,
                                channels = channels,
                                nowMillis = now,
                                onClick = {
                                    when (channels.size) {
                                        0 -> android.widget.Toast.makeText(
                                            context, R.string.live_tv_sports_no_channels, android.widget.Toast.LENGTH_SHORT,
                                        ).show()
                                        1 -> onPlay(channels.first())
                                        else -> choosing = event to channels
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    choosing?.let { (event, channels) ->
        LiveTvSportsChannelDialog(
            event = event,
            channels = channels,
            uiState = uiState,
            onPlay = { channel ->
                choosing = null
                onPlay(channel)
            },
            onDismiss = { choosing = null },
        )
    }
}

@Composable
private fun LiveTvSportsEventCard(
    event: LiveTvSportsEvent,
    channels: List<LiveTvChannel>,
    nowMillis: Long,
    onClick: () -> Unit,
) {
    Card(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth(),
        shape = CardDefaults.shape(SectionCardShape),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.TextPrimary.copy(alpha = 0.06f),
            focusedContainerColor = NuvioTheme.colors.TextPrimary.copy(alpha = 0.14f),
        ),
        border = CardDefaults.border(
            focusedBorder = Border(NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = SectionCardShape),
        ),
        scale = CardDefaults.scale(focusedScale = 1.02f),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = event.league.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                LiveTvSportsStatus(event, nowMillis)
            }
            if (event.competitors.size >= 2) {
                event.competitors.forEach { competitor ->
                    LiveTvSportsCompetitorRow(
                        competitor = competitor,
                        showScore = event.state != LiveTvSportsState.Upcoming,
                        dimmed = event.state == LiveTvSportsState.Finished &&
                            event.competitors.any { it.isWinner } && !competitor.isWinner,
                    )
                }
            } else {
                Text(
                    text = event.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = NuvioTheme.colors.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (event.broadcasts.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.live_tv_sports_broadcast, event.broadcasts.joinToString(", ")),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextTertiary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            if (channels.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Filled.PlayArrow,
                        contentDescription = null,
                        tint = NuvioTheme.colors.TextPrimary,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = channels.joinToString("  ·  ") { it.name },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Medium,
                        color = NuvioTheme.colors.TextPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            } else if (event.state != LiveTvSportsState.Finished) {
                Text(
                    text = stringResource(R.string.live_tv_sports_no_channels),
                    style = MaterialTheme.typography.bodySmall,
                    color = NuvioTheme.colors.TextTertiary.copy(alpha = 0.8f),
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
private fun LiveTvSportsStatus(event: LiveTvSportsEvent, nowMillis: Long) {
    when (event.state) {
        LiveTvSportsState.Live -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = stringResource(R.string.live_tv_sports_live_badge),
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = Color.White,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .background(Color(0xFFE53935))
                    .padding(horizontal = 6.dp, vertical = 2.dp),
            )
            if (event.statusDetail.isNotBlank()) {
                Text(
                    text = event.statusDetail,
                    style = MaterialTheme.typography.labelMedium,
                    color = NuvioTheme.colors.TextSecondary,
                    maxLines = 1,
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
        LiveTvSportsState.Upcoming -> Text(
            text = formatLiveTvSportsStart(event.startMillis, nowMillis),
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.SemiBold,
            color = NuvioTheme.colors.TextPrimary,
        )
        LiveTvSportsState.Finished -> Text(
            text = event.statusDetail.ifBlank { formatLiveTvSportsStart(event.startMillis, nowMillis) },
            style = MaterialTheme.typography.labelMedium,
            color = NuvioTheme.colors.TextTertiary,
        )
    }
}

@Composable
private fun LiveTvSportsCompetitorRow(competitor: LiveTvSportsCompetitor, showScore: Boolean, dimmed: Boolean) {
    val color = if (dimmed) NuvioTheme.colors.TextTertiary else NuvioTheme.colors.TextPrimary
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(modifier = Modifier.size(26.dp), contentAlignment = Alignment.Center) {
            if (competitor.logoUrl.isNullOrBlank()) {
                Icon(
                    imageVector = Icons.Filled.SportsSoccer,
                    contentDescription = null,
                    tint = NuvioTheme.colors.TextTertiary,
                    modifier = Modifier.size(18.dp),
                )
            } else {
                coil3.compose.AsyncImage(
                    model = competitor.logoUrl,
                    contentDescription = null,
                    contentScale = androidx.compose.ui.layout.ContentScale.Fit,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
        Text(
            text = competitor.name,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (competitor.isWinner) FontWeight.Bold else FontWeight.Medium,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(start = 10.dp),
        )
        if (showScore && !competitor.score.isNullOrBlank()) {
            Text(
                text = competitor.score,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = color,
                modifier = Modifier.padding(start = 8.dp),
            )
        }
    }
}

/** The channels that may carry a match: OK on one plays it. */
@Composable
private fun LiveTvSportsChannelDialog(
    event: LiveTvSportsEvent,
    channels: List<LiveTvChannel>,
    uiState: LiveTvUiState,
    onPlay: (LiveTvChannel) -> Unit,
    onDismiss: () -> Unit,
) {
    val first = remember { FocusRequester() }
    FocusOnEnter(first)
    com.nuvio.tv.ui.components.NuvioDialog(
        onDismiss = onDismiss,
        title = event.competitors.takeIf { it.size >= 2 }?.joinToString(" – ") { it.shortName } ?: event.name,
        subtitle = stringResource(R.string.live_tv_sports_choose_channel),
        width = 520.dp,
        usePlatformDefaultWidth = false,
        contentSpacing = NuvioTheme.spacing.sm,
    ) {
        LazyColumn(
            modifier = Modifier.weight(1f, fill = false),
            verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs),
        ) {
            items(channels, key = { it.streamUrl }) { channel ->
                var focused by remember { mutableStateOf(false) }
                Card(
                    onClick = { onPlay(channel) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(if (channel === channels.first()) Modifier.focusRequester(first) else Modifier)
                        .onFocusChanged { focused = it.isFocused },
                    shape = CardDefaults.shape(SectionCardShape),
                    colors = CardDefaults.colors(
                        containerColor = NuvioTheme.colors.TextPrimary.copy(alpha = 0.06f),
                        focusedContainerColor = NuvioTheme.colors.TextPrimary,
                    ),
                    scale = CardDefaults.scale(focusedScale = 1.02f),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        LiveTvLogo(url = uiState.logoFor(channel), name = channel.name, width = 48.dp, height = 28.dp)
                        Column(modifier = Modifier.padding(start = 12.dp)) {
                            Text(
                                text = channel.name,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                color = if (menuRowLit(focused)) Color.Black else NuvioTheme.colors.TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (channel.group.isNotBlank()) {
                                Text(
                                    text = channel.group,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (menuRowLit(focused)) Color.Black.copy(alpha = 0.6f) else NuvioTheme.colors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

// endregion

// region On Demand

/**
 * The movies and series of the viewer's Xtream Codes account: categories on the left, posters on
 * the right. A movie plays at once; a series opens its seasons and episodes.
 */
@Composable
internal fun LiveTvOnDemandPage(
    uiState: LiveTvUiState,
    onSection: (LiveTvSection) -> Unit,
    onPlay: (LiveTvVodPlayback) -> Unit,
    onAddSource: () -> Unit,
    /** The posters shown, for the page's background. */
    onArtwork: (List<String>) -> Unit,
    modifier: Modifier = Modifier,
) {
    val vodSources = remember(uiState.sources) { uiState.vodSources() }
    var sourceId by rememberSaveable { mutableStateOf<String?>(null) }
    val source = vodSources.firstOrNull { it.id == sourceId } ?: vodSources.firstOrNull()
    var kind by rememberSaveable { mutableStateOf(LiveTvVodKind.Movies) }
    var categoryId by rememberSaveable { mutableStateOf<String?>(null) }
    var query by rememberSaveable { mutableStateOf("") }
    var openSeries by remember { mutableStateOf<LiveTvVodItem?>(null) }
    val tabFocus = remember { FocusRequester() }
    FocusOnEnter(tabFocus)

    LaunchedEffect(source) { source?.let(LiveTvOnDemandRepository::select) }
    val vod by LiveTvOnDemandRepository.uiState.collectAsStateWithLifecycle()
    LaunchedEffect(source?.id, kind, vod.sourceId) {
        if (source != null && vod.sourceId == source.id) LiveTvOnDemandRepository.ensureLoaded(kind)
    }
    val catalogState = vod.catalog(kind).takeIf { vod.sourceId == source?.id }
    val catalog = catalogState?.catalog
    LaunchedEffect(kind, source?.id) { categoryId = null }
    // A category the list no longer has (another account) shows everything.
    LaunchedEffect(catalog) {
        if (catalog != null && categoryId != null && catalog.categories.none { it.id == categoryId }) categoryId = null
    }
    val counts = remember(catalog) {
        catalog?.items?.groupingBy { it.categoryId.orEmpty() }?.eachCount().orEmpty()
    }
    val items by produceState(emptyList<LiveTvVodItem>(), catalog, categoryId, query) {
        if (query.isNotEmpty()) delay(200) // typing
        value = withContext(Dispatchers.Default) {
            filterLiveTvVodItems(catalog?.items.orEmpty(), categoryId, query)
        }
    }
    LaunchedEffect(items) {
        onArtwork(
            items.asSequence()
                .mapNotNull { it.posterUrl?.takeIf(String::isNotBlank) }
                .distinct()
                .take(com.nuvio.tv.ui.components.ARTWORK_PAGE_TITLES)
                .toList()
        )
    }

    Column(modifier = modifier.fillMaxSize().backToChannels { onSection(LiveTvSection.Channels) }) {
        LiveTvSectionTabs(
            section = LiveTvSection.OnDemand,
            onSection = onSection,
            selectedFocus = tabFocus,
            trailing = {
                if (source != null) {
                    LiveTvPillButton(
                        text = "",
                        icon = Icons.Filled.Refresh,
                        iconDescription = stringResource(R.string.live_tv_menu_reload),
                        onClick = { LiveTvOnDemandRepository.refresh(kind) },
                    )
                }
            },
        )
        Spacer(Modifier.height(NuvioTheme.spacing.md))
        if (source == null) {
            LiveTvSectionMessage(
                title = stringResource(R.string.live_tv_on_demand_unavailable_title),
                message = stringResource(R.string.live_tv_on_demand_unavailable_message),
                action = stringResource(R.string.live_tv_menu_sources),
                onAction = onAddSource,
            )
            return@Column
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
        ) {
            LiveTvPillButton(
                text = stringResource(R.string.live_tv_on_demand_movies),
                selected = kind == LiveTvVodKind.Movies,
                onClick = { kind = LiveTvVodKind.Movies },
            )
            LiveTvPillButton(
                text = stringResource(R.string.live_tv_on_demand_series),
                selected = kind == LiveTvVodKind.Series,
                onClick = { kind = LiveTvVodKind.Series },
            )
            if (vodSources.size > 1) {
                Spacer(Modifier.width(NuvioTheme.spacing.md))
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm),
                ) {
                    items(vodSources, key = { it.id }) { entry ->
                        LiveTvPillButton(
                            text = entry.label,
                            selected = entry.id == source.id,
                            onClick = { sourceId = entry.id },
                        )
                    }
                }
            } else {
                Spacer(Modifier.weight(1f))
            }
            LiveTvTextField(
                value = query,
                onValueChange = { query = it },
                placeholder = stringResource(R.string.live_tv_on_demand_search_placeholder),
                keyboardType = KeyboardType.Text,
                modifier = Modifier.width(300.dp),
            )
        }
        Spacer(Modifier.height(NuvioTheme.spacing.md))
        Row(modifier = Modifier.fillMaxWidth().weight(1f), horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.lg)) {
            if (!catalog?.categories.isNullOrEmpty()) {
                LazyColumn(
                    state = rememberRowsListState(),
                    modifier = Modifier.width(SideColumnWidth).fillMaxHeight(),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                    contentPadding = PaddingValues(bottom = NuvioTheme.spacing.lg),
                ) {
                    item(key = "\u0000all") {
                        LiveTvSideFilter(
                            label = stringResource(R.string.live_tv_sports_filter_all),
                            count = catalog?.items?.size,
                            selected = categoryId == null,
                            onClick = { categoryId = null },
                        )
                    }
                    items(catalog?.categories.orEmpty(), key = { "category:" + it.id }) { category ->
                        LiveTvSideFilter(
                            label = category.name,
                            count = counts[category.id] ?: 0,
                            selected = categoryId == category.id,
                            onClick = { categoryId = category.id },
                        )
                    }
                }
            }
            Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                when {
                    catalogState == null || !catalogState.hasLoaded ||
                        (catalogState.isLoading && catalogState.catalog.items.isEmpty()) ->
                        LiveTvSectionMessage(title = stringResource(R.string.live_tv_loading), message = null)
                    catalogState.errorMessage != null && catalogState.catalog.items.isEmpty() -> LiveTvSectionMessage(
                        title = stringResource(R.string.live_tv_on_demand_load_failed),
                        message = catalogState.errorMessage,
                        action = stringResource(R.string.live_tv_sports_retry),
                        onAction = { LiveTvOnDemandRepository.refresh(kind) },
                    )
                    items.isEmpty() -> LiveTvSectionMessage(
                        title = stringResource(R.string.live_tv_on_demand_empty_title),
                        message = stringResource(R.string.live_tv_on_demand_empty_message),
                    )
                    else -> LazyVerticalGrid(
                        state = rememberPosterGridState(),
                        columns = GridCells.Adaptive(132.dp),
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                        verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.md),
                        contentPadding = PaddingValues(bottom = NuvioTheme.spacing.lg, top = 4.dp, start = 4.dp, end = 4.dp),
                    ) {
                        items(items, key = { it.id }, contentType = { "poster" }) { item ->
                            LiveTvVodPosterCard(
                                item = item,
                                onClick = {
                                    when (item.kind) {
                                        LiveTvVodKind.Movies -> LiveTvOnDemandRepository.moviePlayback(item)?.let(onPlay)
                                        LiveTvVodKind.Series -> openSeries = item
                                    }
                                },
                            )
                        }
                    }
                }
            }
        }
    }

    openSeries?.let { series ->
        LiveTvSeriesDialog(
            series = series,
            onEpisode = { episode ->
                openSeries = null
                onPlay(LiveTvOnDemandRepository.episodePlayback(series, episode))
            },
            onDismiss = { openSeries = null },
        )
    }
}

@Composable
private fun LiveTvVodPosterCard(item: LiveTvVodItem, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Card(
            onClick = onClick,
            modifier = Modifier
                .fillMaxWidth()
                .aspectRatio(2f / 3f)
                .onFocusChanged { focused = it.isFocused },
            shape = CardDefaults.shape(SectionCardShape),
            colors = CardDefaults.colors(
                containerColor = NuvioTheme.colors.TextPrimary.copy(alpha = 0.06f),
                focusedContainerColor = NuvioTheme.colors.TextPrimary.copy(alpha = 0.10f),
            ),
            border = CardDefaults.border(
                focusedBorder = Border(NuvioTheme.focusRing.border(NuvioTheme.spacing.xxs), shape = SectionCardShape),
            ),
            scale = CardDefaults.scale(focusedScale = 1.05f),
        ) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Icon(
                    imageVector = Icons.Filled.Movie,
                    contentDescription = null,
                    tint = NuvioTheme.colors.TextTertiary,
                    modifier = Modifier.size(28.dp),
                )
                LiveTvVodImage(url = item.posterUrl, modifier = Modifier.fillMaxSize())
                item.rating?.let { rating ->
                    Row(
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(6.dp)
                            .clip(RoundedCornerShape(6.dp))
                            .background(Color.Black.copy(alpha = 0.65f))
                            .padding(horizontal = 5.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Filled.Star,
                            contentDescription = null,
                            tint = Color(0xFFFFC107),
                            modifier = Modifier.size(11.dp),
                        )
                        Text(
                            text = formatVodRating(rating),
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(start = 2.dp),
                        )
                    }
                }
            }
        }
        Text(
            text = item.name,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = FontWeight.Medium,
            color = if (focused) NuvioTheme.colors.TextPrimary else NuvioTheme.colors.TextSecondary,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        item.year?.let { year ->
            Text(
                text = year,
                style = MaterialTheme.typography.bodySmall,
                color = NuvioTheme.colors.TextTertiary,
                maxLines = 1,
            )
        }
    }
}

/** A poster or episode still, loaded as channel logos are (IPTV panels serve them only to player-like clients). */
@Composable
private fun LiveTvVodImage(url: String?, modifier: Modifier = Modifier) {
    if (url.isNullOrBlank()) return
    var failed by remember(url) { mutableStateOf(false) }
    if (failed) return
    coil3.compose.AsyncImage(
        model = url,
        contentDescription = null,
        contentScale = androidx.compose.ui.layout.ContentScale.Crop,
        onError = { failed = true },
        modifier = modifier,
    )
}

private fun formatVodRating(rating: Double): String {
    val normalized = if (rating > 10.0) rating / 10.0 else rating
    return String.format(java.util.Locale.US, "%.1f", normalized)
}

/** A series' seasons and episodes: OK on an episode plays it. */
@Composable
private fun LiveTvSeriesDialog(
    series: LiveTvVodItem,
    onEpisode: (LiveTvVodEpisode) -> Unit,
    onDismiss: () -> Unit,
) {
    LaunchedEffect(series.remoteId) { LiveTvOnDemandRepository.ensureEpisodes(series.remoteId) }
    val vod by LiveTvOnDemandRepository.uiState.collectAsStateWithLifecycle()
    val state = vod.episodes[series.remoteId] ?: LiveTvVodEpisodesState()
    val seasons = remember(state.episodes) { state.episodes.map { it.season }.distinct() }
    var selectedSeason by rememberSaveable(series.id) { mutableStateOf<Int?>(null) }
    val season = selectedSeason?.takeIf { it in seasons } ?: seasons.firstOrNull()
    val episodes = remember(state.episodes, season) { state.episodes.filter { it.season == season } }
    val first = remember { FocusRequester() }
    LaunchedEffect(state.isLoading, season) {
        if (state.isLoading) return@LaunchedEffect
        repeat(10) {
            withFrameNanos { }
            if (runCatching { first.requestFocus() }.isSuccess) return@LaunchedEffect
        }
    }
    com.nuvio.tv.ui.components.NuvioDialog(
        onDismiss = onDismiss,
        title = series.name,
        subtitle = listOfNotNull(series.year, series.plot).joinToString("  ·  ").takeIf(String::isNotBlank),
        width = 760.dp,
        usePlatformDefaultWidth = false,
        contentSpacing = NuvioTheme.spacing.sm,
    ) {
        if (seasons.size > 1) {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.sm)) {
                items(seasons, key = { it }) { number ->
                    LiveTvPillButton(
                        text = stringResource(R.string.live_tv_on_demand_season, number),
                        selected = number == season,
                        onClick = { selectedSeason = number },
                        modifier = if (number == season && episodes.isEmpty()) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
        }
        when {
            state.isLoading -> Text(
                text = stringResource(R.string.live_tv_loading),
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary,
                modifier = Modifier.padding(vertical = 24.dp),
            )
            state.errorMessage != null || episodes.isEmpty() -> Text(
                text = state.errorMessage ?: stringResource(R.string.live_tv_on_demand_no_episodes),
                style = MaterialTheme.typography.bodyMedium,
                color = NuvioTheme.colors.TextSecondary,
                modifier = Modifier.padding(vertical = 24.dp),
            )
            else -> LazyColumn(
                modifier = Modifier.weight(1f, fill = false),
                verticalArrangement = Arrangement.spacedBy(NuvioTheme.spacing.xs),
            ) {
                items(episodes, key = { "episode:" + it.id }) { episode ->
                    LiveTvEpisodeRow(
                        episode = episode,
                        onClick = { onEpisode(episode) },
                        modifier = if (episode === episodes.first()) Modifier.focusRequester(first) else Modifier,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveTvEpisodeRow(episode: LiveTvVodEpisode, onClick: () -> Unit, modifier: Modifier = Modifier) {
    var focused by remember { mutableStateOf(false) }
    Card(
        onClick = onClick,
        modifier = modifier.fillMaxWidth().onFocusChanged { focused = it.isFocused },
        shape = CardDefaults.shape(SectionCardShape),
        colors = CardDefaults.colors(
            containerColor = NuvioTheme.colors.TextPrimary.copy(alpha = 0.06f),
            focusedContainerColor = NuvioTheme.colors.TextPrimary,
        ),
        scale = CardDefaults.scale(focusedScale = 1.01f),
    ) {
        Row(
            modifier = Modifier.padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .width(EPISODE_STILL_WIDTH)
                    .aspectRatio(16f / 9f)
                    .clip(RoundedCornerShape(8.dp))
                    .background(Color.White.copy(alpha = 0.06f)),
                contentAlignment = Alignment.Center,
            ) {
                LiveTvVodImage(url = episode.imageUrl, modifier = Modifier.fillMaxSize())
                Icon(
                    imageVector = Icons.Filled.PlayArrow,
                    contentDescription = null,
                    tint = Color.White,
                    modifier = Modifier
                        .size(26.dp)
                        .clip(RoundedCornerShape(50))
                        .background(Color.Black.copy(alpha = 0.45f))
                        .padding(4.dp),
                )
            }
            Column(modifier = Modifier.weight(1f).padding(start = 12.dp)) {
                Text(
                    text = stringResource(R.string.live_tv_on_demand_episode, episode.episodeNumber, episode.title),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    color = if (focused) Color.Black else NuvioTheme.colors.TextPrimary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                episode.durationText?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (focused) Color.Black.copy(alpha = 0.6f) else NuvioTheme.colors.TextTertiary,
                    )
                }
                episode.plot?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (focused) Color.Black.copy(alpha = 0.7f) else NuvioTheme.colors.TextSecondary,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private val EPISODE_STILL_WIDTH: Dp = 132.dp

// endregion
