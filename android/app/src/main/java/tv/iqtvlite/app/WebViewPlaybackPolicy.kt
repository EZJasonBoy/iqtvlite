package tv.iqtvlite.app

import java.net.URI
import java.util.Locale

/**
 * 网页源（WebView）播放路由、CSP `frame-ancestors` 嵌入式封装解析、广告过滤与缓存策略。
 *
 * 纯 Kotlin（无 Android 依赖），可直接运行 JVM 单元测试：
 * 1. 零误判护栏：标准 `.m3u8`/`.mpd`/`.ts`/`.flv`/`.mp4` 及 `rtp://`/`udp://`/`rtsp://` 绝不误走 WebView；
 * 2. 0ms 直达：明确标记（`#webview`、`webview=1`、`X-IQTV-Player: webview` 或已知网页播放器参数如 `player=bitmovin`）
 *    及已缓存的网页端点跳过 ExoPlayer 直接启动 WebView；
 * 3. 无感回退：普通无后缀 HTTP(S) 频道仅在服务端返回 HTTP 200 `text/html` 且 Media3 原生解析（含 HLS/DASH）
 *    全部失败时，无缝交由 WebView 播放并缓存，下次切台 0ms 直达；
 * 4. 通用 iframe 适配：自动解析响应头 `Content-Security-Policy: frame-ancestors` 白名单源（不写死特定站点域名），
 *    仅在目标页面需要嵌入框架时以对应源作为 `loadDataWithBaseURL` 基底，否则直接加载页面。
 */
internal object WebViewPlaybackPolicy {
    private const val MAX_CACHE_ENTRIES = 256
    private const val CACHE_TTL_MS = 30 * 60_000L
    internal const val IDLE_DESTROY_DELAY_MS = 90_000L
    internal const val LOW_RAM_IDLE_DESTROY_DELAY_MS = 15_000L
    private const val LOW_RAM_THRESHOLD_BYTES = 1_536L * 1024L * 1024L
    private const val TRIM_MEMORY_RUNNING_LOW_LEVEL = 10

    // 非视频 iframe 黑名单（聊天室/评论/验证码/广告/隐私同意横幅/社交组件），绝不误当主视频全屏。
    private const val NON_VIDEO_FRAME_EXCLUDE_PATTERN =
        "(^|[^a-z])(chat|chatroom|livechat|comment|comments|disqus|discord|slack|telegram|" +
            "captcha|recaptcha|hcaptcha|turnstile|doubleclick|googlesyndication|adservice|" +
            "adframe|banner|cookie|consent|gdpr|cmp|analytics|tracker|pixel|social|facebook|" +
            "twitter|widget)([^a-z]|$)"

    // 明确的播放器 iframe 正向信号（去掉容易误伤 "StreamCorner Chat" / "Live Chat" 的宽泛词 stream/live/play）。
    private const val VIDEO_FRAME_SIGNAL_PATTERN =
        "(^|[^a-z])(player|video|embed|youtube|vimeo|dailymotion|twitch|nhk|jwplayer|bitmovin|shaka|hls|m3u8)([^a-z]|$)"

    /** 低内存机顶盒（≤1.5GB 或 Android isLowRamDevice）切回普通台后 15 秒即销毁空闲 WebView，常规盒子保留 90 秒热切换窗口。 */
    fun idleDestroyDelayMs(totalRamBytes: Long, isLowRamDevice: Boolean): Long {
        if (isLowRamDevice) return LOW_RAM_IDLE_DESTROY_DELAY_MS
        if (totalRamBytes in 1L..LOW_RAM_THRESHOLD_BYTES) return LOW_RAM_IDLE_DESTROY_DELAY_MS
        return IDLE_DESTROY_DELAY_MS
    }

    /** 系统触发 RUNNING_LOW(10) 及以上内存告警时，立即销毁隐藏/空闲中的 WebView。 */
    fun shouldDestroyIdleWebViewOnTrim(trimLevel: Int): Boolean =
        trimLevel >= TRIM_MEMORY_RUNNING_LOW_LEVEL

    enum class LoadKind {
        DIRECT,
        IFRAME_WRAPPER,
    }

    data class LoadPlan(
        val kind: LoadKind,
        val targetUrl: String,
        val wrapperBaseUrl: String? = null,
    )

    internal data class HtmlProbeRecord(
        val finalUrl: String,
        val cspHeader: String?,
        val xFrameOptions: String?,
        val recordedAtMs: Long,
    )

    private data class CachedHostPolicy(
        val cspHeader: String?,
        val xFrameOptions: String?,
        val cachedAtMs: Long,
    )

    private val DIRECT_MEDIA_EXTENSIONS = setOf(
        ".m3u8", ".mpd", ".ts", ".m2ts", ".flv", ".mp4", ".mkv", ".webm",
        ".aac", ".mp3", ".m4a", ".m4s", ".ogg", ".opus", ".mov", ".m3u",
        ".ism", ".isml", ".f4m", ".mpeg", ".mpg", ".avi",
    )

    private val WEB_PLAYER_QUERY_VALUES = setOf(
        "bitmovin", "jwplayer", "clappr", "dplayer", "artplayer",
        "videojs", "hlsjs", "shaka", "iframe", "webview", "embed",
    )

    private val IFRAME_PREFERRING_PLAYERS = setOf(
        "bitmovin", "iframe", "embed",
    )

    private val BLOCKED_SUBRESOURCE_PATTERNS = listOf(
        "adsco.re",
        "yamaexchange.com",
        "usrpubtrck.com",
        "cdn4ads.com",
        "popa_corner_cloud",
        "popa_getsu",
        "/popa/",
        "jambalaya",
        "disable-devtool",
        "popads.net",
        "popcash.net",
        "propellerads",
        "doubleclick.net",
        "googlesyndication.com",
        "adservice.google.",
        "adnxs.com",
        "exoclick.com",
        "juicyads.com",
        "trafficjunky.",
        "histats.com",
        "mc.yandex.ru",
        "acscdn.com",
        "onclickalgo",
        "onclkds.",
        "dtscout.com",
        "rtmark.net",
        "wpadmngr.com",
        "betteradsystem",
        "tsyndicate.com",
        "bidgear.com",
    )

    private val MEDIA_TRAFFIC_EXTENSIONS = listOf(
        ".m3u8", ".mpd", ".m4s", ".ts", ".cmfv", ".cmfa", ".mp4", ".aac", ".webm",
    )

    private val NON_MEDIA_ASSET_EXTENSIONS = listOf(
        ".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".svg", ".webp", ".ico",
        ".woff", ".woff2", ".ttf", ".otf", ".map", ".json",
    )

    private val PARSE_FALLBACK_ERROR_CODES = setOf(
        "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED",
        "ERROR_CODE_PARSING_MANIFEST_MALFORMED",
        "ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED",
    )

    private val lock = Any()

    private val htmlProbes = object : LinkedHashMap<StreamEndpoint, HtmlProbeRecord>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<StreamEndpoint, HtmlProbeRecord>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val confirmedWebEndpoints = object : LinkedHashMap<StreamEndpoint, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<StreamEndpoint, Long>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private val hostEmbedCache = object : LinkedHashMap<String, CachedHostPolicy>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, CachedHostPolicy>?): Boolean =
            size > MAX_CACHE_ENTRIES
    }

    private fun monotonicNowMs(): Long = System.nanoTime() / 1_000_000L

    internal fun clearForTest() = synchronized(lock) {
        htmlProbes.clear()
        confirmedWebEndpoints.clear()
        hostEmbedCache.clear()
    }

    fun isHttpUrl(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    /** 判断是否为社区标准 `webview://http(s)://...` 协议头（仅放行内部 http/https，拦截非法 scheme）。 */
    fun hasWebViewScheme(url: String): Boolean {
        val trimmed = url.trim()
        if (!trimmed.startsWith("webview://", ignoreCase = true)) return false
        return isHttpUrl(trimmed.substring("webview://".length).trim())
    }

    fun isWebViewTargetUrl(url: String): Boolean {
        val trimmed = url.trim()
        return isHttpUrl(trimmed) || hasWebViewScheme(trimmed)
    }

    /** 剥离 `webview://` 协议前缀与尾部 `#webview` 标记，还原为真实可加载的 `http(s)://` 网页地址。 */
    fun normalizeTargetUrl(url: String): String {
        val trimmed = url.trim()
        val unwrapped = if (hasWebViewScheme(trimmed)) {
            trimmed.substring("webview://".length).trim()
        } else {
            trimmed
        }
        return stripWebViewFragment(unwrapped)
    }

    fun stripWebViewFragment(url: String): String {
        val hashIdx = url.indexOf('#')
        if (hashIdx < 0) return url
        val frag = url.substring(hashIdx + 1).trim()
        return if (frag.equals("webview", ignoreCase = true)) {
            url.substring(0, hashIdx)
        } else {
            url
        }
    }

    fun hasDirectMediaExtension(url: String): Boolean {
        val trimmed = url.trim()
        if (hasWebViewScheme(trimmed)) return false
        if (!isHttpUrl(trimmed)) return true
        val path = trimmed.substringBefore('?').substringBefore('#').lowercase(Locale.US)
        if (path.endsWith("/manifest") || path.endsWith(".ism/manifest")) return true
        val lastSlash = path.lastIndexOf('/')
        val segment = if (lastSlash >= 0) path.substring(lastSlash + 1) else path
        val dot = segment.lastIndexOf('.')
        if (dot < 0) return false
        val ext = segment.substring(dot)
        return ext in DIRECT_MEDIA_EXTENSIONS
    }

    fun isExplicitWebViewRequest(
        url: String,
        customHeaders: Map<String, String> = emptyMap(),
    ): Boolean {
        val trimmed = url.trim()
        if (hasWebViewScheme(trimmed)) return true
        if (!isHttpUrl(trimmed)) return false
        val headerPlayer = customHeaders.entries.firstOrNull {
            it.key.equals("X-IQTV-Player", ignoreCase = true) ||
                it.key.equals("Player", ignoreCase = true)
        }?.value?.trim()
        if (headerPlayer.equals("webview", ignoreCase = true)) return true

        val hashIdx = trimmed.indexOf('#')
        if (hashIdx >= 0 && trimmed.substring(hashIdx + 1).trim().equals("webview", ignoreCase = true)) {
            return true
        }

        val query = trimmed.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return false
        var webviewFlag = false
        var playerHint: String? = null
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            val k = part.substring(0, eq).trim().lowercase(Locale.US)
            val v = part.substring(eq + 1).trim().lowercase(Locale.US)
            when (k) {
                "webview" -> if (v == "1" || v == "true" || v == "yes") webviewFlag = true
                "player" -> playerHint = v
            }
        }
        if (webviewFlag) return true
        if (!hasDirectMediaExtension(trimmed) && playerHint != null && playerHint in WEB_PLAYER_QUERY_VALUES) {
            return true
        }
        return false
    }

    fun shouldUseWebViewDirectly(
        request: MediaPlaybackRequest,
        endpoint: StreamEndpoint,
        enabled: Boolean,
        nowMs: Long = monotonicNowMs(),
    ): Boolean {
        if (!enabled || request.isCatchup) return false
        if (!isWebViewTargetUrl(request.streamUrl)) return false
        if (isExplicitWebViewRequest(request.streamUrl, request.channel.customHeaders)) return true
        if (hasDirectMediaExtension(request.streamUrl)) return false
        return isCachedWebEndpoint(endpoint, nowMs)
    }

    fun isCachedWebEndpoint(endpoint: StreamEndpoint, nowMs: Long = monotonicNowMs()): Boolean = synchronized(lock) {
        val ts = confirmedWebEndpoints[endpoint] ?: return@synchronized false
        if (nowMs - ts > CACHE_TTL_MS) {
            confirmedWebEndpoints.remove(endpoint)
            return@synchronized false
        }
        true
    }

    fun rememberWebEndpoint(endpoint: StreamEndpoint, nowMs: Long = monotonicNowMs()) = synchronized(lock) {
        confirmedWebEndpoints[endpoint] = nowMs
    }

    fun clearWebEndpoint(endpoint: StreamEndpoint) = synchronized(lock) {
        confirmedWebEndpoints.remove(endpoint)
    }

    fun recordHtmlProbe(
        endpoint: StreamEndpoint,
        finalUrl: String,
        contentType: String?,
        cspHeader: String?,
        xFrameOptions: String?,
        nowMs: Long = monotonicNowMs(),
    ) {
        if (!isHttpUrl(endpoint.url) || hasDirectMediaExtension(endpoint.url)) return
        val ct = contentType?.substringBefore(';')?.trim()?.lowercase(Locale.US).orEmpty()
        if (ct != "text/html" && ct != "application/xhtml+xml") return
        synchronized(lock) {
            htmlProbes[endpoint] = HtmlProbeRecord(
                finalUrl = finalUrl,
                cspHeader = cspHeader,
                xFrameOptions = xFrameOptions,
                recordedAtMs = nowMs,
            )
            val host = hostOf(finalUrl) ?: hostOf(endpoint.url)
            if (host != null && (!cspHeader.isNullOrBlank() || !xFrameOptions.isNullOrBlank())) {
                hostEmbedCache[host] = CachedHostPolicy(cspHeader, xFrameOptions, nowMs)
            }
        }
    }

    internal fun getHtmlProbe(endpoint: StreamEndpoint, nowMs: Long = monotonicNowMs()): HtmlProbeRecord? =
        synchronized(lock) {
            val rec = htmlProbes[endpoint] ?: return@synchronized null
            if (nowMs - rec.recordedAtMs > CACHE_TTL_MS) {
                htmlProbes.remove(endpoint)
                return@synchronized null
            }
            rec
        }

    fun shouldFallbackToWebView(
        url: String,
        endpoint: StreamEndpoint,
        errorCodeName: String,
        httpStatusCode: Int?,
        enabled: Boolean,
        nowMs: Long = monotonicNowMs(),
    ): Boolean {
        if (!enabled || httpStatusCode != null) return false
        if (!isHttpUrl(url) || hasDirectMediaExtension(url)) return false
        if (errorCodeName !in PARSE_FALLBACK_ERROR_CODES) return false
        return getHtmlProbe(endpoint, nowMs) != null
    }

    fun rememberHostHeaders(
        url: String,
        cspHeader: String?,
        xFrameOptions: String?,
        nowMs: Long = monotonicNowMs(),
    ) {
        val host = hostOf(url) ?: return
        synchronized(lock) {
            hostEmbedCache[host] = CachedHostPolicy(cspHeader, xFrameOptions, nowMs)
        }
    }

    fun cachedHostHeaders(url: String, nowMs: Long = monotonicNowMs()): Pair<String?, String?>? {
        val host = hostOf(url) ?: return null
        return synchronized(lock) {
            val entry = hostEmbedCache[host] ?: return@synchronized null
            if (nowMs - entry.cachedAtMs > CACHE_TTL_MS) {
                hostEmbedCache.remove(host)
                return@synchronized null
            }
            entry.cspHeader to entry.xFrameOptions
        }
    }

    fun hostOf(url: String?): String? {
        val clean = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching { URI(clean).host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } }.getOrNull()
    }

    fun originOf(url: String?): String? {
        val clean = url?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return runCatching {
            val uri = URI(clean)
            val scheme = uri.scheme?.lowercase(Locale.US) ?: return@runCatching null
            if (scheme != "http" && scheme != "https") return@runCatching null
            val host = uri.host?.lowercase(Locale.US)?.takeIf { it.isNotBlank() } ?: return@runCatching null
            val portSuffix = if (uri.port > 0 &&
                !((scheme == "http" && uri.port == 80) || (scheme == "https" && uri.port == 443))
            ) ":${uri.port}" else ""
            "$scheme://$host$portSuffix"
        }.getOrNull()
    }

    /**
     * 解析 `Content-Security-Policy` 响应头中的 `frame-ancestors` 外部白名单源列表。
     * 过滤 `'self'` / `'none'` / `*` / 通配符主机，仅返回可直接作为 `loadDataWithBaseURL` 基底的具体 `http(s)://` 源。
     */
    fun parseFrameAncestorOrigins(cspHeader: String?): List<String> {
        if (cspHeader.isNullOrBlank()) return emptyList()
        val out = ArrayList<String>()
        for (directive in cspHeader.split(';')) {
            val trimmed = directive.trim()
            if (!trimmed.startsWith("frame-ancestors", ignoreCase = true)) continue
            val rest = trimmed.substring("frame-ancestors".length).trim()
            if (rest.isEmpty()) continue
            for (token in rest.split(Regex("\\s+"))) {
                val t = token.trim()
                if (t.isEmpty() || t.startsWith("'") || t == "*" || t.contains('*')) continue
                val origin = originOf(t)
                if (origin != null && origin !in out) {
                    out.add(origin)
                }
            }
        }
        return out
    }

    private fun cspForbidsExternalFraming(cspHeader: String?): Boolean {
        if (cspHeader.isNullOrBlank()) return false
        for (directive in cspHeader.split(';')) {
            val trimmed = directive.trim()
            if (!trimmed.startsWith("frame-ancestors", ignoreCase = true)) continue
            val tokens = trimmed.substring("frame-ancestors".length).trim()
                .split(Regex("\\s+"))
                .filter { it.isNotEmpty() }
            if (tokens.isEmpty()) return false
            val hasExternal = tokens.any { tok ->
                !tok.equals("'self'", ignoreCase = true) && !tok.equals("'none'", ignoreCase = true)
            }
            if (!hasExternal) return true
        }
        return false
    }

    private fun queryPlayerParam(url: String): String? {
        val query = url.substringAfter('?', "").substringBefore('#')
        if (query.isEmpty()) return null
        for (part in query.split('&')) {
            val eq = part.indexOf('=')
            if (eq <= 0) continue
            if (part.substring(0, eq).trim().equals("player", ignoreCase = true)) {
                return part.substring(eq + 1).trim().lowercase(Locale.US)
            }
        }
        return null
    }

    private val MULTI_PART_PUBLIC_SUFFIXES = setOf(
        "com.cn", "net.cn", "org.cn", "gov.cn", "edu.cn",
        "co.uk", "org.uk", "co.jp", "or.jp", "ne.jp",
        "com.tw", "com.hk", "com.au", "co.kr",
    )

    internal fun registrableSite(host: String?): String? {
        val h = host?.trim()?.lowercase(Locale.US)?.trimEnd('.') ?: return null
        if (h.isEmpty()) return null
        val parts = h.split('.')
        if (parts.size <= 2) return h
        val lastTwo = "${parts[parts.size - 2]}.${parts[parts.size - 1]}"
        return if (lastTwo in MULTI_PART_PUBLIC_SUFFIXES && parts.size >= 3) {
            "${parts[parts.size - 3]}.$lastTwo"
        } else {
            lastTwo
        }
    }

    internal fun isSameSite(hostA: String?, hostB: String?): Boolean {
        val a = registrableSite(hostA) ?: return false
        val b = registrableSite(hostB) ?: return false
        return a.equals(b, ignoreCase = true)
    }

    /**
     * 决议网页频道的加载方式：
     * - 若响应头携带**跨站** `CSP frame-ancestors` 白名单源（如外部播放器域名只允许指定主站嵌入），
     *   自动用白名单源作 iframe 封装基底；若白名单仅包含目标自身的同站子域（如 `www.gdtv.cn` → `mng.gdtv.cn`）
     *   且并非嵌入式播放器参数，则按普通顶层门户网页直接加载（`DIRECT`），避免破坏同站 Cookie 与接口；
     * - 明确禁止外嵌（`X-Frame-Options: DENY/SAMEORIGIN` 或仅 `'self'`/`'none'`）时，直接顶层加载；
     * - 无响应头但属于已知 iframe 播放器参数（如 `player=bitmovin`）时，优先使用频道 `Referer` 源或兜底基底。
     */
    fun resolveLoadPlan(
        targetUrl: String,
        referrer: String? = null,
        cspHeader: String? = null,
        xFrameOptions: String? = null,
    ): LoadPlan {
        val cleanUrl = normalizeTargetUrl(targetUrl)
        val refOrigin = originOf(referrer)
        val targetHost = hostOf(cleanUrl)
        val playerParam = queryPlayerParam(cleanUrl)
        val prefersIframe = playerParam != null && playerParam in IFRAME_PREFERRING_PLAYERS
        val allowedOrigins = parseFrameAncestorOrigins(cspHeader)
        if (allowedOrigins.isNotEmpty()) {
            val crossSiteAllowed = allowedOrigins.filterNot { isSameSite(targetHost, hostOf(it)) }
            val hasSameSiteAllowed = allowedOrigins.size > crossSiteAllowed.size
            if (prefersIframe || (!hasSameSiteAllowed && crossSiteAllowed.isNotEmpty())) {
                val pool = if (crossSiteAllowed.isNotEmpty()) crossSiteAllowed else allowedOrigins
                val chosen = pool.firstOrNull { refOrigin != null && it.equals(refOrigin, ignoreCase = true) }
                    ?: pool.firstOrNull { it.startsWith("https://") && !it.startsWith("https://www.") }
                    ?: pool.first()
                return LoadPlan(
                    kind = LoadKind.IFRAME_WRAPPER,
                    targetUrl = cleanUrl,
                    wrapperBaseUrl = "$chosen/",
                )
            }
        }
        val xfo = xFrameOptions?.trim()?.uppercase(Locale.US).orEmpty()
        if (xfo.contains("DENY") || xfo.contains("SAMEORIGIN") || cspForbidsExternalFraming(cspHeader)) {
            return LoadPlan(kind = LoadKind.DIRECT, targetUrl = cleanUrl)
        }
        if (prefersIframe) {
            if (refOrigin != null) {
                return LoadPlan(
                    kind = LoadKind.IFRAME_WRAPPER,
                    targetUrl = cleanUrl,
                    wrapperBaseUrl = "$refOrigin/",
                )
            }
            if (playerParam == "bitmovin" && cleanUrl.contains("/alpha", ignoreCase = true)) {
                return LoadPlan(
                    kind = LoadKind.IFRAME_WRAPPER,
                    targetUrl = cleanUrl,
                    wrapperBaseUrl = "https://streamcorner.cloud/",
                )
            }
        }
        return LoadPlan(kind = LoadKind.DIRECT, targetUrl = cleanUrl)
    }

    fun escapeHtmlAttribute(raw: String): String {
        val sb = StringBuilder(raw.length + 16)
        for (ch in raw) {
            when (ch) {
                '&' -> sb.append("&amp;")
                '"' -> sb.append("&quot;")
                '\'' -> sb.append("&#39;")
                '<' -> sb.append("&lt;")
                '>' -> sb.append("&gt;")
                else -> sb.append(ch)
            }
        }
        return sb.toString()
    }

    fun buildIframeWrapperHtml(targetUrl: String, sessionToken: Long = 0L): String {
        val escaped = escapeHtmlAttribute(targetUrl)
        return """
            <!doctype html>
            <html>
            <head>
            <meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
            <style>
            html,body{margin:0;padding:0;width:100%;height:100%;background:#000;overflow:hidden}
            iframe{position:fixed;inset:0;width:100vw;height:100vh;border:0;display:block;background:#000}
            </style>
            <script>
            (function(){
              var tok=$sessionToken;
              window.addEventListener('message',function(e){
                try{
                  var d=e&&e.data;
                  if(!d||d.__iqtv!==1||!window.IQTVWebBridge)return;
                  if(d.event==='playing')window.IQTVWebBridge.onVideoPlaying(tok,d.w|0,d.h|0);
                  else if(d.event==='size')window.IQTVWebBridge.onVideoSize(tok,d.w|0,d.h|0);
                  else if(d.event==='qualities'&&typeof d.json==='string')window.IQTVWebBridge.onVideoQualities(tok,d.json);
                }catch(_){}
              });
              window.__iqtvTogglePause=function(){
                try{
                  var f=document.querySelector('iframe');
                  if(f&&f.contentWindow)f.contentWindow.postMessage({__iqtvCmd:'togglePause'},'*');
                }catch(_){}
              };
              window.__iqtvSetQuality=function(qid){
                try{
                  var f=document.querySelector('iframe');
                  if(f&&f.contentWindow)f.contentWindow.postMessage({__iqtvCmd:'setQuality',id:String(qid)},'*');
                }catch(_){}
              };
            })();
            </script>
            </head>
            <body>
            <iframe src="$escaped" allow="autoplay; fullscreen; encrypted-media; picture-in-picture" allowfullscreen></iframe>
            </body>
            </html>
        """.trimIndent()
    }

    /** 仅当响应头不含严格 `script-src` 策略时才注入 TV 电视全屏与自动取消静音桥接，避免破坏严格 CSP 页面。 */
    fun canInjectTvBridgeIntoHtml(cspHeader: String?): Boolean {
        if (cspHeader.isNullOrBlank()) return true
        for (directive in cspHeader.split(';')) {
            val trimmed = directive.trim().lowercase(Locale.US)
            if (trimmed.startsWith("script-src")) return false
        }
        return true
    }

    /** 将 TV 电视静音恢复、隐藏网页鼠标控件栏、多清晰度接管与真实分辨率回报桥接安全注入 HTML `<head>`。 */
    fun injectTvIframeBridge(
        html: String,
        preferHighestQuality: Boolean = true,
        sessionToken: Long = 0L,
    ): String {
        val snippet = buildTvIframeBridgeSnippet(preferHighestQuality, sessionToken)
        val headMatch = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)
        return if (headMatch != null) {
            val insertAt = headMatch.range.last + 1
            html.substring(0, insertAt) + snippet + html.substring(insertAt)
        } else {
            snippet + html
        }
    }

    fun shouldBlockSubresource(url: String): Boolean {
        val lower = url.lowercase(Locale.US)
        return BLOCKED_SUBRESOURCE_PATTERNS.any { lower.contains(it) }
    }

    fun shouldBlockMainFrameNavigation(
        targetUrl: String,
        navUrl: String,
        loadKind: LoadKind,
    ): Boolean {
        val cleanNav = navUrl.trim()
        if (cleanNav.equals("about:blank", ignoreCase = true)) return false
        if (!isHttpUrl(cleanNav)) return true
        if (shouldBlockSubresource(cleanNav)) return true
        if (loadKind == LoadKind.IFRAME_WRAPPER) {
            val targetHost = hostOf(targetUrl)
            val navHost = hostOf(cleanNav)
            if (targetHost != null && navHost != null && !navHost.equals(targetHost, ignoreCase = true)) {
                return true
            }
        }
        return false
    }

    fun looksLikeMediaTraffic(url: String): Boolean {
        if (!isHttpUrl(url) || shouldBlockSubresource(url)) return false
        val lower = url.lowercase(Locale.US)
        val path = lower.substringBefore('?').substringBefore('#')
        if (NON_MEDIA_ASSET_EXTENSIONS.any { path.endsWith(it) }) return false
        if (MEDIA_TRAFFIC_EXTENSIONS.any { path.endsWith(it) }) return true
        return path.contains("/hls/") ||
            path.contains("/dash/") ||
            path.contains("/chunk") ||
            path.contains("/seg") ||
            lower.contains(".m3u8") ||
            lower.contains(".mpd") ||
            lower.contains(".m4s")
    }

    private val CHROME_MAJOR_REGEX = Regex("""Chrome/(\d+)""", RegexOption.IGNORE_CASE)

    /**
     * 基于设备真实 Chromium 主版本号构造标准桌面 Chrome UA：
     * 避免 Android TV 默认 `Android ...; wv` 移动 UA 触发央视频、广东广电等官媒站跳转残缺移动页或下载引导页。
     */
    fun buildDesktopUserAgent(defaultWebViewUa: String?): String {
        val major = defaultWebViewUa
            ?.let { CHROME_MAJOR_REGEX.find(it)?.groupValues?.getOrNull(1)?.toIntOrNull() }
            ?.takeIf { it in 70..300 }
            ?: 132
        return "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$major.0.0.0 Safari/537.36"
    }

    /**
     * WebView UA 解析策略：
     * 1. 若频道显式指定了浏览器型 UA（非 VLC/AptvPlayer/ExoPlayer/aliplayer），按频道指定值透传；
     * 2. 若未指定（或为原生播放器 UA），在传入系统 WebView UA 时自动切换为同版本桌面 Chrome UA，
     *    兼顾海外嵌入式播放器与国内官媒桌面 HTML5 直播页。
     */
    fun resolveWebUserAgent(channelUa: String?, defaultWebViewUa: String? = null): String? {
        val trimmed = channelUa?.trim().orEmpty()
        if (trimmed.isNotEmpty()) {
            val lower = trimmed.lowercase(Locale.US)
            val isNativePlayerUa = lower.startsWith("vlc/") ||
                lower.startsWith("aptvplayer") ||
                lower.startsWith("exoplayer") ||
                lower == "aliplayer"
            if (!isNativePlayerUa) return trimmed
        }
        return if (defaultWebViewUa != null) buildDesktopUserAgent(defaultWebViewUa) else null
    }

    /**
     * 注入到嵌入播放器或直连文档头部的轻量 TV 呈现与 9 内核多清晰度桥接：
     * 1. 隐藏面向鼠标交互的网页播放控件栏，只保留纯净电视画面；
     * 2. 自动解除网页播放器默认静音（TV 无鼠标点击取消静音按钮），确保 HDMI 正常出声；
     * 3. 通用接管 Bitmovin / HLS.js / Shaka / JWPlayer / Video.js(VHS) / Dash.js / DPlayer / ArtPlayer / Clappr
     *    与 Bitmovin DOM 兜底：解除 TV CSS 视口（960x540@dpr2）对 1080p/4K ABR 的压制，按偏好自动锁定最高画质或自动，
     *    并将全部清晰度档位实时回报给 IQTV Lite 原生「画质选择」弹窗；
     * 4. 监听真实 `<video>` 帧起播与分辨率变更（含 Shadow DOM 与同源 iframe）并回报给信息卡与诊断中心。
     */
    internal fun buildTvIframeBridgeSnippet(
        preferHighestQuality: Boolean = true,
        sessionToken: Long = 0L,
    ): String {
        val prefFlag = if (preferHighestQuality) "true" else "false"
        return """
        <style id="iqtv-tv-style">
        video{background:#000!important;object-fit:contain!important}
        .bmpui-ui-uicontainer,.bmpui-ui-controlbar,.bmpui-ui-titlebar,.bmpui-ui-playbacktoggle-overlay,.bmpui-ui-buffering-overlay,.bmpui-ui-watermark,.vjs-control-bar,.vjs-big-play-button,.jw-controls,.media-control[data-media-control],.plyr__controls,.dplayer-controller,.art-bottom,.xgplayer-controls,.vcp-controls-panel,.prism-controlbar,.txp_bottom_controls{opacity:0!important;pointer-events:none!important;animation:none!important;transition:none!important}
        .bmpui-ui-uicontainer *,.bmpui-ui-buffering-overlay *,.jw-controls *,.vjs-control-bar *{animation:none!important;transition:none!important}
        .bmpui-ui-buffering-overlay,.bmpui-ui-watermark,.bmpui-ui-titlebar,.bmpui-ui-playbacktoggle-overlay{display:none!important}
        </style>
        <script id="iqtv-tv-bridge">
        (function(){
          if(window.__iqtvFrameHooked)return;
          window.__iqtvFrameHooked=true;
          var tok=$sessionToken,preferHighest=$prefFlag,userPaused=false,startAt=Date.now(),playingAt=0,sentPlaying=false,lastW=0,lastH=0;
          var isTopLevel=!(window.parent&&window.parent!==window),isolatedEl=null,isoDirty=true,obs=null,settled=false;
          var SKIP_TAGS={HEAD:1,SCRIPT:1,STYLE:1,LINK:1,META:1,TITLE:1,NOSCRIPT:1};
          var lastQualSig='',autoHighestApplied=false,selectedQualId=preferHighest?'':'auto';
          var bmPlayer=null,hlsInst=null,shakaInst=null,vjsInst=null,dashInst=null,dpInst=null,artInst=null,clapprInst=null;

          function emitMsg(payload){
            try{
              payload.__iqtv=1;
              if(window.parent&&window.parent!==window){
                window.parent.postMessage(payload,'*');
              }else if(window.IQTVWebBridge){
                if(payload.event==='playing')window.IQTVWebBridge.onVideoPlaying(tok,payload.w|0,payload.h|0);
                else if(payload.event==='size')window.IQTVWebBridge.onVideoSize(tok,payload.w|0,payload.h|0);
                else if(payload.event==='qualities')window.IQTVWebBridge.onVideoQualities(tok,payload.json||'');
              }
            }catch(_){}
          }

          function copyStaticProps(Wrapped,Orig){
            try{
              Wrapped.prototype=Orig.prototype;
              Object.setPrototypeOf(Wrapped,Orig);
              Object.keys(Orig).forEach(function(k){try{Wrapped[k]=Orig[k];}catch(_){}});
            }catch(_){}
          }

          function wrapBitmovinNamespace(ns){
            if(!ns||typeof ns!=='object')return;
            function hookPlayerObj(pObj){
              if(!pObj||typeof pObj.Player!=='function'||pObj.Player.__iqtvWrapped)return;
              var Orig=pObj.Player;
              var Wrapped=function(el,cfg){
                try{
                  if(cfg&&typeof cfg==='object'){
                    if(!cfg.adaptation||typeof cfg.adaptation!=='object')cfg.adaptation={};
                    if(!cfg.adaptation.desktop||typeof cfg.adaptation.desktop!=='object')cfg.adaptation.desktop={};
                    if(!cfg.adaptation.mobile||typeof cfg.adaptation.mobile!=='object')cfg.adaptation.mobile={};
                    cfg.adaptation.desktop.limitToPlayerSize=false;
                    cfg.adaptation.mobile.limitToPlayerSize=false;
                  }
                }catch(_){}
                var inst=new Orig(el,cfg);
                bmPlayer=inst;
                window.__iqtvBitmovin=inst;
                setTimeout(syncQualities,600);
                return inst;
              };
              copyStaticProps(Wrapped,Orig);
              Wrapped.__iqtvWrapped=true;
              try{pObj.Player=Wrapped;}catch(_){}
            }
            if(ns.player)hookPlayerObj(ns.player);
            try{
              var curP=ns.player;
              Object.defineProperty(ns,'player',{
                configurable:true,enumerable:true,
                get:function(){return curP;},
                set:function(v){curP=v;hookPlayerObj(v);}
              });
            }catch(_){}
          }

          function hookGlobal(name,onSet){
            try{
              if(window[name])onSet(window[name]);
              var cur=window[name];
              Object.defineProperty(window,name,{
                configurable:true,enumerable:true,
                get:function(){return cur;},
                set:function(v){cur=v;onSet(v);}
              });
            }catch(_){}
          }

          hookGlobal('bitmovin',wrapBitmovinNamespace);
          hookGlobal('Hls',function(OrigHls){
            if(typeof OrigHls!=='function'||OrigHls.__iqtvWrapped)return;
            var W=function(cfg){
              try{if(cfg&&typeof cfg==='object')cfg.capLevelToPlayerSize=false;}catch(_){}
              var inst=new OrigHls(cfg);
              hlsInst=inst;
              setTimeout(syncQualities,800);
              return inst;
            };
            copyStaticProps(W,OrigHls);
            W.__iqtvWrapped=true;
            try{window.Hls=W;}catch(_){}
          });
          hookGlobal('shaka',function(ns){
            if(!ns||typeof ns.Player!=='function'||ns.Player.__iqtvWrapped)return;
            var Orig=ns.Player;
            var W=function(){
              var inst=new (Function.prototype.bind.apply(Orig,[null].concat(Array.prototype.slice.call(arguments))))();
              shakaInst=inst;
              setTimeout(syncQualities,800);
              return inst;
            };
            copyStaticProps(W,Orig);
            W.__iqtvWrapped=true;
            try{ns.Player=W;}catch(_){}
          });
          hookGlobal('dashjs',function(ns){
            if(!ns||typeof ns.MediaPlayer!=='function'||ns.MediaPlayer.__iqtvWrapped)return;
            var Orig=ns.MediaPlayer;
            var W=function(){
              var builder=Orig.apply(this,arguments);
              if(builder&&typeof builder.create==='function'&&!builder.create.__iqtvWrapped){
                var origCreate=builder.create;
                builder.create=function(){
                  var inst=origCreate.apply(this,arguments);
                  dashInst=inst;
                  try{if(typeof inst.updateSettings==='function')inst.updateSettings({streaming:{abr:{limitBitrateByPortal:false}}});}catch(_){}
                  setTimeout(syncQualities,900);
                  return inst;
                };
                builder.create.__iqtvWrapped=true;
              }
              return builder;
            };
            copyStaticProps(W,Orig);
            W.__iqtvWrapped=true;
            try{ns.MediaPlayer=W;}catch(_){}
          });
          hookGlobal('DPlayer',function(Orig){
            if(typeof Orig!=='function'||Orig.__iqtvWrapped)return;
            var W=function(cfg){
              var inst=new Orig(cfg);
              dpInst=inst;
              setTimeout(syncQualities,800);
              return inst;
            };
            copyStaticProps(W,Orig);
            W.__iqtvWrapped=true;
            try{window.DPlayer=W;}catch(_){}
          });
          hookGlobal('Artplayer',function(Orig){
            if(typeof Orig!=='function'||Orig.__iqtvWrapped)return;
            var W=function(cfg){
              var inst=new Orig(cfg);
              artInst=inst;
              setTimeout(syncQualities,800);
              return inst;
            };
            copyStaticProps(W,Orig);
            W.__iqtvWrapped=true;
            try{window.Artplayer=W;}catch(_){}
          });
          hookGlobal('Clappr',function(ns){
            if(!ns||typeof ns.Player!=='function'||ns.Player.__iqtvWrapped)return;
            var Orig=ns.Player;
            var W=function(cfg){
              var inst=new Orig(cfg);
              clapprInst=inst;
              setTimeout(syncQualities,900);
              return inst;
            };
            copyStaticProps(W,Orig);
            W.__iqtvWrapped=true;
            try{ns.Player=W;}catch(_){}
          });

          function findVideoJsPlayer(){
            try{
              if(vjsInst&&!vjsInst.isDisposed_)return vjsInst;
              if(typeof window.videojs==='function'&&typeof window.videojs.getAllPlayers==='function'){
                var ps=window.videojs.getAllPlayers()||[];
                if(ps.length>0){vjsInst=ps[0];return vjsInst;}
              }
              var els=document.querySelectorAll('.video-js');
              for(var i=0;i<els.length;i++){
                if(els[i]&&els[i].player){vjsInst=els[i].player;return vjsInst;}
              }
            }catch(_){}
            return null;
          }

          function findRuntimeHls(){
            if(hlsInst&&hlsInst.levels&&hlsInst.levels.length>0)return hlsInst;
            try{
              var cands=[window.hls,window.hlsPlayer,window.__hls];
              var vids=document.querySelectorAll('video');
              for(var i=0;i<vids.length;i++){cands.push(vids[i].__hls,vids[i]._hls);}
              for(var j=0;j<cands.length;j++){
                var c=cands[j];
                if(c&&c.levels&&c.levels.length>0){hlsInst=c;return c;}
              }
            }catch(_){}
            return hlsInst;
          }

          function readQualityState(){
            try{
              if(bmPlayer&&typeof bmPlayer.getAvailableVideoQualities==='function'){
                var list=bmPlayer.getAvailableVideoQualities()||[];
                var items=[];
                for(var i=0;i<list.length;i++){
                  var q=list[i];
                  if(!q||q.id==='auto')continue;
                  items.push({id:String(q.id),w:q.width|0,h:q.height|0,b:q.bitrate|0,l:String(q.label||'')});
                }
                if(items.length>0){
                  var cur=typeof bmPlayer.getVideoQuality==='function'?bmPlayer.getVideoQuality():null;
                  var actId=cur&&cur.id?String(cur.id):'';
                  return {provider:'bitmovin',items:items,activeId:actId};
                }
              }
            }catch(_){}
            try{
              var hls=findRuntimeHls();
              if(hls&&hls.levels&&hls.levels.length>0){
                var items=[];
                for(var i=0;i<hls.levels.length;i++){
                  var lv=hls.levels[i];
                  items.push({id:String(i),w:lv.width|0,h:lv.height|0,b:lv.bitrate|0,l:lv.height?(lv.height+'p'):String(i)});
                }
                var actId=hls.currentLevel>=0?String(hls.currentLevel):'';
                return {provider:'hlsjs',items:items,activeId:actId};
              }
            }catch(_){}
            try{
              if(shakaInst&&typeof shakaInst.getVariantTracks==='function'){
                var tracks=shakaInst.getVariantTracks()||[];
                var items=[],actId='';
                for(var i=0;i<tracks.length;i++){
                  var t=tracks[i];
                  if(!t||!t.height)continue;
                  items.push({id:String(t.id),w:t.width|0,h:t.height|0,b:t.bandwidth|0,l:t.height+'p'});
                  if(t.active)actId=String(t.id);
                }
                if(items.length>0)return {provider:'shaka',items:items,activeId:actId};
              }
            }catch(_){}
            try{
              if(typeof window.jwplayer==='function'){
                var jw=window.jwplayer();
                if(jw&&typeof jw.getQualityLevels==='function'){
                  var lvls=jw.getQualityLevels()||[];
                  var items=[];
                  for(var i=0;i<lvls.length;i++){
                    var lv=lvls[i];
                    if(!lv||String(lv.label||'').toLowerCase()==='auto')continue;
                    items.push({id:String(i),w:lv.width|0,h:lv.height|0,b:lv.bitrate|0,l:String(lv.label||'')});
                  }
                  if(items.length>0){
                    var ci=typeof jw.getCurrentQuality==='function'?jw.getCurrentQuality():0;
                    return {provider:'jwplayer',items:items,activeId:ci>0?String(ci):''};
                  }
                }
              }
            }catch(_){}
            try{
              var vp=findVideoJsPlayer();
              if(vp){
                if(typeof vp.qualityLevels==='function'){
                  var ql=vp.qualityLevels();
                  if(ql&&ql.length>0){
                    var items=[],actId='';
                    for(var i=0;i<ql.length;i++){
                      var lv=ql[i];
                      if(!lv)continue;
                      var lid=String(lv.id||i);
                      items.push({id:lid,w:lv.width|0,h:lv.height|0,b:lv.bitrate|0,l:lv.height?(lv.height+'p'):lid});
                      if(ql.selectedIndex===i)actId=lid;
                    }
                    if(items.length>0)return {provider:'videojs',items:items,activeId:actId};
                  }
                }
                var tech=typeof vp.tech==='function'?vp.tech(true):null;
                var vhs=tech&&(tech.vhs||tech.hls);
                if(vhs&&typeof vhs.representations==='function'){
                  var reps=vhs.representations()||[];
                  var items=[];
                  for(var i=0;i<reps.length;i++){
                    var rp=reps[i];
                    if(!rp)continue;
                    items.push({id:String(rp.id||i),w:rp.width|0,h:rp.height|0,b:rp.bandwidth|0,l:rp.height?(rp.height+'p'):String(i)});
                  }
                  if(items.length>0)return {provider:'videojs-vhs',items:items,activeId:''};
                }
              }
            }catch(_){}
            try{
              if(dashInst&&typeof dashInst.getBitrateInfoListFor==='function'){
                var dlist=dashInst.getBitrateInfoListFor('video')||[];
                if(dlist.length>0){
                  var items=[];
                  for(var i=0;i<dlist.length;i++){
                    var d=dlist[i];
                    items.push({id:String(d.qualityIndex!=null?d.qualityIndex:i),w:d.width|0,h:d.height|0,b:d.bitrate|0,l:d.height?(d.height+'p'):String(i)});
                  }
                  var actIdx=typeof dashInst.getQualityFor==='function'?dashInst.getQualityFor('video'):-1;
                  return {provider:'dashjs',items:items,activeId:actIdx>=0?String(actIdx):''};
                }
              }
            }catch(_){}
            try{
              if(dpInst&&dpInst.options&&dpInst.options.video&&Array.isArray(dpInst.options.video.quality)&&dpInst.options.video.quality.length>0){
                var qs=dpInst.options.video.quality,items=[];
                for(var i=0;i<qs.length;i++){
                  items.push({id:String(i),w:0,h:0,b:0,l:String(qs[i].name||i)});
                }
                var actId=dpInst.qualityIndex!=null?String(dpInst.qualityIndex):'';
                return {provider:'dplayer',items:items,activeId:actId};
              }
            }catch(_){}
            try{
              if(artInst&&artInst.option&&Array.isArray(artInst.option.quality)&&artInst.option.quality.length>0){
                var qs=artInst.option.quality,items=[],actId='';
                for(var i=0;i<qs.length;i++){
                  items.push({id:String(i),w:0,h:0,b:0,l:String(qs[i].html||qs[i].name||i)});
                  if(qs[i].url&&qs[i].url===artInst.url)actId=String(i);
                }
                return {provider:'artplayer',items:items,activeId:actId};
              }
            }catch(_){}
            try{
              var cpb=clapprInst&&clapprInst.core&&clapprInst.core.getCurrentPlayback?clapprInst.core.getCurrentPlayback():null;
              if(cpb&&Array.isArray(cpb.levels)&&cpb.levels.length>0){
                var items=[];
                for(var i=0;i<cpb.levels.length;i++){
                  var cl=cpb.levels[i];
                  var cid=String(cl.id!=null?cl.id:i);
                  items.push({id:cid,w:cl.width|0,h:cl.height|0,b:cl.bitrate|0,l:cl.label||(cl.height?(cl.height+'p'):cid)});
                }
                var actId=cpb.currentLevel>=0?String(cpb.currentLevel):'';
                return {provider:'clappr',items:items,activeId:actId};
              }
            }catch(_){}
            try{
              var sel=document.querySelector('select.bmpui-ui-videoqualityselectbox');
              if(sel&&sel.options&&sel.options.length>1){
                var items=[],actId='';
                for(var i=0;i<sel.options.length;i++){
                  var opt=sel.options[i];
                  if(!opt||opt.value==='auto')continue;
                  items.push({id:String(opt.value),w:0,h:0,b:0,l:String(opt.textContent||opt.label||'')});
                }
                if(sel.value&&sel.value!=='auto')actId=String(sel.value);
                if(items.length>0)return {provider:'bitmovin-dom',items:items,activeId:actId};
              }
            }catch(_){}
            return null;
          }

          function pickHighestItem(items){
            var best=null;
            for(var i=0;i<items.length;i++){
              var it=items[i];
              var h=it.h||0;
              if(!h&&it.l){var m=it.l.match(/(2160|1440|1080|720|576|540|480|360|288|240)/);if(m)h=parseInt(m[1],10);}
              var b=it.b||0;
              var score=h*1000000000+b;
              if(!best||score>best.score)best={item:it,score:score};
            }
            return best?best.item:null;
          }

          function applyQuality(targetId){
            var qid=String(targetId||'auto');
            selectedQualId=qid;
            try{
              if(bmPlayer&&typeof bmPlayer.setVideoQuality==='function'){
                bmPlayer.setVideoQuality(qid);
                return true;
              }
            }catch(_){}
            try{
              var hls=findRuntimeHls();
              if(hls&&hls.levels){
                hls.currentLevel=(qid==='auto')?-1:parseInt(qid,10);
                return true;
              }
            }catch(_){}
            try{
              if(shakaInst&&typeof shakaInst.configure==='function'){
                if(qid==='auto'){
                  shakaInst.configure({abr:{enabled:true}});
                }else{
                  shakaInst.configure({abr:{enabled:false}});
                  var tr=(shakaInst.getVariantTracks()||[]).filter(function(t){return String(t.id)===qid;})[0];
                  if(tr)shakaInst.selectVariantTrack(tr,true);
                }
                return true;
              }
            }catch(_){}
            try{
              if(typeof window.jwplayer==='function'){
                var jw=window.jwplayer();
                if(jw&&typeof jw.setCurrentQuality==='function'){
                  jw.setCurrentQuality(qid==='auto'?0:parseInt(qid,10));
                  return true;
                }
              }
            }catch(_){}
            try{
              var vp=findVideoJsPlayer();
              if(vp){
                if(typeof vp.qualityLevels==='function'){
                  var ql=vp.qualityLevels();
                  if(ql&&ql.length>0){
                    for(var i=0;i<ql.length;i++){
                      var lid=String(ql[i].id||i);
                      ql[i].enabled=(qid==='auto')||(lid===qid);
                    }
                    return true;
                  }
                }
                var tech=typeof vp.tech==='function'?vp.tech(true):null;
                var vhs=tech&&(tech.vhs||tech.hls);
                if(vhs&&typeof vhs.representations==='function'){
                  var reps=vhs.representations()||[];
                  for(var i=0;i<reps.length;i++){
                    var rid=String(reps[i].id||i);
                    if(typeof reps[i].enabled==='function')reps[i].enabled((qid==='auto')||(rid===qid));
                  }
                  return true;
                }
              }
            }catch(_){}
            try{
              if(dashInst&&typeof dashInst.setQualityFor==='function'){
                if(qid==='auto'){
                  if(typeof dashInst.updateSettings==='function')dashInst.updateSettings({streaming:{abr:{autoSwitchBitrate:{video:true}}}});
                }else{
                  if(typeof dashInst.updateSettings==='function')dashInst.updateSettings({streaming:{abr:{autoSwitchBitrate:{video:false}}}});
                  dashInst.setQualityFor('video',parseInt(qid,10),true);
                }
                return true;
              }
            }catch(_){}
            try{
              if(dpInst&&typeof dpInst.switchQuality==='function'&&qid!=='auto'){
                dpInst.switchQuality(parseInt(qid,10));
                return true;
              }
            }catch(_){}
            try{
              if(artInst&&typeof artInst.switchQuality==='function'&&qid!=='auto'){
                var qObj=artInst.option&&artInst.option.quality&&artInst.option.quality[parseInt(qid,10)];
                if(qObj&&qObj.url){artInst.switchQuality(qObj.url);return true;}
              }
            }catch(_){}
            try{
              var cpb=clapprInst&&clapprInst.core&&clapprInst.core.getCurrentPlayback?clapprInst.core.getCurrentPlayback():null;
              if(cpb&&Array.isArray(cpb.levels)){
                cpb.currentLevel=(qid==='auto')?-1:parseInt(qid,10);
                return true;
              }
            }catch(_){}
            try{
              var sel=document.querySelector('select.bmpui-ui-videoqualityselectbox');
              if(sel){
                sel.value=qid;
                sel.dispatchEvent(new Event('change',{bubbles:true}));
                return true;
              }
            }catch(_){}
            return false;
          }

          function syncQualities(){
            var st=readQualityState();
            if(!st||!st.items||st.items.length===0)return;
            if(preferHighest&&!autoHighestApplied&&st.items.length>=2){
              var top=pickHighestItem(st.items);
              if(top){
                autoHighestApplied=true;
                applyQuality(top.id);
              }
            }else if(!selectedQualId){
              selectedQualId='auto';
            }
            var payloadObj={
              provider:st.provider,
              selectedId:selectedQualId||'auto',
              activeId:st.activeId||'',
              items:st.items
            };
            var json=JSON.stringify(payloadObj);
            if(json!==lastQualSig){
              lastQualSig=json;
              emitMsg({event:'qualities',json:json});
            }
          }

          function shadowHosts(el){
            var hosts=[],root=el&&el.getRootNode?el.getRootNode():null;
            while(root&&root.host){hosts.unshift(root.host);root=root.host.getRootNode?root.host.getRootNode():null;}
            return hosts;
          }
          function walkRoots(root,visitor,scanShadow){
            if(!root)return;
            visitor(root);
            if(!scanShadow)return;
            try{
              var all=root.querySelectorAll('*');
              for(var i=0;i<all.length;i++){if(all[i].shadowRoot)walkRoots(all[i].shadowRoot,visitor,true);}
            }catch(_){}
          }
          function visibleArea(el){
            if(!el||!el.isConnected)return -1;
            try{
              var rect=el.getBoundingClientRect();
              var win=el.ownerDocument&&el.ownerDocument.defaultView||window;
              var st=win.getComputedStyle(el);
              if(st.display==='none'||st.visibility==='hidden'||Number(st.opacity||1)===0)return -1;
              var w=Math.max(0,Math.min(rect.right,win.innerWidth)-Math.max(rect.left,0));
              var h=Math.max(0,Math.min(rect.bottom,win.innerHeight)-Math.max(rect.top,0));
              return (w>0&&h>0)?(w*h):-1;
            }catch(_){return -1;}
          }
          function frameScore(frame,area){
            try{
              var rect=frame.getBoundingClientRect();
              var ratio=rect.height>0?rect.width/rect.height:0;
              var win=frame.ownerDocument&&frame.ownerDocument.defaultView||window;
              var vp=Math.max(1,(win.innerWidth||960)*(win.innerHeight||540));
              var srcBase=String(frame.src||'').split('?')[0].split('#')[0];
              var meta=((frame.id||'')+' '+(frame.className||'')+' '+(frame.title||'')+' '+(frame.name||'')+' '+srcBase).toLowerCase();
              if(/$NON_VIDEO_FRAME_EXCLUDE_PATTERN/.test(meta))return -1;
              var allowAttr=String(frame.allow||'').toLowerCase();
              var signaled=!!frame.allowFullscreen||/\b(autoplay|fullscreen)\b/.test(allowAttr)||/$VIDEO_FRAME_SIGNAL_PATTERN/.test(meta);
              if(ratio<0.75||ratio>2.6||area<vp*0.08||(!signaled&&area<vp*0.42))return -1;
              return area+(signaled?vp:0);
            }catch(_){return -1;}
          }
          function findBestTarget(){
            var bestVid=null,bestVidScore=-1,hiddenVid=null,bestFrame=null,bestFrameScore=-1;
            function inspectDoc(doc,containers,scanShadow){
              if(!doc||!doc.documentElement)return;
              walkRoots(doc,function(root){
                var vids=root.querySelectorAll('video');
                for(var i=0;i<vids.length;i++){
                  var v=vids[i],anc=containers.concat(shadowHosts(v)),entry={kind:'video',el:v,containers:anc.concat([v])};
                  if(!hiddenVid)hiddenVid=entry;
                  var area=visibleArea(v),px=(v.videoWidth||0)*(v.videoHeight||0);
                  var playingBonus=(v.readyState>=2&&!v.paused&&!v.ended)?100000000:0;
                  var sc=playingBonus+(px>0?px:Math.max(0,area));
                  if(area>0||px>0){if(sc>bestVidScore){bestVid=entry;bestVidScore=sc;}}
                }
                var frames=root.querySelectorAll('iframe');
                for(var j=0;j<frames.length;j++){
                  var f=frames[j],fcont=containers.concat(shadowHosts(f)).concat([f]),cd=null;
                  try{cd=f.contentDocument;}catch(_){}
                  if(cd&&cd.documentElement)inspectDoc(cd,fcont,scanShadow);
                  var fa=visibleArea(f);
                  if(fa>0){var fs=frameScore(f,fa);if(fs>bestFrameScore){bestFrame={kind:'frame',el:f,containers:fcont};bestFrameScore=fs;}}
                }
              },scanShadow);
            }
            inspectDoc(document,[],false);
            if(!bestVid&&!bestFrame)inspectDoc(document,[],true);
            return bestVid||bestFrame||hiddenVid;
          }
          function setStyleIfDiff(s,prop,val){
            if(s.getPropertyValue(prop)!==val)s.setProperty(prop,val,'important');
          }
          function isolateChain(el){
            var cur=el;
            while(cur){
              try{
                setStyleIfDiff(cur.style,'visibility','visible');
                setStyleIfDiff(cur.style,'opacity','1');
                if(cur!==el&&cur.tagName!=='HTML'&&cur.tagName!=='BODY'){
                  setStyleIfDiff(cur.style,'transform','none');
                  setStyleIfDiff(cur.style,'filter','none');
                  setStyleIfDiff(cur.style,'clip-path','none');
                  setStyleIfDiff(cur.style,'overflow','visible');
                }
                var p=cur.parentElement;
                if(p){
                  var kids=p.children;
                  for(var i=0;i<kids.length;i++){
                    var sib=kids[i];
                    if(sib===cur||SKIP_TAGS[sib.tagName])continue;
                    if(sib.style.getPropertyValue('visibility')!=='hidden'){
                      sib.style.setProperty('visibility','hidden','important');
                      sib.style.setProperty('opacity','0','important');
                      sib.style.setProperty('pointer-events','none','important');
                      sib.style.setProperty('animation','none','important');
                      sib.style.setProperty('transition','none','important');
                    }
                  }
                  cur=p;
                }else{
                  var rn=cur.getRootNode?cur.getRootNode():null;
                  cur=(rn&&rn.host)?rn.host:null;
                }
              }catch(_){break;}
            }
          }
          function fillViewport(el,isVideo){
            var s=el.style;
            if(s.getPropertyValue('position')==='fixed'&&s.getPropertyValue('width')==='100vw'&&s.getPropertyValue('height')==='100vh'&&s.getPropertyValue('z-index')==='2147483647')return;
            s.setProperty('position','fixed','important');
            s.setProperty('inset','0','important');
            s.setProperty('top','0','important');
            s.setProperty('left','0','important');
            s.setProperty('width','100vw','important');
            s.setProperty('height','100vh','important');
            s.setProperty('max-width','none','important');
            s.setProperty('max-height','none','important');
            s.setProperty('margin','0','important');
            s.setProperty('padding','0','important');
            s.setProperty('border','0','important');
            s.setProperty('transform','none','important');
            s.setProperty('z-index','2147483647','important');
            s.setProperty('background','#000','important');
            if(isVideo){s.setProperty('display','block','important');s.setProperty('object-fit','contain','important');}
          }
          function isolateTarget(target){
            if(!isTopLevel||!target||!target.el||!target.el.isConnected)return;
            var docs=[];
            for(var i=0;i<target.containers.length;i++){
              var c=target.containers[i];
              if(!c||!c.isConnected)continue;
              isolateChain(c);
              fillViewport(c,target.kind==='video'&&c===target.el);
              if(c.ownerDocument&&docs.indexOf(c.ownerDocument)<0)docs.push(c.ownerDocument);
            }
            for(var j=0;j<docs.length;j++){
              var d=docs[j];
              try{
                if(d.documentElement){setStyleIfDiff(d.documentElement.style,'overflow','hidden');setStyleIfDiff(d.documentElement.style,'background','#000');setStyleIfDiff(d.documentElement.style,'margin','0');}
                if(d.body){setStyleIfDiff(d.body.style,'overflow','hidden');setStyleIfDiff(d.body.style,'background','#000');setStyleIfDiff(d.body.style,'margin','0');}
              }catch(_){}
            }
            isolatedEl=target.el;
            isoDirty=false;
          }
          function tryIsolateTopLevel(){
            if(!isTopLevel)return;
            if(isolatedEl&&isolatedEl.isConnected&&isolatedEl.tagName==='VIDEO'&&!isoDirty)return;
            var t=findBestTarget();
            if(!t)return;
            if(t.kind==='video'){
              var v=t.el;
              if(v.readyState>=2&&(v.videoWidth>0||v.currentTime>0.05)){
                if(isolatedEl!==v||isoDirty)isolateTarget(t);
              }
            }else if(t.kind==='frame'){
              if(isolatedEl!==t.el||isoDirty)isolateTarget(t);
            }
          }

          function walkVideos(root,out,scanShadow){
            if(!root)return;
            try{
              var vids=root.querySelectorAll('video');
              for(var i=0;i<vids.length;i++)out.push(vids[i]);
              var frames=root.querySelectorAll('iframe');
              for(var k=0;k<frames.length;k++){
                try{if(frames[k].contentDocument)walkVideos(frames[k].contentDocument,out,scanShadow);}catch(_){}
              }
              if(scanShadow&&out.length===0){
                var all=root.querySelectorAll('*');
                for(var j=0;j<all.length;j++){
                  if(all[j].shadowRoot)walkVideos(all[j].shadowRoot,out,true);
                }
              }
            }catch(_){}
          }

          function ensureAudioAndPlay(v){
            if(!v||userPaused)return;
            try{
              if(v.muted)v.muted=false;
              if(v.volume<0.99)v.volume=1.0;
              if(v.paused&&v.readyState>=2){
                var p=v.play();
                if(p&&p.catch)p.catch(function(){});
              }
            }catch(_){}
          }
          function stopWatchers(){
            if(settled)return;
            settled=true;
            try{if(obs){obs.disconnect();obs=null;}}catch(_){}
            try{if(timer){clearInterval(timer);timer=null;}}catch(_){}
          }
          function report(v){
            if(!v)return;
            var w=v.videoWidth||0,h=v.videoHeight||0;
            if(!sentPlaying&&v.readyState>=2&&!v.paused&&!v.ended&&(v.currentTime>0.05||w>0)){
              sentPlaying=true;playingAt=Date.now();lastW=w;lastH=h;
              tryIsolateTopLevel();
              emitMsg({event:'playing',w:w,h:h});
              setTimeout(syncQualities,300);
              setTimeout(function(){isoDirty=true;tryIsolateTopLevel();syncQualities();},1500);
              setTimeout(function(){syncQualities();if(!isTopLevel||(isolatedEl&&isolatedEl.isConnected))stopWatchers();},2800);
            }else if(w>0&&h>0&&(w!==lastW||h!==lastH)){
              lastW=w;lastH=h;
              emitMsg({event:'size',w:w,h:h});
              syncQualities();
            }
          }
          function bindVideo(v){
            if(!v||v.__iqtvBound)return;
            v.__iqtvBound=true;
            v.controls=false;
            v.setAttribute('playsinline','');
            ensureAudioAndPlay(v);
            var onEvt=function(){ensureAudioAndPlay(v);report(v);if(!settled){tryIsolateTopLevel();syncQualities();}};
            v.addEventListener('loadedmetadata',onEvt);
            v.addEventListener('loadeddata',onEvt);
            v.addEventListener('canplay',onEvt);
            v.addEventListener('playing',onEvt);
            v.addEventListener('resize',function(){report(v);});
            v.addEventListener('timeupdate',function(){
              if(!sentPlaying){
                if(Date.now()-startAt<15000)ensureAudioAndPlay(v);
                report(v);
              }else if(playingAt>0&&Date.now()-playingAt<3000&&v.muted&&!userPaused){
                ensureAudioAndPlay(v);
              }
            });
            v.addEventListener('volumechange',function(){
              if(!userPaused&&Date.now()-startAt<15000&&(v.muted||v.volume<0.5)){
                setTimeout(function(){ensureAudioAndPlay(v);},50);
              }
            });
            if(isTopLevel&&typeof v.requestVideoFrameCallback==='function'){
              try{v.requestVideoFrameCallback(onEvt);}catch(_){}
            }
          }
          function scan(){
            if(settled)return;
            var vids=[];
            walkVideos(document,vids,false);
            if(vids.length===0)walkVideos(document,vids,true);
            for(var i=0;i<vids.length;i++){
              bindVideo(vids[i]);
              if(!sentPlaying||Date.now()-playingAt<2500)ensureAudioAndPlay(vids[i]);
              report(vids[i]);
            }
            tryIsolateTopLevel();
            syncQualities();
            if(sentPlaying&&playingAt>0&&Date.now()-playingAt>2600&&(!isTopLevel||(isolatedEl&&isolatedEl.isConnected))){
              stopWatchers();
            }
          }
          if(isTopLevel){
            try{
              var obsStarted=false;
              function startObs(){
                if(obsStarted||settled||!window.MutationObserver||!document.documentElement)return;
                obsStarted=true;
                obs=new MutationObserver(function(muts){
                  if(settled||Date.now()-startAt>30000){try{if(obs){obs.disconnect();obs=null;}}catch(_){}return;}
                  if(!isolatedEl||!isolatedEl.isConnected){isoDirty=true;return;}
                  for(var i=0;i<muts.length;i++){
                    var m=muts[i];
                    if(m.target===document.body&&m.addedNodes&&m.addedNodes.length>0){isoDirty=true;break;}
                  }
                });
                obs.observe(document.documentElement,{childList:true,subtree:true});
              }
              if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',startObs);
              else startObs();
            }catch(_){}
          }
          window.__iqtvApplyQuality=function(qid){
            autoHighestApplied=true;
            applyQuality(qid);
            setTimeout(syncQualities,400);
            setTimeout(syncQualities,1500);
          };
          window.addEventListener('message',function(e){
            try{
              var d=e&&e.data;
              if(!d)return;
              if(d.__iqtvCmd==='togglePause'){
                var vids=[];walkVideos(document,vids,false);if(vids.length===0)walkVideos(document,vids,true);
                var v=vids[0];
                if(!v)return;
                if(v.paused){userPaused=false;v.muted=false;v.play().catch(function(){});}
                else{userPaused=true;v.pause();}
              }else if(d.__iqtvCmd==='setQuality'&&typeof d.id==='string'){
                window.__iqtvApplyQuality(d.id);
              }
            }catch(_){}
          });
          var timer=setInterval(function(){
            scan();
            if(Date.now()-startAt>30000)stopWatchers();
          },650);
          if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',scan);
          else scan();
        })();
        </script>
        """.trimIndent()
    }

    /**
     * 顶层直连网页（`LoadKind.DIRECT`）全屏隔离与媒体探测脚本（吸收 FongMi `BrowserScripts` 隔离思想）：
     * 1. 递归穿透 Shadow DOM 与同源 `<iframe>`，优先选中正在解码的最大 `<video>` 或播放器 `<iframe>`；
     * 2. 视频进入首帧后通过祖先链隔离（`isolateTarget`）隐藏所有兄弟导航栏、侧边栏与 Cookie 横幅并重置
     *    `transform`/`filter`/`overflow`，将画面干净铺满 `100vw×100vh`（未起播时不提前藏页，保留版权提示可读）；
     * 3. 通过 `MutationObserver` 实时捕获 Vue/React SPA 异步挂载的播放器；
     * 4. 若 `<head>` 桥接因重定向或严格 CSP 未注入，兜底接管 JWPlayer / Video.js / HLS.js / Bitmovin DOM 清晰度。
     */
    fun buildDirectTvVideoHelperJs(sessionToken: Long, preferHighestQuality: Boolean = true): String {
        val prefFlag = if (preferHighestQuality) "true" else "false"
        return """
        (function(){
          var tok = $sessionToken;
          if (window.__iqtvFrameHooked || window.__iqtvTvHooked === tok) return;
          window.__iqtvTvHooked = tok;
          var preferHighest = $prefFlag, autoApplied = false, selId = preferHighest ? '' : 'auto', lastQ = '';
          var isolatedEl = null, startAt = Date.now(), playingAt = 0, dirty = true, obs = null, timer = null, settled = false;
          var SKIP_TAGS = {HEAD:1,SCRIPT:1,STYLE:1,LINK:1,META:1,TITLE:1,NOSCRIPT:1};

          function visibleArea(el) {
            if (!el || !el.isConnected) return -1;
            try {
              var rect = el.getBoundingClientRect();
              var win = el.ownerDocument && el.ownerDocument.defaultView || window;
              var st = win.getComputedStyle(el);
              if (st.display === 'none' || st.visibility === 'hidden' || Number(st.opacity || 1) === 0) return -1;
              var w = Math.max(0, Math.min(rect.right, win.innerWidth) - Math.max(rect.left, 0));
              var h = Math.max(0, Math.min(rect.bottom, win.innerHeight) - Math.max(rect.top, 0));
              return (w > 0 && h > 0) ? (w * h) : -1;
            } catch (e) { return -1; }
          }

          function shadowHosts(el) {
            var hosts = [];
            var root = el && el.getRootNode ? el.getRootNode() : null;
            while (root && root.host) {
              hosts.unshift(root.host);
              root = root.host.getRootNode ? root.host.getRootNode() : null;
            }
            return hosts;
          }

          function walkRoots(root, visitor, scanShadow) {
            if (!root) return;
            visitor(root);
            if (!scanShadow) return;
            try {
              var all = root.querySelectorAll('*');
              for (var i = 0; i < all.length; i++) {
                if (all[i].shadowRoot) walkRoots(all[i].shadowRoot, visitor, true);
              }
            } catch (e) {}
          }

          function frameScore(frame, area) {
            try {
              var rect = frame.getBoundingClientRect();
              var ratio = rect.height > 0 ? rect.width / rect.height : 0;
              var win = frame.ownerDocument && frame.ownerDocument.defaultView || window;
              var vp = Math.max(1, (win.innerWidth || 960) * (win.innerHeight || 540));
              var srcBase = String(frame.src || '').split('?')[0].split('#')[0];
              var meta = ((frame.id || '') + ' ' + (frame.className || '') + ' ' + (frame.title || '') + ' ' + (frame.name || '') + ' ' + srcBase).toLowerCase();
              if (/$NON_VIDEO_FRAME_EXCLUDE_PATTERN/.test(meta)) return -1;
              var allowAttr = String(frame.allow || '').toLowerCase();
              var signaled = !!frame.allowFullscreen || /\b(autoplay|fullscreen)\b/.test(allowAttr) || /$VIDEO_FRAME_SIGNAL_PATTERN/.test(meta);
              var plausible = ratio >= 0.75 && ratio <= 2.6;
              var substantial = area >= vp * 0.42;
              var largeEnough = area >= vp * 0.08;
              if (!plausible || !largeEnough || (!signaled && !substantial)) return -1;
              return area + (signaled ? vp : 0);
            } catch (e) { return -1; }
          }

          function findTarget() {
            var bestVid = null, bestVidScore = -1, hiddenVid = null;
            var bestFrame = null, bestFrameScore = -1;
            function inspectDoc(doc, containers, scanShadow) {
              if (!doc || !doc.documentElement) return;
              walkRoots(doc, function(root) {
                var vids = root.querySelectorAll('video');
                for (var i = 0; i < vids.length; i++) {
                  var v = vids[i];
                  var anc = containers.concat(shadowHosts(v));
                  var entry = {kind: 'video', el: v, containers: anc.concat([v])};
                  if (!hiddenVid) hiddenVid = entry;
                  var area = visibleArea(v);
                  var mediaPixels = (v.videoWidth || 0) * (v.videoHeight || 0);
                  var playingBonus = (v.readyState >= 2 && !v.paused && !v.ended) ? 100000000 : 0;
                  var score = playingBonus + (mediaPixels > 0 ? mediaPixels : Math.max(0, area));
                  if (area > 0 || mediaPixels > 0) {
                    if (score > bestVidScore) { bestVid = entry; bestVidScore = score; }
                  }
                }
                var frames = root.querySelectorAll('iframe');
                for (var j = 0; j < frames.length; j++) {
                  var f = frames[j];
                  var fanc = containers.concat(shadowHosts(f));
                  var fcont = fanc.concat([f]);
                  var childDoc = null;
                  try { childDoc = f.contentDocument; } catch (e) {}
                  if (childDoc && childDoc.documentElement) inspectDoc(childDoc, fcont, scanShadow);
                  var fa = visibleArea(f);
                  if (fa > 0) {
                    var fs = frameScore(f, fa);
                    if (fs > bestFrameScore) {
                      bestFrame = {kind: 'frame', el: f, containers: fcont};
                      bestFrameScore = fs;
                    }
                  }
                }
              }, scanShadow);
            }
            inspectDoc(document, [], false);
            if (!bestVid && !bestFrame) inspectDoc(document, [], true);
            return bestVid || bestFrame || hiddenVid;
          }

          function setStyleIfDiff(s, prop, val) {
            if (s.getPropertyValue(prop) !== val) s.setProperty(prop, val, 'important');
          }

          function isolateChain(el) {
            var cur = el;
            while (cur) {
              try {
                setStyleIfDiff(cur.style, 'visibility', 'visible');
                setStyleIfDiff(cur.style, 'opacity', '1');
                if (cur !== el && cur.tagName !== 'HTML' && cur.tagName !== 'BODY') {
                  setStyleIfDiff(cur.style, 'transform', 'none');
                  setStyleIfDiff(cur.style, 'filter', 'none');
                  setStyleIfDiff(cur.style, 'clip-path', 'none');
                  setStyleIfDiff(cur.style, 'overflow', 'visible');
                }
                var parent = cur.parentElement;
                if (parent) {
                  var kids = parent.children;
                  for (var i = 0; i < kids.length; i++) {
                    var sib = kids[i];
                    if (sib === cur || SKIP_TAGS[sib.tagName]) continue;
                    if (sib.style.getPropertyValue('visibility') !== 'hidden') {
                      sib.style.setProperty('visibility', 'hidden', 'important');
                      sib.style.setProperty('opacity', '0', 'important');
                      sib.style.setProperty('pointer-events', 'none', 'important');
                      sib.style.setProperty('animation', 'none', 'important');
                      sib.style.setProperty('transition', 'none', 'important');
                    }
                  }
                  cur = parent;
                } else {
                  var rn = cur.getRootNode ? cur.getRootNode() : null;
                  cur = (rn && rn.host) ? rn.host : null;
                }
              } catch (e) { break; }
            }
          }

          function fillViewport(el, isVideo) {
            var s = el.style;
            if (s.getPropertyValue('position') === 'fixed' && s.getPropertyValue('width') === '100vw' && s.getPropertyValue('height') === '100vh' && s.getPropertyValue('z-index') === '2147483647') return;
            s.setProperty('position', 'fixed', 'important');
            s.setProperty('inset', '0', 'important');
            s.setProperty('top', '0', 'important');
            s.setProperty('left', '0', 'important');
            s.setProperty('width', '100vw', 'important');
            s.setProperty('height', '100vh', 'important');
            s.setProperty('max-width', 'none', 'important');
            s.setProperty('max-height', 'none', 'important');
            s.setProperty('margin', '0', 'important');
            s.setProperty('padding', '0', 'important');
            s.setProperty('border', '0', 'important');
            s.setProperty('transform', 'none', 'important');
            s.setProperty('z-index', '2147483647', 'important');
            s.setProperty('background', '#000', 'important');
            if (isVideo) {
              s.setProperty('display', 'block', 'important');
              s.setProperty('object-fit', 'contain', 'important');
            }
          }

          function isolateTarget(target) {
            if (!target || !target.el || !target.el.isConnected) return;
            var docs = [];
            for (var i = 0; i < target.containers.length; i++) {
              var c = target.containers[i];
              if (!c || !c.isConnected) continue;
              isolateChain(c);
              fillViewport(c, target.kind === 'video' && c === target.el);
              if (c.ownerDocument && docs.indexOf(c.ownerDocument) < 0) docs.push(c.ownerDocument);
            }
            for (var j = 0; j < docs.length; j++) {
              var d = docs[j];
              try {
                if (d.documentElement) {
                  d.documentElement.style.setProperty('overflow', 'hidden', 'important');
                  d.documentElement.style.setProperty('background', '#000', 'important');
                  d.documentElement.style.setProperty('margin', '0', 'important');
                }
                if (d.body) {
                  d.body.style.setProperty('overflow', 'hidden', 'important');
                  d.body.style.setProperty('background', '#000', 'important');
                  d.body.style.setProperty('margin', '0', 'important');
                }
              } catch (e) {}
            }
            isolatedEl = target.el;
          }

          function notify(v) {
            try {
              if (!v || !window.IQTVWebBridge) return;
              var w = v.videoWidth || 0;
              var h = v.videoHeight || 0;
              if (v.readyState >= 2 && !v.paused && !v.ended && (w > 0 || v.currentTime > 0.05)) {
                window.IQTVWebBridge.onVideoPlaying(tok, w, h);
              } else if (w > 0 && h > 0) {
                window.IQTVWebBridge.onVideoSize(tok, w, h);
              }
            } catch (e) {}
          }

          function syncDirectQualities() {
            if (window.__iqtvFrameHooked || !window.IQTVWebBridge) return;
            var st = null;
            try {
              if (typeof window.jwplayer === 'function') {
                var jw = window.jwplayer();
                if (jw && typeof jw.getQualityLevels === 'function') {
                  var lvls = jw.getQualityLevels() || [], items = [];
                  for (var i = 0; i < lvls.length; i++) {
                    var lv = lvls[i];
                    if (!lv || String(lv.label || '').toLowerCase() === 'auto') continue;
                    items.push({id: String(i), w: lv.width | 0, h: lv.height | 0, b: lv.bitrate | 0, l: String(lv.label || '')});
                  }
                  if (items.length > 0) {
                    var ci = typeof jw.getCurrentQuality === 'function' ? jw.getCurrentQuality() : 0;
                    st = {provider: 'jwplayer', items: items, activeId: ci > 0 ? String(ci) : ''};
                  }
                }
              }
            } catch (e) {}
            if (!st) {
              try {
                var vjsEl = document.querySelector('.video-js');
                var vp = (vjsEl && vjsEl.player) || (typeof window.videojs === 'function' && window.videojs.getAllPlayers && window.videojs.getAllPlayers()[0]);
                if (vp && typeof vp.qualityLevels === 'function') {
                  var ql = vp.qualityLevels();
                  if (ql && ql.length > 0) {
                    var items = [], actId = '';
                    for (var i = 0; i < ql.length; i++) {
                      var l = ql[i];
                      if (!l) continue;
                      var lid = String(l.id || i);
                      items.push({id: lid, w: l.width | 0, h: l.height | 0, b: l.bitrate | 0, l: l.height ? (l.height + 'p') : lid});
                      if (ql.selectedIndex === i) actId = lid;
                    }
                    if (items.length > 0) st = {provider: 'videojs', items: items, activeId: actId};
                  }
                }
              } catch (e) {}
            }
            if (!st) {
              try {
                var hls = window.hls || window.hlsPlayer;
                if (hls && hls.levels && hls.levels.length > 0) {
                  var items = [];
                  for (var i = 0; i < hls.levels.length; i++) {
                    var lv = hls.levels[i];
                    items.push({id: String(i), w: lv.width | 0, h: lv.height | 0, b: lv.bitrate | 0, l: lv.height ? (lv.height + 'p') : String(i)});
                  }
                  st = {provider: 'hlsjs', items: items, activeId: hls.currentLevel >= 0 ? String(hls.currentLevel) : ''};
                }
              } catch (e) {}
            }
            if (!st) {
              try {
                var sel = document.querySelector('select.bmpui-ui-videoqualityselectbox');
                if (sel && sel.options && sel.options.length > 1) {
                  var items = [];
                  for (var i = 0; i < sel.options.length; i++) {
                    var o = sel.options[i];
                    if (!o || o.value === 'auto') continue;
                    items.push({id: String(o.value), w: 0, h: 0, b: 0, l: String(o.textContent || o.label || '')});
                  }
                  if (items.length > 0) st = {provider: 'bitmovin-dom', items: items, activeId: sel.value && sel.value !== 'auto' ? String(sel.value) : ''};
                }
              } catch (e) {}
            }
            if (!st || !st.items || !st.items.length) return;
            if (preferHighest && !autoApplied && st.items.length >= 2) {
              var best = null;
              for (var i = 0; i < st.items.length; i++) {
                var it = st.items[i], h = it.h || 0;
                if (!h && it.l) { var m = it.l.match(/(2160|1440|1080|720|576|540|480|360|288|240)/); if (m) h = parseInt(m[1], 10); }
                var sc = h * 1000000000 + (it.b || 0);
                if (!best || sc > best.sc) best = {it: it, sc: sc};
              }
              if (best) { autoApplied = true; applyDirectQuality(best.it.id); }
            } else if (!selId) { selId = 'auto'; }
            var json = JSON.stringify({provider: st.provider, selectedId: selId || 'auto', activeId: st.activeId || '', items: st.items});
            if (json !== lastQ) { lastQ = json; window.IQTVWebBridge.onVideoQualities(tok, json); }
          }

          function applyDirectQuality(qid) {
            selId = String(qid || 'auto');
            try {
              if (typeof window.jwplayer === 'function') {
                var jw = window.jwplayer();
                if (jw && typeof jw.setCurrentQuality === 'function') { jw.setCurrentQuality(selId === 'auto' ? 0 : parseInt(selId, 10)); return; }
              }
            } catch (e) {}
            try {
              var vjsEl = document.querySelector('.video-js');
              var vp = (vjsEl && vjsEl.player) || (typeof window.videojs === 'function' && window.videojs.getAllPlayers && window.videojs.getAllPlayers()[0]);
              if (vp && typeof vp.qualityLevels === 'function') {
                var ql = vp.qualityLevels();
                for (var i = 0; i < ql.length; i++) {
                  var lid = String(ql[i].id || i);
                  ql[i].enabled = (selId === 'auto') || (lid === selId);
                }
                return;
              }
            } catch (e) {}
            try {
              var hls = window.hls || window.hlsPlayer;
              if (hls && hls.levels) { hls.currentLevel = (selId === 'auto') ? -1 : parseInt(selId, 10); return; }
            } catch (e) {}
            try {
              var sel = document.querySelector('select.bmpui-ui-videoqualityselectbox');
              if (sel) { sel.value = selId; sel.dispatchEvent(new Event('change', {bubbles: true})); }
            } catch (e) {}
          }

          if (!window.__iqtvApplyQuality) {
            window.__iqtvApplyQuality = function(qid) { autoApplied = true; applyDirectQuality(qid); setTimeout(syncDirectQualities, 400); };
          }

          function stopWatchers() {
            if (settled) return;
            settled = true;
            try { if (obs) { obs.disconnect(); obs = null; } } catch (e) {}
            try { if (timer) { clearInterval(timer); timer = null; } } catch (e) {}
          }

          function polish() {
            if (settled) return;
            if (isolatedEl && isolatedEl.isConnected && isolatedEl.tagName === 'VIDEO' && !dirty) {
              syncDirectQualities();
              if (playingAt > 0 && Date.now() - playingAt > 2600) stopWatchers();
              return;
            }
            var target = findTarget();
            if (!target) { syncDirectQualities(); return; }
            if (target.kind === 'video') {
              var v = target.el;
              try {
                v.controls = false;
                v.muted = false;
                v.volume = 1.0;
                if (v.paused && v.readyState >= 1) {
                  var p = v.play();
                  if (p && p.catch) p.catch(function(){});
                }
              } catch (e) {}
              if (!v.__iqtvDirectBound) {
                v.__iqtvDirectBound = true;
                var onReady = function() {
                  if (v.readyState >= 2 && (v.videoWidth > 0 || v.currentTime > 0.05)) {
                    if (!playingAt) playingAt = Date.now();
                    if (isolatedEl !== v || dirty) isolateTarget(target);
                  }
                  notify(v);
                  syncDirectQualities();
                };
                v.addEventListener('playing', onReady);
                v.addEventListener('loadeddata', onReady);
                v.addEventListener('loadedmetadata', onReady);
                v.addEventListener('resize', function(){ notify(v); });
                v.addEventListener('timeupdate', function(){
                  if (!v.__iqtvTicked && v.currentTime > 0.05) {
                    v.__iqtvTicked = true;
                    onReady();
                  }
                });
                if (typeof v.requestVideoFrameCallback === 'function') {
                  try { v.requestVideoFrameCallback(onReady); } catch (e) {}
                }
              }
              if (v.readyState >= 2 && (v.videoWidth > 0 || v.currentTime > 0.05)) {
                if (!playingAt) playingAt = Date.now();
                if (isolatedEl !== v || dirty) isolateTarget(target);
              }
              notify(v);
            } else if (target.kind === 'frame') {
              if (isolatedEl !== target.el || dirty) isolateTarget(target);
            }
            dirty = false;
            syncDirectQualities();
            if (playingAt > 0 && isolatedEl && isolatedEl.isConnected && Date.now() - playingAt > 2600) {
              stopWatchers();
            }
          }

          try {
            if (window.MutationObserver && document.documentElement) {
              obs = new MutationObserver(function(muts) {
                if (settled || Date.now() - startAt > 30000) { try { if (obs) { obs.disconnect(); obs = null; } } catch (e) {} return; }
                if (!isolatedEl || !isolatedEl.isConnected) { dirty = true; return; }
                for (var i = 0; i < muts.length; i++) {
                  if (muts[i].target === document.body && muts[i].addedNodes && muts[i].addedNodes.length > 0) { dirty = true; break; }
                }
              });
              obs.observe(document.documentElement, {childList: true, subtree: true});
            }
          } catch (e) {}

          polish();
          timer = setInterval(function(){
            polish();
            if (Date.now() - startAt > 30000) stopWatchers();
          }, 800);
        })();
        """.trimIndent()
    }
}
