package tv.iqtvlite.app

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

/**
 * 极简曜石风格右侧设置抽屉：
 * 1. **三级标题零位移**：一级「设置」、二级页标题、三级选项选择器全部处于同一顶部基线，无多余「← 设置」挤走布局；
 * 2. **点击展开选项单选**：多值设置项统一点击展开单选列表（带单选圆点与说明），告别盲按循环；
 * 3. **功能→按键指定**：遥控器页直接列出每个功能及其当前短按/长按绑定，点击展开即可指定或清除按键；
 * 4. **中英双语 + 界面文字/台标大小（小/中/大）**：实时生效，零重启刷新全部 UI；
 * 5. **底部大号按键提示**：设置根页最底端常驻大号 `[ ← ]` / `[ → ]` 按键帽提示，3 米外一目了然。
 */
@Composable
fun SettingsDrawer(
    state: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
) {
    val visible = state.visible
    val page = state.page
    val picker = state.picker
    val rootFocusIndex = state.rootFocusIndex
    val lang = state.language
    val textScale = state.uiScale.textScale
    fun s(zh: String, en: String): String = if (lang == AppLang.EN) en else zh

    val pageLastFocus = remember { mutableMapOf<String, String>() }
    val requesters = remember { mutableMapOf<String, FocusRequester>() }
    var focusedGroupManageName by remember { mutableStateOf<String?>(null) }

    val rootScroll = rememberScrollState()
    val generalScroll = rememberScrollState()
    val playlistsScroll = rememberScrollState()
    val epgScroll = rememberScrollState()
    val appearanceScroll = rememberScrollState()
    val playbackScroll = rememberScrollState()
    val remoteScroll = rememberScrollState()
    val aboutScroll = rememberScrollState()
    val pickerScroll = remember(picker) { ScrollState(0) }

    fun scrollFor(target: SettingsPage): ScrollState = when (target) {
        SettingsPage.GENERAL -> generalScroll
        SettingsPage.PLAYLISTS -> playlistsScroll
        SettingsPage.EPG -> epgScroll
        SettingsPage.APPEARANCE -> appearanceScroll
        SettingsPage.PLAYBACK -> playbackScroll
        SettingsPage.REMOTE -> remoteScroll
        SettingsPage.ABOUT -> aboutScroll
    }

    fun requesterOf(tag: String): FocusRequester = requesters.getOrPut(tag) { FocusRequester() }

    fun availableTags(target: SettingsPage): List<String> =
        SettingsIA.focusableTags(target).filter { tag ->
            when {
                tag == "settings_quality_menu" -> state.qualityMenuEnabled
                target == SettingsPage.EPG && !state.epgEnabled -> tag == "settings_epg_enabled"
                else -> true
            }
        }

    fun focusTagFor(target: SettingsPage): String {
        val available = availableTags(target)
        val remembered = pageLastFocus[target.id]
        return if (remembered != null && available.contains(remembered)) remembered else available.first()
    }

    // 帧安全焦点定位：一级 / 二级 / 三级选择器切换绝不丢焦点
    SafeInitialFocus(active = visible, page, picker) {
        val targetTag = when {
            picker != null -> "picker_opt_0"
            page == null -> SettingsIA.rootTag(SettingsIA.ROOT_ORDER[rootFocusIndex.coerceIn(0, SettingsIA.ROOT_ORDER.lastIndex)])
            else -> focusTagFor(page)
        }
        requesterOf(targetTag)
    }

    // 离开遥控页或关闭抽屉时自动取消按键捕获态
    LaunchedEffect(visible, page, picker) {
        if ((!visible || page != SettingsPage.REMOTE) && state.captureRequest != null) {
            actions.onCancelCapture()
        }
    }

    val remoteUpDownHabit = remember(state.remoteBindings) {
        RemoteBindings.deriveUpDownHabit(state.remoteBindings)
    }
    val remoteOkHabit = remember(state.remoteBindings) {
        RemoteBindings.deriveOkHabit(state.remoteBindings)
    }
    val remoteChannelKeysEnabled = remember(state.remoteBindings) {
        RemoteBindings.deriveChannelKeysEnabled(state.remoteBindings)
    }
    val playbackBufferLabel = remember(state.playbackBufferMin, lang) {
        LoadControlTuning.tierLabel(state.playbackBufferMin, lang)
    }
    val infoOkModeLabel = if (state.infoOkMode == InfoCardPolicy.InfoOkMode.DIRECT) {
        s("直达操作栏", "Direct controls")
    } else {
        s("先显示信息", "Info first")
    }

    val rootSummaries = remember(
        lang,
        state.uiScale,
        playbackBufferLabel,
        state.sleepTimerRemainingLabel,
        state.sources,
        state.activeSourceId,
        state.epgEnabled,
        state.drawerEpgMode,
        state.uiTransparencyPct,
        state.rebuildOn4kZap,
        state.zapPreconnectEnabled,
        state.multicastPrewarmEnabled,
        state.jingcaiExperiment,
        remoteUpDownHabit,
        state.remoteInvertUpDown,
        remoteOkHabit,
        state.audioSummary,
        state.autoUpdatePlaylist,
        state.autoUpdateEpg,
        state.logoCacheSummary,
        state.updateState,
    ) {
        val aboutSummary = when (val u = state.updateState) {
            is InlineUpdateState.Available -> s("发现新版本 ${u.info.latestTag}", "Update ${u.info.latestTag} available")
            is InlineUpdateState.Downloading -> s("正在下载 ${u.info.latestTag}… ${u.progress}%", "Downloading ${u.info.latestTag}… ${u.progress}%")
            else -> SettingsSummary.about(BuildConfig.VERSION_NAME, lang)
        }
        val activeSourceName = state.sources.firstOrNull { it.id == state.activeSourceId }?.name
            ?: state.sources.firstOrNull()?.name
        val playlistsSummary = when {
            activeSourceName.isNullOrBlank() -> s("未配置", "Not configured")
            state.sources.size > 1 -> s("$activeSourceName · 共 ${state.sources.size} 个", "$activeSourceName · ${state.sources.size}")
            else -> "$activeSourceName · ${state.autoUpdatePlaylist.localizedLabel(lang)}"
        }
        mapOf(
            SettingsPage.GENERAL to SettingsSummary.clamp(
                state.sleepTimerRemainingLabel.ifBlank {
                    s("启动 · 网络 · 备份", "Startup · Network · Backup")
                }
            ),
            SettingsPage.PLAYLISTS to SettingsSummary.clamp(playlistsSummary),
            SettingsPage.EPG to SettingsSummary.clamp(
                if (!state.epgEnabled) {
                    s("已关闭", "Off")
                } else {
                    "${state.drawerEpgMode.localizedLabel(lang)} · ${state.autoUpdateEpg.localizedLabel(lang)}"
                }
            ),
            SettingsPage.APPEARANCE to SettingsSummary.clamp(
                "${lang.nativeName} · ${state.uiScale.localizedLabel(lang)} · ${state.uiTransparencyPct}%"
            ),
            SettingsPage.PLAYBACK to SettingsSummary.playback(
                bufferLabel = playbackBufferLabel,
                anyExperimentOn = state.rebuildOn4kZap || state.zapPreconnectEnabled || state.multicastPrewarmEnabled || state.jingcaiExperiment != JingcaiExperiment.Mode.OFF,
                lang = lang,
            ),
            SettingsPage.REMOTE to SettingsSummary.remote(
                if (state.remoteInvertUpDown && remoteUpDownHabit == RemoteHabits.UpDown.CHANNEL_STEP) {
                    s("${remoteUpDownHabit.localizedLabel(lang)}(反转)", "${remoteUpDownHabit.localizedLabel(lang)} (Inv)")
                } else {
                    remoteUpDownHabit.localizedLabel(lang)
                },
                remoteOkHabit.localizedLabel(lang),
            ),
            SettingsPage.ABOUT to aboutSummary,
        )
    }
    val hasAvailableUpdate = state.updateState is InlineUpdateState.Available ||
        state.updateState is InlineUpdateState.Downloading
    val rootEntries = remember(rootSummaries) { SettingsIA.rootEntries(rootSummaries) }

    val drawerWidth = when (state.uiScale) {
        UiScalePreset.SMALL -> 332.dp
        UiScalePreset.MEDIUM -> 352.dp
        UiScalePreset.LARGE -> 384.dp
    }

    AnimatedVisibility(
        visible = visible,
        enter = slideInHorizontally(animationSpec = tween(150), initialOffsetX = { it }),
        exit = slideOutHorizontally(animationSpec = tween(120), targetOffsetX = { it }),
        modifier = modifier.fillMaxSize()
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .testTag(SettingsIA.ROOT_CONTAINER_TAG)
                .onPreviewKeyEvent { event ->
                    if (event.type != KeyEventType.KeyDown) return@onPreviewKeyEvent false
                    // 三级选择器内按 LEFT / BACK 返回上一级（子详情回到播放源列表，其余回二级页）
                    if (picker != null) {
                        if (picker == PICKER_GROUP_MANAGE &&
                            state.activeGroupConfig.sortMode == "MANUAL" &&
                            focusedGroupManageName != null &&
                            (event.key == Key.DirectionLeft || event.key == Key.DirectionRight)
                        ) {
                            val sid = state.activeSourceId ?: "default"
                            val cfg = state.activeGroupConfig
                            val currentOrder = if (cfg.manualOrder.isNotEmpty()) {
                                val existing = cfg.manualOrder.filter { it in state.allGroupNames }
                                existing + state.allGroupNames.filter { it !in existing }
                            } else {
                                state.allGroupNames
                            }
                            val idx = currentOrder.indexOf(focusedGroupManageName)
                            if (idx >= 0) {
                                val delta = if (event.key == Key.DirectionLeft) -1 else 1
                                val nextIdx = (idx + delta).coerceIn(0, currentOrder.lastIndex)
                                if (nextIdx != idx) {
                                    val mutable = currentOrder.toMutableList()
                                    val item = mutable.removeAt(idx)
                                    mutable.add(nextIdx, item)
                                    actions.onUpdateSourceGroupConfig(sid, cfg.copy(manualOrder = mutable))
                                }
                                return@onPreviewKeyEvent true
                            }
                        }
                        val isTextInputPicker = picker == PICKER_SOURCE_MANUAL_ADD ||
                            picker.startsWith(PICKER_SOURCE_MANUAL_EDIT_PREFIX) ||
                            picker == PICKER_GLOBAL_HEADERS_MANUAL
                        if (isTextInputPicker) {
                            if (event.key == Key.Back) {
                                val parent = SettingsNavPolicy.parentPickerFor(picker)
                                if (parent != null) actions.onOpenPicker(parent) else actions.onClosePicker()
                                return@onPreviewKeyEvent true
                            }
                            return@onPreviewKeyEvent false
                        }
                        if (event.key == Key.DirectionLeft || event.key == Key.Back) {
                            focusedGroupManageName = null
                            val parent = SettingsNavPolicy.parentPickerFor(picker)
                            if (parent != null) actions.onOpenPicker(parent) else actions.onClosePicker()
                            return@onPreviewKeyEvent true
                        }
                        return@onPreviewKeyEvent false
                    }
                    val navState = page?.let { SettingsNavPolicy.State.Page(it, focusTagFor(it)) }
                        ?: SettingsNavPolicy.State.Root(rootFocusIndex)
                    val key = when (event.key) {
                        Key.Back -> SettingsNavPolicy.Key.BACK
                        Key.DirectionLeft -> SettingsNavPolicy.Key.LEFT
                        Key.DirectionRight -> SettingsNavPolicy.Key.RIGHT
                        Key.DirectionUp -> SettingsNavPolicy.Key.UP
                        Key.DirectionDown -> SettingsNavPolicy.Key.DOWN
                        Key.DirectionCenter, Key.Enter, Key.NumPadEnter -> SettingsNavPolicy.Key.OK
                        else -> null
                    } ?: return@onPreviewKeyEvent false
                    val (next, consumed) = SettingsNavPolicy.onKey(navState, key)
                    if (!consumed) return@onPreviewKeyEvent false
                    when (next) {
                        SettingsNavPolicy.State.Closed -> actions.onClose()
                        is SettingsNavPolicy.State.Root -> {
                            actions.onRootFocusChanged(next.focus)
                            actions.onBackToRoot()
                        }
                        is SettingsNavPolicy.State.Page -> actions.onOpenPage(next.page)
                    }
                    true
                }
        ) {
            // 动态透明度背景层（响应“用户界面透明度”设置）
            val drawerAlpha = Prefs.uiSurfaceAlpha(state.uiTransparencyPct)
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(drawerWidth)
                    .align(Alignment.CenterEnd)
                    .graphicsLayer { alpha = drawerAlpha }
                    .background(TvDesignTokens.SurfaceObsidian)
            )
            // 内容层
            Box(
                modifier = Modifier
                    .fillMaxHeight()
                    .width(drawerWidth)
                    .align(Alignment.CenterEnd)
                    .padding(start = 22.dp, end = 22.dp, top = 18.dp, bottom = 14.dp)
            ) {
                when {
                    picker != null -> {
                        SettingsPickerRouter(
                            pickerId = picker,
                            state = state,
                            actions = actions,
                            remoteUpDownHabit = remoteUpDownHabit,
                            remoteOkHabit = remoteOkHabit,
                            textScale = textScale,
                            scroll = pickerScroll,
                            requesterOf = ::requesterOf,
                            onGroupFocusChanged = { focusedGroupManageName = it },
                        )
                    }
                    page == null -> SettingsRootPage(
                        lang = lang,
                        entries = rootEntries,
                        focusedIndex = rootFocusIndex,
                        hasAvailableUpdate = hasAvailableUpdate,
                        textScale = textScale,
                        scroll = rootScroll,
                        requesterOf = ::requesterOf,
                        onFocusIndex = actions.onRootFocusChanged,
                        onOpenPage = actions.onOpenPage,
                    )
                    page == SettingsPage.GENERAL -> SettingsGeneralPage(
                        lang = lang,
                        autoStartOnBoot = state.autoStartOnBoot,
                        resumeLastChannel = state.resumeLastChannel,
                        homePipEnabled = state.homePipEnabled,
                        doubleBackExitEnabled = state.doubleBackExitEnabled,
                        sleepTimerLabel = state.sleepTimerRemainingLabel.ifBlank {
                            SleepTimerPolicy.presetLabel(state.sleepTimerMinutes, lang)
                        },
                        ipStackPreference = state.ipStackPreference,
                        dnsMode = state.dnsMode,
                        globalUserAgent = state.globalUserAgent,
                        globalCustomHeaders = state.globalCustomHeaders,
                        onToggleAutoStart = actions.onToggleAutoStart,
                        onToggleResumeLast = actions.onToggleResumeLast,
                        onToggleHomePip = actions.onToggleHomePip,
                        onToggleDoubleBackExit = actions.onToggleDoubleBackExit,
                        onOpenSleepTimerPicker = { actions.onOpenPicker(PICKER_SLEEP_TIMER) },
                        onOpenIpStackPicker = { actions.onOpenPicker(PICKER_IP_STACK) },
                        onOpenDnsModePicker = { actions.onOpenPicker(PICKER_DNS_MODE) },
                        onOpenGlobalUaPicker = { actions.onOpenPicker(PICKER_GLOBAL_UA) },
                        onOpenGlobalHeadersPicker = { actions.onOpenPicker(PICKER_GLOBAL_HEADERS) },
                        onSourceConfigClick = actions.onSourceConfigClick,
                        onOpenResetDefaults = { actions.onOpenPicker(PICKER_RESET_DEFAULTS) },
                        textScale = textScale,
                        scroll = scrollFor(SettingsPage.GENERAL),
                        requesterOf = ::requesterOf,
                        onFocused = { pageLastFocus[SettingsPage.GENERAL.id] = it },
                    )
                    page == SettingsPage.PLAYLISTS -> SettingsPlaylistsPage(
                        lang = lang,
                        sources = state.sources,
                        activeSourceId = state.activeSourceId,
                        autoUpdatePlaylistLabel = state.autoUpdatePlaylist.localizedLabel(lang),
                        recentCount = state.recentCount,
                        onOpenSourceManage = { actions.onOpenPicker(PICKER_SOURCES_MANAGE) },
                        onOpenGroupManage = { actions.onOpenPicker(PICKER_GROUP_MANAGE) },
                        onRefreshPlaylistNow = actions.onRefreshPlaylistNow,
                        onOpenPlaylistIntervalPicker = { actions.onOpenPicker(PICKER_AUTO_PLAYLIST) },
                        onOpenRecent = actions.onOpenRecent,
                        textScale = textScale,
                        scroll = scrollFor(SettingsPage.PLAYLISTS),
                        requesterOf = ::requesterOf,
                        onFocused = { pageLastFocus[SettingsPage.PLAYLISTS.id] = it },
                    )
                    page == SettingsPage.EPG -> SettingsEpgPage(
                        lang = lang,
                        epgEnabled = state.epgEnabled,
                        drawerEpgMode = state.drawerEpgMode,
                        epgRetentionDays = state.epgRetentionDays,
                        autoUpdateEpgLabel = state.autoUpdateEpg.localizedLabel(lang),
                        epgOffsetMinutes = state.epgOffsetMinutes,
                        epgUpdateOnPlaylistChange = state.epgUpdateOnPlaylistChange,
                        lastUpdateSummary = state.lastUpdateSummary,
                        onToggleEpgEnabled = actions.onToggleEpgEnabled,
                        onOpenDrawerEpgModePicker = { actions.onOpenPicker(PICKER_DRAWER_EPG_MODE) },
                        onOpenRetentionPicker = { actions.onOpenPicker(PICKER_EPG_RETENTION) },
                        onOpenEpgIntervalPicker = { actions.onOpenPicker(PICKER_AUTO_EPG) },
                        onOpenOffsetPicker = { actions.onOpenPicker(PICKER_EPG_OFFSET) },
                        onToggleEpgOnPlaylistChange = actions.onToggleEpgOnPlaylistChange,
                        onRefreshEpgNow = actions.onRefreshEpgNow,
                        textScale = textScale,
                        scroll = scrollFor(SettingsPage.EPG),
                        requesterOf = ::requesterOf,
                        onFocused = { pageLastFocus[SettingsPage.EPG.id] = it },
                    )
                    page == SettingsPage.APPEARANCE -> SettingsAppearancePage(
                        lang = lang,
                        uiScaleLabel = state.uiScale.localizedLabel(lang),
                        uiTransparencyPct = state.uiTransparencyPct,
                        infoPanelTimeoutSec = state.infoPanelTimeoutSec,
                        showInfoOnZap = state.showInfoOnZap,
                        showClockInPlayer = state.showClockInPlayer,
                        showExactResolution = state.showExactResolution,
                        showFavoritesGroup = state.showFavoritesGroup,
                        showAllChannelsGroup = state.showAllChannelsGroup,
                        infoOkModeLabel = infoOkModeLabel,
                        logoCacheSummary = state.logoCacheSummary,
                        logoPrefetchEnabled = state.logoPrefetchEnabled,
                        logoLoadEnabled = state.logoLoadEnabled,
                        onOpenLanguagePicker = { actions.onOpenPicker(PICKER_LANGUAGE) },
                        onOpenUiScalePicker = { actions.onOpenPicker(PICKER_UI_SCALE) },
                        onOpenTransparencyPicker = { actions.onOpenPicker(PICKER_UI_TRANSPARENCY) },
                        onOpenInfoTimeoutPicker = { actions.onOpenPicker(PICKER_INFO_TIMEOUT) },
                        onToggleShowInfoOnZap = actions.onToggleShowInfoOnZap,
                        onToggleShowClock = actions.onToggleShowClock,
                        onToggleShowExactResolution = actions.onToggleShowExactResolution,
                        onToggleShowFavoritesGroup = actions.onToggleShowFavoritesGroup,
                        onToggleShowAllGroup = actions.onToggleShowAllGroup,
                        onOpenInfoOkPicker = { actions.onOpenPicker(PICKER_INFO_OK_MODE) },
                        onToggleLogoPrefetch = actions.onToggleLogoPrefetch,
                        onToggleLogoLoad = actions.onToggleLogoLoad,
                        onRefreshLogos = actions.onRefreshLogos,
                        onClearLogoCache = actions.onClearLogoCache,
                        textScale = textScale,
                        scroll = scrollFor(SettingsPage.APPEARANCE),
                        requesterOf = ::requesterOf,
                        onFocused = { pageLastFocus[SettingsPage.APPEARANCE.id] = it },
                    )
                    page == SettingsPage.PLAYBACK -> SettingsPlaybackPage(
                        lang = lang,
                        bufferLabel = playbackBufferLabel,
                        videoDecoderMode = state.videoDecoderMode,
                        videoAspectMode = state.videoAspectMode,
                        perfHudEnabled = state.perfHudEnabled,
                        currentChannelTitle = state.currentChannelTitle,
                        channelDecoderOverride = state.channelDecoderOverride,
                        autoFrameRateEnabled = state.autoFrameRateEnabled,
                        rebuildOn4kZap = state.rebuildOn4kZap,
                        defaultSubtitlesEnabled = state.defaultSubtitlesEnabled,
                        subtitlePreferredLang = state.subtitlePreferredLang,
                        audioSummary = state.audioSummary,
                        audioEntryLabel = state.audioEntryLabel,
                        audioSelectable = state.audioSelectable,
                        audioOutputRoute = state.audioOutputRoute,
                        audioPassthroughMode = state.audioPassthroughMode,
                        audioDecoderMode = state.audioDecoderMode,
                        audioBoostPct = state.audioBoostPct,
                        audioDelayMs = state.audioDelayMs,
                        qualityMenuEnabled = state.qualityMenuEnabled,
                        webViewPlaybackEnabled = state.webViewPlaybackEnabled,
                        webQualityPreference = state.webQualityPreference,
                        zapPreconnectEnabled = state.zapPreconnectEnabled,
                        multicastPrewarmEnabled = state.multicastPrewarmEnabled,
                        jingcaiLabel = state.jingcaiExperiment.localizedLabel(lang),
                        onOpenBufferPicker = { actions.onOpenPicker(PICKER_PLAYBACK_BUFFER) },
                        onOpenVideoDecoderPicker = { actions.onOpenPicker(PICKER_VIDEO_DECODER) },
                        onCycleGlobalAspectMode = actions.onCycleGlobalAspectMode,
                        onTogglePerfHud = actions.onTogglePerfHud,
                        onOpenChannelDecoderPicker = { actions.onOpenPicker(PICKER_CHANNEL_DECODER) },
                        onToggleAutoFrameRate = actions.onToggleAutoFrameRate,
                        onToggleRebuild4kZap = actions.onToggleRebuild4kZap,
                        onToggleDefaultSubtitles = actions.onToggleDefaultSubtitles,
                        onOpenSubtitleLangPicker = { actions.onOpenPicker(PICKER_SUBTITLE_LANG) },
                        onAudioTrackClick = actions.onAudioTrackClick,
                        onOpenAudioPassthroughPicker = { actions.onOpenPicker(PICKER_AUDIO_PASSTHROUGH) },
                        onOpenAudioDecoderPicker = { actions.onOpenPicker(PICKER_AUDIO_DECODER) },
                        onOpenAudioBoostPicker = { actions.onOpenPicker(PICKER_AUDIO_BOOST) },
                        onOpenAudioDelayPicker = { actions.onOpenPicker(PICKER_AUDIO_DELAY) },
                        onQualityMenuClick = actions.onQualityMenuClick,
                        onToggleWebViewPlayback = actions.onToggleWebViewPlayback,
                        onOpenWebQualityPicker = { actions.onOpenPicker(PICKER_WEBVIEW_QUALITY) },
                        onToggleZapPreconnect = actions.onToggleZapPreconnect,
                        onToggleMulticastPrewarm = actions.onToggleMulticastPrewarm,
                        onOpenJingcaiPicker = { actions.onOpenPicker(PICKER_JINGCAI) },
                        onOpenStreamDiag = { actions.onOpenPicker(PICKER_STREAM_DIAG) },
                        textScale = textScale,
                        scroll = scrollFor(SettingsPage.PLAYBACK),
                        requesterOf = ::requesterOf,
                        onFocused = { pageLastFocus[SettingsPage.PLAYBACK.id] = it },
                    )
                    page == SettingsPage.REMOTE -> SettingsRemotePage(
                        lang = lang,
                        upDownLabel = remoteUpDownHabit.localizedLabel(lang),
                        invertUpDown = state.remoteInvertUpDown,
                        okLabel = remoteOkHabit.localizedLabel(lang),
                        digitsLabel = state.remoteDigits.localizedLabel(lang),
                        channelKeysEnabled = remoteChannelKeysEnabled,
                        onOpenUpDownPicker = { actions.onOpenPicker(PICKER_REMOTE_UPDOWN) },
                        onToggleInvertUpDown = actions.onToggleRemoteInvertUpDown,
                        onOpenOkPicker = { actions.onOpenPicker(PICKER_REMOTE_OK) },
                        onOpenDigitsPicker = { actions.onOpenPicker(PICKER_REMOTE_DIGITS) },
                        onToggleChannelKeys = actions.onToggleRemoteChannelKeys,
                        bindings = state.remoteBindings,
                        onOpenActionPicker = { action -> actions.onOpenPicker("$PICKER_REMOTE_ACTION_PREFIX${action.name}") },
                        onResetCustomBindings = actions.onResetCustomBindings,
                        onResetBindings = actions.onResetRemoteBindings,
                        textScale = textScale,
                        scroll = scrollFor(SettingsPage.REMOTE),
                        requesterOf = ::requesterOf,
                        onFocused = { pageLastFocus[SettingsPage.REMOTE.id] = it },
                    )
                    page == SettingsPage.ABOUT -> SettingsAboutPage(
                        lang = lang,
                        autoCheckUpdate = state.autoCheckUpdate,
                        updateState = state.updateState,
                        onToggleAutoCheckUpdate = actions.onToggleAutoCheckUpdate,
                        onCheckUpdateClick = actions.onCheckUpdateClick,
                        onDownloadUpdateClick = actions.onDownloadUpdateClick,
                        onOpenProjectInfo = { actions.onOpenPicker(PICKER_ABOUT_PROJECT) },
                        textScale = textScale,
                        scroll = scrollFor(SettingsPage.ABOUT),
                        requesterOf = ::requesterOf,
                        onFocused = { pageLastFocus[SettingsPage.ABOUT.id] = it },
                    )
                }

                // 面板内联操作提示气泡（非聚焦、不遮挡底部按键提示）
                val noticeText = state.notice?.takeIf { it.isNotBlank() }
                if (noticeText != null) {
                    val noticeShape = remember { RoundedCornerShape(8.dp) }
                    Box(
                        modifier = Modifier
                            .align(Alignment.BottomCenter)
                            .fillMaxWidth()
                            .padding(start = 2.dp, end = 2.dp, bottom = 54.dp)
                            .testTag("settings_notice")
                            .clip(noticeShape)
                            .background(Color(0xFF1F2937).copy(alpha = 0.92f))
                            .border(1.dp, Color.White.copy(alpha = 0.12f), noticeShape)
                            .padding(horizontal = 14.dp, vertical = 9.dp)
                    ) {
                        Text(
                            text = noticeText,
                            style = MaterialTheme.typography.bodySmall.copy(
                                fontSize = (13f * textScale).sp,
                                lineHeight = (18f * textScale).sp,
                            ),
                            color = TvDesignTokens.TextPrimary,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

// ─── 一级根页（含固定置底的大号 [ ← ] / [ → ] 呼出提示） ─────────────────────

@Composable
private fun SettingsRootPage(
    lang: AppLang,
    entries: List<SettingsRootEntry>,
    focusedIndex: Int,
    hasAvailableUpdate: Boolean,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocusIndex: (Int) -> Unit,
    onOpenPage: (SettingsPage) -> Unit,
) {
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsTopTitle(
            title = if (lang == AppLang.EN) "Settings" else "设置",
            tag = SettingsIA.ROOT_TITLE_TAG,
            textScale = textScale,
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            entries.forEachIndexed { index, entry ->
                SettingsRootItem(
                    lang = lang,
                    entry = entry,
                    accentSummary = entry.page == SettingsPage.ABOUT && hasAvailableUpdate,
                    textScale = textScale,
                    focusRequester = requesterOf(entry.tag),
                    selected = index == focusedIndex,
                    onFocus = { onFocusIndex(index) },
                    onClick = { onOpenPage(entry.page) },
                )
                if (index != entries.lastIndex) {
                    Spacer(modifier = Modifier.height(4.dp))
                }
            }
        }
        // 固定置底的大号按键提示，直观展示全屏左右呼出菜单方式
        SettingsBottomKeyHint(lang)
    }
}
