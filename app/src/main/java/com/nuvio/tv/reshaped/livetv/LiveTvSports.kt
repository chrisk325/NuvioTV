package com.nuvio.tv.reshaped.livetv

import android.util.Log
import androidx.compose.runtime.Immutable
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/*
 * Sports: live and upcoming matches from ESPN's public scoreboards (no key), each with the
 * playlist channels that probably carry it, as the phone app shows them.
 */

/** One ESPN scoreboard feed. */
@Immutable
data class LiveTvSportsLeague(val id: String, val label: String, val path: String)

val liveTvSportsLeagues = listOf(
    LiveTvSportsLeague("eng.1", "Premier League", "soccer/eng.1"),
    LiveTvSportsLeague("esp.1", "LaLiga", "soccer/esp.1"),
    LiveTvSportsLeague("ita.1", "Serie A", "soccer/ita.1"),
    LiveTvSportsLeague("ger.1", "Bundesliga", "soccer/ger.1"),
    LiveTvSportsLeague("fra.1", "Ligue 1", "soccer/fra.1"),
    LiveTvSportsLeague("uefa.champions", "Champions League", "soccer/uefa.champions"),
    LiveTvSportsLeague("uefa.europa", "Europa League", "soccer/uefa.europa"),
    LiveTvSportsLeague("idn.1", "Liga 1 Indonesia", "soccer/idn.1"),
    LiveTvSportsLeague("nba", "NBA", "basketball/nba"),
    LiveTvSportsLeague("nfl", "NFL", "football/nfl"),
    LiveTvSportsLeague("nhl", "NHL", "hockey/nhl"),
    LiveTvSportsLeague("mlb", "MLB", "baseball/mlb"),
    LiveTvSportsLeague("ufc", "UFC", "mma/ufc"),
)

enum class LiveTvSportsState { Upcoming, Live, Finished }

@Immutable
data class LiveTvSportsCompetitor(
    val name: String,
    val shortName: String,
    val logoUrl: String?,
    val score: String?,
    val isHome: Boolean,
    val isWinner: Boolean,
)

@Immutable
data class LiveTvSportsEvent(
    val id: String,
    val league: LiveTvSportsLeague,
    val name: String,
    val startMillis: Long,
    val state: LiveTvSportsState,
    val statusDetail: String,
    val competitors: List<LiveTvSportsCompetitor>,
    val broadcasts: List<String>,
) {
    val key: String get() = "${league.id}:$id"
}

@Immutable
data class LiveTvSportsUiState(
    val isLoading: Boolean = false,
    val hasLoaded: Boolean = false,
    val errorMessage: String? = null,
    val events: List<LiveTvSportsEvent> = emptyList(),
    val updatedAtMillis: Long = 0L,
)

const val LIVE_TV_SPORTS_FILTER_ALL = "all"
const val LIVE_TV_SPORTS_FILTER_LIVE = "live"

object LiveTvSportsRepository {
    private const val TAG = "LiveTvSports"
    private const val HOUR_MS = 60L * 60L * 1000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val headers = mapOf(
        "Accept" to "application/json",
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0 Safari/537.36",
    )
    private val _uiState = MutableStateFlow(LiveTvSportsUiState())
    val uiState: StateFlow<LiveTvSportsUiState> = _uiState.asStateFlow()
    private var job: Job? = null

    /** Refreshes when stale: every minute while something is live, otherwise every five minutes. */
    fun refreshIfStale() {
        val state = _uiState.value
        if (state.isLoading) return
        val maxAge = if (state.events.any { it.state == LiveTvSportsState.Live }) 60_000L else 5 * 60_000L
        if (state.hasLoaded && System.currentTimeMillis() - state.updatedAtMillis < maxAge) return
        refresh()
    }

    fun refresh() {
        job?.cancel()
        _uiState.value = _uiState.value.copy(isLoading = true, errorMessage = null)
        job = scope.launch {
            val now = System.currentTimeMillis()
            val days = espnDays(now)
            val results = withContext(Dispatchers.IO) {
                coroutineScope {
                    liveTvSportsLeagues.map { league ->
                        async {
                            try {
                                Result.success(fetchLeague(league, days))
                            } catch (cancel: CancellationException) {
                                throw cancel
                            } catch (error: Throwable) {
                                Log.w(TAG, "ESPN ${league.id} failed: ${error.message}")
                                Result.failure(error)
                            }
                        }
                    }.awaitAll()
                }
            }
            val events = results
                .flatMap { it.getOrNull().orEmpty() }
                .filter { event ->
                    when (event.state) {
                        LiveTvSportsState.Live -> true
                        LiveTvSportsState.Upcoming -> event.startMillis - now <= 48 * HOUR_MS
                        LiveTvSportsState.Finished -> now - event.startMillis <= 18 * HOUR_MS
                    }
                }
                .distinctBy { it.key }
                .sortedWith(eventOrder)
            val failures = results.mapIndexedNotNull { index, result ->
                result.exceptionOrNull()?.let { "${liveTvSportsLeagues[index].label}: ${it.message ?: it.javaClass.simpleName}" }
            }
            val allFailed = results.isNotEmpty() && results.all { it.isFailure }
            _uiState.value = LiveTvSportsUiState(
                isLoading = false,
                hasLoaded = true,
                errorMessage = if (events.isEmpty() && failures.isNotEmpty()) failures.take(3).joinToString("\n") else null,
                // Every league failing (offline) keeps what was shown.
                events = if (allFailed) _uiState.value.events else events,
                updatedAtMillis = now,
            )
        }
    }

    private suspend fun fetchLeague(league: LiveTvSportsLeague, days: List<String>): List<LiveTvSportsEvent> {
        val base = "https://site.api.espn.com/apis/site/v2/sports/${league.path}/scoreboard"
        var lastError: Throwable? = null
        suspend fun attempt(url: String): List<LiveTvSportsEvent>? = try {
            fetchScoreboard(league, url)
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (error: Throwable) {
            lastError = error
            null
        }
        // The whole window at once; some leagues only answer one day at a time, or only today.
        attempt("$base?dates=${days.first()}-${days.last()}&limit=1000")?.takeIf { it.isNotEmpty() }?.let { return it }
        val perDay = ArrayList<LiveTvSportsEvent>()
        var anyDay = false
        for (day in days) {
            attempt("$base?dates=$day")?.let {
                anyDay = true
                perDay += it
            }
        }
        if (perDay.isNotEmpty()) return perDay
        attempt(base)?.let { return it }
        if (anyDay) return emptyList()
        throw lastError ?: IllegalStateException("No scoreboard response")
    }

    private suspend fun fetchScoreboard(league: LiveTvSportsLeague, url: String): List<LiveTvSportsEvent> {
        val root = JSONObject(LiveTvHttp.text(url, headers))
        val raw = root.optJSONArray("events") ?: return emptyList()
        return (0 until raw.length()).mapNotNull { index ->
            raw.optJSONObject(index)?.let { runCatching { parseEvent(it, league) }.getOrNull() }
        }
    }

    private fun parseEvent(event: JSONObject, league: LiveTvSportsLeague): LiveTvSportsEvent? {
        val id = event.str("id") ?: return null
        val startMillis = event.str("date")?.let(::parseEspnDate) ?: return null
        val competitions = event.optJSONArray("competitions").objects()
        val statusType = (event.optJSONObject("status") ?: competitions.firstOrNull()?.optJSONObject("status"))
            ?.optJSONObject("type")
        val state = when (statusType?.str("state")) {
            "in" -> LiveTvSportsState.Live
            "post" -> LiveTvSportsState.Finished
            else -> LiveTvSportsState.Upcoming
        }
        // A UFC card lists its bouts in order: the last is the main event.
        val competition = if (league.id == "ufc") competitions.lastOrNull() else competitions.firstOrNull()
        val competitors = competition?.optJSONArray("competitors").objects().mapNotNull { item ->
            val team = item.optJSONObject("team")
            val athlete = item.optJSONObject("athlete")
            val name = team?.str("displayName") ?: athlete?.str("displayName") ?: return@mapNotNull null
            LiveTvSportsCompetitor(
                name = name,
                shortName = team?.str("shortDisplayName") ?: athlete?.str("shortName") ?: name,
                logoUrl = team?.str("logo") ?: athlete?.optJSONObject("flag")?.str("href"),
                score = item.str("score"),
                isHome = item.str("homeAway") == "home",
                isWinner = item.optBoolean("winner", false),
            )
        }.sortedBy { if (it.isHome) 1 else 0 }
        val broadcasts = buildList {
            competitions.forEach { comp ->
                comp.optJSONArray("broadcasts").objects().forEach { broadcast ->
                    broadcast.optJSONArray("names")?.let { names ->
                        for (i in 0 until names.length()) names.optString(i).takeIf(String::isNotBlank)?.let(::add)
                    }
                }
                comp.optJSONArray("geoBroadcasts").objects().forEach { broadcast ->
                    broadcast.optJSONObject("media")?.str("shortName")?.let(::add)
                }
            }
        }.map(String::trim).filter(String::isNotBlank).distinctBy(String::lowercase)
        return LiveTvSportsEvent(
            id = id,
            league = league,
            name = event.str("name") ?: event.str("shortName") ?: competitors.joinToString(" vs ") { it.name },
            startMillis = startMillis,
            state = state,
            statusDetail = statusType?.str("shortDetail") ?: statusType?.str("detail").orEmpty(),
            competitors = competitors,
            broadcasts = broadcasts,
        )
    }

    private val eventOrder = Comparator<LiveTvSportsEvent> { a, b ->
        val byState = a.state.rank().compareTo(b.state.rank())
        when {
            byState != 0 -> byState
            a.state == LiveTvSportsState.Finished -> b.startMillis.compareTo(a.startMillis)
            else -> a.startMillis.compareTo(b.startMillis)
        }
    }

    private fun LiveTvSportsState.rank() = when (this) {
        LiveTvSportsState.Live -> 0
        LiveTvSportsState.Upcoming -> 1
        LiveTvSportsState.Finished -> 2
    }

    /**
     * ESPN scoreboards are keyed by US Eastern calendar days: yesterday through the day after
     * tomorrow there (fixed UTC-5; the hour of daylight saving only moves the window's edges).
     */
    private fun espnDays(nowMillis: Long): List<String> {
        val format = DateTimeFormatter.BASIC_ISO_DATE
        val today = Instant.ofEpochMilli(nowMillis).atOffset(ZoneOffset.ofHours(-5)).toLocalDate()
        return (-1L..2L).map { today.plusDays(it).format(format) }
    }

    private val espnDate = Regex("""(\d{4})-(\d{2})-(\d{2})T(\d{2}):(\d{2})(?::(\d{2}))?""")

    /** ESPN dates are UTC ("2026-12-14T20:00Z"). */
    private fun parseEspnDate(value: String): Long? {
        val g = espnDate.find(value)?.groupValues ?: return null
        return runCatching {
            LocalDate.of(g[1].toInt(), g[2].toInt(), g[3].toInt())
                .atTime(g[4].toInt(), g[5].toInt(), g[6].toIntOrNull() ?: 0)
                .toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull()
    }

    private fun JSONObject.str(key: String): String? =
        if (isNull(key)) null else optString(key).trim().takeIf { it.isNotEmpty() && it != "null" }

    private fun JSONArray?.objects(): List<JSONObject> =
        if (this == null) emptyList() else (0 until length()).mapNotNull { optJSONObject(it) }
}

/** "20:00", or "16/12 20:00" on another day than today. */
fun formatLiveTvSportsStart(startMillis: Long, nowMillis: Long): String {
    val zone = ZoneId.systemDefault()
    val start = Instant.ofEpochMilli(startMillis).atZone(zone)
    val today = Instant.ofEpochMilli(nowMillis).atZone(zone).toLocalDate()
    val time = LiveTvClock.formatClock(startMillis)
    return if (start.toLocalDate() == today) {
        time
    } else {
        "${start.dayOfMonth.toString().padStart(2, '0')}/${start.monthValue.toString().padStart(2, '0')} $time"
    }
}

// region Channel matching

private val channelNoiseTokens = setOf(
    "hd", "fhd", "uhd", "sd", "4k", "8k", "hevc", "h265", "h264", "1080p", "720p", "50fps", "60fps",
    "raw", "vip", "backup", "live", "tv",
)

private val nonWord = Regex("[^\\p{L}\\p{N}]+")

fun normalizeSportsName(value: String): String =
    value.lowercase()
        .replace(nonWord, " ")
        .split(' ')
        .filter { it.isNotBlank() && it !in channelNoiseTokens }
        .joinToString(" ")

/**
 * Playlist channels that probably carry [event]: channels named after both teams (the per-match
 * channels many providers make) first, then channels named as one of ESPN's broadcasters.
 */
fun matchSportsChannels(
    event: LiveTvSportsEvent,
    channels: List<Pair<LiveTvChannel, String>>,
    limit: Int = 8,
): List<LiveTvChannel> {
    val teamKeys = event.competitors
        .map { normalizeSportsName(it.shortName).ifBlank { normalizeSportsName(it.name) } }
        .filter { it.length >= 3 }
    val broadcastKeys = event.broadcasts.map(::normalizeSportsName).filter { it.length >= 3 }
    if (teamKeys.size < 2 && broadcastKeys.isEmpty()) return emptyList()
    return channels.asSequence()
        .mapNotNull { (channel, normalized) ->
            val padded = " $normalized "
            val score = when {
                teamKeys.size >= 2 && teamKeys.all { padded.contains(" $it ") } -> 3
                broadcastKeys.any { it == normalized } -> 2
                broadcastKeys.any { padded.contains(" $it ") } -> 1
                else -> 0
            }
            if (score > 0) channel to score else null
        }
        .sortedWith(compareByDescending<Pair<LiveTvChannel, Int>> { it.second }.thenBy { it.first.name.length })
        .distinctBy { it.first.streamUrl }
        .take(limit)
        .map { it.first }
        .toList()
}

// endregion
