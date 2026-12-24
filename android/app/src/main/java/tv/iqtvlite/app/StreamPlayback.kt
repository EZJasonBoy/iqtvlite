package tv.iqtvlite.app

import android.content.Context
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.upstream.DefaultLoadErrorHandlingPolicy
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Immutable request headers per media source; old in-flight requests keep their own UA. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
object StreamPlayback {
    private const val TAG = "IQTV-METRICS"
    private const val WATCHDOG_TAG = "IQTV-WATCHDOG"
    private val sequence = AtomicLong()
    // t225: one first-frame watchdog per player (see FirstFrameWatchdogPolicy).
    private val watchdogs = java.util.WeakHashMap<ExoPlayer, FirstFrameWatchdogPolicy.Watchdog>()
    private val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // t228 (WATCHDOG-RELEASE-01): the timers must be cancellable, otherwise one can wake up after the
    // player was released and touch it / the old Activity's Context.
    private val watchdogJobs = java.util.WeakHashMap<ExoPlayer, Job>()
    /** Cancels any armed first-frame watchdog (e.g. when entering audio-only mode). */
    fun cancelWatchdog(player: ExoPlayer?) {
        player ?: return
        watchdogJobs.remove(player)?.cancel()
        watchdogs.remove(player)?.cancel()
    }
    private val sessions = java.util.WeakHashMap<ExoPlayer, Metrics>()
    /** 记录无标准后缀但经链式 302 指向 HLS/DASH 的地址（URL -> MIME），下次切台 0ms 直走对应 MediaSource。 */
    private val streamMimeHintCache = LinkedHashMap<StreamEndpoint, String>()
    private data class TimedRtspUri(val uri: String, val cachedAtMs: Long)
    private const val RTSP_ELEMENTARY_CACHE_TTL_MS = 5 * 60_000L
    /** 记录已探测为标准 Elementary RTP（非 MP2T）的 RTSP 端点，后续切台直走 Media3 RtspMediaSource（5 分钟 TTL 防止 302 Token 过期）。 */
    private val rtspElementaryCache = LinkedHashMap<StreamEndpoint, TimedRtspUri>()

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    internal fun cachedRtspElementaryUri(endpoint: StreamEndpoint, nowMs: Long = monotonicNowMs()): String? =
        synchronized(rtspElementaryCache) {
            val entry = rtspElementaryCache[endpoint] ?: return@synchronized null
            if (nowMs - entry.cachedAtMs > RTSP_ELEMENTARY_CACHE_TTL_MS) {
                rtspElementaryCache.remove(endpoint)
                return@synchronized null
            }
            entry.uri
        }

    internal fun rememberRtspElementaryUri(endpoint: StreamEndpoint, resolvedUri: String, nowMs: Long = monotonicNowMs()) {
        synchronized(rtspElementaryCache) {
            if (rtspElementaryCache.size >= 128 && !rtspElementaryCache.containsKey(endpoint)) {
                val it = rtspElementaryCache.entries.iterator()
                if (it.hasNext()) { it.next(); it.remove() }
            }
            rtspElementaryCache[endpoint] = TimedRtspUri(resolvedUri, nowMs)
        }
    }

    internal fun clearRtspElementaryUri(endpoint: StreamEndpoint) {
        synchronized(rtspElementaryCache) {
            rtspElementaryCache.remove(endpoint)
        }
    }

    private fun isRtspUrl(url: String): Boolean =
        url.startsWith("rtsp://", ignoreCase = true) || url.startsWith("rtsps://", ignoreCase = true)

    private fun findRtspElementaryFallback(error: Throwable?): RtspElementaryFallbackException? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is RtspElementaryFallbackException) return cur
            cur = cur.cause
            depth++
        }
        return null
    }

    internal fun nextMimeFallback(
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
            errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
                cause is androidx.media3.exoplayer.source.UnrecognizedInputFormatException
        val isManifestMalformed =
            errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED
        return when (currentMimeHint) {
            null -> {
                if (pathOnly.endsWith(".m3u8", ignoreCase = true) || pathOnly.endsWith(".mpd", ignoreCase = true)) {
                    null
                } else if (isContainerUnsupported) {
                    androidx.media3.common.MimeTypes.APPLICATION_M3U8
                } else {
                    null
                }
            }
            androidx.media3.common.MimeTypes.APPLICATION_M3U8 -> {
                if (!pathOnly.endsWith(".m3u8", ignoreCase = true) && (isContainerUnsupported || isManifestMalformed)) {
                    androidx.media3.common.MimeTypes.APPLICATION_MPD
                } else {
                    null
                }
            }
            else -> null
        }
    }

    internal fun shouldRetryAsHlsMime(
        streamUrl: String,
        errorCode: Int,
        cause: Throwable?,
        alreadyHlsHinted: Boolean,
    ): Boolean = nextMimeFallback(
        streamUrl = streamUrl,
        errorCode = errorCode,
        cause = cause,
        currentMimeHint = if (alreadyHlsHinted) androidx.media3.common.MimeTypes.APPLICATION_M3U8 else null,
    ) == androidx.media3.common.MimeTypes.APPLICATION_M3U8

    private fun cachedMimeHint(url: StreamEndpoint): String? = synchronized(streamMimeHintCache) {
        streamMimeHintCache[url]
    }

    private fun rememberMimeHint(url: StreamEndpoint, mimeType: String) = synchronized(streamMimeHintCache) {
        if (streamMimeHintCache.size >= 256 && !streamMimeHintCache.containsKey(url)) {
            val it = streamMimeHintCache.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
        streamMimeHintCache[url] = mimeType
    }

    private fun clearMimeHint(url: StreamEndpoint) = synchronized(streamMimeHintCache) {
        streamMimeHintCache.remove(url)
    }

    /** t40：当前 player 的渲染帧间隔推断 fps（无数据返回 null）。供信息卡帧率回退使用。 */
    fun inferredFrameRate(player: ExoPlayer?): Float? = player?.let { sessions[it]?.inferredFrameRate() }

    fun outputCadence(player: ExoPlayer): StateFlow<Float?>? = sessions[player]?.cadence?.stable

    fun restore(context: Context, url: String, title: String): Channel {
        val prefs = context.getSharedPreferences("iptv_stream", Context.MODE_PRIVATE)
        return if (prefs.getString("url", null) == url) {
            val headers = runCatching {
                val raw = prefs.getString("headers_json", null).orEmpty()
                if (raw.isBlank()) emptyMap() else {
                    val obj = org.json.JSONObject(raw)
                    buildMap {
                        val keys = obj.keys()
                        while (keys.hasNext()) {
                            val k = keys.next()
                            val v = obj.optString(k)
                            if (k.isNotBlank() && v.isNotBlank()) put(k, v)
                        }
                    }
                }
            }.getOrDefault(emptyMap())
            Channel(
                title = title,
                url = url,
                id = prefs.getLong("id", 0L),
                userAgent = prefs.getString("ua", null),
                referrer = prefs.getString("referrer", null),
                customHeaders = headers,
            )
        } else Channel(title = title, url = url)
    }
    fun release(player: ExoPlayer) {
        // t228 (RELEASE-01): kill the timers first, then the policy, then the player.
        watchdogJobs.remove(player)?.cancel()
        watchdogs.remove(player)?.cancel()
        sessions.remove(player)?.let {
            it.dispose()
            PlaybackSession.clear(it.mediaIdForSession())
            it.cadence?.let { c -> player.clearVideoFrameMetadataListener(c) }
            player.removeAnalyticsListener(it)
        }
        player.release()
    }
    fun prepare(player: ExoPlayer, context: Context, channel: Channel, streamUrl: String = channel.url): PreparedPlayback =
        prepare(player, context, MediaPlaybackRequest(channel, streamUrl), PlaybackIntent())

    /** 应用内画中画辅助播放器准备：共享 UA / Header 规则，静音且跳过主路径探针与看门狗。 */
    fun prepareAuxiliaryMutedPlayer(player: ExoPlayer, context: Context, channel: Channel) {
        val req = MediaPlaybackRequest(channel)
        val endpoint = StreamDefaults.current(context).resolve(req)
        val headers = endpoint.headers
        val experiment = JingcaiExperiment.parse(Prefs.getJingcaiExperiment(context))
        val http: androidx.media3.datasource.DataSource.Factory =
            if (JingcaiExperiment.usePlatformHttpDataSource(experiment)) {
                androidx.media3.datasource.DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setUserAgent(headers.getValue("User-Agent"))
                    .setDefaultRequestProperties(headers)
            } else {
                OkHttpDataSource.Factory(NetUtil.okHttpClient)
                    .setUserAgent(headers.getValue("User-Agent"))
                    .setDefaultRequestProperties(headers)
            }
        val dataSourceFactory = IptvStreamDataSourceFactory(context, http)
        val auxExtractors = tsExtractors(channel, req.streamUrl, emptyList(), experiment)
        val factory = DefaultMediaSourceFactory(
            dataSourceFactory, auxExtractors,
            androidx.media3.extractor.text.DefaultSubtitleParserFactory(),
        )
        player.volume = 0f
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
            .build()
        val auxItem = MediaItem.Builder().setUri(req.streamUrl).apply {
            cachedMimeHint(endpoint)?.let { setMimeType(it) }
        }.build()
        val auxUserAgent = headers.getValue("User-Agent")
        player.setMediaSource(
            createMediaSource(
                defaultFactory = factory,
                dataSourceFactory = dataSourceFactory,
                extractors = auxExtractors,
                item = auxItem,
                userAgent = auxUserAgent,
                rtspElementaryUri = cachedRtspElementaryUri(endpoint),
            )
        )
        player.prepare()
        player.playWhenReady = true
    }

    private fun tsExtractors(
        channel: Channel, streamUrl: String, captions: List<Format>, experiment: JingcaiExperiment.Mode,
    ): ProgressiveTsExtractors {
        val baseSearchBytes = JingcaiExperiment.tsSearchBytes(experiment)
        val isHighBitrateLive = streamUrl.startsWith("rtp://", ignoreCase = true) ||
            streamUrl.startsWith("udp://", ignoreCase = true) ||
            channel.title.contains("4K", ignoreCase = true) ||
            channel.group.orEmpty().contains("4K", ignoreCase = true)
        val effectiveSearchBytes = if (isHighBitrateLive) maxOf(baseSearchBytes, 2_632_000) else baseSearchBytes
        return ProgressiveTsExtractors(captions, effectiveSearchBytes)
    }

    internal fun shouldRetryRedirected403(originalHost: String, response: okhttp3.Response): Boolean =
        response.code == 403 &&
            response.priorResponse != null &&
            !response.request.url.host.equals(originalHost, ignoreCase = true)

    internal fun extractHttpStatusCode(error: Throwable?): Int? {
        var cur = error
        var depth = 0
        while (cur != null && depth < 8) {
            if (cur is androidx.media3.datasource.HttpDataSource.InvalidResponseCodeException) {
                return cur.responseCode
            }
            cur = cur.cause
            depth++
        }
        return null
    }

    /**
     * Fails fast on terminal / token-expired HTTP responses (`401/403/404/410/605`) instead of
     * burning 4x Media3 exponential-backoff retries on a dead or expired URL — handing control
     * immediately to [LiveSourcePolicy] so expired tokens trigger playlist refresh in ~1 s and
     * dead 404 channels do not spam servers.
     */
    internal class LiveLoadErrorHandlingPolicy : DefaultLoadErrorHandlingPolicy() {
        override fun getRetryDelayMsFor(loadErrorInfo: LoadErrorHandlingPolicy.LoadErrorInfo): Long {
            if (findRtspElementaryFallback(loadErrorInfo.exception) != null) {
                return androidx.media3.common.C.TIME_UNSET
            }
            val status = extractHttpStatusCode(loadErrorInfo.exception)
            if (status != null && isTerminalHttpStatus(status)) {
                return androidx.media3.common.C.TIME_UNSET
            }
            return super.getRetryDelayMsFor(loadErrorInfo)
        }

        companion object {
            private val TERMINAL_HTTP_STATUS_CODES = setOf(401, 403, 404, 410, 605)
            internal fun isTerminalHttpStatus(statusCode: Int): Boolean = statusCode in TERMINAL_HTTP_STATUS_CODES
        }
    }

    private val liveLoadErrorPolicy = LiveLoadErrorHandlingPolicy()

    private fun createMediaSource(
        defaultFactory: DefaultMediaSourceFactory,
        dataSourceFactory: androidx.media3.datasource.DataSource.Factory,
        extractors: ProgressiveTsExtractors,
        item: MediaItem,
        userAgent: String,
        parseSubtitlesDuringExtraction: Boolean = false,
        rtspElementaryUri: String? = null,
    ): androidx.media3.exoplayer.source.MediaSource {
        val target = checkNotNull(item.localConfiguration)
        val scheme = target.uri.scheme?.lowercase(java.util.Locale.US)
        if (scheme == "rtsp" || scheme == "rtsps") {
            if (rtspElementaryUri != null) {
                val rtspItem = item.buildUpon().setUri(rtspElementaryUri).build()
                return RtspMediaSource.Factory()
                    .setForceUseRtpTcp(true)
                    .setUserAgent(userAgent)
                    .setTimeoutMs(10_000L)
                    .createMediaSource(rtspItem)
            }
            val rtspTsFactory = androidx.media3.datasource.DataSource.Factory {
                RtspTsDataSource(userAgent = userAgent)
            }
            return ProgressiveMediaSource.Factory(rtspTsFactory, extractors)
                .setLoadErrorHandlingPolicy(liveLoadErrorPolicy)
                .createMediaSource(item)
        }
        val contentType = androidx.media3.common.util.Util.inferContentTypeForUriAndMimeType(target.uri, target.mimeType)
        if (contentType != androidx.media3.common.C.CONTENT_TYPE_HLS) return defaultFactory.createMediaSource(item)
        return HlsMediaSource.Factory(dataSourceFactory)
            .setExtractorFactory(AvcTsHlsExtractorFactory())
            .setLoadErrorHandlingPolicy(liveLoadErrorPolicy)
            .apply {
                if (parseSubtitlesDuringExtraction) {
                    @Suppress("DEPRECATION")
                    experimentalParseSubtitlesDuringExtraction(true)
                }
            }
            .createMediaSource(item)
    }

    fun prepare(player: ExoPlayer, context: Context, request: MediaPlaybackRequest, intent: PlaybackIntent,
                zapTracking: Boolean = true,
                resume: CatchupResume? = null,
                hasAlternate: () -> Boolean = { false },
                onPlayable: (PreparedPlayback) -> Unit = {},
                onSustainedPlayback: (PreparedPlayback) -> Unit = {},
                onFailure: (PlaybackFailure) -> Unit = {}): PreparedPlayback {
        val channel = request.channel
        val streamUrl = request.streamUrl
        val rtpSession = RtpDiagnostics.beginMain()
        val headersJson = org.json.JSONObject(channel.customHeaders).toString()
        context.getSharedPreferences("iptv_stream", Context.MODE_PRIVATE).edit()
            .putString("url", channel.url)
            .putLong("id", channel.id)
            .putString("ua", channel.userAgent)
            .putString("referrer", channel.referrer)
            .putString("headers_json", headersJson)
            .apply()
        val metrics = sessions.getOrPut(player) {
            Metrics(player).also {
                player.addAnalyticsListener(it)
            }
        }
        val channelId = channel.id.takeIf { it != 0L } ?: RustBridge.stableId(RustBridge.stableId(0, Prefs.getLiveSource(context)), channel.tvgId ?: channel.url)
        val id = "c${channelId}-l${channel.url.hashCode().toUInt()}-s${sequence.incrementAndGet()}"
        val endpoint = StreamDefaults.current(context).resolve(request)
        val headers = endpoint.headers
        // t231: one at a time, all default OFF (see JingcaiExperiment).
        val experiment = JingcaiExperiment.parse(Prefs.getJingcaiExperiment(context))
        val http: androidx.media3.datasource.DataSource.Factory =
            if (JingcaiExperiment.usePlatformHttpDataSource(experiment)) {
                androidx.media3.datasource.DefaultHttpDataSource.Factory()
                    .setAllowCrossProtocolRedirects(true)
                    .setUserAgent(headers.getValue("User-Agent"))
                    .setDefaultRequestProperties(headers)
            } else {
                val diagClient = NetUtil.okHttpClient.newBuilder()
                    .addInterceptor { chain ->
                        val req = chain.request()
                        var resp = chain.proceed(req)
                        var redirectRetries = 0
                        // Cross-host 302 redirectors (e.g. Huya CDN pool) intermittently hand out a
                        // rejected 403 edge node; re-query the redirector up to 2 times without
                        // delaying direct non-redirected 403 token-expiry responses.
                        while (redirectRetries < 2 &&
                            shouldRetryRedirected403(req.url.host, resp) &&
                            !chain.call().isCanceled()
                        ) {
                            resp.close()
                            redirectRetries++
                            try {
                                Thread.sleep(250L)
                            } catch (_: InterruptedException) {
                                Thread.currentThread().interrupt()
                                throw java.io.InterruptedIOException("Interrupted during redirect 403 retry")
                            }
                            resp = chain.proceed(req)
                        }
                        val finalUrl = resp.request.url.toString()
                        val ct = resp.header("Content-Type").orEmpty().lowercase(java.util.Locale.US)
                        val isManifest = ct.contains("mpegurl") || ct.contains("dash+xml")
                        if (PlaybackSession.isCurrent(id)) PlaybackDiagCenter.updateResolvedStreamUrl(finalUrl, isManifest)
                        resp
                    }
                    .build()
                OkHttpDataSource.Factory(diagClient)
                    .setUserAgent(headers.getValue("User-Agent"))
                    .setDefaultRequestProperties(headers)
            }
        val captions = if (JingcaiExperiment.injectCaptions(experiment)) {
            listOf(androidx.media3.common.Format.Builder()
                .setSampleMimeType(androidx.media3.common.MimeTypes.APPLICATION_CEA608).setAccessibilityChannel(1).setLanguage("en").build())
        } else emptyList()
        val extractors = tsExtractors(channel, streamUrl, captions, experiment)

        JingcaiDiag.reset(experiment)
        val touchesPacketBytes = JingcaiExperiment.touchesPacketBytes(experiment)
        // t54：TS Probe —— 只在 `iqtv_probe_ts=1` 时开启，旁路缓存前 2MB（只读、不改变输出，同步写并打印后释放缓冲）。
        val probeEnabled = PerfTuning.probeTsEnabled(context)
        val probeLock = Any()
        var probeBuf: java.io.ByteArrayOutputStream? = if (probeEnabled) java.io.ByteArrayOutputStream(512 * 1024) else null
        var probeLogged = false
        val probe: ((ByteArray, Int) -> Unit)? = if (!probeEnabled) null else { bytes, n ->
            synchronized(probeLock) {
                val buf = probeBuf
                if (!probeLogged && buf != null) {
                    if (buf.size() < 2 * 1024 * 1024) buf.write(bytes, 0, n)
                    if (buf.size() >= 512 * 1024) {
                        probeLogged = true
                        val arr = buf.toByteArray()
                        probeBuf = null
                        val line = JingcaiTimeline.probeLine(JingcaiTimeline.probeTs(arr, arr.size))
                        android.util.Log.d("IQTV-JINGCAI-PROBE", line)
                    }
                }
            }
        }
        val liveHttp = if (request.isCatchup) http else androidx.media3.datasource.DataSource.Factory {
            LiveFlvDataSource(http)
        }
        val upstreamFactory = IptvStreamDataSourceFactory(context, liveHttp, rtpSession)
        // 为每个 DataSource 独立创建 JingcaiTsPipeline（避免 HLS/DASH 并发 Loader 共享崩溃）；
        // 即使 Release 关实验也透传纯零拷贝字节计数，消除线上字节统计盲区。
        val mediaDataSourceFactory = androidx.media3.datasource.DataSource.Factory {
            val perSourcePipeline = if (!touchesPacketBytes) null else {
                JingcaiTsPipeline(experiment) { line ->
                    if (android.util.Log.isLoggable(JingcaiExperiment.TAG, android.util.Log.DEBUG)) {
                        android.util.Log.d(JingcaiExperiment.TAG, line)
                    }
                }.also { JingcaiDiag.bindPipeline(it) }
            }
            JingcaiTsDataSource(upstreamFactory.createDataSource(), perSourcePipeline, probe)
        }
        val factory = DefaultMediaSourceFactory(
            mediaDataSourceFactory,
            extractors,
            androidx.media3.extractor.text.DefaultSubtitleParserFactory(),
        ).setLoadErrorHandlingPolicy(liveLoadErrorPolicy).apply {
            if (JingcaiExperiment.injectCaptions(experiment)) {
                @Suppress("DEPRECATION")
                experimentalParseSubtitlesDuringExtraction(true)
            }
        }
        val initialMimeHint = cachedMimeHint(endpoint)
        val item = MediaItem.Builder()
            .setUri(streamUrl)
            .setMediaId(id)
            .apply {
                if (initialMimeHint != null) setMimeType(initialMimeHint)
            }
            .build()
        val prepared = intent.prepared(request.copy(channel=channel.copy(id=channelId)), id, endpoint)
        val appLanguage = Prefs.getAppLanguage(context)
        fun timeout(rebuffer: Boolean = false) {
            if (!intent.isCurrent(prepared) || player.currentMediaItem?.mediaId != prepared.mediaId) return
            val sample = RtpDiagnostics.snapshot()
            val loss = sample.lossPercent.takeIf { sample.uri == streamUrl } ?: 0
            onFailure(PlaybackFailure(
                playback = prepared,
                errorCodeName = if (rebuffer) "LIVE_BUFFER_TIMEOUT" else "FIRST_FRAME_TIMEOUT",
                message = FirstFrameWatchdogPolicy.giveUpMessage(appLanguage, loss),
            ))
        }
        val startPosition = resume?.positionMs ?: androidx.media3.common.C.TIME_UNSET
        val autoplay = resume?.playWhenReady ?: true
        val userAgent = headers.getValue("User-Agent")
        val videoDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO)
        fun maybeArmVideoWatchdog() {
            if (!channel.radio && !videoDisabled) {
                armWatchdog(player, channelId, experiment, intent, prepared) { timeout() }
            } else {
                watchdogJobs.remove(player)?.cancel()
                watchdogs.remove(player)?.cancel()
            }
        }
        val mimeFallback: (String?) -> Unit = { nextMime ->
            if (nextMime != null) rememberMimeHint(endpoint, nextMime) else clearMimeHint(endpoint)
            val retryItem = MediaItem.Builder()
                .setUri(streamUrl)
                .setMediaId(id)
                .apply { if (nextMime != null) setMimeType(nextMime) }
                .build()
            Log.i("IQTV-PLAY", "Retrying with mime=${nextMime ?: "progressive"}")
            player.setMediaSource(
                createMediaSource(
                    defaultFactory = factory,
                    dataSourceFactory = mediaDataSourceFactory,
                    extractors = extractors,
                    item = retryItem,
                    userAgent = userAgent,
                    parseSubtitlesDuringExtraction = captions.isNotEmpty(),
                ),
                startPosition,
            )
            maybeArmVideoWatchdog()
            metrics.restartStartupCheck(prepared)
            player.prepare()
            player.playWhenReady = autoplay
        }
        val rtspElementaryFallback: (String) -> Unit = { resolvedUri ->
            rememberRtspElementaryUri(endpoint, resolvedUri)
            Log.i("IQTV-PLAY", "RTSP stream is elementary RTP, switching to Media3 RtspMediaSource")
            player.setMediaSource(
                createMediaSource(
                    defaultFactory = factory,
                    dataSourceFactory = mediaDataSourceFactory,
                    extractors = extractors,
                    item = item,
                    userAgent = userAgent,
                    parseSubtitlesDuringExtraction = captions.isNotEmpty(),
                    rtspElementaryUri = resolvedUri,
                ),
                startPosition,
            )
            maybeArmVideoWatchdog()
            metrics.restartStartupCheck(prepared)
            player.prepare()
            player.playWhenReady = autoplay
        }
        metrics.begin(
            prepared,
            onFailure,
            initialMimeHint = initialMimeHint,
            mimeRetryAction = mimeFallback,
            rtspFallbackAction = rtspElementaryFallback,
        )
        player.setMediaSource(
            createMediaSource(
                defaultFactory = factory,
                dataSourceFactory = mediaDataSourceFactory,
                extractors = extractors,
                item = item,
                userAgent = userAgent,
                parseSubtitlesDuringExtraction = captions.isNotEmpty(),
                rtspElementaryUri = cachedRtspElementaryUri(endpoint),
            ),
            startPosition,
        )
        metrics.watchPlayback(prepared, hasAlternate, onPlayable, onSustainedPlayback, ::timeout)
        // t204 (ZAP-TIMING-01): the stopwatch is armed at the USER entry (PlayerActivity.playChannel);
        // preparation only records its own timestamp, so the measurement is the real key-to-first-frame
        // latency rather than prepare-to-first-frame.
        if (zapTracking && android.util.Log.isLoggable("IQTV-ZAP", android.util.Log.DEBUG)) {
            // t216: the very first autoplay has no user zap; arm it here so cold start also produces a
            // ZAP line. A user entry has already armed the clock, so this is a no-op then.
            ZapTrace.armIfUnarmed(
                ZapTrace.zapKey(channelId, channel.url),
                android.os.SystemClock.elapsedRealtime()
            )
        }
        // t225/t228: arm BEFORE prepare — a fast first frame must never arrive un-armed (ARM-01).
        // Radio/audio-only channels and explicit Audio-Only mode do not produce video frames.
        maybeArmVideoWatchdog()
        PlaybackDiagCenter.onTune(channel.title, streamUrl)
        PlaybackDiagCenter.updateRequestHeaders(headers)
        if (zapTracking) ZapTrace.onPrepare(android.os.SystemClock.elapsedRealtime())
        player.prepare()
        // t27（冷启 rebuffer 实验③）：默认 0 = 立即 play（旧行为）；>0 时先攒缓冲再 play。
        // t27/t28：prebuffer 支持运行时实验开关（settings global，未设置时=生产默认 0）。
        // t54 实验 F：连接后延迟 1.2s 再播放（TTFF 由既有 ZAP 埋点照常报出）。
        val prebuffer = maxOf(
            PerfTuning.prebufferMs(context).toLong(),
            if (JingcaiExperiment.delayedStart(experiment)) JingcaiExperiment.DELAYED_START_MS else 0L,
        )
        if (prebuffer > 0L && autoplay) {
            player.playWhenReady = false
            metrics.schedulePrebufferPlay(prebuffer) {
                if (intent.isCurrent(prepared)) player.play()
            }
        } else {
            player.playWhenReady = autoplay
        }
        return prepared
    }

    /** t225/t228: arm a generation-stamped watchdog right before every prepare. */
    private fun armWatchdog(
        player: ExoPlayer,
        channelId: Long,
        experiment: JingcaiExperiment.Mode,
        intent: PlaybackIntent,
        prepared: PreparedPlayback,
        onGiveUp: () -> Unit,
    ) {
        // drop any timer of the previous channel before starting a new generation
        watchdogJobs.remove(player)?.cancel()
        val watchdog = watchdogs.getOrPut(player) { FirstFrameWatchdogPolicy.Watchdog() }
        val gen = watchdog.arm("$channelId")
        val playerRef = java.lang.ref.WeakReference(player)
        val job = watchdogScope.launch(Dispatchers.Main) {
            delay(watchdog.timeoutMillis())
            val activePlayer = playerRef.get() ?: return@launch
            // t228 (RELEASE-01/PAUSE-01): check ownership BEFORE touching the player, so a stale
            // generation can neither use a released player nor cancel the newer channel's watchdog.
            if (!watchdog.isCurrent(gen) || !intent.isCurrent(prepared) ||
                activePlayer.currentMediaItem?.mediaId != prepared.mediaId) return@launch
            // Pausing or disabling video must not trigger video watchdog retries.
            if (!activePlayer.playWhenReady || activePlayer.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
                activePlayer.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO)) {
                watchdog.cancel()
                return@launch
            }
            // t234: one escalation per player instance. The ladder decides rebuild → soft → give up;
            // re-preparing the SAME player is useless here because the video decoder was never created.
            watchdog.cancel()
            val key = "$channelId"
            val rebuildLadder = intent.rebuildLadder
            val stage = rebuildLadder.stageFor(key)
            when (ZapRebuildPolicy.actionFor(stage)) {
                ZapRebuildPolicy.Action.REBUILD, ZapRebuildPolicy.Action.SOFT -> {
                    val soft = ZapRebuildPolicy.actionFor(stage) == ZapRebuildPolicy.Action.SOFT
                    rebuildLadder.advance(key)
                    if (Log.isLoggable(JingcaiExperiment.TAG, Log.DEBUG)) {
                        Log.d(
                            JingcaiExperiment.TAG,
                            ZapRebuildPolicy.logLine(
                                if (soft) ZapRebuildPolicy.Action.SOFT else ZapRebuildPolicy.Action.REBUILD,
                                key
                            )
                        )
                    }
                    val handler = intent.rebuild
                    if (handler != null) {
                        // Activity releases this player and builds a fresh one (a new MediaCodec attempt).
                        handler(soft)
                    } else {
                        // No Activity hook (should not happen in the app): keep the old cheap retry.
                        try {
                            activePlayer.seekToDefaultPosition()
                            activePlayer.prepare()
                            activePlayer.play()
                        } catch (e: Exception) {
                            // never crash playback
                        }
                    }
                }
                ZapRebuildPolicy.Action.GIVE_UP -> {
                    // t231/t20: one diagnostic line per failed channel (DEBUG gated).
                    // giveup=1 + 时间轴/buffer 诊断（t20 加）：help acceptance grep 与归因。
                    val rtpSnap = RtpDiagnostics.snapshot()
                    if (Log.isLoggable(JingcaiExperiment.TAG, Log.DEBUG)) {
                        Log.d(
                            JingcaiExperiment.TAG,
                            "${ZapRebuildPolicy.logLine(ZapRebuildPolicy.Action.GIVE_UP, key)} giveup=1 stage=$stage rtpLoss=${rtpSnap.lossPercent}% rtpRx=${rtpSnap.receivedPackets} rtpLost=${rtpSnap.lostPackets}",
                        )
                        sessions[activePlayer]?.let { m -> Log.d(JingcaiExperiment.TAG, "diag ${m.diagnosticLine(experiment)}") }
                        Log.d(JingcaiExperiment.TAG, "IQTV-DIAG ${JingcaiDiag.fields()}")
                        sessions[activePlayer]?.let { m -> Log.d(JingcaiExperiment.TAG, "buffer ${m.bufferDiagnosticLine()}") }
                    }
                    onGiveUp()
                }
            }
        }
        watchdogJobs[player] = job
    }

    /** t225: the first frame cancels the watchdog for this player. */
    internal fun onFirstFrameForWatchdog(player: ExoPlayer) {
        watchdogs[player]?.onFirstFrame()
    }

    private class Metrics(player: ExoPlayer) : AnalyticsListener {
        private val playerRef = java.lang.ref.WeakReference(player)
        private val playerOrNull: ExoPlayer? get() = playerRef.get()

        fun cancelSummary() { audioSummaryJob?.cancel(); audioSummaryJob = null }

        fun dispose() {
            cancelSummary()
            cancelPlaybackChecks()
            audioSummaryScope.coroutineContext[Job]?.cancel()
        }

        /** The session this listener is bound to (no Player access). */
        fun mediaIdForSession(): String? = binding?.mediaId
        // t165: one debug summary per session, 60 s after prepare.
        private var audioSummaryJob: Job? = null
        private val audioSummaryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var binding: PreparedPlayback? = null
        private var onFailure: (PlaybackFailure) -> Unit = {}
        private var currentMimeHint: String? = null
        private var startedWithCachedMimeHint = false
        private var triedProgressiveFallback = false
        private var mimeRetryAction: ((String?) -> Unit)? = null
        private var rtspFallbackAction: ((String) -> Unit)? = null
        private var rtspFallbackUsed = false
        private var startupCheck: Job? = null
        private var prebufferJob: Job? = null
        private var rebufferCheck: Job? = null
        private var playableCheck: Job? = null
        private var sustainedCheck: Job? = null
        private var stallCheck: Job? = null
        private var playableCallback: ((PreparedPlayback) -> Unit)? = null
        private var sustainedCallback: ((PreparedPlayback) -> Unit)? = null
        private var alternateAvailable: () -> Boolean = { false }
        private var timeoutCallback: (Boolean) -> Unit = {}
        private val session get() = binding?.mediaId ?: ""
        private var preparedAt = 0L
        private var firstFrame = false
        private var audioStarted = false
        private var sustainedPlayingAccumMs = 0L
        private var sustainedPlayingSinceMs = 0L

        fun cancelPlaybackChecks() {
            startupCheck?.cancel()
            prebufferJob?.cancel()
            rebufferCheck?.cancel()
            playableCheck?.cancel()
            sustainedCheck?.cancel()
            stallCheck?.cancel()
            playableCallback = null
            sustainedCallback = null
            sustainedPlayingAccumMs = 0L
            sustainedPlayingSinceMs = 0L
        }

        fun schedulePrebufferPlay(delayMs: Long, action: () -> Unit) {
            prebufferJob?.cancel()
            prebufferJob = watchdogScope.launch(Dispatchers.Main) {
                delay(delayMs)
                action()
            }
        }

        fun restartStartupCheck(prepared: PreparedPlayback) {
            startupCheck?.cancel()
            if (prepared.request.isCatchup) return
            startupCheck = watchdogScope.launch(Dispatchers.Main) {
                delay(LiveSourcePolicy.LOSS_CHECK_MS)
                if (!owns(prepared)) return@launch
                if (alternateAvailable() && waitingForPlayback() &&
                    LiveSourcePolicy.hasSevereLoss(RtpDiagnostics.snapshot(), prepared.request.streamUrl)
                ) {
                    cancelWatchdog(playerOrNull)
                    timeoutCallback(false)
                    return@launch
                }
                delay(LiveSourcePolicy.START_TIMEOUT_MS - LiveSourcePolicy.LOSS_CHECK_MS)
                if (owns(prepared) && alternateAvailable() && waitingForPlayback()) {
                    cancelWatchdog(playerOrNull)
                    timeoutCallback(false)
                }
            }
        }

        fun watchPlayback(
            prepared: PreparedPlayback,
            hasAlternate: () -> Boolean,
            onPlayable: (PreparedPlayback) -> Unit,
            onSustainedPlayback: (PreparedPlayback) -> Unit,
            onTimeout: (Boolean) -> Unit,
        ) {
            alternateAvailable = hasAlternate
            playableCallback = onPlayable
            sustainedCallback = onSustainedPlayback
            timeoutCallback = onTimeout
            restartStartupCheck(prepared)
        }

        private fun owns(prepared: PreparedPlayback): Boolean {
            val p = playerOrNull ?: return false
            return binding == prepared && PlaybackSession.isCurrent(prepared.mediaId) &&
                p.currentMediaItem?.mediaId == prepared.mediaId
        }

        private fun audioIsPlaying(): Boolean {
            val p = playerOrNull ?: return false
            return p.isPlaying && p.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO) &&
                !p.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO) &&
                (!p.currentTracks.containsType(androidx.media3.common.C.TRACK_TYPE_VIDEO) ||
                    androidx.media3.common.C.TRACK_TYPE_VIDEO in p.trackSelectionParameters.disabledTrackTypes)
        }

        private fun waitingForPlayback(): Boolean {
            val p = playerOrNull ?: return false
            return p.playWhenReady && p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                !firstFrame && !audioIsPlaying()
        }

        private fun confirmPlayable() {
            val p = playerOrNull ?: return
            val prepared = binding ?: return
            if (!p.isPlaying || (!firstFrame && !audioIsPlaying())) return
            if (!firstFrame && !audioStarted) {
                firstFrameAt = SystemClock.elapsedRealtime()
                audioStarted = true
            }
            startupCheck?.cancel()
            val callback = playableCallback
            if (callback != null && playableCheck?.isActive != true) {
                playableCheck = watchdogScope.launch(Dispatchers.Main) {
                    delay(LiveSourcePolicy.CONFIRM_PLAYBACK_MS)
                    if (owns(prepared) && playerOrNull?.isPlaying == true) {
                        playableCallback = null
                        if (!prepared.request.isCatchup) {
                            StreamSourceRacer.recordSuccess(prepared.endpoint, (firstFrameAt - preparedAt).coerceAtLeast(1L))
                        }
                        callback(prepared)
                    }
                }
            }
            // Sustained healthy playback resets per-episode recovery budgets (e.g. rolling tokens).
            // Accumulate actual playing duration so brief HLS discontinuities or micro-rebuffers
            // do not endlessly reset the 30 s budget timer back to zero.
            if (!prepared.request.isCatchup && sustainedCallback != null && sustainedCheck?.isActive != true) {
                val nowMs = SystemClock.elapsedRealtime()
                if (sustainedPlayingSinceMs == 0L) sustainedPlayingSinceMs = nowMs
                val remaining = (LiveSourcePolicy.SUSTAINED_PLAYBACK_MS - sustainedPlayingAccumMs).coerceAtLeast(0L)
                sustainedCheck = watchdogScope.launch(Dispatchers.Main) {
                    if (remaining > 0L) delay(remaining)
                    if (owns(prepared) && playerOrNull?.isPlaying == true) {
                        sustainedCallback?.invoke(prepared)
                        sustainedCallback = null
                        sustainedPlayingSinceMs = 0L
                    }
                }
            }
            armLiveStallWatchdog(prepared)
        }

        private fun armLiveStallWatchdog(prepared: PreparedPlayback) {
            if (prepared.request.isCatchup || prepared.request.channel.radio || !firstFrame) return
            if (stallCheck?.isActive == true) return
            cadence?.lastFrameElapsedMs = SystemClock.elapsedRealtime()
            stallCheck = watchdogScope.launch(Dispatchers.Main) {
                while (owns(prepared)) {
                    delay(3_000L)
                    val p = playerOrNull ?: break
                    if (!owns(prepared)) break
                    val videoDisabled = androidx.media3.common.C.TRACK_TYPE_VIDEO in p.trackSelectionParameters.disabledTrackTypes
                    val videoSelected = p.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO)
                    if (videoDisabled || !videoSelected || !p.playWhenReady ||
                        p.playbackSuppressionReason != Player.PLAYBACK_SUPPRESSION_REASON_NONE ||
                        p.playbackState != Player.STATE_READY
                    ) {
                        cadence?.lastFrameElapsedMs = SystemClock.elapsedRealtime()
                        continue
                    }
                    val lastFrame = cadence?.lastFrameElapsedMs ?: 0L
                    val stalledFor = if (lastFrame > 0L) SystemClock.elapsedRealtime() - lastFrame else 0L
                    if (stalledFor >= LiveSourcePolicy.LIVE_STALL_TIMEOUT_MS) {
                        Log.w(WATCHDOG_TAG, "Live video stalled for ${stalledFor}ms in STATE_READY; recovering")
                        PlaybackDiagCenter.recordEvent("WATCHDOG", "live_stall_ms=$stalledFor")
                        cancelWatchdog(p)
                        cancelPlaybackChecks()
                        onFailure(PlaybackFailure(prepared, "LIVE_PLAYBACK_STALLED", message = "Video rendering stalled"))
                        break
                    }
                }
            }
        }
        private var firstFrameAt = 0L
        private var rebufferBytesAtStart = 0L
        private var bufferStart = 0L
        private var bufferingMs = 0L
        private var rebufferCount = 0
        private var droppedFrames = 0
        // t231 diagnosis state
        private var loaderBytes = 0L
        private var downstream = "none"

        @Volatile
        var cadence: VideoCadence? = null
            private set
        private val fpsWindow = FrameRateEstimator.FrameRateWindow()
        private val reusableWindow = androidx.media3.common.Timeline.Window()
        private var inferredFps: Float? = null
        fun inferredFrameRate(): Float? = cadence?.stable?.value ?: inferredFps

        override fun onVideoFrameProcessingOffset(
            eventTime: AnalyticsListener.EventTime,
            totalProcessingOffsetUs: Long,
            frameCount: Int,
        ) {
            if (!matches(eventTime)) return
            val nowMs = android.os.SystemClock.elapsedRealtime()
            fpsWindow.onFrameBatch(nowMs, frameCount)?.let {
                if (cadence?.stable?.value == null) inferredFps = it
            }
        }

        fun diagnosticLine(mode: JingcaiExperiment.Mode): String {
            // t20：bytes 取「onLoadCompleted 累计」与「DataSource 实读」的较大者（直播恒无 complete）。
            val line = JingcaiExperiment.diagnosticLine(
                mode = mode,
                bytesRead = maxOf(loaderBytes, JingcaiDiag.bytesRead()),
                firstByteMs = JingcaiDiag.firstByteMs(),
                downstreamFormat = downstream,
                firstFrame = firstFrame,
                playbackState = playerOrNull?.playbackState ?: Player.STATE_IDLE,
                code = JingcaiDiag.lastCode,
            )
            // t38：追加时间轴一行（pcr/pts/offset/mode），无 pipeline 时省略。
            val tm = JingcaiDiag.timelineLine()
            return if (tm == null) line else "$line :: $tm"
        }

        /** t38（时间轴诊断，无首帧时打印一次）：播放位置/缓冲/窗口/状态 + pcr/pts/offset。 */
        fun timelineDiagnosticLine(): String {
            val p = playerOrNull
            val windows = runCatching { p?.currentTimeline?.windowCount ?: -1 }.getOrDefault(-1)
            val pos = runCatching { p?.currentPosition ?: -1L }.getOrDefault(-1L)
            val buffered = runCatching { p?.bufferedPosition ?: -1L }.getOrDefault(-1L)
            val duration = runCatching { p?.duration ?: -1L }.getOrDefault(-1L)
            return "format=$downstream currentPosition=$pos bufferedPosition=$buffered " +
                "duration=$duration windowCount=$windows state=${p?.playbackState ?: Player.STATE_IDLE} " +
                (JingcaiDiag.timelineLine() ?: "timeline=none")
        }
        private val enabled get() = BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)
        fun begin(
            prepared: PreparedPlayback,
            callback: (PlaybackFailure) -> Unit,
            initialMimeHint: String? = null,
            mimeRetryAction: ((String?) -> Unit)? = null,
            rtspFallbackAction: ((String) -> Unit)? = null,
        ) {
            cancelPlaybackChecks()
            binding = prepared
            onFailure = callback
            this.currentMimeHint = initialMimeHint
            this.startedWithCachedMimeHint = initialMimeHint != null
            this.triedProgressiveFallback = false
            this.mimeRetryAction = mimeRetryAction
            this.rtspFallbackAction = rtspFallbackAction
            this.rtspFallbackUsed = false
            preparedAt = SystemClock.elapsedRealtime()
            // t165: debug-only audio cost counters (default off; see AudioCostCounters).
            AudioCostCounters.enabled = BuildConfig.DEBUG && Log.isLoggable("IQTV-AUDIO", Log.DEBUG)
            audioSummaryJob?.cancel()
            audioSummaryJob = null
            // t169: the session id is snapshotted here (main thread) — the 60 s job below reads the
            // snapshot only. Never call player.currentMediaItem from a background dispatcher:
            // ExoPlayer throws "Player is accessed on the wrong thread" and kills the process.
            PlaybackSession.begin(prepared.mediaId)
            if (AudioCostCounters.enabled) {
                AudioCostCounters.reset()
                val session = prepared.mediaId
                audioSummaryJob = audioSummaryScope.launch {
                    delay(60_000)
                    if (!PlaybackSession.isCurrent(session)) return@launch
                    Log.i("IQTV-AUDIO", AudioCostCounters.format(AudioCostCounters.sample()))
                }
            }
            firstFrame = false
            audioStarted = false
            firstFrameAt = 0L
            loaderBytes = 0L
            downstream = "none"
            // 切台清空帧率测量器，避免旧流帧率污染新流。
            val nextCadence = VideoCadence(prepared.mediaId)
            cadence = nextCadence
            playerOrNull?.setVideoFrameMetadataListener(nextCadence)
            fpsWindow.reset()
            inferredFps = null
            bufferStart = 0L; bufferingMs = 0L; rebufferCount = 0; droppedFrames = 0
            emit("prepare", "at=$preparedAt")
        }
        private fun matches(event: AnalyticsListener.EventTime): Boolean {
            // t169: use the main-thread snapshot instead of player.currentMediaItem, so this is safe
            // from any callback thread and cannot throw the wrong-thread IllegalStateException.
            if (!PlaybackSession.isCurrent(session) || event.timeline.isEmpty) return false
            if (event.windowIndex !in 0 until event.timeline.windowCount) return false
            return synchronized(reusableWindow) {
                event.timeline.getWindow(event.windowIndex, reusableWindow).mediaItem.mediaId == session
            }
        }
        private fun emit(event: String, fields: String) { if (enabled) Log.d(TAG, "$event session=$session $fields") }
        // Return before any group traversal/format rendering when diagnostics are disabled.
        private fun observe(eventTime: AnalyticsListener.EventTime): Boolean = enabled && matches(eventTime)
        private fun audioFormat(format: androidx.media3.common.Format): String =
            "mime=${AudioDiagnosticFields.mime(format.sampleMimeType)} codecs=${AudioDiagnosticFields.codecs(format.codecs)} " +
                "rate=${format.sampleRate} channels=${format.channelCount} language=${AudioDiagnosticFields.language(format.language)} bitrate=${format.bitrate}"
        private fun audioContext(): String {
            val p = playerOrNull
            return "volume=${p?.volume ?: -1f} suppression=${p?.playbackSuppressionReason ?: -1} playWhenReady=${p?.playWhenReady ?: false} audioSessionId=${p?.audioSessionId ?: -1}"
        }
        private fun audioTrack(config: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) =
            "encoding=${config.encoding} rate=${config.sampleRate} channelConfig=${config.channelConfig} bufferBytes=${config.bufferSize} tunneling=${config.tunneling} offload=${config.offload}"

        override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: androidx.media3.common.Tracks) {
            if (!matches(eventTime)) return
            val hasVideo = tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.length > 0 }
            val hasAudio = tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.length > 0 }
            if (hasAudio && !hasVideo) {
                // Radio / audio-only stream: disarm video first-frame watchdog once audio tracks are ready.
                playerOrNull?.let { onFirstFrameForWatchdog(it) }
            }
            if (!enabled) return
            var audioGroups = 0
            for ((groupIndex, group) in tracks.groups.withIndex()) {
                if (group.type != androidx.media3.common.C.TRACK_TYPE_AUDIO) continue
                audioGroups++
                for (trackIndex in 0 until group.length) {
                    emit("audio_track", "group=$groupIndex track=$trackIndex supported=${group.isTrackSupported(trackIndex)} selected=${group.isTrackSelected(trackIndex)} renderer_format_support=${group.getTrackSupport(trackIndex)} ${audioFormat(group.getTrackFormat(trackIndex))}")
                }
            }
            emit("audio_tracks", "groups=$audioGroups ${audioContext()}")
        }
        override fun onAudioEnabled(eventTime: AnalyticsListener.EventTime, decoderCounters: androidx.media3.exoplayer.DecoderCounters) {
            if (matches(eventTime)) AudioCostCounters.onActiveChanged(true)
            if (observe(eventTime)) emit("audio_enabled", audioContext())
        }
        override fun onAudioDisabled(eventTime: AnalyticsListener.EventTime, decoderCounters: androidx.media3.exoplayer.DecoderCounters) {
            if (matches(eventTime)) {
                AudioCostCounters.onActiveChanged(false)
                AudioCostCounters.onCounters(
                    decoderCounters.renderedOutputBufferCount.toLong(),
                    decoderCounters.skippedOutputBufferCount.toLong(),
                )
            }
            if (observe(eventTime)) emit("audio_disabled", "rendered=${decoderCounters.renderedOutputBufferCount} skipped=${decoderCounters.skippedOutputBufferCount}")
        }
        override fun onAudioDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            if (matches(eventTime)) {
                AudioCostCounters.onDecoder(AudioDiagnosticFields.name(decoderName))
                PlaybackDiagCenter.updateAudioDecoder(decoderName)
            }
            if (observe(eventTime)) emit("audio_decoder", "name=${AudioDiagnosticFields.name(decoderName)} init_ms=$initializationDurationMs")
        }
        override fun onAudioDecoderReleased(eventTime: AnalyticsListener.EventTime, decoderName: String) {
            if (observe(eventTime)) emit("audio_decoder_released", "name=${AudioDiagnosticFields.name(decoderName)}")
        }
        override fun onAudioInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: androidx.media3.common.Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
            if (matches(eventTime)) {
                PlaybackDiagCenter.updateAudioFormat(
                    mime = format.sampleMimeType,
                    codecs = format.codecs,
                    channels = format.channelCount,
                    sampleRate = format.sampleRate,
                    bitrateBps = format.bitrate,
                )
            }
            if (observe(eventTime)) emit("audio_format", audioFormat(format))
        }
        override fun onAudioPositionAdvancing(eventTime: AnalyticsListener.EventTime, playoutStartSystemTimeMs: Long) {
            if (observe(eventTime)) emit("audio_advancing", "playout_start_ms=$playoutStartSystemTimeMs since_prepare_ms=${SystemClock.elapsedRealtime()-preparedAt}")
        }
        override fun onAudioSessionIdChanged(eventTime: AnalyticsListener.EventTime, audioSessionId: Int) {
            if (observe(eventTime)) emit("audio_session", "id=$audioSessionId")
        }
        override fun onAudioSinkError(eventTime: AnalyticsListener.EventTime, audioSinkError: Exception) {
            if (matches(eventTime)) AudioCostCounters.onRetry()
            if (observe(eventTime)) emit("audio_sink_error", "type=${AudioDiagnosticFields.name(audioSinkError.javaClass.simpleName)}")
        }
        override fun onAudioCodecError(eventTime: AnalyticsListener.EventTime, audioCodecError: Exception) {
            if (matches(eventTime)) AudioCostCounters.onRetry()
            if (observe(eventTime)) emit("audio_codec_error", "type=${AudioDiagnosticFields.name(audioCodecError.javaClass.simpleName)}")
        }
        override fun onAudioTrackInitialized(eventTime: AnalyticsListener.EventTime, audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) {
            if (matches(eventTime)) {
                PlaybackDiagCenter.recordEvent("AUDIO", "encoding=${audioTrackConfig.encoding} rate=${audioTrackConfig.sampleRate}")
                AudioCostCounters.onTrack(
                    encoding = audioTrackConfig.encoding.toString(),
                    sampleRate = audioTrackConfig.sampleRate,
                    bufferBytes = audioTrackConfig.bufferSize,
                )
            }
            if (observe(eventTime)) emit("audio_track_initialized", audioTrack(audioTrackConfig))
        }

        // t165: buffer underrun = the sink starved (the CPU-relevant failure mode for MP2).
        override fun onAudioUnderrun(
            eventTime: AnalyticsListener.EventTime,
            bufferSize: Int,
            bufferSizeMs: Long,
            elapsedSinceLastFeedMs: Long,
        ) {
            if (matches(eventTime)) AudioCostCounters.onUnderrun()
            if (observe(eventTime)) emit("audio_underrun", "buffer=$bufferSize ms=$bufferSizeMs since_feed=$elapsedSinceLastFeedMs")
        }
        override fun onAudioTrackReleased(eventTime: AnalyticsListener.EventTime, audioTrackConfig: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) {
            if (observe(eventTime)) emit("audio_track_released", audioTrack(audioTrackConfig))
        }
        override fun onVolumeChanged(eventTime: AnalyticsListener.EventTime, volume: Float) {
            if (observe(eventTime)) emit("audio_volume", "value=$volume")
        }
        override fun onPlaybackSuppressionReasonChanged(eventTime: AnalyticsListener.EventTime, playbackSuppressionReason: Int) {
            if (observe(eventTime)) emit("audio_suppression", "reason=$playbackSuppressionReason ${audioContext()}")
        }
        override fun onPlayWhenReadyChanged(eventTime: AnalyticsListener.EventTime, playWhenReady: Boolean, reason: Int) {
            if (observe(eventTime)) emit("audio_play_intent", "value=$playWhenReady reason=$reason ${audioContext()}")
        }
        override fun onPlayerError(eventTime: AnalyticsListener.EventTime, error: androidx.media3.common.PlaybackException) {
            // The Analytics event timeline identifies the media that failed, not the later consumer's current row.
            if (!matches(eventTime)) return
            val currentBinding = binding
            val rtspFallback = rtspFallbackAction
            if (currentBinding != null && rtspFallback != null && !rtspFallbackUsed) {
                val elementary = findRtspElementaryFallback(error)
                if (elementary != null) {
                    rtspFallbackUsed = true
                    rtspFallback.invoke(elementary.resolvedUri)
                    return
                }
            }
            if (currentBinding != null && isRtspUrl(currentBinding.request.streamUrl) &&
                cachedRtspElementaryUri(currentBinding.endpoint) != null && !rtspFallbackUsed
            ) {
                clearRtspElementaryUri(currentBinding.endpoint)
            }
            val retryWithMime = mimeRetryAction
            if (currentBinding != null && retryWithMime != null) {
                val nextMime = nextMimeFallback(
                    streamUrl = currentBinding.request.streamUrl,
                    errorCode = error.errorCode,
                    cause = error.cause,
                    currentMimeHint = currentMimeHint,
                )
                if (nextMime != null) {
                    currentMimeHint = nextMime
                    retryWithMime.invoke(nextMime)
                    return
                }
                if (currentMimeHint != null) {
                    // Only evict a cached HLS/DASH MIME hint on actual container/manifest parse errors,
                    // keeping valid hints warm across transient network or HTTP blips.
                    val pathOnly = currentBinding.request.streamUrl.substringBefore('?').substringBefore('#')
                    val isParseError = error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
                        error.errorCode == androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED
                    if (isParseError) {
                        clearMimeHint(currentBinding.endpoint)
                        // Dynamic redirect endpoints (e.g. Huya/proxy) can switch between HLS and FLV/TS.
                        // If we started with a stale cached HLS/DASH hint and manifest parsing failed, retry Progressive once.
                        if (startedWithCachedMimeHint && !triedProgressiveFallback &&
                            !pathOnly.endsWith(".m3u8", ignoreCase = true) && !pathOnly.endsWith(".mpd", ignoreCase = true)
                        ) {
                            triedProgressiveFallback = true
                            currentMimeHint = null
                            retryWithMime.invoke(null)
                            return
                        }
                    }
                }
            }
            PlaybackDiagCenter.recordError("EXO", error.errorCodeName)
            cancelWatchdog(playerOrNull)
            cancelPlaybackChecks()
            val httpCode = extractHttpStatusCode(error)
            val renderer = error as? androidx.media3.exoplayer.ExoPlaybackException
            val exceedsVideoCapabilities = renderer?.rendererFormatSupport == androidx.media3.common.C.FORMAT_EXCEEDS_CAPABILITIES &&
                renderer.rendererFormat?.sampleMimeType?.startsWith("video/") == true
            currentBinding?.let {
                onFailure(
                    PlaybackFailure(
                        playback = it,
                        errorCodeName = if (exceedsVideoCapabilities) "VIDEO_EXCEEDS_CAPABILITIES" else error.errorCodeName,
                        httpStatusCode = httpCode,
                        message = error.cause?.message ?: error.message,
                    )
                )
            }
        }

        override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo, mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData) {
            if (!matches(eventTime)) return
            // t231: how much the loader actually pulled before giving up / stalling.
            loaderBytes += loadEventInfo.bytesLoaded
            PlaybackDiagCenter.addLoadedBytes(loadEventInfo.bytesLoaded)
            val isManifest = mediaLoadData.dataType == androidx.media3.common.C.DATA_TYPE_MANIFEST
            PlaybackDiagCenter.updateResolvedStreamUrl(loadEventInfo.uri.toString(), isManifest)
        }
        override fun onLoadError(
            eventTime: AnalyticsListener.EventTime,
            loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo,
            mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData,
            error: java.io.IOException,
            wasCanceled: Boolean,
        ) {
            if (matches(eventTime) && PlaybackDiagCenter.resolvedStreamUrl == "-") {
                val isManifest = mediaLoadData.dataType == androidx.media3.common.C.DATA_TYPE_MANIFEST
                val resolvedUri = loadEventInfo.uri.toString()
                if (resolvedUri.isNotBlank()) {
                    PlaybackDiagCenter.updateResolvedStreamUrl(resolvedUri, isManifest)
                }
            }
        }

        override fun onDownstreamFormatChanged(eventTime: AnalyticsListener.EventTime, mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData) {
            if (!matches(eventTime)) return
            // t231: the first format the extractor emitted (null when it never produced one).
            if (downstream == "none") {
                val f = mediaLoadData.trackFormat
                downstream = if (f == null) "none" else "${f.sampleMimeType}/${f.width}x${f.height}@${f.frameRate}"
            }
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (!matches(eventTime)) return
            playerOrNull?.let { onFirstFrameForWatchdog(it) }
            if (firstFrame) return
            firstFrame = true
            cadence?.rendered = true
            startupCheck?.cancel()
            firstFrameAt = SystemClock.elapsedRealtime()
            confirmPlayable()
            val ttff = (firstFrameAt - preparedAt).coerceAtLeast(0L)
            PlaybackDiagCenter.onFirstFrame(ttff)
            emit("first_frame", "ttff_ms=$ttff rendered_at=$renderTimeMs")
        }
        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            if (!matches(eventTime)) return
            emit("decoder", "name=$decoderName init_ms=$initializationDurationMs")
            val isHw = !decoderName.startsWith("OMX.google.", ignoreCase = true) &&
                !decoderName.startsWith("c2.android.", ignoreCase = true) &&
                !decoderName.contains("ffmpeg", ignoreCase = true)
            PlaybackDiagCenter.updateDecoder(decoderName, isHw)
            // t213: stage mark for the first-frame breakdown (debug only).
            if (android.util.Log.isLoggable("IQTV-ZAP", android.util.Log.DEBUG)) {
                ZapTrace.onVideoDecoderInitialized(android.os.SystemClock.elapsedRealtime())
            }
        }
        override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: androidx.media3.common.Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
            if (!matches(eventTime)) return
            emit("format", "mime=${format.sampleMimeType} width=${format.width} height=${format.height} fps=${format.frameRate}")
            PlaybackDiagCenter.updateVideoFormat(
                mime = format.sampleMimeType,
                width = format.width,
                height = format.height,
                fps = AvcFieldTiming.missingRate(format) ?: format.frameRate,
                codecs = format.codecs,
                colorTransfer = format.colorInfo?.colorTransfer ?: -1,
            )
            PlaybackDiagCenter.updateVideoBitrate(format.bitrate)
            if (android.util.Log.isLoggable("IQTV-ZAP", android.util.Log.DEBUG)) {
                ZapTrace.onInputFormatChanged(android.os.SystemClock.elapsedRealtime())
            }
        }
        override fun onDroppedVideoFrames(eventTime: AnalyticsListener.EventTime, droppedFrames: Int, elapsedMs: Long) {
            if (!matches(eventTime)) return
            this.droppedFrames += droppedFrames
            PlaybackDiagCenter.updateDroppedFrames(this.droppedFrames)
            emit("dropped", "count=${this.droppedFrames} interval_ms=$elapsedMs")
        }
        override fun onIsPlayingChanged(eventTime: AnalyticsListener.EventTime, isPlaying: Boolean) {
            if (!matches(eventTime)) return
            if (isPlaying) {
                cadence?.lastFrameElapsedMs = SystemClock.elapsedRealtime()
                confirmPlayable()
            } else {
                playableCheck?.cancel()
                if (sustainedPlayingSinceMs > 0L) {
                    sustainedPlayingAccumMs += (SystemClock.elapsedRealtime() - sustainedPlayingSinceMs).coerceAtLeast(0L)
                    sustainedPlayingSinceMs = 0L
                }
                sustainedCheck?.cancel()
            }
        }

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            if (!matches(eventTime)) return
            rebufferCheck?.cancel()
            val prepared = binding
            if (prepared != null && !prepared.request.isCatchup && owns(prepared)) {
                if (state == Player.STATE_BUFFERING && (firstFrame || audioStarted)) {
                    rebufferCheck = watchdogScope.launch(Dispatchers.Main) {
                        var buffered = safeBufferedMs()
                        while (owns(prepared) && playerOrNull?.playbackState == Player.STATE_BUFFERING) {
                            val alternate = alternateAvailable()
                            delay(if (alternate) LiveSourcePolicy.REBUFFER_TIMEOUT_MS else LiveSourcePolicy.SINGLE_LINE_TIMEOUT_MS)
                            val p = playerOrNull ?: break
                            if (!owns(prepared) || p.playbackState != Player.STATE_BUFFERING) break
                            val next = safeBufferedMs()
                            if (p.playWhenReady && p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                                (alternate || next <= buffered)) {
                                cancelWatchdog(p)
                                timeoutCallback(true)
                                break
                            }
                            buffered = next
                        }
                    }
                } else if (state == Player.STATE_ENDED && playerOrNull?.playWhenReady == true) {
                    cancelWatchdog(playerOrNull)
                    cancelPlaybackChecks()
                    onFailure(PlaybackFailure(prepared, "LIVE_STREAM_ENDED"))
                }
            }
            val now = SystemClock.elapsedRealtime()
            if (state == Player.STATE_BUFFERING && firstFrame && bufferStart == 0L) {
                bufferStart = now
                rebufferCount++
                PlaybackDiagCenter.updateRebufferCount(rebufferCount)
                rebufferBytesAtStart = JingcaiDiag.bytesRead()
                // t20（B · 冷启 rebuffer 真因）：rebuffer 前的 Loader 累计字节与 buffer 水位。
                // 首帧后 0.95s 就 rebuffer → 说明起播缓冲不足/补流慢，与 EPG 读取无关。
                emit(
                    "rebuffer_begin",
                    "bytesRead=${JingcaiDiag.bytesRead()} bufferMs=${safeBufferedMs()} " +
                        "since_first_frame_ms=${if (firstFrameAt > 0) now - firstFrameAt else -1}",
                )
            }
            if (state != Player.STATE_BUFFERING && bufferStart != 0L) {
                val lasted = now - bufferStart
                bufferingMs += lasted
                bufferStart = 0L
                val deltaBytes = (JingcaiDiag.bytesRead() - rebufferBytesAtStart).coerceAtLeast(0)
                val bps = if (lasted > 0) deltaBytes * 1000L / lasted else 0L
                // t20：rebuffer 期间的补流速率（字节/秒）与恢复后的 buffer 水位。
                emit(
                    "rebuffer_end",
                    "lasted_ms=$lasted bytes=$deltaBytes bytesPerSec=$bps bufferMs=${safeBufferedMs()}",
                )
            }
            emit("state", "state=$state rebuffers=$rebufferCount rebuffer_ms=$bufferingMs dropped=$droppedFrames")
        }

        /** 播放器“已缓冲时长”（ms）；异常/未知返回 -1，绝不因诊断崩播放。 */
        private fun safeBufferedMs(): Long = try { playerOrNull?.totalBufferedDuration ?: -1L } catch (e: Exception) { -1L }

        /** t20：无首帧/放弃时的 buffer 诊断（需要主线程调用）。 */
        fun bufferDiagnosticLine(): String {
            val p = playerOrNull
            val win = try { p?.currentTimeline?.windowCount ?: -1 } catch (e: Exception) { -1 }
            val pos = try { p?.currentPosition ?: -1L } catch (e: Exception) { -1L }
            return "bufferMs=${safeBufferedMs()} currentPosition=$pos windowCount=$win " +
                "state=${p?.playbackState ?: Player.STATE_IDLE} rebuffers=$rebufferCount rebuffer_ms=$bufferingMs " +
                "bytesRead=${JingcaiDiag.bytesRead()} firstByteMs=${JingcaiDiag.firstByteMs()}"
        }
    }
}
