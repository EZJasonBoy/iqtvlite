package tv.iqtvlite.app

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.TrackOutput
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.ByteArrayOutputStream
import java.util.Arrays
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AvcTsTrackOutputTest {
    private val aud = byteArrayOf(0, 0, 1, 9, 0x10)
    private val sps = byteArrayOf(0, 0, 0, 1, 0x67, 0x64)
    private val sei = byteArrayOf(0, 0, 1, 6, 0x12)
    private val picture = byteArrayOf(0, 0, 0, 1, 0x65, 0x41)

    @Test
    fun joinsNonPictureSamplesToTheFollowingPictureWithoutDuplicatingItsTimestamp() {
        val recording = RecordingTrack()
        val track = AvcTsTrackOutput(recording)
        val prefix = concatenate(aud, sps, sei)
        val frame = concatenate(aud, picture)
        val nextFrame = concatenate(aud, picture)
        track.sampleData(ParsableByteArray(concatenate(prefix, frame, nextFrame)), prefix.size + frame.size + nextFrame.size)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
        track.sampleMetadata(20_000L, 0, prefix.size, frame.size + nextFrame.size, null)
        assertEquals(0, recording.timestamps.size)
        track.sampleMetadata(20_000L, C.BUFFER_FLAG_KEY_FRAME, frame.size, nextFrame.size, null)
        track.sampleMetadata(40_000L, 0, nextFrame.size, 0, null)

        assertEquals(Arrays.asList(20_000L, 40_000L), recording.timestamps)
        assertEquals(Arrays.asList(C.BUFFER_FLAG_KEY_FRAME, 0), recording.flags)
        assertArrayEquals(concatenate(prefix, frame), recording.samples[0])
        assertArrayEquals(nextFrame, recording.samples[1])
    }

    @Test
    fun discardsAnUnfinishedPrefixOnSeekAndKeepsPicturesWithTheSameTime() {
        val recording = RecordingTrack()
        val track = AvcTsTrackOutput(recording)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
        track.sampleData(ParsableByteArray(aud), aud.size)
        track.sampleMetadata(0, 0, aud.size, 0, null)
        track.reset()
        repeat(2) {
            track.sampleData(ParsableByteArray(picture), picture.size)
            track.sampleMetadata(20_000L, C.BUFFER_FLAG_KEY_FRAME, picture.size, 0, null)
        }
        assertEquals(Arrays.asList(20_000L, 20_000L), recording.timestamps)
        recording.samples.forEach { assertArrayEquals(picture, it) }
    }

    @Test
    fun leavesOtherVideoFormatsUnmodified() {
        val recording = RecordingTrack()
        val track = AvcTsTrackOutput(recording)
        track.sampleData(ParsableByteArray(aud), aud.size)
        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build())
        track.sampleMetadata(20_000L, 0, aud.size, 0, null)

        assertEquals(1, recording.samples.size)
        assertArrayEquals(aud, recording.samples[0])
    }

    @Test
    fun releasesOversizedBufferOnNonAvcPassthroughAndReset() {
        val recording = RecordingTrack()
        val track = AvcTsTrackOutput(recording)
        val bigChunk = ByteArray(300 * 1024)
        track.sampleData(ParsableByteArray(bigChunk), bigChunk.size)
        org.junit.Assert.assertTrue(track.bufferCapacityForTest() >= 300 * 1024)

        track.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H265).build())
        assertEquals(0, track.bufferCapacityForTest())

        val avcTrack = AvcTsTrackOutput(RecordingTrack())
        avcTrack.format(Format.Builder().setSampleMimeType(MimeTypes.VIDEO_H264).build())
        avcTrack.sampleData(ParsableByteArray(bigChunk), bigChunk.size)
        org.junit.Assert.assertTrue(avcTrack.bufferCapacityForTest() >= 300 * 1024)
        avcTrack.reset()
        assertEquals(0, avcTrack.bufferCapacityForTest())
    }

    private fun concatenate(vararg chunks: ByteArray): ByteArray {
        val bytes = ByteArrayOutputStream()
        for (chunk in chunks) bytes.write(chunk)
        return bytes.toByteArray()
    }

    private class RecordingTrack : TrackOutput {
        private val data = ByteArrayOutputStream()
        val samples = mutableListOf<ByteArray>()
        val timestamps = mutableListOf<Long>()
        val flags = mutableListOf<Int>()

        override fun format(format: Format) = Unit

        override fun sampleData(input: DataReader, length: Int, allowEndOfInput: Boolean, sampleDataPart: Int): Int {
            val bytes = ByteArray(length)
            return input.read(bytes, 0, length).also { if (it > 0) data.write(bytes, 0, it) }
        }

        override fun sampleData(buffer: ParsableByteArray, length: Int, sampleDataPart: Int) {
            val bytes = ByteArray(length)
            buffer.readBytes(bytes, 0, length)
            data.write(bytes)
        }

        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, cryptoData: TrackOutput.CryptoData?) {
            val end = data.size() - offset
            samples.add(Arrays.copyOfRange(data.toByteArray(), end - size, end))
            timestamps.add(timeUs)
            this.flags.add(flags)
        }
    }
}
