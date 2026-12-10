package com.nuvio.shared.usenet

import com.nuvio.shared.data.int
import com.nuvio.shared.data.nonBlank
import com.nuvio.shared.data.obj
import com.nuvio.shared.data.objects
import com.nuvio.shared.data.str
import com.nuvio.shared.data.strings
import com.nuvio.shared.model.AddonStreams
import com.nuvio.shared.model.ProxyHeaders
import com.nuvio.shared.model.Stream
import com.nuvio.shared.model.StreamBehaviorHints
import com.nuvio.shared.model.flattenInSearchOrder
import com.nuvio.shared.tmdb.TmdbService
import com.nuvio.shared.util.currentTimeMillis
import com.nuvio.shared.util.encodeUrlComponent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** A Torznab search's releases, best first; [failures] are messages for the indexers that failed. */
class TorrentSearch(val releases: List<UsenetRelease>, val series: Boolean,
    val seasonEpisodes: Map<Int, Int>?, val failures: List<String>)

/** One update of the built-in search: every non-null [groups] is a complete snapshot of the results so far. */
data class BuiltInUsenetResult(val groups: List<AddonStreams>? = null, val failure: String? = null)

/** The content types the built-in Usenet search covers. */
internal val BUILT_IN_USENET_TYPES = setOf("movie", "series", "tv", "show", "anime")

/** Season and episode from an episode video id (tt123:1:2, tmdb:10:1:2); nulls when it has none. */
internal fun episodeNumbers(videoId: String): Pair<Int?, Int?> {
    val parts = videoId.split(':')
    if (parts.size < if (videoId.startsWith("tmdb:")) 4 else 3) return null to null
    return parts[parts.lastIndex - 1].toIntOrNull() to parts.last().toIntOrNull()
}

/**
 * Searches the profile's Newznab indexers for a movie or episode and lists the releases as the
 * "Built-in Usenet" group (Android's BuiltInUsenetService). Results are named after their resolution
 * and indexer; releases that failed before go last (UNAVAILABLE), ones that played recently are labelled
 * AVAILABLE.
 */
class BuiltInUsenetService internal constructor(
    private val client: NewznabClient,
    private val tmdb: TmdbService,
    private val unplayable: UnplayableReleases,
    private val stats: UsenetSourceStats,
    private val remux: RemuxDb,
    private val deviceSettings: () -> UsenetConfiguration
) {
    private class SeriesLookup(val id: String?, val details: kotlinx.serialization.json.JsonObject?)

    private sealed class Event {
        class Answer(val indexer: UsenetIndexer, val result: Result<List<UsenetRelease>>) : Event()
        object WaitOver : Event()
        object SeasonCounted : Event()
        object RemuxKnown : Event()
        object Done : Event()
    }

    /**
     * [contentId]: the title's own id (an IMDb id lets anime catalog episodes be searched with the
     * title's numbering). [runtimeMinutes] gives each result's bitrate. [catalogTitle] and
     * [catalogYear] are the catalog's, for title searches when TMDB has no title.
     */
    fun search(config: UsenetSourceConfiguration, type: String, videoId: String, season: Int?, episode: Int?,
        contentId: String? = null, runtimeMinutes: Int? = null, catalogTitle: String? = null,
        catalogYear: Int? = null): Flow<BuiltInUsenetResult> = channelFlow {
        if (!config.ready || type.lowercase() !in BUILT_IN_USENET_TYPES) return@channelFlow
        val series = type.lowercase() != "movie"
        val kind = if (series) ContentKind.SHOW else ContentKind.MOVIE
        val (idSeason, idEpisode) = episodeNumbers(videoId)
        var baseImdb = videoId.substringBefore(':').takeIf { it.matches(Regex("tt\\d+")) }
        val baseTmdb = videoId.takeIf { it.startsWith("tmdb:") }?.removePrefix("tmdb:")?.substringBefore(':')?.takeIf { it.toIntOrNull() != null }
        // An anime catalog's id (kitsu:…): indexers know the title's IMDb id, with the player's numbering.
        var searched: Pair<Int, Int>? = null
        if (baseImdb == null && baseTmdb == null) {
            baseImdb = contentId?.trim()?.substringBefore(':')?.takeIf { it.matches(Regex("tt\\d+")) } ?: return@channelFlow
            if (series) searched = (season ?: return@channelFlow) to (episode ?: return@channelFlow)
        }
        val resolvedSeason = searched?.first ?: season ?: idSeason
        val resolvedEpisode = searched?.second ?: episode ?: idEpisode
        if (series && (resolvedSeason == null || resolvedSeason < 0 || resolvedEpisode == null || resolvedEpisode < 1)) return@channelFlow
        val request = UsenetSearchRequest(baseImdb, baseTmdb, season = resolvedSeason, episode = resolvedEpisode, series = series)

        val seriesLookup = if (!series) null else async {
            val id = try { request.tmdbId ?: baseImdb?.let { tmdb.findByImdb(it, true)?.toString() } }
                catch (e: CancellationException) { throw e } catch (_: Exception) { return@async null }
            val details = try { id?.let { tmdb.raw("tv/$it?append_to_response=external_ids") } }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            SeriesLookup(id, details)
        }
        val needsOriginal = config.rules(UsenetCriterion.AUDIO_LANGUAGE).needsOriginal(UsenetCriterion.AUDIO_LANGUAGE in config.effectivePriority) ||
            config.rules(UsenetCriterion.SUBTITLE_LANGUAGE).needsOriginal(UsenetCriterion.SUBTITLE_LANGUAGE in config.effectivePriority)
        val metadata = async {
            try { metadata(request, seriesLookup?.await(), series) }
            catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        }
        // A title search uses TMDB's title, else the catalog's. Shared by indexers, retries included.
        val titleMetadata = async(start = CoroutineStart.LAZY) {
            val details = metadata.await()
            if (!details?.title.isNullOrBlank()) return@async details
            val title = catalogTitle?.takeIf { it.isNotBlank() } ?: return@async null
            (details ?: request).copy(title = title, year = details?.year ?: catalogYear)
        }
        var seriesFacts: UsenetSearchRequest? = null
        val releases = mutableListOf<UsenetRelease>()
        val events = Channel<Event>(Channel.UNLIMITED)
        // What RemuxDB probed of this title's releases, asked for alongside the indexers. The list
        // never waits for it; it is arranged again when it comes, its releases told by their files.
        var remuxVersions: List<RemuxDbVersion>? = null
        val remuxSettings = deviceSettings()
        val remuxLookup = if (!remuxSettings.remuxDb) null else request.imdbId?.let { imdb ->
            launch {
                remuxVersions = try {
                    remux.versions(remuxSettings.remuxDbUrl, imdb, resolvedSeason.takeIf { series }, resolvedEpisode.takeIf { series })
                } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
                events.send(Event.RemuxKnown)
            }
        }
        val remuxMatched = HashMap<String, UsenetRelease>()
        fun remuxKnown() = remuxVersions?.isNotEmpty() == true
        // The releases, each with its file's probe when RemuxDB has one.
        fun current(): List<UsenetRelease> {
            val versions = remuxVersions?.takeIf { it.isNotEmpty() } ?: return releases
            return releases.map { release ->
                remuxMatched.getOrPut(release.indexerId + "|" + release.nzbUrl) {
                    RemuxDb.match(versions, release.nzbUrl)?.let { release.withRemuxDb(it.probe) } ?: release
                }
            }
        }
        val servers = config.servers()
        var seasonEpisodes: Map<Int, Int>? = null
        var seasonLookup: Job? = null
        fun startSeasonLookup() {
            if (seasonLookup != null || seriesLookup == null) return
            seasonLookup = launch {
                val counts = withTimeoutOrNull(SEASON_LOOKUP_TIMEOUT_MS) {
                    seriesLookup.await()?.details?.objects("seasons")?.mapNotNull {
                        val number = it.int("season_number") ?: return@mapNotNull null
                        it.int("episode_count")?.takeIf { c -> c > 0 }?.let { c -> number to c }
                    }?.toMap()?.takeIf { it.isNotEmpty() }
                }
                seasonEpisodes = counts
                events.send(Event.SeasonCounted)
            }
        }
        if (series) launch { seriesFacts = withTimeoutOrNull(ID_CHECK_WAIT_MS) { metadata.await() } }

        fun ofSeries(found: List<UsenetRelease>): List<UsenetRelease> = seriesFacts?.let {
            NewznabProtocol.withoutNamesakeReleases(it, NewznabProtocol.seriesResultsOf(it, found))
        } ?: found
        fun posted(release: UsenetRelease) = release.publishedAt.takeIf { it > 0 }

        class Outcome(val failed: Boolean, val played: Boolean, val sibling: SiblingOutcome?)
        fun outcomes(): Map<String, Outcome> = releases.associate {
            val known = unplayable.outcome(it.nzbUrl, it.title, it.size, servers, posted(it))
            it.nzbUrl to Outcome(known.failed, known.played, unplayable.sibling(it.title, servers, posted(it)))
        }
        fun arranged(outcomes: Map<String, Outcome>): List<UsenetRelease> {
            val ranks = outcomes.mapValues { (_, o) -> outcomeRank(o.failed || o.sibling?.blank == true, o.played, config.availableFirst) }
            val matches = ofSeries(current())
            // Search mode Both finds a release by ID and by title: one copy per indexer.
            val listed = if (config.hideDuplicates || config.indexers.none { it.searchMode == UsenetSearchMode.BOTH }) matches
                else matches.groupBy { it.indexerId }.flatMap { (id, copies) ->
                    if (config.indexers.any { it.id == id && it.searchMode == UsenetSearchMode.BOTH })
                        NewznabProtocol.withoutDuplicates(copies, config, seasonEpisodes = seasonEpisodes)
                    else copies
                }
            val unique = if (config.hideDuplicates) NewznabProtocol.withoutDuplicates(listed, config, seasonEpisodes = seasonEpisodes) else listed
            return NewznabProtocol.arrange(unique, config, seasonEpisodes = seasonEpisodes) { ranks[it.nzbUrl] ?: 1 }
        }
        suspend fun show() {
            val outcomes = outcomes()
            val arranged = arranged(outcomes)
            if (arranged.isEmpty()) return
            // Grouped by each result's label (one group per indexer by default, or one custom name).
            val groups = arranged.mapIndexed { rank, release ->
                val o = outcomes.getValue(release.nzbUrl)
                release.toStream(config, series, o.failed, o.played, pack = series && release.packSeasons.isNotEmpty(),
                    seasonEpisodes = seasonEpisodes, sibling = o.sibling, searched = searched, runtimeMinutes = runtimeMinutes, rank = rank)
            }.groupBy { it.addonGroupName }.map { (name, streams) -> AddonStreams(name, null, streams) }
            send(BuiltInUsenetResult(groups = groups))
        }

        val enabled = config.indexers.filter { it.enabled }
        val tiers = if (config.indexerFallback) enabled.groupBy { it.priority }.toList().sortedBy { it.first }.map { it.second } else listOf(enabled)
        for ((tierIndex, tier) in tiers.withIndex()) {
            val jobs = tier.map { indexer ->
                launch {
                    val result = try {
                        val caps = client.capabilities(indexer)
                        val seriesCheck: suspend (List<UsenetRelease>) -> List<UsenetRelease> = { found ->
                            val facts = titleMetadata.takeIf { it.isCompleted }?.await() ?: seriesFacts
                                ?: metadata.takeIf { it.isCompleted }?.await()
                            if (found.isEmpty() || facts == null) found else NewznabProtocol.seriesResultsOf(facts, found)
                        }
                        val found = searchIndexer(indexer, request, caps, config.indexerResults(indexer), metadata, titleMetadata, seriesCheck)
                        val original = if (needsOriginal) metadata.await()?.originalLanguage else null
                        Result.success(if (original == null) found else found.map { it.copy(originalLanguage = original) })
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Result.failure(e) }
                    countSearch(indexer, kind, result)
                    events.send(Event.Answer(indexer, result))
                }
            }
            val done = launch { jobs.joinAll(); events.send(Event.Done) }
            var waiting = !config.progressiveResults
            val waitJob = if (waiting) launch { delay(COMPLETE_RESULTS_WAIT_MS); events.send(Event.WaitOver) } else null
            var finished = false
            while (!finished) {
                when (val event = events.receive()) {
                    is Event.WaitOver -> if (waiting) { waiting = false; show() }
                    is Event.SeasonCounted -> if (!waiting && seasonEpisodes != null) show()
                    is Event.RemuxKnown -> if (!waiting && remuxKnown() && releases.isNotEmpty()) show()
                    is Event.Done -> finished = true
                    is Event.Answer -> {
                        val failure = event.result.exceptionOrNull()
                        if (failure != null) {
                            val cooldown = failure as? IndexerCooldownException
                            send(BuiltInUsenetResult(failure = if (cooldown != null)
                                "${event.indexer.name}: indexer limit reached, paused for ${((cooldown.until - currentTimeMillis()) / 60_000).coerceAtLeast(1)} min."
                            else "${event.indexer.name}: indexer search failed. Check the API URL, key and limits."))
                        } else {
                            releases += event.result.getOrThrow().map { it.copy(indexerId = event.indexer.id, indexerName = event.indexer.name) }
                            if (releases.any { it.packSeasons.isNotEmpty() }) startSeasonLookup()
                            if (!waiting) show()
                        }
                    }
                }
            }
            done.join()
            waitJob?.cancel()
            if (waiting) show()
            // The list never waits for the episode counts; it is arranged again when they come.
            seasonLookup?.let { lookup ->
                if (lookup.isActive) { lookup.join(); if (seasonEpisodes != null) show() }
            }
            seriesFacts?.let { if (ofSeries(releases).size != releases.size) show() }
            // And RemuxDB's probes, within their two seconds.
            remuxLookup?.let { lookup ->
                if (lookup.isActive) { lookup.join(); if (remuxKnown() && releases.isNotEmpty()) show() }
            }
            if (tierIndex == tiers.lastIndex || arranged(outcomes()).isNotEmpty()) break
        }
        metadata.cancel()
        titleMetadata.cancel()
        seriesLookup?.cancel()
        remuxLookup?.cancel()
        events.close()
    }

    /**
     * Searches [config]'s Torznab indexers, all at once, the way Usenet indexers are searched: by ID,
     * then by title, with the same title, year and episode checks. Releases are arranged by the
     * Usenet filters and ranking, unlimited: which of them the debrid service has cached decides
     * which are listed. Null when Torznab is off or [videoId] names nothing to search for.
     */
    suspend fun torrentReleases(config: UsenetSourceConfiguration, type: String, videoId: String, season: Int?,
        episode: Int?, contentId: String? = null, catalogTitle: String? = null, catalogYear: Int? = null): TorrentSearch? {
        val torznab = config.torznab
        if (!torznab.ready || type.lowercase() !in BUILT_IN_USENET_TYPES) return null
        val series = type.lowercase() != "movie"
        val (idSeason, idEpisode) = episodeNumbers(videoId)
        var baseImdb = videoId.substringBefore(':').takeIf { it.matches(Regex("tt\\d+")) }
        val baseTmdb = videoId.takeIf { it.startsWith("tmdb:") }?.removePrefix("tmdb:")?.substringBefore(':')?.takeIf { it.toIntOrNull() != null }
        var searched: Pair<Int, Int>? = null
        if (baseImdb == null && baseTmdb == null) {
            baseImdb = contentId?.trim()?.substringBefore(':')?.takeIf { it.matches(Regex("tt\\d+")) } ?: return null
            if (series) searched = (season ?: return null) to (episode ?: return null)
        }
        val resolvedSeason = searched?.first ?: season ?: idSeason
        val resolvedEpisode = searched?.second ?: episode ?: idEpisode
        if (series && (resolvedSeason == null || resolvedSeason < 0 || resolvedEpisode == null || resolvedEpisode < 1)) return null
        val request = UsenetSearchRequest(baseImdb, baseTmdb, season = resolvedSeason, episode = resolvedEpisode, series = series)
        val arrangeConfig = config.copy(indexers = torznab.indexers, maxResults = UsenetSourceConfiguration.UNLIMITED_RESULTS,
            hideDuplicates = false, indexerFallback = false, enabled = true)
        return coroutineScope {
            val seriesLookup = if (!series) null else async {
                val id = try { request.tmdbId ?: baseImdb?.let { tmdb.findByImdb(it, true)?.toString() } }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { return@async null }
                val details = try { id?.let { tmdb.raw("tv/$it?append_to_response=external_ids") } }
                    catch (e: CancellationException) { throw e } catch (_: Exception) { null }
                SeriesLookup(id, details)
            }
            val metadata = async {
                try { metadata(request, seriesLookup?.await(), series) }
                catch (e: CancellationException) { throw e } catch (_: Exception) { null }
            }
            val titleMetadata = async(start = CoroutineStart.LAZY) {
                val details = metadata.await()
                if (!details?.title.isNullOrBlank()) return@async details
                val title = catalogTitle?.takeIf { it.isNotBlank() } ?: return@async null
                (details ?: request).copy(title = title, year = details?.year ?: catalogYear)
            }
            val answers = torznab.indexers.filter { it.enabled }.map { indexer ->
                async {
                    indexer to try {
                        val caps = client.capabilities(indexer)
                        val seriesCheck: suspend (List<UsenetRelease>) -> List<UsenetRelease> = { found ->
                            val facts = titleMetadata.takeIf { it.isCompleted }?.await() ?: metadata.takeIf { it.isCompleted }?.await()
                            if (found.isEmpty() || facts == null) found else NewznabProtocol.seriesResultsOf(facts, found)
                        }
                        Result.success(searchIndexer(indexer, request, caps, arrangeConfig.indexerResults(indexer),
                            metadata, titleMetadata, seriesCheck))
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) { Result.failure(e) }
                }
            }.awaitAll()
            // Never display raw exception messages: network and parser errors can contain keys.
            val failures = answers.mapNotNull { (indexer, result) ->
                val error = result.exceptionOrNull() ?: return@mapNotNull null
                val cooldown = error as? IndexerCooldownException
                if (cooldown != null) "${indexer.name}: indexer limit reached, paused for ${((cooldown.until - currentTimeMillis()) / 60_000).coerceAtLeast(1)} min."
                else "${indexer.name}: indexer search failed. Check the API URL, key and limits."
            }
            val found = answers.flatMap { (indexer, result) ->
                result.getOrNull().orEmpty().map { it.copy(indexerId = indexer.id, indexerName = indexer.name) }
            }
            val facts = if (series && found.isNotEmpty()) withTimeoutOrNull(ID_CHECK_WAIT_MS) { metadata.await() } else null
            val matched = facts?.let { NewznabProtocol.withoutNamesakeReleases(it, NewznabProtocol.seriesResultsOf(it, found)) } ?: found
            val seasonEpisodes = if (!series || matched.none { it.packSeasons.isNotEmpty() }) null
                else withTimeoutOrNull(SEASON_LOOKUP_TIMEOUT_MS) {
                    seriesLookup?.await()?.details?.objects("seasons")?.mapNotNull {
                        val number = it.int("season_number") ?: return@mapNotNull null
                        it.int("episode_count")?.takeIf { c -> c > 0 }?.let { c -> number to c }
                    }?.toMap()?.takeIf { it.isNotEmpty() }
                }
            titleMetadata.cancel()
            metadata.cancel()
            seriesLookup?.cancel()
            TorrentSearch(NewznabProtocol.arrange(matched, arrangeConfig, seasonEpisodes = seasonEpisodes),
                series, seasonEpisodes, failures)
        }
    }

    /** A Torznab [release] as a torrent stream, which the connected debrid service plays. */
    fun torrentStream(release: UsenetRelease, config: UsenetSourceConfiguration, search: TorrentSearch): Stream? {
        val hash = release.infoHash ?: return null
        val pack = search.series && release.packSeasons.isNotEmpty()
        val episodeShare = release.episodeSize(search.seasonEpisodes).takeIf { pack && it != release.size }
        val sizeLabel = if (release.size <= 0) null else when {
            !pack -> formatGb(release.size)
            episodeShare != null -> "${formatGb(release.size)} whole pack (~${formatGb(episodeShare)} per episode)"
            else -> "${formatGb(release.size)} (whole pack)"
        }
        val facts = release.facts
        val labels = release.labels
        val pixels = facts.resolution.takeIf { it > 0 } ?: release.resolution
        val resolutionLabel = when { pixels >= 2160 -> "4K"; pixels > 0 -> "${pixels}p"; else -> null }
        val video = listOfNotNull(resolutionLabel, labels.service, UsenetReleaseLabels.quality(facts.quality))
            .joinToString(" ").ifEmpty { null }
        val name = listOfNotNull(video, UsenetReleaseLabels.visual(facts.visual), UsenetReleaseLabels.codec(facts.codec))
            .joinToString(" • ").ifEmpty { "Torrent" }
        val details = listOfNotNull(labels.audio, UsenetReleaseLabels.languages(labels.languages), sizeLabel,
            release.seeders?.let { "\uD83D\uDC64 $it" }, release.indexerName.takeIf { it.isNotBlank() },
            labels.group.takeIf { !config.showReleaseNames }).joinToString(" • ")
        val description = listOfNotNull(release.title.takeIf { config.showReleaseNames }, details.ifEmpty { null }).joinToString("\n")
        return Stream(name = name, title = release.title, description = description,
            url = null, ytId = null, infoHash = hash, fileIdx = null, externalUrl = null,
            behaviorHints = hints(bingeGroup(release.title, search.series), (episodeShare ?: release.size).takeIf { it > 0 }),
            addonName = TorznabConfiguration.GROUP_NAME, addonLogo = null,
            sources = TorznabProtocol.magnetTrackers(release.magnetUri).map { "tracker:$it" }.ifEmpty { null },
            publishedAt = release.publishedAt.takeIf { it > 0 },
            badges = listOfNotNull(SEASON_PACK_LABEL.takeIf { pack }))
    }

    private fun countSearch(indexer: UsenetIndexer, kind: ContentKind, result: Result<List<UsenetRelease>>) {
        result.onSuccess { found ->
            stats.indexerSearch(indexer.id, kind, SearchOutcome.ANSWERED, found.size)
            stats.remember(found.map { it.nzbUrl }, indexer.id)
        }.onFailure {
            stats.indexerSearch(indexer.id, kind, if (it is IndexerCooldownException) SearchOutcome.PAUSED else SearchOutcome.FAILED)
        }
    }

    /**
     * One indexer's search in its [UsenetIndexer.searchMode]: Automatic searches by ID and asks by
     * title when that finds nothing; Forced query always searches by title; Both adds the title
     * search's matches to the ID search's.
     */
    private suspend fun searchIndexer(indexer: UsenetIndexer, request: UsenetSearchRequest, caps: NewznabCapabilities,
        limit: Int, metadata: Deferred<UsenetSearchRequest?>, titleMetadata: Deferred<UsenetSearchRequest?>,
        seriesCheck: suspend (List<UsenetRelease>) -> List<UsenetRelease>): List<UsenetRelease> {
        val mode = indexer.searchMode
        fun supportsId(candidate: UsenetSearchRequest) =
            NewznabProtocol.searchUrl(indexer, candidate, caps)?.let(NewznabProtocol::isIdSearch) == true
        val idRequest = when {
            mode == UsenetSearchMode.FORCED_QUERY -> null
            supportsId(request) -> request
            else -> metadata.await()?.takeIf(::supportsId)
        }
        val check = seriesCheck.takeIf { request.series }
        suspend fun retry() = askAgain(indexer, idRequest != null, caps, limit, check) { titleMetadata.await() }.orEmpty()
        val found = try {
            val releases = if (idRequest != null) client.search(indexer, idRequest, caps, limit)
                else searchByTitle(indexer, titleMetadata.await() ?: error("Metadata unavailable"), caps, limit)
            when {
                check != null -> check(releases)
                idRequest != null -> confirmed(releases) { metadata.await() }
                else -> releases
            }
        } catch (e: CancellationException) { throw e }
        catch (e: IndexerCooldownException) { throw e }
        catch (e: NewznabAuthException) { throw e }
        catch (e: Exception) {
            if (mode != UsenetSearchMode.BOTH || idRequest == null) throw e
            return retry().ifEmpty { throw e }
        }
        if (found.isEmpty()) return retry()
        if (mode != UsenetSearchMode.BOTH || idRequest == null) return found
        return try { found + retry() }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { found }
    }

    /** A title search, with the indexer's ID-conflict and ambiguous-title checks. */
    private suspend fun searchByTitle(indexer: UsenetIndexer, metadata: UsenetSearchRequest,
        caps: NewznabCapabilities, limit: Int): List<UsenetRelease> {
        val query = metadata.copy(imdbId = null, tmdbId = null, tvdbId = null)
        if (NewznabProtocol.searchUrl(indexer, query, caps) == null) return emptyList()
        val found = client.search(indexer, query, caps, limit)
        return NewznabProtocol.filterQueryResults(metadata, found, indexer.rejectConflictingIds, indexer.strictTitleMatching)
    }

    /** By title (when [searchedById]), then by the original title; each only when the ones before found nothing. */
    private suspend fun askAgain(indexer: UsenetIndexer, searchedById: Boolean, caps: NewznabCapabilities,
        results: Int, check: (suspend (List<UsenetRelease>) -> List<UsenetRelease>)?,
        metadata: suspend () -> UsenetSearchRequest?): List<UsenetRelease>? {
        val byTitle = metadata() ?: return null
        val attempts = listOfNotNull(
            byTitle.takeIf { searchedById },
            byTitle.originalTitle?.takeIf { NewznabProtocol.hasLatinLetter(it) }?.let { byTitle.copy(title = it, originalTitle = byTitle.title) }
        )
        for (attempt in attempts) {
            val found = try { searchByTitle(indexer, attempt, caps, results).let { check?.invoke(it) ?: it } }
            catch (e: CancellationException) { throw e }
            catch (e: IndexerCooldownException) { throw e }
            catch (_: Exception) { continue }
            if (found.isNotEmpty()) return found
        }
        return null
    }

    private suspend fun confirmed(releases: List<UsenetRelease>, metadata: suspend () -> UsenetSearchRequest?): List<UsenetRelease> {
        if (releases.isEmpty()) return releases
        val movie = withTimeoutOrNull(ID_CHECK_WAIT_MS) { metadata() } ?: return releases
        return NewznabProtocol.idResultsOf(movie, releases)
    }

    private suspend fun metadata(request: UsenetSearchRequest, lookup: SeriesLookup?, series: Boolean): UsenetSearchRequest = coroutineScope {
        if (series && lookup == null) error("TMDB id unavailable")
        val id = if (series) lookup?.id else request.tmdbId ?: request.imdbId?.let { tmdb.findByImdb(it, false)?.toString() }
        val movie = if (series) null else id?.let { tmdb.raw("movie/$it?append_to_response=alternative_titles,translations,external_ids") }
        val details = lookup?.details
        val imdb = request.imdbId ?: movie?.obj("external_ids")?.nonBlank("imdb_id") ?: movie?.nonBlank("imdb_id")
            ?: details?.obj("external_ids")?.nonBlank("imdb_id")
        val title = movie?.nonBlank("title") ?: details?.nonBlank("name")
        val namesakes = if (!series || title == null) null else async {
            runCatching {
                tmdb.raw("search/tv?query=${encodeUrlComponent(title)}")?.objects("results")?.filter {
                    it.int("id")?.toString() != id && (NewznabProtocol.sameName(it.str("name"), title) || NewznabProtocol.sameName(it.str("original_name"), title))
                }?.map { UsenetNamesake(it.str("first_air_date")?.take(4)?.toIntOrNull(), it.strings("origin_country").toSet(), it.int("vote_count") ?: 0) }
            }.getOrNull()
        }
        val tvdb = details?.obj("external_ids")?.int("tvdb_id")?.toString()
        val original = (movie?.nonBlank("original_title") ?: details?.nonBlank("original_name"))
            ?.takeIf { it.isNotBlank() && !it.equals(title, ignoreCase = true) }
        val others = movie?.let { m ->
            val alternative = m.obj("alternative_titles")?.objects("titles") ?: return@let null
            val translated = m.obj("translations")?.objects("translations") ?: return@let null
            (alternative.mapNotNull { it.nonBlank("title") } + translated.mapNotNull { it.obj("data")?.nonBlank("title") }).distinct()
        }
        fun yearOf(date: String?) = date?.take(4)?.toIntOrNull()
        request.copy(imdbId = imdb, tmdbId = id, tvdbId = tvdb, title = title, originalTitle = original, otherTitles = others,
            originalLanguage = (movie?.str("original_language") ?: details?.str("original_language"))?.takeIf { it.isNotBlank() },
            year = yearOf(movie?.str("release_date") ?: details?.str("first_air_date")),
            seasonYear = yearOf(details?.objects("seasons")?.firstOrNull { it.int("season_number") == request.season }?.str("air_date")),
            lastYear = yearOf(details?.str("last_air_date")), countries = details?.strings("origin_country").orEmpty().toSet(),
            namesakes = namesakes?.await(), votes = details?.int("vote_count"))
    }

    private fun UsenetRelease.toStream(config: UsenetSourceConfiguration, series: Boolean, failed: Boolean, played: Boolean,
        pack: Boolean, seasonEpisodes: Map<Int, Int>?, sibling: SiblingOutcome?, searched: Pair<Int, Int>?, runtimeMinutes: Int?,
        rank: Int): Stream {
        fun gb(bytes: Long) = formatGb(bytes)
        val episodeShare = episodeSize(seasonEpisodes).takeIf { pack && it != size }
        val oneSeason = packSeasons.size == 1
        val sizeLabel = if (size <= 0) null else when {
            !pack -> gb(size)
            episodeShare != null && oneSeason -> "${gb(size)} whole season (~${gb(episodeShare)} per episode)"
            episodeShare != null -> "${gb(size)} whole pack (~${gb(episodeShare)} per episode)"
            oneSeason -> "${gb(size)} (whole season)"
            else -> "${gb(size)} (whole pack)"
        }
        val age = if (publishedAt > 0) "${((currentTimeMillis() - publishedAt) / 86400000).coerceAtLeast(0)}d" else null
        val bitrate = (if (pack) episodeShare else size)?.takeIf { it > 0 }?.let { bytes ->
            val minutes = runtimeMinutes?.takeIf { it > 0 } ?: return@let null
            val mbps = bytes * 8.0 / (minutes * 60) / 1_000_000
            if (mbps < 0.1 || mbps > 150.0) null
            else (if (pack) "~" else "") + (if (mbps < 10) "${(mbps * 10).toLong() / 10.0}" else "${mbps.toLong()}") + " Mbps"
        }
        val pixels = facts.resolution.takeIf { it > 0 } ?: resolution
        val resolutionLabel = when { pixels >= 2160 -> "4K"; pixels > 0 -> "${pixels}p"; else -> null }
        val video = listOfNotNull(resolutionLabel, labels.service, UsenetReleaseLabels.quality(facts.quality)).joinToString(" ").ifEmpty { null }
        val name = listOfNotNull(video, UsenetReleaseLabels.visual(facts.visual), UsenetReleaseLabels.codec(facts.codec))
            .joinToString(" • ").ifEmpty { "Usenet" }
        val details = listOfNotNull(labels.audio, UsenetReleaseLabels.languages(labels.languages), sizeLabel, bitrate, age,
            indexerName.takeIf { it.isNotBlank() }, labels.group.takeIf { !config.showReleaseNames }).joinToString(" • ")
        var description = listOfNotNull(title.takeIf { config.showReleaseNames }, details.ifEmpty { null }).joinToString("\n")
        var shownName = name
        if (config.customFormat) {
            val visual = UsenetReleaseLabels.visual(facts.visual)
            val values = linkedMapOf<String, Any?>(
                "stream.title" to title,
                "stream.filename" to title,
                "stream.resolution" to resolutionLabel,
                "stream.quality" to UsenetReleaseLabels.quality(facts.quality),
                "stream.service" to labels.service,
                "stream.network" to labels.service,
                "stream.visual" to visual,
                "stream.visualTags" to visual?.split(' ').orEmpty(),
                "stream.encode" to UsenetReleaseLabels.codec(facts.codec),
                // Quality tiers come from Android's ranking profiles, which tvOS doesn't have.
                "stream.tier" to null,
                "stream.audio" to labels.audio,
                "stream.audioTags" to listOfNotNull(labels.audio),
                "stream.languages" to labels.languages,
                "stream.size" to (episodeShare ?: size).takeIf { it > 0 }?.let(::TemplateBytes),
                "stream.packSize" to size.takeIf { pack && it > 0 }?.let(::TemplateBytes),
                "stream.sizeLabel" to (if (size <= 0) null else sizeLabel ?: gb(size)),
                "stream.bitrate" to bitrate,
                "stream.age" to age,
                "stream.ageDays" to publishedAt.takeIf { it > 0 }
                    ?.let { ((currentTimeMillis() - it) / 86400000).coerceAtLeast(0) },
                "stream.indexer" to indexerName.takeIf { it.isNotBlank() },
                "stream.releaseGroup" to labels.group,
                "stream.seasonPack" to pack,
                "stream.available" to (played && !failed),
                "stream.unavailable" to failed,
                "stream.type" to "Usenet",
                "service.name" to "Usenet",
                "service.shortName" to "NZB",
                "addon.name" to GROUP_NAME,
                "default.name" to name,
                "default.description" to description,
            )
            UsenetStreamFormat.name(config.nameTemplate, values)?.let { shownName = it }
            UsenetStreamFormat.description(config.descriptionTemplate, values)?.let { description = it }
        }
        return Stream(name = shownName, title = title,
            description = description,
            url = null, ytId = null, infoHash = null, fileIdx = null, externalUrl = null,
            behaviorHints = hints(bingeGroup(title, series), (episodeShare ?: size).takeIf { it > 0 },
                config.indexers.firstOrNull { it.id == indexerId }?.downloadUserAgent),
            addonName = formatUsenetAddonName(config.addonNameFormat, indexerName, indexerMetadata), addonLogo = null,
            remuxDb = remuxDb, nzbUrl = nzbUrl, servers = config.servers(), publishedAt = publishedAt.takeIf { it > 0 },
            usenetSeason = searched?.first, usenetEpisode = searched?.second,
            badges = listOfNotNull(
                UNAVAILABLE_LABEL.takeIf { failed },
                AVAILABLE_LABEL.takeIf { played && !failed },
                sibling?.takeIf { !failed && !played }?.let(::siblingLabel),
                SEASON_PACK_LABEL.takeIf { pack },
                blurayLabel),
            builtInUsenetRank = rank,
            addonGroupNameOverride = config.customAddonName.trim().takeIf { it.isNotEmpty() })
    }

    companion object {
        const val GROUP_NAME = "Built-in Usenet"
        const val UNAVAILABLE_LABEL = "UNAVAILABLE"
        const val AVAILABLE_LABEL = "AVAILABLE"
        const val SEASON_PACK_LABEL = "SEASON PACK"
        private val SIBLING_LABEL = Regex("E(\\d+) (FAILED|PLAYED)")
        private const val SEASON_LOOKUP_TIMEOUT_MS = 3_000L
        private const val ID_CHECK_WAIT_MS = 3_000L
        const val COMPLETE_RESULTS_WAIT_MS = 5_000L

        internal fun formatGb(bytes: Long): String {
            val hundredths = (bytes * 100.0 / (1024.0 * 1024 * 1024) + 0.5).toLong()
            return "${hundredths / 100}.${(hundredths % 100).toString().padStart(2, '0')} GB"
        }

        fun siblingLabel(outcome: SiblingOutcome): String =
            "E${outcome.episode.toString().padStart(2, '0')} ${if (outcome.failed) "FAILED" else "PLAYED"}"

        /** One upload's episodes share a binge group, so the next episode plays from the same upload. */
        fun bingeGroup(title: String?, series: Boolean = true): String? {
            val name = title?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
            if (!series) return "$GROUP_NAME|$name"
            val upload = NewznabProtocol.episodeTemplate(name)?.first
                ?: name.takeIf { NewznabProtocol.packSeasons(it).isNotEmpty() } ?: return null
            return "$GROUP_NAME|$upload"
        }

        /**
         * [downloadAgent] is the listing indexer's own NZB download User-Agent. It travels like an
         * add-on's request header, so the engine downloads the NZB with it instead of the global one.
         */
        internal fun hints(bingeGroup: String?, size: Long?, downloadAgent: String? = null): StreamBehaviorHints? {
            val headers = downloadAgent?.trim()?.takeIf { it.isNotEmpty() }
                ?.let { ProxyHeaders(request = mapOf(USER_AGENT to it), response = null) }
            return if (bingeGroup == null && size == null && headers == null) null
            else StreamBehaviorHints(null, bingeGroup, headers, videoSize = size)
        }

        private fun outcomeRank(failed: Boolean, available: Boolean, availableFirst: Boolean) = when {
            failed -> 2
            available && availableFirst -> 0
            else -> 1
        }

        /**
         * Labels and orders the shown built-in results again after a release's outcome changed:
         * across their indexer groups, as a fresh search would.
         */
        fun arrangeOutcomes(groups: List<AddonStreams>, unplayable: UnplayableReleases, availableFirst: Boolean): List<AddonStreams> {
            val usenet = groups.flattenInSearchOrder().filter { it.builtInUsenetRank != null }
            if (usenet.isEmpty()) return groups
            val ranked = usenet.map { stream ->
                val failed = unplayable.contains(stream)
                val good = !failed && unplayable.played(stream)
                val other = if (failed || good) null else unplayable.sibling(stream)
                val others = stream.badges.filterNot { it == UNAVAILABLE_LABEL || it == AVAILABLE_LABEL || SIBLING_LABEL.matches(it) }
                val badges = when {
                    failed -> listOf(UNAVAILABLE_LABEL) + others
                    good -> listOf(AVAILABLE_LABEL) + others
                    other != null -> listOf(siblingLabel(other)) + others
                    else -> others
                }
                (if (badges == stream.badges) stream else stream.copy(badges = badges)) to
                    outcomeRank(failed || other?.blank == true, good, availableFirst)
            }.sortedBy { it.second }.mapIndexed { rank, (stream, _) -> stream.copy(builtInUsenetRank = rank) }
                .groupBy { it.addonGroupName }
            return groups.map { group ->
                val replacements = ranked[group.addonName]?.iterator() ?: return@map group
                group.copy(streams = group.streams.map { if (it.builtInUsenetRank != null && replacements.hasNext()) replacements.next() else it })
            }
        }

    }
}
