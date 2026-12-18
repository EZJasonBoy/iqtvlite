package tv.iqtvlite.app

import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import org.junit.Assert.assertEquals
import org.junit.Test

class AvcTsHlsExtractorFactoryTest {
    @Test fun webVttIsAnnouncedAsParsedCues() {
        val factory = AvcTsHlsExtractorFactory()
        factory.experimentalParseSubtitlesDuringExtraction(true)
        val vtt = Format.Builder().setSampleMimeType(MimeTypes.TEXT_VTT).build()
        assertEquals(MimeTypes.APPLICATION_MEDIA3_CUES, factory.getOutputTextFormat(vtt).sampleMimeType)
    }
}
