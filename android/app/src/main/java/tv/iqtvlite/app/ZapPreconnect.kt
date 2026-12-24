package tv.iqtvlite.app

import android.content.Context
import android.util.Log
import java.io.IOException
import java.net.URI
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request

/**
 * 邻台安全预热引擎（v0.4.0 M3 升级版 — OkHttp ConnectionPool + DNS + TLS Keep-Alive 复用）：
 *
 * 相比旧版「裸 Socket 连完即关」（白白丢弃 TCP 且未做 TLS 握手），M3 改为向邻台源的
 * **站点根路径（`scheme://host:port/`，绝不触碰任何频道流路径与鉴权 token）** 发送零响应体 `HEAD`
 * 请求并共享 `NetUtil.okHttpClient` 连接池：
 *  - 即使站点根路径返回 404/403/405/200，OkHttp 仍会将已建立的 TCP+TLS Keep-Alive 套接字放回共享连接池；
 *  - 下一次切到同域名任意频道时，`OkHttpDataSource` 直接 0ms 复用热连接（免 DNS + TCP + TLS 握手）；
 *  - 零视频分片下载、零并发流额度占用（对单连接 IPTV 账号 100% 安全）；
 *  - 同源 45s 冷却去重，不刷源站；切台调用 [cancel] 瞬间中止在途请求，绝不与真实起播抢占带宽。
 */
object ZapPreconnect {
    private const val TAG = "IQTV-PRECONNECT"
    internal const val ORIGIN_COOLDOWN_MS = 45_000L
    private const val MAX_ORIGIN_ENTRIES = 64

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val running = AtomicBoolean(false)
    private val activeToken = AtomicLong(0L)
    private val activeCall = AtomicReference<Call?>(null)
    private var job: Job? = null

    @Volatile private var lastPassAt = 0L
    private val warmedOrigins = ConcurrentHashMap<String, Long>()

    private val warmClient: OkHttpClient by lazy {
        // 继承 NetUtil.okHttpClient 的共享 ConnectionPool 与 dualStackDns
        NetUtil.okHttpClient.newBuilder()
            .connectTimeout(1_200L, TimeUnit.MILLISECONDS)
            .readTimeout(1_200L, TimeUnit.MILLISECONDS)
            .callTimeout(1_500L, TimeUnit.MILLISECONDS)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .build()
    }

    /** t218: what actually happened, for the acceptance log (`IQTV-PRECONNECT`). */
    data class Result(val attempted: Int, val connected: Int, val elapsedMs: Long)

    /**
     * 从完整直播流 URL 抽出安全的站点根 URL（`scheme://host[:port]/`），剥离路径、查询串与鉴权 token，
     * 确保预热绝不会触发单连接 IPTV 账号的流并发校验或踢线。
     */
    internal fun originRootUrl(rawUrl: String): String? {
        val clean = rawUrl.trim().substringBefore('|').trim()
        if (clean.isEmpty()) return null
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.takeIf { it.isNotBlank() } ?: return null
        val formattedHost = if (host.contains(':') && !host.startsWith("[")) "[$host]" else host
        val defaultPort = if (scheme == "https") 443 else 80
        val portPart = if (uri.port > 0 && uri.port != defaultPort) ":${uri.port}" else ""
        return "$scheme://$formattedHost$portPart/"
    }

    internal fun clearCooldownsForTest() {
        warmedOrigins.clear()
    }

    /**
     * Warm the neighbours of [currentIndex] in [urls] (one URL per channel group, in list order).
     * Returns immediately; the work is on IO and bounded by the policy.
     */
    fun warmNeighbours(context: Context, urls: List<String>, currentIndex: Int, drawerOpen: Boolean, idle: Boolean) {
        if (!Prefs.getZapPreconnectEnabled(context)) return
        val now = System.currentTimeMillis()
        if (!PreconnectPolicy.mayWarm(
                enabled = true,
                drawerOpen = drawerOpen,
                idle = idle,
                inFlight = running.get(),
                sinceLastMs = now - lastPassAt,
            )
        ) return
        val origins = PreconnectPolicy.neighbours(urls.size, currentIndex)
            .mapNotNull { urls.getOrNull(it) }
            .filter { PreconnectPolicy.canWarmUrl(it) }
            .mapNotNull { originRootUrl(it) }
            .distinct()
            .filter { origin ->
                val last = warmedOrigins[origin] ?: 0L
                now - last >= ORIGIN_COOLDOWN_MS
            }
        if (origins.isEmpty()) return
        if (!running.compareAndSet(false, true)) return
        val myToken = activeToken.incrementAndGet()
        lastPassAt = now
        job = scope.launch {
            val t0 = System.currentTimeMillis()
            var connected = 0
            try {
                if (warmedOrigins.size > MAX_ORIGIN_ENTRIES) {
                    warmedOrigins.entries.removeIf { t0 - it.value > ORIGIN_COOLDOWN_MS * 2 }
                }
                withTimeoutOrNull(PreconnectPolicy.TIMEOUT_MS) {
                    for (origin in origins) {
                        if (activeToken.get() != myToken) return@withTimeoutOrNull
                        if (warmOriginKeepAlive(origin, myToken)) {
                            warmedOrigins[origin] = System.currentTimeMillis()
                            connected++
                        }
                    }
                }
            } catch (_: Exception) {
                // silent by design
            } finally {
                activeCall.set(null)
                if (activeToken.get() == myToken) running.set(false)
                if (Log.isLoggable(TAG, Log.DEBUG)) {
                    Log.d(TAG, "warm pool attempted=${origins.size} connected=$connected elapsed=${System.currentTimeMillis() - t0}ms")
                }
            }
        }
    }

    /**
     * 向 `scheme://host[:port]/` 发送零正文 HEAD 请求，把建立好的 TCP+TLS Keep-Alive 连接直接停泊进
     * `NetUtil.okHttpClient.connectionPool`。永不抛异常、永不读取视频流。
     */
    private fun warmOriginKeepAlive(originRoot: String, token: Long): Boolean {
        return try {
            val req = Request.Builder()
                .url(originRoot)
                .head()
                .build()
            val call = warmClient.newCall(req)
            if (activeToken.get() != token) return false
            activeCall.set(call)
            try {
                call.execute().use { resp ->
                    // 任何 HTTP 响应码（包括 200/301/403/404/405）都意味着 DNS+TCP+TLS 已握手完成且连接已归还池内
                    resp.code > 0
                }
            } finally {
                activeCall.compareAndSet(call, null)
            }
        } catch (_: IOException) {
            false
        } catch (_: Exception) {
            false
        }
    }

    /** Called on every zap: a warm must never compete with the real connection. */
    fun cancel() {
        activeToken.incrementAndGet()
        activeCall.getAndSet(null)?.cancel()
        job?.cancel()
        job = null
        running.set(false)
    }

    /** Test/diagnostic view. */
    fun isRunning(): Boolean = running.get()
}
