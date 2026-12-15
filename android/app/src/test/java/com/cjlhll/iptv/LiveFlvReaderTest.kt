package com.cjlhll.iptv

import androidx.media3.common.DataReader
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InterruptedIOException
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class LiveFlvReaderTest {
    private val header = byteArrayOf(70, 76, 86, 1, 5, 0, 0, 0, 9, 0, 0, 0, 0)
    private fun tag(time: Int, type: Int = 9) = byteArrayOf(
        type.toByte(), 0, 0, 1, (time shr 16).toByte(), (time shr 8).toByte(),
        time.toByte(), (time shr 24).toByte(), 0, 0, 0, 1, 0, 0, 0, 12,
    )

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
        assertEquals(2500L, delays.first())
        assertEquals(5, delays.size)
    }

    @Test(timeout = 2000) fun stopsWhenRepeatedWindowsMakeNoProgress() {
        val stale = header + tag(5)
        assertArrayEquals(stale, read(stale))
        assertEquals(listOf(500L, 1000L, 1000L, 1000L), delays)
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
        assertEquals(6, delays.size)
    }

    @Test(expected = InterruptedIOException::class)
    fun cancellationAbortsReconnectImmediately() {
        try {
            read(header + tag(100), failure = InterruptedIOException())
        } finally {
            assertEquals(1, delays.size)
        }
    }
}
