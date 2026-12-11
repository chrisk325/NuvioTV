package com.nuvio.tv.ui.screens.home

import androidx.lifecycle.viewModelScope
import com.nuvio.tv.core.aiometadata.AioMetadataIntegration
import com.nuvio.tv.core.aiometadata.AioMetadataRepository
import com.nuvio.tv.core.poster.AddonArtwork
import com.nuvio.tv.core.poster.CustomPosterScreen
import com.nuvio.tv.core.poster.aioArtworkKey
import com.nuvio.tv.core.poster.aioLookupId
import com.nuvio.tv.core.poster.patternForScreen
import com.nuvio.tv.core.poster.withAioArtwork
import com.nuvio.tv.domain.model.CatalogRow
import com.nuvio.tv.domain.model.MetaPreview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

private const val AIO_ROW_ITEMS_PER_ROW = 30
private const val AIO_ROW_BATCH_SIZE = 12
private const val AIO_ROW_CONCURRENCY = 4

/** What the home rows need to show AIOMetadata's artwork, read once per row update. */
internal data class AioRowArtworkContext(
    val artwork: Map<String, AddonArtwork>,
    val preserveCustomPoster: Boolean
)

/**
 * While AIOMetadata is used everywhere, the artwork home rows from other addons and media
 * servers take; null when it is not. Lookups started earlier keep landing in the map.
 */
internal suspend fun HomeViewModel.aioRowArtworkContext(): AioRowArtworkContext? {
    if (!AioMetadataIntegration.isActive()) {
        if (aioRowArtworkSettingsKey != null) resetAioRowArtwork(null)
        return null
    }
    // Settings changes give the built-in addon a new URL; artwork from before is dropped.
    val settingsKey = AioMetadataRepository.addon.value?.baseUrl
    if (settingsKey != aioRowArtworkSettingsKey) resetAioRowArtwork(settingsKey)
    val pattern = patternForScreen(
        layoutPreferenceDataStore.customPosterUrlPattern.first(),
        CustomPosterScreen.HOME,
        layoutPreferenceDataStore.customPosterEnabledScreens.first()
    )
    return AioRowArtworkContext(
        artwork = HashMap(aioRowArtwork),
        preserveCustomPoster = pattern.isNotBlank()
    )
}

private fun HomeViewModel.resetAioRowArtwork(settingsKey: String?) {
    aioRowArtworkJob?.cancel()
    aioRowArtwork.clear()
    aioRowArtworkRequested.clear()
    aioRowArtworkSettingsKey = settingsKey
}

/** The row with AIOMetadata's artwork, unless it is one of AIOMetadata's own catalogs. */
internal fun CatalogRow.withAioRowArtwork(context: AioRowArtworkContext?): CatalogRow {
    if (context == null || context.artwork.isEmpty()) return this
    if (!AioMetadataIntegration.takesAioArtwork(addonBaseUrl)) return this
    val updated = items.withAioArtwork(context.artwork, context.preserveCustomPoster)
    return if (updated == items) this else copy(items = updated)
}

/**
 * Looks AIOMetadata's artwork up for the rows' titles not yet asked about, and updates the rows
 * as batches arrive. Only the first titles of each row are asked about up front.
 */
internal fun HomeViewModel.requestAioRowArtwork(rows: List<CatalogRow>, itemsPerRow: Int = AIO_ROW_ITEMS_PER_ROW) {
    if (!AioMetadataIntegration.isActive()) return
    requestAioItemArtwork(
        rows
            .filter { AioMetadataIntegration.takesAioArtwork(it.addonBaseUrl) }
            .flatMap { it.items.take(itemsPerRow) }
    )
}

/**
 * Looks AIOMetadata's artwork up for every title [row] holds, not only its first ones: for a
 * "see all" grid, which loads further pages as it scrolls.
 */
fun HomeViewModel.requestAioArtworkForWholeRow(row: CatalogRow) {
    requestAioRowArtwork(listOf(row), itemsPerRow = Int.MAX_VALUE)
}

private fun HomeViewModel.requestAioItemArtwork(items: List<MetaPreview>) {
    val settingsKey = aioRowArtworkSettingsKey
    val pending = items
        .filter { item -> item.aioLookupId() != null && aioRowArtworkRequested.add(item.aioArtworkKey()) }
        .distinctBy { it.aioArtworkKey() }
    if (pending.isEmpty()) return
    val previous = aioRowArtworkJob
    aioRowArtworkJob = viewModelScope.launch(Dispatchers.IO) {
        // Earlier lookups keep going: this one only adds the titles they did not cover.
        previous?.join()
        val semaphore = Semaphore(AIO_ROW_CONCURRENCY)
        pending.chunked(AIO_ROW_BATCH_SIZE).forEach { chunk ->
            val found = coroutineScope {
                chunk.map { item ->
                    async { semaphore.withPermit { lookUpAioArtwork(item) } }
                }.awaitAll().filterNotNull()
            }
            if (aioRowArtworkSettingsKey != settingsKey) return@launch
            if (found.isNotEmpty()) {
                found.forEach { (key, artwork) -> aioRowArtwork[key] = artwork }
                scheduleUpdateCatalogRows()
            }
        }
    }
}

private suspend fun lookUpAioArtwork(item: MetaPreview): Pair<String, AddonArtwork>? {
    val id = item.aioLookupId() ?: return null
    return try {
        AioMetadataIntegration.artwork(item.apiType, id)?.let { item.aioArtworkKey() to it }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}
