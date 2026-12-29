package tv.iqtvlite.app

import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.analytics.AnalyticsListener
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
internal class StreamPlaybackMetrics(player: ExoPlayer) : AnalyticsListener {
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
        prebufferJob = StreamPlayback.watchdogScope.launch(Dispatchers.Main) {
            delay(delayMs)
            action()
        }
    }

    fun restartStartupCheck(prepared: PreparedPlayback) {
        startupCheck?.cancel()
        if (prepared.request.isCatchup) return
        startupCheck = StreamPlayback.watchdogScope.launch(Dispatchers.Main) {
            delay(LiveSourcePolicy.LOSS_CHECK_MS)
            if (!owns(prepared)) return@launch
            if (alternateAvailable() && waitingForPlayback() &&
                LiveSourcePolicy.hasSevereLoss(RtpDiagnostics.snapshot(), prepared.request.streamUrl)
            ) {
                StreamPlayback.cancelWatchdog(playerOrNull)
                timeoutCallback(false)
                return@launch
            }
            delay(LiveSourcePolicy.START_TIMEOUT_MS - LiveSourcePolicy.LOSS_CHECK_MS)
            if (owns(prepared) && alternateAvailable() && waitingForPlayback()) {
                StreamPlayback.cancelWatchdog(playerOrNull)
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
            playableCheck = StreamPlayback.watchdogScope.launch(Dispatchers.Main) {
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
            sustainedCheck = StreamPlayback.watchdogScope.launch(Dispatchers.Main) {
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
        stallCheck = StreamPlayback.watchdogScope.launch(Dispatchers.Main) {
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
                    Log.w(StreamPlayback.WATCHDOG_TAG, "Live video stalled for ${stalledFor}ms in STATE_READY; recovering")
                    PlaybackDiagCenter.recordEvent("WATCHDOG", "live_stall_ms=$stalledFor")
                    StreamPlayback.cancelWatchdog(p)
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
    private val enabled get() = BuildConfig.DEBUG && Log.isLoggable(StreamPlayback.TAG, Log.DEBUG)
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
    private fun emit(event: String, fields: String) { if (enabled) Log.d(StreamPlayback.TAG, "$event session=$session $fields") }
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
            playerOrNull?.let { StreamPlayback.onFirstFrameForWatchdog(it) }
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
            val elementary = StreamEndpointHints.findRtspElementaryFallback(error)
            if (elementary != null) {
                rtspFallbackUsed = true
                rtspFallback.invoke(elementary.resolvedUri)
                return
            }
        }
        if (currentBinding != null && StreamEndpointHints.isRtspUrl(currentBinding.request.streamUrl) &&
            StreamEndpointHints.cachedRtspElementaryUri(currentBinding.endpoint) != null && !rtspFallbackUsed
        ) {
            StreamEndpointHints.clearRtspElementaryUri(currentBinding.endpoint)
        }
        val retryWithMime = mimeRetryAction
        if (currentBinding != null && retryWithMime != null) {
            val nextMime = StreamEndpointHints.nextMimeFallback(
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
                    StreamEndpointHints.clearMimeHint(currentBinding.endpoint)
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
        StreamPlayback.cancelWatchdog(playerOrNull)
        cancelPlaybackChecks()
        val httpCode = StreamEndpointHints.extractHttpStatusCode(error)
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
        playerOrNull?.let { StreamPlayback.onFirstFrameForWatchdog(it) }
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
                rebufferCheck = StreamPlayback.watchdogScope.launch(Dispatchers.Main) {
                    var buffered = safeBufferedMs()
                    while (owns(prepared) && playerOrNull?.playbackState == Player.STATE_BUFFERING) {
                        val alternate = alternateAvailable()
                        delay(if (alternate) LiveSourcePolicy.REBUFFER_TIMEOUT_MS else LiveSourcePolicy.SINGLE_LINE_TIMEOUT_MS)
                        val p = playerOrNull ?: break
                        if (!owns(prepared) || p.playbackState != Player.STATE_BUFFERING) break
                        val next = safeBufferedMs()
                        if (p.playWhenReady && p.playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE &&
                            (alternate || next <= buffered)) {
                            StreamPlayback.cancelWatchdog(p)
                            timeoutCallback(true)
                            break
                        }
                        buffered = next
                    }
                }
            } else if (state == Player.STATE_ENDED && playerOrNull?.playWhenReady == true) {
                StreamPlayback.cancelWatchdog(playerOrNull)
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
