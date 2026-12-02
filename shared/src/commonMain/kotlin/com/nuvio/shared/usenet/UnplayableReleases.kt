package com.nuvio.shared.usenet

import com.nuvio.shared.model.Stream
import com.nuvio.shared.storage.KeyValueStore
import com.nuvio.shared.util.currentTimeMillis
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import kotlin.math.abs

@Serializable
internal data class UnplayableRelease(val kind: String, val at: Long, val providers: String,
    val episode: Int? = null, val posted: Long? = null)

/** How another episode of the same upload last went: [episode] failed, or played. */
data class SiblingOutcome(val episode: Int, val failed: Boolean, val blank: Boolean = false)

/** How a release last went with the current providers. */
data class ReleaseOutcome(val failed: Boolean = false, val played: Boolean = false)

/**
 * Releases the engine found unplayable (articles removed or damaged) and releases that showed their
 * first frame (two weeks), keyed by hashes of the NZB URL and of the title and size. Results label
 * them and fallback skips or prefers them. A change of providers forgets an entry, as do 30 days.
 */
class UnplayableReleases internal constructor(private val store: KeyValueStore) {
    private val json = Json { ignoreUnknownKeys = true }
    private val serializer = MapSerializer(String.serializer(), UnplayableRelease.serializer())
    private val changes = MutableStateFlow(0)
    val revision: StateFlow<Int> = changes.asStateFlow()
    private var loaded: MutableMap<String, UnplayableRelease>? = null

    private val entries: MutableMap<String, UnplayableRelease>
        get() = loaded ?: (runCatching { json.decodeFromString(serializer, store.getString(KEY) ?: "{}") }
            .getOrDefault(emptyMap())).toMutableMap().also { loaded = it }

    private fun now() = currentTimeMillis()

    fun record(nzbUrl: String?, title: String?, size: Long?, servers: List<String>, kind: String?, posted: Long? = null) {
        if (kind !in KINDS) return
        put(nzbUrl, title, size, servers, kind!!, posted)
    }

    fun recordPlayed(nzbUrl: String?, title: String?, size: Long?, servers: List<String>, posted: Long? = null) {
        val known = find(nzbUrl, title, size, servers, posted)
        val siblingsKnow = siblingKey(title)?.let { (key, episode) ->
            entries[key]?.let { it.kind == PLAYED && it.episode == episode && it.posted == posted } == true
        } ?: true
        if (known?.kind == PLAYED && now() - known.at < REPLAYED_MS && siblingsKnow) return
        put(nzbUrl, title, size, servers, PLAYED, posted)
    }

    private fun put(nzbUrl: String?, title: String?, size: Long?, servers: List<String>, kind: String, posted: Long?): Boolean {
        val keys = keys(nzbUrl, title, listOf(size?.let { it / MB })).ifEmpty { return false }
        val entry = UnplayableRelease(kind, now(), providersKey(servers), posted = posted)
        val all = entries
        keys.forEach { all[it] = entry }
        siblingKey(title)?.let { (key, episode) -> all[key] = entry.copy(episode = episode) }
        all.entries.removeAll { now() - it.value.at > RETENTION_MS }
        while (all.size > MAX_ENTRIES) all.remove(all.minBy { it.value.at }.key)
        store.putString(KEY, json.encodeToString(serializer, all.toMap()))
        changes.value += 1
        return true
    }

    private fun find(nzbUrl: String?, title: String?, size: Long?, servers: List<String>, posted: Long?): UnplayableRelease? {
        val providers = providersKey(servers)
        val megabytes = size?.takeIf { it > 0 }?.let { (it / MB - 1..it / MB + 1).toList() } ?: listOf(null)
        return keys(nzbUrl, title, megabytes).mapNotNull { entries[it] }
            .filter { it.providers == providers || it.kind == BLANK }
            .filter { posted == null || it.posted == null || abs(posted - it.posted) <= POSTING_SLACK_MS }
            .maxByOrNull { it.at }
    }

    fun outcome(nzbUrl: String?, title: String?, size: Long?, servers: List<String>, posted: Long? = null): ReleaseOutcome {
        val entry = find(nzbUrl, title, size, servers, posted) ?: return ReleaseOutcome()
        val age = now() - entry.at
        return ReleaseOutcome(failed = entry.kind in KINDS && age <= RETENTION_MS, played = entry.kind == PLAYED && age <= PLAYED_MS)
    }

    fun sibling(title: String?, servers: List<String>, posted: Long?): SiblingOutcome? {
        val (key, episode) = siblingKey(title) ?: return null
        val entry = entries[key]?.takeIf { it.episode != null && it.episode != episode } ?: return null
        if (entry.providers != providersKey(servers) && entry.kind != BLANK) return null
        val window = abs(episode - entry.episode!!) * EPISODE_INTERVAL_MS + POSTING_SLACK_MS
        if (posted == null || entry.posted == null || abs(posted - entry.posted) > window) return null
        val age = now() - entry.at
        return when {
            entry.kind in KINDS && age <= RETENTION_MS -> SiblingOutcome(entry.episode, failed = true, blank = entry.kind == BLANK)
            entry.kind == PLAYED && age <= PLAYED_MS -> SiblingOutcome(entry.episode, failed = false)
            else -> null
        }
    }

    private fun siblingKey(title: String?): Pair<String, Int>? {
        val name = title?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        return NewznabProtocol.episodeTemplate(name)?.let { (template, episode) -> "s:" + Sha256.hex(template) to episode }
    }

    fun record(stream: Stream, kind: String?) =
        record(stream.nzbUrl, stream.title, stream.behaviorHints?.videoSize, stream.servers.orEmpty(), kind, stream.publishedAt)
    fun contains(stream: Stream): Boolean =
        outcome(stream.nzbUrl, stream.title, stream.behaviorHints?.videoSize, stream.servers.orEmpty(), stream.publishedAt).failed
    fun recordPlayed(stream: Stream) =
        recordPlayed(stream.nzbUrl, stream.title, stream.behaviorHints?.videoSize, stream.servers.orEmpty(), stream.publishedAt)
    fun played(stream: Stream): Boolean =
        outcome(stream.nzbUrl, stream.title, stream.behaviorHints?.videoSize, stream.servers.orEmpty(), stream.publishedAt).played
    fun sibling(stream: Stream): SiblingOutcome? = sibling(stream.title, stream.servers.orEmpty(), stream.publishedAt)

    fun clear() {
        loaded = mutableMapOf()
        store.putString(KEY, null)
        changes.value += 1
    }

    private fun keys(nzbUrl: String?, title: String?, megabytes: List<Long?>): List<String> {
        val name = title?.trim()?.lowercase()?.takeIf { it.isNotEmpty() }
        val titles = when {
            name == null -> emptyList()
            NewznabProtocol.packSeasons(name).isNotEmpty() -> listOf("t:" + Sha256.hex("$name\npack"))
            else -> megabytes.filter { it != null && it > 0 }.distinct().map { "t:" + Sha256.hex("$name\n${it}MB") }
        }
        return listOfNotNull(nzbUrl?.takeIf { it.isNotBlank() }?.let { "u:" + Sha256.hex(it) }) + titles
    }

    private var lastServers: List<String>? = null
    private var lastProvidersKey = ""

    private fun providersKey(servers: List<String>): String {
        if (servers == lastServers) return lastProvidersKey
        return Sha256.hex(servers.map { server ->
            providerAccount(server)?.substringBefore('\n')?.let { "${server.substringBefore("://").lowercase()}://$it" }.orEmpty()
        }.distinct().sorted().joinToString("\n")).also { lastServers = servers; lastProvidersKey = it }
    }

    companion object {
        /** Engine failures that the same release repeats with the same providers. */
        val KINDS = setOf("missing-article", "hole-limit", "invalid-article", "blank-content")
        private const val BLANK = "blank-content"
        private const val PLAYED = "played"
        private const val KEY = "usenet.unplayable.v1"
        private const val RETENTION_MS = 30L * 24 * 3600 * 1000
        private const val PLAYED_MS = 14L * 24 * 3600 * 1000
        private const val REPLAYED_MS = 24L * 3600 * 1000
        private const val EPISODE_INTERVAL_MS = 8L * 24 * 3600 * 1000
        private const val POSTING_SLACK_MS = 2L * 24 * 3600 * 1000
        private const val MAX_ENTRIES = 2000
        private const val MB = 1_000_000L
    }
}
