package com.nuvio.shared.usenet

import java.security.MessageDigest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.test.assertFalse

class UsenetProtocolTest {
    private val indexer = UsenetIndexer(id = "i1", name = "geek", apiUrl = "https://api.example.org/", apiKey = "KEY123456", apiPath = "/api")

    @Test
    fun sha256MatchesJdk() {
        for (text in listOf("", "abc", "a".repeat(55), "a".repeat(56), "a".repeat(64), "héllo wörld".repeat(20))) {
            val jdk = MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") { "%02x".format(it) }
            assertEquals(jdk, Sha256.hex(text))
        }
    }

    @Test
    fun endpointAppendsPathOnce() {
        assertEquals("https://api.example.org/api", indexer.endpoint)
        assertEquals("https://api.example.org/api", indexer.copy(apiUrl = "https://api.example.org/api").endpoint)
        assertEquals("http://prowlarr.local:9696/1/api", indexer.copy(apiUrl = "http://prowlarr.local:9696/1").endpoint)
    }

    @Test
    fun parsesResults() {
        val xml = """<?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0" xmlns:newznab="http://www.newznab.com/DTD/2010/feeds/attributes/">
            <channel><newznab:response offset="0" total="2"/>
            <item><title>Movie.Name.2010.1080p.BluRay.x264-GRP</title>
              <link>https://api.example.org/getnzb/abc.nzb?apikey=KEY123456</link>
              <pubDate>Tue, 03 Jun 2025 10:00:00 +0000</pubDate>
              <enclosure url="https://api.example.org/getnzb/abc.nzb?i=1&amp;r=KEY123456" length="123" type="application/x-nzb"/>
              <newznab:attr name="size" value="9000000000"/>
            </item>
            <item><title><![CDATA[Other & Name 2011 720p]]></title><link>/getnzb/def.nzb</link>
              <newznab:attr name="password" value="1"/></item>
            </channel></rss>"""
        val page = NewznabProtocol.releases(xml, indexer)
        assertEquals(2, page.total)
        assertEquals(2, page.releases.size)
        val first = page.releases[0]
        assertEquals("https://api.example.org/getnzb/abc.nzb?i=1&r=KEY123456", first.nzbUrl)
        assertEquals(9000000000, first.size)
        assertEquals(1748944800000, first.publishedAt)
        assertEquals(1080, first.resolution)
        assertEquals("Other & Name 2011 720p", page.releases[1].title)
        assertEquals("https://api.example.org/getnzb/def.nzb", page.releases[1].nzbUrl)
        assertTrue(page.releases[1].passworded)
    }

    @Test
    fun capsAndErrors() {
        val caps = NewznabProtocol.capabilities("""<caps><limits max="60" default="50"/><searching>
            <search available="yes" supportedParams="q"/><tv-search available="yes" supportedParams="q,season,ep,tvdbid"/>
            <movie-search available="no" supportedParams="q,imdbid"/></searching></caps>""")
        assertEquals(60, caps.limit)
        assertEquals(setOf("q", "season", "ep", "tvdbid"), caps.tvParams)
        assertEquals(emptySet(), caps.movieParams)
        assertFailsWith<NewznabAuthException> { NewznabProtocol.capabilities("""<error code="100" description="bad key"/>""") }
    }

    @Test
    fun searchUrlAndMatching() {
        val caps = NewznabCapabilities()
        val url = NewznabProtocol.searchUrl(indexer, UsenetSearchRequest(imdbId = "tt0111161", season = 1, episode = 2, series = true), caps)!!
        assertEquals("tvsearch", url.parameters["t"])
        assertEquals("0111161", url.parameters["imdbid"])
        assertEquals("2", url.parameters["ep"])
        val request = UsenetSearchRequest(title = "The Rookie", season = 1, episode = 2, series = true)
        assertTrue(NewznabProtocol.matches(UsenetRelease("The.Rookie.S01E02.1080p.WEB-DL", "u1"), request, idSearch = false))
        assertFalse(NewznabProtocol.matches(UsenetRelease("The.Rookie.Feds.S01E02.1080p", "u2"), request, idSearch = false))
        assertFalse(NewznabProtocol.matches(UsenetRelease("The.Rookie.S01E03.1080p", "u3"), request, idSearch = false))
        assertEquals(listOf(1, 2, 3), NewznabProtocol.packSeasons("Show.S01-S03.1080p"))
        assertEquals("amelie", NewznabProtocol.releaseSpelling("Amélie").lowercase())
        assertEquals("Koenig", NewznabProtocol.releaseSpelling("König"))
    }

    @Test
    fun providerUrl() {
        val p = UsenetProvider(name = "a", host = "news.example.com", username = "me", password = "p@ss word", connections = 30)
        assertEquals("nntps://me:p%40ss%20word@news.example.com:563/30?priority=1", p.serverUrl())
        assertEquals("news.example.com:563\nme", providerAccount(p.serverUrl()))
    }
}
