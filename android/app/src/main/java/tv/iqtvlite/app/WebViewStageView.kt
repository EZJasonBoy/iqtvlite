package tv.iqtvlite.app

import android.annotation.SuppressLint
import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.ConsoleMessage
import android.webkit.CookieManager
import android.webkit.JavascriptInterface
import android.webkit.JsPromptResult
import android.webkit.JsResult
import android.webkit.PermissionRequest
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayInputStream
import java.util.concurrent.TimeUnit

/**
 * 原生懒加载 WebView 播放舞台，无缝嵌入 `PlayerActivity.rootLayout`：
 *
 * - Z-order：位于 `PlayerView`(SurfaceView) 之上，严格位于 `PlaybackErrorStageView` / `pipContainer` /
 *   `NativeChannelDrawerView` / `ComposeView` 之下，所有选台抽屉、底部信息卡、设置与弹窗自然叠在上方；
 * - 零冷启开销：未播放网页频道时绝不实例化 `WebView`，切回常规 Media3 频道 90 秒后自动销毁回收 Chromium 内存；
 * - 遥控器焦点完全隔离：`isFocusable = false` + `FOCUS_BLOCK_DESCENDANTS` + `dispatchKeyEvent = false`，
 *   绝不抢夺 Android TV D-pad / OK / 返回键焦点；
 * - 进程防崩：处理 `onRenderProcessGone` 与缺省 WebView 包异常，绝不因 Chromium 渲染进程崩溃拖垮主 App。
 */
class WebViewStageView(context: Context) : FrameLayout(context) {

    interface Callbacks {
        fun onReady(sessionToken: Long, ttffMs: Long, width: Int, height: Int)
        fun onVideoSize(sessionToken: Long, width: Int, height: Int)
        fun onVideoQualities(sessionToken: Long, snapshot: WebQualitySnapshot) {}
        fun onError(sessionToken: Long, errorCode: String, httpStatus: Int?, detail: String)
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private val probeScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var webView: WebView? = null
    private var defaultUserAgent: String = ""
    private var customFullscreenView: View? = null
    private var customFullscreenCallback: WebChromeClient.CustomViewCallback? = null

    private var activeSessionToken: Long = 0L
    private var activeTargetUrl: String = ""
    private var activeTargetHost: String? = null
    private var activeLoadKind: WebViewPlaybackPolicy.LoadKind = WebViewPlaybackPolicy.LoadKind.DIRECT
    private var activeStartedAtMs: Long = 0L
    private var activeReadyFired: Boolean = false
    private var activeMediaTrafficSeen: Boolean = false
    private var activeBridgeInjected: Boolean = false
    private var activePreferHighestQuality: Boolean = true
    private var activePaused: Boolean = false
    private var activeCallbacks: Callbacks? = null
    private val blackPosterBitmap: Bitmap by lazy {
        Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.BLACK) }
    }
    private val idleDestroyDelayMs: Long by lazy {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val totalRamBytes = if (am != null) {
            runCatching {
                ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }.totalMem
            }.getOrDefault(0L)
        } else {
            0L
        }
        val isLowRam = am?.isLowRamDevice == true
        WebViewPlaybackPolicy.idleDestroyDelayMs(totalRamBytes, isLowRam)
    }

    private var probeJob: Job? = null
    private var startupTimeoutRunnable: Runnable? = null
    private var pageSettleRunnable: Runnable? = null
    private var idleDestroyRunnable: Runnable? = null

    private val probeClient by lazy {
        NetUtil.okHttpClient.newBuilder()
            .callTimeout(HEADER_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .connectTimeout(HEADER_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(HEADER_PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    init {
        setBackgroundColor(Color.BLACK)
        visibility = GONE
        isFocusable = false
        isFocusableInTouchMode = false
        isClickable = false
        isLongClickable = false
        descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        contentDescription = "webview_playback_stage"
    }

    override fun dispatchKeyEvent(event: KeyEvent?): Boolean = false

    val isActive: Boolean
        get() = activeSessionToken != 0L && visibility == VISIBLE

    val isPlayingReady: Boolean
        get() = isActive && activeReadyFired && !activePaused

    fun load(
        sessionToken: Long,
        request: MediaPlaybackRequest,
        endpoint: StreamEndpoint,
        preferHighestQuality: Boolean = true,
        callbacks: Callbacks,
    ) {
        cancelTimersAndProbe()
        activeSessionToken = sessionToken
        activeCallbacks = callbacks
        activeStartedAtMs = SystemClock.elapsedRealtime()
        activeReadyFired = false
        activeMediaTrafficSeen = false
        activeBridgeInjected = false
        activePreferHighestQuality = preferHighestQuality
        activePaused = false

        val cleanTargetUrl = WebViewPlaybackPolicy.normalizeTargetUrl(request.streamUrl)
        activeTargetUrl = cleanTargetUrl
        activeTargetHost = WebViewPlaybackPolicy.hostOf(cleanTargetUrl)

        val wv = ensureWebView()
        if (wv == null) {
            activeSessionToken = 0L
            visibility = GONE
            callbacks.onError(
                sessionToken,
                "WEBVIEW_UNAVAILABLE",
                null,
                "Android System WebView is unavailable on this device",
            )
            return
        }

        if (visibility != VISIBLE) visibility = VISIBLE
        applyRendererPriority(wv, active = true)
        wv.onResume()

        val cachedProbe = WebViewPlaybackPolicy.getHtmlProbe(endpoint)
        val cachedHost = WebViewPlaybackPolicy.cachedHostHeaders(cleanTargetUrl)
        if (cachedProbe != null || cachedHost != null) {
            val csp = cachedProbe?.cspHeader ?: cachedHost?.first
            val xfo = cachedProbe?.xFrameOptions ?: cachedHost?.second
            val plan = WebViewPlaybackPolicy.resolveLoadPlan(
                targetUrl = cleanTargetUrl,
                referrer = request.channel.referrer,
                cspHeader = csp,
                xFrameOptions = xfo,
            )
            applyLoadPlan(sessionToken, wv, plan, request, endpoint)
            return
        }

        // First tune to a new web host: probe headers once (HEAD/0-byte GET, cached 30 min per host).
        probeJob = probeScope.launch {
            val headers = probeHostHeaders(cleanTargetUrl, endpoint)
            if (headers != null) {
                WebViewPlaybackPolicy.rememberHostHeaders(cleanTargetUrl, headers.first, headers.second)
            }
            val plan = WebViewPlaybackPolicy.resolveLoadPlan(
                targetUrl = cleanTargetUrl,
                referrer = request.channel.referrer,
                cspHeader = headers?.first,
                xFrameOptions = headers?.second,
            )
            withContext(Dispatchers.Main) {
                if (activeSessionToken != sessionToken) return@withContext
                val currentWv = webView ?: return@withContext
                applyLoadPlan(sessionToken, currentWv, plan, request, endpoint)
            }
        }
    }

    fun stopAndHide(scheduleIdleDestroy: Boolean = true) {
        cancelTimersAndProbe()
        activeSessionToken = 0L
        activeCallbacks = null
        activeReadyFired = false
        activeMediaTrafficSeen = false
        activeBridgeInjected = false
        activePaused = false
        exitCustomFullscreen()
        webView?.let { wv ->
            runCatching { wv.stopLoading() }
            runCatching { wv.loadUrl("about:blank") }
            runCatching { wv.onPause() }
            applyRendererPriority(wv, active = false)
        }
        if (visibility != GONE) visibility = GONE
        if (scheduleIdleDestroy && webView != null) {
            val r = Runnable { destroyWebViewInstance() }
            idleDestroyRunnable = r
            mainHandler.postDelayed(r, idleDestroyDelayMs)
        }
    }

    /**
     * 响应系统低内存回调（`Activity.onTrimMemory` / `onLowMemory`）：
     * 仅在 WebView 已隐藏/空闲时立即销毁回收 Chromium 实例，绝不打断前台正在播放的网页频道。
     */
    fun onMemoryPressure(trimLevel: Int) {
        if (webView == null || isActive) return
        if (WebViewPlaybackPolicy.shouldDestroyIdleWebViewOnTrim(trimLevel)) {
            Log.i(TAG, "Trim memory level=$trimLevel: destroying idle WebView immediately")
            destroyWebViewInstance()
        }
    }

    fun togglePlayPause(): Boolean {
        val wv = webView ?: return false
        if (!isActive) return false
        activePaused = !activePaused
        if (activeLoadKind == WebViewPlaybackPolicy.LoadKind.DIRECT) {
            val js = if (activePaused) {
                "document.querySelectorAll('video').forEach(function(v){v.pause();});"
            } else {
                "document.querySelectorAll('video').forEach(function(v){v.muted=false;var p=v.play();if(p&&p.catch)p.catch(function(){});});"
            }
            runCatching { wv.evaluateJavascript(js, null) }
        } else if (activeBridgeInjected) {
            runCatching { wv.evaluateJavascript("if(window.__iqtvTogglePause)window.__iqtvTogglePause();", null) }
        } else {
            if (activePaused) runCatching { wv.onPause() } else runCatching { wv.onResume() }
        }
        return true
    }

    fun selectVideoQuality(qualityId: String): Boolean {
        val wv = webView ?: return false
        if (!isActive) return false
        val safeId = qualityId
            .replace("\\", "\\\\")
            .replace("'", "\\'")
            .replace("\n", "")
            .replace("\r", "")
        val js = if (activeLoadKind == WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER) {
            "if(window.__iqtvSetQuality)window.__iqtvSetQuality('$safeId');"
        } else {
            "if(window.__iqtvApplyQuality)window.__iqtvApplyQuality('$safeId');"
        }
        Log.i(TAG, "selectVideoQuality session=$activeSessionToken id=$qualityId")
        PlaybackDiagCenter.recordEvent("WEB_QUALITY", "select=$qualityId")
        runCatching { wv.evaluateJavascript(js, null) }
        return true
    }

    fun release() {
        cancelTimersAndProbe()
        activeSessionToken = 0L
        activeCallbacks = null
        activeReadyFired = false
        activeMediaTrafficSeen = false
        activeBridgeInjected = false
        activePaused = false
        exitCustomFullscreen()
        destroyWebViewInstance()
        if (visibility != GONE) visibility = GONE
    }

    override fun onDetachedFromWindow() {
        release()
        probeScope.cancel()
        super.onDetachedFromWindow()
    }

    private fun applyLoadPlan(
        sessionToken: Long,
        wv: WebView,
        plan: WebViewPlaybackPolicy.LoadPlan,
        request: MediaPlaybackRequest,
        endpoint: StreamEndpoint,
    ) {
        if (activeSessionToken != sessionToken) return
        activeLoadKind = plan.kind
        activeTargetUrl = plan.targetUrl
        activeTargetHost = WebViewPlaybackPolicy.hostOf(plan.targetUrl)

        val resolvedUa = WebViewPlaybackPolicy.resolveWebUserAgent(request.channel.userAgent, defaultUserAgent)
            ?: defaultUserAgent
        wv.settings.userAgentString = resolvedUa

        PlaybackDiagCenter.onWebTune(
            title = request.channel.title,
            url = plan.targetUrl,
            mode = if (plan.kind == WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER) "iframe" else "direct",
        )
        Log.i(TAG, "load session=$sessionToken kind=${plan.kind} base=${plan.wrapperBaseUrl ?: "-"} urlLen=${plan.targetUrl.length}")

        armStartupTimeout(sessionToken)
        exitCustomFullscreen()
        runCatching { wv.stopLoading() }

        when (plan.kind) {
            WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER -> {
                val base = plan.wrapperBaseUrl ?: "https://localhost/"
                val html = WebViewPlaybackPolicy.buildIframeWrapperHtml(plan.targetUrl, sessionToken)
                wv.loadDataWithBaseURL(base, html, "text/html", "utf-8", null)
            }
            WebViewPlaybackPolicy.LoadKind.DIRECT -> {
                val extraHeaders = buildMap {
                    for ((k, v) in endpoint.headers) {
                        if (k.equals("User-Agent", ignoreCase = true)) continue
                        put(k, v)
                    }
                }
                if (extraHeaders.isEmpty()) {
                    wv.loadUrl(plan.targetUrl)
                } else {
                    wv.loadUrl(plan.targetUrl, extraHeaders)
                }
            }
        }
    }

    private fun probeHostHeaders(url: String, endpoint: StreamEndpoint): Pair<String?, String?>? {
        val ua = WebViewPlaybackPolicy.resolveWebUserAgent(endpoint.headers["User-Agent"], defaultUserAgent.ifBlank { null })
            ?: WebViewPlaybackPolicy.buildDesktopUserAgent(defaultUserAgent.ifBlank { null })
        val headReq = runCatching {
            okhttp3.Request.Builder()
                .url(url)
                .head()
                .header("User-Agent", ua)
                .apply {
                    endpoint.headers["Referer"]?.let { header("Referer", it) }
                }
                .build()
        }.getOrNull() ?: return null

        val headResult = runCatching {
            probeClient.newCall(headReq).execute().use { resp ->
                if (resp.code in 200..399) {
                    resp.header("Content-Security-Policy") to resp.header("X-Frame-Options")
                } else {
                    null
                }
            }
        }.getOrNull()
        if (headResult != null && (!headResult.first.isNullOrBlank() || !headResult.second.isNullOrBlank())) {
            return headResult
        }

        // Some origins reject HEAD (405) or omit CSP on HEAD; issue header-only GET (close immediately).
        val getReq = runCatching {
            okhttp3.Request.Builder()
                .url(url)
                .get()
                .header("User-Agent", ua)
                .header("Range", "bytes=0-0")
                .apply {
                    endpoint.headers["Referer"]?.let { header("Referer", it) }
                }
                .build()
        }.getOrNull() ?: return headResult

        return runCatching {
            probeClient.newCall(getReq).execute().use { resp ->
                if (resp.code in 200..399) {
                    resp.header("Content-Security-Policy") to resp.header("X-Frame-Options")
                } else {
                    headResult
                }
            }
        }.getOrDefault(headResult)
    }

    @SuppressLint("SetJavaScriptEnabled", "AddJavascriptInterface")
    private fun ensureWebView(): WebView? {
        webView?.let { return it }
        return runCatching {
            val wv = WebView(context).apply {
                setBackgroundColor(Color.BLACK)
                isFocusable = false
                isFocusableInTouchMode = false
                isClickable = false
                isLongClickable = false
                overScrollMode = View.OVER_SCROLL_NEVER
                isVerticalScrollBarEnabled = false
                isHorizontalScrollBarEnabled = false
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    @Suppress("DEPRECATION")
                    databaseEnabled = true
                    mediaPlaybackRequiresUserGesture = false
                    mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
                    useWideViewPort = true
                    loadWithOverviewMode = true
                    cacheMode = WebSettings.LOAD_DEFAULT
                    setSupportMultipleWindows(false)
                    javaScriptCanOpenWindowsAutomatically = false
                    allowFileAccess = false
                    allowContentAccess = false
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        safeBrowsingEnabled = false
                    }
                    defaultUserAgent = userAgentString.orEmpty()
                }
                runCatching {
                    val cm = CookieManager.getInstance()
                    cm.setAcceptCookie(true)
                    cm.setAcceptThirdPartyCookies(this, true)
                }
                addJavascriptInterface(WebPlaybackJsBridge(), JS_BRIDGE_NAME)
                webChromeClient = createWebChromeClient()
                webViewClient = createWebViewClient()
            }
            addView(
                wv,
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
            webView = wv
            wv
        }.onFailure { e ->
            Log.e(TAG, "Failed to initialize WebView: ${e.message}")
            PlaybackDiagCenter.recordError("WEBVIEW", e.message ?: "init failed")
        }.getOrNull()
    }

    private fun createWebChromeClient(): WebChromeClient = object : WebChromeClient() {
        override fun getDefaultVideoPoster(): Bitmap = blackPosterBitmap

        override fun onConsoleMessage(consoleMessage: ConsoleMessage): Boolean {
            if (BuildConfig.DEBUG && Log.isLoggable(TAG, Log.DEBUG)) {
                Log.d(TAG, "console[${consoleMessage.messageLevel()}]: ${consoleMessage.message()}")
            }
            return true
        }

        override fun onPermissionRequest(request: PermissionRequest) {
            val granted = request.resources.filter {
                it == PermissionRequest.RESOURCE_PROTECTED_MEDIA_ID
            }.toTypedArray()
            if (granted.isNotEmpty()) {
                request.grant(granted)
            } else {
                request.deny()
            }
        }

        override fun onJsAlert(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsConfirm(view: WebView?, url: String?, message: String?, result: JsResult?): Boolean {
            result?.cancel()
            return true
        }

        override fun onJsPrompt(
            view: WebView?,
            url: String?,
            message: String?,
            defaultValue: String?,
            result: JsPromptResult?,
        ): Boolean {
            result?.cancel()
            return true
        }

        override fun onShowCustomView(view: View?, callback: CustomViewCallback?) {
            if (view == null) {
                callback?.onCustomViewHidden()
                return
            }
            exitCustomFullscreen()
            view.isFocusable = false
            view.isFocusableInTouchMode = false
            if (view is ViewGroup) {
                view.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            }
            customFullscreenView = view
            customFullscreenCallback = callback
            addView(
                view,
                LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT),
            )
        }

        override fun onHideCustomView() {
            exitCustomFullscreen()
        }
    }

    private fun createWebViewClient(): WebViewClient = object : WebViewClient() {
        override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
            val navUrl = request?.url?.toString() ?: return false
            if (request.isForMainFrame) {
                val blocked = WebViewPlaybackPolicy.shouldBlockMainFrameNavigation(
                    targetUrl = activeTargetUrl,
                    navUrl = navUrl,
                    loadKind = activeLoadKind,
                )
                if (blocked) {
                    Log.d(TAG, "Blocked main-frame hijack: ${PlaybackDiagCenter.sanitizeUrlForDisplay(navUrl)}")
                    return true
                }
            }
            return false
        }

        override fun shouldInterceptRequest(
            view: WebView,
            request: WebResourceRequest,
        ): WebResourceResponse? {
            val u = request.url?.toString() ?: return null
            if (WebViewPlaybackPolicy.shouldBlockSubresource(u)) {
                return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            }
            val token = activeSessionToken
            val isTargetHtmlCandidate = token != 0L &&
                !activeBridgeInjected &&
                request.method.equals("GET", ignoreCase = true) &&
                u.substringBefore('#') == activeTargetUrl.substringBefore('#') &&
                (activeLoadKind == WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER ||
                    (activeLoadKind == WebViewPlaybackPolicy.LoadKind.DIRECT && request.isForMainFrame))
            if (isTargetHtmlCandidate) {
                val injected = fetchAndInjectIframeHtml(
                    sessionToken = token,
                    url = u,
                    requestHeaders = request.requestHeaders,
                    requireNoRedirect = activeLoadKind == WebViewPlaybackPolicy.LoadKind.DIRECT,
                )
                if (injected != null) {
                    activeBridgeInjected = true
                    return injected
                }
            }
            if (token != 0L && !activeMediaTrafficSeen && WebViewPlaybackPolicy.looksLikeMediaTraffic(u)) {
                activeMediaTrafficSeen = true
                mainHandler.post {
                    if (activeSessionToken == token && !activeReadyFired) {
                        PlaybackDiagCenter.updateResolvedStreamUrl(u, isManifest = u.contains(".m3u8") || u.contains(".mpd"))
                        if (!activeBridgeInjected) {
                            markPlaybackReady(token, width = 0, height = 0)
                        } else {
                            // Manifest/segment fetch confirmed; allow extra time for JS decryption & first keyframe.
                            armStartupTimeout(token, MEDIA_DECODE_EXTEND_MS)
                            // In DIRECT mode, if video lives inside a cross-origin iframe where top JS cannot read
                            // <video>, still mark ready after media segments flow so loading spinner never hangs.
                            if (activeLoadKind == WebViewPlaybackPolicy.LoadKind.DIRECT) {
                                pageSettleRunnable?.let { mainHandler.removeCallbacks(it) }
                                val settle = Runnable {
                                    if (activeSessionToken == token && !activeReadyFired) {
                                        markPlaybackReady(token, width = 0, height = 0)
                                    }
                                }
                                pageSettleRunnable = settle
                                mainHandler.postDelayed(settle, DIRECT_MEDIA_SETTLE_READY_MS)
                            }
                        }
                    }
                }
            }
            return null
        }

        override fun onPageFinished(view: WebView?, url: String?) {
            val token = activeSessionToken
            if (token == 0L || url == "about:blank") return
            if (activeLoadKind == WebViewPlaybackPolicy.LoadKind.DIRECT) {
                view?.evaluateJavascript(
                    WebViewPlaybackPolicy.buildDirectTvVideoHelperJs(token, activePreferHighestQuality),
                    null,
                )
            } else if (!activeReadyFired && !activeBridgeInjected) {
                // Cross-origin iframe without bridge injection: settle briefly after load.
                pageSettleRunnable?.let { mainHandler.removeCallbacks(it) }
                val settle = Runnable {
                    if (activeSessionToken == token && !activeReadyFired) {
                        markPlaybackReady(token, width = 0, height = 0)
                    }
                }
                pageSettleRunnable = settle
                mainHandler.postDelayed(settle, IFRAME_SETTLE_READY_MS)
            }
        }

        override fun onReceivedError(
            view: WebView?,
            request: WebResourceRequest?,
            error: WebResourceError?,
        ) {
            val token = activeSessionToken
            if (token == 0L || request == null) return
            val failedUrl = request.url?.toString().orEmpty()
            if (!isFatalTargetRequest(request, failedUrl)) return
            val desc = error?.description?.toString()?.ifBlank { "Web page load failed" } ?: "Web page load failed"
            reportFatalError(token, "WEBVIEW_LOAD_ERROR", null, desc)
        }

        override fun onReceivedHttpError(
            view: WebView?,
            request: WebResourceRequest?,
            errorResponse: WebResourceResponse?,
        ) {
            val token = activeSessionToken
            if (token == 0L || request == null || errorResponse == null) return
            val status = errorResponse.statusCode
            if (status < 400) return
            val failedUrl = request.url?.toString().orEmpty()
            if (!isFatalTargetRequest(request, failedUrl)) return
            reportFatalError(token, "WEBVIEW_HTTP_$status", status, "HTTP $status")
        }

        override fun onRenderProcessGone(view: WebView?, detail: RenderProcessGoneDetail?): Boolean {
            val token = activeSessionToken
            val crashed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                detail?.didCrash() == true
            } else {
                true
            }
            Log.e(TAG, "WebView render process gone crashed=$crashed session=$token")
            PlaybackDiagCenter.recordError("WEBVIEW", "render_process_gone crashed=$crashed")
            destroyWebViewInstance()
            if (token != 0L) {
                reportFatalError(token, "WEBVIEW_RENDER_CRASH", null, "WebView renderer exited")
            }
            return true
        }
    }

    private fun fetchAndInjectIframeHtml(
        sessionToken: Long,
        url: String,
        requestHeaders: Map<String, String>?,
        requireNoRedirect: Boolean = false,
    ): WebResourceResponse? {
        if (activeSessionToken != sessionToken) return null
        return runCatching {
            val reqBuilder = okhttp3.Request.Builder().url(url).get()
            requestHeaders?.forEach { (k, v) ->
                if (!k.equals("Accept-Encoding", ignoreCase = true) && v.isNotBlank()) {
                    reqBuilder.header(k, v)
                }
            }
            val cookie = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull()
            if (!cookie.isNullOrBlank()) {
                reqBuilder.header("Cookie", cookie)
            }
            NetUtil.okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (resp.code != 200) return@runCatching null
                if (requireNoRedirect && resp.priorResponse != null) return@runCatching null
                val ct = resp.header("Content-Type").orEmpty()
                if (!ct.contains("text/html", ignoreCase = true)) return@runCatching null
                val csp = resp.header("Content-Security-Policy")
                if (!WebViewPlaybackPolicy.canInjectTvBridgeIntoHtml(csp)) return@runCatching null
                for (setCookie in resp.headers("Set-Cookie")) {
                    runCatching { CookieManager.getInstance().setCookie(url, setCookie) }
                }
                val body = resp.body?.string() ?: return@runCatching null
                val patched = WebViewPlaybackPolicy.injectTvIframeBridge(body, activePreferHighestQuality, sessionToken)
                val bytes = patched.toByteArray(Charsets.UTF_8)
                val outHeaders = LinkedHashMap<String, String>()
                for (i in 0 until resp.headers.size) {
                    val name = resp.headers.name(i)
                    if (name.equals("Content-Encoding", ignoreCase = true) ||
                        name.equals("Content-Length", ignoreCase = true) ||
                        name.equals("Transfer-Encoding", ignoreCase = true)
                    ) continue
                    outHeaders[name] = resp.headers.value(i)
                }
                WebResourceResponse(
                    "text/html",
                    "utf-8",
                    resp.code,
                    resp.message.ifBlank { "OK" },
                    outHeaders,
                    ByteArrayInputStream(bytes),
                )
            }
        }.onFailure { e ->
            Log.d(TAG, "iframe bridge passthrough fallback: ${e.message}")
        }.getOrNull()
    }

    private fun isFatalTargetRequest(request: WebResourceRequest, failedUrl: String): Boolean {
        if (WebViewPlaybackPolicy.shouldBlockSubresource(failedUrl)) return false
        if (request.isForMainFrame) return true
        if (activeLoadKind == WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER) {
            val failedClean = failedUrl.substringBefore('#')
            val targetClean = activeTargetUrl.substringBefore('#')
            if (failedClean == targetClean) return true
            val failedHost = WebViewPlaybackPolicy.hostOf(failedUrl)
            if (failedHost != null && failedHost.equals(activeTargetHost, ignoreCase = true) &&
                failedUrl.substringBefore('?') == activeTargetUrl.substringBefore('?')
            ) {
                return true
            }
        }
        return false
    }

    private fun markPlaybackReady(sessionToken: Long, width: Int, height: Int) {
        if (activeSessionToken != sessionToken) return
        if (activeReadyFired) {
            if (width > 0 && height > 0) {
                activeCallbacks?.onVideoSize(sessionToken, width, height)
            }
            return
        }
        activeReadyFired = true
        startupTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        startupTimeoutRunnable = null
        pageSettleRunnable?.let { mainHandler.removeCallbacks(it) }
        pageSettleRunnable = null
        val ttff = (SystemClock.elapsedRealtime() - activeStartedAtMs).coerceAtLeast(1L)
        PlaybackDiagCenter.onWebFirstFrame(ttff, width, height)
        Log.i(TAG, "ready session=$sessionToken ttff=${ttff}ms size=${width}x${height} mediaTraffic=$activeMediaTrafficSeen")
        activeCallbacks?.onReady(sessionToken, ttff, width, height)
    }

    private fun reportFatalError(sessionToken: Long, code: String, httpStatus: Int?, detail: String) {
        if (activeSessionToken != sessionToken) return
        cancelTimersAndProbe()
        val cb = activeCallbacks
        activeSessionToken = 0L
        activeCallbacks = null
        activeReadyFired = false
        PlaybackDiagCenter.recordError("WEBVIEW", "$code: $detail")
        cb?.onError(sessionToken, code, httpStatus, detail)
    }

    private fun armStartupTimeout(sessionToken: Long, timeoutMs: Long = STARTUP_TIMEOUT_MS) {
        startupTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            if (activeSessionToken == sessionToken && !activeReadyFired) {
                reportFatalError(
                    sessionToken,
                    "WEBVIEW_TIMEOUT",
                    null,
                    "Web stream timed out before playback started",
                )
            }
        }
        startupTimeoutRunnable = r
        mainHandler.postDelayed(r, timeoutMs)
    }

    private fun cancelTimersAndProbe() {
        probeJob?.cancel()
        probeJob = null
        startupTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        startupTimeoutRunnable = null
        pageSettleRunnable?.let { mainHandler.removeCallbacks(it) }
        pageSettleRunnable = null
        idleDestroyRunnable?.let { mainHandler.removeCallbacks(it) }
        idleDestroyRunnable = null
    }

    private fun exitCustomFullscreen() {
        customFullscreenView?.let { v ->
            runCatching { removeView(v) }
        }
        customFullscreenView = null
        customFullscreenCallback?.let { cb ->
            runCatching { cb.onCustomViewHidden() }
        }
        customFullscreenCallback = null
    }

    private fun applyRendererPriority(wv: WebView, active: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching {
                if (active) {
                    wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false)
                } else {
                    wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_WAIVED, true)
                }
            }
        }
    }

    private fun destroyWebViewInstance() {
        idleDestroyRunnable?.let { mainHandler.removeCallbacks(it) }
        idleDestroyRunnable = null
        exitCustomFullscreen()
        val wv = webView ?: return
        webView = null
        runCatching { wv.stopLoading() }
        runCatching { wv.loadUrl("about:blank") }
        runCatching { wv.onPause() }
        applyRendererPriority(wv, active = false)
        runCatching { wv.clearHistory() }
        runCatching { wv.clearFormData() }
        runCatching { wv.removeJavascriptInterface(JS_BRIDGE_NAME) }
        runCatching { removeView(wv) }
        runCatching { wv.destroy() }
    }

    private inner class WebPlaybackJsBridge {
        @JavascriptInterface
        fun onVideoPlaying(sessionToken: Long, width: Int, height: Int) {
            val expected = activeSessionToken
            if (expected == 0L || (sessionToken != 0L && sessionToken != expected)) return
            mainHandler.post {
                if (activeSessionToken == expected) {
                    markPlaybackReady(expected, width, height)
                }
            }
        }

        @JavascriptInterface
        fun onVideoSize(sessionToken: Long, width: Int, height: Int) {
            val expected = activeSessionToken
            if (expected == 0L || width <= 0 || height <= 0) return
            if (sessionToken != 0L && sessionToken != expected) return
            mainHandler.post {
                if (activeSessionToken == expected) {
                    PlaybackDiagCenter.updateWebVideoSize(width, height)
                    activeCallbacks?.onVideoSize(expected, width, height)
                }
            }
        }

        @JavascriptInterface
        fun onVideoQualities(sessionToken: Long, json: String?) {
            val expected = activeSessionToken
            if (expected == 0L || json.isNullOrBlank()) return
            if (sessionToken != 0L && sessionToken != expected) return
            val parsed = WebVideoQualityPolicy.parseSnapshotJson(json) ?: return
            mainHandler.post {
                if (activeSessionToken == expected) {
                    PlaybackDiagCenter.updateWebQualities(parsed)
                    Log.i(TAG, "qualities session=$expected provider=${parsed.provider} count=${parsed.qualities.size} selected=${parsed.selectedId} active=${parsed.activeId ?: "-"}")
                    activeCallbacks?.onVideoQualities(expected, parsed)
                }
            }
        }
    }

    companion object {
        private const val TAG = "IQTV-WEBVIEW"
        private const val JS_BRIDGE_NAME = "IQTVWebBridge"
        private const val HEADER_PROBE_TIMEOUT_MS = 3_000L
        private const val IFRAME_SETTLE_READY_MS = 2_200L
        private const val DIRECT_MEDIA_SETTLE_READY_MS = 3_500L
        private const val STARTUP_TIMEOUT_MS = 25_000L
        private const val MEDIA_DECODE_EXTEND_MS = 18_000L
    }
}
