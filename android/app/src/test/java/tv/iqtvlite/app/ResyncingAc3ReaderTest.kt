package tv.iqtvlite.app

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.ExtractorOutput
import androidx.media3.extractor.SeekMap
import androidx.media3.extractor.TrackOutput
import androidx.media3.extractor.ts.Ac3Reader
import androidx.media3.extractor.ts.ElementaryStreamReader
import androidx.media3.extractor.ts.TsPayloadReader
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test

class ResyncingAc3ReaderTest {
    @Before
    fun enforceByteArrayLimits() {
        // The mockable Android jar has no Build.FINGERPRINT for Media3's default test detection.
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(true)
    }

    @After
    fun restoreByteArrayDefaults() {
        ParsableByteArray.setShouldEnforceLimitOnLegacyMethods(null)
    }

    @Test
    fun invalidPrefixResynchronizesAndEmitsTheNextFrame() {
        val stream = ac3Frame(0x3e) + ac3Frame()
        val original = Ac3Reader("video/mp2t")
        bind(original)
        assertThrows(ArrayIndexOutOfBoundsException::class.java) {
            original.consume(ParsableByteArray(stream))
        }

        val fixed = ResyncingAc3Reader(null, 0)
        val output = bind(fixed)
        for (chunk in stream.asList().chunked(31)) {
            fixed.consume(ParsableByteArray(chunk.toByteArray()))
        }
        assertEquals(listOf(1_000L), output.timestamps)
        assertEquals(listOf(128), output.sizes)
        assertEquals("audio/ac3", output.format?.sampleMimeType)
    }

    @Test
    fun cleanFramesKeepMedia3SampleSizesAndTimestamps() {
        val stream = ac3Frame() + ac3Frame() + byteArrayOf(0)
        val original = Ac3Reader("video/mp2t")
        val before = bind(original)
        original.consume(ParsableByteArray(stream))

        val fixed = ResyncingAc3Reader(null, 0)
        val after = bind(fixed)
        fixed.consume(ParsableByteArray(stream))
        assertEquals(listOf(1_000L, 33_000L), after.timestamps)
        assertEquals(before.timestamps, after.timestamps)
        assertEquals(before.sizes, after.sizes)
        assertEquals(before.format?.sampleRate, after.format?.sampleRate)
        assertEquals(before.format?.channelCount, after.format?.channelCount)
    }

    @Test
    fun pesTimestampDuringAnIncompleteFrameAppliesToTheNextFrame() {
        val fixed = ResyncingAc3Reader(null, 0)
        val output = bind(fixed)
        val frame = ac3Frame()
        fixed.consume(ParsableByteArray(frame.copyOfRange(0, 4)))
        fixed.packetStarted(33_000L, 0)
        fixed.consume(ParsableByteArray(frame.copyOfRange(4, frame.size) + frame))
        assertEquals(listOf(1_000L, 33_000L), output.timestamps)
    }

    private fun ac3Frame(sizeCode: Int = 0) = ByteArray(128).apply {
        this[0] = 0x0b
        this[1] = 0x77
        this[4] = sizeCode.toByte()
        this[5] = 0x40
        this[6] = 0x40
    }

    private fun bind(reader: ElementaryStreamReader): Samples {
        val samples = Samples()
        reader.createTracks(object : ExtractorOutput {
            override fun track(id: Int, type: Int): TrackOutput = samples
            override fun endTracks() = Unit
            override fun seekMap(seekMap: SeekMap) = Unit
        }, TsPayloadReader.TrackIdGenerator(0, 1))
        reader.packetStarted(1_000L, 0)
        return samples
    }

    private class Samples : TrackOutput {
        var format: Format? = null
        val timestamps = mutableListOf<Long>()
        val sizes = mutableListOf<Int>()

        override fun format(format: Format) { this.format = format }

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int =
            error("Unexpected DataReader input")

        override fun sampleData(data: ParsableByteArray, length: Int, sampleDataPart: Int) {
            data.skipBytes(length)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            timestamps.add(timeUs)
            sizes.add(size)
        }
    }
}
