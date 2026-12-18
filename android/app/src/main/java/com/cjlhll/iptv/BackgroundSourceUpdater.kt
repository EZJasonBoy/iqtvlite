package com.cjlhll.iptv

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

object BackgroundSourceUpdater {
    private const val TAG = "SourceRefresh"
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
                    val content = PlaylistDownload.fetch(
                        liveSource, Prefs.getActiveSource(context)?.userAgent.orEmpty(),
                        Prefs.getGlobalUserAgent(context), Prefs.getGlobalCustomHeaders(context),
                    )
                    if (content.isBlank()) return@withContext null
                    val playlist = M3uParser.parsePlaylist(content, liveSource)
                    if (playlist.channels.isEmpty()) return@withContext null
                    val groups = ChannelGrouper.group(playlist.channels)
                    if (!SourceStore.commitBackground(context, expectedVersion, liveSource, content)) return@withContext null
                    val detected = playlist.headerEpgUrl.orEmpty()
                    SourcePlaylistCache.put(context, liveSource, groups, detected)
                    if (detected.isNotBlank() && Prefs.getEpgSource(context).isBlank()) {
                        Prefs.persistDetectedEpgForActiveSource(context, detected, expectedVersion + 1)
                    }
                    PlaylistUpdate(liveSource, expectedVersion + 1, groups)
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
        val detected = fileName?.let { PlaylistCache.headerEpgUrl(context, it) }.orEmpty()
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
            if (result.isNetworkSuccess || result is EpgLoadResult.Alternate) _epgUpdated.emit(data)
            result
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "epg refresh failed: ${e.message}")
            null
        }
    }
}
