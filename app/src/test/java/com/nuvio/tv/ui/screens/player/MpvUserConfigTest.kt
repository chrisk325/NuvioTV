package com.nuvio.tv.ui.screens.player

import org.junit.Assert.assertEquals
import org.junit.Test

// The same cases run against NuvioMobile's MpvUserConfig, so both apps read mpv.conf alike.
class MpvUserConfigTest {

    @Test
    fun readsKeyValueLinesFlagsQuotesAndComments() {
        val config = MpvUserConfig.parse(
            """
            # comment line
            deband=yes
            --scale = ewa_lanczossharp   # trailing comment
            interpolation
            no-sub-visibility
            sub-font="Noto Sans #1"
            title='it''s'
            alang=jpn,eng
            """.trimIndent(),
        )

        assertEquals(
            listOf(
                "deband" to "yes",
                "scale" to "ewa_lanczossharp",
                "interpolation" to "yes",
                "sub-visibility" to "no",
                "sub-font" to "Noto Sans #1",
                "title" to "it''s",
                "alang" to "jpn,eng",
            ),
            config.options,
        )
        assertEquals(emptyList<String>(), config.skippedLines)
    }

    @Test
    fun skipsProfileSectionsButKeepsDefaultSection() {
        val config = MpvUserConfig.parse(
            """
            profile=fast
            [anime]
            deband=yes
            [default]
            hwdec=no
            """.trimIndent(),
        )

        assertEquals(listOf("profile" to "fast", "hwdec" to "no"), config.options)
        assertEquals(listOf("[anime]", "deband=yes"), config.skippedLines)
    }

    @Test
    fun skipsLinesThatAreNotOptions() {
        val config = MpvUserConfig.parse("hello world\n=value\r\nvolume=80\r\n")

        assertEquals(listOf("volume" to "80"), config.options)
        assertEquals(listOf("hello world", "=value"), config.skippedLines)
    }
}
