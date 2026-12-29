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
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.rtsp.RtspMediaSource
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
    internal const val TAG = "IQTV-METRICS"
    internal const val WATCHDOG_TAG = "IQTV-WATCHDOG"
    private val sequence = AtomicLong()
    // t225: one first-frame watchdog per player (see FirstFrameWatchdogPolicy).
    private val watchdogs = java.util.WeakHashMap<ExoPlayer, FirstFrameWatchdogPolicy.Watchdog>()
    internal val watchdogScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    // t228 (WATCHDOG-RELEASE-01): the timers must be cancellable, otherwise one can wake up after the
    // player was released and touch it / the old Activity's Context.
    private val watchdogJobs = java.util.WeakHashMap<ExoPlayer, Job>()
    /** Cancels any armed first-frame watchdog (e.g. when entering audio-only mode). */
    fun cancelWatchdog(player: ExoPlayer?) {
        player ?: return
        watchdogJobs.remove(player)?.cancel()
        watchdogs.remove(player)?.cancel()
    }
    private val sessions = java.util.WeakHashMap<ExoPlayer, StreamPlaybackMetrics>()

    internal fun cachedRtspElementaryUri(endpoint: StreamEndpoint, nowMs: Long = System.nanoTime() / 1_000_000L): String? =
        StreamEndpointHints.cachedRtspElementaryUri(endpoint, nowMs)

    internal fun rememberRtspElementaryUri(endpoint: StreamEndpoint, resolvedUri: String, nowMs: Long = System.nanoTime() / 1_000_000L) =
        StreamEndpointHints.rememberRtspElementaryUri(endpoint, resolvedUri, nowMs)

    internal fun clearRtspElementaryUri(endpoint: StreamEndpoint) =
        StreamEndpointHints.clearRtspElementaryUri(endpoint)

    internal fun nextMimeFallback(
        streamUrl: String,
        errorCode: Int,
        cause: Throwable?,
        currentMimeHint: String?,
    ): String? = StreamEndpointHints.nextMimeFallback(streamUrl, errorCode, cause, currentMimeHint)

    internal fun shouldRetryAsHlsMime(
        streamUrl: String,
        errorCode: Int,
        cause: Throwable?,
        alreadyHlsHinted: Boolean,
    ): Boolean = StreamEndpointHints.shouldRetryAsHlsMime(streamUrl, errorCode, cause, alreadyHlsHinted)

    internal fun shouldRetryRedirected403(originalHost: String, response: okhttp3.Response): Boolean =
        StreamEndpointHints.shouldRetryRedirected403(originalHost, response)

    internal fun extractHttpStatusCode(error: Throwable?): Int? =
        StreamEndpointHints.extractHttpStatusCode(error)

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
            StreamEndpointHints.cachedMimeHint(endpoint)?.let { setMimeType(it) }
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
                .setLoadErrorHandlingPolicy(StreamEndpointHints.liveLoadErrorPolicy)
                .createMediaSource(item)
        }
        val contentType = androidx.media3.common.util.Util.inferContentTypeForUriAndMimeType(target.uri, target.mimeType)
        if (contentType != androidx.media3.common.C.CONTENT_TYPE_HLS) return defaultFactory.createMediaSource(item)
        return HlsMediaSource.Factory(dataSourceFactory)
            .setExtractorFactory(AvcTsHlsExtractorFactory())
            .setLoadErrorHandlingPolicy(StreamEndpointHints.liveLoadErrorPolicy)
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
            StreamPlaybackMetrics(player).also {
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
                        if (resp.code in 200..299 && (ct.startsWith("text/html") || ct.startsWith("application/xhtml+xml"))) {
                            WebViewPlaybackPolicy.recordHtmlProbe(
                                endpoint = endpoint,
                                finalUrl = finalUrl,
                                contentType = ct,
                                cspHeader = resp.header("Content-Security-Policy"),
                                xFrameOptions = resp.header("X-Frame-Options"),
                            )
                        }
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
        ).setLoadErrorHandlingPolicy(StreamEndpointHints.liveLoadErrorPolicy).apply {
            if (JingcaiExperiment.injectCaptions(experiment)) {
                @Suppress("DEPRECATION")
                experimentalParseSubtitlesDuringExtraction(true)
            }
        }
        val initialMimeHint = StreamEndpointHints.cachedMimeHint(endpoint)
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
            if (nextMime != null) StreamEndpointHints.rememberMimeHint(endpoint, nextMime) else StreamEndpointHints.clearMimeHint(endpoint)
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
}
