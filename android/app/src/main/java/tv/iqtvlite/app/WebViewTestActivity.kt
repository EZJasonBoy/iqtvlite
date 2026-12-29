package tv.iqtvlite.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.Gravity
import android.view.KeyEvent
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.TextView
import java.io.ByteArrayInputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * 试验性 WebView 播放屏：用站点的 iframe 播放页做「JS 解密 + MSE」播放。
 *
 * 两种用法：
 *  - 单条 URL：adb shell am start -n <pkg>/tv.iqtvlite.app.WebViewTestActivity --es url "<iframe url>"
 *  - M3U 播放列表：--es playlist "/sdcard/streamcorner.m3u"（本地路径或 http URL）
 *    遥控器 D-pad 上/下（或左右）换台。
 *
 * wrapper 用 loadDataWithBaseURL("https://streamcorner.cloud/") 把文档 origin 设为
 * iframe 响应的 CSP frame-ancestors 白名单域；iframe 页要求 window.top !== window 才播。
 */
class WebViewTestActivity : android.app.Activity() {

    private data class Entry(val title: String, val url: String)

    private lateinit var webView: WebView
    private lateinit var osd: TextView
    private val entries = ArrayList<Entry>()
    private var index = 0
    private val handler = Handler(Looper.getMainLooper())

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        webView = WebView(this)
        webView.setBackgroundColor(Color.BLACK)
        webView.isFocusable = false
        webView.isFocusableInTouchMode = false
        webView.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        webView.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                Log.i(TAG, "console: ${m.message()}")
                return true
            }
        }
        webView.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url?.toString() ?: return null
                if (BLOCK.any { u.contains(it) }) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }
        }

        osd = TextView(this).apply {
            setTextColor(Color.WHITE)
            setBackgroundColor(0x99000000.toInt())
            textSize = 20f
            setPadding(24, 12, 24, 12)
            visibility = TextView.GONE
        }

        val root = FrameLayout(this).apply {
            addView(webView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            addView(osd, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                gravity = Gravity.TOP or Gravity.START
                topMargin = 24
                leftMargin = 24
            })
        }
        setContentView(root)

        val playlist = intent.getStringExtra("playlist").orEmpty()
        val url = intent.getStringExtra("url").orEmpty()
        when {
            playlist.isNotBlank() -> loadPlaylist(playlist)
            url.isNotBlank() -> { entries.add(Entry("", url)); index = 0; playCurrent() }
            else -> { Log.w(TAG, "no url/playlist extra"); finish() }
        }
    }

    private fun loadPlaylist(src: String) {
        Thread {
            val text = try {
                if (src.startsWith("http://") || src.startsWith("https://")) {
                    (URL(src).openConnection() as HttpURLConnection).run {
                        connectTimeout = 10000; readTimeout = 15000
                        inputStream.bufferedReader().use { it.readText() }
                    }
                } else File(src).readText()
            } catch (e: Exception) {
                Log.e(TAG, "playlist load failed: ${e.message}")
                null
            }
            val parsed = text?.let { parseM3u(it) }.orEmpty()
            runOnUiThread {
                entries.clear(); entries.addAll(parsed)
                if (entries.isEmpty()) { Log.w(TAG, "empty playlist"); finish() } else { index = 0; playCurrent() }
            }
        }.start()
    }

    private fun parseM3u(text: String): List<Entry> {
        val out = ArrayList<Entry>()
        var title = ""
        for (raw in text.lineSequence()) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            if (line.startsWith("#EXTINF")) {
                title = line.substringAfterLast(',', "").trim()
            } else if (!line.startsWith("#")) {
                out.add(Entry(title, line)); title = ""
            }
        }
        return out
    }

    private fun playCurrent() {
        val e = entries[index]
        val html = """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>html,body{margin:0;padding:0;height:100%;background:#000}iframe{width:100vw;height:100vh;border:0;display:block}</style>
            </head><body><iframe src="${e.url}" allow="autoplay; fullscreen" allowfullscreen></iframe></body></html>
        """.trimIndent()
        webView.loadDataWithBaseURL("https://streamcorner.cloud/", html, "text/html", "utf-8", null)
        showOsd("[${index + 1}/${entries.size}] ${e.title.ifBlank { "channel" }}")
        Log.i(TAG, "play #${index + 1}/${entries.size} ${e.title} urlLen=${e.url.length}")
    }

    private fun showOsd(text: String) {
        osd.text = text
        osd.visibility = TextView.VISIBLE
        handler.removeCallbacksAndMessages(null)
        handler.postDelayed({ osd.visibility = TextView.GONE }, 3000)
    }

    private fun switchBy(delta: Int) {
        if (entries.size <= 1) return
        index = ((index + delta) % entries.size + entries.size) % entries.size
        playCurrent()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_MEDIA_NEXT -> { switchBy(1); return true }
                KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { switchBy(-1); return true }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        webView.destroy()
        super.onDestroy()
    }

    companion object {
        private const val TAG = "IQTV-WVTEST"
        private val BLOCK = listOf(
            "adsco.re", "yamaexchange.com", "usrpubtrck.com", "cdn4ads.com",
            "popa_corner_cloud", "jambalaya", "disable-devtool",
        )
    }
}
