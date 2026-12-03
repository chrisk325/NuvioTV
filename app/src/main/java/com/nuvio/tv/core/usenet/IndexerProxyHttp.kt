package com.nuvio.tv.core.usenet

import java.io.DataInputStream
import java.io.IOException
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.SocketAddress
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory
import okhttp3.Authenticator
import okhttp3.Credentials
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request

/** The indexer proxy could not be used. Requests never fall back to a direct connection. */
internal class IndexerProxyException(message: String) : IOException(message)

/**
 * Sends every request of this client through [proxy]; with none, the client is unchanged.
 * Nothing here falls back to a direct connection: a proxy that cannot be reached fails the request.
 */
internal fun OkHttpClient.Builder.indexerProxy(proxy: IndexerProxy?): OkHttpClient.Builder {
    proxy ?: return this
    return when (proxy.type) {
        IndexerProxy.Type.HTTP -> {
            proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved(proxy.host, proxy.port)))
            if (proxy.hasCredentials) proxyAuthenticator(basicProxyAuthenticator(proxy)) else this
        }
        // OkHttp's own SOCKS support goes through java.net, which reads credentials from the
        // process-wide Authenticator. A socket of our own keeps the login with this client.
        IndexerProxy.Type.SOCKS5 -> proxy(Proxy.NO_PROXY).dns(ProxyResolvedDns()).socketFactory(Socks5SocketFactory(proxy))
    }
}

private fun basicProxyAuthenticator(proxy: IndexerProxy) = Authenticator { _, response ->
    // Asked once, preemptively for CONNECT; a second 407 means the login was refused.
    if (response.request.header("Proxy-Authorization") != null) null
    else response.request.newBuilder()
        .header("Proxy-Authorization", Credentials.basic(proxy.username, proxy.password, Charsets.UTF_8))
        .build()
}

/**
 * Hands OkHttp an address that only carries the name, so the SOCKS proxy resolves it and the
 * device never looks the indexer up. 0.0.0.0 is never dialled: [Socks5Socket] sends the name.
 * One per client: OkHttp pools connections by Dns among other things, not by socket factory, so
 * a shared instance would let a client reuse connections another SOCKS proxy opened.
 */
internal class ProxyResolvedDns : Dns {
    override fun lookup(hostname: String): List<InetAddress> =
        listOf(InetAddress.getByAddress(hostname, byteArrayOf(0, 0, 0, 0)))
}

internal class Socks5SocketFactory(private val proxy: IndexerProxy) : SocketFactory() {
    override fun createSocket(): Socket = Socks5Socket(proxy)
    override fun createSocket(host: String?, port: Int): Socket = unsupported()
    override fun createSocket(host: String?, port: Int, localHost: InetAddress?, localPort: Int): Socket = unsupported()
    override fun createSocket(host: InetAddress?, port: Int): Socket = unsupported()
    override fun createSocket(address: InetAddress?, port: Int, localAddress: InetAddress?, localPort: Int): Socket = unsupported()
    private fun unsupported(): Nothing = throw UnsupportedOperationException("Connect through connect()")
}

/** A socket whose connect() reaches the target through a SOCKS5 proxy (RFC 1928, RFC 1929 login). */
internal class Socks5Socket(private val proxy: IndexerProxy) : Socket() {
    override fun connect(endpoint: SocketAddress?, timeout: Int) {
        val target = endpoint as? InetSocketAddress ?: throw IllegalArgumentException("Unsupported address")
        try {
            super.connect(InetSocketAddress(proxy.host, proxy.port), timeout)
        } catch (e: IOException) {
            throw IndexerProxyException("Could not reach the SOCKS proxy")
        }
        val previous = soTimeout
        // The handshake is bounded like the connection it stands in for.
        soTimeout = if (timeout > 0) timeout else HANDSHAKE_TIMEOUT_MS
        try {
            handshake(target)
        } catch (e: IOException) {
            close()
            throw e as? IndexerProxyException ?: IndexerProxyException("The SOCKS proxy did not answer")
        }
        soTimeout = previous
    }

    private fun handshake(target: InetSocketAddress) {
        val output = getOutputStream()
        val input = DataInputStream(getInputStream())
        val login = proxy.hasCredentials
        output.write(if (login) byteArrayOf(5, 2, 0, 2) else byteArrayOf(5, 1, 0))
        output.flush()
        if (input.readUnsignedByte() != 5) throw IndexerProxyException("Not a SOCKS5 proxy")
        when (input.readUnsignedByte()) {
            0 -> Unit
            2 -> {
                if (!login) throw IndexerProxyException("The SOCKS proxy requires a login")
                val user = proxy.username.toByteArray(Charsets.UTF_8)
                val password = proxy.password.toByteArray(Charsets.UTF_8)
                output.write(byteArrayOf(1, user.size.toByte()) + user + byteArrayOf(password.size.toByte()) + password)
                output.flush()
                input.readUnsignedByte()
                if (input.readUnsignedByte() != 0) throw IndexerProxyException("The SOCKS proxy refused the login")
            }
            else -> throw IndexerProxyException("The SOCKS proxy offers no usable login method")
        }
        val port = byteArrayOf((target.port shr 8).toByte(), target.port.toByte())
        // The name OkHttp asked for, never a reverse lookup of an address.
        val host = target.hostString
        // OkHttp skips DNS for an address literal; anything else came from ProxyResolvedDns.
        val literal = target.address?.takeIf { isLiteral(host) }
        val destination = when (literal) {
            is Inet4Address -> byteArrayOf(1) + literal.address
            is Inet6Address -> byteArrayOf(4) + literal.address
            else -> {
                val name = host.toByteArray(Charsets.US_ASCII)
                if (name.isEmpty() || name.size > 255) throw IndexerProxyException("Invalid target name")
                byteArrayOf(3, name.size.toByte()) + name
            }
        }
        output.write(byteArrayOf(5, 1, 0) + destination + port)
        output.flush()
        if (input.readUnsignedByte() != 5) throw IndexerProxyException("Not a SOCKS5 proxy")
        val reply = input.readUnsignedByte()
        if (reply != 0) throw IndexerProxyException("The SOCKS proxy refused the connection ($reply)")
        input.readUnsignedByte()
        val bound = when (input.readUnsignedByte()) {
            1 -> 4
            4 -> 16
            3 -> input.readUnsignedByte()
            else -> throw IndexerProxyException("Invalid SOCKS reply")
        }
        input.readFully(ByteArray(bound + 2))
    }

    private fun isLiteral(host: String) = host.isNotEmpty() && (host.all { it.isDigit() || it == '.' } || ':' in host)

    private companion object {
        const val HANDSHAKE_TIMEOUT_MS = 15_000
    }
}

/**
 * Opens a connection to [indexer]'s host through [proxy] and asks for its front page: no API
 * key, path or third-party service is involved. True when the host answered at all. Blocking.
 */
internal fun testIndexerProxy(proxy: IndexerProxy, indexer: UsenetIndexer, agent: String): Boolean {
    val root = indexer.apiUrl.trim().toHttpUrlOrNull()?.newBuilder()?.encodedPath("/")?.query(null)?.fragment(null)
        ?.username("")?.password("")?.build() ?: return false
    val client = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS)
        .callTimeout(20, TimeUnit.SECONDS).followRedirects(false).followSslRedirects(false)
        .indexerProxy(proxy).build()
    return try {
        client.newCall(Request.Builder().url(root).head().header(USER_AGENT, agent).build()).execute().use { true }
    } catch (e: IOException) {
        false
    } finally {
        client.dispatcher.executorService.shutdown()
        client.connectionPool.evictAll()
    }
}
