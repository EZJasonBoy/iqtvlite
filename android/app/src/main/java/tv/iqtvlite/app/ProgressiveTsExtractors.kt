package tv.iqtvlite.app

import android.net.Uri
import android.util.SparseArray
import androidx.media3.common.Format
import androidx.media3.common.util.ExperimentalApi
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.extractor.Extractor
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.ExtractorsFactory
import androidx.media3.extractor.text.DefaultSubtitleParserFactory
import androidx.media3.extractor.text.SubtitleParser
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.PesReader
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.extractor.ts.TsPayloadReader

/** Preserves Media3's extractor ordering and replaces only the progressive TS AC-3 reader. */
@androidx.annotation.OptIn(UnstableApi::class, ExperimentalApi::class)
internal class ProgressiveTsExtractors(
    private val captions: List<Format>,
    private val timestampSearchBytes: Int,
) : ExtractorsFactory {
    private val defaults = DefaultExtractorsFactory()
    private var subtitleParser: SubtitleParser.Factory = DefaultSubtitleParserFactory()
    private var transcodeText = true

    override fun setSubtitleParserFactory(factory: SubtitleParser.Factory): ExtractorsFactory {
        subtitleParser = factory
        defaults.setSubtitleParserFactory(factory)
        return this
    }

    @Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")
    override fun experimentalSetTextTrackTranscodingEnabled(enabled: Boolean): ExtractorsFactory {
        transcodeText = enabled
        defaults.experimentalSetTextTrackTranscodingEnabled(enabled)
        return this
    }

    override fun experimentalSetCodecsToParseWithinGopSampleDependencies(codecs: Int): ExtractorsFactory {
        defaults.experimentalSetCodecsToParseWithinGopSampleDependencies(codecs)
        return this
    }

    override fun setParseHagcMetadata(enabled: Boolean): ExtractorsFactory {
        defaults.setParseHagcMetadata(enabled)
        return this
    }

    override fun createExtractors(): Array<Extractor> = replaceTs(defaults.createExtractors())

    override fun createExtractors(uri: Uri, responseHeaders: Map<String, List<String>>): Array<Extractor> =
        replaceTs(defaults.createExtractors(uri, responseHeaders))

    private fun replaceTs(extractors: Array<Extractor>): Array<Extractor> {
        val index = extractors.indexOfFirst { it is TsExtractor }
        if (index >= 0) {
            extractors[index] = AvcTsProgressiveExtractor(TsExtractor(
                TsExtractor.MODE_SINGLE_PMT,
                if (transcodeText) 0 else TsExtractor.FLAG_EMIT_RAW_SUBTITLE_DATA,
                subtitleParser,
                TimestampAdjuster(0),
                Ac3PayloadReaderFactory(captions),
                timestampSearchBytes,
            ))
        }
        return extractors
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class AvcTsProgressiveExtractor(private val delegate: Extractor) : Extractor by delegate {
    private var output: AvcTsAccessUnits? = null

    override fun init(output: ExtractorOutput) {
        val filtered = AvcTsAccessUnits(output)
        this.output = filtered
        delegate.init(filtered)
    }

    override fun seek(position: Long, timeUs: Long) {
        output?.reset()
        delegate.seek(position, timeUs)
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
private class Ac3PayloadReaderFactory(captions: List<Format>) : TsPayloadReader.Factory {
    private val defaults = DefaultTsPayloadReaderFactory(0, captions)

    override fun createInitialPayloadReaders(): SparseArray<TsPayloadReader> =
        defaults.createInitialPayloadReaders()

    override fun createPayloadReader(streamType: Int, info: TsPayloadReader.EsInfo): TsPayloadReader? =
        when (streamType) {
            TsExtractor.TS_STREAM_TYPE_AC3, TsExtractor.TS_STREAM_TYPE_E_AC3 ->
                PesReader(ResyncingAc3Reader(info.language, info.roleFlags))
            else -> defaults.createPayloadReader(streamType, info)
        }
}
