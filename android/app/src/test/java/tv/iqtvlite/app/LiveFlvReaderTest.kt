package tv.iqtvlite.app

import androidx.media3.common.DataReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveFlvReaderTest {
    private val header = byteArrayOf(70, 76, 86, 1, 5, 0, 0, 0, 9, 0, 0, 0, 0)

    private fun tag(time: Int, type: Int = 9, payload: ByteArray = byteArrayOf(1)): ByteArray {
        val dataSize = payload.size
        val total = dataSize + 11
        val out = ByteArray(dataSize + 15)
        out[0] = type.toByte()
        out[1] = (dataSize ushr 16).toByte()
        out[2] = (dataSize ushr 8).toByte()
        out[3] = dataSize.toByte()
        out[4] = (time ushr 16).toByte()
        out[5] = (time ushr 8).toByte()
        out[6] = time.toByte()
        out[7] = (time ushr 24).toByte()
        payload.copyInto(out, 11)
        out[11 + dataSize] = (total ushr 24).toByte()
        out[12 + dataSize] = (total ushr 16).toByte()
        out[13 + dataSize] = (total ushr 8).toByte()
        out[14 + dataSize] = total.toByte()
        return out
    }

    private fun avcSeqHeader(time: Int, configByte: Int = 0xAA): ByteArray =
        tag(time, type = 9, payload = byteArrayOf(0x17, 0x00, 0x00, 0x00, 0x00, configByte.toByte()))

    private fun avcKeyframe(time: Int, marker: Int = 0x11): ByteArray =
        tag(time, type = 9, payload = byteArrayOf(0x17, 0x01, 0x00, 0x00, 0x00, marker.toByte()))

    private fun avcInterframe(time: Int, marker: Int = 0x22): ByteArray =
        tag(time, type = 9, payload = byteArrayOf(0x27, 0x01, 0x00, 0x00, 0x00, marker.toByte()))

    private fun aacAudio(time: Int, marker: Int = 0x33): ByteArray =
        tag(time, type = 8, payload = byteArrayOf(0xAF.toByte(), 0x01, marker.toByte()))

    private val delays = mutableListOf<Long>()

    private fun read(vararg windows: ByteArray, failure: IOException? = null): ByteArray {
        var input = windows.first().inputStream()
        val source = DataReader { bytes, offset, size -> input.read(bytes, offset, minOf(3, size)) }
        var time = 0L
        val reader = LiveFlvReader(source, { time }) { wait ->
            time += wait
            delays.add(wait)
            if (failure != null && delays.size == 1) throw failure
            val index = if (failure == null) delays.size else delays.size - 1
            input = windows.getOrElse(index) { windows.last() }.inputStream()
        }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(7)
        assertEquals(0, reader.read(buffer, 1, 0))
        while (true) {
            val n = reader.read(buffer, 1, 5)
            if (n < 0) return out.toByteArray()
            out.write(buffer, 1, n)
        }
    }

    @Test(timeout = 2000) fun joinsOverlapsAndDiscardsPartialTagsAtEof() {
        val base = 157000000
        val start = header + tag(base, 18) + tag(base) + tag(base + 6000, 8)
        val next = tag(base + 6040) + tag(base + 6040, 8)
        val actual = read(
            start + next.copyOf(12),
            header + tag(base + 3000, 18) + tag(base + 6000, 8) + next,
        )
        assertArrayEquals(start + next, actual)
        // 6000ms span -> 32% target = 1920ms
        assertEquals(1920L, delays.first())
        assertEquals(LiveFlvReader.MAX_RETRIES + 1, delays.size)
    }

    @Test(timeout = 2000) fun stopsWhenRepeatedWindowsMakeNoProgress() {
        val stale = header + tag(5)
        assertArrayEquals(stale, read(stale))
        assertEquals(listOf(500L, 250L, 350L, 500L, 750L, 1000L, 1200L, 1200L, 1200L, 1200L), delays)
    }

    @Test fun doesNotRetryAStreamWithoutMedia() {
        assertArrayEquals(header, read(header))
        assertEquals(0, delays.size)
    }

    @Test(timeout = 2000) fun keepsAudioBehindVideoAfterATransientOpenFailure() {
        val start = header + tag(100, 8) + tag(140)
        val audio = tag(120, 8)
        val next = header + tag(100, 8) + audio + tag(140)
        assertArrayEquals(start + audio, read(start, next, failure = IOException("connection closed")))
        assertEquals(LiveFlvReader.MAX_RETRIES + 2, delays.size)
    }

    @Test(expected = InterruptedIOException::class)
    fun cancellationAbortsReconnectImmediately() {
        try {
            read(header + tag(100), failure = InterruptedIOException())
        } finally {
            assertEquals(1, delays.size)
        }
    }

    @Test(timeout = 2000) fun deduplicatesIdenticalSequenceHeadersAndEmitsChangedOnes() {
        val seq1 = avcSeqHeader(10_000, 0xAA)
        val seq2Same = avcSeqHeader(15_000, 0xAA)
        val seq3Changed = avcSeqHeader(20_000, 0xBB)
        val v1 = avcKeyframe(10_000)
        val v2 = avcInterframe(12_000)
        val v3 = avcKeyframe(12_040)
        val v4 = avcKeyframe(12_080)
        val actual = read(
            header + seq1 + v1 + v2,
            header + seq2Same + v2 + v3,
            header + seq3Changed + v3 + v4,
        )
        // seq2Same skipped despite raw timestamp 15_000 > skipThrough; seq3Changed emitted with rebased timestamp 12_040
        assertArrayEquals(header + seq1 + v1 + v2 + v3 + avcSeqHeader(12_040, 0xBB) + v4, actual)
    }

    @Test(timeout = 2000) fun rebasesMonotonicallyWhenUpstreamResetsTimestampsToZero() {
        val base = 65_000_000
        val w0 = header + avcKeyframe(base) + avcInterframe(base + 7000)
        // Movie switches and timestamps restart at 0!
        val w1 = header + avcKeyframe(0, 0x55) + avcInterframe(40, 0x66)
        val actual = read(w0, w1)
        val expected = w0 + avcKeyframe(base + 7040, 0x55) + avcInterframe(base + 7080, 0x66)
        assertArrayEquals(expected, actual)
    }

    @Test(timeout = 2000) fun retriesGappedCacheMissIntoOverlappingCacheHitWithZeroGap() {
        val base = 100_000
        val w0 = header + avcKeyframe(base) + aacAudio(base) + avcInterframe(base + 5000) + aacAudio(base + 5000)
        // Window 1 is a CDN cache-miss fragment jumping 1.6s ahead!
        val w1Miss = header + avcInterframe(base + 6600, 0x01)
        // Window 2 hits a full GOP cache node overlapping base+5000 with exact 42ms splice!
        val vNext = avcInterframe(base + 5042, 0x09)
        val aNext = aacAudio(base + 5024, 0x0A)
        val w2Hit = header + avcInterframe(base + 5000) + aacAudio(base + 5000) + aNext + vNext
        val actual = read(w0, w1Miss, w2Hit)
        assertArrayEquals(w0 + aNext + vNext, actual)
    }

    @Test(timeout = 2000) fun waitsForVideoKeyframeAfterRealWindowGap() {
        val base = 100_000
        val w0 = header + avcKeyframe(base) + aacAudio(base) + avcInterframe(base + 4000) + aacAudio(base + 4000)
        // Persistent outage: even after gap-miss retries, window starts 2s ahead with orphan interframe before IDR
        val orphanV = avcInterframe(base + 6000, 0x01)
        val orphanA = aacAudio(base + 6000, 0x02)
        val goodA = aacAudio(base + 6450, 0x03)
        val idr = avcKeyframe(base + 6500, 0x04)
        val afterIdrA = aacAudio(base + 6520, 0x05)
        val afterIdrV = avcInterframe(base + 6540, 0x06)
        val w1 = header + orphanV + orphanA + goodA + idr + afterIdrA + afterIdrV
        val actual = read(w0, w1)
        // orphanV, orphanA, and goodA (before idr arrives) are dropped; resumes cleanly at idr!
        assertArrayEquals(w0 + idr + afterIdrA + afterIdrV, actual)
    }

    @Test(timeout = 2000) fun detectsFlvContentTypeCaseInsensitively() {
        assertTrue(LiveFlvDataSource.isFlvContentType(mapOf("content-type" to listOf("video/x-flv"))))
        assertTrue(LiveFlvDataSource.isFlvContentType(mapOf("Content-Type" to listOf("flv-application/octet-stream"))))
        assertFalse(LiveFlvDataSource.isFlvContentType(mapOf("content-type" to listOf("video/mp2t"))))
    }

    @Test(timeout = 2000, expected = IOException::class) fun rejectsOversizedCorruptFlvTag() {
        // 5 MiB tag (> 4 MiB limit)
        val corruptTag = byteArrayOf(9, 0x50, 0x00, 0x00, 0, 0, 0, 0, 0, 0, 0)
        read(header + corruptTag)
    }

    @Test(timeout = 4000) fun proactivePrefetchHandoffStreamsConsecutiveWindowsWithoutGap() {
        val base = 50_000
        val w0 = header + avcKeyframe(base) + avcInterframe(base + 3000)
        val w1New = avcInterframe(base + 3040, 0x77)
        val w1 = header + avcInterframe(base + 3000) + w1New
        var idx = 0
        var input = w0.inputStream()
        val reader = LiveFlvStreamReader(
            initialInput = DataReader { buf, off, len -> input.read(buf, off, len) },
            nowMs = { 0L },
            reopen = { _ ->
                idx++
                input = if (idx == 1) w1.inputStream() else ByteArray(0).inputStream()
            },
            closeUpstream = {},
        )
        try {
            val out = ByteArrayOutputStream()
            val buf = ByteArray(32)
            while (true) {
                val n = reader.read(buf, 0, buf.size)
                if (n < 0) break
                out.write(buf, 0, n)
            }
            assertArrayEquals(w0 + w1New, out.toByteArray())
        } finally {
            reader.close()
        }
    }

    @Test(timeout = 2000) fun unwraps32BitTimestampWraparoundAcrossInterleavedAudioAndVideo() {
        val preWrapV0 = 0xFFFF_FF80L.toInt()
        val preWrapA0 = 0xFFFF_FF70L.toInt()
        val preWrapV1 = 0xFFFF_FFE0L.toInt()
        val preWrapA1 = 0xFFFF_FFD0L.toInt()
        val wrappedV = 0x0000_0010
        val trailingPreWrapA = 0xFFFF_FFF0L.toInt()
        val wrappedA = 0x0000_0020

        val w0 = header + avcKeyframe(preWrapV0) + aacAudio(preWrapA0)
        val newTags = avcInterframe(preWrapV1) + aacAudio(preWrapA1) +
            avcInterframe(wrappedV, 0x41) + aacAudio(trailingPreWrapA, 0x42) + aacAudio(wrappedA, 0x43)
        val w1 = header + avcKeyframe(preWrapV0) + aacAudio(preWrapA0) + newTags
        val actual = read(w0, w1)
        assertArrayEquals(w0 + newTags, actual)
    }

    @Test fun defaultPrefetchQueueCapacityIsBoundedForLowRamBoxes() {
        assertTrue(LiveFlvStreamReader.DEFAULT_QUEUE_CAPACITY_BYTES in (2 * 1024 * 1024)..(6 * 1024 * 1024))
    }
}
