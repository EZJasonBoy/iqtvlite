package tv.iqtvlite.app

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.hls.DefaultHlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsExtractorFactory
import androidx.media3.exoplayer.hls.HlsMediaChunkExtractor
import androidx.media3.extractor.ExtractorInput
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.TsExtractor
import java.io.EOFException

@OptIn(UnstableApi::class, ExperimentalApi::class)
internal class AvcTsHlsExtractorFactory(
    private val delegate: HlsExtractorFactory = DefaultHlsExtractorFactory(),
) : HlsExtractorFactory by delegate {
    override fun createExtractor(
        uri: Uri,
        format: Format,
        muxedCaptionFormats: List<Format>?,
        timestampAdjuster: TimestampAdjuster,
        responseHeaders: Map<String, List<String>>,
        sniffingExtractorInput: ExtractorInput,
        playerId: PlayerId,
    ): HlsMediaChunkExtractor {
        val isTs = sniffTs(sniffingExtractorInput)
        val extractor = delegate.createExtractor(
            uri, format, muxedCaptionFormats, timestampAdjuster, responseHeaders, sniffingExtractorInput, playerId,
        )
        return if (isTs) AvcTsHlsExtractor(extractor) else extractor
    }

    override fun setSubtitleParserFactory(subtitleParserFactory: SubtitleParser.Factory): HlsExtractorFactory {
        delegate.setSubtitleParserFactory(subtitleParserFactory)
        return this
    }

    // Kotlin delegation inherits the Java default (raw WebVTT). Advertise the same
    // Media3 cue format that the underlying extractor actually emits.
    override fun getOutputTextFormat(sourceFormat: Format): Format =
        delegate.getOutputTextFormat(sourceFormat)

    override fun experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction: Boolean): HlsExtractorFactory {
        delegate.experimentalParseSubtitlesDuringExtraction(parseSubtitlesDuringExtraction)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int): HlsExtractorFactory {
        delegate.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs)
        return this
    }

    private fun sniffTs(input: ExtractorInput): Boolean {
        // Follow the TS extractor's sync pattern while retaining HLS's extractor selection.
        val packetSize = TsExtractor.TS_PACKET_SIZE
        val probe = ByteArray(packetSize * 5)
        return try {
            input.peekFully(probe, 0, probe.size, true) &&
                (0 until packetSize).any { offset ->
                    (0 until 5).all { probe[offset + it * packetSize] == 0x47.toByte() }
                }
        } catch (_: EOFException) {
            false
        } finally {
            input.resetPeekPosition()
        }
    }
}

@OptIn(UnstableApi::class)
private class AvcTsHlsExtractor(private val delegate: HlsMediaChunkExtractor) : HlsMediaChunkExtractor by delegate {
    private var output: AvcTsAccessUnits? = null

    override fun init(output: ExtractorOutput) {
        val filtered = AvcTsAccessUnits(output)
        this.output = filtered
        delegate.init(filtered)
    }

    override fun recreate(): HlsMediaChunkExtractor = AvcTsHlsExtractor(delegate.recreate())

    override fun onTruncatedSegmentParsed() {
        output?.reset()
        delegate.onTruncatedSegmentParsed()
    }
}
