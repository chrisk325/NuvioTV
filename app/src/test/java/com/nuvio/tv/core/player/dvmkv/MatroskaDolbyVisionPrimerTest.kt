package com.nuvio.tv.core.player.dvmkv

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorInput
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.ByteArrayOutputStream

@UnstableApi
class MatroskaDolbyVisionPrimerTest {

    @Test
    fun `eligible DV8 track keeps same source IDR without consuming the first sample`() {
        val idr = byteArrayOf(0x28, 1, -128, 42)
        val rpu = byteArrayOf(0x7c, 1, 99)
        val mkv = buildMinimalHevcDvMkv(
            byteArrayOf(1, 0, 0x10, 0x1e, 0x10),
            lengthDelimited(idr, rpu), lengthDelimited(byteArrayOf(2, 1, -128, 33)),
        )
        val transformer = object : MatroskaExtractor.DolbyVisionSampleTransformer {
            override fun shouldTransform(codecs: String?, dolbyVisionConfigBytes: ByteArray?) = false
            override fun needsDolbyVisionIdr() = true
        }
        val output = CapturingTrackOutput()
        val extractor = MatroskaExtractor(DefaultSubtitleParserFactory(), 0, transformer)
        extractor.init(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = output
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        })
        val input = DefaultExtractorInput(ChunkedDataReader(mkv, 2), 0L, mkv.size.toLong())
        val holder = PositionHolder()
        while (extractor.read(input, holder) != Extractor.RESULT_END_OF_INPUT) {}
        assertEquals("dvhe.08.03", output.trackFormat.codecs)
        val cache = output.trackFormat.customData as MatroskaExtractor.DolbyVisionPrimer
        val prefix = byteArrayOf(0, 0, 0, 1)
        assertArrayEquals(prefix + idr + prefix + rpu, cache.idr)
        assertEquals(2, output.emittedSamples.size)
        assertArrayEquals(cache.idr, output.emittedSamples.first())
    }

    private fun buildMinimalHevcDvMkv(
        dvcC: ByteArray,
        vararg samples: ByteArray
    ): ByteArray {
        val ebmlHeader = ebmlElement(
            0x1A45DFA3,
            ebmlString(0x4282, "matroska")
        )
        val info = ebmlElement(
            0x1549A966,
            ebmlUInt(0x2AD7B1, 1_000_000L) // TimecodeScale = 1 ms
        )
        // Minimal valid hvcC header: configurationVersion=1, lengthSizeMinusOne=3 (4-byte NAL lengths), 0 arrays.
        val hvcC = ByteArray(23).apply {
            this[0] = 1
            this[21] = 0xFF.toByte()
            this[22] = 0
        }
        val blockAddMapping = ebmlElement(
            0x41E4,
            ebmlUInt(0x41E7, 0x64766343L) + // BlockAddIDType = 'dvcC'
                ebmlBinary(0x41ED, dvcC)    // BlockAddIDExtraData
        )
        val videoElement = ebmlElement(
            0xE0,
            ebmlUInt(0xB0, 3840) + ebmlUInt(0xBA, 2160)
        )
        val trackEntry = ebmlElement(
            0xAE,
            ebmlUInt(0xD7, 1) + // TrackNumber = 1
                ebmlUInt(0x83, 1) + // TrackType = video
                ebmlString(0x86, "V_MPEGH/ISO/HEVC") +
                ebmlBinary(0x63A2, hvcC) +
                videoElement +
                blockAddMapping
        )
        val tracks = ebmlElement(0x1654AE6B, trackEntry)

        val clusterPayload = ByteArrayOutputStream()
        clusterPayload.write(ebmlUInt(0xE7, 0)) // Cluster Timecode = 0
        samples.forEachIndexed { index, sample ->
            val block = ByteArrayOutputStream()
            block.write(0x81) // TrackNumber vint = 1
            val timecode = index * 42
            block.write((timecode ushr 8) and 0xFF)
            block.write(timecode and 0xFF)
            block.write(if (index == 0) 0x80 else 0x00) // Flags: keyframe on sample 0
            block.write(sample)
            clusterPayload.write(ebmlBinary(0xA3, block.toByteArray())) // SimpleBlock
        }
        val cluster = ebmlElement(0x1F43B675, clusterPayload.toByteArray())

        val segment = ebmlElement(0x18538067, info + tracks + cluster)
        return ebmlHeader + segment
    }

    private fun lengthDelimited(vararg nals: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        for (nal in nals) {
            out.write((nal.size ushr 24) and 0xFF)
            out.write((nal.size ushr 16) and 0xFF)
            out.write((nal.size ushr 8) and 0xFF)
            out.write(nal.size and 0xFF)
            out.write(nal)
        }
        return out.toByteArray()
    }

    private fun ebmlElement(id: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        writeId(out, id)
        writeVintSize(out, payload.size)
        out.write(payload)
        return out.toByteArray()
    }

    private fun ebmlString(id: Int, value: String): ByteArray =
        ebmlElement(id, value.toByteArray(Charsets.US_ASCII))

    private fun ebmlBinary(id: Int, value: ByteArray): ByteArray =
        ebmlElement(id, value)

    private fun ebmlUInt(id: Int, value: Long): ByteArray {
        val bytes = mutableListOf<Byte>()
        var v = value
        do {
            bytes.add(0, (v and 0xFF).toByte())
            v = v ushr 8
        } while (v > 0L)
        return ebmlElement(id, bytes.toByteArray())
    }

    private fun writeId(out: ByteArrayOutputStream, id: Int) {
        when {
            id > 0xFFFFFF -> {
                out.write((id ushr 24) and 0xFF)
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            id > 0xFFFF -> {
                out.write((id ushr 16) and 0xFF)
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            id > 0xFF -> {
                out.write((id ushr 8) and 0xFF)
                out.write(id and 0xFF)
            }
            else -> out.write(id and 0xFF)
        }
    }

    private fun writeVintSize(out: ByteArrayOutputStream, size: Int) {
        when {
            size < 0x7F -> out.write(0x80 or size)
            size < 0x3FFF -> {
                out.write(0x40 or (size ushr 8))
                out.write(size and 0xFF)
            }
            else -> {
                out.write(0x20 or (size ushr 16))
                out.write((size ushr 8) and 0xFF)
                out.write(size and 0xFF)
            }
        }
    }

    private class ChunkedDataReader(
        private val data: ByteArray,
        private val maxChunkBytes: Int
    ) : DataReader {
        private var pos = 0

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            if (pos >= data.size) return C.RESULT_END_OF_INPUT
            val toRead = minOf(length, maxChunkBytes, data.size - pos)
            System.arraycopy(data, pos, buffer, offset, toRead)
            pos += toRead
            return toRead
        }
    }

    private class CapturingTrackOutput : TrackOutput {
        private val current = ByteArrayOutputStream()
        val emittedSamples = mutableListOf<ByteArray>()

        lateinit var trackFormat: Format
        override fun format(format: Format) { trackFormat = format }

        override fun sampleData(
            input: DataReader,
            length: Int,
            allowEndOfInput: Boolean,
            sampleDataPart: Int
        ): Int {
            val buf = ByteArray(length)
            val read = input.read(buf, 0, length)
            if (read > 0 && sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                current.write(buf, 0, read)
            }
            return read
        }

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val buf = ByteArray(length)
            data.readBytes(buf, 0, length)
            if (sampleDataPart == TrackOutput.SAMPLE_DATA_PART_MAIN) {
                current.write(buf, 0, length)
            }
        }

        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {
            emittedSamples += current.toByteArray()
            current.reset()
        }
    }
}
