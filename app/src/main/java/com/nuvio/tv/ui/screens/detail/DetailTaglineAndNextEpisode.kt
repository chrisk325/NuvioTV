package com.nuvio.tv.ui.screens.detail

import android.text.format.DateFormat
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.ExperimentalTvMaterial3Api
import androidx.tv.material3.Icon
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import com.nuvio.tv.R
import com.nuvio.tv.core.util.isEpisodeReleaseAired
import com.nuvio.tv.core.util.parseEpisodeReleaseLocalDate
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.isSeriesLikeType
import com.nuvio.tv.ui.theme.NuvioTheme
import com.nuvio.tv.ui.util.contentTextDirection
import java.time.LocalDate
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

private val CrewRoles = setOf("creator", "director", "writer")

/** Whether a credit's role is a crew one (creator, director or writer) rather than a character. */
internal fun isCrewRole(role: String?): Boolean {
    val value = role?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    return value.split(',').all { it.trim().lowercase(Locale.ROOT) in CrewRoles }
}

/** The title's catchphrase, set in a light italic like a poster's. */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun DetailTagline(
    tagline: String?,
    modifier: Modifier = Modifier,
) {
    val text = tagline?.trim()?.takeIf { it.isNotEmpty() } ?: return
    Text(
        text = text,
        modifier = modifier,
        style = MaterialTheme.typography.titleMedium.copy(
            fontStyle = FontStyle.Italic,
            fontWeight = FontWeight.Light,
            letterSpacing = 0.3.sp,
            textDirection = text.contentTextDirection(),
        ),
        color = NuvioTheme.colors.TextPrimary.copy(alpha = 0.82f),
        textAlign = TextAlign.Center,
    )
}

internal data class UpcomingEpisode(
    val season: Int,
    val episode: Int,
    val airDate: LocalDate,
    val daysUntil: Int,
)

/**
 * The next episode still to air: the earliest future episode in the meta's videos, else the one
 * a metadata provider named. Null for movies and for series with nothing scheduled.
 */
internal fun findUpcomingEpisode(meta: Meta, today: LocalDate): UpcomingEpisode? {
    val isSeries = isSeriesLikeType(meta.apiType) ||
        meta.videos.any { it.season != null && it.episode != null }
    if (!isSeries) return null

    fun upcoming(season: Int, episode: Int, raw: String?): UpcomingEpisode? {
        val date = parseEpisodeReleaseLocalDate(raw) ?: return null
        val daysUntil = ChronoUnit.DAYS.between(today, date).toInt()
        if (daysUntil < 0) return null
        // A timestamp counts as aired from its exact instant; a plain date from that whole day.
        if (daysUntil == 0 && (raw?.trim()?.length ?: 0) > 10 && isEpisodeReleaseAired(raw) == true) return null
        return UpcomingEpisode(season, episode, date, daysUntil)
    }

    val fromVideos = meta.videos
        .mapNotNull { video ->
            val season = video.season ?: return@mapNotNull null
            val episode = video.episode ?: return@mapNotNull null
            upcoming(season, episode, video.released)
        }
        // Specials (season 0) only when nothing regular is scheduled.
        .sortedWith(compareBy<UpcomingEpisode>({ it.season == 0 }, { it.daysUntil }, { it.season }, { it.episode }))
        .firstOrNull()
    if (fromVideos != null) return fromVideos

    val provided = meta.nextEpisodeToAir ?: return null
    return upcoming(provided.season, provided.episode, provided.airDate)
}

/** A short date with its weekday, e.g. "Tue, Jan 5"; the year is added when it is not this year's. */
internal fun formatWeekdayShortDate(date: LocalDate, today: LocalDate): String {
    val locale = Locale.getDefault()
    val skeleton = if (date.year != today.year) "EEEdMMMy" else "EEEdMMM"
    val pattern = DateFormat.getBestDateTimePattern(locale, skeleton)
    return DateTimeFormatter.ofPattern(pattern, locale).format(date)
}

/**
 * An exact release date ("July 16, 2010") from an addon's timestamp or TMDB's plain date, or
 * null when [raw] holds no full date. A timestamp keeps its own calendar day.
 */
internal fun formatFullReleaseDate(raw: String?): String? {
    val value = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val date = runCatching { OffsetDateTime.parse(value).toLocalDate() }.getOrNull()
        ?: parseEpisodeReleaseLocalDate(value)
        ?: return null
    val locale = Locale.getDefault()
    val pattern = DateFormat.getBestDateTimePattern(locale, "dMMMMy")
    return DateTimeFormatter.ofPattern(pattern, locale).format(date)
}

/**
 * A quiet pill under the hero's actions: "📅 S02E05 · Airs in 3 Days · Tue, Jan 5". It only
 * informs, so it takes no focus and reads as one phrase to TalkBack.
 */
@OptIn(ExperimentalTvMaterial3Api::class)
@Composable
internal fun DetailNextEpisodePill(
    meta: Meta,
    modifier: Modifier = Modifier,
    textStyle: androidx.compose.ui.text.TextStyle = MaterialTheme.typography.labelLarge,
    iconSize: androidx.compose.ui.unit.Dp = 16.dp,
) {
    val today = remember { LocalDate.now(ZoneId.systemDefault()) }
    val upcoming = remember(meta.id, meta.videos, meta.nextEpisodeToAir, today) {
        findUpcomingEpisode(meta, today)
    } ?: return

    val code = "S${upcoming.season.toString().padStart(2, '0')}E${upcoming.episode.toString().padStart(2, '0')}"
    val days = upcoming.daysUntil
    val relative = when {
        days <= 0 -> stringResource(R.string.cw_airs_today)
        days == 1 -> stringResource(R.string.cw_airs_tomorrow)
        days < 14 -> pluralStringResource(R.plurals.cw_airs_in_days, days, days)
        days < 60 -> (days / 7).let { pluralStringResource(R.plurals.detail_next_episode_airs_in_weeks, it, it) }
        else -> (days / 30).let { pluralStringResource(R.plurals.detail_next_episode_airs_in_months, it, it) }
    }
    val dateText = remember(upcoming.airDate, today) { formatWeekdayShortDate(upcoming.airDate, today) }
    val description = stringResource(R.string.detail_next_episode_content_description, code, relative, dateText)

    val shape = RoundedCornerShape(50)
    val isSoon = days <= 1
    Row(
        modifier = modifier
            .clearAndSetSemantics { contentDescription = description }
            .background(Color.White.copy(alpha = if (isSoon) 0.16f else 0.09f), shape)
            .border(1.dp, Color.White.copy(alpha = 0.14f), shape)
            .padding(start = 12.dp, end = 16.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Default.CalendarMonth,
            contentDescription = null,
            modifier = Modifier.size(iconSize),
            tint = NuvioTheme.colors.TextSecondary,
        )
        Text(
            text = code,
            style = textStyle,
            fontWeight = FontWeight.Bold,
            color = NuvioTheme.colors.TextPrimary,
            maxLines = 1,
        )
        PillDot()
        Text(
            text = relative,
            style = textStyle,
            color = NuvioTheme.colors.TextPrimary,
            maxLines = 1,
        )
        PillDot()
        Text(
            text = dateText,
            style = textStyle,
            color = NuvioTheme.colors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun PillDot() {
    Box(
        modifier = Modifier
            .size(3.dp)
            .background(NuvioTheme.colors.TextSecondary.copy(alpha = 0.7f), CircleShape)
    )
}
