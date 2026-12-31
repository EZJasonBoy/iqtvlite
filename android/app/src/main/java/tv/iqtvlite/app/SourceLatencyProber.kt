package tv.iqtvlite.app

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * 对播放源做连通性/延迟探测。M3U 里的 response-time 大量为占位 120ms，不可信。
 */
object SourceLatencyProber {
    private const val CACHE_TTL_MS = 10 * 60 * 1000L
    private const val PROBE_TIMEOUT_MS = 2_000L

    private data class CacheEntry(
        val latencyMs: Int?,
        val probedAt: Long,
    )

    private val cache = ConcurrentHashMap<StreamEndpoint, CacheEntry>()

    private val probeSemaphore = Semaphore(6)

    private val client: OkHttpClient by lazy {
        NetUtil.okHttpClient.newBuilder()
            .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .writeTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .callTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .retryOnConnectionFailure(false)
            .build()
    }

    fun cachedLatencyMs(endpoint: StreamEndpoint, nowMs: Long = System.currentTimeMillis()): Int? =
        cache[endpoint]?.takeIf { nowMs - it.probedAt <= CACHE_TTL_MS }?.latencyMs

    /** 记录并发竞速或起播实测到的连通延迟，使线路切换弹窗与静默健康度直接复用，避免重复探测。 */
    fun recordObservedLatency(endpoint: StreamEndpoint, latencyMs: Int, nowMs: Long = System.currentTimeMillis()) {
        if (latencyMs <= 0) return
        cache[endpoint] = CacheEntry(latencyMs, nowMs)
    }

    internal fun clearCacheForTest() {
        cache.clear()
    }

    // Only the visible line picker triggers probes. Bound history across subscription changes.
    suspend fun probeAll(endpoints: List<StreamEndpoint>): Map<StreamEndpoint, Int?> = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        cache.entries.removeIf { now - it.value.probedAt > CACHE_TTL_MS }
        endpoints.distinct().map { endpoint ->
            async {
                probeSemaphore.withPermit {
                    val latency = measure(endpoint)
                    cache[endpoint] = CacheEntry(latency, System.currentTimeMillis())
                    if (latency == null) {
                        StreamSourceRacer.recordFailure(endpoint)
                    }
                    endpoint to latency
                }
            }
        }.awaitAll().toMap()
    }

    private fun measure(endpoint: StreamEndpoint): Int? {
        val normalizedUrl = WebViewPlaybackPolicy.normalizeTargetUrl(endpoint.url)
        val probeEndpoint = if (normalizedUrl == endpoint.url) endpoint else endpoint.copy(url = normalizedUrl)
        val url = probeEndpoint.url
        val startNs = System.nanoTime()
        val lower = url.lowercase()
        val ok = when {
            lower.startsWith("rtp://") || lower.startsWith("udp://") ->
                runCatching { probeMulticastUdp(url) }.getOrDefault(false)
            lower.startsWith("rtsp://") -> runCatching { probeTcpConnect(url, 554) }.getOrDefault(false)
            lower.startsWith("rtsps://") -> runCatching { probeTcpConnect(url, 322) }.getOrDefault(false)
            else -> runCatching { tryHead(probeEndpoint) }.getOrDefault(false) ||
                runCatching { tryGetSample(probeEndpoint) }.getOrDefault(false)
        }
        if (!ok) return null
        return ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(1)
    }

    private fun probeTcpConnect(url: String, defaultPort: Int): Boolean {
        val uri = java.net.URI(url)
        val host = uri.host ?: return false
        val port = if (uri.port > 0) uri.port else defaultPort
        val addrs = runCatching { NetUtil.dualStackDns.lookup(host) }
            .getOrElse { NetUtil.orderAddresses(java.net.InetAddress.getAllByName(host).toList()) }
        for (addr in addrs) {
            val connected = runCatching {
                java.net.Socket().use { sock ->
                    sock.connect(java.net.InetSocketAddress(addr, port), 1_500)
                }
                true
            }.getOrDefault(false)
            if (connected) return true
        }
        return false
    }

    private fun probeMulticastUdp(url: String): Boolean {
        val ep = RtpPacketParser.parseEndpoint(url) ?: return false
        val groupAddr = runCatching { NetUtil.dualStackDns.lookup(ep.host).firstOrNull() }
            .getOrNull()
            ?: NetUtil.orderAddresses(java.net.InetAddress.getAllByName(ep.host).toList()).firstOrNull()
            ?: return false
        val buf = ByteArray(2048)
        val pkt = java.net.DatagramPacket(buf, buf.size)
        return if (ep.isMulticast || groupAddr.isMulticastAddress) {
            val ms = java.net.MulticastSocket(null)
            var joined = emptyList<java.net.NetworkInterface>()
            try {
                ms.reuseAddress = true
                ms.soTimeout = 1_500
                MulticastNetworkSupport.bindMulticastSocket(ms, groupAddr, ep.port)
                joined = MulticastNetworkSupport.joinMulticastOnActiveInterfaces(ms, groupAddr, ep.port)
                ms.receive(pkt)
                pkt.length > 0
            } finally {
                MulticastNetworkSupport.leaveMulticastInterfaces(ms, groupAddr, ep.port, joined)
                runCatching { ms.close() }
            }
        } else {
            val ds = java.net.DatagramSocket(null)
            try {
                ds.reuseAddress = true
                ds.soTimeout = 1_500
                ds.bind(java.net.InetSocketAddress(ep.port))
                ds.receive(pkt)
                pkt.length > 0
            } finally {
                runCatching { ds.close() }
            }
        }
    }

    private fun tryHead(endpoint: StreamEndpoint): Boolean {
        val request = endpoint.requestBuilder()
            .head()
            .build()
        client.newCall(request).execute().use { response ->
            if (response.code == 405 || response.code == 501) return false
            return response.isSuccessful || response.code in 200..399
        }
    }

    private fun tryGetSample(endpoint: StreamEndpoint): Boolean {
        val request = endpoint.requestBuilder()
            .get()
            .header("Range", "bytes=0-1023")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful && response.code !in listOf(206, 200)) return false
            response.body?.byteStream()?.use { stream ->
                val buf = ByteArray(256)
                stream.read(buf)
            }
            return true
        }
    }
}
