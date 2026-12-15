package com.cjlhll.iptv

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException

/** Some HTTP live endpoints close after a short, overlapping window of FLV tags. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LiveFlvDataSource(private val upstream: DataSource) : DataSource by upstream {
    private var reader: LiveFlvReader? = null

    override fun open(dataSpec: DataSpec): Long {
        val length = upstream.open(dataSpec)
        if (length == C.LENGTH_UNSET.toLong() && dataSpec.position == 0L &&
            (upstream.uri?.path?.endsWith(".flv", ignoreCase = true) == true ||
                upstream.responseHeaders["Content-Type"]?.firstOrNull()?.startsWith("video/x-flv", true) == true)
        ) {
            reader = LiveFlvReader(upstream, SystemClock::elapsedRealtime) { delayMs ->
                upstream.close()
                try {
                    Thread.sleep(delayMs)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
                // Resolve redirects afresh, retaining the original playlist headers.
                upstream.open(dataSpec)
            }
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int =
        (reader ?: upstream).read(buffer, offset, length)

    override fun getResponseHeaders() = upstream.responseHeaders

    override fun close() {
        reader = null
        upstream.close()
    }
}

/** Loader-thread only. Emit a single FLV header and complete tags, including PreviousTagSize. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LiveFlvReader(
    private val input: DataReader,
    private val nowMs: () -> Long,
    private val reopen: (Long) -> Unit,
) : DataReader {
    private var packet = ByteArray(8192)
    private var position = 0
    private var limit = 0
    private var started = false
    private var retries = 0
    private var startedAt = 0L
    private var firstTime = -1L
    private val lastTime = LongArray(2) { -1L }
    private val skipThrough = LongArray(2) { -1L }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!started) {
            if (!readHeader()) return -1
            started = true
        }
        while (position == limit) {
            if (!readTag() && !reconnect()) return -1
        }
        val count = minOf(length, limit - position)
        packet.copyInto(buffer, offset, position, position + count)
        position += count
        return count
    }

    private fun reconnect(): Boolean {
        if (firstTime < 0) return false
        lastTime.copyInto(skipThrough)
        // Keep some media queued while resolving the next window. Bound both
        // repeated stale windows and failed redirects until fresh media arrives.
        while (retries < MAX_RETRIES) {
            val ahead = maxOf(lastTime[0], lastTime[1]) - firstTime - (nowMs() - startedAt)
            val delay = if (retries == 0) (ahead - 3000L).coerceIn(500L, 2500L) else 1000L
            retries++
            try {
                reopen(delay)
                if (readHeader()) {
                    position = limit // ExoPlayer already consumed the original file header.
                    return true
                }
            } catch (e: IOException) {
                if (e is InterruptedIOException || Thread.currentThread().isInterrupted || retries == MAX_RETRIES) throw e
            }
        }
        return false
    }

    private fun readHeader(): Boolean {
        if (!fill(0, 9)) return false
        if (uint24(0) != 0x464c56 || packet[5].toInt() != 0) throw IOException("Invalid FLV header")
        val size = uint24(6)
        if (size !in 9..4096) throw IOException("Invalid FLV data offset")
        if (!fill(9, size + 4)) return false
        position = 0
        limit = size + 4
        return true
    }

    private fun readTag(): Boolean {
        if (!fill(0, 11)) return false
        val size = uint24(1) + 15
        if (size > packet.size) packet = packet.copyOf(size)
        if (!fill(11, size)) return false
        val type = packet[0].toInt()
        val time = uint24(4) + ((packet[7].toLong() and 255) shl 24)
        if (type == 8 || type == 9) {
            // Audio and video may interleave out of timestamp order. Only
            // deduplicate across connections, never within the current window.
            val track = type - 8
            if (time <= skipThrough[track]) return true
            if (firstTime < 0) {
                firstTime = time
                startedAt = nowMs()
            }
            if (time > lastTime[track]) {
                lastTime[track] = time
                retries = 0
            }
        } else if (time <= maxOf(skipThrough[0], skipThrough[1])) return true
        position = 0
        limit = size
        return true
    }

    private fun fill(start: Int, end: Int): Boolean {
        var at = start
        while (at < end) {
            val count = input.read(packet, at, end - at)
            if (count < 0) return false
            at += count
        }
        return true
    }

    private fun uint24(at: Int): Int = ((packet[at].toInt() and 255) shl 16) or
        ((packet[at + 1].toInt() and 255) shl 8) or (packet[at + 2].toInt() and 255)

    private companion object {
        const val MAX_RETRIES = 4
    }
}
