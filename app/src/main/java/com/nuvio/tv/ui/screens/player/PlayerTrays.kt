package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import com.nuvio.tv.ui.components.cinemaFocusShape
import androidx.activity.compose.BackHandler
import androidx.compose.animation.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.nuvio.tv.R
import com.nuvio.tv.domain.model.MetaCastMember
import com.nuvio.tv.domain.model.WatchProgress
import com.nuvio.tv.ui.screens.detail.requestFocusAfterFrames
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.screens.stream.SourcePill
import com.nuvio.tv.ui.theme.CinemaGlyphs
import com.nuvio.tv.ui.theme.CinemaTokens

private enum class Tray(val label: Int) {
    INFO(R.string.player_tray_info), INSIGHT(R.string.player_tray_insight), HISTORY(R.string.continue_watching)
}

@Composable
internal fun PlayerTrays(
    state: PlayerUiState,
    model: PlayerViewModel,
    first: FocusRequester,
    timeline: FocusRequester,
    resume: (WatchProgress) -> Unit,
    onOpenChange: (Boolean) -> Unit,
    modifier: Modifier
) {
    val latestOpenChange by rememberUpdatedState(onOpenChange)
    var open by remember(state.currentVideoId) { mutableStateOf<Tray?>(null) }
    var person by remember(state.currentVideoId) { mutableStateOf<MetaCastMember?>(null) }
    val castBack = remember { FocusRequester() }
    val buttons = remember(first) { Tray.entries.associateWith { if (it == Tray.INFO) first else FocusRequester() } }
    fun close() {
        open?.let { buttons.getValue(it).requestFocus() }
        person = null
        open = null
        model.scheduleHideControls()
    }
    BackHandler(open != null) {
        if (person != null) {
            buttons.getValue(Tray.INSIGHT).requestFocus()
            person = null
        } else close()
    }
    DisposableEffect(open != null) {
        model.controller.browsingPlayerTray = open != null
        latestOpenChange(open != null)
        onDispose { model.controller.browsingPlayerTray = false }
    }
    Column(modifier.fillMaxWidth()) {
        Row(
            // Keep the timeline fixed. The 33 dp tabs sit 25 dp above the bottom safe edge.
            Modifier.fillMaxWidth().height(63.dp).padding(top = 5.dp, bottom = 25.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp, Alignment.Start),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Tray.entries.forEach { tab ->
                val icon = when (tab) {
                    Tray.INFO -> CinemaGlyphs.Info
                    Tray.INSIGHT -> CinemaGlyphs.Eye
                    Tray.HISTORY -> CinemaGlyphs.History
                }
                SourcePill(
                    selected = open == tab,
                    onClick = {
                        if (open == tab) close() else { person = null; open = tab }
                    },
                    modifier = Modifier.focusRequester(buttons.getValue(tab))
                        .onFocusChanged {
                            if (it.isFocused) {
                                model.scheduleHideControls()
                                if (open != null && open != tab) { person = null; open = tab }
                            }
                        }
                        .onPreviewKeyEvent {
                            val key = it.nativeKeyEvent
                            when (key.keyCode) {
                                KeyEvent.KEYCODE_DPAD_UP -> {
                                    if (key.action == KeyEvent.ACTION_DOWN) { close(); timeline.requestFocus() }
                                    true
                                }
                                KeyEvent.KEYCODE_DPAD_DOWN -> {
                                    if (open == tab) false else {
                                        if (key.action == KeyEvent.ACTION_DOWN) { person = null; open = tab }
                                        true
                                    }
                                }
                                else -> false
                            }
                        }
                ) { ink ->
                    com.nuvio.tv.ui.components.PillIcon(icon, ink, Modifier.size(15.dp))
                    Spacer(Modifier.width(6.dp))
                    com.nuvio.tv.ui.components.PillText(stringResource(tab.label), cinemaText(12f, 16f, FontWeight.SemiBold), ink)
                }
            }
        }
        AnimatedVisibility(
            visible = open != null,
            enter = expandVertically(tween(280), expandFrom = Alignment.Top) + fadeIn(tween(210)),
            exit = shrinkVertically(tween(220), shrinkTowards = Alignment.Top) + fadeOut(tween(150))
        ) {
            val last = remember { mutableStateOf(open ?: Tray.INFO) }
            open?.let { current -> SideEffect { last.value = current } }
            Crossfade(open ?: last.value, animationSpec = tween(190), label = "tray") { tab ->
                Column(
                    Modifier.fillMaxWidth().height(168.dp).clip(RoundedCornerShape(18.dp))
                        .background(Color(0xED17181D)).padding(horizontal = 20.dp, vertical = 12.dp)
                        .onPreviewKeyEvent {
                            val key = it.nativeKeyEvent
                            if (key.keyCode != KeyEvent.KEYCODE_DPAD_UP) false else {
                                if (key.action == KeyEvent.ACTION_DOWN) buttons.getValue(tab).requestFocus()
                                true
                            }
                        },
                    verticalArrangement = Arrangement.Center
                ) {
                    when (tab) {
                        Tray.INFO -> TitleInfo(state, model)
                        Tray.INSIGHT -> {
                            val cast = remember(state.castMembers) { mergePauseCast(state.castMembers) }
                            val time = model.playbackTimeline.collectAsState()
                            val chapter by remember(state.chapters) { derivedStateOf {
                                state.chapters.lastOrNull { it.startMs <= time.value.currentPosition }?.title
                            } }
                            val selected = person
                            if (selected != null) {
                                LaunchedEffect(selected) { castBack.requestFocusAfterFrames() }
                                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                                    AsyncImage(selected.photo, selected.name, Modifier.size(112.dp).clip(CircleShape), contentScale = ContentScale.Crop)
                                    Column {
                                        TrayText(selected.name, true)
                                        selected.character?.let { TrayText(it) }
                                        SourcePill(modifier = Modifier.focusRequester(castBack), onClick = {
                                            buttons.getValue(Tray.INSIGHT).requestFocus()
                                            person = null
                                        }) { ink ->
                                            com.nuvio.tv.ui.components.PillText(stringResource(R.string.player_tray_cast), cinemaText(12f, 16f), ink)
                                        }
                                    }
                                }
                            } else {
                                TrayText(listOfNotNull(stringResource(R.string.player_tray_cast), chapter).joinToString("  ·  "), true)
                                if (cast.isEmpty()) TrayText(stringResource(R.string.player_tray_no_cast))
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(6.dp)) {
                                    items(cast) { member ->
                                        TrayCard(member.photo, member.name, member.character, null) { person = member }
                                    }
                                }
                            }
                        }
                        Tray.HISTORY -> {
                            val history by remember(model) { model.playerHistory }.collectAsState(initial = null)
                            val titles = remember(history, state.currentVideoId) {
                                history?.filter { it.videoId.isNotBlank() && it.videoId != state.currentVideoId &&
                                    it.name.isNotBlank() && it.contentType.isNotBlank() }?.distinctBy { it.videoId }
                            }
                            when {
                                titles == null -> TrayText(stringResource(R.string.cinema_player_loading))
                                titles.isEmpty() -> TrayText(stringResource(R.string.player_tray_empty))
                                else -> LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp), contentPadding = PaddingValues(6.dp)) {
                                    items(titles, key = { it.videoId }) { item ->
                                        val episode = item.episode?.let { "S${item.season ?: 1} E$it  ·  " }.orEmpty()
                                        TrayCard(item.backdrop ?: item.poster, item.name,
                                            episode + formatTime(item.position), item.progressPercentage) { resume(item) }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun TitleInfo(state: PlayerUiState, model: PlayerViewModel) {
    val episode = state.episodesAll.firstOrNull { it.id == state.currentVideoId }
    val duration = model.playbackTimeline.value.duration
    val details = listOfNotNull(state.releaseYear, state.currentEpisode?.let { "S${state.currentSeason ?: 1} E$it" },
        state.currentEpisodeTitle, duration.takeIf { it > 0 }?.let { formatTime(it) }).joinToString("  ·  ")
    TrayText(state.contentName ?: state.title, true)
    if (details.isNotBlank()) TrayText(details)
    Spacer(Modifier.height(5.dp))
    TrayText(episode?.overview?.takeIf { it.isNotBlank() } ?: state.description ?: state.currentStreamName.orEmpty(), lines = 5)
}

@Composable
private fun TrayText(text: String, heading: Boolean = false, lines: Int = 1) {
    Text(text, maxLines = lines, overflow = TextOverflow.Ellipsis,
        style = if (heading) cinemaText(16f, 21f, FontWeight.Bold) else cinemaText(12f, 16f),
        color = if (heading) Color.White else Color.White.copy(alpha = 0.78f))
}

@Composable
private fun TrayCard(photo: String?, name: String, detail: String?, progress: Float?, click: () -> Unit) {
    val interaction = remember { MutableInteractionSource() }
    val focused by interaction.collectIsFocusedAsState()
    val pressed by interaction.collectIsPressedAsState()
    val scale by animateFloatAsState(if (pressed) 0.96f else if (focused) 1.06f else 1f,
        CinemaTokens.buttonFocus(focused), label = "trayCard")
    val shape = if (progress == null) CircleShape else RoundedCornerShape(8.dp)
    Column(Modifier.width(if (progress == null) 109.dp else 150.dp)
        .graphicsLayer { scaleX = scale; scaleY = scale }
        .clip(RoundedCornerShape(10.dp)).background(if (focused) Color.White.copy(alpha = .22f) else Color.Transparent)
        .cinemaFocusShape(RoundedCornerShape(10.dp))
        .clickable(interactionSource = interaction, indication = null, onClick = click).padding(4.dp),
        horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(if (progress == null) 61.dp else 142.dp, if (progress == null) 61.dp else 78.dp)
            .clip(shape).background(Color.DarkGray), contentAlignment = Alignment.Center) {
            Icon(if (progress == null) CinemaGlyphs.Person else CinemaGlyphs.Play, null, tint = Color.White)
            AsyncImage(photo, name, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (progress != null) Box(Modifier.align(Alignment.BottomStart).fillMaxWidth(progress).height(3.dp).background(Color.White))
        }
        Spacer(Modifier.height(3.dp))
        TrayText(name)
        if (!detail.isNullOrBlank()) TrayText(detail)
    }
}


/**
 * Directors, writers and actors arrive as one list, so a person credited more than once (for example
 * a director who also acts) would get one chip per credit. Keep one entry per person, in first-seen
 * order, with their roles joined.
 */
private fun mergePauseCast(cast: List<MetaCastMember>): List<MetaCastMember> {
    val merged = LinkedHashMap<String, MetaCastMember>()
    for (member in cast) {
        val key = member.tmdbId?.let { "tmdb:$it" } ?: "name:${member.name.trim().lowercase()}"
        val existing = merged[key]
        if (existing == null) {
            merged[key] = member
            continue
        }
        val roles = listOfNotNull(existing.character, member.character)
            .flatMap { it.split(" / ") }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinctBy { it.lowercase() }
        merged[key] = existing.copy(
            character = roles.joinToString(" / ").ifEmpty { null },
            photo = existing.photo ?: member.photo
        )
    }
    return merged.values.toList()
}
