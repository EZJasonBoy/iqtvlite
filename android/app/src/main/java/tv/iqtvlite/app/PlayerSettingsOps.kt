package tv.iqtvlite.app

import android.content.Context
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 设置页重逻辑操作收口（从 `VideoPlayerScreen` 巨型方法移出协程、IO 与状态变更代码，
 * 显著缩小 `VideoPlayerScreen` 字节码体积，消除冷启 ART 大方法 450ms 校验卡顿）。
 */
internal object PlayerSettingsOps {

    fun toggleSourceEnabled(
        context: Context,
        scope: CoroutineScope,
        sources: List<PlaylistSource>,
        id: String,
        appLanguage: AppLang,
        onSourcesUpdated: (List<PlaylistSource>) -> Unit,
        notify: (String) -> Unit,
    ) {
        val target = sources.firstOrNull { it.id == id } ?: return
        val visibleCount = sources.count { it.enabled }
        if (target.enabled && visibleCount <= 1) {
            notify(AppStrings.tr(appLanguage, "至少保留 1 个在频道列表显示的播放源", "Keep at least 1 visible source"))
            return
        }
        scope.launch {
            val nowEnabled = withContext(Dispatchers.IO) {
                SourceStore.withCatalogLock(context) {
                    val latest = Prefs.getSources(context)
                    val updated = PlaylistSources.toggleEnabled(latest, id)
                    Prefs.saveSources(context, updated, Prefs.getActiveSourceId(context))
                    Prefs.getSources(context).firstOrNull { it.id == id }?.enabled == true
                }
            }
            onSourcesUpdated(Prefs.getSources(context))
            notify(
                if (nowEnabled) {
                    AppStrings.tr(appLanguage, "已在频道列表显示「${target.name}」", "Showing \"${target.name}\" in channel list")
                } else {
                    AppStrings.tr(appLanguage, "已在频道列表隐藏「${target.name}」", "Hidden \"${target.name}\" in channel list")
                },
            )
        }
    }

    fun buildManualSourceToSave(
        sources: List<PlaylistSource>,
        editingId: String?,
        rawName: String,
        rawUrl: String,
        rawEpg: String,
    ): PlaylistSource? {
        val url = rawUrl.trim()
        if (url.isBlank()) return null
        val epg = rawEpg.trim()
        val existing = if (editingId != null) sources.firstOrNull { it.id == editingId } else null
        val finalName = rawName.trim().ifBlank {
            existing?.name ?: PlaylistSources.defaultNameForUrl(url, sources.size + 1)
        }
        return existing?.copy(
            name = finalName,
            url = url,
            epgUrl = epg,
        ) ?: PlaylistSource(
            id = PlaylistSources.newId(url, sources.map { it.id }.toSet()),
            name = finalName,
            url = url,
            epgUrl = epg,
            enabled = true,
        )
    }

    fun deleteSource(
        context: Context,
        scope: CoroutineScope,
        sources: List<PlaylistSource>,
        activeSourceId: String?,
        id: String,
        appLanguage: AppLang,
        onSwitchAndRemove: (PlaylistSource, String) -> Unit,
        onSourcesUpdated: (List<PlaylistSource>) -> Unit,
        notify: (String) -> Unit,
    ) {
        if (sources.size <= 1) {
            notify(AppStrings.tr(appLanguage, "至少保留 1 个播放源", "Keep at least 1 playlist source"))
            return
        }
        val targetName = sources.firstOrNull { it.id == id }?.name ?: id
        var updated = PlaylistSources.remove(sources, id)
        if (updated.none { it.enabled } && updated.isNotEmpty()) {
            updated = updated.mapIndexed { idx, s -> if (idx == 0) s.copy(enabled = true) else s }
        }
        val removedActive = activeSourceId == id
        val nextActive = if (removedActive) {
            updated.firstOrNull { it.enabled } ?: updated.firstOrNull()
        } else {
            updated.firstOrNull { it.id == activeSourceId }
        }
        if (removedActive && nextActive != null) {
            onSwitchAndRemove(nextActive, id)
        } else {
            scope.launch {
                withContext(Dispatchers.IO) {
                    SourceStore.withCatalogLock(context) {
                        val latest = Prefs.getSources(context)
                        var nextList = PlaylistSources.remove(latest, id)
                        if (nextList.none { it.enabled } && nextList.isNotEmpty()) {
                            nextList = nextList.mapIndexed { idx, s -> if (idx == 0) s.copy(enabled = true) else s }
                        }
                        Prefs.saveSources(context, nextList, Prefs.getActiveSourceId(context))
                    }
                }
                onSourcesUpdated(Prefs.getSources(context))
                notify(AppStrings.tr(appLanguage, "已删除播放源「$targetName」", "Deleted \"$targetName\""))
            }
        }
    }

    fun launchUpdateCheck(
        context: Context,
        scope: CoroutineScope,
        currentState: InlineUpdateState,
        previousJob: Job?,
        onStateChanged: (InlineUpdateState) -> Unit,
    ): Job? {
        if (currentState is InlineUpdateState.Checking || currentState is InlineUpdateState.Downloading) {
            return previousJob
        }
        previousJob?.cancel()
        onStateChanged(InlineUpdateState.Checking)
        return scope.launch {
            val info = runCatching { UpdateChecker.checkUpdateAndGetInfo(context) }.getOrNull()
            onStateChanged(
                when {
                    info == null -> InlineUpdateState.Failed(
                        messageZh = "检查更新失败，请检查网络连接",
                        messageEn = "Update check failed. Please check your network.",
                    )
                    info.hasUpdate -> InlineUpdateState.Available(info)
                    else -> InlineUpdateState.UpToDate(info.latestTag)
                }
            )
        }
    }

    fun launchUpdateDownload(
        context: Context,
        scope: CoroutineScope,
        currentState: InlineUpdateState,
        getCurrentState: () -> InlineUpdateState,
        previousJob: Job?,
        onStateChanged: (InlineUpdateState) -> Unit,
    ): Job? {
        val info = when (currentState) {
            is InlineUpdateState.Available -> currentState.info
            is InlineUpdateState.Failed -> currentState.info
            else -> null
        } ?: return previousJob
        if (currentState is InlineUpdateState.Downloading) return previousJob
        previousJob?.cancel()
        onStateChanged(InlineUpdateState.Downloading(info, 0))
        return scope.launch {
            var lastPct = 0
            val file = runCatching {
                ApkDownloader.downloadWithProgress(context, info.downloadUrl) { progress ->
                    val pct = (progress.progress * 100f).toInt().coerceIn(0, 100)
                    if (pct != lastPct) {
                        lastPct = pct
                        scope.launch(Dispatchers.Main) {
                            if (getCurrentState() is InlineUpdateState.Downloading) {
                                onStateChanged(InlineUpdateState.Downloading(info, pct))
                            }
                        }
                    }
                }
            }.getOrNull()
            if (file != null) {
                onStateChanged(InlineUpdateState.Available(info))
                if (!ApkDownloader.installApk(context, file)) {
                    onStateChanged(
                        InlineUpdateState.Failed(
                            messageZh = "调起系统安装器失败，请检查安装未知应用权限",
                            messageEn = "Failed to launch installer. Check unknown-sources permission.",
                            info = info,
                        )
                    )
                }
            } else {
                onStateChanged(
                    InlineUpdateState.Failed(
                        messageZh = "安装包下载失败，请稍后重试",
                        messageEn = "Download failed. Please retry.",
                        info = info,
                    )
                )
            }
        }
    }

    fun refreshSingleSource(
        context: Context,
        scope: CoroutineScope,
        target: PlaylistSource,
        refreshingSourceIds: MutableSet<String>,
        appLanguage: AppLang,
        onSourcesUpdated: (List<PlaylistSource>) -> Unit,
        notify: (String) -> Unit,
    ) {
        if (PlaylistSources.isLocalSourceUrl(target.url)) {
            notify(AppStrings.tr(appLanguage, "本地上传列表不支持在线更新", "Local uploaded playlist cannot be refreshed online"))
            return
        }
        if (!refreshingSourceIds.add(target.id)) {
            notify(AppStrings.tr(appLanguage, "「${target.name}」正在更新中…", "\"${target.name}\" is already updating…"))
            return
        }
        notify(AppStrings.tr(appLanguage, "正在更新「${target.name}」…", "Updating \"${target.name}\"…"))
        scope.launch {
            try {
                val res = BackgroundSourceUpdater.refreshSingleSource(context, target)
                onSourcesUpdated(Prefs.getSources(context))
                val msg = when {
                    res.isLocal -> AppStrings.tr(appLanguage, "本地上传列表不支持在线更新", "Local uploaded playlist cannot be refreshed online")
                    res.ok -> AppStrings.tr(
                        appLanguage,
                        "「${target.name}」已更新（共 ${res.channelCount} 个频道）",
                        "\"${target.name}\" updated (${res.channelCount} channels)",
                    )
                    else -> AppStrings.tr(
                        appLanguage,
                        "「${target.name}」更新失败：${res.error ?: "网络异常"}",
                        "Failed to update \"${target.name}\": ${res.error ?: "Network error"}",
                    )
                }
                notify(msg)
                Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
            } finally {
                refreshingSourceIds.remove(target.id)
            }
        }
    }

    @OptIn(UnstableApi::class)
    fun applyAudioBoostPct(
        context: Context,
        pct: Int,
        audioProcessor: AudioSyncBoostProcessor,
        audioOutputRoute: AudioOutputRoute,
        player: ExoPlayer?,
        hasCatchup: Boolean,
        playerUsesSoftVideo: Boolean,
        appLanguage: AppLang,
        syncAudioProcessorConfig: (Boolean) -> Unit,
        rebuildPlayer: (Boolean) -> Unit,
        notify: (String) -> Unit,
    ) {
        val prevActive = audioProcessor.currentDelayMs() != 0 || audioProcessor.currentBoostPct() != AudioPcmMath.DEFAULT_BOOST_PCT
        Prefs.setAudioBoostPct(context, pct)
        val nextActive = Prefs.getAudioDelayMs(context, audioOutputRoute) != 0 || pct != AudioPcmMath.DEFAULT_BOOST_PCT
        val canSeekFlush = player != null && (hasCatchup || player.isCurrentMediaItemSeekable)
        val activeToggled = prevActive != nextActive
        syncAudioProcessorConfig(canSeekFlush && activeToggled)
        if (player != null && activeToggled) {
            if (canSeekFlush) {
                runCatching {
                    if (hasCatchup) player.seekTo(player.currentPosition) else player.seekToDefaultPosition()
                }
            } else {
                rebuildPlayer(playerUsesSoftVideo)
            }
        }
        notify(AppStrings.tr(appLanguage, "音量增益已调整为 $pct%", "Audio volume boost: $pct%"))
    }

    @OptIn(UnstableApi::class)
    fun applyAudioDelayMs(
        context: Context,
        delay: Int,
        audioProcessor: AudioSyncBoostProcessor,
        audioOutputRoute: AudioOutputRoute,
        player: ExoPlayer?,
        hasCatchup: Boolean,
        playerUsesSoftVideo: Boolean,
        appLanguage: AppLang,
        syncAudioProcessorConfig: (Boolean) -> Unit,
        rebuildPlayer: (Boolean) -> Unit,
        notify: (String) -> Unit,
    ) {
        val prevDelay = audioProcessor.currentDelayMs()
        val prevActive = prevDelay != 0 || audioProcessor.currentBoostPct() != AudioPcmMath.DEFAULT_BOOST_PCT
        Prefs.setAudioDelayMs(context, audioOutputRoute, delay)
        val nextActive = delay != 0 || audioProcessor.currentBoostPct() != AudioPcmMath.DEFAULT_BOOST_PCT
        val canSeekFlush = player != null && (hasCatchup || player.isCurrentMediaItemSeekable)
        val activeToggled = prevActive != nextActive
        val delayChanged = prevDelay != delay
        if (player != null && (activeToggled || delayChanged)) {
            if (canSeekFlush) {
                syncAudioProcessorConfig(true)
                runCatching {
                    if (hasCatchup) player.seekTo(player.currentPosition) else player.seekToDefaultPosition()
                }
            } else if (activeToggled) {
                syncAudioProcessorConfig(true)
                rebuildPlayer(playerUsesSoftVideo)
            } else {
                // 不可 seek 的直播流上仅按增量修补，不累加偏移且不中断画面
                syncAudioProcessorConfig(false)
            }
        } else {
            syncAudioProcessorConfig(false)
        }
        notify(
            AppStrings.tr(
                appLanguage,
                "${audioOutputRoute.localizedLabel(appLanguage)}延迟：$delay ms",
                "${audioOutputRoute.localizedLabel(appLanguage)} delay: $delay ms",
            ),
        )
    }
}
