package com.nuvio.tv.ui.screens.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.roundToInt

/**
 * Mixes surround sound with more than [maxChannels] channels down to stereo or 5.1, whichever decoder
 * it came from. Anything else passes through untouched, and so does everything when [maxChannels] is 0.
 */
internal class ChannelDownmixAudioProcessor(private val maxChannels: Int) : BaseAudioProcessor() {

    private var matrix = emptyArray<FloatArray>()
    private var input = FloatArray(0)
    private var mixed = FloatArray(0)
    private val limiter = PeakLimiter()

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        val channels = inputAudioFormat.channelCount
        val isPcm = inputAudioFormat.encoding == C.ENCODING_PCM_16BIT ||
            inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        if (!isPcm || maxChannels == 0 || channels <= maxChannels) return AudioProcessor.AudioFormat.NOT_SET
        val mix = downmixMatrix(channels, if (maxChannels < 6) 2 else 6)
            ?: return AudioProcessor.AudioFormat.NOT_SET
        matrix = mix
        input = FloatArray(channels)
        mixed = FloatArray(mix.size)
        limiter.configure(inputAudioFormat.sampleRate)
        return AudioProcessor.AudioFormat(inputAudioFormat.sampleRate, mix.size, inputAudioFormat.encoding)
    }

    override fun queueInput(inputBuffer: ByteBuffer) {
        val isFloat = inputAudioFormat.encoding == C.ENCODING_PCM_FLOAT
        val frames = inputBuffer.remaining() / inputAudioFormat.bytesPerFrame
        if (frames == 0) return
        val source = inputBuffer.order(ByteOrder.nativeOrder())
        val output = replaceOutputBuffer(frames * outputAudioFormat.bytesPerFrame).order(ByteOrder.nativeOrder())
        repeat(frames) {
            for (channel in input.indices) {
                val sample = if (isFloat) source.float else source.short / PCM16_SCALE
                input[channel] = if (sample.isFinite()) sample else 0f
            }
            var peak = 0f
            for (channel in mixed.indices) {
                val shares = matrix[channel]
                var sum = 0f
                for (from in input.indices) sum += shares[from] * input[from]
                mixed[channel] = sum
                peak = max(peak, abs(sum))
            }
            val gain = limiter.gainFor(peak)
            for (sample in mixed) {
                val limited = (sample * gain).coerceIn(-1f, 1f)
                if (isFloat) {
                    output.putFloat(limited)
                } else {
                    output.putShort((limited * Short.MAX_VALUE).roundToInt().toShort())
                }
            }
        }
        output.flip()
    }

    override fun onFlush() {
        limiter.reset()
    }

    private companion object {
        const val PCM16_SCALE = 32768f
    }
}

private enum class ChannelRole { L, R, C, LFE, LS, RS, BC, TFL, TFR, TBL, TBR }

private val five =
    listOf(ChannelRole.L, ChannelRole.R, ChannelRole.C, ChannelRole.LFE, ChannelRole.LS, ChannelRole.RS)
private val tops = listOf(ChannelRole.TFL, ChannelRole.TFR, ChannelRole.TBL, ChannelRole.TBR)

/**
 * What each channel of Android's PCM layouts is, by channel count, in the order ExoPlayer's decoders
 * hand them over. 7.1 carries its side and back pairs as two pairs of surrounds.
 */
private val channelRoles: Map<Int, List<ChannelRole>> = mapOf(
    3 to listOf(ChannelRole.L, ChannelRole.R, ChannelRole.C),
    4 to listOf(ChannelRole.L, ChannelRole.R, ChannelRole.LS, ChannelRole.RS),
    5 to listOf(ChannelRole.L, ChannelRole.R, ChannelRole.C, ChannelRole.LS, ChannelRole.RS),
    6 to five,
    7 to five + ChannelRole.BC,
    8 to five + listOf(ChannelRole.LS, ChannelRole.RS),
    10 to five + tops,
    12 to five + listOf(ChannelRole.LS, ChannelRole.RS) + tops
)

private const val HALF_POWER = 0.70710678f

/**
 * The matrix mixing [channels] down to [outputs] (2 for stereo, 6 for 5.1), as in the mobile app: row
 * `o` holds each input channel's share of output `o`. The centre, where surround sound puts dialogue,
 * goes into both sides of stereo at equal power; the LFE is left out of stereo. Null for a layout it
 * doesn't know or another target.
 */
internal fun downmixMatrix(channels: Int, outputs: Int): Array<FloatArray>? {
    if (outputs != 2 && outputs != 6) return null
    val roles = channelRoles[channels] ?: return null
    val surroundOutput = outputs == 6
    val matrix = Array(outputs) { FloatArray(channels) }
    // One pair of surrounds goes straight into 5.1's; two (7.1's sides and backs) share it.
    val surround = if (surroundOutput && roles.count { it == ChannelRole.LS } == 1) 1f else HALF_POWER
    val left = if (surroundOutput) 4 else 0
    val right = if (surroundOutput) 5 else 1
    val rear = if (surroundOutput) HALF_POWER else 0.5f
    roles.forEachIndexed { index, role ->
        when (role) {
            ChannelRole.L -> matrix[0][index] = 1f
            ChannelRole.R -> matrix[1][index] = 1f
            ChannelRole.C -> if (surroundOutput) {
                matrix[2][index] = 1f
            } else {
                matrix[0][index] = HALF_POWER
                matrix[1][index] = HALF_POWER
            }
            ChannelRole.LFE -> if (surroundOutput) matrix[3][index] = 1f
            ChannelRole.LS -> matrix[left][index] = surround
            ChannelRole.RS -> matrix[right][index] = surround
            ChannelRole.BC -> {
                matrix[left][index] = rear
                matrix[right][index] = rear
            }
            ChannelRole.TFL -> matrix[0][index] = HALF_POWER
            ChannelRole.TFR -> matrix[1][index] = HALF_POWER
            ChannelRole.TBL -> matrix[left][index] = rear
            ChannelRole.TBR -> matrix[right][index] = rear
        }
    }
    return matrix
}
