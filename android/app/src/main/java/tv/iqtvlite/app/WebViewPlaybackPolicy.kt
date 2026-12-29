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
        if (!isHttpUrl(request.streamUrl)) return false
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

    /**
     * 决议网页频道的加载方式：
     * - 响应头携带外部 `CSP frame-ancestors` 白名单源时，自动用白名单源作 iframe 封装基底；
     * - 明确禁止外嵌（`X-Frame-Options: DENY/SAMEORIGIN` 或仅 `'self'`/`'none'`）时，直接顶层加载；
     * - 无响应头但属于已知 iframe 播放器参数（如 `player=bitmovin`）时，优先使用频道 `Referer` 源或兜底基底。
     */
    fun resolveLoadPlan(
        targetUrl: String,
        referrer: String? = null,
        cspHeader: String? = null,
        xFrameOptions: String? = null,
    ): LoadPlan {
        val cleanUrl = stripWebViewFragment(targetUrl.trim())
        val refOrigin = originOf(referrer)
        val allowedOrigins = parseFrameAncestorOrigins(cspHeader)
        if (allowedOrigins.isNotEmpty()) {
            val chosen = allowedOrigins.firstOrNull { refOrigin != null && it.equals(refOrigin, ignoreCase = true) }
                ?: allowedOrigins.firstOrNull { it.startsWith("https://") && !it.startsWith("https://www.") }
                ?: allowedOrigins.first()
            return LoadPlan(
                kind = LoadKind.IFRAME_WRAPPER,
                targetUrl = cleanUrl,
                wrapperBaseUrl = "$chosen/",
            )
        }
        val xfo = xFrameOptions?.trim()?.uppercase(Locale.US).orEmpty()
        if (xfo.contains("DENY") || xfo.contains("SAMEORIGIN") || cspForbidsExternalFraming(cspHeader)) {
            return LoadPlan(kind = LoadKind.DIRECT, targetUrl = cleanUrl)
        }
        val playerParam = queryPlayerParam(cleanUrl)
        if (playerParam != null && playerParam in IFRAME_PREFERRING_PLAYERS) {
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
                }catch(_){}
              });
              window.__iqtvTogglePause=function(){
                try{
                  var f=document.querySelector('iframe');
                  if(f&&f.contentWindow)f.contentWindow.postMessage({__iqtvCmd:'togglePause'},'*');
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

    /** 将 TV 电视静音恢复、隐藏网页鼠标控件栏与真实分辨率回报桥接安全注入 HTML `<head>`。 */
    fun injectTvIframeBridge(html: String): String {
        val headMatch = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)
        return if (headMatch != null) {
            val insertAt = headMatch.range.last + 1
            html.substring(0, insertAt) + TV_IFRAME_BRIDGE_SNIPPET + html.substring(insertAt)
        } else {
            TV_IFRAME_BRIDGE_SNIPPET + html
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

    /**
     * WebView 保留系统真实 Chromium UA（网页播放器依赖浏览器特性嗅探），
     * 仅当频道显式指定了浏览器型 UA（如 `Mozilla/5.0...`）时才覆盖，忽略默认 `VLC/...` 等原生播放器 UA。
     */
    fun resolveWebUserAgent(channelUa: String?): String? {
        val trimmed = channelUa?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.US)
        if (lower.startsWith("vlc/") || lower.startsWith("aptvplayer") || lower.startsWith("exoplayer") || lower == "aliplayer") {
            return null
        }
        return trimmed
    }

    /**
     * 注入到嵌入播放器文档头部的轻量 TV 呈现桥接：
     * 1. 隐藏面向鼠标交互的网页播放控件栏与英文加载字样，只保留纯净电视画面；
     * 2. 自动解除网页播放器默认静音（TV 无鼠标点击取消静音按钮），确保电视 HDMI 正常出声；
     * 3. 监听真实 `<video>` 帧起播与分辨率变更并通过 `postMessage` 回报给 IQTV Lite 信息卡与诊断中心。
     */
    private val TV_IFRAME_BRIDGE_SNIPPET: String = """
        <style id="iqtv-tv-style">
        html,body{margin:0!important;padding:0!important;background:#000!important;overflow:hidden!important}
        video{background:#000!important;object-fit:contain!important}
        .bmpui-ui-uicontainer,.bmpui-ui-controlbar,.bmpui-ui-titlebar,.bmpui-ui-playbacktoggle-overlay,.bmpui-ui-buffering-overlay,.bmpui-ui-watermark,.vjs-control-bar,.vjs-big-play-button,.jw-controls,.jw-display,.media-control[data-media-control],.plyr__controls,.dplayer-controller,.art-bottom{opacity:0!important;visibility:hidden!important;pointer-events:none!important}
        </style>
        <script id="iqtv-tv-bridge">
        (function(){
          if(window.__iqtvFrameHooked)return;
          window.__iqtvFrameHooked=true;
          var userPaused=false,startAt=Date.now(),sentPlaying=false,lastW=0,lastH=0;
          function emit(ev,w,h){
            try{
              if(window.parent&&window.parent!==window){
                window.parent.postMessage({__iqtv:1,event:ev,w:w|0,h:h|0},'*');
              }else if(window.IQTVWebBridge){
                if(ev==='playing')window.IQTVWebBridge.onVideoPlaying(0,w|0,h|0);
                else if(ev==='size')window.IQTVWebBridge.onVideoSize(0,w|0,h|0);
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
          function report(v){
            if(!v)return;
            var w=v.videoWidth||0,h=v.videoHeight||0;
            if(!sentPlaying&&v.readyState>=2&&!v.paused&&!v.ended&&(v.currentTime>0.05||w>0)){
              sentPlaying=true;lastW=w;lastH=h;
              emit('playing',w,h);
            }else if(w>0&&h>0&&(w!==lastW||h!==lastH)){
              lastW=w;lastH=h;
              emit('size',w,h);
            }
          }
          function bindVideo(v){
            if(!v||v.__iqtvBound)return;
            v.__iqtvBound=true;
            v.controls=false;
            v.setAttribute('playsinline','');
            ensureAudioAndPlay(v);
            var onEvt=function(){ensureAudioAndPlay(v);report(v);};
            v.addEventListener('loadedmetadata',onEvt);
            v.addEventListener('loadeddata',onEvt);
            v.addEventListener('canplay',onEvt);
            v.addEventListener('playing',onEvt);
            v.addEventListener('resize',function(){report(v);});
            v.addEventListener('timeupdate',function(){
              if(Date.now()-startAt<15000)ensureAudioAndPlay(v);
              report(v);
            });
            v.addEventListener('volumechange',function(){
              if(!userPaused&&Date.now()-startAt<15000&&(v.muted||v.volume<0.5)){
                setTimeout(function(){ensureAudioAndPlay(v);},50);
              }
            });
          }
          function scan(){
            var vids=document.querySelectorAll('video');
            for(var i=0;i<vids.length;i++){
              bindVideo(vids[i]);
              if(Date.now()-startAt<15000)ensureAudioAndPlay(vids[i]);
              report(vids[i]);
            }
          }
          window.addEventListener('message',function(e){
            try{
              if(e&&e.data&&e.data.__iqtvCmd==='togglePause'){
                var v=document.querySelector('video');
                if(!v)return;
                if(v.paused){userPaused=false;v.muted=false;v.play().catch(function(){});}
                else{userPaused=true;v.pause();}
              }
            }catch(_){}
          });
          var timer=setInterval(function(){
            scan();
            if(Date.now()-startAt>25000)clearInterval(timer);
          },400);
          if(document.readyState==='loading')document.addEventListener('DOMContentLoaded',scan);
          else scan();
        })();
        </script>
    """.trimIndent()

    /**
     * 仅在顶层直接加载普通网页（`LoadKind.DIRECT`）时注入的轻量只读观察与全屏播放脚本：
     * - 监听页面内最大 `<video>` 元素的 `playing`/`loadedmetadata`/`resize`，回报真实分辨率；
     * - 尝试解除静音并自动播放；若视频被网页栏位包裹，轻量拉伸至全视口铺满电视屏幕。
     */
    fun buildDirectTvVideoHelperJs(sessionToken: Long): String = """
        (function(){
          var tok = $sessionToken;
          if (window.__iqtvTvHooked === tok) return;
          window.__iqtvTvHooked = tok;
          function pickVideo() {
            var vids = Array.prototype.slice.call(document.querySelectorAll('video'));
            if (!vids.length) return null;
            vids.sort(function(a,b){
              var aa = (a.videoWidth * a.videoHeight) || (a.clientWidth * a.clientHeight);
              var bb = (b.videoWidth * b.videoHeight) || (b.clientWidth * b.clientHeight);
              return bb - aa;
            });
            return vids[0];
          }
          function notify(v) {
            try {
              if (!v || !window.IQTVWebBridge) return;
              var w = v.videoWidth || 0;
              var h = v.videoHeight || 0;
              if (v.readyState >= 2 && !v.paused && !v.ended) {
                window.IQTVWebBridge.onVideoPlaying(tok, w, h);
              } else if (w > 0 && h > 0) {
                window.IQTVWebBridge.onVideoSize(tok, w, h);
              }
            } catch (e) {}
          }
          function polish() {
            var v = pickVideo();
            if (!v) return;
            try {
              v.muted = false;
              v.volume = 1.0;
              if (v.paused) {
                var p = v.play();
                if (p && p.catch) p.catch(function(){});
              }
            } catch (e) {}
            try {
              var rect = v.getBoundingClientRect();
              var vw = window.innerWidth || 1280;
              var vh = window.innerHeight || 720;
              if (rect.width > 0 && rect.height > 0 && (rect.width < vw * 0.85 || rect.height < vh * 0.85)) {
                v.style.position = 'fixed';
                v.style.top = '0';
                v.style.left = '0';
                v.style.width = '100vw';
                v.style.height = '100vh';
                v.style.zIndex = '2147483647';
                v.style.background = '#000';
                v.style.objectFit = 'contain';
                if (document.documentElement) document.documentElement.style.overflow = 'hidden';
                if (document.body) document.body.style.overflow = 'hidden';
              }
            } catch (e) {}
            if (!v.__iqtvBound) {
              v.__iqtvBound = true;
              v.addEventListener('playing', function(){ notify(v); });
              v.addEventListener('loadedmetadata', function(){ notify(v); });
              v.addEventListener('resize', function(){ notify(v); });
              v.addEventListener('timeupdate', function(){
                if (!v.__iqtvTicked && v.currentTime > 0.1) {
                  v.__iqtvTicked = true;
                  notify(v);
                }
              });
            }
            notify(v);
          }
          polish();
          var tries = 0;
          var timer = setInterval(function(){
            polish();
            if (++tries >= 12) clearInterval(timer);
          }, 1000);
        })();
    """.trimIndent()
}
