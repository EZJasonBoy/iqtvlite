package tv.iqtvlite.app

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException
import java.io.InterruptedIOException
import java.util.ArrayDeque
import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Some HTTP live FLV endpoints (e.g. Huya CDN GOP bursts) deliver a short sliding window (~5-8 s)
 * and close the TCP connection cleanly.
 *
 * When a stream stays open continuously, [LiveFlvDataSource] runs synchronously on the loader
 * thread with zero background threads. As soon as a short-window EOF occurs after media arrives,
 * it switches into proactive window prefetching so upstream windows keep overlapping even while
 * ExoPlayer's LoadControl pauses reading at maxBufferMs — eliminating multi-second gaps and
 * AudioTrack timestamp discontinuities.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LiveFlvDataSource(private val upstreamFactory: DataSource.Factory) : DataSource {
    private val upstreamLock = Any()
    private val transferListeners = ArrayList<androidx.media3.datasource.TransferListener>(2)
    @Volatile private var activeUpstream: DataSource? = null
    @Volatile private var dataSourceClosed = false
    @Volatile private var reader: DataReader? = null
    private var openGeneration = 0

    constructor(upstream: DataSource) : this(DataSource.Factory { upstream })

    override fun addTransferListener(transferListener: androidx.media3.datasource.TransferListener) {
        val current = synchronized(upstreamLock) {
            transferListeners.add(transferListener)
            activeUpstream
        }
        current?.addTransferListener(transferListener)
    }

    private fun newUpstream(): DataSource {
        val snapshot = synchronized(upstreamLock) { ArrayList(transferListeners) }
        return upstreamFactory.createDataSource().also { ds ->
            for (listener in snapshot) ds.addTransferListener(listener)
        }
    }

    private fun closeCurrentUpstream(expectedGen: Int? = null) {
        val cur = synchronized(upstreamLock) {
            if (expectedGen != null && openGeneration != expectedGen) return
            val prev = activeUpstream
            activeUpstream = null
            prev
        }
        runCatching { cur?.close() }
    }

    override fun open(dataSpec: DataSpec): Long {
        dataSourceClosed = false
        val initial = newUpstream()
        val gen = synchronized(upstreamLock) {
            openGeneration++
            activeUpstream = initial
            openGeneration
        }
        val length = try {
            initial.open(dataSpec)
        } catch (t: Throwable) {
            runCatching { initial.close() }
            synchronized(upstreamLock) {
                if (activeUpstream === initial) activeUpstream = null
            }
            throw t
        }
        if (length == C.LENGTH_UNSET.toLong() && dataSpec.position == 0L && isFlvResponse(initial)) {
            // Reuse the resolved CDN redirect URI across window reopens to avoid hitting Cloudflare/redirector
            // rate limits (HTTP 403) every ~2 s, falling back automatically to the original URI if expired.
            var resolvedUri: android.net.Uri? = initial.uri?.takeIf { it != dataSpec.uri }
            var consecutiveStaleOnResolved = 0
            val swapper = object : DataReader {
                override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                    val cur = activeUpstream ?: return C.RESULT_END_OF_INPUT
                    return cur.read(buffer, offset, length)
                }
            }
            reader = LiveFlvStreamReader(
                initialInput = swapper,
                nowMs = SystemClock::elapsedRealtime,
                reopen = { delayMs ->
                    closeCurrentUpstream(gen)
                    if (dataSourceClosed || synchronized(upstreamLock) { openGeneration != gen }) {
                        throw InterruptedIOException()
                    }
                    if (delayMs > 0L) {
                        try {
                            Thread.sleep(delayMs)
                        } catch (_: InterruptedException) {
                            Thread.currentThread().interrupt()
                            throw InterruptedIOException()
                        }
                    }
                    if (dataSourceClosed || synchronized(upstreamLock) { openGeneration != gen }) {
                        throw InterruptedIOException()
                    }
                    fun openTarget(spec: DataSpec): DataSource {
                        if (dataSourceClosed || synchronized(upstreamLock) { openGeneration != gen }) {
                            throw InterruptedIOException()
                        }
                        val next = newUpstream()
                        synchronized(upstreamLock) {
                            if (dataSourceClosed || openGeneration != gen) throw InterruptedIOException()
                            activeUpstream = next
                        }
                        try {
                            next.open(spec)
                            if (dataSourceClosed || synchronized(upstreamLock) { openGeneration != gen }) {
                                closeCurrentUpstream(gen)
                                runCatching { next.close() }
                                throw InterruptedIOException()
                            }
                            return next
                        } catch (t: Throwable) {
                            runCatching { next.close() }
                            synchronized(upstreamLock) {
                                if (activeUpstream === next) activeUpstream = null
                            }
                            throw t
                        }
                    }
                    val cached = resolvedUri
                    if (cached != null) {
                        try {
                            openTarget(dataSpec.withUri(cached))
                            consecutiveStaleOnResolved = 0
                        } catch (e: IOException) {
                            if (e is InterruptedIOException || Thread.currentThread().isInterrupted) throw e
                            // Resolved CDN token expired or rejected -> re-resolve via original playlist URL.
                            resolvedUri = null
                            consecutiveStaleOnResolved = 0
                            val fresh = openTarget(dataSpec)
                            resolvedUri = fresh.uri?.takeIf { it != dataSpec.uri }
                        }
                    } else {
                        val fresh = openTarget(dataSpec)
                        resolvedUri = fresh.uri?.takeIf { it != dataSpec.uri }
                    }
                },
                onStaleWindow = { staleStreak ->
                    if (resolvedUri != null && staleStreak >= 4) {
                        consecutiveStaleOnResolved++
                        if (consecutiveStaleOnResolved >= 1) {
                            resolvedUri = null
                            consecutiveStaleOnResolved = 0
                        }
                    }
                },
                closeUpstream = {
                    closeCurrentUpstream(gen)
                },
            )
        }
        return length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val active = reader ?: activeUpstream ?: return C.RESULT_END_OF_INPUT
        return active.read(buffer, offset, length)
    }

    override fun getUri(): android.net.Uri? = activeUpstream?.uri

    override fun getResponseHeaders(): MutableMap<String, MutableList<String>> =
        activeUpstream?.responseHeaders ?: mutableMapOf()

    override fun close() {
        dataSourceClosed = true
        val active = reader
        reader = null
        if (active is LiveFlvStreamReader) {
            active.close()
        } else {
            closeCurrentUpstream()
        }
    }

    internal companion object {
        fun isFlvResponse(source: DataSource): Boolean {
            if (source.uri?.path?.endsWith(".flv", ignoreCase = true) == true) return true
            return isFlvContentType(source.responseHeaders)
        }

        fun isFlvContentType(headers: Map<String, List<String>>): Boolean {
            for ((key, values) in headers) {
                if (key.equals("Content-Type", ignoreCase = true)) {
                    val ct = values.firstOrNull().orEmpty()
                    if (ct.startsWith("video/x-flv", ignoreCase = true) ||
                        ct.contains("flv", ignoreCase = true)
                    ) {
                        return true
                    }
                }
            }
            return false
        }
    }
}

/**
 * Wraps [LiveFlvReader] with proactive background prefetching once the first windowed EOF occurs.
 *
 * Why: ExoPlayer's LoadControl pauses calling [read] for 3-4 s once maxBufferMs (6 s) is filled.
 * If we only reopened after ExoPlayer drained the previous 7 s window, the server's sliding window
 * would already have rolled past our last timestamp, creating 1-5 s A/V gaps on every reconnect.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LiveFlvStreamReader(
    private val initialInput: DataReader,
    private val nowMs: () -> Long,
    private val reopen: (Long) -> Unit,
    private val closeUpstream: () -> Unit,
    private val onStaleWindow: (Int) -> Unit = {},
    private val queueCapacityBytes: Int = DEFAULT_QUEUE_CAPACITY_BYTES,
) : DataReader {
    private val core = LiveFlvReader(
        input = initialInput,
        nowMs = nowMs,
        enableProactiveHandoff = true,
        onStaleWindow = onStaleWindow,
        reopen = reopen,
    )

    private val lock = ReentrantLock()
    private val notEmpty = lock.newCondition()
    private val notFull = lock.newCondition()
    private val chunks = ArrayDeque<ByteArray>()
    private var chunkOffset = 0
    private var queuedBytes = 0
    @Volatile private var closed = false
    private var producerDone = false
    private var producerError: IOException? = null
    @Volatile private var prefetchStarted = false
    @Volatile private var prefetchThread: Thread? = null

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!prefetchStarted) {
            val n = core.read(buffer, offset, length)
            if (n != LiveFlvReader.RESULT_HANDOFF_PREFETCH) return n
            startPrefetcher()
        }
        return readFromQueue(buffer, offset, length)
    }

    private fun startPrefetcher() {
        lock.withLock {
            if (prefetchStarted || closed) return
            prefetchStarted = true
            val thread = Thread({ runPrefetchLoop() }, "iqtv-flv-prefetch").apply {
                isDaemon = true
            }
            prefetchThread = thread
            thread.start()
        }
    }

    private fun runPrefetchLoop() {
        val scratch = ByteArray(64 * 1024)
        try {
            while (!closed && !Thread.currentThread().isInterrupted) {
                // Backpressure: wait if ExoPlayer is paused/throttled and queue is already full.
                lock.withLock {
                    while (!closed && queuedBytes >= queueCapacityBytes) {
                        notFull.await(250L, TimeUnit.MILLISECONDS)
                    }
                    if (closed) return
                }
                val n = core.readPrefetch(scratch, 0, scratch.size)
                if (n < 0) {
                    lock.withLock {
                        producerDone = true
                        notEmpty.signalAll()
                    }
                    return
                }
                if (n > 0) {
                    val copy = scratch.copyOf(n)
                    lock.withLock {
                        if (closed) return
                        chunks.addLast(copy)
                        queuedBytes += n
                        notEmpty.signalAll()
                    }
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } catch (e: IOException) {
            lock.withLock {
                if (!closed && producerError == null) {
                    producerError = e
                }
                producerDone = true
                notEmpty.signalAll()
            }
        } catch (t: Throwable) {
            lock.withLock {
                if (!closed && producerError == null) {
                    producerError = IOException("FLV prefetch failed: ${t.message}", t)
                }
                producerDone = true
                notEmpty.signalAll()
            }
        } finally {
            closeUpstream()
        }
    }

    private fun readFromQueue(buffer: ByteArray, offset: Int, length: Int): Int {
        lock.withLock {
            while (chunks.isEmpty()) {
                producerError?.let { throw it }
                if (closed || producerDone) return -1
                try {
                    notEmpty.await(250L, TimeUnit.MILLISECONDS)
                } catch (_: InterruptedException) {
                    Thread.currentThread().interrupt()
                    throw InterruptedIOException()
                }
            }
            var copied = 0
            while (copied < length && chunks.isNotEmpty()) {
                val head = chunks.peekFirst()!!
                val avail = head.size - chunkOffset
                val take = minOf(length - copied, avail)
                head.copyInto(buffer, offset + copied, chunkOffset, chunkOffset + take)
                copied += take
                chunkOffset += take
                queuedBytes -= take
                if (chunkOffset >= head.size) {
                    chunks.removeFirst()
                    chunkOffset = 0
                }
            }
            if (queuedBytes < queueCapacityBytes / 2) {
                notFull.signalAll()
            }
            return copied
        }
    }

    fun close() {
        val thread: Thread?
        lock.withLock {
            closed = true
            chunks.clear()
            chunkOffset = 0
            queuedBytes = 0
            thread = prefetchThread
            prefetchThread = null
            notEmpty.signalAll()
            notFull.signalAll()
        }
        thread?.interrupt()
        closeUpstream()
    }

    companion object {
        const val DEFAULT_QUEUE_CAPACITY_BYTES = 6 * 1024 * 1024
    }
}

/**
 * Pure FLV tag-level splice reader (unit-tested directly without Android or threads).
 *
 * Emits a single FLV header and complete tags (including PreviousTagSize). Across window
 * reconnects:
 *  - deduplicates overlapped audio & video tags independently by timestamp;
 *  - skips identical AVC/AAC sequence headers and re-emits them only when codec config changes;
 *  - handles monotonic timestamp rebasing when upstream resets timestamps (e.g. movie switch);
 *  - waits for an IDR video keyframe after a real timestamp gap so decoders never get orphan P/B frames;
 *  - bounds tag allocations to prevent OOM on corrupted streams;
 *  - paces reconnects relative to window open time so sliding windows keep overlapping.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class LiveFlvReader(
    private val input: DataReader,
    private val nowMs: () -> Long,
    private val enableProactiveHandoff: Boolean = false,
    private val onStaleWindow: (Int) -> Unit = {},
    private val reopen: (Long) -> Unit,
) : DataReader {
    private var packet = ByteArray(INITIAL_PACKET_BYTES)
    private var position = 0
    private var limit = 0
    private var started = false
    private var handoffTriggered = false
    private var retries = 0
    private var gapMissRetries = 0

    // Timing state for adaptive window pacing.
    private var windowOpenedAt = 0L
    private var windowMinRawTime = Long.MAX_VALUE
    private var windowMaxRawTime = -1L
    private var windowNewMediaMs = 0L
    private var prevWindowMinOut = Long.MAX_VALUE
    private var observedWindowSpanMs = 0L
    private var lastGapMs = 0L

    // Splice & continuity state (in output timeline ms, after timestampOffset).
    private var firstOutTime = -1L
    private val lastOutTime = LongArray(2) { -1L } // 0 = audio, 1 = video
    private val skipThrough = LongArray(2) { -1L }
    private var timestampOffset = 0L
    private var pendingRebaseCheck = false
    private var waitingForKeyframe = false
    private var keyframeAudioFloor = -1L

    // Last emitted codec sequence headers (AAC / AVC) to avoid duplicate config emission.
    private var lastSeqHeader = arrayOfNulls<ByteArray>(2)

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (!started) {
            windowOpenedAt = nowMs()
            if (!readHeader()) return -1
            started = true
        }
        while (position == limit) {
            val tagStatus = readTagSafe()
            if (tagStatus == TAG_OK) continue
            if (enableProactiveHandoff && !handoffTriggered && firstOutTime >= 0) {
                handoffTriggered = true
                return RESULT_HANDOFF_PREFETCH
            }
            if (!reconnect(afterIoError = tagStatus == TAG_IO_ERROR, afterGapMiss = tagStatus == TAG_RETRY_GAP_MISS)) return -1
        }
        return drainPacket(buffer, offset, length)
    }

    /** Called by [LiveFlvStreamReader]'s prefetch thread after handoff. */
    internal fun readPrefetch(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (position == limit && handoffTriggered) {
            handoffTriggered = false
            if (!reconnect(afterIoError = false)) return -1
        }
        while (position == limit) {
            val tagStatus = readTagSafe()
            if (tagStatus == TAG_OK) continue
            if (!reconnect(afterIoError = tagStatus == TAG_IO_ERROR, afterGapMiss = tagStatus == TAG_RETRY_GAP_MISS)) return -1
        }
        return drainPacket(buffer, offset, length)
    }

    private fun drainPacket(buffer: ByteArray, offset: Int, length: Int): Int {
        val count = minOf(length, limit - position)
        packet.copyInto(buffer, offset, position, position + count)
        position += count
        if (position == limit && packet.size > SHRINK_THRESHOLD_BYTES) {
            packet = ByteArray(INITIAL_PACKET_BYTES)
            position = 0
            limit = 0
        }
        return count
    }

    private fun readTagSafe(): Int {
        return try {
            when (readTag()) {
                TAG_OK -> TAG_OK
                TAG_RETRY_GAP_MISS -> TAG_RETRY_GAP_MISS
                else -> TAG_EOF
            }
        } catch (e: InterruptedIOException) {
            throw e
        } catch (e: IOException) {
            if (Thread.currentThread().isInterrupted || firstOutTime < 0) throw e
            runCatching { Log.w(TAG, "FLV tag read error, reconnecting: ${e.message}") }
            TAG_IO_ERROR
        }
    }

    private fun reconnect(afterIoError: Boolean, afterGapMiss: Boolean = false): Boolean {
        if (firstOutTime < 0) return false
        lastOutTime.copyInto(skipThrough)

        // Update observed sliding window duration from the just-completed window (ignore tiny cache-miss fragments).
        if (windowMinRawTime != Long.MAX_VALUE && !afterGapMiss) {
            prevWindowMinOut = windowMinRawTime + timestampOffset
        }
        if (!afterGapMiss && windowMaxRawTime >= 0 && windowMinRawTime != Long.MAX_VALUE && windowMaxRawTime > windowMinRawTime) {
            val span = windowMaxRawTime - windowMinRawTime
            if (span in 2_000L..60_000L) {
                observedWindowSpanMs = if (observedWindowSpanMs == 0L) span
                else (observedWindowSpanMs * 3 + span) / 4
            }
        }

        if (retries > 0) onStaleWindow(retries)

        while (retries < MAX_RETRIES) {
            val delay = computeReconnectDelayMs(retries, afterIoError, afterGapMiss)
            retries++
            try {
                reopen(delay)
                windowOpenedAt = nowMs()
                windowMinRawTime = Long.MAX_VALUE
                windowMaxRawTime = -1L
                windowNewMediaMs = 0L
                pendingRebaseCheck = true
                waitingForKeyframe = false
                keyframeAudioFloor = -1L
                if (readHeader()) {
                    position = limit // ExoPlayer already consumed the original FLV file header.
                    return true
                }
            } catch (e: IOException) {
                if (e is InterruptedIOException || Thread.currentThread().isInterrupted || retries == MAX_RETRIES) {
                    throw e
                }
                runCatching { Log.w(TAG, "FLV reopen retry=$retries/$MAX_RETRIES err=${e.message}") }
            }
        }
        return false
    }

    private fun computeReconnectDelayMs(attempt: Int, afterIoError: Boolean, afterGapMiss: Boolean): Long {
        if (afterGapMiss) return 200L
        if (afterIoError && attempt == 0) return 300L
        if (attempt > 0) {
            // Fast retry for CDN cache-miss stale windows, ramping up cleanly on repeated failures.
            return when (attempt) {
                1 -> 250L
                2 -> 350L
                3 -> 500L
                4 -> 750L
                5 -> 1000L
                else -> 1200L
            }
        }
        val elapsedSinceOpen = (nowMs() - windowOpenedAt).coerceAtLeast(0L)
        if (lastGapMs > 0L) {
            return if (elapsedSinceOpen < 300L) 200L else 0L
        }
        // If the previous window only produced a tiny cache-miss fragment (< 600 ms new media),
        // retry quickly instead of waiting a full interval so we catch a full overlapping GOP cache hit.
        if (windowNewMediaMs in 1L..599L) {
            return 350L
        }
        val span = observedWindowSpanMs
        if (span > 0L) {
            // Target ~32% of the server's sliding window from window open (for 7 s Huya -> ~2.1 s, ~5 s overlap margin).
            val targetInterval = (span * 32L / 100L).coerceIn(1000L, 2100L)
            return (targetInterval - elapsedSinceOpen).coerceIn(0L, 2100L)
        }
        return 500L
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

    private fun readTag(): Int {
        if (!fill(0, 11)) return TAG_EOF
        val dataSize = uint24(1)
        if (dataSize > MAX_TAG_BYTES) {
            throw IOException("FLV tag too large: $dataSize bytes")
        }
        val size = dataSize + 15
        if (size > packet.size) packet = packet.copyOf(size)
        if (!fill(11, size)) return TAG_EOF

        val type = packet[0].toInt() and 0x1F
        val rawTime = readTagTimestamp()

        if (type == TAG_AUDIO || type == TAG_VIDEO) {
            val track = type - TAG_AUDIO
            val isSeqHeader = isSequenceHeader(type, dataSize)

            // Sequence headers (AAC/AVC config) often carry rawTime=0 or window-start timestamp.
            // Deduplicate by payload bytes rather than timestamp so we neither emit redundant configs
            // nor miss a genuine resolution/SPS/PPS change!
            if (isSeqHeader) {
                val payload = packet.copyOfRange(11, 11 + dataSize)
                val prev = lastSeqHeader[track]
                if (prev != null && prev.contentEquals(payload)) {
                    return TAG_OK
                }
                lastSeqHeader[track] = payload
                val headerTime = if (firstOutTime < 0) rawTime else maxOf(lastOutTime[0], lastOutTime[1], 0L)
                if (headerTime != rawTime) writeTagTimestamp(headerTime)
                position = 0
                limit = size
                return TAG_OK
            }

            if (rawTime < windowMinRawTime) windowMinRawTime = rawTime
            if (rawTime > windowMaxRawTime) windowMaxRawTime = rawTime

            val checkedRebase = pendingRebaseCheck
            if (checkedRebase) {
                pendingRebaseCheck = false
                var candidateOut = rawTime + timestampOffset
                val ref = maxOf(skipThrough[0], skipThrough[1])
                if (ref >= 0L && candidateOut - ref > WRAP_DETECT_THRESHOLD_MS &&
                    timestampOffset >= FLV_TIMESTAMP_MODULO_MS
                ) {
                    // Sliding window after a 32-bit wrap still begins with pre-wrap overlap tags.
                    timestampOffset -= FLV_TIMESTAMP_MODULO_MS
                    candidateOut = rawTime + timestampOffset
                }
                val jumpedBeforePrevWindow = prevWindowMinOut != Long.MAX_VALUE &&
                    candidateOut < prevWindowMinOut - TIMESTAMP_RESET_BACKWARD_MS
                val resetNearZero = rawTime < 2_000L && ref > 15_000L && candidateOut < ref - 15_000L
                if (ref >= 0 && (jumpedBeforePrevWindow || resetNearZero)) {
                    // Upstream reset timestamps (e.g. carousel switched movie or CDN restarted).
                    timestampOffset = (ref + 40L) - rawTime
                    lastGapMs = 0L
                    gapMissRetries = 0
                    runCatching { Log.i(TAG, "FLV timestamp reset detected, rebasing offset=$timestampOffset") }
                } else if (ref >= 0 && candidateOut > ref + KEYFRAME_GAP_THRESHOLD_MS) {
                    // A CDN cache-miss node can serve a tiny recent fragment without the 5-7 s GOP cache.
                    // Retry quickly once/twice before accepting a gap in case the next request hits a full cache node!
                    if (gapMissRetries < MAX_GAP_MISS_RETRIES && retries < MAX_RETRIES) {
                        gapMissRetries++
                        return TAG_RETRY_GAP_MISS
                    }
                    gapMissRetries = 0
                    lastGapMs = candidateOut - ref
                    if (skipThrough[1] >= 0) {
                        waitingForKeyframe = true
                        keyframeAudioFloor = -1L
                    }
                    runCatching { Log.w(TAG, "FLV window gap=${lastGapMs}ms, resyncing on next keyframe") }
                } else {
                    lastGapMs = 0L
                    gapMissRetries = 0
                }
            }

            var outTime = rawTime + timestampOffset
            if (!checkedRebase) {
                val maxLastOut = maxOf(lastOutTime[0], lastOutTime[1])
                if (maxLastOut >= 0L) {
                    if (outTime + WRAP_DETECT_THRESHOLD_MS < maxLastOut) {
                        // 32-bit unsigned FLV timestamp wrapped at 0xFFFFFFFF (~49.7 days uptime) mid-stream.
                        timestampOffset += FLV_TIMESTAMP_MODULO_MS
                        outTime = rawTime + timestampOffset
                        runCatching { Log.i(TAG, "FLV 32-bit timestamp wrap detected, offset=$timestampOffset") }
                    } else if (outTime - maxLastOut > WRAP_DETECT_THRESHOLD_MS && timestampOffset >= FLV_TIMESTAMP_MODULO_MS) {
                        // Interleaved pre-wrap tag from the companion track arriving just after the epoch bump.
                        outTime -= FLV_TIMESTAMP_MODULO_MS
                    }
                }
            }
            if (outTime <= skipThrough[track]) return TAG_OK

            if (waitingForKeyframe) {
                if (type == TAG_VIDEO) {
                    if (!isVideoKeyframe(dataSize)) {
                        return TAG_OK
                    }
                    waitingForKeyframe = false
                    keyframeAudioFloor = (outTime - 80L).coerceAtLeast(skipThrough[0])
                } else {
                    // Hold audio until the post-gap video keyframe establishes alignment.
                    return TAG_OK
                }
            } else if (type == TAG_AUDIO && keyframeAudioFloor >= 0 && outTime < keyframeAudioFloor) {
                return TAG_OK
            }

            if (outTime != rawTime) writeTagTimestamp(outTime)
            if (firstOutTime < 0) {
                firstOutTime = outTime
            }
            if (outTime > lastOutTime[track]) {
                val prevEnd = skipThrough[track]
                if (prevEnd >= 0) {
                    windowNewMediaMs = maxOf(windowNewMediaMs, outTime - prevEnd)
                }
                lastOutTime[track] = outTime
                retries = 0
                gapMissRetries = 0
            }
        } else {
            if (!pendingRebaseCheck) {
                val maxLastOut = maxOf(lastOutTime[0], lastOutTime[1])
                if (maxLastOut >= 0L && rawTime + timestampOffset + WRAP_DETECT_THRESHOLD_MS < maxLastOut) {
                    // 32-bit unsigned FLV timestamp wrapped at 0xFFFFFFFF (~49.7 days uptime) mid-stream.
                    timestampOffset += FLV_TIMESTAMP_MODULO_MS
                    runCatching { Log.i(TAG, "FLV 32-bit timestamp wrap detected, offset=$timestampOffset") }
                }
            }

            val outTime = rawTime + timestampOffset
            if (outTime <= maxOf(skipThrough[0], skipThrough[1])) return TAG_OK
            if (outTime != rawTime) writeTagTimestamp(outTime)
        }

        position = 0
        limit = size
        return TAG_OK
    }

    private fun isSequenceHeader(type: Int, dataSize: Int): Boolean {
        if (dataSize < 2) return false
        val first = packet[11].toInt() and 0xFF
        val pktType = packet[12].toInt() and 0xFF
        return when (type) {
            TAG_AUDIO -> ((first ushr 4) == 10) && pktType == 0 // AAC sequence header
            TAG_VIDEO -> {
                val isExHeader = (first and 0x80) != 0
                if (isExHeader) {
                    (first and 0x0F) == 0 // Enhanced FLV PacketTypeSequenceStart
                } else {
                    val codecId = first and 0x0F
                    (codecId == 7 || codecId == 12) && pktType == 0 // AVC or HEVC sequence header
                }
            }
            else -> false
        }
    }

    private fun isVideoKeyframe(dataSize: Int): Boolean {
        if (dataSize < 2) return false
        val first = packet[11].toInt() and 0xFF
        val isExHeader = (first and 0x80) != 0
        if (isExHeader) {
            val frameType = (first ushr 4) and 0x07
            val exPktType = first and 0x0F
            return frameType == 1 && (exPktType == 1 || exPktType == 3)
        }
        val frameType = (first ushr 4) and 0x0F
        val codecId = first and 0x0F
        if (frameType != 1) return false
        return if (codecId == 7 || codecId == 12) (packet[12].toInt() and 0xFF) == 1 else true
    }

    private fun readTagTimestamp(): Long =
        uint24(4).toLong() + ((packet[7].toLong() and 0xFFL) shl 24)

    private fun writeTagTimestamp(timeMs: Long) {
        val clamped = timeMs.coerceAtLeast(0L) and 0xFFFFFFFFL
        packet[4] = ((clamped ushr 16) and 0xFFL).toByte()
        packet[5] = ((clamped ushr 8) and 0xFFL).toByte()
        packet[6] = (clamped and 0xFFL).toByte()
        packet[7] = ((clamped ushr 24) and 0xFFL).toByte()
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

    internal companion object {
        private const val TAG = "LiveFlv"
        const val RESULT_HANDOFF_PREFETCH = -2
        private const val TAG_OK = 0
        private const val TAG_EOF = 1
        private const val TAG_IO_ERROR = 2
        private const val TAG_RETRY_GAP_MISS = 3
        private const val TAG_AUDIO = 8
        private const val TAG_VIDEO = 9
        const val MAX_RETRIES = 10
        private const val MAX_GAP_MISS_RETRIES = 5
        const val MAX_TAG_BYTES = 4 * 1024 * 1024
        private const val INITIAL_PACKET_BYTES = 16 * 1024
        private const val SHRINK_THRESHOLD_BYTES = 256 * 1024
        private const val TIMESTAMP_RESET_BACKWARD_MS = 5_000L
        private const val KEYFRAME_GAP_THRESHOLD_MS = 250L
        private const val FLV_TIMESTAMP_MODULO_MS = 0x1_0000_0000L
        private const val WRAP_DETECT_THRESHOLD_MS = 0x8000_0000L
    }
}
