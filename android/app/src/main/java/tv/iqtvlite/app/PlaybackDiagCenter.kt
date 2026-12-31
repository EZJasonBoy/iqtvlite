package tv.iqtvlite.app

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Compact, fixed-capacity (60 events) playback and network diagnostic ring buffer.
 * Zero per-frame allocation; updated only on tune, format/decoder transitions, errors, AFR changes, and audio changes.
 */
object PlaybackDiagCenter {
    const val MAX_EVENTS = 60

    data class DiagEvent(
        val timestampMs: Long,
        val tag: String,
        val message: String,
    )

    private val lock = Any()
    private val events = ArrayDeque<DiagEvent>(MAX_EVENTS)

    @Volatile var channelTitle: String = "-"
        private set
    @Volatile var playbackEngine: String = "ExoPlayer"
        private set
    @Volatile var webQualitySnapshot: WebQualitySnapshot = WebQualitySnapshot()
        private set
    @Volatile var streamUrl: String = "-"
        private set
    @Volatile var resolvedStreamUrl: String = "-"
        private set
    @Volatile private var resolvedIsManifest: Boolean = false
    @Volatile var requestHeadersSummary: String = "-"
        private set
    @Volatile var videoMime: String = "-"
        private set
    @Volatile var videoCodecs: String = ""
        private set
    @Volatile var videoColorTransfer: Int = -1
        private set
    @Volatile var resolution: String = "-"
        private set
    @Volatile var sourceFps: Float = 0f
        private set
    @Volatile var videoFps: Float = 0f
        private set
    @Volatile var decoderName: String = "-"
        private set
    @Volatile var isHardwareDecoder: Boolean = true
        private set
    @Volatile var audioMime: String = "-"
        private set
    @Volatile var audioCodecs: String = ""
        private set
    @Volatile var audioChannels: Int = -1
        private set
    @Volatile var audioSampleRate: Int = -1
        private set
    @Volatile var audioBitrateBps: Int = -1
        private set
    @Volatile var audioDecoderName: String = "-"
        private set
    @Volatile var audioRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER
        private set
    @Volatile var audioDelayMs: Int = 0
        private set
    @Volatile var audioBoostPct: Int = 100
        private set
    @Volatile var audioPassthroughMode: AudioPassthroughMode = AudioPassthroughMode.AUTO
        private set
    @Volatile var audioDecoderMode: AudioDecoderMode = AudioDecoderMode.AUTO
        private set
    @Volatile var afrEnabled: Boolean = false
        private set
    @Volatile var afrActiveHz: Float = 0f
        private set
    @Volatile var firstFrameMs: Long = -1L
        private set
    @Volatile var videoBitrateBps: Int = -1
        private set
    @Volatile var droppedFrames: Int = 0
        private set
    @Volatile var rebufferCount: Int = 0
        private set
    private val loadedBytesCounter = java.util.concurrent.atomic.AtomicLong(0L)
    @Volatile var lastError: String = "-"
        private set

    fun addLoadedBytes(bytes: Long) {
        if (bytes > 0L) loadedBytesCounter.addAndGet(bytes)
    }

    fun totalLoadedBytes(): Long = maxOf(loadedBytesCounter.get(), JingcaiDiag.bytesRead())

    fun updateMeasuredFps(fps: Float) {
        if (fps.isFinite() && fps > 1f) videoFps = fps
    }

    /**
     * 记录经过 302 等重定向后的最终真实播放地址：
     * HLS/DASH 流固定停留在清单层（.m3u8 / .mpd），避免后续 .ts/.m4s 分片把地址来回刷跳；
     * 直链流（无 manifest）则正常显示最终重定向地址。
     */
    fun updateResolvedStreamUrl(uri: String?, isManifest: Boolean) {
        val raw = uri?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val display = sanitizeUrlForDisplay(raw)
        val pathPart = raw.substringBefore('?').lowercase(Locale.US)
        val manifestLike = isManifest || pathPart.endsWith(".m3u8") || pathPart.endsWith(".m3u") || pathPart.endsWith(".mpd")
        if (manifestLike) {
            resolvedIsManifest = true
            if (display != resolvedStreamUrl) resolvedStreamUrl = display
        } else if (!resolvedIsManifest) {
            if (display != resolvedStreamUrl) resolvedStreamUrl = display
        }
    }

    /** 记录实际发出拉流请求使用的有效 HTTP 头（UA、Referer 及其他自定义头，Cookie/Auth 脱敏为长度）。 */
    fun updateRequestHeaders(headers: Map<String, String>) {
        if (headers.isEmpty()) {
            requestHeadersSummary = "-"
            return
        }
        val parts = ArrayList<String>(headers.size)
        val ua = headers.entries.firstOrNull { it.key.equals("User-Agent", ignoreCase = true) }?.value?.trim()
        if (!ua.isNullOrEmpty()) parts.add("User-Agent: $ua")
        val ref = headers.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) }?.value?.trim()
        if (!ref.isNullOrEmpty()) parts.add("Referer: ${sanitizeUrlForDisplay(ref)}")
        for ((k, v) in headers) {
            if (k.equals("User-Agent", ignoreCase = true) || k.equals("Referer", ignoreCase = true)) continue
            val cleanV = v.trim()
            if (cleanV.isEmpty()) continue
            val shown = "<${cleanV.length}>"
            parts.add("$k: $shown")
        }
        requestHeadersSummary = if (parts.isEmpty()) "-" else parts.joinToString("\n")
    }

    fun onTune(title: String, url: String) {
        channelTitle = title.ifBlank { "-" }
        playbackEngine = "ExoPlayer"
        webQualitySnapshot = WebQualitySnapshot()
        streamUrl = sanitizeUrlForDisplay(url)
        resolvedStreamUrl = "-"
        resolvedIsManifest = false
        requestHeadersSummary = "-"
        videoMime = "-"
        videoCodecs = ""
        videoColorTransfer = -1
        resolution = "-"
        sourceFps = 0f
        videoFps = 0f
        decoderName = "-"
        isHardwareDecoder = true
        audioMime = "-"
        audioCodecs = ""
        audioChannels = -1
        audioSampleRate = -1
        audioBitrateBps = -1
        audioDecoderName = "-"
        firstFrameMs = -1L
        videoBitrateBps = -1
        droppedFrames = 0
        rebufferCount = 0
        loadedBytesCounter.set(0L)
        lastError = "-"
        recordEvent("TUNE", "$channelTitle -> $streamUrl")
    }

    fun onFirstFrame(ttffMs: Long) {
        if (ttffMs >= 0L) {
            firstFrameMs = ttffMs
            recordEvent("TTFF", "${ttffMs}ms")
        }
    }

    fun onWebTune(title: String, url: String, mode: String) {
        channelTitle = title.ifBlank { "-" }
        playbackEngine = "WebView"
        webQualitySnapshot = WebQualitySnapshot()
        streamUrl = sanitizeUrlForDisplay(url)
        resolvedStreamUrl = streamUrl
        resolvedIsManifest = false
        requestHeadersSummary = "WebView ($mode)"
        videoMime = "video/webview"
        videoCodecs = mode
        videoColorTransfer = -1
        resolution = "-"
        sourceFps = 0f
        videoFps = 0f
        decoderName = "WebView"
        isHardwareDecoder = true
        audioMime = "-"
        audioCodecs = ""
        audioChannels = -1
        audioSampleRate = -1
        audioBitrateBps = -1
        audioDecoderName = "WebView"
        firstFrameMs = -1L
        videoBitrateBps = -1
        droppedFrames = 0
        rebufferCount = 0
        loadedBytesCounter.set(0L)
        lastError = "-"
        recordEvent("WEB_TUNE", "$channelTitle ($mode) -> $streamUrl")
    }

    fun onWebFirstFrame(ttffMs: Long, width: Int, height: Int) {
        if (ttffMs >= 0L) {
            firstFrameMs = ttffMs
        }
        if (width > 0 && height > 0) {
            resolution = "${width}x$height"
        }
        recordEvent("WEB_TTFF", "${ttffMs}ms ${if (width > 0 && height > 0) "${width}x$height" else ""}".trim())
    }

    fun updateWebVideoSize(width: Int, height: Int) {
        if (width > 0 && height > 0) {
            resolution = "${width}x$height"
        }
    }

    fun updateWebQualities(snapshot: WebQualitySnapshot) {
        webQualitySnapshot = snapshot
        recordEvent(
            "WEB_QUALITIES",
            "${snapshot.provider.ifBlank { "web" }} count=${snapshot.qualities.size} sel=${snapshot.selectedId} act=${snapshot.activeId ?: "-"}",
        )
    }

    fun updateVideoBitrate(bitrateBps: Int) {
        if (bitrateBps > 0) videoBitrateBps = bitrateBps
    }

    fun updateDroppedFrames(totalDropped: Int) {
        if (totalDropped >= 0) droppedFrames = totalDropped
    }

    fun updateRebufferCount(count: Int) {
        if (count >= 0) rebufferCount = count
    }

    /** 紧凑单行/双行极客性能 HUD 文本（每秒采样一次，零主界面重组）。 */
    fun hudLines(bufferedMs: Long, lang: AppLang): Pair<String, String> {
        val ttff = if (firstFrameMs >= 0L) "${firstFrameMs}ms" else "--"
        val res = if (resolution != "-") resolution else "--"
        val fps = if (videoFps > 0f) String.format(Locale.US, "%.0ffps", videoFps) else "--"
        val bitrate = InfoCardPolicy.bitrateLabel(videoBitrateBps) ?: "--"
        val dec = if (isHardwareDecoder) "HW" else "SW"
        val buf = if (bufferedMs >= 0L) String.format(Locale.US, "%.1fs", bufferedMs / 1000f) else "--"
        return if (lang == AppLang.EN) {
            "TTFF $ttff · $res@$fps · $bitrate · $dec" to
                "Buf $buf · Drop $droppedFrames · Stall $rebufferCount"
        } else {
            "首帧 $ttff · $res@$fps · $bitrate · $dec" to
                "缓冲 $buf · 丢帧 $droppedFrames · 卡顿 $rebufferCount"
        }
    }

    fun updateVideoFormat(mime: String?, width: Int, height: Int, fps: Float, codecs: String? = null, colorTransfer: Int = -1) {
        videoMime = mime?.ifBlank { "-" } ?: "-"
        if (!codecs.isNullOrBlank()) videoCodecs = codecs.trim()
        if (colorTransfer >= 0) videoColorTransfer = colorTransfer
        resolution = if (width > 0 && height > 0) "${width}x$height" else "-"
        sourceFps = fps.takeIf { it.isFinite() && it > 0f } ?: 0f
    }

    fun updateAudioFormat(mime: String?, codecs: String?, channels: Int, sampleRate: Int, bitrateBps: Int) {
        audioMime = mime?.ifBlank { "-" } ?: "-"
        audioCodecs = codecs?.trim().orEmpty()
        if (channels > 0) audioChannels = channels
        if (sampleRate > 0) audioSampleRate = sampleRate
        if (bitrateBps > 0) audioBitrateBps = bitrateBps
    }

    fun updateAudioDecoder(name: String?) {
        audioDecoderName = name?.ifBlank { "-" } ?: "-"
    }

    private fun shortCodecLabel(mime: String, codecs: String): String {
        val m = mime.lowercase(Locale.US)
        val base = when {
            m.contains("hevc") || m.contains("h265") -> "HEVC"
            m.contains("avc") || m.contains("h264") -> "H.264"
            m.contains("av01") || m.contains("av1") -> "AV1"
            m.contains("vp9") -> "VP9"
            m.contains("mpeg2") -> "MPEG-2"
            m.contains("mp4a") || m.contains("aac") -> "AAC"
            m.contains("eac3") -> "E-AC-3"
            m.contains("ac3") -> "AC-3"
            m.contains("mpeg-l2") || m.contains("mp2") -> "MP2"
            m.contains("opus") -> "Opus"
            m.contains("flac") -> "FLAC"
            mime == "-" -> "-"
            else -> mime.substringAfter('/').uppercase(Locale.US)
        }
        return if (codecs.isNotBlank() && !base.equals(codecs, ignoreCase = true)) {
            "$base ($codecs)"
        } else base
    }

    private fun channelLayoutLabel(ch: Int, lang: AppLang): String = when {
        ch <= 0 -> "--"
        ch == 1 -> if (lang == AppLang.EN) "1.0 Mono" else "1.0 单声道"
        ch == 2 -> if (lang == AppLang.EN) "2.0 Stereo" else "2.0 立体声"
        ch == 6 -> "5.1"
        ch == 8 -> "7.1"
        else -> "${ch}ch"
    }

    private fun formatBitsPerSec(bps: Long): String {
        if (bps <= 0L) return "--"
        return if (bps >= 1_000_000L) {
            String.format(Locale.US, "%.2f Mbps", bps / 1_000_000.0)
        } else {
            String.format(Locale.US, "%.0f Kbps", bps / 1_000.0)
        }
    }

    /** YouTube Stats-for-Nerds 风格结构化性能面板数据行。 */
    private fun rateText(lang: AppLang): String {
        val output = videoFps
        val source = sourceFps
        fun rate(fps: Float) = if (fps > 0) String.format(Locale.US, "%.2f fps", fps) else "--"
        if (source <= 0f || kotlin.math.abs(source - output) < 0.12f) return rate(output)
        return if (lang == AppLang.EN) "Source ${rate(source)} · Output ${rate(output)}"
            else "片源 ${rate(source)} · 输出 ${rate(output)}"
    }

    fun statsForNerdsRows(bufferedMs: Long, liveBitrateBps: Long, lang: AppLang): List<Pair<String, String>> {
        fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
        val fpsText = rateText(lang)
        val afrSuffix = if (afrEnabled && afrActiveHz > 0f) String.format(Locale.US, " → %.2fHz", afrActiveHz) else ""
        val hdrTag = when (videoColorTransfer) {
            6 -> " · HDR10"
            7 -> " · HLG"
            else -> ""
        }
        val decType = if (isHardwareDecoder) "HW" else "SW"
        val shortDec = decoderName.takeIf { it != "-" }?.let { raw ->
            val compact = raw
                .removePrefix("OMX.")
                .removePrefix("c2.")
                .replace(".video.decoder.", ".")
                .replace(".decoder.", ".")
            " ($compact)"
        }.orEmpty()
        val liveText = formatBitsPerSec(liveBitrateBps)
        val nomText = InfoCardPolicy.bitrateLabel(videoBitrateBps)?.let { " / ${t("标称", "Nom")} $it" }.orEmpty()
        val srText = if (audioSampleRate > 0) String.format(Locale.US, " · %.1fkHz", audioSampleRate / 1000.0) else ""
        val abrText = if (audioBitrateBps > 0) " · ${formatBitsPerSec(audioBitrateBps.toLong())}" else ""
        val bufText = if (bufferedMs >= 0L) String.format(Locale.US, "%.1f s", bufferedMs / 1000.0) else "--"
        val ttffText = if (firstFrameMs >= 0L) "${firstFrameMs} ms" else "--"

        val finalAddr = if (resolvedStreamUrl != "-") resolvedStreamUrl else streamUrl
        val out = mutableListOf(
            t("频道", "Channel") to channelTitle,
            t("真实地址", "Stream URL") to finalAddr,
            t("请求头", "Headers") to requestHeadersSummary,
            t("画面", "Viewport") to "$resolution @ $fpsText$afrSuffix",
            t("实时码率", "Bitrate") to "$liveText$nomText",
            t("视频编码", "Video") to "${shortCodecLabel(videoMime, videoCodecs)}$hdrTag · $decType$shortDec",
            t("音频编码", "Audio") to "${shortCodecLabel(audioMime, audioCodecs)} · ${channelLayoutLabel(audioChannels, lang)}$srText$abrText",
            t("缓冲/首帧", "Buf / TTFF") to "$bufText  ·  TTFF $ttffText",
            t("丢帧/卡顿", "Drop/Stall") to "${t("丢帧", "Drop")} $droppedFrames  ·  ${t("卡顿", "Stall")} $rebufferCount",
        )
        val rtp = RtpDiagnostics.snapshot()
        if (rtp.uri.isNotBlank() || rtp.receivedPackets > 0L) {
            out += t("组播丢包", "RTP Loss") to "${rtp.lossPercent}% (${rtp.lostPackets}/${rtp.receivedPackets})"
        }
        return out
    }

    fun updateDecoder(name: String?, hardware: Boolean) {
        decoderName = name?.ifBlank { "-" } ?: "-"
        isHardwareDecoder = hardware
        recordEvent("DECODER", "${if (hardware) "HW" else "SW"}: $decoderName")
    }

    fun updateAudio(
        route: AudioOutputRoute,
        delayMs: Int,
        boostPct: Int,
        passthroughMode: AudioPassthroughMode = audioPassthroughMode,
        decoderMode: AudioDecoderMode = audioDecoderMode,
    ) {
        audioRoute = route
        audioDelayMs = delayMs
        audioBoostPct = boostPct
        audioPassthroughMode = passthroughMode
        audioDecoderMode = decoderMode
    }

    fun updateAfr(enabled: Boolean, activeHz: Float) {
        afrEnabled = enabled
        afrActiveHz = activeHz
    }

    fun recordError(tag: String, error: String) {
        lastError = "$tag: $error"
        recordEvent(tag, error)
    }

    fun recordEvent(tag: String, message: String, nowMs: Long = System.currentTimeMillis()) {
        val cleanMsg = message.take(240)
        synchronized(lock) {
            if (events.size >= MAX_EVENTS) {
                events.removeFirst()
            }
            events.addLast(DiagEvent(nowMs, tag, cleanMsg))
        }
    }

    fun recentEvents(): List<DiagEvent> = synchronized(lock) { events.toList() }

    fun uiRows(context: Context, lang: AppLang): List<Pair<String, String>> {
        fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
        val rtp = RtpDiagnostics.snapshot()
        val fpsText = rateText(lang)
        val afrText = if (afrEnabled) {
            val hz = if (afrActiveHz > 0f) "${String.format(Locale.US, "%.2f", afrActiveHz)} Hz" else t("等待匹配", "Waiting")
            t("已开启 ($hz)", "ON ($hz)")
        } else {
            t("已关闭", "OFF")
        }
        val decType = if (isHardwareDecoder) t("硬解", "HW") else t("软解", "SW")
        val dnsMode = Prefs.getDnsMode(context)
        val ipStack = Prefs.getIpStackPreference(context)

        val ttffText = if (firstFrameMs >= 0L) "${firstFrameMs} ms" else "-"
        val brText = InfoCardPolicy.bitrateLabel(videoBitrateBps) ?: "-"
        val rows = mutableListOf<Pair<String, String>>(
            t("当前频道", "Channel") to channelTitle,
            t("流地址", "Stream") to streamUrl,
            t("真实地址", "Resolved") to if (resolvedStreamUrl != "-") resolvedStreamUrl else streamUrl,
            t("请求头", "Headers") to requestHeadersSummary,
            t("性能指标", "Performance") to "${t("首帧", "TTFF")} $ttffText · ${t("码率", "Bitrate")} $brText · ${t("丢帧", "Drop")} $droppedFrames · ${t("卡顿", "Stall")} $rebufferCount",
            t("编码与分辨率", "Video") to "$resolution · $fpsText · $videoMime",
            t("视频解码器", "Decoder") to "$decType ($decoderName)",
            t("帧率匹配", "AFR") to afrText,
            t("音频路由与调校", "Audio") to "${audioRoute.localizedLabel(lang)} · ${audioPassthroughMode.localizedLabel(lang)} · ${audioDecoderMode.localizedLabel(lang)} · ${audioDelayMs}ms · ${audioBoostPct}%",
            t("DNS / 协议栈", "DNS / Stack") to "${dnsMode.shortLabel(lang)} / ${ipStack.shortLabel(lang)} (hit=${DohResolver.dohHits}, fb=${DohResolver.dohFallbacks})",
        )
        if (rtp.uri.isNotBlank() || rtp.receivedPackets > 0L) {
            rows += t("RTP 组播丢包", "RTP Multicast") to "rx=${rtp.receivedPackets}, lost=${rtp.lostPackets} (${rtp.lossPercent}%), ovf=${rtp.overflowBytes}B"
        }
        if (lastError != "-") {
            rows += t("最近异常", "Last Error") to lastError
        }
        return rows
    }

    fun toExportJson(context: Context): String {
        val rtp = RtpDiagnostics.snapshot()
        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
        val dnsMode = Prefs.getDnsMode(context)
        val ipStack = Prefs.getIpStackPreference(context)
        val epgOffset = Prefs.getEpgOffsetMinutes(context)

        return JSONObject().apply {
            put("app", JSONObject().apply {
                put("versionName", BuildConfig.VERSION_NAME)
                put("versionCode", BuildConfig.VERSION_CODE)
                put("device", "${Build.MANUFACTURER} ${Build.MODEL}".trim())
                put("sdk", Build.VERSION.SDK_INT)
            })
            put("stream", JSONObject().apply {
                put("engine", playbackEngine)
                put("channel", channelTitle)
                put("url", streamUrl)
                put("mime", videoMime)
                put("resolution", resolution)
                put("fps", videoFps.toDouble())
                put("sourceFps", sourceFps.toDouble())
                put("decoder", decoderName)
                put("hardware", isHardwareDecoder)
                put("lastError", lastError)
                val wq = webQualitySnapshot
                if (wq.qualities.isNotEmpty()) {
                    put("webQualityProvider", wq.provider)
                    put("webQualitySelected", wq.selectedId)
                    put("webQualityActive", wq.activeId ?: "")
                    put("webQualities", JSONArray().apply {
                        for (q in wq.qualities) {
                            put(JSONObject().apply {
                                put("id", q.id)
                                put("label", WebVideoQualityPolicy.shortLabel(q))
                                put("width", q.width)
                                put("height", q.height)
                                put("bitrate", q.bitrateBps)
                            })
                        }
                    })
                }
            })
            put("afr", JSONObject().apply {
                put("enabled", afrEnabled)
                put("activeRefreshHz", afrActiveHz.toDouble())
            })
            put("audio", JSONObject().apply {
                put("route", audioRoute.id)
                put("passthrough", audioPassthroughMode.id)
                put("decoder", audioDecoderMode.id)
                put("delayMs", audioDelayMs)
                put("boostPct", audioBoostPct)
            })
            put("network", JSONObject().apply {
                put("ipStack", ipStack.id)
                put("dnsMode", dnsMode.id)
                put("dohHits", DohResolver.dohHits)
                put("dohFallbacks", DohResolver.dohFallbacks)
                put("epgOffsetMinutes", epgOffset)
            })
            if (rtp.uri.isNotBlank() || rtp.receivedPackets > 0L) {
                put("rtp", JSONObject().apply {
                    put("uri", sanitizeUrlForDisplay(rtp.uri))
                    put("receivedPackets", rtp.receivedPackets)
                    put("lostPackets", rtp.lostPackets)
                    put("lossPercent", rtp.lossPercent)
                    put("overflowBytes", rtp.overflowBytes)
                })
            }
            put("jingcai", JSONObject().apply {
                put("fields", JingcaiDiag.fields())
                put("timeline", JingcaiDiag.timelineLine() ?: "")
            })
            put("events", JSONArray().apply {
                for (ev in recentEvents()) {
                    put(JSONObject().apply {
                        put("time", fmt.format(Date(ev.timestampMs)))
                        put("tag", ev.tag)
                        put("message", ev.message)
                    })
                }
            })
        }.toString(2)
    }

    internal fun sanitizeUrlForDisplay(raw: String): String {
        val clean = raw.substringBefore('|').trim()
        val isWebScheme = clean.startsWith("webview://", ignoreCase = true)
        val inner = if (isWebScheme) clean.substring("webview://".length).trim() else clean
        val scheme = inner.substringBefore("://", "")
        if (scheme.isBlank()) return "-"
        val host = inner.substringAfter("://").substringBefore('/').substringBefore('?')
            .substringBefore('#').substringAfterLast('@')
        return if (isWebScheme) "webview://$host/…" else "$scheme://$host/…"
    }
}
