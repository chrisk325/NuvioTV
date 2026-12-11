package com.nuvio.tv.core.aiometadata

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.sync.withLock

/** What a release or file name says about the title it holds. */
internal data class AioParsedRelease(
    val title: String,
    val year: Int?,
    val isSeries: Boolean,
    val season: Int?,
)

/** The title AIOMetadata matched to a file name, with its artwork. */
data class AioReleaseMatch(
    val type: String,
    val id: String,
    val name: String,
    val year: String?,
    val poster: String?,
    val background: String?,
    val logo: String?,
)

/**
 * Matches the names of files and torrents (a cloud library, for instance) to titles, so they can
 * show AIOMetadata's names and artwork.
 */
object AioReleaseMatcher {
    private val cache = LinkedHashMap<String, AioReleaseMatch?>()
    private val lock = Mutex()
    private val lookups = Semaphore(4)
    private const val CACHE_SIZE = 500

    private val extension = Regex("""\.(mkv|mp4|avi|m4v|mov|wmv|ts|m2ts|webm|iso|rar|zip)$""", RegexOption.IGNORE_CASE)
    private val bracketed = Regex("""^\s*\[[^\]]*]\s*""")
    private val episode = Regex("""(?i)\bS(\d{1,2})[ ._-]?E\d{1,3}\b|\b(\d{1,2})x\d{2,3}\b""")
    private val seasonOnly = Regex("""(?i)\b(?:S(\d{1,2})|Season[ ._-]?(\d{1,2}))\b""")
    private val completeSeries = Regex("""(?i)\b(complete[ ._-]series|mini[ ._-]?series|all[ ._-]seasons)\b""")
    private val year = Regex("""(?<![0-9])(19[2-9]\d|20[0-4]\d)(?![0-9])""")
    private val noise = Regex(
        """(?i)\b(2160p|1080p|1080i|720p|576p|480p|4k|uhd|hdr10?\+?|hdr|dv|dovi|dolby[ ._-]?vision|web[ ._-]?dl|webrip|web|""" +
            """bluray|blu[ ._-]?ray|bdrip|brrip|remux|hdtv|dvdrip|dvd|hdrip|x264|x265|h[ ._]?264|h[ ._]?265|hevc|avc|""" +
            """aac|ac3|eac3|dts|ddp?5[ ._]?1|atmos|truehd|10bit|8bit|proper|repack|extended|unrated|remastered|""" +
            """directors[ ._-]?cut|imax|multi|dual[ ._-]?audio|subbed|dubbed|complete|internal|limited)\b""",
    )

    internal fun parse(raw: String): AioParsedRelease? {
        var name = raw.substringAfterLast('/').replace(extension, "")
        while (bracketed.containsMatchIn(name)) name = name.replaceFirst(bracketed, "")
        val spaced = name.replace(Regex("""[._]+"""), " ").replace(Regex("""\s+"""), " ").trim()
        val episodeMatch = episode.find(spaced)
        val seasonMatch = seasonOnly.find(spaced)
        val yearMatch = year.findAll(spaced).lastOrNull { it.range.first > 0 }
        val noiseMatch = noise.find(spaced)
        val cut = listOfNotNull(
            episodeMatch?.range?.first,
            seasonMatch?.range?.first,
            yearMatch?.range?.first,
            noiseMatch?.range?.first,
            completeSeries.find(spaced)?.range?.first,
        ).filter { it > 0 }.minOrNull() ?: spaced.length
        val title = spaced.substring(0, cut)
            .replace(Regex("""[\[(\-–:]+\s*$"""), "")
            .replace(Regex("""\s*[\[(][^\])]*$"""), "")
            .trim()
        if (title.length < 2) return null
        val season = episodeMatch?.let { m -> (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull() }
            ?: seasonMatch?.let { m -> (m.groupValues[1].ifBlank { m.groupValues[2] }).toIntOrNull() }
        val isSeries = episodeMatch != null || seasonMatch != null || completeSeries.containsMatchIn(spaced)
        return AioParsedRelease(title = title, year = yearMatch?.value?.toIntOrNull(), isSeries = isSeries, season = season)
    }

    /** The title a file or torrent name holds, or null when AIOMetadata is off or finds none. */
    suspend fun match(name: String): AioReleaseMatch? {
        val settings = AioMetadataRepository.snapshot()
        if (!settings.enabled) return null
        val key = "${AioMetadataAddon.manifestUrl(settings)}|$name"
        lock.withLock { if (cache.containsKey(key)) return cache[key] }
        val parsed = parse(name) ?: return remember(key, null)
        val result = try {
            lookups.withPermit { find(settings, parsed) }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn("AIOMetadata", "release match failed: ${InAppLogger.throwableSummary(error)}")
            return null
        }
        return remember(key, result)
    }

    private suspend fun remember(key: String, value: AioReleaseMatch?): AioReleaseMatch? {
        lock.withLock {
            cache[key] = value
            while (cache.size > CACHE_SIZE) cache.remove(cache.keys.first())
        }
        return value
    }

    private suspend fun find(settings: AioMetadataSettings, parsed: AioParsedRelease): AioReleaseMatch? {
        val order = if (parsed.isSeries) listOf("series", "movie") else listOf("movie", "series")
        for (type in order) {
            val hit = searchTmdb(settings, type, parsed) ?: continue
            val (tmdbId, title, date) = hit
            val id = "tmdb:$tmdbId"
            val art = AioMetadataIntegration.artwork(type, id)
            return AioReleaseMatch(
                type = type,
                id = id,
                name = title,
                year = date?.take(4)?.takeIf { it.length == 4 },
                poster = art?.poster,
                background = art?.background ?: art?.landscapePoster,
                logo = art?.logo,
            )
        }
        return null
    }

    private suspend fun searchTmdb(settings: AioMetadataSettings, type: String, parsed: AioParsedRelease): Triple<Int, String, String?>? {
        val isMovie = type == "movie"
        val media = if (isMovie) "movie" else "tv"
        val yearKey = if (isMovie) "year" else "first_air_date_year"
        val base = mapOf("query" to parsed.title, "include_adult" to settings.includeAdult.toString())
        // A series' release year is often a later season's, so the year only narrows a movie search first.
        val attempts = buildList {
            if (parsed.year != null && (isMovie || parsed.season == null || parsed.season <= 1)) add(base + (yearKey to parsed.year.toString()))
            add(base)
        }
        for (params in attempts) {
            val results = AioHttp.tmdb(settings, "/search/$media", params).objects("results")
            val best = results.firstOrNull() ?: continue
            val id = best.int("id") ?: continue
            val title = best.str(if (isMovie) "title" else "name") ?: parsed.title
            return Triple(id, title, best.str(if (isMovie) "release_date" else "first_air_date"))
        }
        return null
    }
}

/** AIOMetadata's match for a file or torrent name while it is used everywhere; null until found. */
@Composable
fun rememberAioReleaseMatch(name: String): AioReleaseMatch? {
    val everywhere = rememberAioMetadataEverywhere()
    var match by remember(name, everywhere) { mutableStateOf<AioReleaseMatch?>(null) }
    LaunchedEffect(name, everywhere) {
        match = if (everywhere) AioReleaseMatcher.match(name) else null
    }
    return match
}
