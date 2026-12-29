package com.nuvio.tv.ui.screens.player

import android.view.KeyEvent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GridView
import androidx.compose.material.icons.filled.Person
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Icon
import androidx.tv.material3.Text
import coil3.compose.AsyncImage
import com.kyant.backdrop.backdrops.LayerBackdrop
import com.nuvio.tv.R
import com.nuvio.tv.core.aiometadata.AioPeople
import com.nuvio.tv.core.aiometadata.AioPersonDetails
import com.nuvio.tv.core.aiometadata.aioToday
import com.nuvio.tv.core.xray.SceneCastState
import com.nuvio.tv.domain.model.MetaCastMember
import com.nuvio.tv.ui.components.liquidGlass
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/** How wide the cards are, beside the title's details. */
internal val PauseSceneCastWidth = 400.dp

private val PersonCardShape = RoundedCornerShape(26.dp)
private val TileShape = RoundedCornerShape(20.dp)
private val GlassTint = Color(0xFF111317).copy(alpha = 0.42f)
private val GlassFallback = Color(0xFF14161A).copy(alpha = 0.80f)
private val GlassRim = Color.White.copy(alpha = 0.16f)

/** A card in the row: somebody, or the way between this scene and the whole cast when [person] is null. */
private class SceneTile(val person: MetaCastMember?)

/**
 * Which card the remote is on. The pause screen takes its keys from the player, as it always has, so
 * this is moved by [onKey] rather than by the focus system.
 */
@Stable
internal class SceneCastSelection {
    private var index by mutableIntStateOf(0)
    var wholeCast by mutableStateOf(false)
        private set
    private var shownName by mutableStateOf<String?>(null)

    /** Each pause screen opens on the first person in the scene. */
    fun reset() {
        index = 0
        wholeCast = false
        shownName = null
    }

    /**
     * Left and right move along the cards, OK on the last one opens the whole cast. True when the
     * key was used here; every other key keeps what it does on the pause screen.
     */
    fun onKey(keyCode: Int, state: SceneCastState, isRtl: Boolean): Boolean {
        val tiles = tiles(state)
        if (tiles.size < 2) return false
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                val forward = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != isRtl
                index = (selectedIndex(state) + if (forward) 1 else -1).coerceIn(tiles.indices)
                tiles[index].person?.let { shownName = it.name }
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                if (tiles[selectedIndex(state)].person != null) return false
                wholeCast = !wholeCast
                // The first person: in the whole cast the way back stands before them.
                index = if (wholeCast) 1 else 0
                shownName = tiles(state).getOrNull(index)?.person?.name
                true
            }
            else -> false
        }
    }

    fun selectedIndex(state: SceneCastState): Int = index.coerceIn(0, (tiles(state).size - 1).coerceAtLeast(0))

    /** Who the large card introduces: the person the remote is on, or was on last. */
    fun shown(state: SceneCastState): MetaCastMember? {
        val tiles = tiles(state)
        return tiles.getOrNull(selectedIndex(state))?.person
            ?: tiles.firstOrNull { it.person != null && it.person.name == shownName }?.person
            ?: tiles.firstNotNullOfOrNull { it.person }
    }

    fun people(state: SceneCastState): List<MetaCastMember?> = tiles(state).map { it.person }

    private fun tiles(state: SceneCastState): List<SceneTile> {
        val found = state.inScene.isNotEmpty()
        return when {
            found && wholeCast -> listOf(SceneTile(null)) + state.cast.map(::SceneTile)
            found && state.cast.isNotEmpty() -> state.inScene.map(::SceneTile) + SceneTile(null)
            found -> state.inScene.map(::SceneTile)
            else -> state.cast.map(::SceneTile)
        }
    }
}

/**
 * Who is in the paused scene, on glass cards beside the title's details. The person the remote is on
 * is introduced at length above the row.
 */
@Composable
internal fun PauseSceneCast(
    state: SceneCastState,
    selection: SceneCastSelection,
    /** What the glass bends; null where there is nothing to bend or the device is too weak for it. */
    backdrop: LayerBackdrop?,
    modifier: Modifier = Modifier
) {
    AnimatedVisibility(
        visible = !state.isEmpty,
        enter = fadeIn(tween(500)),
        exit = fadeOut(tween(250)),
        modifier = modifier
    ) {
        val shown = selection.shown(state) ?: return@AnimatedVisibility
        val people = selection.people(state)
        val selected = selection.selectedIndex(state)
        val rowState = rememberLazyListState()
        LaunchedEffect(selected, selection.wholeCast) {
            rowState.animateScrollToItem((selected - 1).coerceAtLeast(0))
        }
        Column(
            modifier = Modifier.width(PauseSceneCastWidth),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            CardText(
                text = stringResource(
                    when {
                        selection.wholeCast && state.inScene.isNotEmpty() -> R.string.scene_cast_whole_cast
                        state.inScene.isNotEmpty() -> R.string.scene_cast_in_this_scene
                        state.searching -> R.string.scene_cast_searching
                        else -> R.string.pause_cast_label
                    }
                ),
                size = 17,
                weight = FontWeight.Bold
            )
            PersonCard(person = shown, titleTmdbId = state.titleTmdbId, backdrop = backdrop)
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(
                    people,
                    key = { _, person -> person?.let { "person:${it.tmdbId ?: it.name}" } ?: "toggle" }
                ) { index, person ->
                    if (person != null) {
                        CastTile(
                            title = person.name,
                            subtitle = person.character,
                            selected = index == selected,
                            backdrop = backdrop
                        ) {
                            PersonPhoto(person.photo, Modifier.fillMaxSize())
                        }
                    } else {
                        CastTile(
                            title = stringResource(
                                if (selection.wholeCast) R.string.scene_cast_in_this_scene else R.string.scene_cast_whole_cast
                            ),
                            subtitle = stringResource(
                                R.string.scene_cast_people_count,
                                if (selection.wholeCast) state.inScene.size else state.cast.size
                            ),
                            selected = index == selected,
                            backdrop = backdrop
                        ) {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .background(Color.White.copy(alpha = 0.14f)),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    imageVector = Icons.Filled.GridView,
                                    contentDescription = null,
                                    tint = Color.White,
                                    modifier = Modifier.size(26.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

/** One person at length: photo, role, birthday and what else they are known for. */
@Composable
private fun PersonCard(person: MetaCastMember, titleTmdbId: Int?, backdrop: LayerBackdrop?) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .sceneGlass(backdrop, PersonCardShape, selected = false)
            .padding(14.dp)
    ) {
        Crossfade(targetState = person, animationSpec = tween(220), label = "sceneCastPerson") { shown ->
            val details by produceState<AioPersonDetails?>(null, shown.tmdbId, titleTmdbId) {
                value = shown.tmdbId?.let { AioPeople.details(it, titleTmdbId) }
            }
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 144.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                PersonPhoto(
                    url = shown.photo ?: details?.photo,
                    modifier = Modifier
                        .size(width = 104.dp, height = 140.dp)
                        .clip(RoundedCornerShape(18.dp))
                )
                Spacer(modifier = Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    CardText(shown.name, size = 20, weight = FontWeight.Bold)
                    shown.character?.takeIf { it.isNotBlank() }?.let { CardText(it, size = 14, alpha = 0.88f) }
                    details?.let { lifeLine(it) }?.let { CardText(it, size = 12, alpha = 0.66f) }
                    val titles = details?.knownFor.orEmpty().take(KNOWN_FOR_SHOWN)
                    if (titles.isNotEmpty()) {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(7.dp)) {
                            titles.forEach { title ->
                                AsyncImage(
                                    model = title.poster,
                                    contentDescription = title.title,
                                    contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(width = 48.dp, height = 72.dp)
                                        .clip(RoundedCornerShape(8.dp))
                                        .background(Color.White.copy(alpha = 0.10f))
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

private const val KNOWN_FOR_SHOWN = 4

@Composable
private fun CastTile(
    title: String,
    subtitle: String?,
    selected: Boolean,
    backdrop: LayerBackdrop?,
    picture: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .width(104.dp)
            .sceneGlass(backdrop, TileShape, selected)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Box(
            modifier = Modifier
                .size(56.dp)
                .clip(RoundedCornerShape(15.dp))
        ) {
            picture()
        }
        Spacer(modifier = Modifier.height(6.dp))
        CardText(title, size = 12, weight = FontWeight.SemiBold, centered = true)
        CardText(subtitle.orEmpty(), size = 11, alpha = 0.7f, centered = true)
    }
}

@Composable
private fun PersonPhoto(url: String?, modifier: Modifier) {
    Box(modifier = modifier.background(Color.White.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        Icon(
            imageVector = Icons.Filled.Person,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.55f),
            modifier = Modifier.size(28.dp)
        )
        if (!url.isNullOrBlank()) {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                // Faces are in the upper part of a portrait.
                alignment = Alignment.TopCenter,
                modifier = Modifier.fillMaxSize()
            )
        }
    }
}

@Composable
private fun CardText(
    text: String,
    size: Int,
    weight: FontWeight = FontWeight.Medium,
    alpha: Float = 1f,
    centered: Boolean = false
) {
    Text(
        text = text,
        color = Color.White.copy(alpha = alpha),
        fontSize = size.sp,
        lineHeight = (size * 1.25f).sp,
        fontWeight = weight,
        textAlign = if (centered) TextAlign.Center else null,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** Liquid glass, or a dark translucent pane without a [backdrop]. The card the remote is on has a white edge. */
@Composable
private fun Modifier.sceneGlass(backdrop: LayerBackdrop?, shape: RoundedCornerShape, selected: Boolean): Modifier {
    val focus by animateFloatAsState(if (selected) 1f else 0f, tween(140), label = "sceneCastFocus")
    val pane = if (backdrop != null) {
        Modifier.liquidGlass(
            backdrop = backdrop,
            shape = shape,
            tint = GlassTint,
            blurRadius = 14.dp,
            refractionHeight = 14.dp,
            refractionAmount = 28.dp
        )
    } else {
        Modifier.background(GlassFallback, shape)
    }
    return this
        .then(pane)
        .border(1.dp, GlassRim, shape)
        .border(2.5.dp, Color.White.copy(alpha = focus), shape)
        .clip(shape)
}

/** "Born 22 September 1988 (age 38)", or both dates of somebody who has died. */
@Composable
private fun lifeLine(details: AioPersonDetails): String? {
    val birthday = details.birthday?.toLocalDate() ?: return null
    val born = birthday.display()
    details.deathday?.toLocalDate()?.let {
        return stringResource(R.string.scene_cast_born_died, born, it.display())
    }
    val today = aioToday().toLocalDate()
    val age = today?.let { ChronoUnit.YEARS.between(birthday, it).toInt() }?.takeIf { it >= 0 }
        ?: return stringResource(R.string.scene_cast_born, born)
    return stringResource(R.string.scene_cast_born_age, born, age)
}

private fun String.toLocalDate(): LocalDate? = runCatching { LocalDate.parse(take(10)) }.getOrNull()

private fun LocalDate.display(): String = format(DateTimeFormatter.ofLocalizedDate(FormatStyle.LONG))
