package com.nuvio.tv.core.aiometadata

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import java.io.IOException

/**
 * Answers requests to the built-in AIOMetadata addon's URLs on the device. It sits first in the
 * addon HTTP client, so every manifest, catalog and meta request the app makes to that addon is
 * served by [AioMetadataAddon.respond] and never reaches the network, the HTTP cache or the
 * content cache interceptor; catalog pages are kept by [AioCatalogCache] instead, for the addon's
 * own refresh interval. Other URLs pass through untouched.
 */
class AioMetadataInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val url = request.url.toString()
        if (!AioMetadataAddon.isBuiltInUrl(url)) return chain.proceed(request)

        val call = chain.call()
        // Catalog pages are kept for the addon's own refresh interval; a forced request skips that.
        val cachedCatalog = AioCatalogCache.isCachedCatalogUrl(url)
        val forceRefresh = request.cacheControl.noCache
        val result = runCatching {
            runBlocking {
                val answer = async(Dispatchers.IO) {
                    if (cachedCatalog) {
                        AioCatalogCache.respond(url, forceRefresh) { AioMetadataAddon.respond(url) }
                    } else {
                        AioMetadataAddon.respond(url)
                    }
                }
                // A canceled call (the screen asking went away) stops the engine's work too.
                val watcher = launch {
                    while (answer.isActive) {
                        if (call.isCanceled()) {
                            answer.cancel()
                            break
                        }
                        delay(CANCEL_POLL_MS)
                    }
                }
                try {
                    answer.await()
                } finally {
                    watcher.cancel()
                }
            }
        }
        if (call.isCanceled()) throw IOException("Canceled")
        val error = result.exceptionOrNull()
        if (error is CancellationException) throw IOException("Canceled", error)

        val isMeta = request.url.pathSegments.firstOrNull() == "meta"
        val (code, message, body) = when {
            error == null -> Triple(200, "OK", result.getOrThrow())
            // A title the engine cannot find is "no such item", as a remote addon answers it.
            isMeta -> Triple(404, "Not Found", """{"meta":null}""")
            else -> Triple(502, error.message ?: "AIOMetadata request failed", """{"err":"failed"}""")
        }
        return Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message(message.take(200))
            // Answered before OkHttp's caches, so this only sets how long the app keeps the meta in
            // memory; a settings change clears those caches and changes the addon's URLs anyway.
            .header("Cache-Control", if (code == 200) "max-age=$MAX_AGE_SECONDS" else "no-store")
            .header("Content-Type", "application/json; charset=utf-8")
            .body(body.toResponseBody(JSON))
            .build()
    }

    private companion object {
        val JSON = "application/json; charset=utf-8".toMediaType()
        const val CANCEL_POLL_MS = 100L
        const val MAX_AGE_SECONDS = 6 * 60 * 60
    }
}
