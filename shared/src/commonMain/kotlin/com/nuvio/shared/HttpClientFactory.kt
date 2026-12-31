package com.nuvio.shared

import com.nuvio.shared.network.AppUserAgent
import io.ktor.client.HttpClient
import io.ktor.client.plugins.HttpTimeout
import io.ktor.client.plugins.api.createClientPlugin
import io.ktor.http.HttpHeaders

/** Platform engine (Darwin on tvOS, OkHttp on JVM). */
internal expect fun platformHttpClient(): HttpClient

fun createHttpClient(): HttpClient = platformHttpClient().config {
    expectSuccess = false
    install(HttpTimeout) {
        connectTimeoutMillis = 15_000
        requestTimeoutMillis = 30_000
        socketTimeoutMillis = 30_000
    }
    install(AppUserAgentPlugin)
}

/** The app's own User-Agent, sent when the user chose none (Settings > About > Network). */
const val NUVIO_USER_AGENT = "kuviotvos/1.0.0"

/**
 * Requests that set no User-Agent of their own get the user's app-wide one, else Nuvio's
 * (Android's AppUserAgentInterceptor). One a request sets itself is kept: an add-on's or Live TV
 * source's own, or the one a YouTube trailer link needs.
 */
private val AppUserAgentPlugin = createClientPlugin("AppUserAgent") {
    onRequest { request, _ ->
        if (request.headers[HttpHeaders.UserAgent] == null) {
            request.headers.append(HttpHeaders.UserAgent, AppUserAgent.orDefault(NUVIO_USER_AGENT))
        }
    }
}
