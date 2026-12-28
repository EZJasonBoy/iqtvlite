package tv.iqtvlite.app

import android.content.Context
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@OptIn(UnstableApi::class)
internal class PlayerSettingsRuntime(
    val settingsOverlay: PlayerOverlay.Settings?,
    val captureRequest: Pair<RemoteAction, Boolean>?,
    val playingGroupIndex: Int,
    val playingGroup: ChannelGroup?,
    val currentChannel: Channel?,
    val channelGroups: List<ChannelGroup>,
    val filteredChannels: List<Channel>,
    val activeGroupConfig: Prefs.SourceGroupConfig,
    val recentCount: Int,
    val audioSummaryText: String?,
    val audioTracks: List<AudioTrackUi.Raw>,
    val player: ExoPlayer?,
    val hasCatchup: Boolean,
    val playerUsesSoftVideo: Boolean,
    val hasRebuildTarget: Boolean,
    val audioProcessor: AudioSyncBoostProcessor,
)

internal class PlayerSettingsHostCallbacks(
    val resolveChannelDecoderKey: (Channel?) -> String,
    val selectedLiveNow: () -> Channel,
    val switchToSource: (PlaylistSource, Boolean, String?) -> Unit,
    val requestManualEpg: () -> Unit,
    val rebuildPlayer: (Boolean) -> Unit,
    val clearPcmFallback: () -> Unit,
    val resetAudioOnlyAndApply: () -> Unit,
    val handleWebStateSynced: () -> Unit,
    val handleWebPushSource: (String, String) -> Unit,
    val handleWebPlayChannel: (String) -> Unit,
    val getUpdateJob: () -> Job?,
    val setUpdateJob: (Job?) -> Unit,
)

/**
 * 播放器设置抽屉完整宿主（从 `VideoPlayerScreen` 与 `PlayerLayers` 彻底剥离，
 * 消除 `VideoPlayerScreen$lambda` 65+ 捕获参数与 150KB+ JIT stack map 开销）。
 */
@OptIn(UnstableApi::class)
@Composable
internal fun PlayerSettingsHost(
    context: Context,
    scope: CoroutineScope,
    prefs: PlayerPrefsState,
    uiController: PlayerUiController,
    remoteCbs: RemoteCallbacks,
    runtime: PlayerSettingsRuntime,
    callbacks: PlayerSettingsHostCallbacks,
) {
    val settingsDrawerOpen = runtime.settingsOverlay != null

    LaunchedEffect(settingsDrawerOpen) {
        if (!settingsDrawerOpen) {
            prefs.settingsNotice = null
            if (prefs.inlineUpdateState is InlineUpdateState.UpToDate || prefs.inlineUpdateState is InlineUpdateState.Failed) {
                prefs.inlineUpdateState = InlineUpdateState.Idle
            }
        }
    }

    LaunchedEffect(prefs.settingsNoticeSeq) {
        if (prefs.settingsNotice != null) {
            delay(3000L)
            prefs.settingsNotice = null
        }
    }

    var keepMountedForExit by remember { mutableStateOf(false) }
    LaunchedEffect(settingsDrawerOpen) {
        if (settingsDrawerOpen) {
            keepMountedForExit = true
        } else if (keepMountedForExit) {
            delay(PlayerPollingPolicy.SETTINGS_EXIT_UNMOUNT_DELAY_MS)
            keepMountedForExit = false
        }
    }
    if (!settingsDrawerOpen && !keepMountedForExit) return

    val logoCacheSummary by produceState(initialValue = "", settingsDrawerOpen, prefs.logoCacheTick, prefs.appLanguage) {
        value = if (settingsDrawerOpen) {
            val s = LogoLoader.stats(context)
            if (prefs.appLanguage == AppLang.EN) {
                "Mem ${s.memoryEntries} · Disk ${s.diskFiles} / ${s.diskBytes / 1024} KB"
            } else {
                "内存 ${s.memoryEntries} 条 · 磁盘 ${s.diskFiles} 个 / ${s.diskBytes / 1024} KB"
            }
        } else ""
    }

    val lastUpdateSummary = remember(settingsDrawerOpen, prefs.autoUpdateTick, prefs.appLanguage) {
        if (!settingsDrawerOpen) "" else {
            val now = System.currentTimeMillis()
            val epg = AutoUpdateConfig.lastSuccessLabel(Prefs.getLastEpgUpdateTime(context), now, prefs.appLanguage)
            val pl = AutoUpdateConfig.lastSuccessLabel(Prefs.getPlaylistLastSuccess(context), now, prefs.appLanguage)
            if (prefs.appLanguage == AppLang.EN) {
                "Last updated: Playlist $pl · EPG $epg"
            } else {
                "上次更新：播放列表 $pl · EPG $epg"
            }
        }
    }

    val allGroupNames = remember(runtime.channelGroups) {
        ChannelGrouper.allRawGroupNames(runtime.channelGroups)
    }
    val channelDecoderOverride = remember(runtime.currentChannel, runtime.channelGroups, prefs.channelDecoderVersion) {
        Prefs.getChannelDecoderOverride(context, callbacks.resolveChannelDecoderKey(runtime.currentChannel))
    }

    val state = SettingsUiState(
        visible = settingsDrawerOpen,
        page = runtime.settingsOverlay?.page,
        picker = runtime.settingsOverlay?.picker,
        rootFocusIndex = runtime.settingsOverlay?.rootFocusIndex ?: 0,
        language = prefs.appLanguage,
        uiScale = prefs.uiScale,
        infoOkMode = prefs.infoOkMode,
        playbackBufferMin = prefs.playbackBufferMin,
        qualityMenuEnabled = runtime.playingGroup?.variants?.size?.let { it > 1 } == true,
        recentCount = runtime.recentCount,
        logoCacheSummary = logoCacheSummary,
        logoPrefetchEnabled = prefs.logoPrefetchEnabled,
        logoLoadEnabled = prefs.logoLoadEnabled,
        audioSummary = runtime.audioSummaryText,
        audioEntryLabel = AudioTrackUi.entryLabel(runtime.audioTracks, prefs.appLanguage),
        audioSelectable = AudioTrackUi.canSelect(runtime.audioTracks),
        zapPreconnectEnabled = prefs.zapPreconnectEnabled,
        multicastPrewarmEnabled = prefs.multicastPrewarmEnabled,
        jingcaiExperiment = prefs.jingcaiExperiment,
        remoteBindings = remoteCbs.remoteBindings,
        remoteDigits = prefs.remoteHabits.digits,
        remoteInvertUpDown = prefs.remoteHabits.invertUpDown,
        captureRequest = runtime.captureRequest,
        autoUpdatePlaylist = prefs.autoUpdatePlaylist,
        autoUpdateEpg = prefs.autoUpdateEpg,
        lastUpdateSummary = lastUpdateSummary,
        sources = prefs.sources,
        activeSourceId = prefs.activeSourceId,
        globalUserAgent = prefs.globalUserAgent,
        globalCustomHeaders = prefs.globalCustomHeaders,
        autoCheckUpdate = prefs.autoCheckUpdate,
        updateState = prefs.inlineUpdateState,
        notice = prefs.settingsNotice,
        autoStartOnBoot = prefs.autoStartOnBoot,
        resumeLastChannel = prefs.resumeLastChannel,
        homePipEnabled = prefs.homePipEnabled,
        doubleBackExitEnabled = prefs.doubleBackExitEnabled,
        epgRetentionDays = prefs.epgRetentionDays,
        epgUpdateOnPlaylistChange = prefs.epgUpdateOnPlaylistChange,
        epgEnabled = prefs.epgEnabled,
        drawerEpgMode = prefs.drawerEpgMode,
        uiTransparencyPct = prefs.uiTransparencyPct,
        infoPanelTimeoutSec = prefs.infoPanelTimeoutSec,
        showInfoOnZap = prefs.showInfoOnZap,
        showClockInPlayer = prefs.showClockInPlayer,
        showExactResolution = prefs.showExactResolution,
        showFavoritesGroup = prefs.showFavoritesGroup,
        showAllChannelsGroup = prefs.showAllChannelsGroup,
        videoDecoderMode = prefs.videoDecoderMode,
        videoAspectMode = prefs.videoAspectMode,
        perfHudEnabled = prefs.perfHudEnabled,
        rebuildOn4kZap = prefs.rebuildOn4kZap,
        defaultSubtitlesEnabled = prefs.defaultSubtitlesEnabled,
        subtitlePreferredLang = prefs.subtitlePreferredLang,
        allGroupNames = allGroupNames,
        activeGroupConfig = runtime.activeGroupConfig,
        ipStackPreference = prefs.ipStackPreference,
        dnsMode = prefs.dnsMode,
        epgOffsetMinutes = prefs.epgOffsetMinutes,
        currentChannelTitle = runtime.playingGroup?.displayTitle ?: runtime.currentChannel?.title.orEmpty(),
        channelDecoderOverride = channelDecoderOverride,
        autoFrameRateEnabled = prefs.autoFrameRateEnabled,
        audioOutputRoute = prefs.audioOutputRoute,
        audioPassthroughMode = prefs.audioPassthroughMode,
        audioDecoderMode = prefs.audioDecoderMode,
        audioBoostPct = prefs.audioBoostPct,
        audioDelayMs = prefs.audioDelayMs,
        sleepTimerRemainingLabel = if (prefs.sleepTimerRemainingMs > 0L) {
            SleepTimerPolicy.formatRemaining(prefs.sleepTimerRemainingMs, prefs.appLanguage)
        } else {
            ""
        },
        sleepTimerMinutes = prefs.sleepTimerMinutes,
        webuiBackgroundEnabled = prefs.webuiBackgroundEnabled,
    )

    val actions = SettingsActions(
        onOpenPage = { uiController.openSettingsPage(it) },
        onOpenPicker = { uiController.openSettingsPicker(it) },
        onClosePicker = { uiController.closeSettingsPicker() },
        onBackToRoot = { uiController.settingsBackToRoot() },
        onRootFocusChanged = { uiController.setSettingsRootFocus(it) },
        onClose = { uiController.closeSettings() },
        onSelectLanguage = { nextLang ->
            prefs.appLanguage = nextLang
            Prefs.setAppLanguage(context, nextLang)
            AppStrings.set(nextLang)
            prefs.notifySettings(AppStrings.tr(nextLang, "语言已切换为简体中文", "Language set to English"))
        },
        onSelectUiScale = { preset ->
            prefs.uiScale = preset
            Prefs.setUiScale(context, preset)
            prefs.notifySettings(
                AppStrings.tr(prefs.appLanguage, "界面大小已切换为「${preset.localizedLabel(prefs.appLanguage)}」", "UI size: ${preset.localizedLabel(prefs.appLanguage)}"),
            )
        },
        onSelectInfoOkMode = { mode ->
            Prefs.setInfoOkMode(context, mode)
            prefs.infoOkMode = mode
        },
        onSelectPlaybackBuffer = { tier ->
            Prefs.setPlaybackBufferMin(context, tier)
            prefs.playbackBufferMin = tier
            prefs.notifySettings(
                AppStrings.tr(prefs.appLanguage, "起播缓冲：${LoadControlTuning.tierLabel(tier, prefs.appLanguage)}（下次切台生效）", "Buffer: ${LoadControlTuning.tierLabel(tier, prefs.appLanguage)} (next tune)"),
            )
        },
        onSelectJingcaiExperiment = { mode ->
            Prefs.setJingcaiExperiment(context, mode.id)
            prefs.jingcaiExperiment = mode
            prefs.notifySettings(
                AppStrings.tr(prefs.appLanguage, "码流兼容模式：${mode.localizedLabel(prefs.appLanguage)}（重新选台生效）", "Stream mode: ${mode.localizedLabel(prefs.appLanguage)} (next tune)"),
            )
        },
        onSelectPlaylistInterval = { iv ->
            prefs.autoUpdatePlaylist = iv
            Prefs.setAutoUpdatePlaylist(context, iv)
        },
        onSelectEpgInterval = { iv ->
            prefs.autoUpdateEpg = iv
            Prefs.setAutoUpdateEpg(context, iv)
        },
        onSelectRemoteUpDown = { habit ->
            val chKeys = RemoteBindings.deriveChannelKeysEnabled(remoteCbs.remoteBindings)
            val updated = RemoteBindings.applyUpDownHabit(remoteCbs.remoteBindings, habit, chKeys)
            Prefs.setRemoteUpDown(context, habit)
            remoteCbs.onBindingsChanged(updated)
        },
        onToggleRemoteInvertUpDown = { enabled ->
            Prefs.setRemoteInvertUpDown(context, enabled)
            prefs.remoteHabits = prefs.remoteHabits.copy(invertUpDown = enabled)
            remoteCbs.onRemoteSettingsChanged(prefs.remoteHabits)
            prefs.notifySettings(
                if (enabled) {
                    AppStrings.tr(prefs.appLanguage, "已反转上下键换台：↑ 频道号+1，↓ 频道号-1", "Inverted channel zap: Up = +1, Down = -1")
                } else {
                    AppStrings.tr(prefs.appLanguage, "已恢复默认换台方向：↑ 频道号-1，↓ 频道号+1", "Default channel zap: Up = -1, Down = +1")
                },
            )
        },
        onSelectRemoteOk = { habit ->
            var updated = RemoteBindings.applyOkHabit(remoteCbs.remoteBindings, habit)
            val hasSettingsKey = updated.firstOrNull { it.action == RemoteAction.OPEN_SETTINGS }
                ?.let { it.shortPressKeycodes.isNotEmpty() || it.longPressKeycodes.isNotEmpty() } == true
            if (habit == RemoteHabits.Ok.OPEN_DRAWER && !hasSettingsKey) {
                updated = RemoteBindings.bind(
                    updated,
                    RemoteAction.OPEN_SETTINGS,
                    RemoteBindings.KEY_DPAD_CENTER,
                    longPress = true,
                )
                prefs.notifySettings(
                    AppStrings.tr(
                        prefs.appLanguage,
                        "已自动绑定 [长按 OK] 打开设置（也可按菜单键）",
                        "Bound [Long OK] to Settings (or press Menu)",
                    ),
                )
            }
            Prefs.setRemoteOk(context, habit)
            remoteCbs.onBindingsChanged(updated)
        },
        onSelectRemoteDigits = { habit ->
            Prefs.setRemoteDigits(context, habit)
            prefs.remoteHabits = prefs.remoteHabits.copy(digits = habit)
            remoteCbs.onRemoteSettingsChanged(prefs.remoteHabits)
        },
        onSourceConfigClick = { uiController.openSettingsPicker("web_qr") },
        onSwitchSource = { src -> callbacks.switchToSource(src, true, null) },
        onToggleSourceEnabled = { id ->
            PlayerSettingsOps.toggleSourceEnabled(
                context = context,
                scope = scope,
                sources = prefs.sources,
                id = id,
                appLanguage = prefs.appLanguage,
                onSourcesUpdated = { prefs.sources = it },
                notify = prefs::notifySettings,
            )
        },
        onSelectGlobalUserAgent = { ua ->
            Prefs.setGlobalUserAgent(context, ua)
            prefs.globalUserAgent = ua
            val label = ua.ifBlank { AppStrings.tr(prefs.appLanguage, "自动", "Auto") }
            prefs.notifySettings(
                AppStrings.tr(prefs.appLanguage, "全局 User-Agent：$label（下次切台生效）", "Global User-Agent: $label (next tune)"),
            )
        },
        onClearGlobalCustomHeaders = {
            Prefs.setGlobalCustomHeaders(context, "")
            prefs.globalCustomHeaders = ""
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "已清空全部全局自定义 Header", "Cleared global custom headers"))
        },
        onSaveManualSource = { editingId, rawName, rawUrl, rawEpg ->
            PlayerSettingsOps.buildManualSourceToSave(prefs.sources, editingId, rawName, rawUrl, rawEpg)?.let {
                callbacks.switchToSource(it, false, null)
            }
        },
        onDeleteSource = { id ->
            PlayerSettingsOps.deleteSource(
                context = context,
                scope = scope,
                sources = prefs.sources,
                activeSourceId = prefs.activeSourceId,
                id = id,
                appLanguage = prefs.appLanguage,
                onSwitchAndRemove = { next, rmId -> callbacks.switchToSource(next, false, rmId) },
                onSourcesUpdated = { prefs.sources = it },
                notify = prefs::notifySettings,
            )
        },
        onSaveGlobalCustomHeaders = { raw ->
            val normalized = PlaylistSources.formatCustomHeaders(PlaylistSources.parseCustomHeaders(raw))
            Prefs.setGlobalCustomHeaders(context, normalized)
            prefs.globalCustomHeaders = normalized
            val count = PlaylistSources.parseCustomHeaders(normalized).size
            prefs.notifySettings(
                if (count == 0) {
                    AppStrings.tr(prefs.appLanguage, "已清空全部全局自定义 Header", "Cleared global custom headers")
                } else {
                    AppStrings.tr(prefs.appLanguage, "已保存 $count 条全局自定义 Header", "Saved $count global custom headers")
                },
            )
        },
        onQualityMenuClick = { uiController.openQualityDialog(runtime.playingGroupIndex) },
        onToggleAutoCheckUpdate = { enabled ->
            prefs.autoCheckUpdate = enabled
            Prefs.setAutoCheckUpdateEnabled(context, enabled)
            prefs.notifySettings(
                if (enabled) AppStrings.tr(prefs.appLanguage, "已开启启动时自动检查更新", "Auto-check updates enabled")
                else AppStrings.tr(prefs.appLanguage, "已关闭启动时自动检查更新", "Auto-check updates disabled")
            )
        },
        onCheckUpdateClick = {
            callbacks.setUpdateJob(
                PlayerSettingsOps.launchUpdateCheck(
                    context = context,
                    scope = scope,
                    currentState = prefs.inlineUpdateState,
                    previousJob = callbacks.getUpdateJob(),
                    onStateChanged = { prefs.inlineUpdateState = it },
                )
            )
        },
        onDownloadUpdateClick = {
            callbacks.setUpdateJob(
                PlayerSettingsOps.launchUpdateDownload(
                    context = context,
                    scope = scope,
                    currentState = prefs.inlineUpdateState,
                    getCurrentState = { prefs.inlineUpdateState },
                    previousJob = callbacks.getUpdateJob(),
                    onStateChanged = { prefs.inlineUpdateState = it },
                )
            )
        },
        onOpenRecent = { uiController.openRecentDialog() },
        onRefreshLogos = {
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "正在刷新当前组台标…", "Refreshing logos…"))
            scope.launch {
                LogoLoader.refreshGroup(context, runtime.filteredChannels, LogoLoader.CANONICAL_WIDTH_PX, LogoLoader.CANONICAL_HEIGHT_PX)
                prefs.logoCacheTick++
                prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "已刷新当前组台标", "Logos refreshed"))
            }
        },
        onClearLogoCache = {
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "正在清理台标缓存…", "Clearing logo cache…"))
            scope.launch {
                LogoLoader.clearAll(context)
                prefs.logoCacheTick++
                prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "台标缓存已清理", "Logo cache cleared"))
            }
        },
        onToggleLogoPrefetch = { enabled ->
            prefs.logoPrefetchEnabled = enabled
            Prefs.setLogoPrefetchEnabled(context, enabled)
        },
        onToggleLogoLoad = { enabled ->
            prefs.logoLoadEnabled = enabled
            Prefs.setLogoLoadEnabled(context, enabled)
            LogoLoader.setLogoLoadEnabledRuntime(enabled)
            if (!enabled) LogoLoader.clearMemory()
        },
        onToggleZapPreconnect = {
            val next = !prefs.zapPreconnectEnabled
            Prefs.setZapPreconnectEnabled(context, next)
            prefs.zapPreconnectEnabled = next
            if (!next) ZapPreconnect.cancel()
        },
        onToggleMulticastPrewarm = {
            val next = !prefs.multicastPrewarmEnabled
            Prefs.setMulticastPrewarmEnabled(context, next)
            prefs.multicastPrewarmEnabled = next
            if (!next) MulticastPrewarm.cancel()
        },
        onAudioTrackClick = {
            if (!AudioTrackUi.canSelect(runtime.audioTracks)) {
                prefs.notifySettings(
                    if (runtime.audioTracks.isEmpty()) {
                        AppStrings.tr(prefs.appLanguage, "当前频道没有音轨", "No audio tracks")
                    } else {
                        AppStrings.tr(prefs.appLanguage, "当前频道只有 1 条音轨", "Only 1 audio track")
                    },
                )
            } else {
                uiController.openAudioDialog()
            }
        },
        onToggleRemoteChannelKeys = {
            val next = !RemoteBindings.deriveChannelKeysEnabled(remoteCbs.remoteBindings)
            val updated = RemoteBindings.applyChannelKeysHabit(remoteCbs.remoteBindings, next)
            Prefs.setRemoteChannelKeys(context, next)
            remoteCbs.onBindingsChanged(updated)
        },
        onStartCapture = { action, longPress -> uiController.startCapture(action, longPress) },
        onClearBinding = { action, longPress ->
            val updated = RemoteBindings.clearBinding(remoteCbs.remoteBindings, action, longPress)
            remoteCbs.onBindingsChanged(updated)
            uiController.cancelCapture()
            val modeLabel = if (longPress) {
                AppStrings.tr(prefs.appLanguage, "长按", "long press")
            } else {
                AppStrings.tr(prefs.appLanguage, "短按", "short press")
            }
            prefs.notifySettings(
                AppStrings.tr(prefs.appLanguage, "已清除「${action.localizedLabel(prefs.appLanguage)}」$modeLabel 绑定", "Cleared \"${action.localizedLabel(prefs.appLanguage)}\" ($modeLabel)"),
            )
        },
        onCancelCapture = { uiController.cancelCapture() },
        onResetRemoteBindings = {
            Prefs.resetRemoteSettings(context)
            prefs.remoteHabits = RemoteHabits.DEFAULT
            remoteCbs.onRemoteSettingsChanged(prefs.remoteHabits)
            remoteCbs.onBindingsChanged(RemoteBindings.DEFAULT)
            uiController.cancelCapture()
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "已恢复默认遥控配置", "Restored default remote bindings"))
        },
        onResetCustomBindings = {
            val upDown = RemoteBindings.deriveUpDownHabit(remoteCbs.remoteBindings)
            val ok = RemoteBindings.deriveOkHabit(remoteCbs.remoteBindings)
            val chKeys = RemoteBindings.deriveChannelKeysEnabled(remoteCbs.remoteBindings)
            var updated = RemoteBindings.applyUpDownHabit(RemoteBindings.DEFAULT, upDown, chKeys)
            updated = RemoteBindings.applyOkHabit(updated, ok)
            remoteCbs.onBindingsChanged(updated)
            uiController.cancelCapture()
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "已重置自定义按键（保留快捷习惯）", "Reset custom keys (habits kept)"))
        },
        onRefreshPlaylistNow = {
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "正在刷新播放列表…", "Refreshing playlist…"))
            AutoUpdateScheduler.refreshNow(context, playlist = true, epg = false)
        },
        onRefreshEpgNow = {
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "正在刷新 EPG…", "Refreshing EPG…"))
            callbacks.requestManualEpg()
        },
        onToggleAutoStart = { enabled ->
            prefs.autoStartOnBoot = enabled
            Prefs.setAutoStartOnBoot(context, enabled)
        },
        onToggleResumeLast = { enabled ->
            prefs.resumeLastChannel = enabled
            Prefs.setResumeLastChannel(context, enabled)
        },
        onToggleHomePip = { enabled ->
            prefs.homePipEnabled = enabled
            Prefs.setHomePipEnabled(context, enabled)
        },
        onToggleDoubleBackExit = { enabled ->
            prefs.doubleBackExitEnabled = enabled
            Prefs.setDoubleBackExitEnabled(context, enabled)
        },
        onSelectIpStackPreference = { pref ->
            prefs.ipStackPreference = pref
            Prefs.setIpStackPreference(context, pref)
            prefs.notifySettings(
                AppStrings.tr(
                    prefs.appLanguage,
                    "网络协议栈已切换为「${if (pref == IpStackPreference.IPV6_FIRST) "IPv6 优先" else "IPv4 优先"}」（支持自动回退）",
                    "Network stack: ${if (pref == IpStackPreference.IPV6_FIRST) "IPv6 first" else "IPv4 first"} (with fallback)",
                ),
            )
        },
        onSelectDnsMode = { mode ->
            prefs.dnsMode = mode
            Prefs.setDnsMode(context, mode)
            prefs.notifySettings(
                AppStrings.tr(
                    prefs.appLanguage,
                    "DNS 解析模式：${mode.shortLabel(prefs.appLanguage)}",
                    "DNS Mode: ${mode.shortLabel(prefs.appLanguage)}",
                ),
            )
        },
        onSelectEpgOffsetMinutes = { mins ->
            prefs.epgOffsetMinutes = mins
            Prefs.setEpgOffsetMinutes(context, mins)
            prefs.notifySettings(
                AppStrings.tr(
                    prefs.appLanguage,
                    "EPG 时区偏移已调整并立即生效",
                    "EPG timezone offset updated",
                ),
            )
        },
        onSelectChannelDecoderOverride = { mode ->
            val ch = runtime.currentChannel ?: callbacks.selectedLiveNow()
            val key = callbacks.resolveChannelDecoderKey(ch)
            if (key.isNotBlank()) {
                Prefs.setChannelDecoderOverride(context, key, mode)
                prefs.channelDecoderVersion++
                val wantSoft = Prefs.resolveEffectiveSoftVideo(prefs.videoDecoderMode, mode)
                if (runtime.player != null && runtime.playerUsesSoftVideo != wantSoft && runtime.hasRebuildTarget) {
                    callbacks.rebuildPlayer(wantSoft)
                }
                prefs.notifySettings(
                    AppStrings.tr(prefs.appLanguage, "已保存本频道解码偏好并应用", "Saved channel decoder preference"),
                )
            }
        },
        onToggleAutoFrameRate = { enabled ->
            prefs.autoFrameRateEnabled = enabled
            Prefs.setAutoFrameRateEnabled(context, enabled)
        },
        onSelectAudioPassthroughMode = { mode ->
            callbacks.clearPcmFallback()
            Prefs.setAudioPassthroughMode(context, mode)
            prefs.audioPassthroughMode = mode
            prefs.syncAudioProcessorConfig(context, runtime.audioProcessor)
            if (runtime.player != null) {
                callbacks.rebuildPlayer(runtime.playerUsesSoftVideo)
            }
            prefs.notifySettings(
                AppStrings.tr(
                    prefs.appLanguage,
                    "音频直通：${mode.localizedLabel(prefs.appLanguage)}",
                    "Audio passthrough: ${mode.localizedLabel(prefs.appLanguage)}",
                ),
            )
        },
        onSelectAudioDecoderMode = { mode ->
            Prefs.setAudioDecoderMode(context, mode)
            prefs.audioDecoderMode = mode
            prefs.syncAudioProcessorConfig(context, runtime.audioProcessor)
            if (runtime.player != null) {
                callbacks.rebuildPlayer(runtime.playerUsesSoftVideo)
            }
            prefs.notifySettings(
                AppStrings.tr(
                    prefs.appLanguage,
                    "音频解码：${mode.localizedLabel(prefs.appLanguage)}",
                    "Audio decoder: ${mode.localizedLabel(prefs.appLanguage)}",
                ),
            )
        },
        onSelectAudioBoostPct = { pct ->
            PlayerSettingsOps.applyAudioBoostPct(
                context = context,
                pct = pct,
                audioProcessor = runtime.audioProcessor,
                audioOutputRoute = prefs.audioOutputRoute,
                player = runtime.player,
                hasCatchup = runtime.hasCatchup,
                playerUsesSoftVideo = runtime.playerUsesSoftVideo,
                appLanguage = prefs.appLanguage,
                syncAudioProcessorConfig = { prefs.syncAudioProcessorConfig(context, runtime.audioProcessor, streamWillFlush = it) },
                rebuildPlayer = callbacks.rebuildPlayer,
                notify = prefs::notifySettings,
            )
        },
        onSelectAudioDelayMs = { delay ->
            PlayerSettingsOps.applyAudioDelayMs(
                context = context,
                delay = delay,
                audioProcessor = runtime.audioProcessor,
                audioOutputRoute = prefs.audioOutputRoute,
                player = runtime.player,
                hasCatchup = runtime.hasCatchup,
                playerUsesSoftVideo = runtime.playerUsesSoftVideo,
                appLanguage = prefs.appLanguage,
                syncAudioProcessorConfig = { prefs.syncAudioProcessorConfig(context, runtime.audioProcessor, streamWillFlush = it) },
                rebuildPlayer = callbacks.rebuildPlayer,
                notify = prefs::notifySettings,
            )
        },
        onSelectEpgRetentionDays = { days ->
            prefs.epgRetentionDays = days
            Prefs.setEpgRetentionDays(context, days)
        },
        onToggleEpgOnPlaylistChange = { enabled ->
            prefs.epgUpdateOnPlaylistChange = enabled
            Prefs.setEpgUpdateOnPlaylistChange(context, enabled)
        },
        onToggleEpgEnabled = { enabled ->
            prefs.epgEnabled = enabled
            Prefs.setEpgEnabled(context, enabled)
            prefs.notifySettings(
                if (enabled) {
                    AppStrings.tr(prefs.appLanguage, "已启用 EPG 节目单", "EPG enabled")
                } else {
                    AppStrings.tr(prefs.appLanguage, "已关闭 EPG 节目单，不再加载与展示", "EPG disabled")
                },
            )
        },
        onSelectDrawerEpgMode = { mode ->
            prefs.drawerEpgMode = mode
            Prefs.setDrawerEpgMode(context, mode)
            prefs.notifySettings(
                AppStrings.tr(
                    prefs.appLanguage,
                    "选台列表节目单：${mode.localizedLabel(prefs.appLanguage)}",
                    "Drawer EPG: ${mode.localizedLabel(prefs.appLanguage)}",
                ),
            )
        },
        onSelectUiTransparencyPct = { pct ->
            prefs.uiTransparencyPct = pct
            Prefs.setUiTransparencyPct(context, pct)
        },
        onSelectInfoPanelTimeoutSec = { sec ->
            prefs.infoPanelTimeoutSec = sec
            Prefs.setInfoPanelTimeoutSec(context, sec)
        },
        onToggleShowInfoOnZap = { enabled ->
            prefs.showInfoOnZap = enabled
            Prefs.setShowInfoOnZap(context, enabled)
        },
        onToggleShowClock = { enabled ->
            prefs.showClockInPlayer = enabled
            Prefs.setShowClockInPlayer(context, enabled)
        },
        onToggleShowExactResolution = { enabled ->
            prefs.showExactResolution = enabled
            Prefs.setShowExactResolution(context, enabled)
        },
        onToggleShowFavoritesGroup = { enabled ->
            prefs.showFavoritesGroup = enabled
            Prefs.setShowFavoritesGroup(context, enabled)
        },
        onToggleShowAllGroup = { enabled ->
            prefs.showAllChannelsGroup = enabled
            Prefs.setShowAllChannelsGroup(context, enabled)
        },
        onSelectVideoDecoderMode = { mode ->
            prefs.videoDecoderMode = mode
            Prefs.setVideoDecoderMode(context, mode)
            prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "解码器设置将在下次换台生效", "Decoder change applies on next zap"))
        },
        onCycleGlobalAspectMode = {
            val next = prefs.videoAspectMode.next()
            prefs.videoAspectMode = next
            Prefs.setVideoAspectMode(context, next)
            prefs.channelAspectVersion++
            prefs.notifySettings(
                AppStrings.tr(
                    prefs.appLanguage,
                    "全局默认画面比例：${next.localizedLabel(prefs.appLanguage)}",
                    "Default aspect ratio: ${next.localizedLabel(prefs.appLanguage)}",
                )
            )
        },
        onTogglePerfHud = { enabled ->
            prefs.perfHudEnabled = enabled
            Prefs.setPerfHudEnabled(context, enabled)
        },
        onToggleRebuild4kZap = { enabled ->
            prefs.rebuildOn4kZap = enabled
            Prefs.setRebuildOn4kZap(context, enabled)
        },
        onToggleDefaultSubtitles = { enabled ->
            prefs.defaultSubtitlesEnabled = enabled
            Prefs.setDefaultSubtitlesEnabled(context, enabled)
        },
        onSelectSubtitlePreferredLang = { langCode ->
            prefs.subtitlePreferredLang = langCode
            Prefs.setSubtitlePreferredLang(context, langCode)
        },
        onUpdateSourceGroupConfig = { sourceId, cfg ->
            Prefs.saveSourceGroupConfig(context, sourceId, cfg)
            prefs.groupConfigsVersion++
        },
        onWebStateSynced = callbacks.handleWebStateSynced,
        onResetAllSettings = {
            val prevVideoDec = prefs.videoDecoderMode
            val prevAudioPt = prefs.audioPassthroughMode
            val prevAudioDec = prefs.audioDecoderMode
            Prefs.resetPreferencesToDefaults(context)
            Prefs.clearAllChannelAspectOverrides(context)
            ZapPreconnect.cancel()
            MulticastPrewarm.cancel()
            val snap = PlayerPrefsSync.read(context)
            prefs.applySnapshot(
                context = context,
                snap = snap,
                audioProcessor = runtime.audioProcessor,
                remoteCbs = remoteCbs,
                includeSourcesAndFavorites = false,
                streamWillFlush = true,
                forceBindingsNotify = true,
            )
            LanWebServerManager.setEnabled(context, snap.webuiBackgroundEnabled)
            prefs.channelAspectVersion++
            callbacks.resetAudioOnlyAndApply()
            if (prevVideoDec != prefs.videoDecoderMode || prevAudioPt != prefs.audioPassthroughMode || prevAudioDec != prefs.audioDecoderMode) {
                callbacks.rebuildPlayer(prefs.videoDecoderMode.equals("SOFTWARE", ignoreCase = true))
            }
            prefs.notifySettings(AppStrings.tr(snap.appLanguage, "已还原全部默认设置", "Settings restored to defaults"))
        },
        onWebPushSource = callbacks.handleWebPushSource,
        onWebPlayChannel = callbacks.handleWebPlayChannel,
        onRefreshSingleSource = { target ->
            PlayerSettingsOps.refreshSingleSource(
                context = context,
                scope = scope,
                target = target,
                refreshingSourceIds = prefs.refreshingSourceIds,
                appLanguage = prefs.appLanguage,
                onSourcesUpdated = { prefs.sources = it },
                notify = prefs::notifySettings,
            )
        },
        onToggleWebUiBackground = { enabled ->
            prefs.webuiBackgroundEnabled = enabled
            LanWebServerManager.setEnabled(context, enabled)
            prefs.notifySettings(
                if (enabled) AppStrings.tr(prefs.appLanguage, "后台局域网控制（WebUI）已常驻开启", "Background WebUI server enabled")
                else AppStrings.tr(prefs.appLanguage, "后台局域网控制（WebUI）已关闭", "Background WebUI server disabled")
            )
        },
        onSelectSleepTimerMinutes = { minutes ->
            prefs.sleepTimerMinutes = minutes
            if (minutes <= 0) {
                prefs.sleepTimerEndMs = 0L
                prefs.sleepTimerRemainingMs = 0L
                prefs.notifySettings(AppStrings.tr(prefs.appLanguage, "已取消定时休眠", "Sleep timer off"))
            } else {
                val end = SystemClock.elapsedRealtime() + minutes * 60_000L
                prefs.sleepTimerEndMs = end
                prefs.sleepTimerRemainingMs = minutes * 60_000L
                prefs.notifySettings(
                    AppStrings.tr(
                        prefs.appLanguage,
                        "已设置 ${minutes} 分钟后休眠关闭",
                        "Sleep timer set for $minutes min",
                    )
                )
            }
        },
    )

    SettingsDrawer(state = state, actions = actions)
}
