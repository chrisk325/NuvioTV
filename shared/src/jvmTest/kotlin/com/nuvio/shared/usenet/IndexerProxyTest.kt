package com.nuvio.shared.usenet

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

class IndexerProxyTest {
    @Test fun `reads http and socks proxies with default ports`() {
        assertEquals(IndexerProxy(IndexerProxy.Type.HTTP, "proxy.example", 3128), IndexerProxy.parse("http://proxy.example:3128"))
        assertEquals(IndexerProxy(IndexerProxy.Type.HTTP, "proxy.example", 80), IndexerProxy.parse(" HTTP://Proxy.Example/ "))
        assertEquals(IndexerProxy(IndexerProxy.Type.SOCKS5, "100.64.1.2", 1080), IndexerProxy.parse("socks5://100.64.1.2"))
        assertEquals(IndexerProxy(IndexerProxy.Type.SOCKS5, "fd00::1", 9050), IndexerProxy.parse("socks5h://[fd00::1]:9050"))
    }

    @Test fun `logins survive the round trip and never show`() {
        val proxy = IndexerProxy.parse("socks5://us%40er:p%3Ass%20w@proxy.example:1080")!!
        assertEquals("us@er", proxy.username)
        assertEquals("p:ss w", proxy.password)
        assertEquals("socks5h://us%40er:p%3Ass%20w@proxy.example:1080", proxy.url())
        assertEquals(proxy, IndexerProxy.parse(proxy.url()))
        assertEquals("socks5h://proxy.example:1080", proxy.displayName())
        assertFalse("p:ss" in proxy.displayName())
        val unicode = IndexerProxy(IndexerProxy.Type.HTTP, "p.example", 8080, "ünï", "pä:ss@/")
        assertEquals(unicode, IndexerProxy.parse(unicode.url()))
    }

    @Test fun `rejects what neither the app nor the engine can use`() {
        listOf(
            "", "proxy.example:3128", "https://proxy.example", "socks4://proxy.example", "ftp://proxy.example",
            "http://", "http://:3128", "http://proxy.example:0", "http://proxy.example:65536", "http://proxy.example:x",
            "http://proxy.example/path", "http://proxy.example?x=1", "http://proxy.example#x", "http://pro xy.example",
            "http://-proxy.example", "http://[::1", "http://[nothost]:1", "http://:pw@proxy.example", "http://u:%zz@proxy.example",
        ).forEach { assertNull(IndexerProxy.parse(it), it) }
    }

    @Test fun `settings keep only a valid proxy, in canonical form`() {
        assertEquals("socks5h://proxy.example:1080",
            UsenetConfiguration(indexerProxy = "socks5://PROXY.example").canonicalProxy().indexerProxy)
        assertEquals("", UsenetConfiguration(indexerProxy = "nonsense").canonicalProxy().indexerProxy)
        assertNull(UsenetConfiguration().proxy)
    }

    @Test fun `an unreadable proxy stops indexer traffic until replaced`() {
        val unreadable = UsenetConfiguration(proxyUnreadable = true).canonicalProxy()
        assertEquals(IndexerRoute.Unavailable, IndexerRoute.of(unreadable))
        // Other settings changing keep the stop.
        assertTrue(unreadable.copy(cacheNzb = false).canonicalProxy().proxyUnreadable)
        // A new proxy replaces it.
        val replaced = unreadable.copy(indexerProxy = "http://p.example:1").canonicalProxy()
        assertEquals(IndexerRoute.Via(IndexerProxy(IndexerProxy.Type.HTTP, "p.example", 1)), IndexerRoute.of(replaced))
        assertEquals(IndexerRoute.Direct, IndexerRoute.of(UsenetConfiguration()))
    }
}

class IndexerProxyStoreTest {
    @Test fun `the proxy lives in the secure store and survives other settings`() {
        val device = com.nuvio.shared.storage.InMemoryStore()
        val secure = com.nuvio.shared.storage.InMemoryStore()
        val store = UsenetSettingsStore(device) { secure }
        store.write(UsenetConfiguration(indexerProxy = "socks5://u:p@proxy.example:1080"))
        assertEquals("socks5h://u:p@proxy.example:1080", secure.getString("usenet.indexerProxy"))
        assertFalse(device.getString("usenet.performance.v1")!!.contains("proxy.example"))
        store.invalidate()
        assertEquals("socks5h://u:p@proxy.example:1080", store.read().indexerProxy)
        // The secret is gone (Keychain lost it): indexer traffic stops instead of going direct.
        secure.putString("usenet.indexerProxy", null)
        store.invalidate()
        assertTrue(store.read().proxyUnreadable)
        assertEquals(IndexerRoute.Unavailable, IndexerRoute.of(store.read()))
        // Turning it off clears the stop.
        store.write(store.read().copy(indexerProxy = "", proxyUnreadable = false))
        store.invalidate()
        assertEquals(IndexerRoute.Direct, IndexerRoute.of(store.read()))
    }
}
