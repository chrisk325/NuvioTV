package com.nuvio.tv.core.network

import okhttp3.Call
import okhttp3.ConnectionPool
import okhttp3.Dispatcher
import okhttp3.EventListener
import okhttp3.OkHttpClient
import okhttp3.Protocol
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

/**
 * A page of posters comes from one or two hosts, so this many are downloaded from each at once.
 * Above what the poster prefetches take together, so posters on screen never wait for those.
 */
private const val IMAGE_CONNECTIONS_PER_HOST = 24
private const val IMAGE_MAX_REQUESTS = 64

/** An address that could not be reached is looked up again next time. */
private val forgetUnreachable = object : EventListener() {
    override fun connectFailed(
        call: Call,
        inetSocketAddress: InetSocketAddress,
        proxy: Proxy,
        protocol: Protocol?,
        ioe: IOException,
    ) {
        FastDns.shared.forget(call.request().url.host)
    }
}

/** Fast DNS lookups with kept answers, so a new connection rarely waits for one. */
internal fun OkHttpClient.Builder.fastDns(): OkHttpClient.Builder =
    dns(FastDns.shared).eventListener(forgetUnreachable)

/** Many connections per host, kept open between scrolls, and [fastDns]. */
internal fun OkHttpClient.Builder.imageConnections(): OkHttpClient.Builder = this
    .dispatcher(
        Dispatcher().apply {
            maxRequests = IMAGE_MAX_REQUESTS
            maxRequestsPerHost = IMAGE_CONNECTIONS_PER_HOST
        },
    )
    // Idle connections stay open, so scrolling on does not start with new handshakes.
    .connectionPool(ConnectionPool(IMAGE_CONNECTIONS_PER_HOST, 5, TimeUnit.MINUTES))
    .fastDns()
