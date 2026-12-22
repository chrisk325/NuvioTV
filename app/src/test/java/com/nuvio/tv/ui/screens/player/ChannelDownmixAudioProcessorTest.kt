package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.nuvio.tv.data.local.AudioChannels
import com.nuvio.tv.data.local.PlayerSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

class ChannelDownmixAudioProcessorTest {
    private val half = 0.70710678f

    @Test
    fun `stereo from 5_1 keeps dialogue and drops the LFE`() {
        val matrix = downmixMatrix(6, 2)!!
        // L R C LFE LS RS
        assertEquals(listOf(1f, 0f, half, 0f, half, 0f), matrix[0].toList())
        assertEquals(listOf(0f, 1f, half, 0f, 0f, half), matrix[1].toList())
    }

    @Test
    fun `5_1 from 7_1 shares the surrounds`() {
        val matrix = downmixMatrix(8, 6)!!
        assertEquals(1f, matrix[2][2])
        assertEquals(1f, matrix[3][3])
        assertEquals(listOf(0f, 0f, 0f, 0f, half, 0f, half, 0f), matrix[4].toList())
        assertEquals(listOf(0f, 0f, 0f, 0f, 0f, half, 0f, half), matrix[5].toList())
        assertNull(downmixMatrix(9, 2))
        assertNull(downmixMatrix(8, 4))
    }

    @Test
    fun `only audio with more channels than asked for is mixed`() {
        assertEquals(2, outputChannels(maxChannels = 2, input = 6))
        assertEquals(6, outputChannels(maxChannels = 6, input = 8))
        assertNull(outputChannels(maxChannels = 0, input = 8))
        assertNull(outputChannels(maxChannels = 2, input = 2))
        assertNull(outputChannels(maxChannels = 6, input = 6))
        assertNull(outputChannels(maxChannels = 8, input = 8))
    }

    @Test
    fun `dialogue in the centre comes out of both sides`() {
        val processor = ChannelDownmixAudioProcessor(2)
        processor.configure(AudioProcessor.AudioFormat(48_000, 6, C.ENCODING_PCM_FLOAT))
        processor.flush()
        val input = ByteBuffer.allocateDirect(6 * 4).order(ByteOrder.nativeOrder())
        listOf(0f, 0f, 0.5f, 0.5f, 0f, 0f).forEach(input::putFloat)
        input.flip()
        processor.queueInput(input)
        val output = processor.output.order(ByteOrder.nativeOrder())
        assertFalse(input.hasRemaining())
        assertEquals(8, output.remaining())
        assertEquals(0.5f * half, output.float, 0.0001f)
        assertEquals(0.5f * half, output.float, 0.0001f)
    }

    @Test
    fun `a set number of channels turns off what it cannot share the audio with`() {
        val settings = PlayerSettings(decoderPriority = 1, tunnelingEnabled = true)
        assertTrue(settings.effectiveTunnelingEnabled)
        assertFalse(settings.copy(audioChannels = AudioChannels.STEREO).effectiveTunnelingEnabled)
        val downmix = PlayerSettings(decoderPriority = 2, downmixEnabled = true)
        assertTrue(downmix.effectiveDownmixEnabled)
        assertFalse(downmix.copy(audioChannels = AudioChannels.SURROUND_5_1).effectiveDownmixEnabled)
        assertFalse(
            settings.copy(audioChannels = AudioChannels.STEREO, forceOpticalPassthrough = true).limitsAudioChannels
        )
    }

    private fun outputChannels(maxChannels: Int, input: Int): Int? {
        val format = ChannelDownmixAudioProcessor(maxChannels)
            .configure(AudioProcessor.AudioFormat(48_000, input, C.ENCODING_PCM_16BIT))
        return format.channelCount.takeIf { format != AudioProcessor.AudioFormat.NOT_SET }
    }
}
