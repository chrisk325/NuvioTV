package com.nuvio.tv.core.usenet

import com.nuvio.tv.core.debrid.DebridProviderCapability
import com.nuvio.tv.core.debrid.supports
import com.nuvio.tv.core.debrid.LocalDebridAvailabilityService
import com.nuvio.tv.data.local.DebridSettingsDataStore
import com.nuvio.tv.domain.model.AddonStreams
import com.nuvio.tv.domain.model.Stream
import com.nuvio.tv.domain.model.StreamDebridCacheState
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** The streams a Torznab search lists, and messages for the indexers that failed. */
data class TorznabSearchResult(val streams: List<Stream>, val failures: List<String>)

/**
 * Torznab sources: torrents from Jackett, Prowlarr or any Torznab indexer, played through the
 * debrid service chosen in Integrations (TorBox or Premiumize). Each release becomes a torrent
 * stream that the debrid service is asked about in one batch; uncached ones are hidden unless the
 * user chose to see them. Playing one goes the way any addon's torrent does, through
 * [com.nuvio.tv.core.debrid.DirectDebridResolver].
 */
@Singleton
class TorznabSourceService @Inject constructor(
    private val usenet: BuiltInUsenetService,
    private val client: NewznabClient,
    private val debridSettings: DebridSettingsDataStore,
    private val availability: LocalDebridAvailabilityService
) {
    /** Whether Integrations has a debrid service that plays torrents: without one Torznab is not searched. */
    suspend fun debridReady(): Boolean {
        val settings = debridSettings.settings.first()
        return settings.canResolvePlayableLinks && settings.activeResolverCredential?.provider
            ?.supports(DebridProviderCapability.LocalTorrentResolve) == true
    }

    /** Null when Torznab is off, has no enabled indexer, or no debrid service can play its torrents. */
    suspend fun search(config: UsenetSourceConfiguration, type: String, videoId: String, season: Int?,
        episode: Int?, contentId: String? = null): TorznabSearchResult? {
        val torznab = config.torznab
        if (!torznab.ready || !debridReady()) return null
        val search = usenet.torrentReleases(config, type, videoId, season, episode, contentId) ?: return null
        val candidates = search.releases.take(MAX_CANDIDATES)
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
                            withTimeoutOrNull(HASH_READ_TIMEOUT_MS) { client.torrentInfoHash(release.nzbUrl) }
                        }?.let { release.copy(infoHash = it) }
                    }
                }
            }.awaitAll()
        }.filterNotNull().distinctBy { it.infoHash }
        val streams = hashed.mapNotNull { usenet.torrentStream(it, config, search) }
        if (streams.isEmpty()) return TorznabSearchResult(emptyList(), search.failures)
        val checked = availability.annotateCachedAvailability(
            listOf(AddonStreams(TorznabConfiguration.GROUP_NAME, null, streams))
        ).first().streams
        val listed = if (torznab.onlyCached) {
            // An unanswered cache check (UNKNOWN) keeps its streams: hiding everything would hide the outage.
            checked.filter { it.debridCacheStatus?.state != StreamDebridCacheState.NOT_CACHED }
        } else {
            // Cached first, which play at once, each part in the ranked order.
            checked.sortedBy { if (it.debridCacheStatus?.state == StreamDebridCacheState.NOT_CACHED) 1 else 0 }
        }
        return TorznabSearchResult(listed.take(torznab.resultLimit), search.failures)
    }

    /** Checks the endpoint and API key like a Newznab indexer's: caps and a one-result search. */
    suspend fun verify(indexer: UsenetIndexer) = client.verify(indexer.copy(protocol = IndexerProtocol.TORZNAB))

    private companion object {
        const val MAX_CANDIDATES = 200
        const val MAX_HASH_READS = 40
        const val HASH_READS_AT_ONCE = 6
        const val HASH_READ_TIMEOUT_MS = 8_000L
    }
}
