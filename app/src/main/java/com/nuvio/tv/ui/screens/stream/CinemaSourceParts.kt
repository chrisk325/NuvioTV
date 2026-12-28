package com.nuvio.tv.ui.screens.stream

import android.view.KeyEvent
import com.nuvio.tv.ui.components.cinemaFocusShape
import com.nuvio.tv.domain.model.StreamBadge
import androidx.compose.animation.Crossfade
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.size
import androidx.compose.ui.layout.ContentScale
import coil3.compose.AsyncImage
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.graphics.ColorProducer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.streams.StreamReleaseQuality
import com.nuvio.tv.ui.components.LightweightBoxCard
import com.nuvio.tv.ui.components.PillText
import com.nuvio.tv.ui.components.SourceChipItem
import com.nuvio.tv.ui.components.SourceChipStatus
import com.nuvio.tv.ui.components.StreamBadgeChips
import com.nuvio.tv.ui.screens.home.cinema.CinemaPill
import com.nuvio.tv.ui.screens.home.cinema.cinemaText
import com.nuvio.tv.ui.theme.CinemaTokens
import com.nuvio.tv.ui.util.localizedGenreLabel
import java.util.Locale
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/** How large stream cards show the name and description the add-on wrote, 1 being as designed. */
internal val LocalStreamCardTextScale = staticCompositionLocalOf { 1f }

internal fun TextStyle.scaledBy(scale: Float): TextStyle =
    if (scale == 1f) this else copy(
        fontSize = if (fontSize.isSpecified) fontSize * scale else fontSize,
        lineHeight = if (lineHeight.isSpecified) lineHeight * scale else lineHeight
    )

internal object SourceText {
    val Heading = cinemaText(20f, 25f, FontWeight.Bold)
    val Pill = cinemaText(12f, 16f, FontWeight.SemiBold)
    val Height = cinemaText(15.5f, 20f, FontWeight.Bold)
    val Title = cinemaText(13f, 17f, FontWeight.SemiBold)
    val Detail = cinemaText(10.5f, 15f)
    val Size = cinemaText(12f, 16f, FontWeight.SemiBold)
    val Badge = cinemaText(8.5f, 11f, FontWeight.Bold)
    val FactTitle = cinemaText(15f, 19f, FontWeight.Bold)
    val Fact = cinemaText(11.5f, 15.5f)
    val File = cinemaText(11f, 15.5f)
    val Line = cinemaText(12f, 16f)
    val EmptyTitle = cinemaText(17f, 22f, FontWeight.Bold)
}

private val Muted = Color.White.copy(alpha = 0.58f)
private val RowFill = Color.White.copy(alpha = 0.075f)
private val RowOutline = Color.White.copy(alpha = 0.09f)
private val InstantInk = Color(0xFF7BE0A3)
private val InstantOnLight = Color(0xFF16803F)
/** The shortest a result card is; the formatter's lines make it taller. */
internal val SourceCardMinHeight = 64.dp
// Each result is a card; its badges sit along the bottom.
private val RowShape = RoundedCornerShape(14.dp)
private val FocusedBadgeBackdrop = Color(0xFF0A0C0C)
private val Ghost = Color.White.copy(alpha = 0.13f)

/** The title's name, then the episode or the year, length and genres, and where it will resume. */
@Composable
internal fun SourceTitleLines(state: StreamScreenUiState, resumeText: String?, showTitle: Boolean = true) {
    val context = LocalContext.current
    val season = state.season
    val episode = state.episode
    val episodic = state.isEpisode && season != null && episode != null
    val genres = remember(state.genres, context) {
        state.genres.orEmpty().split(",", "•", "·").map { it.trim() }.filter { it.isNotEmpty() }.take(2)
            .joinToString(" · ") { localizedGenreLabel(context, it) }
    }
    val length = state.runtime?.toString()?.takeIf { it.isNotBlank() && it != "0" }
        ?.let { if (it.all(Char::isDigit)) "$it min" else it }
    val first = if (episodic) {
        listOfNotNull(
            stringResource(R.string.stream_episode_label, season ?: 0, episode ?: 0),
            state.episodeName?.takeIf { it.isNotBlank() }
        ).joinToString(" · ")
    } else ""
    val second = listOfNotNull(
        state.year?.toString()?.takeIf { it.isNotBlank() && !episodic },
        length,
        genres.takeIf { !episodic && it.isNotEmpty() },
        resumeText
    ).joinToString(" · ")
    if (showTitle) Text(state.title, style = SourceText.FactTitle, color = Color.White, maxLines = 1, overflow = TextOverflow.Ellipsis)
    if (first.isNotEmpty()) {
        Text(
            first, style = SourceText.Line, color = Color.White, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp)
        )
    }
    if (second.isNotEmpty()) {
        Text(
            second, style = SourceText.Fact, color = Muted, maxLines = 2,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 3.dp)
        )
    }
}

private const val FACTS_SETTLE_MS = 140L

/** The result under focus, or how the search is going. */
@Composable
internal fun SourceFacts(source: () -> CinemaSource?, waiting: Boolean, tabs: List<SourceChipItem>) {
    var settled by remember { mutableStateOf(source()) }
    // While focus is moving the panel holds still, and fills in once it rests on a result.
    LaunchedEffect(source) {
        snapshotFlow(source).collectLatest { next ->
            if (next != null && settled != null) delay(FACTS_SETTLE_MS)
            settled = next
        }
    }
    Crossfade(settled, animationSpec = tween(160), label = "sourceFacts") { shown ->
        Column {
            if (shown != null) Facts(shown)
            else if (waiting) {
                val total = tabs.size
                Text(
                    text = if (total > 0) pluralStringResource(R.plurals.cinema_sources_searching, total, total)
                    else stringResource(R.string.stream_finding_source),
                    style = SourceText.FactTitle,
                    color = Color.White
                )
                if (total > 0) Text(
                    text = stringResource(
                        R.string.cinema_sources_answered,
                        tabs.count { it.status != SourceChipStatus.LOADING },
                        total
                    ),
                    style = SourceText.Fact,
                    color = Muted,
                    modifier = Modifier.padding(top = 5.dp)
                )
            }
        }
    }
}

/** What the rows do not already say about the result under focus. */
@Composable
private fun Facts(source: CinemaSource) {
    val info = source.info
    val headline = remember(info) { bestMatchQualityLine(info) }
    if (headline.isNotEmpty()) {
        Text(headline, style = SourceText.FactTitle, color = Color.White, maxLines = 2, modifier = Modifier.padding(bottom = 7.dp))
    }
    val languages = source.languages.map { languageName(it) }
    Fact(R.string.cinema_sources_video, (listOfNotNull(source.codec) + source.picture).joinToString(" · "))
    Fact(R.string.cinema_player_language, languages.joinToString(", "))
    Fact(R.string.cinema_sources_subtitles, source.stream.subtitles.size.takeIf { it > 0 }?.toString())
    Fact(R.string.cinema_sources_seeders, source.seeders?.toString())
    val file = source.fileName.ifEmpty { source.name }
    if (file.isNotEmpty()) Text(
        file,
        style = SourceText.File,
        color = Muted,
        maxLines = 3,
        overflow = TextOverflow.Ellipsis,
        modifier = Modifier.padding(top = 3.dp)
    )
}

@Composable
private fun Fact(label: Int, value: String?) {
    if (value.isNullOrBlank()) return
    Row(Modifier.padding(bottom = 5.dp)) {
        Text(
            stringResource(label),
            style = SourceText.Fact,
            color = Color.White.copy(alpha = 0.5f),
            maxLines = 1,
            modifier = Modifier.width(75.dp)
        )
        Text(value, style = SourceText.Fact, color = Color.White, maxLines = 2, overflow = TextOverflow.Ellipsis)
    }
}

private fun addonName(source: CinemaSource) =
    source.stream.pluginSourceName?.takeIf { it.isNotBlank() } ?: source.stream.addonName

/**
 * One result, as a card. A tile on the left holds the picture height (and Instant, when it plays at
 * once), with a thin edge in the quality tier's colour. Beside it is the add-on's own formatter,
 * shown in full: its name, then every line of its description, as the add-on wrote them. Under that
 * are the badges; on the right, the size and the add-on. Left and Right go to the previous or next
 * add-on, Up from the first one to the tabs.
 */
@Composable
internal fun SourceRow(
    source: CinemaSource,
    note: String?,
    onFocus: (CinemaSource) -> Unit,
    onClick: () -> Unit,
    onSide: (Int) -> Unit,
    onVertical: (Int, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    showEdge: Boolean = true,
    onLongPress: (() -> Unit)? = null
) {
    val textScale = LocalStreamCardTextScale.current
    var focused by remember { mutableStateOf(false) }
    var held by remember { mutableStateOf(false) }
    val fill = animateColorAsState(if (focused) CinemaTokens.RowFocused else RowFill, tween(140), label = "sourceFill")
    // Read only while drawing: focus moving on repaints two cards and composes neither again.
    val ink: () -> Color = remember { { if (focused) CinemaTokens.TextOnLight else Color.White } }
    val instantInk: () -> Color = remember { { if (focused) InstantOnLight else InstantInk } }
    val isFocused: () -> Boolean = remember { { focused } }
    val info = source.info
    val edge = remember(info, showEdge) { if (showEdge) streamQualityTier(info)?.edgeColor() else null }
    LightweightBoxCard(
        onClick = onClick,
        shape = RowShape,
        containerColor = Color.Transparent,
        cinemaScale = 1.015f,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = SourceCardMinHeight)
            .onFocusChanged {
                focused = it.hasFocus
                if (it.hasFocus) onFocus(source)
            }
            .onPreviewKeyEvent { event ->
                val native = event.nativeKeyEvent
                val side = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> -1
                    KeyEvent.KEYCODE_DPAD_RIGHT -> 1
                    else -> null
                }
                val vertical = when (native.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> -1
                    KeyEvent.KEYCODE_DPAD_DOWN -> 1
                    else -> null
                }
                val select = native.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || native.keyCode == KeyEvent.KEYCODE_ENTER ||
                    native.keyCode == KeyEvent.KEYCODE_NUMPAD_ENTER
                if (onLongPress != null && select) {
                    // Hold OK opens the download menu; a short press still plays.
                    if (native.action == KeyEvent.ACTION_DOWN) {
                        if (native.repeatCount == 0) held = false
                        else if (native.repeatCount == 1 && !held) { held = true; onLongPress() }
                    } else if (native.action == KeyEvent.ACTION_UP) {
                        if (!held) onClick()
                        held = false
                    }
                    return@onPreviewKeyEvent true
                }
                if (native.action != KeyEvent.ACTION_DOWN) return@onPreviewKeyEvent false
                when {
                    side != null -> {
                        if (native.repeatCount == 0) onSide(side)
                        true
                    }
                    vertical != null -> {
                        onVertical(vertical, native.repeatCount > 0)
                        true
                    }
                    else -> false
                }
            }
    ) {
        val formattedName = remember(source.stream) { source.stream.name?.trim()?.takeIf { it.isNotEmpty() } }
        val formattedText = remember(source.stream) {
            (source.stream.description ?: source.stream.title)?.trim()?.takeIf { it.isNotEmpty() && it != formattedName }
        }
        val formatted = formattedName != null || formattedText != null
        Row(
            Modifier
                .fillMaxWidth()
                .heightIn(min = SourceCardMinHeight)
                .drawBehind {
                    drawRect(fill.value)
                    if (!focused) {
                        drawRoundRect(
                            color = RowOutline,
                            cornerRadius = CornerRadius(14.dp.toPx()),
                            style = Stroke(width = 1.dp.toPx())
                        )
                    }
                    // The quality tier, down the leading edge.
                    if (edge != null) drawRect(edge, size = Size(3.dp.toPx(), size.height))
                }
                .padding(start = 15.dp, end = 16.dp, top = 11.dp, bottom = 11.dp)
        ) {
            // Picture height, large, and whether it plays at once.
            Column(
                Modifier.width(60.dp).padding(top = 1.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                InkText(
                    source.heightLabel ?: info.resolution?.label ?: "–",
                    style = SourceText.Height,
                    ink = ink,
                    maxLines = 1
                )
                info.hdr?.let { hdr ->
                    InkText(
                        if (hdr == SmartHdr.DOLBY_VISION) "DV" else hdr.label,
                        style = SourceText.Badge,
                        ink = ink, alpha = 0.75f,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
                if (info.instant == SmartInstant.YES) {
                    InkText(
                        stringResource(R.string.cinema_sources_instant),
                        style = SourceText.Badge,
                        ink = instantInk,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 4.dp)
                    )
                }
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                if (!note.isNullOrEmpty()) {
                    InkText(
                        note.uppercase(),
                        style = SourceText.Badge,
                        ink = ink, alpha = 0.7f,
                        maxLines = 1,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
                if (formatted) {
                    // The add-on's own formatter, every line of it, as it wrote them.
                    if (formattedName != null) InkText(formattedName, style = SourceText.Title.scaledBy(textScale), ink = ink)
                    if (formattedText != null) {
                        InkText(
                            formattedText,
                            style = SourceText.Line.scaledBy(textScale),
                            ink = ink, alpha = 0.86f,
                            modifier = Modifier.padding(top = if (formattedName != null) 3.dp else 0.dp)
                        )
                    }
                } else {
                    InkText(
                        text = releaseName(source.release)
                            ?.let { release -> listOfNotNull(release, source.codec).joinToString(" · ") }
                            ?: source.name.ifEmpty { stringResource(R.string.stream_unknown) },
                        style = SourceText.Title.scaledBy(textScale),
                        ink = ink
                    )
                    val languages = source.languages.take(3).map { languageName(it) }
                    val detail = listOf(
                        source.sound.filter { it != "Atmos" }.joinToString(" "),
                        languages.joinToString(", ")
                    ).filter { it.isNotEmpty() }.joinToString(" · ")
                    if (detail.isNotEmpty()) {
                        InkText(detail, style = SourceText.Detail.scaledBy(textScale), ink = ink, alpha = 0.65f, modifier = Modifier.padding(top = 2.dp))
                    }
                }
                SourceBadgeStrip(
                    source = source,
                    ink = ink,
                    focused = isFocused,
                    // The tile shows the height and the right column the size.
                    withHeightAndSize = false,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }
            Spacer(Modifier.width(12.dp))
            // Size, then where it comes from.
            Column(Modifier.width(92.dp), horizontalAlignment = Alignment.End) {
                InkText(
                    text = source.sizeBytes?.let { sizeText(it) } ?: "",
                    style = SourceText.Size,
                    ink = ink,
                    textAlign = TextAlign.End,
                    maxLines = 1
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(top = 4.dp)
                ) {
                    source.stream.addonLogo?.takeIf { it.isNotBlank() }?.let { logo ->
                        AsyncImage(
                            model = logo,
                            contentDescription = null,
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.padding(end = 5.dp).size(13.dp)
                        )
                    }
                    InkText(
                        addonName(source),
                        style = SourceText.Detail,
                        ink = ink, alpha = 0.6f,
                        textAlign = TextAlign.End,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                source.seeders?.let { seeders ->
                    InkText(
                        "👤 $seeders",
                        style = SourceText.Detail,
                        ink = ink, alpha = 0.6f,
                        maxLines = 1,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }
    }
}

/**
 * The badges under every result card: what the release says about it (quality, source, codec, HDR,
 * sound, languages, size), then the add-on's own badges. A result nothing is known about still gets
 * its add-on's name, so no card is left without one.
 */
@Composable
internal fun SourceBadgeStrip(
    source: CinemaSource,
    ink: () -> Color,
    focused: () -> Boolean,
    modifier: Modifier = Modifier,
    withHeightAndSize: Boolean = true,
    withStreamBadges: Boolean = true
) {
    val size = source.sizeBytes?.takeIf { withHeightAndSize }?.let { sizeText(it) }
    val languageCodes = source.languages.take(2)
    val languages = languageCodes.map { languageName(it) }
    val facts = remember(source, withHeightAndSize, size, languages) {
        // A fact the stream's own badges already show (shown here or above the title) is left out,
        // so the same quality, codec or language is not shown twice.
        val covered = source.stream.badges.mapTo(HashSet()) { badgeKey(it.name) }
        buildList {
            fun put(text: String, key: String = badgeKey(text)) {
                if (key !in covered) add(text)
            }
            if (withHeightAndSize) source.heightLabel?.let { put(it) }
            releaseName(source.release)?.let { put(it) }
            source.codec?.let { put(it) }
            source.picture.forEach { put(it) }
            source.sound.forEach { put(it) }
            languageCodes.forEachIndexed { index, code ->
                val name = languages[index]
                if (languageKeys(code, name).none { it in covered }) add(name)
            }
            size?.let(::add)
        }
    }
    val streamBadges = if (withStreamBadges) source.stream.badges else emptyList()
    val shown = facts.ifEmpty { if (streamBadges.isEmpty()) listOf(addonName(source)) else emptyList() }
    Row(
        modifier = modifier.fillMaxWidth().clipToBounds(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        shown.forEachIndexed { index, text -> SourceBadge(text, ink, first = index == 0) }
        if (streamBadges.isNotEmpty()) {
            FocusBadgeChips(
                badges = streamBadges,
                focused = focused,
                modifier = Modifier
                    .weight(1f)
                    .padding(start = if (shown.isEmpty()) 0.dp else 6.dp)
            )
        }
    }
}

/** The add-on's badges. They start to roll only once focus rests on the card, not as it passes by. */
@Composable
private fun FocusBadgeChips(badges: List<StreamBadge>, focused: () -> Boolean, modifier: Modifier) {
    val lit = focused()
    var resting by remember { mutableStateOf(false) }
    LaunchedEffect(lit) {
        if (lit) delay(BADGE_ROLL_DELAY_MS)
        resting = lit
    }
    StreamBadgeChips(
        badges = badges,
        focused = lit && resting,
        // A focused card turns light; badge artwork is usually white.
        imageBackdrop = if (lit) FocusedBadgeBackdrop else null,
        modifier = modifier
    )
}

private const val BADGE_ROLL_DELAY_MS = 500L

/** Text whose colour follows [ink] while drawing, so a change of focus neither recomposes nor lays it out. */
@Composable
private fun InkText(
    text: String,
    style: TextStyle,
    ink: () -> Color,
    modifier: Modifier = Modifier,
    alpha: Float = 1f,
    textAlign: TextAlign? = null,
    maxLines: Int = Int.MAX_VALUE,
    overflow: TextOverflow = TextOverflow.Clip
) {
    BasicText(
        text = text,
        modifier = modifier,
        style = if (textAlign == null) style else remember(style, textAlign) { style.copy(textAlign = textAlign) },
        overflow = overflow,
        maxLines = maxLines,
        color = ColorProducer { ink().let { if (alpha == 1f) it else it.copy(alpha = alpha) } }
    )
}

/** Spellings of one fact that badge rules commonly use, folded to one key. */
private val BadgeAliases: Map<String, String> = buildMap {
    fun alias(key: String, vararg names: String) = names.forEach { put(it, key) }
    alias("4k", "4k", "2160p", "uhd", "4kuhd", "uhd4k")
    alias("1440p", "1440p", "2k", "qhd")
    alias("1080p", "1080p", "fhd", "fullhd")
    alias("720p", "720p")
    alias("480p", "480p", "sd")
    alias("remux", "remux", "bdremux", "blurayremux")
    alias("bluray", "bluray", "bdrip", "brrip", "bd")
    alias("webdl", "webdl", "web")
    alias("webrip", "webrip")
    alias("hdtv", "hdtv")
    alias("dvd", "dvd", "dvdrip")
    alias("cam", "cam", "camrip", "ts", "telesync")
    alias("hevc", "hevc", "h265", "x265")
    alias("avc", "avc", "h264", "x264")
    alias("av1", "av1")
    alias("dv", "dolbyvision", "dv", "dovi")
    alias("hdr10+", "hdr10+", "hdr10plus")
    alias("hdr", "hdr", "hdr10")
    alias("truehd", "truehd", "dolbytruehd")
    alias("dtshd", "dtshd", "dtshdma", "dtsma", "dtsx")
    alias("ddp", "dolbydigitalplus", "ddp", "dd+", "eac3", "ddplus")
    alias("atmos", "atmos", "dolbyatmos")
    alias("aac", "aac")
    alias("multi", "multi", "multiaudio", "multilang", "multilanguage")
    alias("dual", "dual", "dualaudio")
}

private fun badgeKey(name: String): String {
    val folded = name.lowercase(Locale.ROOT).filter { it.isLetterOrDigit() || it == '+' }
    return BadgeAliases[folded] ?: folded
}

private fun languageKeys(code: String, shownName: String): Set<String> = buildSet {
    add(badgeKey(code))
    add(badgeKey(shownName))
    if (code != "multi" && code != "dual") {
        val locale = Locale.forLanguageTag(code)
        add(badgeKey(locale.getDisplayLanguage(Locale.ENGLISH)))
        runCatching { locale.isO3Language }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { add(badgeKey(it)) }
    }
}

@Composable
private fun SourceBadge(text: String, ink: () -> Color, first: Boolean = false) {
    InkText(
        text = text,
        style = SourceText.Badge,
        ink = ink,
        maxLines = 1,
        modifier = Modifier
            .padding(start = if (first) 0.dp else 5.dp)
            .drawBehind {
                val width = 0.75.dp.toPx()
                drawRoundRect(
                    color = ink().copy(alpha = 0.45f),
                    topLeft = Offset(width / 2f, width / 2f),
                    size = Size(size.width - width, size.height - width),
                    cornerRadius = CornerRadius((size.height - width) / 2f),
                    style = Stroke(width)
                )
            }
            .padding(horizontal = 6.dp, vertical = 1.dp)
    )
}

/** Stands in for a result that has not arrived. */
@Composable
internal fun SourceGhostRow(index: Int) {
    val pulse = rememberInfiniteTransition(label = "ghost").animateFloat(
        initialValue = 1f,
        targetValue = 0.45f,
        animationSpec = infiniteRepeatable(tween(700, delayMillis = index * 60), RepeatMode.Reverse),
        label = "ghostAlpha"
    )
    Box(
        Modifier
            .fillMaxWidth()
            .height(52.dp)
            .graphicsLayer { alpha = pulse.value }
            .background(Color.White.copy(alpha = 0.07f), RowShape)
            .drawBehind {
                val bar = 11.dp.toPx()
                val top = (size.height - bar) / 2f
                val round = CornerRadius(bar / 2f)
                drawRoundRect(Ghost, Offset(15.dp.toPx(), top), Size(38.dp.toPx(), bar), round)
                drawRoundRect(Ghost, Offset(79.dp.toPx(), top), Size(size.width * 0.42f, bar), round)
            }
    )
}

@Composable
internal fun NoSources(text: String, action: String, onClick: () -> Unit) {
    Column(
        Modifier.fillMaxWidth().padding(top = 95.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        Text(stringResource(R.string.cinema_sources_empty), style = SourceText.EmptyTitle, color = Color.White)
        Text(
            text = text,
            style = SourceText.Line,
            color = Muted,
            textAlign = TextAlign.Center,
            maxLines = 4,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 6.dp, bottom = 17.dp).width(400.dp)
        )
        SourcePill(onClick = onClick, inset = 18.dp) { ink -> PillText(action, SourceText.Pill, ink) }
    }
}

@Composable
internal fun SourcePill(
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    selected: Boolean = false,
    inset: Dp = 13.dp,
    content: @Composable (ink: () -> Color) -> Unit
) {
    val source = remember { MutableInteractionSource() }
    val focused by source.collectIsFocusedAsState()
    val pressed by source.collectIsPressedAsState()
    CinemaPill(
        highlighted = focused,
        pressed = pressed,
        fill = if (selected) Color.White.copy(alpha = 0.26f) else CinemaTokens.GlassControl,
        modifier = modifier
            .cinemaFocusShape(RoundedCornerShape(16.5.dp))
            .clickable(interactionSource = source, indication = null, onClick = onClick)
            .padding(horizontal = inset),
        content = content
    )
}

@Composable
internal fun SourceCount(text: String, ink: () -> Color) {
    PillText(
        text,
        style = SourceText.Pill,
        ink = ink,
        alpha = 0.6f,
        maxLines = 1,
        modifier = Modifier.padding(start = 5.dp)
    )
}

@Composable
internal fun SourceSpinner(ink: () -> Color, modifier: Modifier) {
    val turn = rememberInfiniteTransition(label = "spinner").animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(tween(800, easing = LinearEasing)),
        label = "spinnerTurn"
    )
    Box(
        modifier
            .graphicsLayer { rotationZ = turn.value }
            .drawBehind {
                val stroke = Stroke(1.5.dp.toPx(), cap = StrokeCap.Round)
                val color = ink()
                drawArc(color.copy(alpha = 0.25f), 0f, 360f, false, style = stroke)
                drawArc(color, -90f, 90f, false, style = stroke)
            }
    )
}

@Composable
private fun sizeText(bytes: Long): String {
    val gb = bytes / 1_073_741_824.0
    return if (gb >= 1.0) stringResource(R.string.unit_size_gb, ((gb * 10).roundToInt() / 10.0).toString())
    else stringResource(R.string.unit_size_mb, (bytes / 1_048_576.0).roundToInt().toString())
}

@Composable
internal fun heightName(height: Int): String =
    CinemaSource.heightLabel(height) ?: stringResource(R.string.cinema_sources_other)

private fun releaseName(release: StreamReleaseQuality): String? = when (release) {
    StreamReleaseQuality.REMUX -> "Remux"
    StreamReleaseQuality.BLURAY -> "Blu-ray"
    StreamReleaseQuality.WEB_DL -> "WEB-DL"
    StreamReleaseQuality.WEBRIP -> "WEBRip"
    StreamReleaseQuality.HDTV -> "HDTV"
    StreamReleaseQuality.DVD -> "DVD"
    StreamReleaseQuality.CAM -> "CAM"
    StreamReleaseQuality.UNKNOWN -> null
}

@Composable
internal fun languageName(code: String): String = when (code) {
    "multi" -> stringResource(R.string.cinema_sources_multi)
    "dual" -> stringResource(R.string.cinema_sources_dual)
    else -> {
        val locale = LocalConfiguration.current.locales[0] ?: Locale.getDefault()
        remember(code, locale) {
            Locale.forLanguageTag(code).getDisplayLanguage(locale).replaceFirstChar { it.titlecase(locale) }
        }
    }
}
