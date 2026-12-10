package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** What kind of episode animefillerlist.com says an anime episode is. */
internal enum class AioEpisodeKind { CANON, FILLER, MIXED, ANIME_CANON }

/** The anime and episode number one video is, as MyAnimeList/AniList count them. */
internal data class AioAnimeEpisode(val malId: Int?, val anilistId: Int?, val episode: Int)

/**
 * AIOMetadata's anime projections, applied to a meta as it is served: filler/recap skipping and
 * marking from animefillerlist.com data, and episode dates from AniList's airing times (earliest
 * release) or AniSchedule's English dub times.
 */
internal object AioAnimeProjection {
    private const val FILLER_URL = "https://github.com/cedya77/anime-offline-database/releases/download/fillers/fillers.json"
    private const val SCHEDULE_BASE = "https://raw.githubusercontent.com/RockinChaos/AniSchedule/master"
    private const val FILLER_REFRESH_MS = 24L * 60 * 60 * 1000
    private const val SCHEDULE_REFRESH_MS = 15L * 60 * 1000
    private const val YEAR_SECONDS = 365L * 24 * 60 * 60
    private const val DAY_MS = 24L * 60 * 60 * 1000

    private val MARKS = mapOf(AioEpisodeKind.FILLER to "[Filler]", AioEpisodeKind.MIXED to "[Mixed]")
    private const val RECAP_MARK = "[Recap]"

    private class FillerData(val kinds: Map<Int, Map<Int, AioEpisodeKind>>, val recaps: Map<Int, Set<Int>>, val loadedAt: Long)
    private class DubData(val dates: Map<Int, Map<Int, Long>>, val loadedAt: Long)

    private val lock = Mutex()
    private var fillers: FillerData? = null
    private var dubs: DubData? = null

    suspend fun apply(settings: AioMetadataSettings, meta: JsonObject): JsonObject {
        val wantsFiller = settings.malSkipFiller || settings.malSkipRecap || settings.malMarkEpisodes
        val wantsDates = settings.animeEpisodeDates != AioAnimeEpisodeDates.PROVIDER
        if (!wantsFiller && !wantsDates) return meta
        val videos = meta.arr("videos")?.objects().orEmpty()
        if (videos.isEmpty()) return meta
        return try {
            val resolver = EpisodeResolver(meta)
            if (!resolver.mayBeAnime()) return meta
            val targets = videos.associateWith { resolver.resolve(it) }
            var result = videos
            if (wantsDates) result = applyDates(settings.animeEpisodeDates, result, targets)
            if (wantsFiller) result = applyFiller(settings, result, targets)
            JsonObject(meta + ("videos" to JsonArray(result)))
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            InAppLogger.warn("AIOMetadata", "anime episode projection failed: ${InAppLogger.throwableSummary(error)}")
            meta
        }
    }

    // region Filler

    private suspend fun applyFiller(
        settings: AioMetadataSettings,
        videos: List<JsonObject>,
        targets: Map<JsonObject, AioAnimeEpisode?>,
    ): List<JsonObject> {
        val data = fillerData()
        val skipFiller = settings.malSkipFiller
        val skipMixed = skipFiller && settings.malSkipMixedFiller
        val skipRecap = settings.malSkipRecap
        return videos.mapNotNull { video ->
            val target = targets[video]
            val malId = target?.malId
            val kind: AioEpisodeKind?
            val recap: Boolean
            if (malId != null && data != null && malId in data.kinds) {
                kind = data.kinds[malId]?.get(target.episode)
                recap = data.recaps[malId]?.contains(target.episode) == true
            } else {
                kind = if (video.bool("filler") == true) AioEpisodeKind.FILLER else null
                recap = video.bool("recap") == true
            }
            val flagged = kind == AioEpisodeKind.FILLER || kind == AioEpisodeKind.MIXED || recap
            if (!flagged) return@mapNotNull video
            if ((skipFiller && kind == AioEpisodeKind.FILLER) || (skipMixed && kind == AioEpisodeKind.MIXED) || (skipRecap && recap)) {
                return@mapNotNull null
            }
            val tag = if (recap) RECAP_MARK else MARKS[kind]
            val fields = video.toMutableMap()
            fields["filler"] = JsonPrimitive(kind == AioEpisodeKind.FILLER)
            fields["mixedFiller"] = JsonPrimitive(kind == AioEpisodeKind.MIXED)
            fields["recap"] = JsonPrimitive(recap)
            if (settings.malMarkEpisodes && tag != null) {
                for (field in listOf("title", "name")) {
                    val text = video.str(field) ?: continue
                    if (!text.startsWith(tag)) fields[field] = JsonPrimitive("$tag $text")
                }
            }
            JsonObject(fields)
        }
    }

    private suspend fun fillerData(): FillerData? {
        val now = System.currentTimeMillis()
        lock.withLock { fillers?.takeIf { now - it.loadedAt < FILLER_REFRESH_MS }?.let { return it } }
        val body = AioHttp.getOrNull(FILLER_URL) as? JsonObject ?: return lock.withLock { fillers }
        val kinds = HashMap<Int, Map<Int, AioEpisodeKind>>()
        val recaps = HashMap<Int, Set<Int>>()
        body.obj("shows")?.forEach { (id, value) ->
            val mal = id.toIntOrNull()?.takeIf { it > 0 } ?: return@forEach
            val show = value as? JsonObject ?: return@forEach
            val episodes = HashMap<Int, AioEpisodeKind>()
            mapOf(
                "canon" to AioEpisodeKind.CANON,
                "filler" to AioEpisodeKind.FILLER,
                "mixed" to AioEpisodeKind.MIXED,
                "anime_canon" to AioEpisodeKind.ANIME_CANON,
            ).forEach { (key, kind) -> show.ints(key).forEach { episodes[it] = kind } }
            kinds[mal] = episodes
            recaps[mal] = show.ints("recap").toSet()
        }
        val data = FillerData(kinds, recaps, now)
        lock.withLock { fillers = data }
        return data
    }

    // endregion

    // region Episode dates

    private suspend fun applyDates(
        choice: AioAnimeEpisodeDates,
        videos: List<JsonObject>,
        targets: Map<JsonObject, AioAnimeEpisode?>,
    ): List<JsonObject> {
        val now = System.currentTimeMillis()
        // Older episodes are long out either way.
        val recent = targets.filter { (video, target) ->
            target?.anilistId != null && (releasedMs(video)?.let { it >= now - 365 * DAY_MS } ?: true)
        }
        if (recent.isEmpty()) return videos
        val anilistIds = recent.values.mapNotNull { it?.anilistId }.distinct()
        val dates: Map<Int, Map<Int, Long>> = when (choice) {
            AioAnimeEpisodeDates.EARLIEST -> anilistAiringTimes(anilistIds)
            AioAnimeEpisodeDates.DUB -> dubData()?.dates.orEmpty()
            AioAnimeEpisodeDates.PROVIDER -> return videos
        }
        if (dates.isEmpty()) return videos
        return videos.map { video ->
            val target = recent[video] ?: return@map video
            val scheduled = dates[target.anilistId]?.get(target.episode) ?: return@map video
            val provider = releasedMs(video)
            val chosen = if (choice == AioAnimeEpisodeDates.EARLIEST && provider != null) minOf(provider, scheduled) else scheduled
            if (chosen == provider) return@map video
            val fields = video.toMutableMap()
            fields["released"] = JsonPrimitive(aioIsoInstant(chosen))
            if (video.containsKey("available")) fields["available"] = JsonPrimitive(chosen <= now)
            JsonObject(fields)
        }
    }

    private fun releasedMs(video: JsonObject): Long? {
        val released = video.str("released") ?: return null
        return runCatching { aioParseInstantMillis(if ('T' in released) released else "${released}T00:00:00Z") }.getOrNull()
    }

    private suspend fun anilistAiringTimes(anilistIds: List<Int>): Map<Int, Map<Int, Long>> {
        val ids = anilistIds.filter { it > 0 }.sorted()
        if (ids.isEmpty()) return emptyMap()
        val nowSeconds = (System.currentTimeMillis() / 1000L)
        val query = """
            query (${'$'}ids: [Int], ${'$'}from: Int, ${'$'}to: Int, ${'$'}page: Int) {
              Page(page: ${'$'}page, perPage: 50) {
                pageInfo { hasNextPage }
                airingSchedules(mediaId_in: ${'$'}ids, airingAt_greater: ${'$'}from, airingAt_lesser: ${'$'}to, sort: TIME) {
                  mediaId
                  episode
                  airingAt
                }
              }
            }
        """.trimIndent()
        val dates = HashMap<Int, MutableMap<Int, Long>>()
        for (page in 1..10) {
            val variables = buildJsonObject {
                put("ids", buildJsonArray { ids.forEach { add(JsonPrimitive(it)) } })
                put("from", nowSeconds - YEAR_SECONDS)
                put("to", nowSeconds + YEAR_SECONDS)
                put("page", page)
            }
            val result = AioHttp.anilist(query, variables).obj("data")?.obj("Page") ?: break
            result.objects("airingSchedules").forEach { row ->
                val media = row.int("mediaId") ?: return@forEach
                val episode = row.int("episode") ?: return@forEach
                val at = row.long("airingAt") ?: return@forEach
                dates.getOrPut(media) { HashMap() }[episode] = at * 1000
            }
            if (result.obj("pageInfo")?.bool("hasNextPage") != true) break
        }
        return dates
    }

    private suspend fun dubData(): DubData? {
        val now = System.currentTimeMillis()
        lock.withLock { dubs?.takeIf { now - it.loadedAt < SCHEDULE_REFRESH_MS }?.let { return it } }
        val feed = AioHttp.getOrNull("$SCHEDULE_BASE/raw/dub-episode-feed.json") as? JsonArray
        val schedule = AioHttp.getOrNull("$SCHEDULE_BASE/raw/v2/dub-schedule.json") as? JsonArray
        if (feed == null && schedule == null) return lock.withLock { dubs }
        val dates = HashMap<Int, MutableMap<Int, Long>>()
        fun record(anilistId: Int?, episode: Int?, at: Long?) {
            if (anilistId == null || anilistId <= 0 || episode == null || episode <= 0 || at == null) return
            dates.getOrPut(anilistId) { HashMap() }[episode] = at
        }
        feed?.objects()?.forEach { entry ->
            val aired = entry.obj("episode")
            val at = aired?.str("airedAt")?.let { runCatching { aioParseInstantMillis(it) }.getOrNull() }
            record(entry.int("id"), aired?.int("aired"), at)
        }
        schedule?.objects()?.forEach { entry ->
            entry.obj("airingSchedule")?.objects("nodes")?.forEach { node ->
                if (node.bool("delayed") == true || node.bool("delayedIndefinitely") == true) return@forEach
                record(entry.int("id"), node.int("episode"), node.long("airingAt")?.times(1000))
            }
        }
        val data = DubData(dates, now)
        lock.withLock { dubs = data }
        return data
    }

    // endregion

    /**
     * Finds the MyAnimeList/AniList anime and episode behind each video. Only certain mappings
     * count: a provider season that ARM ties to exactly one anime.
     */
    private class EpisodeResolver(private val meta: JsonObject) {
        private val provider = meta.str("_metaProvider")
        private var seasonMap: Map<Int, JsonObject>? = null
        private val kitsuMappings = HashMap<Int, JsonObject?>()

        suspend fun mayBeAnime(): Boolean = when (provider) {
            "mal", "kitsu" -> true
            else -> seasons().isNotEmpty() || meta.arr("videos")?.objects().orEmpty().any {
                val id = it.str("id").orEmpty()
                id.startsWith("mal:") || id.startsWith("kitsu:")
            }
        }

        suspend fun resolve(video: JsonObject): AioAnimeEpisode? {
            val id = video.str("id").orEmpty()
            val parts = id.split(':')
            if (parts.size == 3 && parts[0] == "mal") {
                val mal = parts[1].toIntOrNull() ?: return null
                val episode = parts[2].toIntOrNull() ?: return null
                return AioAnimeEpisode(mal, anilistForMal(mal), episode)
            }
            if (parts.size == 3 && parts[0] == "kitsu") {
                val kitsu = parts[1].toIntOrNull() ?: return null
                val episode = parts[2].toIntOrNull() ?: return null
                val mapping = kitsuMapping(kitsu)
                return AioAnimeEpisode(mapping?.int("myanimelist"), mapping?.int("anilist"), episode)
                    .takeIf { it.malId != null || it.anilistId != null }
            }
            val season = video.int("season")?.takeIf { it > 0 } ?: return null
            val episode = (video.int("episode") ?: video.int("number"))?.takeIf { it > 0 } ?: return null
            if (provider == "mal" || provider == "kitsu") {
                val mal = meta.int("_malId") ?: meta.int("_kitsuId")?.let { kitsuMapping(it)?.int("myanimelist") }
                val anilist = mal?.let { anilistForMal(it) } ?: meta.int("_kitsuId")?.let { kitsuMapping(it)?.int("anilist") }
                if (mal == null && anilist == null) return null
                return AioAnimeEpisode(mal, anilist, video.int("number") ?: episode)
            }
            val entry = seasons()[season] ?: return null
            return AioAnimeEpisode(entry.int("myanimelist"), entry.int("anilist"), episode)
                .takeIf { it.malId != null || it.anilistId != null }
        }

        private suspend fun anilistForMal(malId: Int): Int? = AioHttp.armIds("myanimelist", malId)?.int("anilist")

        private suspend fun kitsuMapping(kitsuId: Int): JsonObject? =
            kitsuMappings.getOrPut(kitsuId) { AioHttp.armIds("kitsu", kitsuId) }

        /** Provider season number → the one anime ARM maps it to. */
        private suspend fun seasons(): Map<Int, JsonObject> {
            seasonMap?.let { return it }
            val tmdbId = meta.int("moviedb_id") ?: meta.str("moviedb_id")?.toIntOrNull()
            val tvdbId = meta.int("tvdb_id") ?: meta.str("tvdb_id")?.toIntOrNull()
            val imdbId = (meta.str("imdb_id") ?: meta.str("id"))?.takeIf { it.startsWith("tt") }
            val (entries, seasonKey) = when {
                provider == "tmdb" && tmdbId != null -> AioHttp.armReverse("themoviedb", tmdbId.toString()) to "themoviedb-season"
                tvdbId != null -> AioHttp.armReverse("thetvdb", tvdbId.toString()) to "thetvdb-season"
                imdbId != null -> AioHttp.armReverse("imdb", imdbId) to "thetvdb-season"
                else -> emptyList<JsonObject>() to ""
            }
            val map = entries.filter { it.int(seasonKey) != null }
                .groupBy { it.int(seasonKey)!! }
                .filterValues { it.size == 1 }
                .mapValues { it.value.first() }
            seasonMap = map
            return map
        }
    }
}
