package com.nuvio.tv.core.aiometadata

import com.nuvio.tv.core.poster.AddonArtwork
import com.nuvio.tv.core.poster.aioArtworkKey
import com.nuvio.tv.core.poster.aioLookupId
import com.nuvio.tv.core.poster.withAioArtwork
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.MetaPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.util.concurrent.ConcurrentHashMap

/**
 * AIOMetadata's artwork for the previews one screen shows, while it is used everywhere. A screen
 * keeps one, hands it the previews it shows (see [observe]) and applies what it has found with
 * [apply]; lookups land progressively, cached ones first. Previews from AIOMetadata's own
 * catalogs are left alone: they carry its artwork already.
 */
class AioPreviewArtwork {
    private val found = ConcurrentHashMap<String, AddonArtwork>()
    private val asked: MutableSet<String> = ConcurrentHashMap.newKeySet()

    @Volatile
    private var settingsKey: String? = null

    /** Whether AIOMetadata's artwork applies to [preview] on this screen. */
    fun takes(preview: MetaPreview): Boolean =
        AioMetadataIntegration.takesAioArtwork(preview.sourceAddonBaseUrl) && preview.aioLookupId() != null

    /** [previews] with the artwork found so far; unchanged while AIOMetadata is not used everywhere. */
    fun apply(previews: List<MetaPreview>, preserveCustomPoster: Boolean): List<MetaPreview> {
        if (found.isEmpty() || !AioMetadataIntegration.isActive()) return previews
        var changed = false
        val updated = previews.map { preview ->
            if (!AioMetadataIntegration.takesAioArtwork(preview.sourceAddonBaseUrl)) return@map preview
            val artwork = found[preview.aioArtworkKey()] ?: return@map preview
            preview.withAioArtwork(artwork, preserveCustomPoster).also { if (it != preview) changed = true }
        }
        return if (changed) updated else previews
    }

    /** [row] with the artwork found so far, unless it is one of AIOMetadata's own catalogs. */
    fun apply(row: CatalogRow, preserveCustomPoster: Boolean): CatalogRow {
        if (!AioMetadataIntegration.takesAioArtwork(row.addonBaseUrl)) return row
        val items = apply(row.items, preserveCustomPoster)
        return if (items === row.items) row else row.copy(items = items)
    }

    /**
     * Looks up the previews not asked about yet and calls [onFound] after each batch that found
     * something. Does nothing while AIOMetadata is not used everywhere.
     */
    suspend fun resolve(previews: List<MetaPreview>, onFound: suspend () -> Unit) {
        if (!AioMetadataIntegration.isActive()) return
        val currentKey = AioMetadataRepository.addon.value?.baseUrl
        if (currentKey != settingsKey) {
            found.clear()
            asked.clear()
            settingsKey = currentKey
        }
        val pending = previews
            .filter(::takes)
            .distinctBy { it.aioArtworkKey() }
            .filter { asked.add(it.aioArtworkKey()) }
        if (pending.isEmpty()) {
            if (found.isNotEmpty()) onFound()
            return
        }
        if (found.isNotEmpty()) onFound()
        val semaphore = Semaphore(CONCURRENCY)
        try {
            pending.chunked(BATCH_SIZE).forEach { chunk ->
                val batch = coroutineScope {
                    chunk.map { preview ->
                        async { semaphore.withPermit { lookUp(preview) } }
                    }.awaitAll().filterNotNull()
                }
                if (settingsKey != currentKey) return
                if (batch.isNotEmpty()) {
                    batch.forEach { (key, artwork) -> found[key] = artwork }
                    onFound()
                }
            }
        } catch (e: CancellationException) {
            // Titles not reached are asked about again next time.
            pending.forEach { preview -> if (!found.containsKey(preview.aioArtworkKey())) asked.remove(preview.aioArtworkKey()) }
            throw e
        }
    }

    /**
     * Follows the previews a screen shows ([previews], as they change) and AIOMetadata's state,
     * looking artwork up as they appear and calling [onFound] to re-apply it.
     */
    @OptIn(FlowPreview::class)
    fun observe(scope: CoroutineScope, previews: Flow<List<MetaPreview>>, onFound: suspend () -> Unit) {
        scope.launch {
            combine(AioMetadataIntegration.activeFlow, AioMetadataRepository.addon, previews) { active, addon, items ->
                Triple(active, addon?.baseUrl, items.filter(::takes).map { it.aioArtworkKey() to it })
            }
                .distinctUntilChanged { old, new ->
                    old.first == new.first && old.second == new.second &&
                        old.third.map { it.first } == new.third.map { it.first }
                }
                .debounce(DEBOUNCE_MS)
                .collectLatest { (active, _, items) ->
                    if (!active) {
                        // Switched off: the screen re-applies, which now leaves previews as they are.
                        if (found.isNotEmpty()) {
                            found.clear()
                            asked.clear()
                            onFound()
                        }
                        return@collectLatest
                    }
                    resolve(items.map { it.second }, onFound)
                }
        }
    }

    private suspend fun lookUp(preview: MetaPreview): Pair<String, AddonArtwork>? {
        val id = preview.aioLookupId() ?: return null
        return try {
            AioMetadataIntegration.artwork(preview.apiType, id)?.let { preview.aioArtworkKey() to it }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private companion object {
        const val BATCH_SIZE = 12
        const val CONCURRENCY = 4
        const val DEBOUNCE_MS = 250L
    }
}
