package com.nuvio.tv.ui.screens.player

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.RenderersFactory
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.PositionHolder
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.mkv.MatroskaExtractor as StockMatroskaExtractor
import androidx.media3.extractor.text.SubtitleParser
import com.nuvio.tv.core.player.dvmkv.MatroskaExtractor as DvMatroskaExtractor
import com.nuvio.tv.core.player.libass.LibassFontSession
import com.nuvio.tv.core.player.libass.VideoFrameTimes
import com.nuvio.tv.libass.media.AssHandler
import com.nuvio.tv.ui.screens.player.autosync.AutoSyncLibassSubtitles
import com.nuvio.tv.libass.media.parser.AssSubtitleParserFactory
import com.nuvio.tv.libass.media.render.AssRenderersFactory
import java.util.Collections
import java.util.WeakHashMap

private val assHandlersByPlayer = Collections.synchronizedMap(WeakHashMap<ExoPlayer, AssHandler>())
private val videoFrameTimesByPlayer = Collections.synchronizedMap(WeakHashMap<ExoPlayer, VideoFrameTimes>())

@OptIn(UnstableApi::class)
internal fun ExoPlayer.Builder.buildWithAssSupportCompat(
    context: Context,
    playerMediaSourceFactory: PlayerMediaSourceFactory? = null,
    dataSourceFactory: DataSource.Factory = PlayerPlaybackNetworking.createDataSourceFactory(context),
    extractorsFactory: ExtractorsFactory = DefaultExtractorsFactory(),
    renderersFactory: RenderersFactory = DefaultRenderersFactory(context),
    assHandlerConfig: com.nuvio.tv.libass.media.AssHandlerConfig = com.nuvio.tv.libass.media.AssHandlerConfig(),
    /** Note the video frames' times as they're read, for the GPU Blend overlay, which renders ahead of them. */
    recordVideoFrameTimes: Boolean = false
): ExoPlayer {
    val assHandler = AssHandler(assHandlerConfig)
    val fontSession = LibassFontSession(assHandler, dataSourceFactory)
    val videoFrameTimes = VideoFrameTimes().apply { enabled = recordVideoFrameTimes }
    val assSubtitleParserFactory = CompatAssSubtitleParserFactory(assHandler)
    val assExtractorsFactory = extractorsFactory.withAssMkvSupportCompat(
        subtitleParserFactory = assSubtitleParserFactory,
        assHandler = assHandler,
        fontSession = fontSession,
        videoFrameTimes = videoFrameTimes
    )
    playerMediaSourceFactory?.configureSubtitleParsing(
        extractorsFactory = assExtractorsFactory,
        subtitleParserFactory = assSubtitleParserFactory
    )

    val mediaSourceFactory = DefaultMediaSourceFactory(
        dataSourceFactory,
        assExtractorsFactory
    )
    mediaSourceFactory.setSubtitleParserFactory(assSubtitleParserFactory)

    // Wrap the renderers factory with AssRenderersFactory to add a
    // NoSampleRenderer-based position fallback for tunneled playback.
    val assRenderersFactory = AssRenderersFactory(assHandler, renderersFactory)
    val player = this
        .setMediaSourceFactory(mediaSourceFactory)
        .setRenderersFactory(assRenderersFactory)
        .build()

    assHandlersByPlayer[player] = assHandler
    videoFrameTimesByPlayer[player] = videoFrameTimes
    assHandler.init(player)
    // After the AssHandler's own listener, which clears the last item's fonts.
    player.addListener(object : Player.Listener {
        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            fontSession.reset()
            videoFrameTimes.clear()
        }

        override fun onRenderedFirstFrame() {
            fontSession.firstFrameShown = true
        }
    })
    return player
}

internal fun ExoPlayer.getAssHandlerCompat(): AssHandler? = assHandlersByPlayer[this]

/** The times of the video frames the player's extractors have read, for an overlay that renders ahead. */
internal fun ExoPlayer.getAssVideoFrameTimesCompat(): VideoFrameTimes? = videoFrameTimesByPlayer[this]

/**
 * Releases the AssHandler associated with this player and removes it from the map.
 * Must be called when the player is being disposed to free native libass resources
 * (renderer, tracks, embedded MKV fonts).
 */
internal fun ExoPlayer.releaseAssHandlerCompat() {
    val handler = assHandlersByPlayer.remove(this)
    videoFrameTimesByPlayer.remove(this)?.enabled = false
    handler?.release()
}

@OptIn(UnstableApi::class)
private class CompatAssSubtitleParserFactory(
    private val assHandler: AssHandler
) : SubtitleParser.Factory {
    private val delegate = AssSubtitleParserFactory(assHandler)

    override fun supportsFormat(format: Format): Boolean {
        return delegate.supportsFormat(normalizeSsaFormat(format))
    }

    override fun getCueReplacementBehavior(format: Format): Int {
        return delegate.getCueReplacementBehavior(normalizeSsaFormat(format))
    }

    override fun create(format: Format): SubtitleParser {
        val normalized = normalizeSsaFormat(format)
        return AutoSyncLibassSubtitles.wrapParser(assHandler, normalized, delegate.create(normalized)) // AutoSync hook
    }

    private fun normalizeSsaFormat(format: Format): Format {
        val isSsaByCodecs = format.codecs == MimeTypes.TEXT_SSA
        val isSsaByMime = format.sampleMimeType == MimeTypes.TEXT_SSA
        if (isSsaByCodecs && !isSsaByMime) {
            return format.buildUpon()
                .setSampleMimeType(MimeTypes.TEXT_SSA)
                .build()
        }
        return format
    }
}

@OptIn(UnstableApi::class)
private fun ExtractorsFactory.withAssMkvSupportCompat(
    subtitleParserFactory: SubtitleParser.Factory,
    assHandler: AssHandler,
    fontSession: LibassFontSession,
    videoFrameTimes: VideoFrameTimes
): ExtractorsFactory {
    val delegate = this
    fun build(extractors: Array<Extractor>, uri: Uri?): Array<Extractor> {
        extractors.forEachIndexed { index, extractor ->
            val underlying = extractor.getUnderlyingImplementation()
            // Stock MatroskaExtractor: replace with ASS-aware variant for libass support.
            // Only the innermost extractor is replaced, so wrappers such as AutoSync's
            // embedded subtitle observer keep seeing the stream.
            if (underlying is StockMatroskaExtractor) {
                extractors[index] = extractor.replaceInnermostExtractor(
                    NuvioAssMatroskaExtractor(
                        subtitleParserFactory = subtitleParserFactory,
                        assHandler = assHandler,
                        uri = uri,
                        fontSession = fontSession
                    )
                )
            }
            // The DV7 factory swaps in a vendored DvMatroskaExtractor for DV conversion.
            // Preserve its Dolby Vision transformer while enabling libass and zlib subtitle
            // decompression from the same vendored Matroska extractor base class.
            if (underlying is DvMatroskaExtractor) {
                extractors[index] = extractor.replaceInnermostExtractor(
                    NuvioAssMatroskaExtractor(
                        subtitleParserFactory = subtitleParserFactory,
                        assHandler = assHandler,
                        dolbyVisionSampleTransformer = underlying.dolbyVisionSampleTransformer,
                        uri = uri,
                        fontSession = fontSession
                    )
                )
            }
            // Outermost, so nothing replaces inside it: the video frames' times as they are read,
            // which the GPU Blend overlay renders subtitles ahead for.
            extractors[index] = VideoFrameTimesExtractor(extractors[index], videoFrameTimes)
        }
        return extractors
    }
    return object : ExtractorsFactory {
        override fun createExtractors(): Array<Extractor> = build(delegate.createExtractors(), uri = null)

        // Media3 asks with the stream's URI, which reading the fonts at the end of the file needs.
        override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
            build(delegate.createExtractors(uri, responseHeaders), uri)
    }
}

/** Passes everything to [delegate], noting the times of the video samples it reads. */
@OptIn(UnstableApi::class)
private class VideoFrameTimesExtractor(
    private val delegate: Extractor,
    private val times: VideoFrameTimes
) : RewrappableExtractor {
    override val wrappedExtractor: Extractor get() = delegate
    override fun rewrap(inner: Extractor): Extractor = VideoFrameTimesExtractor(inner, times)
    override fun sniff(input: ExtractorInput): Boolean = delegate.sniff(input)
    override fun getSniffFailureDetails() = delegate.sniffFailureDetails
    override fun init(output: ExtractorOutput) = delegate.init(Output(output, times))
    override fun read(input: ExtractorInput, seekPosition: PositionHolder): Int = delegate.read(input, seekPosition)
    override fun seek(position: Long, timeUs: Long) = delegate.seek(position, timeUs)
    override fun release() = delegate.release()
    override fun getUnderlyingImplementation(): Extractor = delegate.underlyingImplementation

    private class Output(private val delegate: ExtractorOutput, private val times: VideoFrameTimes) : ExtractorOutput {
        override fun track(id: Int, type: Int): TrackOutput {
            val track = delegate.track(id, type)
            return if (type == C.TRACK_TYPE_VIDEO) VideoTrack(track, times) else track
        }

        override fun endTracks() = delegate.endTracks()

        override fun seekMap(seekMap: SeekMap) = delegate.seekMap(seekMap)
    }

    private class VideoTrack(private val delegate: TrackOutput, private val times: VideoFrameTimes) : TrackOutput by delegate {
        override fun sampleMetadata(
            timeUs: Long,
            flags: Int,
            size: Int,
            offset: Int,
            cryptoData: TrackOutput.CryptoData?
        ) {
            times.add(timeUs)
            delegate.sampleMetadata(timeUs, flags, size, offset, cryptoData)
        }
    }
}
