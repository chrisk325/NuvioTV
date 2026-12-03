package com.nuvio.tv.core.usenet

import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.Base64
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class IndexerProxyHttpTest {
    private fun client(proxy: IndexerProxy?) = OkHttpClient.Builder().connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(5, TimeUnit.SECONDS).indexerProxy(proxy).build()

    private fun OkHttpClient.get(url: String) = newCall(Request.Builder().url(url).build()).execute().use { it.code to it.body!!.string() }

    @Test fun `an http proxy receives the request and answers a challenge with the login`() {
        MockWebServer().use { proxy ->
            proxy.enqueue(MockResponse().setResponseCode(407).addHeader("Proxy-Authenticate", "Basic realm=\"p\""))
            proxy.enqueue(MockResponse().setBody("caps"))
            val via = IndexerProxy(IndexerProxy.Type.HTTP, proxy.hostName, proxy.port, "me", "pä ss")
            assertEquals(200 to "caps", client(via).get("http://indexer.example/api?t=caps"))
            val first = proxy.takeRequest()
            assertEquals("indexer.example", first.requestUrl!!.host)
            assertNull(first.getHeader("Proxy-Authorization"))
            val second = proxy.takeRequest()
            assertEquals("Basic " + Base64.getEncoder().encodeToString("me:pä ss".toByteArray()), second.getHeader("Proxy-Authorization"))
        }
    }

    @Test fun `a refused proxy login is not retried`() {
        MockWebServer().use { proxy ->
            repeat(3) { proxy.enqueue(MockResponse().setResponseCode(407)) }
            val via = IndexerProxy(IndexerProxy.Type.HTTP, proxy.hostName, proxy.port, "me", "wrong")
            assertEquals(407, client(via).get("http://indexer.example/api").first)
            assertEquals(2, proxy.requestCount)
        }
    }

    @Test fun `an unreachable proxy fails without a direct request`() {
        MockWebServer().use { indexer ->
            indexer.enqueue(MockResponse().setBody("direct"))
            val closed = ServerSocket(0).use { it.localPort }
            for (type in IndexerProxy.Type.entries) {
                try {
                    client(IndexerProxy(type, "127.0.0.1", closed)).get(indexer.url("/api").toString())
                    fail("$type reached the indexer")
                } catch (_: IOException) {
                }
            }
            assertEquals(0, indexer.requestCount)
        }
    }

    @Test fun `socks5 sends the indexer's name, with the login, and never resolves it`() {
        MockWebServer().use { indexer ->
            indexer.enqueue(MockResponse().setBody("caps"))
            FakeSocks(indexer.port, login = "me" to "pw").use { socks ->
                val via = IndexerProxy(IndexerProxy.Type.SOCKS5, "127.0.0.1", socks.port, "me", "pw")
                // .invalid never resolves: only the proxy may handle it.
                assertEquals(200 to "caps", client(via).get("http://indexer.invalid:8080/api?t=caps"))
                assertEquals("indexer.invalid:8080", socks.asked)
            }
        }
    }

    @Test fun `socks5 refuses a login the proxy rejects`() {
        MockWebServer().use { indexer ->
            FakeSocks(indexer.port, login = "me" to "pw").use { socks ->
                try {
                    client(IndexerProxy(IndexerProxy.Type.SOCKS5, "127.0.0.1", socks.port, "me", "nope")).get("http://indexer.invalid/api")
                    fail("login accepted")
                } catch (e: IOException) {
                    assertTrue(e.toString(), e is IndexerProxyException)
                }
            }
            assertEquals(0, indexer.requestCount)
        }
    }

    @Test fun `socks5 connects to an address literal by address`() {
        MockWebServer().use { indexer ->
            indexer.enqueue(MockResponse().setBody("ok"))
            FakeSocks(indexer.port).use { socks ->
                assertEquals(200 to "ok", client(IndexerProxy(IndexerProxy.Type.SOCKS5, "127.0.0.1", socks.port)).get("http://10.1.2.3:81/"))
                assertEquals("10.1.2.3:81", socks.asked)
            }
        }
    }

    @Test fun `clients for different socks proxies never share connections`() {
        val a = OkHttpClient().newBuilder().indexerProxy(IndexerProxy(IndexerProxy.Type.SOCKS5, "a.example", 1)).build()
        val b = a.newBuilder().indexerProxy(IndexerProxy(IndexerProxy.Type.SOCKS5, "b.example", 1)).build()
        assertTrue(a.dns !== b.dns)
    }

    /** A SOCKS5 server that connects every request to localhost:[targetPort] and remembers what was asked for. */
    private class FakeSocks(private val targetPort: Int, private val login: Pair<String, String>? = null) : AutoCloseable {
        private val server = ServerSocket(0, 50, InetAddress.getLoopbackAddress())
        val port: Int get() = server.localPort
        @Volatile var asked: String? = null

        init {
            thread(isDaemon = true) {
                while (!server.isClosed) {
                    val client = try { server.accept() } catch (_: IOException) { break }
                    thread(isDaemon = true) { runCatching { client.use(::serve) } }
                }
            }
        }

        private fun serve(client: Socket) {
            val input = DataInputStream(client.getInputStream())
            val output = client.getOutputStream()
            check(input.readUnsignedByte() == 5)
            val methods = ByteArray(input.readUnsignedByte()).also(input::readFully)
            if (login != null) {
                check(2.toByte() in methods)
                output.write(byteArrayOf(5, 2))
                check(input.readUnsignedByte() == 1)
                val user = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                val password = String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                val ok = user == login.first && password == login.second
                output.write(byteArrayOf(1, if (ok) 0 else 1))
                if (!ok) return
            } else {
                output.write(byteArrayOf(5, 0))
            }
            check(input.readUnsignedByte() == 5 && input.readUnsignedByte() == 1)
            input.readUnsignedByte()
            val host = when (input.readUnsignedByte()) {
                1 -> ByteArray(4).also(input::readFully).joinToString(".") { (it.toInt() and 0xff).toString() }
                3 -> String(ByteArray(input.readUnsignedByte()).also(input::readFully))
                else -> error("unexpected address type")
            }
            asked = "$host:${input.readUnsignedShort()}"
            Socket(InetAddress.getLoopbackAddress(), targetPort).use { upstream ->
                output.write(byteArrayOf(5, 0, 0, 1, 127, 0, 0, 1, 0, 0))
                val pump = thread(isDaemon = true) { runCatching { client.getInputStream().copyTo(upstream.getOutputStream()) } }
                runCatching { upstream.getInputStream().copyTo(output) }
                pump.interrupt()
            }
        }

        override fun close() = server.close()
    }
}
