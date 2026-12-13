package com.cjlhll.iptv

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request

object BackgroundSourceUpdater {
    private const val TAG = "SourceRefresh"
    // t50: revert the t42/t46 8s/12s defers — t45 showed it moved the CPU spike into the user-browsing
    // window. Refresh immediately on IO (independent coroutines); the small EPG stagger only stops the
    // two parses colliding at t=0.
    private const val PLAYLIST_STARTUP_DELAY_MS = 0L
    private const val EPG_STARTUP_DELAY_MS = 1_500L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient = NetUtil.ipv4OkHttpClient
    private val playlistRefreshMutex = Mutex()

    data class PlaylistUpdate(val source: String, val version: Long, val groups: List<ChannelGroup>) {
        fun current(context: Context) = source == Prefs.getLiveSource(context) && version == SourceStore.currentVersion(context)
    }
    private val _playlistUpdated = MutableSharedFlow<PlaylistUpdate>(extraBufferCapacity = 1)
    val playlistUpdated: SharedFlow<PlaylistUpdate> = _playlistUpdated.asSharedFlow()

    private val _epgUpdated = MutableSharedFlow<EpgData>(extraBufferCapacity = 1)
    val epgUpdated: SharedFlow<EpgData> = _epgUpdated.asSharedFlow()

    suspend fun refreshPlaylistUrgent(context: Context): Boolean {
        val update = refresh(context, Prefs.getLiveSource(context)) ?: return false
        _playlistUpdated.emit(update)
        return true
    }

    // Recovery consumes its own result directly, so it cannot also trigger a background re-prepare.
    suspend fun refresh(context: Context, liveSource: String): PlaylistUpdate? {
        if (liveSource.isBlank()) return null
        return playlistRefreshMutex.withLock {
            withContext(Dispatchers.IO) {
                val expectedVersion = SourceStore.currentVersion(context)
                if (liveSource != Prefs.getLiveSource(context)) return@withContext null
                try {
                    if (PlaylistSources.isLocalSourceUrl(liveSource)) {
                        val fileName = PlaylistCache.fileNameForSource(liveSource)
                        val content = PlaylistCache.read(context, fileName) ?: return@withContext null
                        val groups = ChannelGrouper.group(M3uParser.parse(content, liveSource))
                        return@withContext if (groups.isEmpty()) null else PlaylistUpdate(liveSource, expectedVersion, groups)
                    }
                    val activeUa = Prefs.getActiveSource(context)?.userAgent?.trim().orEmpty()
                        .ifBlank { Prefs.getGlobalUserAgent(context).trim() }
                        .ifBlank { HttpStreamAddress.DEFAULT_USER_AGENT }
                    val reqBuilder = Request.Builder().url(liveSource)
                    HttpStreamAddress.normalizeUserAgent(activeUa)?.let { reqBuilder.header("User-Agent", it) }
                    for ((k, v) in PlaylistSources.parseCustomHeaders(Prefs.getGlobalCustomHeaders(context))) {
                        if (!k.equals("User-Agent", ignoreCase = true)) {
                            reqBuilder.header(k, v)
                        }
                    }
                    val request = reqBuilder.build()
                    httpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            Log.w(TAG, "playlist download failed code=${response.code}")
                            return@withContext null
                        }
                        val content = response.body?.string()
                        if (content.isNullOrBlank()) {
                            Log.w(TAG, "playlist download empty body")
                            return@withContext null
                        }
                        val parsed = M3uParser.parse(content, liveSource)
                        if (parsed.isEmpty()) return@withContext null
                        val groups = ChannelGrouper.group(parsed)
                        if (!SourceStore.commitBackground(context, expectedVersion, liveSource, content)) return@withContext null
                        if (Prefs.getEpgSource(context).isBlank()) {
                            val detected = HttpStreamAddress.extractM3uExtras(content).headerEpgUrl.orEmpty()
                            if (detected.isNotBlank()) {
                                Prefs.persistDetectedEpgForActiveSource(context, detected, expectedVersion + 1)
                            }
                        }
                        PlaylistUpdate(liveSource, expectedVersion + 1, groups)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "playlist refresh failed: ${e.message}")
                    null
                }
            }
        }
    }

    /** 当用户未配置 EPG 且播放列表头也未声明 EPG 时使用的内置默认兜底源。 */
    const val DEFAULT_FALLBACK_EPG_URL = "https://epg.laobaitv.net"

    internal fun selectEffectiveEpgUrl(configured: String?, detected: String?): String {
        val c = configured?.trim().orEmpty()
        if (c.isNotEmpty()) return c
        val d = detected?.trim().orEmpty()
        if (d.isNotEmpty()) return d
        return DEFAULT_FALLBACK_EPG_URL
    }

    /** 校验某次 EPG 拉取目标是否仍与当前生效 EPG 一致（含空配置时的内置默认兜底源）。 */
    fun isEffectiveEpgMatch(context: Context, epgSource: String): Boolean {
        val configured = Prefs.getEpgSource(context).trim()
        return if (configured.isNotBlank()) configured == epgSource else epgSource == DEFAULT_FALLBACK_EPG_URL
    }

    /**
     * 读取当前生效 EPG 地址：
     * 1. 优先用户手动配置的 EPG；
     * 2. 其次从当前已缓存播放列表的 `#EXTM3U` 头自动识别并写回；
     * 3. 均未配置时回退内置默认兜底源（不覆盖用户空配置，以便后续换入带 EPG 的列表时自动优先）。
     */
    fun resolveOrDetectEpgSource(context: Context): String {
        val version = SourceStore.currentVersion(context)
        val current = Prefs.getEpgSource(context).trim()
        if (current.isNotBlank()) return current
        val fileName = Prefs.getPlaylistFileName(context)
            ?: Prefs.getLiveSource(context).takeIf { it.isNotBlank() }?.let { PlaylistCache.fileNameForSource(it) }
        val cached = if (fileName != null) PlaylistCache.read(context, fileName).orEmpty() else ""
        val detected = if (cached.isNotBlank()) {
            HttpStreamAddress.extractM3uExtras(cached).headerEpgUrl.orEmpty().trim()
        } else ""
        if (detected.isNotBlank()) {
            Prefs.persistDetectedEpgForActiveSource(context, detected, version)
            return Prefs.getEpgSource(context).ifBlank { DEFAULT_FALLBACK_EPG_URL }
        }
        return DEFAULT_FALLBACK_EPG_URL
    }

    suspend fun refreshEpg(context: Context, epgSource: String): EpgLoadResult? {
        return try {
            val result = EpgRepository.loadStructured(context, epgSource, forceRefresh = true)
            val data = result.dataOrNull
            if (data == null || !isEffectiveEpgMatch(context, epgSource)) return null
            if (result.isNetworkSuccess) Prefs.setLastEpgUpdateTime(context, System.currentTimeMillis())
            if (result.isNetworkSuccess || result is EpgLoadResult.Alternate) _epgUpdated.emit(data)
            result
        } catch (e: Exception) {
            Log.w(TAG, "epg refresh failed: ${e.message}")
            null
        }
    }
}
