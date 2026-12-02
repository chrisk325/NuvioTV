package com.nuvio.tv.core.network

import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Interceptor
import okhttp3.Response

/**
 * A User-Agent the user chose for the whole app: addon catalog, metadata and stream requests,
 * artwork, scrapers, playback (when a stream names no User-Agent of its own) and Usenet (when its
 * own User-Agents are left on the default). A User-Agent a request already sets, such as one an
 * addon supplies for its stream, is always kept. Device-local; blank means none was chosen.
 */
object AppUserAgentRepository {
    private const val PREFERENCES_NAME = "nuvio_network"
    private const val USER_AGENT_KEY = "custom_user_agent"

    @Volatile
    private var preferences: SharedPreferences? = null

    private val _userAgent = MutableStateFlow("")

    /** The chosen User-Agent, or blank when each part of the app sends its own default. */
    val userAgent: StateFlow<String> = _userAgent.asStateFlow()

    /** Loads the saved value; call before anything can make a request. */
    fun initialize(context: Context) {
        val prefs = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        preferences = prefs
        _userAgent.value = prefs.getString(USER_AGENT_KEY, null).orEmpty().trim()
            .takeIf(::isValidAppUserAgent).orEmpty()
    }

    /** The chosen User-Agent, or null to keep each request's built-in default. Safe on any thread. */
    val custom: String?
        get() = _userAgent.value.takeIf { it.isNotEmpty() }

    /** [custom] when one is chosen, else [fallback]. */
    fun orDefault(fallback: String): String = custom ?: fallback

    /** Saves [value]; blank restores the defaults. Returns false, saving nothing, when it is not a valid header value. */
    fun setUserAgent(value: String): Boolean {
        val trimmed = value.trim()
        if (!isValidAppUserAgent(trimmed)) return false
        if (_userAgent.value == trimmed) return true
        _userAgent.value = trimmed
        preferences?.edit()?.apply {
            if (trimmed.isEmpty()) remove(USER_AGENT_KEY) else putString(USER_AGENT_KEY, trimmed)
        }?.apply()
        return true
    }
}

/** An HTTP header value: printable ASCII on one line. */
fun isValidAppUserAgent(value: String): Boolean = value.length <= 256 && value.all { it in ' '..'~' }

/**
 * Applies the user's User-Agent to OkHttp requests.
 *
 * By default it only fills in requests that set none themselves. With [replace], it also replaces
 * one a client-wide interceptor added earlier (such as Nuvio's own `Nuvio/<version>`), for clients
 * whose requests never carry a User-Agent chosen for that request.
 */
class AppUserAgentInterceptor(private val replace: Boolean = false) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val agent = AppUserAgentRepository.custom
        if (agent == null || (!replace && request.header("User-Agent") != null)) return chain.proceed(request)
        return chain.proceed(request.newBuilder().header("User-Agent", agent).build())
    }
}
