package com.cjlhll.iptv

import android.content.Context
import android.media.MediaFormat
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
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import tv.iqtvlite.app.BuildConfig
import tv.iqtvlite.app.RustBridge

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
    private val watchdogJobs = java.util.WeakHashMap<ExoPlayer, MutableList<Job>>()
    // t234: the rebuild ladder is per channel key and reset by every user zap.
    private val rebuildLadder = ZapRebuildPolicy.Ladder()
    // t234: the Activity installs this so the watchdog can rebuild the player instead of re-preparing it.
    @Volatile private var rebuildHandler: ((channelKey: String, softVideo: Boolean) -> Unit)? = null

    /** t234: install/clear the player-rebuild callback (PlayerActivity owns player lifecycle). */
    fun setRebuildHandler(handler: ((String, Boolean) -> Unit)?) {
        rebuildHandler = handler
    }

    /** t234: a user zap resets the ladder (rebuild/soft get their one chance again). */
    fun onUserZap() {
        rebuildLadder.clear()
    }

    /** Cancels any armed first-frame watchdog (e.g. when entering audio-only mode). */
    fun cancelWatchdog(player: ExoPlayer?) {
        player ?: return
        watchdogJobs.remove(player)?.forEach { it.cancel() }
        watchdogs.remove(player)?.cancel()
    }
    private val sessions = java.util.WeakHashMap<ExoPlayer, Metrics>()
    /** 记录无标准后缀但经链式 302 指向 HLS/DASH 的地址（URL -> MIME），下次切台 0ms 直走对应 MediaSource。 */
    private val streamMimeHintCache = LinkedHashMap<String, String>()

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

    private fun cachedMimeHint(url: String): String? = synchronized(streamMimeHintCache) {
        streamMimeHintCache[url]
    }

    private fun rememberMimeHint(url: String, mimeType: String) = synchronized(streamMimeHintCache) {
        if (streamMimeHintCache.size >= 256 && !streamMimeHintCache.containsKey(url)) {
            val it = streamMimeHintCache.entries.iterator()
            if (it.hasNext()) {
                it.next()
                it.remove()
            }
        }
        streamMimeHintCache[url] = mimeType
    }

    private fun clearMimeHint(url: String) = synchronized(streamMimeHintCache) {
        streamMimeHintCache.remove(url)
    }

    /** t40：当前 player 的渲染帧间隔推断 fps（无数据返回 null）。供信息卡帧率回退使用。 */
    fun inferredFrameRate(player: ExoPlayer?): Float? = player?.let { sessions[it]?.inferredFrameRate() }

    // Only an explicit AFR request waits for a late PTS sample. The info card never waits.
    suspend fun awaitFrameRate(player: ExoPlayer): Float? = sessions[player]?.let {
        it.inferredFrameRate() ?: it.firstMeasuredFps.await()
    }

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
        watchdogJobs.remove(player)?.forEach { it.cancel() }
        watchdogs.remove(player)?.cancel()
        sessions.remove(player)?.let {
            it.cancelSummary()
            it.cancelPlaybackChecks()
            PlaybackSession.clear(it.mediaIdForSession())
            player.clearVideoFrameMetadataListener(it)
            player.removeAnalyticsListener(it)
        }
        player.release()
    }
    fun prepare(player: ExoPlayer, context: Context, channel: Channel, streamUrl: String = channel.url): PreparedPlayback =
        prepare(player, context, MediaPlaybackRequest(channel, streamUrl), PlaybackIntent())

    /** 应用内画中画辅助播放器准备：共享 UA / Header 规则，静音且跳过主路径探针与看门狗。 */
    fun prepareAuxiliaryMutedPlayer(player: ExoPlayer, context: Context, channel: Channel) {
        val req = MediaPlaybackRequest(channel)
        val activeSrcUa = Prefs.getActiveSource(context)?.userAgent?.takeIf { it.isNotBlank() }
        val globalUa = activeSrcUa ?: Prefs.getGlobalUserAgent(context).takeIf { it.isNotBlank() }
        val globalHeaders = PlaylistSources.parseCustomHeaders(Prefs.getGlobalCustomHeaders(context))
        val headers = req.httpHeaders(globalUserAgent = globalUa, globalCustomHeaders = globalHeaders)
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
        val factory = DefaultMediaSourceFactory(dataSourceFactory)
        player.volume = 0f
        player.trackSelectionParameters = player.trackSelectionParameters
            .buildUpon()
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_AUDIO, true)
            .setTrackTypeDisabled(androidx.media3.common.C.TRACK_TYPE_TEXT, true)
            .build()
        val auxItem = MediaItem.Builder().setUri(req.streamUrl).apply {
            cachedMimeHint(req.streamUrl)?.let { setMimeType(it) }
        }.build()
        player.setMediaSource(createMediaSource(factory, dataSourceFactory, auxItem))
        player.prepare()
        player.playWhenReady = true
    }

    private fun createMediaSource(
        defaultFactory: DefaultMediaSourceFactory,
        dataSourceFactory: androidx.media3.datasource.DataSource.Factory,
        item: MediaItem,
        parseSubtitlesDuringExtraction: Boolean = false,
    ): androidx.media3.exoplayer.source.MediaSource {
        val target = checkNotNull(item.localConfiguration)
        val contentType = androidx.media3.common.util.Util.inferContentTypeForUriAndMimeType(target.uri, target.mimeType)
        if (contentType != androidx.media3.common.C.CONTENT_TYPE_HLS) return defaultFactory.createMediaSource(item)
        return HlsMediaSource.Factory(dataSourceFactory)
            .setExtractorFactory(AvcTsHlsExtractorFactory())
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
                hasAlternate: () -> Boolean = { false },
                onPlayable: (PreparedPlayback) -> Unit = {},
                onFailure: (PlaybackFailure) -> Unit = {}): PreparedPlayback {
        val channel = request.channel
        val streamUrl = request.streamUrl
        RtpDiagnostics.reset()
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
                player.setVideoFrameMetadataListener(it)
            }
        }
        val channelId = channel.id.takeIf { it != 0L } ?: RustBridge.stableId(RustBridge.stableId(0, Prefs.getLiveSource(context)), channel.tvgId ?: channel.url)
        val id = "c${channelId}-l${channel.url.hashCode().toUInt()}-s${sequence.incrementAndGet()}"
        val activeSrcUa = Prefs.getActiveSource(context)?.userAgent?.takeIf { it.isNotBlank() }
        val globalUa = activeSrcUa ?: Prefs.getGlobalUserAgent(context).takeIf { it.isNotBlank() }
        val globalHeaders = PlaylistSources.parseCustomHeaders(Prefs.getGlobalCustomHeaders(context))
        val headers = request.httpHeaders(globalUserAgent = globalUa, globalCustomHeaders = globalHeaders)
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
                        val resp = chain.proceed(chain.request())
                        val finalUrl = resp.request.url.toString()
                        val ct = resp.header("Content-Type").orEmpty().lowercase(java.util.Locale.US)
                        val isManifest = ct.contains("mpegurl") || ct.contains("dash+xml")
                        PlaybackDiagCenter.updateResolvedStreamUrl(finalUrl, isManifest)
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
        val baseSearchBytes = JingcaiExperiment.tsSearchBytes(experiment)
        val isHighBitrateLive = streamUrl.startsWith("rtp://", ignoreCase = true) ||
            streamUrl.startsWith("udp://", ignoreCase = true) ||
            channel.title.contains("4K", ignoreCase = true) ||
            channel.group.orEmpty().contains("4K", ignoreCase = true)
        val effectiveSearchBytes = if (isHighBitrateLive) maxOf(baseSearchBytes, 2_632_000) else baseSearchBytes
        val extractors = ProgressiveTsExtractors(captions, effectiveSearchBytes)
        // t20/t38：实读字节计数（直播永不 complete，不能用 onLoadCompleted.bytesLoaded）。
        // t38：时间轴实验（A/B/AUTO）额外做包级改写；其余模式 pipeline = null（纯计数、零改写）。
        JingcaiDiag.reset(experiment)
        val pipeline = if (!JingcaiExperiment.touchesPacketBytes(experiment)) null
        else JingcaiTsPipeline(experiment) { line ->
            if (android.util.Log.isLoggable(JingcaiExperiment.TAG, android.util.Log.DEBUG)) {
                android.util.Log.d(JingcaiExperiment.TAG, line)
            }
        }
        JingcaiDiag.bindPipeline(pipeline)
        // t54：TS Probe —— 只在 `iqtv_probe_ts=1` 时开启，旁路缓存前 2MB（只读、不改变输出）。
        val probeEnabled = PerfTuning.probeTsEnabled(context)
        val probeBuf = if (probeEnabled) java.io.ByteArrayOutputStream(2 * 1024 * 1024) else null
        var probeLogged = false
        val probe: ((ByteArray, Int) -> Unit)? = if (!probeEnabled || probeBuf == null) null else { bytes, n ->
            if (!probeLogged) {
                if (probeBuf.size() < 2 * 1024 * 1024) probeBuf.write(bytes, 0, n)
                if (probeBuf.size() >= 512 * 1024) {
                    probeLogged = true
                    val arr = probeBuf.toByteArray()
                    val line = JingcaiTimeline.probeLine(JingcaiTimeline.probeTs(arr, arr.size))
                    android.util.Log.d("IQTV-JINGCAI-PROBE", line)
                }
            }
        }
        val upstreamFactory = IptvStreamDataSourceFactory(context, http)
        val mediaDataSourceFactory: androidx.media3.datasource.DataSource.Factory =
            if (pipeline != null || probe != null || BuildConfig.DEBUG) {
                androidx.media3.datasource.DataSource.Factory {
                    JingcaiTsDataSource(upstreamFactory.createDataSource(), pipeline, probe)
                }
            } else {
                upstreamFactory
            }
        val factory = DefaultMediaSourceFactory(
            mediaDataSourceFactory,
            extractors,
            androidx.media3.extractor.text.DefaultSubtitleParserFactory(),
        ).apply {
            if (JingcaiExperiment.injectCaptions(experiment)) {
                @Suppress("DEPRECATION")
                experimentalParseSubtitlesDuringExtraction(true)
            }
        }
        val initialMimeHint = cachedMimeHint(streamUrl)
        val item = MediaItem.Builder()
            .setUri(streamUrl)
            .setMediaId(id)
            .apply {
                if (initialMimeHint != null) setMimeType(initialMimeHint)
            }
            .build()
        val prepared = intent.prepared(request.copy(channel=channel.copy(id=channelId)), id)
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
        val mimeFallback: (String) -> Unit = { nextMime ->
            rememberMimeHint(streamUrl, nextMime)
            val retryItem = MediaItem.Builder()
                .setUri(streamUrl)
                .setMediaId(id)
                .setMimeType(nextMime)
                .build()
            Log.i("IQTV-PLAY", "Retrying redirected/non-standard stream with mime=$nextMime: $streamUrl")
            player.setMediaSource(createMediaSource(factory, mediaDataSourceFactory, retryItem, captions.isNotEmpty()))
            player.prepare()
            player.play()
        }
        metrics.begin(prepared, onFailure, initialMimeHint = initialMimeHint, mimeRetryAction = mimeFallback)
        player.setMediaSource(createMediaSource(factory, mediaDataSourceFactory, item, captions.isNotEmpty()))
        metrics.watchPlayback(prepared, hasAlternate, onPlayable, ::timeout)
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
        val videoDisabled = player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO)
        if (!channel.radio && !videoDisabled) {
            armWatchdog(player, channelId, experiment) { timeout() }
        } else {
            watchdogJobs.remove(player)?.forEach { it.cancel() }
            watchdogs.remove(player)?.cancel()
        }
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
        if (prebuffer > 0L) {
            player.playWhenReady = false
            android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({
                if (intent.isCurrent(prepared)) player.play()
            }, prebuffer)
        } else {
            player.play()
        }
        return prepared
    }

    /** t225/t228: arm a generation-stamped watchdog right before every prepare. */
    private fun armWatchdog(
        player: ExoPlayer,
        channelId: Long,
        experiment: JingcaiExperiment.Mode,
        onGiveUp: () -> Unit,
    ) {
        // drop any timer of the previous channel before starting a new generation
        watchdogJobs.remove(player)?.forEach { it.cancel() }
        val watchdog = watchdogs.getOrPut(player) { FirstFrameWatchdogPolicy.Watchdog() }
        val gen = watchdog.arm("$channelId")
        val job = watchdogScope.launch(Dispatchers.Main) {
            delay(watchdog.timeoutMillis())
            // t228 (RELEASE-01/PAUSE-01): check ownership BEFORE touching the player, so a stale
            // generation can neither use a released player nor cancel the newer channel's watchdog.
            if (!watchdog.isCurrent(gen)) return@launch
            // Pausing or disabling video (audio-only mode) must not trigger video watchdog retries.
            if (!player.playWhenReady || player.trackSelectionParameters.disabledTrackTypes.contains(androidx.media3.common.C.TRACK_TYPE_VIDEO)) {
                watchdog.cancel()
                return@launch
            }
            // t234: one escalation per player instance. The ladder decides rebuild → soft → give up;
            // re-preparing the SAME player is useless here because the video decoder was never created.
            watchdog.cancel()
            val key = "$channelId"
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
                    val handler = rebuildHandler
                    if (handler != null) {
                        // Activity releases this player and builds a fresh one (a new MediaCodec attempt).
                        handler(key, soft)
                    } else {
                        // No Activity hook (should not happen in the app): keep the old cheap retry.
                        try {
                            player.seekToDefaultPosition()
                            player.prepare()
                            player.play()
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
                        sessions[player]?.let { m -> Log.d(JingcaiExperiment.TAG, "diag ${m.diagnosticLine(experiment)}") }
                        Log.d(JingcaiExperiment.TAG, "IQTV-DIAG ${JingcaiDiag.fields()}")
                        sessions[player]?.let { m -> Log.d(JingcaiExperiment.TAG, "buffer ${m.bufferDiagnosticLine()}") }
                    }
                    onGiveUp()
                }
            }
        }
        watchdogJobs.getOrPut(player) { ArrayList() }.add(job)
    }

    /** t225: the first frame cancels the watchdog for this player. */
    internal fun onFirstFrameForWatchdog(player: ExoPlayer) {
        watchdogs[player]?.onFirstFrame()
    }

    private class Metrics(private val player: ExoPlayer) : AnalyticsListener, VideoFrameMetadataListener {

        fun cancelSummary() { audioSummaryJob?.cancel(); audioSummaryJob = null }

        /** The session this listener is bound to (no Player access). */
        fun mediaIdForSession(): String? = binding?.mediaId
        // t165: one debug summary per session, 60 s after prepare.
        private var audioSummaryJob: Job? = null
        private val audioSummaryScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        private var binding: PreparedPlayback? = null
        private var onFailure: (PlaybackFailure) -> Unit = {}
        private var currentMimeHint: String? = null
        private var mimeRetryAction: ((String) -> Unit)? = null
        private var startupCheck: Job? = null
        private var rebufferCheck: Job? = null
        private var playableCheck: Job? = null
        private var playableCallback: ((PreparedPlayback) -> Unit)? = null
        private var alternateAvailable: () -> Boolean = { false }
        private var timeoutCallback: (Boolean) -> Unit = {}
        private val session get() = binding?.mediaId ?: ""
        private var preparedAt = 0L
        private var firstFrame = false
        private var audioStarted = false

        fun cancelPlaybackChecks() {
            startupCheck?.cancel()
            rebufferCheck?.cancel()
            playableCheck?.cancel()
            playableCallback = null
        }

        fun watchPlayback(
            prepared: PreparedPlayback,
            hasAlternate: () -> Boolean,
            onPlayable: (PreparedPlayback) -> Unit,
            onTimeout: (Boolean) -> Unit,
        ) {
            alternateAvailable = hasAlternate
            playableCallback = onPlayable
            timeoutCallback = onTimeout
            if (prepared.request.isCatchup) return
            startupCheck = watchdogScope.launch(Dispatchers.Main) {
                delay(LiveSourcePolicy.LOSS_CHECK_MS)
                if (!owns(prepared)) return@launch
                if (hasAlternate() && waitingForPlayback() &&
                    LiveSourcePolicy.hasSevereLoss(RtpDiagnostics.snapshot(), prepared.request.streamUrl)
                ) {
                    cancelWatchdog(player)
                    onTimeout(false)
                    return@launch
                }
                delay(LiveSourcePolicy.START_TIMEOUT_MS - LiveSourcePolicy.LOSS_CHECK_MS)
                if (owns(prepared) && hasAlternate() && waitingForPlayback()) {
                    cancelWatchdog(player)
                    onTimeout(false)
                }
            }
        }

        private fun owns(prepared: PreparedPlayback): Boolean =
            binding == prepared && PlaybackSession.isCurrent(prepared.mediaId) &&
                player.currentMediaItem?.mediaId == prepared.mediaId

        private fun audioIsPlaying(): Boolean =
            player.isPlaying && player.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO) &&
                !player.currentTracks.isTypeSelected(androidx.media3.common.C.TRACK_TYPE_VIDEO) &&
                (!player.currentTracks.containsType(androidx.media3.common.C.TRACK_TYPE_VIDEO) ||
                    androidx.media3.common.C.TRACK_TYPE_VIDEO in player.trackSelectionParameters.disabledTrackTypes)

        private fun waitingForPlayback(): Boolean =
            player.playWhenReady && !firstFrame && !audioIsPlaying()

        private fun confirmPlayable() {
            val prepared = binding ?: return
            if (!player.isPlaying || (!firstFrame && !audioIsPlaying())) return
            if (!firstFrame) audioStarted = true
            startupCheck?.cancel()
            val callback = playableCallback ?: return
            if (playableCheck?.isActive == true) return
            playableCheck = watchdogScope.launch(Dispatchers.Main) {
                delay(LiveSourcePolicy.CONFIRM_PLAYBACK_MS)
                if (owns(prepared) && player.isPlaying) {
                    playableCallback = null
                    callback(prepared)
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
        // 真实帧率双轨测量：首选 VideoFrameMetadataListener 逐帧 PTS 间隔中位数，
        // 次选 MediaFormat.KEY_FRAME_RATE 首帧提示，兜底 onVideoFrameProcessingOffset。
        private val ptsTracker = FrameRateEstimator.PtsFrameRateTracker()
        private val fpsWindow = FrameRateEstimator.FrameRateWindow()
        private val reusableWindow = androidx.media3.common.Timeline.Window()
        @Volatile private var ptsMeasuredFps: Float? = null
        @Volatile private var inferredFps: Float? = null
        @Volatile var firstMeasuredFps = CompletableDeferred<Float>()
            private set
        fun inferredFrameRate(): Float? = ptsMeasuredFps ?: inferredFps

        override fun onVideoFrameAboutToBeRendered(
            presentationTimeUs: Long,
            releaseTimeNs: Long,
            format: Format,
            mediaFormat: MediaFormat?,
        ) {
            val measured = ptsTracker.onFramePtsUs(presentationTimeUs)
            if (measured != null) {
                ptsMeasuredFps = measured
                PlaybackDiagCenter.updateMeasuredFps(measured)
                inferredFps = measured
                val first = firstMeasuredFps
                if (!first.isCompleted && first.complete(measured)) {
                    val sample = "pts_fps=${"%.2f".format(measured)} format_fps=${format.frameRate} size=${format.width}x${format.height}"
                    Log.i("IQTV-FPS", sample)
                    PlaybackDiagCenter.recordEvent("FPS", sample)
                }
                return
            }
            if (inferredFps == null) {
                val mfFps = mediaFormat?.let { mf ->
                    if (mf.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                        runCatching { mf.getFloat(MediaFormat.KEY_FRAME_RATE) }
                            .getOrElse { runCatching { mf.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat() }.getOrNull() }
                    } else null
                }
                val hint = when {
                    mfFps != null && mfFps > 0f && !mfFps.isNaN() -> mfFps
                    format.frameRate > 0f && !format.frameRate.isNaN() -> format.frameRate
                    else -> null
                }
                if (hint != null) inferredFps = hint.coerceIn(FrameRateEstimator.MIN_FPS, FrameRateEstimator.MAX_FPS)
            }
        }

        override fun onVideoFrameProcessingOffset(
            eventTime: AnalyticsListener.EventTime,
            totalProcessingOffsetUs: Long,
            frameCount: Int,
        ) {
            if (!matches(eventTime)) return
            val nowMs = android.os.SystemClock.elapsedRealtime()
            fpsWindow.onFrameBatch(nowMs, frameCount)?.let {
                if (ptsMeasuredFps == null) inferredFps = it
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
                playbackState = player.playbackState,
                code = JingcaiDiag.lastCode,
            )
            // t38：追加时间轴一行（pcr/pts/offset/mode），无 pipeline 时省略。
            val tm = JingcaiDiag.timelineLine()
            return if (tm == null) line else "$line :: $tm"
        }

        /** t38（时间轴诊断，无首帧时打印一次）：播放位置/缓冲/窗口/状态 + pcr/pts/offset。 */
        fun timelineDiagnosticLine(): String {
            val windows = runCatching { player.currentTimeline.windowCount }.getOrDefault(-1)
            val pos = runCatching { player.currentPosition }.getOrDefault(-1L)
            val buffered = runCatching { player.bufferedPosition }.getOrDefault(-1L)
            val duration = runCatching { player.duration }.getOrDefault(-1L)
            return "format=$downstream currentPosition=$pos bufferedPosition=$buffered " +
                "duration=$duration windowCount=$windows state=${player.playbackState} " +
                (JingcaiDiag.timelineLine() ?: "timeline=none")
        }
        private val enabled get() = BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)
        fun begin(
            prepared: PreparedPlayback,
            callback: (PlaybackFailure) -> Unit,
            initialMimeHint: String? = null,
            mimeRetryAction: ((String) -> Unit)? = null,
        ) {
            cancelPlaybackChecks()
            binding = prepared
            onFailure = callback
            this.currentMimeHint = initialMimeHint
            this.mimeRetryAction = mimeRetryAction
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
            // 切台清空帧率测量器，避免旧流帧率污染新流。
            ptsTracker.reset()
            ptsMeasuredFps = null
            firstMeasuredFps = CompletableDeferred()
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
        private fun audioContext() = "volume=${player.volume} suppression=${player.playbackSuppressionReason} playWhenReady=${player.playWhenReady} audioSessionId=${player.audioSessionId}"
        private fun audioTrack(config: androidx.media3.exoplayer.audio.AudioSink.AudioTrackConfig) =
            "encoding=${config.encoding} rate=${config.sampleRate} channelConfig=${config.channelConfig} bufferBytes=${config.bufferSize} tunneling=${config.tunneling} offload=${config.offload}"

        override fun onTracksChanged(eventTime: AnalyticsListener.EventTime, tracks: androidx.media3.common.Tracks) {
            if (!matches(eventTime)) return
            val hasVideo = tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_VIDEO && it.length > 0 }
            val hasAudio = tracks.groups.any { it.type == androidx.media3.common.C.TRACK_TYPE_AUDIO && it.length > 0 }
            if (hasAudio && !hasVideo) {
                // Radio / audio-only stream: disarm video first-frame watchdog once audio tracks are ready.
                onFirstFrameForWatchdog(player)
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
                    clearMimeHint(currentBinding.request.streamUrl)
                }
            }
            PlaybackDiagCenter.recordError("EXO", error.errorCodeName)
            cancelWatchdog(player)
            cancelPlaybackChecks()
            val httpCode = extractHttpStatusCode(error)
            currentBinding?.let {
                onFailure(
                    PlaybackFailure(
                        playback = it,
                        errorCodeName = error.errorCodeName,
                        httpStatusCode = httpCode,
                        message = error.cause?.message ?: error.message,
                    )
                )
            }
        }

        private fun extractHttpStatusCode(error: Throwable?): Int? {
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
        override fun onLoadCompleted(eventTime: AnalyticsListener.EventTime, loadEventInfo: androidx.media3.exoplayer.source.LoadEventInfo, mediaLoadData: androidx.media3.exoplayer.source.MediaLoadData) {
            // t231: how much the loader actually pulled before giving up / stalling.
            loaderBytes += loadEventInfo.bytesLoaded
            PlaybackDiagCenter.addLoadedBytes(loadEventInfo.bytesLoaded)
            if (matches(eventTime)) {
                val isManifest = mediaLoadData.dataType == androidx.media3.common.C.DATA_TYPE_MANIFEST
                PlaybackDiagCenter.updateResolvedStreamUrl(loadEventInfo.uri.toString(), isManifest)
            }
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
            // t231: the first format the extractor emitted (null when it never produced one).
            if (downstream == "none") {
                val f = mediaLoadData.trackFormat
                downstream = if (f == null) "none" else "${f.sampleMimeType}/${f.width}x${f.height}@${f.frameRate}"
            }
        }

        override fun onRenderedFirstFrame(eventTime: AnalyticsListener.EventTime, output: Any, renderTimeMs: Long) {
            if (!matches(eventTime)) return
            onFirstFrameForWatchdog(player)
            if (firstFrame) return
            firstFrame = true
            startupCheck?.cancel()
            confirmPlayable()
            firstFrameAt = SystemClock.elapsedRealtime()
            val ttff = (firstFrameAt - preparedAt).coerceAtLeast(0L)
            PlaybackDiagCenter.onFirstFrame(ttff)
            StreamSourceRacer.recordSuccess(binding?.request?.streamUrl, ttff)
            emit("first_frame", "ttff_ms=$ttff rendered_at=$renderTimeMs")
        }
        override fun onVideoDecoderInitialized(eventTime: AnalyticsListener.EventTime, decoderName: String, initializedTimestampMs: Long, initializationDurationMs: Long) {
            if (matches(eventTime)) {
                emit("decoder", "name=$decoderName init_ms=$initializationDurationMs")
                val isHw = !decoderName.startsWith("OMX.google.", ignoreCase = true) &&
                    !decoderName.startsWith("c2.android.", ignoreCase = true) &&
                    !decoderName.contains("ffmpeg", ignoreCase = true)
                PlaybackDiagCenter.updateDecoder(decoderName, isHw)
            }
            // t213: stage mark for the first-frame breakdown (debug only).
            if (android.util.Log.isLoggable("IQTV-ZAP", android.util.Log.DEBUG)) {
                ZapTrace.onVideoDecoderInitialized(android.os.SystemClock.elapsedRealtime())
            }
        }
        override fun onVideoInputFormatChanged(eventTime: AnalyticsListener.EventTime, format: androidx.media3.common.Format, decoderReuseEvaluation: androidx.media3.exoplayer.DecoderReuseEvaluation?) {
            if (matches(eventTime)) {
                emit("format", "mime=${format.sampleMimeType} width=${format.width} height=${format.height} fps=${format.frameRate}")
                PlaybackDiagCenter.updateVideoFormat(
                    mime = format.sampleMimeType,
                    width = format.width,
                    height = format.height,
                    fps = format.frameRate,
                    codecs = format.codecs,
                    colorTransfer = format.colorInfo?.colorTransfer ?: -1,
                )
                PlaybackDiagCenter.updateVideoBitrate(format.bitrate)
            }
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
            if (isPlaying) confirmPlayable() else playableCheck?.cancel()
        }

        override fun onPlaybackStateChanged(eventTime: AnalyticsListener.EventTime, state: Int) {
            if (!matches(eventTime)) return
            if (state == Player.STATE_BUFFERING) {
                val prepared = binding
                if (prepared != null && (firstFrame || audioStarted) && alternateAvailable()) {
                    rebufferCheck?.cancel()
                    rebufferCheck = watchdogScope.launch(Dispatchers.Main) {
                        delay(LiveSourcePolicy.REBUFFER_TIMEOUT_MS)
                        if (owns(prepared) && alternateAvailable() && player.playWhenReady &&
                            player.playbackState == Player.STATE_BUFFERING
                        ) {
                            cancelWatchdog(player)
                            timeoutCallback(true)
                        }
                    }
                }
            } else {
                rebufferCheck?.cancel()
                if (state == Player.STATE_ENDED && alternateAvailable()) {
                    binding?.let { onFailure(PlaybackFailure(it, "LIVE_STREAM_ENDED")) }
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
        private fun safeBufferedMs(): Long = try { player.totalBufferedDuration } catch (e: Exception) { -1L }

        /** t20：无首帧/放弃时的 buffer 诊断（需要主线程调用）。 */
        fun bufferDiagnosticLine(): String {
            val win = try { player.currentTimeline.windowCount } catch (e: Exception) { -1 }
            val pos = try { player.currentPosition } catch (e: Exception) { -1L }
            return "bufferMs=${safeBufferedMs()} currentPosition=$pos windowCount=$win " +
                "state=${player.playbackState} rebuffers=$rebufferCount rebuffer_ms=$bufferingMs " +
                "bytesRead=${JingcaiDiag.bytesRead()} firstByteMs=${JingcaiDiag.firstByteMs()}"
        }
    }
}
