package tv.iqtvlite.app

import android.content.Context
import android.os.SystemClock
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URI
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 冷启第 0ms 并行预热器（`IptvApplication.onCreate` 触发，绝不阻塞主线程）：
 *
 * 在 `SplashActivity` 展示字标与 `PlayerActivity` 首帧布局期间，后台并行完成三件零风险预热：
 * 1. 加载 `libiqtvlite_capi.so`（将 `dlopen` 移出播放器首帧路径）；
 * 2. 预读并解析本地缓存播放列表进 [SourcePlaylistCache]（与播放器首帧请求通过单飞合并，绝不双解析）；
 * 3. 初始化 [NetUtil.okHttpClient] 并对上次播放频道的域名做纯 DNS 预解析（不建流连接，单连接 IPTV 账号 100% 安全）。
 *
 * 严格遵循 `ColdStartPolicy`：EPG 索引仍在首帧后延迟载入，本预热器不碰任何 EPG I/O。
 */
internal object ColdStartPrewarmer {
    private const val DNS_WARM_TIMEOUT_MS = 800L
    private val IPV4_REGEX = Regex("""^\d{1,3}(\.\d{1,3}){3}$""")

    private val started = AtomicBoolean(false)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun start(context: Context) {
        if (!started.compareAndSet(false, true)) return
        val appContext = context.applicationContext
        val t0 = SystemClock.elapsedRealtime()

        // 1. 并行预加载 Rust JNI + 缓存播放列表解析进内存（与 PlayerActivity 单飞复用）
        scope.launch {
            runCatching { RustBridge.version() }
            val liveSource = runCatching { Prefs.getLiveSource(appContext) }.getOrDefault("")
            if (liveSource.isNotBlank()) {
                val explicitFile = runCatching { Prefs.getPlaylistFileName(appContext) }.getOrNull()
                val entry = runCatching {
                    SourcePlaylistCache.loadCachedOrParse(appContext, liveSource, explicitFile)
                }.getOrNull()
                PerfTrace.d {
                    "cold_prewarm_playlist ms=${SystemClock.elapsedRealtime() - t0} groups=${entry?.groups?.size ?: 0}"
                }
            }
        }

        // 2. 并行初始化 OkHttp 连接池/SSL + 上次观看频道纯 DNS 预热（零流并发占用）
        scope.launch {
            runCatching { NetUtil.okHttpClient }
            val resumeLast = runCatching { Prefs.isResumeLastChannel(appContext) }.getOrDefault(true)
            val lastUrl = if (resumeLast) runCatching { Prefs.getLastChannel(appContext).first }.getOrNull() else null
            val host = extractWarmableHost(lastUrl)
            if (host != null) {
                val resolved = withTimeoutOrNull(DNS_WARM_TIMEOUT_MS) {
                    runCatching { NetUtil.dualStackDns.lookup(host).size }.getOrDefault(0)
                } ?: 0
                PerfTrace.d {
                    "cold_prewarm_dns ms=${SystemClock.elapsedRealtime() - t0} host=$host addrs=$resolved"
                }
            }
        }
    }

    /**
     * 提取需要做纯 DNS 预解析的主机名：
     * - 仅放行 http/https/rtsp/rtsps 的真实域名；
     * - 排除纯 IPv4/IPv6 字面量、localhost 与非法 URI，避免无意义系统调用。
     */
    internal fun extractWarmableHost(rawUrl: String?): String? {
        val clean = rawUrl?.trim().orEmpty()
        if (clean.isEmpty()) return null
        val uri = runCatching { URI(clean) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase() ?: return null
        if (scheme != "http" && scheme != "https" && scheme != "rtsp" && scheme != "rtsps") return null
        val host = uri.host?.trim()?.lowercase()?.removePrefix("[")?.removeSuffix("]") ?: return null
        if (host.isEmpty() || host == "localhost" || host.endsWith(".localhost")) return null
        if (host.contains(':') || IPV4_REGEX.matches(host)) return null
        return host
    }
}
