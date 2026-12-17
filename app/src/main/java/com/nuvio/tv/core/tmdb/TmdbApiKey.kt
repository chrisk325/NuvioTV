package com.nuvio.tv.core.tmdb

import com.nuvio.tv.BuildConfig
import okhttp3.Response
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import javax.inject.Provider

/**
 * The TMDB API key every TMDB request in the app uses.
 *
 * When the user has entered their own key in TMDB settings it overrides the app's built-in key
 * everywhere: enrichment, collections, trailers, search suggestions, AIOMetadata (unless it has
 * its own key), MDBList episode mapping, Usenet lookups and plugins. Kept current by
 * [com.nuvio.tv.data.local.TmdbSettingsDataStore] for the active profile.
 */
object TmdbApiKey {
    @Volatile
    private var userKey: String = ""

    /** Opens once the active profile's settings have been read for the first time. */
    private val loaded = CountDownLatch(1)

    /** The app's built-in key, from the build's local.properties. */
    val builtIn: String get() = BuildConfig.TMDB_API_KEY

    /** The user's own key if set, otherwise the built-in one. */
    fun current(): String = userKey.ifBlank { builtIn }

    /** True while the user's own key is in use. */
    fun isUsingUserKey(): Boolean = userKey.isNotBlank()

    internal fun setUserKey(key: String?) {
        userKey = key?.trim().orEmpty()
        loaded.countDown()
    }

    /** Waits (off the main thread) up to [timeoutMs] for the stored key to be read at startup. */
    fun awaitLoaded(timeoutMs: Long = 2_000L) {
        if (loaded.count == 0L || waitedOnce) return
        runCatching { loaded.await(timeoutMs, TimeUnit.MILLISECONDS) }
        // Never stall more than once: if the store could not be read, go on with what we have.
        waitedOnce = true
    }

    @Volatile
    private var waitedOnce = false

    /**
     * Safety net for the TMDB HTTP client: a request still carrying the built-in key is switched
     * to the user's key. Requests carrying any other key (such as one being validated) are left
     * alone.
     */
    class Interceptor(
        /** Created on first use, so the settings store (and the key) is loaded before requests go out. */
        private val settingsStore: Provider<*>
    ) : okhttp3.Interceptor {
        override fun intercept(chain: okhttp3.Interceptor.Chain): Response {
            if (loaded.count != 0L && !waitedOnce) {
                settingsStore.get()
                awaitLoaded()
            }
            val request = chain.request()
            val requestKey = request.url.queryParameter(API_KEY_PARAM)
            if (!isUsingUserKey() || requestKey == null || requestKey != builtIn || builtIn == current()) {
                return chain.proceed(request)
            }
            val url = request.url.newBuilder()
                .setQueryParameter(API_KEY_PARAM, current())
                .build()
            return chain.proceed(request.newBuilder().url(url).build())
        }
    }

    private const val API_KEY_PARAM = "api_key"
}
