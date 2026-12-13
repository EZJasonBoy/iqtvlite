package com.cjlhll.iptv

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Call
import okhttp3.OkHttpClient
import java.net.URI
import java.util.concurrent.TimeUnit

/**
 * 多线路并发竞速与指数退避冷却调度器（借鉴 SwiftTV Happy-Eyeballs 选路思想）：
 * - 历史健康线路（30 分钟内出过首帧且未冷却）按首帧耗时择优，零等待直连；
 * - 未知健康度的多线路频道并发探测最多 3 个不同主机（2.2s 超时，仅读响应头/前 4KB），
 *   首个 2xx 立刻锁定并取消其余请求；
 * - 失败线路按指数退避（30s → 60s → 180s → 300s）短期冷却，避免反复踩死链。
 */
object StreamSourceRacer {
    private const val MAX_RECORDS = 256
    private const val RECENT_HEALTHY_WINDOW_MS = 30 * 60_000L
    private const val MAX_CONCURRENT_HOSTS = 3
    private const val PROBE_TIMEOUT_MS = 2200L
    private val BACKOFF_MS = longArrayOf(30_000L, 60_000L, 180_000L, 300_000L)

    internal data class HealthRecord(
        val failCount: Int = 0,
        val cooldownUntilMs: Long = 0L,
        val lastTtffMs: Long = Long.MAX_VALUE,
        val lastSuccessMs: Long = 0L,
    )

    private val lock = Any()
    private val records = object : LinkedHashMap<StreamEndpoint, HealthRecord>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<StreamEndpoint, HealthRecord>?): Boolean =
            size > MAX_RECORDS
    }

    private val probeClient: OkHttpClient by lazy {
        NetUtil.okHttpClient.newBuilder()
            .connectTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .readTimeout(PROBE_TIMEOUT_MS, TimeUnit.MILLISECONDS)
            .followRedirects(true)
            .followSslRedirects(true)
            .build()
    }

    internal fun clearForTest() = synchronized(lock) { records.clear() }

    fun recordSuccess(endpoint: StreamEndpoint, ttffMs: Long, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            records[endpoint] = HealthRecord(
                failCount = 0,
                cooldownUntilMs = 0L,
                lastTtffMs = ttffMs.coerceAtLeast(1L),
                lastSuccessMs = nowMs,
            )
        }
    }

    fun recordFailure(endpoint: StreamEndpoint, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            val prev = records[endpoint]
            val nextFails = (prev?.failCount ?: 0) + 1
            val backoff = BACKOFF_MS[(nextFails - 1).coerceIn(0, BACKOFF_MS.lastIndex)]
            records[endpoint] = HealthRecord(
                failCount = nextFails,
                cooldownUntilMs = nowMs + backoff,
                lastTtffMs = prev?.lastTtffMs ?: Long.MAX_VALUE,
                lastSuccessMs = prev?.lastSuccessMs ?: 0L,
            )
        }
    }

    fun isCoolingDown(endpoint: StreamEndpoint, nowMs: Long = System.currentTimeMillis()): Boolean {
        return synchronized(lock) {
            val rec = records[endpoint] ?: return false
            rec.cooldownUntilMs > nowMs
        }
    }

    fun immediateIndex(
        variants: List<StreamEndpoint>, defaultIndex: Int, preferred: Int?,
        nowMs: Long = System.currentTimeMillis(),
    ): Int? {
        if (preferred != null && !isCoolingDown(variants[preferred], nowMs)) return preferred
        if (hasRecentHealthy(variants, nowMs)) return pickFastVariantIndex(variants, defaultIndex, nowMs)
        val reachable = variants.indices.filter { !isCoolingDown(variants[it], nowMs) }
        if (reachable.size == 1) return reachable.first()
        return reachable.mapNotNull { i -> SourceLatencyProber.cachedLatencyMs(variants[i])?.let { i to it } }
            .minByOrNull { it.second }?.first
    }

    /** 是否已存在近期验证健康的线路（有则无需竞速，零等待直接起播）。 */
    fun hasRecentHealthy(variants: List<StreamEndpoint>, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (variants.size <= 1) return true
        return synchronized(lock) {
            variants.any { v ->
                val rec = records[v] ?: return@any false
                rec.cooldownUntilMs <= nowMs &&
                    rec.lastSuccessMs > 0L &&
                    (nowMs - rec.lastSuccessMs) <= RECENT_HEALTHY_WINDOW_MS
            }
        }
    }

    /** 同步择优：近期健康最低首帧优先 → 首个未冷却线路 → 默认线路。 */
    fun pickFastVariantIndex(
        variants: List<StreamEndpoint>,
        defaultIndex: Int,
        nowMs: Long = System.currentTimeMillis(),
    ): Int {
        if (variants.size <= 1) return 0
        val safeDefault = defaultIndex.coerceIn(0, variants.lastIndex)
        return synchronized(lock) {
            var bestHealthyIdx = -1
            var bestTtff = Long.MAX_VALUE
            var firstNonCoolingIdx = -1
            for (i in variants.indices) {
                val rec = records[variants[i]]
                val cooling = rec != null && rec.cooldownUntilMs > nowMs
                if (!cooling && firstNonCoolingIdx < 0) {
                    firstNonCoolingIdx = i
                }
                if (!cooling && rec != null && rec.lastSuccessMs > 0L && (nowMs - rec.lastSuccessMs) <= RECENT_HEALTHY_WINDOW_MS) {
                    if (rec.lastTtffMs < bestTtff) {
                        bestTtff = rec.lastTtffMs
                        bestHealthyIdx = i
                    }
                }
            }
            when {
                bestHealthyIdx >= 0 -> bestHealthyIdx
                firstNonCoolingIdx >= 0 -> firstNonCoolingIdx
                else -> safeDefault
            }
        }
    }

    /** 从候选线路中挑选最多 3 个不同主机的非冷却 HTTP(S) 线路用于并发竞速。 */
    internal fun selectRaceCandidates(
        variants: List<StreamEndpoint>,
        nowMs: Long = System.currentTimeMillis(),
    ): List<Int> {
        val picked = ArrayList<Int>(MAX_CONCURRENT_HOSTS)
        val seenHosts = HashSet<String>(MAX_CONCURRENT_HOSTS)
        for (i in variants.indices) {
            if (picked.size >= MAX_CONCURRENT_HOSTS) break
            val url = variants[i].url
            if (!url.startsWith("http://", ignoreCase = true) && !url.startsWith("https://", ignoreCase = true)) continue
            if (isCoolingDown(variants[i], nowMs)) continue
            val host = runCatching { URI(url).host?.lowercase() }.getOrNull().orEmpty().ifEmpty { url }
            if (seenHosts.add(host)) {
                picked.add(i)
            }
        }
        return picked
    }

    /**
     * 并发竞速测通：最多同时探测 3 个不同主机，首个返回 2xx/206 的线路胜出并立刻取消其余探测。
     */
    suspend fun raceBestVariantIndex(
        variants: List<StreamEndpoint>,
        defaultIndex: Int,
    ): Int {
        if (variants.size <= 1 || hasRecentHealthy(variants)) {
            return pickFastVariantIndex(variants, defaultIndex)
        }
        val candidates = selectRaceCandidates(variants)
        if (candidates.size <= 1) {
            return pickFastVariantIndex(variants, defaultIndex)
        }
        return withContext(Dispatchers.IO) {
            val winner = CompletableDeferred<Int>()
            val activeCalls = java.util.Collections.synchronizedList(ArrayList<Call>(candidates.size))
            val result = try {
                withTimeoutOrNull(PROBE_TIMEOUT_MS + 300L) {
                    coroutineScope {
                        val jobs = candidates.map { idx ->
                            async {
                                val endpoint = variants[idx]
                                when (probeSingle(endpoint, activeCalls)) {
                                    true -> {
                                        // HTTP headers prove reachability only. Media3 records a real first frame.
                                        if (winner.complete(idx)) {
                                            synchronized(activeCalls) { activeCalls.forEach { runCatching { it.cancel() } } }
                                        }
                                    }
                                    false -> {
                                        if (!winner.isCompleted) {
                                            recordFailure(endpoint)
                                        }
                                    }
                                    null -> Unit
                                }
                            }
                        }
                        // 若全部失败则提前结束，不必干等超时
                        async {
                            jobs.forEach { it.join() }
                            winner.complete(-1)
                        }
                        winner.await()
                    }
                }
            } finally {
                synchronized(activeCalls) { activeCalls.forEach { runCatching { it.cancel() } } }
            }
            if (result != null && result in variants.indices) {
                PlaybackDiagCenter.recordEvent("RACE", "winner=#${result + 1}/${variants.size}")
                result
            } else {
                pickFastVariantIndex(variants, defaultIndex)
            }
        }
    }

    private fun probeSingle(
        endpoint: StreamEndpoint,
        activeCalls: MutableList<Call>,
    ): Boolean? {
        val request = endpoint.requestBuilder().header("Range", "bytes=0-4095").build()
        val call = probeClient.newCall(request)
        activeCalls.add(call)
        return try {
            call.execute().use { resp ->
                if (resp.isSuccessful || resp.code == 206) {
                    true
                } else if (call.isCanceled()) {
                    null
                } else {
                    false
                }
            }
        } catch (_: Exception) {
            if (call.isCanceled()) null else false
        }
    }
}
