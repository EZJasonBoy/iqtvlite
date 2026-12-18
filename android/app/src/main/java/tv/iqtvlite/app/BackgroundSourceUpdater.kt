package tv.iqtvlite.app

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

    data class SingleSourceRefreshResult(
        val ok: Boolean,
        val channelCount: Int = 0,
        val isLocal: Boolean = false,
        val isActive: Boolean = false,
        val error: String? = null,
    )

    data class RefreshAllResult(
        val succeeded: Int,
        val totalRemote: Int,
        val activeUpdated: Boolean,
    )

    suspend fun refreshPlaylistUrgent(context: Context): Boolean {
        val update = refresh(context, Prefs.getLiveSource(context)) ?: return false
        _playlistUpdated.emit(update)
        return true
    }

    /**
     * 手动刷新指定单个节目源：
     * - 本地上传源直接返回 isLocal=true，不做网络请求；
     * - 活动源走原子 commitBackground 并实时通知播放器更新列表，不中断当前播放；
     * - 非活动源仅刷新该源磁盘缓存与 SourcePlaylistCache，不切走当前活动源。
     */
    suspend fun refreshSingleSource(context: Context, source: PlaylistSource): SingleSourceRefreshResult {
        val url = source.url.trim()
        if (url.isBlank()) return SingleSourceRefreshResult(ok = false, error = "empty url")
        if (PlaylistSources.isLocalSourceUrl(url)) {
            return SingleSourceRefreshResult(ok = false, isLocal = true)
        }
        val appContext = context.applicationContext
        return playlistRefreshMutex.withLock {
            withContext(Dispatchers.IO) {
                val expectedVersion = SourceStore.currentVersion(appContext)
                val activeAtStart = Prefs.getActiveSourceId(appContext) == source.id ||
                    Prefs.getLiveSource(appContext) == url
                try {
                    val content = PlaylistDownload.fetch(
                        url,
                        source.userAgent,
                        Prefs.getGlobalUserAgent(appContext),
                        Prefs.getGlobalCustomHeaders(appContext),
                    )
                    if (content.isBlank()) {
                        return@withContext SingleSourceRefreshResult(ok = false, isActive = activeAtStart, error = "empty response")
                    }
                    val playlist = M3uParser.parsePlaylist(content, url)
                    if (playlist.channels.isEmpty()) {
                        return@withContext SingleSourceRefreshResult(ok = false, isActive = activeAtStart, error = "no valid channels")
                    }
                    val groups = ChannelGrouper.group(playlist.channels)
                    val detected = playlist.headerEpgUrl.orEmpty()
                    val stillActive = activeAtStart &&
                        Prefs.getLiveSource(appContext) == url &&
                        SourceStore.currentVersion(appContext) == expectedVersion

                    if (stillActive && SourceStore.commitBackground(appContext, expectedVersion, url, content)) {
                        SourcePlaylistCache.put(appContext, url, groups, detected)
                        if (detected.isNotBlank() && Prefs.getEpgSource(appContext).isBlank()) {
                            SourceStore.withCatalogLock(appContext) {
                                Prefs.persistDetectedEpgForActiveSource(appContext, detected, expectedVersion + 1)
                            }
                        }
                        _playlistUpdated.emit(PlaylistUpdate(url, expectedVersion + 1, groups))
                        SingleSourceRefreshResult(ok = true, channelCount = groups.size, isActive = true)
                    } else {
                        val fileName = PlaylistCache.fileNameForSource(url)
                        if (!PlaylistCache.writeAtomic(appContext, fileName, content)) {
                            return@withContext SingleSourceRefreshResult(ok = false, isActive = false, error = "cache write failed")
                        }
                        SourcePlaylistCache.put(appContext, url, groups, detected)
                        if (detected.isNotBlank() && source.epgUrl.isBlank()) {
                            SourceStore.withCatalogLock(appContext) {
                                val currentList = Prefs.getSources(appContext)
                                val latest = currentList.firstOrNull { it.id == source.id }
                                if (latest != null && latest.epgUrl.isBlank()) {
                                    Prefs.saveCatalog(appContext, PlaylistSources.upsert(currentList, latest.copy(epgUrl = detected)))
                                }
                            }
                        }
                        SingleSourceRefreshResult(ok = true, channelCount = groups.size, isActive = false)
                    }
                } catch (e: kotlinx.coroutines.CancellationException) {
                    throw e
                } catch (e: Exception) {
                    Log.w(TAG, "single source refresh failed (${source.name}): ${e.message}")
                    SingleSourceRefreshResult(ok = false, isActive = activeAtStart, error = e.message)
                }
            }
        }
    }

    /** 刷新所有远程节目源：先热更新当前活动源，再静默刷新其余远程源缓存与抽屉内存快照。 */
    suspend fun refreshAllRemoteSources(context: Context): RefreshAllResult {
        val appContext = context.applicationContext
        val allSources = Prefs.getSources(appContext)
        val remoteSources = allSources.filterNot { PlaylistSources.isLocalSourceUrl(it.url) || it.url.isBlank() }
        if (remoteSources.isEmpty()) {
            val activeOk = refreshPlaylistUrgent(appContext)
            return RefreshAllResult(succeeded = if (activeOk) 1 else 0, totalRemote = 0, activeUpdated = activeOk)
        }
        val activeId = Prefs.getActiveSourceId(appContext)
        val ordered = remoteSources.sortedByDescending { it.id == activeId || it.url == Prefs.getLiveSource(appContext) }
        var okCount = 0
        var activeUpdated = false
        for (src in ordered) {
            val res = refreshSingleSource(appContext, src)
            if (res.ok) {
                okCount++
                if (res.isActive) activeUpdated = true
            }
        }
        return RefreshAllResult(succeeded = okCount, totalRemote = ordered.size, activeUpdated = activeUpdated)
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
                        SourceStore.withCatalogLock(context) {
                            Prefs.persistDetectedEpgForActiveSource(context, detected, expectedVersion + 1)
                        }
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
