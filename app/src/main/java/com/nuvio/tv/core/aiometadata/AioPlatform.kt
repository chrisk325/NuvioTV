package com.nuvio.tv.core.aiometadata

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** Logging for the AIOMetadata engine, in place of the mobile app's in-app logger. */
internal object InAppLogger {
    fun warn(tag: String, message: String) {
        Log.w(tag, message)
    }

    fun info(tag: String, message: String) {
        Log.i(tag, message)
    }

    fun throwableSummary(error: Throwable): String =
        "${error.javaClass.simpleName}: ${error.message.orEmpty()}"
}

/** A raw HTTP answer: the status, the (possibly truncated) body and the headers. */
internal data class RawHttpResponse(
    val status: Int,
    val statusText: String,
    val url: String,
    val body: String,
    val headers: Map<String, String>,
)

/**
 * The HTTP the engine uses to reach its providers. It uses the app's validating client (never
 * the addon client, whose interceptor answers the built-in addon's own URLs).
 */
internal object AioNet {
    private const val DEFAULT_MAX_BYTES = 8 * 1024 * 1024
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    @Volatile
    private var client: OkHttpClient? = null

    fun initialize(base: OkHttpClient) {
        client = base.newBuilder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private fun client(): OkHttpClient =
        client ?: OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
            .also { client = it }

    suspend fun request(
        method: String,
        url: String,
        headers: Map<String, String>,
        body: String?,
        maxResponseBodyBytes: Int = DEFAULT_MAX_BYTES,
    ): RawHttpResponse {
        val requestBody = when (method.uppercase()) {
            "POST", "PUT", "PATCH" -> (body ?: "").toRequestBody(jsonMediaType)
            else -> null
        }
        val request = Request.Builder()
            .url(url)
            .method(method.uppercase(), requestBody)
            .apply { headers.forEach { (name, value) -> header(name, value) } }
            .build()
        val response = client().newCall(request).await()
        return response.use { answer ->
            val text = if (method.equals("HEAD", ignoreCase = true)) {
                ""
            } else {
                answer.body.byteStream().use { stream ->
                    val out = ByteArrayOutputStream()
                    val buffer = ByteArray(16 * 1024)
                    var total = 0
                    while (total < maxResponseBodyBytes) {
                        val read = stream.read(buffer, 0, minOf(buffer.size, maxResponseBodyBytes - total))
                        if (read < 0) break
                        out.write(buffer, 0, read)
                        total += read
                    }
                    out.toByteArray().decodeToString()
                }.orEmpty()
            }
            RawHttpResponse(
                status = answer.code,
                statusText = answer.message,
                url = answer.request.url.toString(),
                body = text,
                headers = answer.headers.toMultimap().mapValues { it.value.joinToString(",") },
            )
        }
    }

    private suspend fun text(method: String, url: String, headers: Map<String, String>, body: String?): String {
        val response = request(method, url, headers, body)
        if (response.status !in 200..299) {
            throw IOException("HTTP ${response.status} from ${url.substringBefore('?')}")
        }
        if (response.body.isBlank()) throw IOException("Empty response from ${url.substringBefore('?')}")
        return response.body
    }

    suspend fun getText(url: String, headers: Map<String, String> = emptyMap()): String =
        text("GET", url, mapOf("Accept" to "application/json") + headers, null)

    suspend fun postJson(url: String, body: String, headers: Map<String, String> = emptyMap()): String =
        text("POST", url, mapOf("Accept" to "application/json") + headers, body)

    private suspend fun Call.await(): Response = suspendCancellableCoroutine { continuation ->
        continuation.invokeOnCancellation { runCatching { cancel() } }
        enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (!continuation.isCancelled) continuation.resumeWithException(e)
            }

            override fun onResponse(call: Call, response: Response) {
                if (continuation.isActive) continuation.resume(response) else response.close()
            }
        })
    }
}

// The names the ported engine calls, kept so its code reads the same as the mobile app's.

internal suspend fun httpGetText(url: String): String = AioNet.getText(url)

internal suspend fun httpGetTextWithHeaders(url: String, headers: Map<String, String>): String =
    AioNet.getText(url, headers)

internal suspend fun httpPostJson(url: String, body: String): String = AioNet.postJson(url, body)

internal suspend fun httpPostJsonWithHeaders(url: String, body: String, headers: Map<String, String>): String =
    AioNet.postJson(url, body, headers)

internal suspend fun httpRequestRaw(
    method: String,
    url: String,
    headers: Map<String, String>,
    body: String,
    maxResponseBodyBytes: Int = 8 * 1024 * 1024,
): RawHttpResponse = AioNet.request(method, url, headers, body, maxResponseBodyBytes)

/** Keeps the built-in AIOMetadata settings, as one JSON document per profile. */
internal object AioMetadataStorage {
    private const val PREFERENCES_NAME = "nuvio_aiometadata_settings"
    private const val SETTINGS_KEY = "aiometadata_settings"

    @Volatile
    private var preferences: SharedPreferences? = null

    @Volatile
    private var profileId: () -> Int = { 1 }

    fun initialize(context: Context, activeProfileId: () -> Int) {
        preferences = context.applicationContext.getSharedPreferences(PREFERENCES_NAME, Context.MODE_PRIVATE)
        profileId = activeProfileId
    }

    /** False until the platform store can be read. */
    val isReady: Boolean
        get() = preferences != null

    private fun key(id: Int = profileId()): String = "${SETTINGS_KEY}_p$id"

    fun load(): String? = preferences?.getString(key(), null)

    fun save(value: String) {
        preferences?.edit()?.putString(key(), value)?.apply()
    }

    /** Drops a deleted profile's settings. */
    fun removeProfile(id: Int) {
        preferences?.edit()?.remove(key(id))?.apply()
    }
}
