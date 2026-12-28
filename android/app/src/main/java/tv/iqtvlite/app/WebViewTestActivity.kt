package tv.iqtvlite.app

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity
import java.io.ByteArrayInputStream

/**
 * 试验性 WebView 播放屏：用站点的 iframe 播放页做「JS 解密 + MSE」播放。
 *
 * 启动：adb shell am start -n <pkg>/tv.iqtvlite.app.WebViewTestActivity --es url "<iframe url>"
 * wrapper 用 loadDataWithBaseURL("https://streamcorner.cloud/") 把文档 origin 设为
 * iframe 响应的 CSP frame-ancestors 白名单域，iframe 页要求 window.top !== window 才播。
 */
class WebViewTestActivity : ComponentActivity() {

    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        val iframeUrl = intent.getStringExtra("url").orEmpty()
        if (iframeUrl.isBlank()) {
            Log.w(TAG, "no url extra")
            finish()
            return
        }

        val wv = WebView(this)
        wv.setBackgroundColor(Color.BLACK)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            mediaPlaybackRequiresUserGesture = false
            mixedContentMode = WebSettings.MIXED_CONTENT_ALWAYS_ALLOW
            useWideViewPort = true
            loadWithOverviewMode = true
            cacheMode = WebSettings.LOAD_DEFAULT
        }
        wv.webChromeClient = object : android.webkit.WebChromeClient() {
            override fun onConsoleMessage(m: android.webkit.ConsoleMessage): Boolean {
                Log.i(TAG, "console: ${m.message()}")
                return true
            }
        }
        wv.webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                val u = request.url?.toString() ?: return null
                if (BLOCK.any { u.contains(it) }) {
                    return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
                }
                return null
            }
        }

        val html = """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <style>html,body{margin:0;padding:0;height:100%;background:#000}iframe{width:100vw;height:100vh;border:0;display:block}</style>
            </head><body><iframe src="$iframeUrl" allow="autoplay; fullscreen" allowfullscreen></iframe></body></html>
        """.trimIndent()
        wv.loadDataWithBaseURL("https://streamcorner.cloud/", html, "text/html", "utf-8", null)

        setContentView(wv, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        Log.i(TAG, "load iframe url len=${iframeUrl.length}")
    }

    companion object {
        private const val TAG = "IQTV-WVTEST"
        private val BLOCK = listOf(
            "adsco.re", "yamaexchange.com", "usrpubtrck.com", "cdn4ads.com",
            "popa_corner_cloud", "jambalaya", "disable-devtool",
        )
    }
}
