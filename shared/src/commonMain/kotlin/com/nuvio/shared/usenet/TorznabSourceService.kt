package com.nuvio.shared.usenet

import com.nuvio.shared.model.AddonStreams
import com.nuvio.shared.model.Stream
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** The streams a Torznab search lists, and messages for the indexers that failed. */
data class TorznabSearchResult(val streams: List<Stream>, val failures: List<String>)

/**
 * Torznab sources (Android's TorznabSourceService): torrents from Jackett, Prowlarr or any Torznab
 * indexer, played through the connected debrid service. Each release becomes a torrent stream that
 * the debrid service is asked about in one batch; uncached ones are hidden unless the user chose to
 * see them. Playing one goes the way any add-on's torrent does.
 */
class TorznabSourceService internal constructor(
    private val search: BuiltInUsenetService,
    private val client: NewznabClient
) {
    /**
     * Null when Torznab is off or has no enabled indexer. [cacheCheck] marks streams with their
     * debrid cache state (left unmarked when the service could not say).
     */
    suspend fun search(config: UsenetSourceConfiguration, type: String, videoId: String, season: Int?, episode: Int?,
        contentId: String?, catalogTitle: String?, catalogYear: Int?,
        cacheCheck: suspend (List<AddonStreams>) -> List<AddonStreams>): TorznabSearchResult? {
        val torznab = config.torznab
        if (!torznab.ready) return null
        val found = search.torrentReleases(config, type, videoId, season, episode, contentId, catalogTitle, catalogYear)
            ?: return null
        val candidates = found.releases.take(MAX_CANDIDATES)
        // Releases that gave only a .torrent link cost a request each: only the best few are read.
        val readable = candidates.filter { it.infoHash == null }.take(MAX_HASH_READS).map { it.nzbUrl }.toSet()
        val permits = Semaphore(HASH_READS_AT_ONCE)
        val hashed = coroutineScope {
            candidates.map { release ->
                async {
                    when {
                        release.infoHash != null -> release
                        release.nzbUrl !in readable -> null
                        else -> permits.withPermit {
                            withTimeoutOrNull(HASH_READ_TIMEOUT_MS) { client.torrentInfoHash(release.nzbUrl, torznab.indexers.firstOrNull { it.id == release.indexerId }) }
                        }?.let { release.copy(infoHash = it) }
                    }
                }
            }.awaitAll()
        }.filterNotNull().distinctBy { it.infoHash }
        val streams = hashed.mapNotNull { search.torrentStream(it, config, found) }
        if (streams.isEmpty()) return TorznabSearchResult(emptyList(), found.failures)
        val checked = cacheCheck(listOf(AddonStreams(TorznabConfiguration.GROUP_NAME, null, streams)))
            .firstOrNull()?.streams ?: streams
        val listed = if (torznab.onlyCached) {
            // An unanswered cache check keeps its streams: hiding everything would hide the outage.
            checked.filter { it.debridCache?.isCached != false }
        } else {
            // Cached first, which play at once, each part in the ranked order.
            checked.sortedBy { if (it.debridCache?.isCached == false) 1 else 0 }
        }
        return TorznabSearchResult(listed.take(torznab.resultLimit), found.failures)
    }

    private companion object {
        const val MAX_CANDIDATES = 200
        const val MAX_HASH_READS = 40
        const val HASH_READS_AT_ONCE = 6
        const val HASH_READ_TIMEOUT_MS = 8_000L
    }
}
