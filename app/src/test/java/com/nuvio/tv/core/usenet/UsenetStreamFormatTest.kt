package com.nuvio.tv.core.usenet

import com.nuvio.tv.core.debrid.DebridTemplateBytes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class UsenetStreamFormatTest {
    private val values = mapOf<String, Any?>(
        "stream.title" to "Movie.2024.2160p.WEB-DL.DDP5.1.H.265-GRP",
        "stream.filename" to "Movie.2024.2160p.WEB-DL.DDP5.1.H.265-GRP",
        "stream.resolution" to "4K",
        "stream.quality" to "WEB-DL",
        "stream.service" to null,
        "stream.visual" to null,
        "stream.encode" to "HEVC",
        "stream.tier" to null,
        "stream.audio" to "DD+ 5.1",
        "stream.languages" to listOf("EN", "DE"),
        "stream.size" to DebridTemplateBytes(4L * 1024 * 1024 * 1024),
        "stream.age" to "3d",
        "stream.indexer" to "NZBgeek",
    )

    @Test
    fun blankTemplatesKeepTheBuiltInText() {
        assertNull(UsenetStreamFormat.name("  ", values))
        assertNull(UsenetStreamFormat.description("", values))
    }

    @Test
    fun nameIsOneLineWithMissingFieldsLeftOut() {
        assertEquals("4K WEB-DL HEVC", UsenetStreamFormat.name(UsenetStreamFormat.NAME_TEMPLATE, values))
        assertEquals("Usenet 4K", UsenetStreamFormat.name("Usenet\n{stream.resolution}", values))
    }

    @Test
    fun descriptionDropsEmptyLines() {
        val text = UsenetStreamFormat.description("{stream.audio}\n{stream.visual}\n{stream.languages::join(' | ')} {stream.indexer}", values)
        assertEquals("DD+ 5.1\nEN | DE NZBgeek", text)
    }
}
