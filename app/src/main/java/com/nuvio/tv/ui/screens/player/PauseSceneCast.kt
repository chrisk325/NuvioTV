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
import androidx.compose.ui.graphics.SolidColor
import com.nuvio.tv.ui.components.animatedBorder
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
import com.nuvio.tv.R
import com.nuvio.tv.core.aiometadata.AioPeople
import com.nuvio.tv.core.aiometadata.AioPersonDetails
import com.nuvio.tv.core.aiometadata.aioToday
import com.nuvio.tv.core.xray.SceneButton
import com.nuvio.tv.core.xray.SceneCastState
import com.nuvio.tv.core.xray.SceneDoubt
import com.nuvio.tv.core.xray.ScenePerson
import com.nuvio.tv.domain.model.MetaCastMember
import com.nuvio.tv.ui.components.StillGlass
import com.nuvio.tv.ui.components.stillGlass
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.time.temporal.ChronoUnit

/** How wide the cards are, beside the title's details. */
internal val PauseSceneCastWidth = 400.dp

/** How much the glass of the cards blurs the picture behind it. */
internal val PauseSceneCastBlur = 14.dp

private val PersonCardShape = RoundedCornerShape(26.dp)
private val TileShape = RoundedCornerShape(20.dp)
private val GlassTint = Color(0xFF111317).copy(alpha = 0.42f)
private val GlassFallback = Color(0xFF14161A).copy(alpha = 0.80f)
private val GlassRim = Color.White.copy(alpha = 0.16f)

/** A card in the row: somebody, or the way between this scene and the whole cast when [person] is null. */
private class SceneTile(val person: ScenePerson?)

/**
 * Which card the remote is on. The pause screen takes its keys from the player, as it always has, so
 * this is moved by [onKey] rather than by the focus system. The cards over the controls share it, and
 * the pause screen goes on where they were left.
 */
@Stable
internal class SceneCastSelection {
    private var index by mutableIntStateOf(0)
    var wholeCast by mutableStateOf(false)
        private set
    private var shownKey by mutableStateOf<String?>(null)

    /** Within the large card: who a doubtful face could be from 0 on, its button at [ON_BUTTON]. */
    private var row by mutableIntStateOf(0)

    /** Whether the person in [row] is introduced instead of the doubtful face. */
    private var optionOpen by mutableStateOf(false)

    /** Each scene opens on the first person in it. */
    fun reset() {
        index = 0
        wholeCast = false
        shownKey = null
        leaveCard()
    }

    private fun leaveCard() {
        row = 0
        optionOpen = false
    }

    /**
     * Left and right move along the cards, up and down through what the large card offers. OK
     * introduces somebody a face could be, presses the card's button, or opens the whole cast on the
     * last card. True when the key was used here; every other key keeps what it does on the pause screen.
     */
    fun onKey(
        keyCode: Int,
        isRepeat: Boolean,
        state: SceneCastState,
        isRtl: Boolean,
        onButton: (SceneButton) -> Unit,
        /** Somebody picked among those a face could be. */
        onPick: (ScenePerson, MetaCastMember) -> Unit
    ): Boolean {
        val tiles = tiles(state)
        if (tiles.isEmpty()) return false
        val person = tiles[selectedIndex(state)].person
        val options = person?.doubt?.options.orEmpty()
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (tiles.size < 2) return false
                val forward = (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) != isRtl
                index = (selectedIndex(state) + if (forward) 1 else -1).coerceIn(tiles.indices)
                tiles[index].person?.let { shownKey = it.key }
                leaveCard()
                true
            }
            KeyEvent.KEYCODE_DPAD_UP -> {
                val hasButton = person?.buttons?.isNotEmpty() == true
                if (!hasButton && options.isEmpty()) return false
                row = (selectedRow(state) - 1).coerceAtLeast(if (hasButton) ON_BUTTON else 0)
                true
            }
            KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (options.isEmpty() && !isOnButton(state)) return false
                row = (selectedRow(state) + 1).coerceAtMost(options.lastIndex.coerceAtLeast(0))
                true
            }
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER -> {
                when {
                    isOnButton(state) -> if (!isRepeat) person?.buttons?.firstOrNull()?.let {
                        leaveCard()
                        onButton(it)
                    }
                    options.isNotEmpty() -> if (!isRepeat) {
                        optionOpen = !optionOpen
                        val picked = options.getOrNull(selectedRow(state))
                        if (optionOpen && person != null && picked != null) onPick(person, picked)
                    }
                    person != null -> return false
                    !isRepeat -> {
                        wholeCast = !wholeCast
                        // The first person: in the whole cast the way back stands before them.
                        index = if (wholeCast) 1 else 0
                        shownKey = tiles(state).getOrNull(index)?.person?.key
                        leaveCard()
                    }
                }
                true
            }
            else -> false
        }
    }

    fun selectedIndex(state: SceneCastState): Int = index.coerceIn(0, (tiles(state).size - 1).coerceAtLeast(0))

    /** The one of a doubtful face's people with the white edge, or [ON_BUTTON]. */
    fun selectedRow(state: SceneCastState): Int {
        val person = tiles(state).getOrNull(selectedIndex(state))?.person ?: return 0
        val last = person.doubt?.options.orEmpty().lastIndex.coerceAtLeast(0)
        return row.coerceIn(if (person.buttons.isEmpty()) 0 else ON_BUTTON, last)
    }

    fun isOnButton(state: SceneCastState): Boolean = selectedRow(state) == ON_BUTTON

    /** Who the large card is about: the person the remote is on, or was on last. */
    fun shown(state: SceneCastState): ScenePerson? {
        val tiles = tiles(state)
        return tiles.getOrNull(selectedIndex(state))?.person
            ?: tiles.firstOrNull { it.person != null && it.person.key == shownKey }?.person
            ?: tiles.firstNotNullOfOrNull { it.person }
    }

    /** The person a doubtful face could be who is introduced at length, after OK on them. */
    fun openedOption(state: SceneCastState): MetaCastMember? =
        if (optionOpen) shown(state)?.doubt?.options?.getOrNull(selectedRow(state)) else null

    fun people(state: SceneCastState): List<ScenePerson?> = tiles(state).map { it.person }

    private fun tiles(state: SceneCastState): List<SceneTile> {
        val found = state.inScene.isNotEmpty()
        return when {
            found && wholeCast -> listOf(SceneTile(null)) + state.cast.map(::SceneTile)
            found && state.cast.isNotEmpty() -> state.inScene.map(::SceneTile) + SceneTile(null)
            found -> state.inScene.map(::SceneTile)
            else -> state.cast.map(::SceneTile)
        }
    }

    private companion object {
        const val ON_BUTTON = -1
    }
}

/** How many names fit beside the face; with more they move along with the remote. */
private const val DOUBT_OPTIONS_SHOWN = 3

/**
 * Who is in the paused scene, on glass cards beside the title's details. The person the remote is on
 * is introduced at length above the row; a face the server is not sure about is shown there beside the
 * people it could be.
 */
@Composable
internal fun PauseSceneCast(
    state: SceneCastState,
    selection: SceneCastSelection,
    /** What the glass bends; null where there is nothing to bend or the device is too weak for it. */
    glass: StillGlass?,
    modifier: Modifier = Modifier,
    visible: Boolean = true,
    /** Whether the remote is on the cards; always so on the pause screen. */
    focused: Boolean = true
) {
    AnimatedVisibility(
        visible = visible && !state.isEmpty,
        enter = fadeIn(tween(500)),
        exit = fadeOut(tween(250)),
        modifier = modifier
    ) {
        val shown = selection.shown(state) ?: return@AnimatedVisibility
        val people = selection.people(state)
        val selected = selection.selectedIndex(state)
        val found = state.inScene.isNotEmpty()
        val showsScene = found && !selection.wholeCast
        val rowState = rememberLazyListState()
        LaunchedEffect(selected, selection.wholeCast) {
            rowState.animateScrollToItem((selected - 1).coerceAtLeast(0))
        }
        Column(
            modifier = Modifier.width(PauseSceneCastWidth),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    CardText(
                        text = when {
                            showsScene -> state.heading ?: stringResource(R.string.scene_cast_in_this_scene)
                            found -> stringResource(R.string.scene_cast_whole_cast)
                            state.searching -> stringResource(R.string.scene_cast_searching)
                            else -> stringResource(R.string.pause_cast_label)
                        },
                        size = 17,
                        weight = FontWeight.Bold,
                        modifier = Modifier.weight(1f)
                    )
                    // Up from the cards leads here.
                    people.getOrNull(selected)?.buttons?.firstOrNull()?.let {
                        CardButton(it.name, selected = focused && selection.isOnButton(state))
                    }
                }
                // Why there is only the cast to show.
                state.heading?.takeIf { !found && !state.searching }?.let { CardText(it, size = 13, alpha = 0.7f) }
            }
            SceneCastCard(
                doubt = shown.doubt.takeIf { selection.openedOption(state) == null },
                person = selection.openedOption(state) ?: shown.person,
                option = if (focused) selection.selectedRow(state) else -1,
                titleTmdbId = state.titleTmdbId,
                glass = glass
            )
            LazyRow(
                state = rowState,
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                itemsIndexed(people, key = { _, tile -> tile?.key ?: "toggle" }) { index, tile ->
                    if (tile != null) {
                        val isDoubt = tile.doubt != null
                        CastTile(
                            title = if (isDoubt) stringResource(R.string.scene_cast_whos_that) else tile.person.name,
                            subtitle = if (isDoubt) stringResource(R.string.scene_cast_not_sure) else tile.person.character,
                            selected = focused && index == selected,
                            glass = glass
                        ) {
                            if (tile.doubt != null && tile.person.photo == null) {
                                UnknownFace(tile.doubt)
                            } else {
                                PersonPhoto(tile.person.photo, Modifier.fillMaxSize())
                            }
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
                            selected = focused && index == selected,
                            glass = glass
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
            state.credit?.takeIf { showsScene }?.let { CardText(it, size = 10, alpha = 0.55f) }
        }
    }
}

/** The large card: [person] at length, or the face of a [doubt] beside everybody it could be. */
@Composable
private fun SceneCastCard(
    doubt: SceneDoubt?,
    person: MetaCastMember,
    option: Int,
    titleTmdbId: Int?,
    glass: StillGlass?
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .sceneGlass(glass, PersonCardShape, selected = false)
            .padding(14.dp)
    ) {
        val shown: Any = doubt ?: person
        Crossfade(targetState = shown, animationSpec = tween(220), label = "sceneCastPerson") { target ->
            when (target) {
                is SceneDoubt -> DoubtCard(target, option)
                is MetaCastMember -> PersonCard(target, titleTmdbId)
            }
        }
    }
}

/** A face from the scene, large, beside the people it could be: faces are compared, not names. */
@Composable
private fun DoubtCard(doubt: SceneDoubt, option: Int) {
    val options = doubt.options
    val first = (option - 1).coerceIn(0, (options.size - DOUBT_OPTIONS_SHOWN).coerceAtLeast(0))
    val photoSize = if (options.size > 2) 32.dp else 42.dp
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 144.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        PersonPhoto(
            url = doubt.face ?: doubt.cutOut,
            alignment = Alignment.Center,
            modifier = Modifier
                .size(144.dp)
                .clip(RoundedCornerShape(18.dp))
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(modifier = Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                CardText(
                    text = doubt.heading ?: stringResource(R.string.scene_cast_could_be),
                    size = 14,
                    weight = FontWeight.SemiBold,
                    alpha = 0.8f,
                    modifier = Modifier.weight(1f)
                )
                // Says that there are more below.
                if (options.size > DOUBT_OPTIONS_SHOWN) {
                    CardText("${option.coerceAtLeast(0) + 1}/${options.size}", size = 11, alpha = 0.55f)
                }
            }
            options.drop(first).take(DOUBT_OPTIONS_SHOWN).forEachIndexed { place, person ->
                val shape = RoundedCornerShape(13.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(
                            if (first + place == option) {
                                Modifier
                                    .background(Color.White.copy(alpha = 0.12f), shape)
                                    .border(2.dp, Color.White, shape)
                            } else {
                                Modifier
                            }
                        )
                        .padding(5.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    PersonPhoto(
                        url = person.photo,
                        modifier = Modifier
                            .size(photoSize)
                            .clip(RoundedCornerShape(10.dp))
                    )
                    Spacer(modifier = Modifier.width(9.dp))
                    Column {
                        CardText(person.name, size = 14, weight = FontWeight.Bold)
                        person.character?.takeIf { it.isNotBlank() }?.let { CardText(it, size = 12, alpha = 0.7f) }
                    }
                }
            }
        }
    }
}

/** A face the app cut out itself: darkened, with a "?" over it, as the server draws its own. */
@Composable
private fun UnknownFace(doubt: SceneDoubt) {
    Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        PersonPhoto(doubt.face ?: doubt.cutOut, Modifier.fillMaxSize(), Alignment.Center)
        Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.5f)))
        CardText("?", size = 30, weight = FontWeight.Bold)
    }
}

/** A small pill about the person on the large card, white while the remote is on it. */
@Composable
private fun CardButton(text: String, selected: Boolean) {
    Text(
        text = text,
        color = if (selected) Color.Black else Color.White.copy(alpha = 0.9f),
        fontSize = 12.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.SemiBold,
        maxLines = 1,
        modifier = Modifier
            .padding(start = 10.dp)
            .background(if (selected) Color.White else Color.White.copy(alpha = 0.16f), RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 4.dp)
    )
}

/** One person at length: photo, role, birthday and what else they are known for. */
@Composable
private fun PersonCard(shown: MetaCastMember, titleTmdbId: Int?) {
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

private const val KNOWN_FOR_SHOWN = 4

@Composable
private fun CastTile(
    title: String,
    subtitle: String?,
    selected: Boolean,
    glass: StillGlass?,
    picture: @Composable () -> Unit
) {
    Column(
        modifier = Modifier
            .width(104.dp)
            .sceneGlass(glass, TileShape, selected)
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
private fun PersonPhoto(
    /** An address, or a picture itself. */
    url: Any?,
    modifier: Modifier,
    // Faces are in the upper part of a portrait.
    alignment: Alignment = Alignment.TopCenter
) {
    Box(modifier = modifier.background(Color.White.copy(alpha = 0.12f)), contentAlignment = Alignment.Center) {
        Icon(
            imageVector = Icons.Filled.Person,
            contentDescription = null,
            tint = Color.White.copy(alpha = 0.55f),
            modifier = Modifier.size(28.dp)
        )
        if (url != null && url != "") {
            AsyncImage(
                model = url,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                alignment = alignment,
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
    centered: Boolean = false,
    modifier: Modifier = Modifier
) {
    Text(
        text = text,
        modifier = modifier,
        color = Color.White.copy(alpha = alpha),
        fontSize = size.sp,
        lineHeight = (size * 1.25f).sp,
        fontWeight = weight,
        textAlign = if (centered) TextAlign.Center else null,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** Liquid glass, or a dark translucent pane without [glass]. The card the remote is on has a white edge. */
@Composable
private fun Modifier.sceneGlass(glass: StillGlass?, shape: RoundedCornerShape, selected: Boolean): Modifier {
    val focus by animateFloatAsState(if (selected) 1f else 0f, tween(140), label = "sceneCastFocus")
    val pane = if (glass != null) {
        Modifier.stillGlass(
            glass = glass,
            shape = shape,
            tint = GlassTint,
            fallback = GlassFallback,
            refractionHeight = 14.dp,
            refractionAmount = 28.dp
        )
    } else {
        Modifier.background(GlassFallback, shape)
    }
    return this
        .then(pane)
        .border(1.dp, GlassRim, shape)
        .animatedBorder(
            brush = SolidColor(Color.White),
            width = { 2.5.dp },
            alpha = { focus },
            radius = { shape.topStart.toPx(size, this) }
        )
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
