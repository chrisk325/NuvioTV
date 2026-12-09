package com.nuvio.shared.usenet

import java.security.MessageDigest
import kotlin.test.*


class TorznabProtocolTest {
    private fun assertNull(value: Any?) = kotlin.test.assertNull(value)
    private val indexer = UsenetIndexer(id = "tz", name = "Jackett", apiUrl = "http://jackett.test:9117/api/v2.0/indexers/all/results/torznab",
        apiKey = "key", apiPath = "/api", protocol = IndexerProtocol.TORZNAB)
    private val hash = "0123456789abcdef0123456789abcdef01234567"

    private fun feed(items: String) = """<?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0" xmlns:torznab="http://torznab.com/schemas/2015/feed">
          <channel><title>Jackett</title>$items</channel>
        </rss>"""

    @Test fun `a torznab item gives its info hash, magnet, size and seeders`() {
        val magnet = "magnet:?xt=urn:btih:${hash.uppercase()}&dn=Movie&tr=udp%3A%2F%2Ftracker.test%3A1337%2Fannounce"
        val page = NewznabProtocol.releases(feed("""
            <item>
              <title>Movie.2020.1080p.BluRay.x264-GRP</title>
              <link>http://jackett.test:9117/dl/abc?jackett_apikey=key</link>
              <size>2147483648</size>
              <pubDate>Mon, 01 Jun 2020 10:00:00 +0000</pubDate>
              <enclosure url="http://jackett.test:9117/dl/abc?jackett_apikey=key" length="2147483648" type="application/x-bittorrent" />
              <torznab:attr name="seeders" value="42" />
              <torznab:attr name="magneturl" value="${magnet.replace("&", "&amp;")}" />
            </item>"""), indexer)
        val release = page.releases.single()
        assertEquals(hash, release.infoHash)
        assertEquals(magnet, release.magnetUri)
        assertEquals(magnet, release.nzbUrl)
        assertEquals(2147483648L, release.size)
        assertEquals(42, release.seeders)
        assertEquals(listOf("udp://tracker.test:1337/announce"), TorznabProtocol.magnetTrackers(release.magnetUri))
    }

    @Test fun `an infohash attribute wins and a torrent link alone is kept for reading`() {
        val page = NewznabProtocol.releases(feed("""
            <item>
              <title>Show.S01E02.720p.WEB-GRP</title>
              <link>http://jackett.test:9117/dl/one</link>
              <enclosure url="http://jackett.test:9117/dl/one" type="application/x-bittorrent" />
              <torznab:attr name="infohash" value="$hash" />
            </item>
            <item>
              <title>Show.S01E02.1080p.WEB-GRP</title>
              <enclosure url="/dl/two" type="application/x-bittorrent" length="1000" />
            </item>"""), indexer)
        assertEquals(hash, page.releases[0].infoHash)
        assertNull(page.releases[1].infoHash)
        assertEquals("http://jackett.test:9117/dl/two", page.releases[1].nzbUrl)
        assertEquals(1000L, page.releases[1].size)
    }

    @Test fun `a newznab indexer still ignores torrent enclosures`() {
        val page = NewznabProtocol.releases(feed("""
            <item><title>Movie.2020.1080p</title>
              <enclosure url="http://jackett.test/dl/x" type="application/x-bittorrent" /></item>"""),
            indexer.copy(protocol = IndexerProtocol.NEWZNAB))
        assertTrue(page.releases.isEmpty())
    }

    @Test fun `magnet hashes are read in hex and base32`() {
        assertEquals(hash, TorznabProtocol.magnetInfoHash("magnet:?xt=urn:btih:$hash"))
        // 20 zero bytes in base32.
        assertEquals("0".repeat(40), TorznabProtocol.magnetInfoHash("magnet:?dn=x&xt=urn:btih:" + "A".repeat(32)))
        assertNull(TorznabProtocol.magnetInfoHash("magnet:?xt=urn:sha1:$hash"))
        assertNull(TorznabProtocol.magnetInfoHash("http://example.test/file.torrent"))
    }

    @Test fun `a torrent file's info hash is the sha1 of its info dictionary`() {
        val info = "d6:lengthi12345e4:name9:movie.mkv12:piece lengthi16384e6:pieces20:${"x".repeat(20)}e"
        val torrent = "d8:announce22:http://tracker.test/an4:info${info}e".toByteArray(Charsets.ISO_8859_1)
        val expected = MessageDigest.getInstance("SHA-1").digest(info.toByteArray(Charsets.ISO_8859_1))
            .joinToString("") { "%02x".format(it) }
        assertEquals(expected, TorznabProtocol.torrentInfoHash(torrent))
        assertNull(TorznabProtocol.torrentInfoHash("not a torrent".toByteArray()))
        assertNull(TorznabProtocol.torrentInfoHash("d4:infod".toByteArray()))
    }
}
