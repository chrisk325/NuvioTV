package com.nuvio.tv.ui.screens.stream

import com.nuvio.tv.core.player.StreamAutoPlayPolicy
import com.nuvio.tv.core.player.StreamAutoPlaySelector
import com.nuvio.tv.data.local.PlayerSettings
import com.nuvio.tv.data.local.StreamAutoPlayMode
import com.nuvio.tv.data.local.StreamAutoPlaySource
import com.nuvio.tv.domain.model.Stream
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartAutoPlayTest {
    private val tv4k = SmartDeviceProfile(
        lines = 2160,
        hdrFormats = setOf(SmartHdr.HDR10),
        hevcHardware = true,
        av1Hardware = false,
        memoryMb = 4000,
        languages = listOf("en")
    )
    private val tv1080 = tv4k.copy(lines = 1080, hdrFormats = emptySet())

    private val hd = stream("Movie 720p WEB-DL H264 2 GB")
    private val fullHd = stream("Movie 1080p WEB-DL H264 6 GB")
    private val uhd = stream("Movie 2160p WEB-DL HEVC HDR10 18 GB")
    private val cam = stream("Movie 1080p HDCAM 2 GB")

    @Test
    fun `picks the sharpest the TV can show, not the first`() {
        assertEquals(uhd, pick(listOf(hd, fullHd, uhd)))
        assertEquals(fullHd, pick(listOf(hd, uhd, fullHd), device = tv1080))
    }

    @Test
    fun `the highest resolution moves the pick both ways`() {
        assertEquals(fullHd, pick(listOf(uhd, fullHd), SmartStreamSettings(resolutionLimit = SmartResolutionLimit.P1080)))
        assertEquals(
            uhd,
            pick(listOf(fullHd, uhd), SmartStreamSettings(resolutionLimit = SmartResolutionLimit.P4K), tv1080)
        )
    }

    @Test
    fun `filters apply, and nothing left means nothing is started`() {
        val only720 = SmartStreamSettings(filters = SmartStreamFilters(resolutions = setOf(SmartResolution.HD720)))
        assertEquals(hd, pick(listOf(uhd, fullHd, hd), only720))
        assertNull(pick(listOf(uhd, fullHd), only720))
    }

    @Test
    fun `cams are never started, even when the list shows them`() {
        val showingCams = SmartStreamSettings(filters = SmartStreamFilters(hideLowQuality = false))
        assertNull(pick(listOf(cam), showingCams))
        assertEquals(hd, pick(listOf(cam, hd), showingCams))
    }

    @Test
    fun `the selector hands smart mode only playable streams from the chosen add-ons`() {
        val external = stream("Movie 2160p", url = null).copy(externalUrl = "https://example.com/page")
        val other = uhd.copy(addonName = "Other")
        val selected = StreamAutoPlaySelector.selectAutoPlayStream(
            streams = listOf(external, other, hd, fullHd),
            mode = StreamAutoPlayMode.SMART,
            regexPattern = "",
            source = StreamAutoPlaySource.ALL_SOURCES,
            installedAddonNames = setOf("Test", "Other"),
            selectedAddons = setOf("Test"),
            selectedPlugins = emptySet(),
            smartPick = { pick(it) }
        )
        assertEquals(fullHd, selected)
    }

    @Test
    fun `smart mode counts as auto-play`() {
        assertTrue(StreamAutoPlayPolicy.isEffectivelyEnabled(PlayerSettings(streamAutoPlayMode = StreamAutoPlayMode.SMART)))
    }

    @Test
    fun `a saved binge group does not auto-play while auto-play is off`() {
        val off = PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            streamReuseLastLinkEnabled = false,
            streamAutoPlayPreferBingeGroupForNextEpisode = true,
            streamAutoPlayReuseBingeGroup = true
        )
        assertEquals(false, StreamAutoPlayPolicy.isEffectivelyEnabled(off))
        assertEquals(false, StreamAutoPlayPolicy.reusesBingeGroup(off))
        assertTrue(StreamAutoPlayPolicy.reusesBingeGroup(off.copy(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM)))
    }

    @Test
    fun `the next episode does not start by itself while auto-play is off`() {
        val off = PlayerSettings(
            streamAutoPlayMode = StreamAutoPlayMode.MANUAL,
            streamAutoPlayNextEpisodeEnabled = true
        )
        val on = off.copy(streamAutoPlayMode = StreamAutoPlayMode.FIRST_STREAM)
        assertEquals(false, StreamAutoPlayPolicy.autoPlaysNextEpisode(off, isCloudLibrary = false))
        assertTrue(StreamAutoPlayPolicy.autoPlaysNextEpisode(off, isCloudLibrary = true))
        assertTrue(StreamAutoPlayPolicy.autoPlaysNextEpisode(on, isCloudLibrary = false))
    }

    @Test
    fun `filters survive being saved`() {
        val filters = SmartStreamFilters(
            resolutions = setOf(SmartResolution.UHD4K),
            hdr = setOf(SmartHdrFilter.SDR),
            codecs = setOf(SmartCodec.HEVC),
            audio = setOf(SmartAudio.ATMOS),
            sources = setOf(SmartSource.REMUX),
            maxSizeGb = 20,
            instantOnly = true,
            hideLowQuality = false
        )
        assertEquals(filters, SmartStreamFilters.decode(SmartStreamFilters.encode(filters)))
        assertEquals(SmartStreamFilters(), SmartStreamFilters.decode(null))
    }

    private fun pick(
        streams: List<Stream>,
        settings: SmartStreamSettings = SmartStreamSettings(),
        device: SmartDeviceProfile = tv4k
    ) = SmartAutoPlay.pick(streams, settings, device, isEpisode = false)

    private fun stream(name: String, url: String? = "https://example.com/${name.hashCode()}.mkv") = Stream(
        name = name,
        title = null,
        description = null,
        url = url,
        ytId = null,
        infoHash = null,
        fileIdx = null,
        externalUrl = null,
        behaviorHints = null,
        addonName = "Test",
        addonLogo = null
    )
}
