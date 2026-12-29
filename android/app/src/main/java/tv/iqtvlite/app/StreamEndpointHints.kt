package tv.iqtvlite.app

import androidx.media3.common.C
import androidx.media3.common.MimeTypes
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.HttpDataSource
import androidx.media3.exoplayer.source.UnrecognizedInputFormatException
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy

/**
 * 流端点协议与 MIME 回退缓存（RTSP Elementary TTL 缓存、无后缀 302 HLS/DASH MIME 提示、
 * 终态 HTTP 状态码快速失败策略）。
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal object StreamEndpointHints {
    private data class TimedRtspUri(val uri: String, val cachedAtMs: Long)

    private const val RTSP_ELEMENTARY_CACHE_TTL_MS = 5 * 60_000L

    /** 记录无标准后缀但经链式 302 指向 HLS/DASH 的地址（URL -> MIME），下次切台 0ms 直走对应 MediaSource。 */
    private val streamMimeHintCache = LinkedHashMap<StreamEndpoint, String>()

    /** 记录已探测为标准 Elementary RTP（非 MP2T）的 RTSP 端点，后续切台直走 Media3 RtspMediaSource（5 分钟 TTL 防止 302 Token 过期）。 */
    private val rtspElementaryCache = LinkedHashMap<StreamEndpoint, TimedRtspUri>()

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    fun cachedRtspElementaryUri(endpoint: StreamEndpoint, nowMs: Long = monotonicNowMs()): String? =
        synchronized(rtspElementaryCache) {
            val entry = rtspElementaryCache[endpoint] ?: return@synchronized null
            if (nowMs - entry.cachedAtMs > RTSP_ELEMENTARY_CACHE_TTL_MS) {
                rtspElementaryCache.remove(endpoint)
                return@synchronized null
            }
            entry.uri
        }

    fun rememberRtspElementaryUri(endpoint: StreamEndpoint, resolvedUri: String, nowMs: Long = monotonicNowMs()) {
        synchronized(rtspElementaryCache) {
            if (rtspElementaryCache.size >= 128 && !rtspElementaryCache.containsKey(endpoint)) {
                val it = rtspElementaryCache.entries.iterator()
                if (it.hasNext()) {
                    it.next()
                    it.remove()
                }
            }
            rtspElementaryCache[endpoint] = TimedRtspUri(resolvedUri, nowMs)
        }
    }

    fun clearRtspElementaryUri(endpoint: StreamEndpoint) {
        synchronized(rtspElementaryCache) {
            rtspElementaryCache.remove(endpoint)
        }
    }

    fun isRtspUrl(url: String): Boolean =
        url.startsWith("rtsp://", ignoreCase = true) || url.startsWith("rtsps://", ignoreCase = true)

    fun findRtspElementaryFallback(error: Throwable?): RtspElementaryFallbackException? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is RtspElementaryFallbackException) return cur
            cur = cur.cause
            depth++
        }
        return null
    }

    fun nextMimeFallback(
        streamUrl: String,
        errorCode: Int,
        cause: Throwable?,
        currentMimeHint: String?,
    ): String? {
        if (!streamUrl.startsWith("http://", ignoreCase = true) && !streamUrl.startsWith("https://", ignoreCase = true)) {
            return null
        }
        val pathOnly = streamUrl.substringBefore('?').substringBefore('#')
        val isContainerUnsupported =
            errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                cause is UnrecognizedInputFormatException
        val isManifestMalformed =
            errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
        return when (currentMimeHint) {
            null -> {
                if (pathOnly.endsWith(".m3u8", ignoreCase = true) || pathOnly.endsWith(".mpd", ignoreCase = true)) {
                    null
                } else if (isContainerUnsupported) {
                    MimeTypes.APPLICATION_M3U8
                } else {
                    null
                }
            }
            MimeTypes.APPLICATION_M3U8 -> {
                if (!pathOnly.endsWith(".m3u8", ignoreCase = true) && (isContainerUnsupported || isManifestMalformed)) {
                    MimeTypes.APPLICATION_MPD
                } else {
                    null
                }
            }
            else -> null
        }
    }

    fun shouldRetryAsHlsMime(
        streamUrl: String,
        errorCode: Int,
        cause: Throwable?,
        alreadyHlsHinted: Boolean,
    ): Boolean = nextMimeFallback(
        streamUrl = streamUrl,
        errorCode = errorCode,
        cause = cause,
        currentMimeHint = if (alreadyHlsHinted) MimeTypes.APPLICATION_M3U8 else null,
    ) == MimeTypes.APPLICATION_M3U8

    fun cachedMimeHint(url: StreamEndpoint): String? = synchronized(streamMimeHintCache) {
        streamMimeHintCache[url]
    }

    fun rememberMimeHint(url: StreamEndpoint, mimeType: String) = synchronized(streamMimeHintCache) {
        if (streamMimeHintCache.size >= 256 && !streamMimeHintCache.containsKey(url)) {
            val it = streamMimeHintCache.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
        streamMimeHintCache[url] = mimeType
    }

    fun clearMimeHint(url: StreamEndpoint) = synchronized(streamMimeHintCache) {
        streamMimeHintCache.remove(url)
    }

    fun shouldRetryRedirected403(originalHost: String, response: okhttp3.Response): Boolean =
        response.code == 403 &&
            response.priorResponse != null &&
            !response.request.url.host.equals(originalHost, ignoreCase = true)

    fun extractHttpStatusCode(error: Throwable?): Int? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
            depth++
        }
        return null
    }

    val liveLoadErrorPolicy = LiveLoadErrorHandlingPolicy()
}

/**
 * Fails fast on terminal / token-expired HTTP responses (401/403/404/410/605) instead of
 * burning 4x Media3 exponential-backoff retries on a dead or expired URL.
 */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class LiveLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
    override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
        if (StreamEndpointHints.findRtspElementaryFallback(loadErrorInfo.exception) != null) {
            return C.TIME_UNSET
        }
        val status = StreamEndpointHints.extractHttpStatusCode(loadErrorInfo.exception)
        if (status != null && isTerminalHttpStatus(status)) {
            return C.TIME_UNSET
        }
        return super.getRetryDelayMsFor(loadErrorInfo)
    }

    companion object {
        private val TERMINAL_HTTP_STATUS_CODES = setOf(401, 403, 404, 410, 605)
        internal fun isTerminalHttpStatus(statusCode: Int): Boolean = statusCode in TERMINAL_HTTP_STATUS_CODES
    }
}
