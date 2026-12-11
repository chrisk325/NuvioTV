package com.nuvio.tv.core.aiometadata

import com.nuvio.tv.data.simkl.SimklApiClient
import com.nuvio.tv.data.simkl.SimklApiRequest
import com.nuvio.tv.data.simkl.SimklAuthStorage
import com.nuvio.tv.data.simkl.SimklHttpMethod
import com.nuvio.tv.data.simkl.SimklRetryPolicy
import com.nuvio.tv.data.simkl.defaultSimklApiConfiguration
import kotlinx.serialization.json.JsonElement
import java.util.concurrent.ConcurrentHashMap

/**
 * Simkl reads for the engine, through the app's own Simkl client. Nuvio's Simkl app is an
 * AUTH V2 app, which refuses requests that carry no user's token, so reads go as the connected
 * Simkl account (refreshing its token as the app's other Simkl calls do). With no account
 * connected they are tried with the client id alone.
 */
internal object AioSimkl {
    private const val CACHE_TTL_MS = 60L * 60L * 1000L
    private const val MAX_CACHE_ENTRIES = 500

    @Volatile
    private var client: SimklApiClient? = null

    @Volatile
    private var storage: SimklAuthStorage? = null

    private val cache = ConcurrentHashMap<String, Pair<Long, JsonElement>>()

    fun initialize(client: SimklApiClient, storage: SimklAuthStorage) {
        this.client = client
        this.storage = storage
    }

    /** Whether Simkl can be asked at all: the build has a client id and the client is set up. */
    fun available(): Boolean = client != null && defaultSimklApiConfiguration().clientId.isNotBlank()

    /** Whether a Simkl account is connected on the active profile. */
    fun connected(): Boolean = storage?.authorization()?.accessToken?.isNotBlank() == true

    suspend fun get(path: String, query: Map<String, String> = emptyMap()): JsonElement {
        val api = checkNotNull(client) { "Simkl is not set up" }
        val authenticated = connected()
        val key = buildString {
            append(if (authenticated) "user|" else "app|")
            append(path)
            query.toSortedMap().forEach { (name, value) -> append('|').append(name).append('=').append(value) }
        }
        val now = System.currentTimeMillis()
        cache[key]?.let { (storedAt, value) -> if (now - storedAt < CACHE_TTL_MS) return value }
        val response = api.execute(
            SimklApiRequest(
                method = SimklHttpMethod.GET,
                path = path,
                query = query,
                requiresAuthentication = authenticated,
                // Search waits on this, and MyAnimeList answers when Simkl does not.
                retryPolicy = SimklRetryPolicy.NEVER,
            )
        )
        val value = AioHttp.json.parseToJsonElement(response.body)
        if (cache.size >= MAX_CACHE_ENTRIES) cache.clear()
        cache[key] = now to value
        return value
    }
}
