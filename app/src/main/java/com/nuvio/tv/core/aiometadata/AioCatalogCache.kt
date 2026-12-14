package com.nuvio.tv.core.aiometadata

import com.nuvio.tv.core.cache.MetadataCache
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType

/**
 * Keeps the built-in AIOMetadata catalog pages in the content cache ([MetadataCache]) for the
 * addon's own refresh interval ([AioMetadataSettings.catalogRefreshHours]) instead of the general
 * one. The built-in addon is answered before the content cache interceptor, so this does for its
 * catalogs what that interceptor does for remote addons:
 * - a cached page is served until it is older than the refresh interval;
 * - a forced request (`Cache-Control: no-cache`) always builds the page again;
 * - after a forced refresh of a catalog's first page, its later pages are built again too, once
 *   each, so a refreshed row never mixes new and stale pages;
 * - if building a page fails, the last cached copy is used even if it is stale.
 * Search catalogs answer a query and are never cached.
 */
internal object AioCatalogCache {
    private val JSON = "application/json; charset=utf-8".toMediaType()
    private val lock = Any()
    private val fetchedSinceRefresh = HashMap<String, MutableSet<String>>()

    /** Whether [url] is a catalog page of the built-in addon that is kept in the cache. */
    fun isCachedCatalogUrl(url: String): Boolean {
        if (!AioMetadataAddon.isBuiltInUrl(url)) return false
        val path = url.substring(AioMetadataAddon.BASE_URL.length).substringBefore('?').trimStart('/')
        if (!path.startsWith("catalog/")) return false
        val segments = path.split('/')
        val catalogId = segments.getOrNull(2)?.removeSuffix(".json")?.aioPercentDecode() ?: return false
        if (catalogId.startsWith("aiom.search")) return false
        val extras = segments.getOrNull(3).orEmpty()
        return !extras.split('&').any { it.startsWith("search=") }
    }

    /** The catalog with its filters, whatever the page: [url] without its `skip`. */
    fun catalogKey(url: String): String {
        val query = url.substringAfter('?', "")
        val path = url.substringBefore('?').removeSuffix(".json")
        val base = path.substringBefore("/catalog/")
        val segments = path.substringAfter("/catalog/").split('/')
        val extras = segments.getOrNull(2)?.split('&')?.filterNot { it.startsWith("skip=") }.orEmpty()
        val key = buildString {
            append(base).append("/catalog/").append(segments.getOrNull(0).orEmpty())
            append('/').append(segments.getOrNull(1).orEmpty())
            if (extras.isNotEmpty()) append('/').append(extras.joinToString("&"))
        }
        return if (query.isEmpty()) key else "$key?$query"
    }

    /** Whether [url] must skip the cache: it was asked to, or its catalog was refreshed by hand. */
    fun mustForce(url: String, forceRefresh: Boolean): Boolean = synchronized(lock) {
        val key = catalogKey(url)
        if (forceRefresh) {
            fetchedSinceRefresh[key] = mutableSetOf(url)
            return@synchronized true
        }
        val fetched = fetchedSinceRefresh[key] ?: return@synchronized false
        fetched.add(url)
    }

    private fun maxAgeMillis(): Long =
        AioMetadataRepository.snapshot().catalogRefreshHours * 60L * 60L * 1000L

    suspend fun respond(url: String, forceRefresh: Boolean, build: suspend () -> String): String {
        val force = mustForce(url, forceRefresh)
        if (!MetadataCache.isEnabled) return build()
        val cached = withContext(Dispatchers.IO) { MetadataCache.read(url) }
        if (!force && cached != null && cached.isFresh(maxAgeMillis())) {
            return String(cached.body, Charsets.UTF_8)
        }
        val payload = try {
            build()
        } catch (error: CancellationException) {
            throw error
        } catch (error: Throwable) {
            // Offline or a provider failing: the last copy, however old.
            return cached?.let { String(it.body, Charsets.UTF_8) } ?: throw error
        }
        withContext(Dispatchers.IO) { MetadataCache.write(url, JSON, payload.toByteArray(Charsets.UTF_8)) }
        return payload
    }
}
