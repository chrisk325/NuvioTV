package com.nuvio.shared.usenet

import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.test.Test

class RemuxDbTest {
    private val body = """
        [{
          "sources": [
            {"kind": "usenet", "indexer": "nzbgeek", "indexer_guid": "abc123", "filename": "Movie.2160p.mkv"},
            {"kind": "usenet", "indexer": "drunkenslug", "indexer_guid": "0123456789abcdef0123456789abcdef"}
          ],
          "tracks": [
            {"kind": "video", "codec": "hevc", "width": 3840, "height": 1600, "bit_depth": 10, "is_default": true,
             "color_transfer": "smpte2084", "dv_profile": 8, "hdr10_plus_present": false},
            {"kind": "audio", "codec": "truehd", "profile": "TrueHD + Atmos", "channels": 8, "language": "eng", "is_default": true},
            {"kind": "audio", "codec": "ac3", "channels": 6, "language": "ger"},
            {"kind": "subtitle", "codec": "subrip", "language": "eng"},
            {"kind": "subtitle", "codec": "subrip", "language": "fre", "is_external": true}
          ],
          "container": "matroska", "size": 50000000000, "extra": {"ignored": true}
        }, "junk"]
    """.trimIndent()

    @Test fun `reads versions and skips what is not one`() {
        val versions = RemuxDb.parse(body)
        assertEquals(1, versions.size)
        assertEquals(2, versions[0].sources.size)
        assertEquals("abc123", versions[0].sources[0].guid)
        assertEquals(5, versions[0].tracks.size)
        assertEquals(50_000_000_000L, versions[0].size)
        assertTrue(RemuxDb.parse("{}").isEmpty())
    }

    @Test fun `matches a release by its indexer and id`() {
        val versions = RemuxDb.parse(body)
        assertEquals(versions[0], RemuxDb.match(versions, "https://api.nzbgeek.info/api?t=get&id=ABC123&apikey=x"))
        assertEquals(versions[0], RemuxDb.match(versions,
            "https://drunkenslug.com/getnzb/0123456789abcdef0123456789abcdef.nzb&i=1&r=key"))
        assertNull(RemuxDb.match(versions, "https://api.nzbgeek.info/api?t=get&id=other"))
        assertNull(RemuxDb.match(versions, "https://unknown.example/api?t=get&id=abc123"))
        assertNull(RemuxDb.match(versions, null))
    }

    @Test fun `knows indexers by domain`() {
        assertEquals("nzbgeek", RemuxDb.indexerOf("https://api.nzbgeek.info/api"))
        assertEquals("nzbgeek", RemuxDb.indexerOf("https://nzbgeek.info/x"))
        assertNull(RemuxDb.indexerOf("https://notnzbgeek.info/x"))
        assertEquals("tabula_rasa", RemuxDb.indexerOf("https://www.tabula-rasa.pw/api"))
    }

    @Test fun `video ids`() {
        assertEquals(Triple("tt0903747", 1, 2), RemuxDb.videoOf("tt0903747:1:2"))
        assertEquals(Triple("tt0133093", null, null), RemuxDb.videoOf("tt0133093"))
        assertEquals(Triple("tt0903747", 3, 4), RemuxDb.videoOf("tt0903747", 3, 4))
        assertNull(RemuxDb.videoOf("tt0903747", 3, null))
        assertNull(RemuxDb.videoOf("kitsu:1:2"))
    }

    @Test fun `probe describes the file`() {
        val probe = RemuxDb.parse(body)[0].probe
        assertEquals(2160, probe.resolution)
        assertEquals("HEVC", probe.codec)
        assertEquals(setOf("DV", "HDR"), probe.visual)
        assertEquals(2, probe.hdrRank)
        assertTrue("ATMOS" in probe.audio && "TRUEHD" in probe.audio)
        assertEquals("TrueHD 7.1 Atmos", probe.audioLabel)
        assertEquals(setOf("en", "de"), probe.audioLanguages)
        assertEquals(setOf("en"), probe.subtitleLanguages)
        assertEquals(10, probe.bitDepth)
    }

    @Test fun `languages`() {
        assertEquals("en", RemuxDbProbe.language("eng"))
        assertEquals("de", RemuxDbProbe.language("ger"))
        assertEquals("pt", RemuxDbProbe.language("pt-BR"))
        assertNull(RemuxDbProbe.language("und"))
        assertNull(RemuxDbProbe.language(null))
    }

    @Test fun `urls`() {
        assertTrue(isValidRemuxDbUrl(""))
        assertTrue(isValidRemuxDbUrl("https://remuxdb.example"))
        assertTrue(isValidRemuxDbUrl("http://192.168.1.2:8080/"))
        assertFalse(isValidRemuxDbUrl("ftp://remuxdb.example"))
        assertFalse(isValidRemuxDbUrl("https://remuxdb.example/?x=1"))
        assertFalse(isValidRemuxDbUrl("remuxdb.example"))
    }

    @Test fun `repair progress`() {
        val p = UsenetRepairProgress.parse("""{"progress":{"stage":"recovery","done":25,"total":100},"queued":false,"finished":false}""")!!
        assertEquals("recovery", p.stage)
        assertEquals(0.25, p.fraction)
        assertFalse(p.finished)
        assertTrue(p.message.endsWith("25%"))
        assertTrue(UsenetRepairProgress.parse("""{"queued":true}""")!!.message.startsWith("Missing articles found"))
    }

    @Test fun `probe overrides release facts`() {
        val probe = RemuxDb.parse(body)[0].probe
        val release = UsenetRelease("Movie.2019.1080p.WEB-DL.DDP5.1.x264-GRP", "https://api.nzbgeek.info/api?t=get&id=abc123").withRemuxDb(probe)
        assertEquals(2160, release.resolution)
        assertEquals("HEVC", release.facts.codec)
        assertEquals("TrueHD 7.1 Atmos", release.labels.audio)
        assertEquals(setOf("en", "de"), release.audioLanguages)
    }
}
