package tv.iqtvlite.app

import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext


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

// ─── 二级页（全部对齐同一顶部标题基线，无挤占提示） ─────────────────────────

@Composable
private fun SettingsGeneralPage(
    lang: AppLang,
    autoStartOnBoot: Boolean,
    resumeLastChannel: Boolean,
    homePipEnabled: Boolean,
    doubleBackExitEnabled: Boolean,
    sleepTimerLabel: String,
    ipStackPreference: IpStackPreference,
    dnsMode: DnsMode,
    globalUserAgent: String,
    globalCustomHeaders: String,
    onToggleAutoStart: (Boolean) -> Unit,
    onToggleResumeLast: (Boolean) -> Unit,
    onToggleHomePip: (Boolean) -> Unit,
    onToggleDoubleBackExit: (Boolean) -> Unit,
    onOpenSleepTimerPicker: () -> Unit,
    onOpenIpStackPicker: () -> Unit,
    onOpenDnsModePicker: () -> Unit,
    onOpenGlobalUaPicker: () -> Unit,
    onOpenGlobalHeadersPicker: () -> Unit,
    onSourceConfigClick: () -> Unit,
    onOpenResetDefaults: () -> Unit,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val globalUaSummary = globalUserAgent.trim().ifBlank { t("自动", "Auto") }
    val customHeadersCount = remember(globalCustomHeaders) {
        PlaylistSources.parseCustomHeaders(globalCustomHeaders).size
    }
    val globalHeadersSummary = if (customHeadersCount > 0) {
        t("已配置 $customHeadersCount 条", "$customHeadersCount configured")
    } else {
        t("未配置", "None")
    }
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsPageHeader(SettingsPage.GENERAL, lang, textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            SettingsGroupHeader(t("启动与退出", "Startup & Exit"))
            SettingsToggleRow(
                title = t("开机自启", "Auto-start on boot"),
                checked = autoStartOnBoot,
                textScale = textScale,
                focusRequester = requesterOf("settings_auto_start"),
                tag = "settings_auto_start",
                onFocused = onFocused,
                onClick = { onToggleAutoStart(!autoStartOnBoot) },
            )
            RowGap()
            SettingsToggleRow(
                title = t("启动恢复上次频道", "Resume last channel"),
                checked = resumeLastChannel,
                textScale = textScale,
                focusRequester = requesterOf("settings_resume_last"),
                tag = "settings_resume_last",
                onFocused = onFocused,
                onClick = { onToggleResumeLast(!resumeLastChannel) },
            )
            RowGap()
            SettingsToggleRow(
                title = t("按主页键进入画中画", "PiP on Home key"),
                checked = homePipEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_home_pip"),
                tag = "settings_home_pip",
                onFocused = onFocused,
                onClick = { onToggleHomePip(!homePipEnabled) },
            )
            RowGap()
            SettingsToggleRow(
                title = t("双击返回键退出", "Double Back to exit"),
                checked = doubleBackExitEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_double_back_exit"),
                tag = "settings_double_back_exit",
                onFocused = onFocused,
                onClick = { onToggleDoubleBackExit(!doubleBackExitEnabled) },
            )
            RowGap()
            SettingsChoiceRow(
                title = t("定时关闭", "Sleep Timer"),
                value = sleepTimerLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_sleep_timer"),
                tag = "settings_sleep_timer",
                onFocused = onFocused,
                onClick = onOpenSleepTimerPicker,
            )
        SettingsGroupHeader(t("网络与配置", "Network & Setup"))
        SettingsChoiceRow(
            title = t("网络协议", "IP Protocol"),
            value = ipStackPreference.shortLabel(lang),
            textScale = textScale,
            focusRequester = requesterOf("settings_ip_stack"),
            tag = "settings_ip_stack",
            onFocused = onFocused,
            onClick = onOpenIpStackPicker,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("安全 DNS", "Encrypted DNS"),
            value = dnsMode.shortLabel(lang),
            textScale = textScale,
            focusRequester = requesterOf("settings_dns_mode"),
            tag = "settings_dns_mode",
            onFocused = onFocused,
            onClick = onOpenDnsModePicker,
        )
        RowGap()
        SettingsChoiceRow(
            title = "User-Agent",
            value = globalUaSummary,
            textScale = textScale,
            focusRequester = requesterOf("settings_global_ua"),
            tag = "settings_global_ua",
            onFocused = onFocused,
            onClick = onOpenGlobalUaPicker,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("自定义请求头", "Custom Headers"),
            value = globalHeadersSummary,
            textScale = textScale,
            focusRequester = requesterOf("settings_global_headers"),
            tag = "settings_global_headers",
            onFocused = onFocused,
            onClick = onOpenGlobalHeadersPicker,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("手机扫码配置", "Phone QR Setup"),
            value = t("管理播放源 · 遥控 · 备份", "Sources · Remote · Backup"),
            textScale = textScale,
            focusRequester = requesterOf("settings_source_config"),
            tag = "settings_source_config",
            onFocused = onFocused,
            onClick = onSourceConfigClick,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("还原默认设置", "Restore Defaults"),
            value = t("保留播放源与收藏", "Keeps playlists & favorites"),
            textScale = textScale,
            focusRequester = requesterOf("settings_reset_defaults"),
            tag = "settings_reset_defaults",
            onFocused = onFocused,
            onClick = onOpenResetDefaults,
        )
        }
    }
}

@Composable
private fun SettingsPlaylistsPage(
    lang: AppLang,
    sources: List<PlaylistSource>,
    activeSourceId: String?,
    autoUpdatePlaylistLabel: String,
    recentCount: Int,
    onOpenSourceManage: () -> Unit,
    onOpenGroupManage: () -> Unit,
    onRefreshPlaylistNow: () -> Unit,
    onOpenPlaylistIntervalPicker: () -> Unit,
    onOpenRecent: () -> Unit,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val activeSourceName = sources.firstOrNull { it.id == activeSourceId }?.name
        ?: sources.firstOrNull()?.name ?: t("未配置", "Not configured")
    val sourceManageSummary = if (sources.size > 1) {
        t("$activeSourceName · 共 ${sources.size} 个", "$activeSourceName · ${sources.size}")
    } else {
        activeSourceName
    }
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsPageHeader(SettingsPage.PLAYLISTS, lang, textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            SettingsGroupHeader(t("源与分组", "Sources & Groups"))
        SettingsChoiceRow(
            title = t("管理播放源", "Manage Playlists"),
            value = sourceManageSummary,
            textScale = textScale,
            focusRequester = requesterOf("settings_source_manage"),
            tag = "settings_source_manage",
            onFocused = onFocused,
            onClick = onOpenSourceManage,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("频道分组管理", "Channel Groups"),
            value = t("排序与隐藏", "Order & visibility"),
            textScale = textScale,
            focusRequester = requesterOf("settings_group_manage"),
            tag = "settings_group_manage",
            onFocused = onFocused,
            onClick = onOpenGroupManage,
        )
        SettingsGroupHeader(t("更新与记录", "Updates & History"))
        SettingsItem(
            text = t("立即更新全部播放源", "Update All Playlists"),
            textScale = textScale,
            focusRequester = requesterOf("settings_refresh_playlist"),
            tag = "settings_refresh_playlist",
            onFocused = onFocused,
            onClick = onRefreshPlaylistNow,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("自动更新", "Auto-update"),
            value = autoUpdatePlaylistLabel,
            textScale = textScale,
            focusRequester = requesterOf("settings_auto_playlist"),
            tag = "settings_auto_playlist",
            onFocused = onFocused,
            onClick = onOpenPlaylistIntervalPicker,
        )
        RowGap()
        SettingsItem(
            text = t("最近观看", "Recent Channels"),
            textScale = textScale,
            focusRequester = requesterOf(RecentDialogTags.SETTINGS_ENTRY),
            tag = RecentDialogTags.SETTINGS_ENTRY,
            onFocused = onFocused,
            onClick = onOpenRecent,
        )
        }
    }
}

@Composable
private fun SettingsEpgPage(
    lang: AppLang,
    epgEnabled: Boolean,
    drawerEpgMode: DrawerEpgMode,
    epgRetentionDays: Int,
    autoUpdateEpgLabel: String,
    epgOffsetMinutes: Int,
    epgUpdateOnPlaylistChange: Boolean,
    lastUpdateSummary: String,
    onToggleEpgEnabled: (Boolean) -> Unit,
    onOpenDrawerEpgModePicker: () -> Unit,
    onOpenRetentionPicker: () -> Unit,
    onOpenEpgIntervalPicker: () -> Unit,
    onOpenOffsetPicker: () -> Unit,
    onToggleEpgOnPlaylistChange: (Boolean) -> Unit,
    onRefreshEpgNow: () -> Unit,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsPageHeader(SettingsPage.EPG, lang, textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            SettingsGroupHeader(t("显示", "Display"))
            SettingsToggleRow(
                title = t("启用节目单", "Enable EPG"),
                checked = epgEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_epg_enabled"),
                tag = "settings_epg_enabled",
                onFocused = onFocused,
                onClick = { onToggleEpgEnabled(!epgEnabled) },
            )
            if (epgEnabled) {
                RowGap()
                SettingsChoiceRow(
                    title = t("右侧节目单", "Right EPG Panel"),
                    value = drawerEpgMode.localizedLabel(lang),
                    textScale = textScale,
                    focusRequester = requesterOf("settings_drawer_epg_mode"),
                    tag = "settings_drawer_epg_mode",
                    onFocused = onFocused,
                    onClick = onOpenDrawerEpgModePicker,
                )
                SettingsGroupHeader(t("更新与校时", "Updates & Time"))
                SettingsChoiceRow(
                    title = t("保留历史天数", "Keep Past Days"),
                    value = t("$epgRetentionDays 天", "$epgRetentionDays days"),
                    textScale = textScale,
                    focusRequester = requesterOf("settings_epg_retention"),
                    tag = "settings_epg_retention",
                    onFocused = onFocused,
                    onClick = onOpenRetentionPicker,
                )
                RowGap()
                SettingsChoiceRow(
                    title = t("自动更新", "Auto-update"),
                    value = autoUpdateEpgLabel,
                    textScale = textScale,
                    focusRequester = requesterOf("settings_auto_epg"),
                    tag = "settings_auto_epg",
                    onFocused = onFocused,
                    onClick = onOpenEpgIntervalPicker,
                )
                RowGap()
                SettingsChoiceRow(
                    title = t("时间偏移", "Time Offset"),
                    value = formatEpgOffsetLabel(epgOffsetMinutes, lang),
                    textScale = textScale,
                    focusRequester = requesterOf("settings_epg_offset"),
                    tag = "settings_epg_offset",
                    onFocused = onFocused,
                    onClick = onOpenOffsetPicker,
                )
                RowGap()
                SettingsToggleRow(
                    title = t("换源时自动更新", "Update on playlist change"),
                    checked = epgUpdateOnPlaylistChange,
                    textScale = textScale,
                    focusRequester = requesterOf("settings_epg_on_playlist_change"),
                    tag = "settings_epg_on_playlist_change",
                    onFocused = onFocused,
                    onClick = { onToggleEpgOnPlaylistChange(!epgUpdateOnPlaylistChange) },
                )
                RowGap()
                SettingsItem(
                    text = t("立即更新节目单", "Update EPG Now"),
                    textScale = textScale,
                    focusRequester = requesterOf("settings_refresh_epg"),
                    tag = "settings_refresh_epg",
                    onFocused = onFocused,
                    onClick = onRefreshEpgNow,
                )
                HelpText(lastUpdateSummary, start = 4.dp)
            }
        }
    }
}

@Composable
private fun SettingsAppearancePage(
    lang: AppLang,
    uiScaleLabel: String,
    uiTransparencyPct: Int,
    infoPanelTimeoutSec: Int,
    showInfoOnZap: Boolean,
    showClockInPlayer: Boolean,
    showExactResolution: Boolean,
    showFavoritesGroup: Boolean,
    showAllChannelsGroup: Boolean,
    infoOkModeLabel: String,
    logoCacheSummary: String,
    logoPrefetchEnabled: Boolean,
    logoLoadEnabled: Boolean,
    onOpenLanguagePicker: () -> Unit,
    onOpenUiScalePicker: () -> Unit,
    onOpenTransparencyPicker: () -> Unit,
    onOpenInfoTimeoutPicker: () -> Unit,
    onToggleShowInfoOnZap: (Boolean) -> Unit,
    onToggleShowClock: (Boolean) -> Unit,
    onToggleShowExactResolution: (Boolean) -> Unit,
    onToggleShowFavoritesGroup: (Boolean) -> Unit,
    onToggleShowAllGroup: (Boolean) -> Unit,
    onOpenInfoOkPicker: () -> Unit,
    onToggleLogoPrefetch: (Boolean) -> Unit,
    onToggleLogoLoad: (Boolean) -> Unit,
    onRefreshLogos: () -> Unit,
    onClearLogoCache: () -> Unit,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsPageHeader(SettingsPage.APPEARANCE, lang, textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            SettingsGroupHeader(t("界面", "Interface"))
        SettingsChoiceRow(
            title = "语言 / Language",
            value = lang.nativeName,
            textScale = textScale,
            focusRequester = requesterOf("settings_language"),
            tag = "settings_language",
            onFocused = onFocused,
            onClick = onOpenLanguagePicker,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("字体与台标大小", "Font & Logo Size"),
            value = uiScaleLabel,
            textScale = textScale,
            focusRequester = requesterOf("settings_ui_scale"),
            tag = "settings_ui_scale",
            onFocused = onFocused,
            onClick = onOpenUiScalePicker,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("界面透明度", "UI Transparency"),
            value = "$uiTransparencyPct%",
            textScale = textScale,
            focusRequester = requesterOf("settings_ui_transparency"),
            tag = "settings_ui_transparency",
            onFocused = onFocused,
            onClick = onOpenTransparencyPicker,
        )
        SettingsGroupHeader(t("信息卡与显示", "Info Card & Display"))
        SettingsChoiceRow(
            title = t("信息卡显示时长", "Info Card Timeout"),
            value = t("${infoPanelTimeoutSec} 秒", "${infoPanelTimeoutSec}s"),
            textScale = textScale,
            focusRequester = requesterOf("settings_info_panel_timeout"),
            tag = "settings_info_panel_timeout",
            onFocused = onFocused,
            onClick = onOpenInfoTimeoutPicker,
        )
        RowGap()
        SettingsToggleRow(
            title = t("换台显示信息卡", "Show info card on zap"),
            checked = showInfoOnZap,
            textScale = textScale,
            focusRequester = requesterOf("settings_show_info_on_zap"),
            tag = "settings_show_info_on_zap",
            onFocused = onFocused,
            onClick = { onToggleShowInfoOnZap(!showInfoOnZap) },
        )
        RowGap()
        SettingsToggleRow(
            title = t("显示时钟", "Show clock"),
            checked = showClockInPlayer,
            textScale = textScale,
            focusRequester = requesterOf("settings_show_clock"),
            tag = "settings_show_clock",
            onFocused = onFocused,
            onClick = { onToggleShowClock(!showClockInPlayer) },
        )
        RowGap()
        SettingsToggleRow(
            title = t("显示精确分辨率", "Show exact resolution"),
            checked = showExactResolution,
            textScale = textScale,
            focusRequester = requesterOf("settings_show_exact_resolution"),
            tag = "settings_show_exact_resolution",
            onFocused = onFocused,
            onClick = { onToggleShowExactResolution(!showExactResolution) },
        )
        RowGap()
        SettingsChoiceRow(
            title = t("信息卡 OK 键", "Info Card OK Key"),
            value = infoOkModeLabel,
            textScale = textScale,
            focusRequester = requesterOf("settings_info_ok_mode"),
            tag = "settings_info_ok_mode",
            onFocused = onFocused,
            onClick = onOpenInfoOkPicker,
        )
        SettingsGroupHeader(t("分组与台标", "Groups & Logos"))
        SettingsToggleRow(
            title = t("显示「收藏夹」分组", "Show Favorites group"),
            checked = showFavoritesGroup,
            textScale = textScale,
            focusRequester = requesterOf("settings_show_favorites_group"),
            tag = "settings_show_favorites_group",
            onFocused = onFocused,
            onClick = { onToggleShowFavoritesGroup(!showFavoritesGroup) },
        )
        RowGap()
        SettingsToggleRow(
            title = t("显示「全部」分组", "Show All Channels group"),
            checked = showAllChannelsGroup,
            textScale = textScale,
            focusRequester = requesterOf("settings_show_all_group"),
            tag = "settings_show_all_group",
            onFocused = onFocused,
            onClick = { onToggleShowAllGroup(!showAllChannelsGroup) },
        )
        RowGap()
        SettingsToggleRow(
            tag = "settings_logo_prefetch",
            title = t("台标预加载", "Logo Prefetch"),
            checked = logoPrefetchEnabled,
            textScale = textScale,
            focusRequester = requesterOf("settings_logo_prefetch"),
            onFocused = onFocused,
            onClick = { onToggleLogoPrefetch(!logoPrefetchEnabled) },
        )
        RowGap()
        SettingsToggleRow(
            tag = "settings_logo_load",
            title = t("显示台标", "Show Logos"),
            checked = logoLoadEnabled,
            textScale = textScale,
            focusRequester = requesterOf("settings_logo_load"),
            onFocused = onFocused,
            onClick = { onToggleLogoLoad(!logoLoadEnabled) },
        )
        RowGap()
        SettingsItem(
            text = t("刷新当前组台标", "Refresh Current Group Logos"),
            textScale = textScale,
            focusRequester = requesterOf("settings_logo_refresh"),
            tag = "settings_logo_refresh",
            onFocused = onFocused,
            onClick = onRefreshLogos,
        )
        RowGap()
        SettingsItem(
            text = t("清理台标缓存", "Clear Logo Cache"),
            textScale = textScale,
            focusRequester = requesterOf("settings_logo_clear"),
            tag = "settings_logo_clear",
            onFocused = onFocused,
            onClick = onClearLogoCache,
        )
        if (logoCacheSummary.isNotBlank()) {
            HelpText(logoCacheSummary, start = 4.dp)
        }
        }
    }
}

@Composable
private fun SettingsPlaybackPage(
    lang: AppLang,
    bufferLabel: String,
    videoDecoderMode: String,
    videoAspectMode: VideoAspectMode,
    perfHudEnabled: Boolean,
    currentChannelTitle: String,
    channelDecoderOverride: String,
    autoFrameRateEnabled: Boolean,
    rebuildOn4kZap: Boolean,
    defaultSubtitlesEnabled: Boolean,
    subtitlePreferredLang: String,
    audioSummary: String?,
    audioEntryLabel: String,
    audioSelectable: Boolean,
    audioOutputRoute: AudioOutputRoute,
    audioPassthroughMode: AudioPassthroughMode,
    audioDecoderMode: AudioDecoderMode,
    audioBoostPct: Int,
    audioDelayMs: Int,
    qualityMenuEnabled: Boolean,
    zapPreconnectEnabled: Boolean,
    multicastPrewarmEnabled: Boolean,
    jingcaiLabel: String,
    onOpenBufferPicker: () -> Unit,
    onOpenVideoDecoderPicker: () -> Unit,
    onCycleGlobalAspectMode: () -> Unit,
    onTogglePerfHud: (Boolean) -> Unit,
    onOpenChannelDecoderPicker: () -> Unit,
    onToggleAutoFrameRate: (Boolean) -> Unit,
    onToggleRebuild4kZap: (Boolean) -> Unit,
    onToggleDefaultSubtitles: (Boolean) -> Unit,
    onOpenSubtitleLangPicker: () -> Unit,
    onAudioTrackClick: () -> Unit,
    onOpenAudioPassthroughPicker: () -> Unit,
    onOpenAudioDecoderPicker: () -> Unit,
    onOpenAudioBoostPicker: () -> Unit,
    onOpenAudioDelayPicker: () -> Unit,
    onQualityMenuClick: () -> Unit,
    onToggleZapPreconnect: () -> Unit,
    onToggleMulticastPrewarm: () -> Unit,
    onOpenJingcaiPicker: () -> Unit,
    onOpenStreamDiag: () -> Unit,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val decoderLabel = if (videoDecoderMode == "SOFTWARE") t("软件解码", "Software") else t("硬件解码", "Hardware")
    val chDecLabel = when (channelDecoderOverride.uppercase()) {
        "HARDWARE" -> t("强制硬解", "Force HW")
        "SOFTWARE" -> t("强制软解", "Force SW")
        else -> t("跟随全局", "Follow Global")
    }
    val subLangLabel = when (subtitlePreferredLang) {
        "zh" -> t("中文", "Chinese")
        "en" -> t("英文", "English")
        else -> t("自动", "Auto")
    }
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsPageHeader(SettingsPage.PLAYBACK, lang, textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            SettingsGroupHeader(t("画面与解码", "Video & Decoder"))
            SettingsChoiceRow(
                title = t("画面比例", "Aspect Ratio"),
                value = videoAspectMode.localizedLabel(lang),
                textScale = textScale,
                focusRequester = requesterOf("settings_playback_aspect"),
                tag = "settings_playback_aspect",
                onFocused = onFocused,
                onClick = onCycleGlobalAspectMode,
            )
            RowGap()
            SettingsChoiceRow(
                title = t("起播缓冲", "Playback Buffer"),
                value = bufferLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_playback_buffer"),
                tag = "settings_playback_buffer",
                onFocused = onFocused,
                onClick = onOpenBufferPicker,
            )
            RowGap()
            SettingsChoiceRow(
                title = t("视频解码", "Video Decoder"),
                value = decoderLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_video_decoder"),
                tag = "settings_video_decoder",
                onFocused = onFocused,
                onClick = onOpenVideoDecoderPicker,
            )
            RowGap()
            SettingsChoiceRow(
                title = if (currentChannelTitle.isNotBlank()) t("本台解码：$currentChannelTitle", "Channel Decoder: $currentChannelTitle") else t("当前频道解码", "Channel Decoder"),
                value = chDecLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_channel_decoder_override"),
                tag = "settings_channel_decoder_override",
                onFocused = onFocused,
                onClick = onOpenChannelDecoderPicker,
            )
            RowGap()
            SettingsToggleRow(
                title = t("自动帧率匹配 (AFR)", "Auto Frame Rate (AFR)"),
                subtitle = t("切换时可能短暂黑屏", "May briefly blank screen"),
                checked = autoFrameRateEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_auto_frame_rate"),
                tag = "settings_auto_frame_rate",
                onFocused = onFocused,
                onClick = { onToggleAutoFrameRate(!autoFrameRateEnabled) },
            )
            RowGap()
            SettingsToggleRow(
                title = t("4K 切台防花屏", "4K Anti-Artifacting"),
                subtitle = t("仅 4K 切台花屏时开启", "Enable only on 4K artifacts"),
                checked = rebuildOn4kZap,
                textScale = textScale,
                focusRequester = requesterOf("settings_rebuild_4k_zap"),
                tag = "settings_rebuild_4k_zap",
                onFocused = onFocused,
                onClick = { onToggleRebuild4kZap(!rebuildOn4kZap) },
            )
            SettingsGroupHeader(t("音频与字幕", "Audio & Subtitles"))
            SettingsToggleRow(
                title = t("默认加载字幕", "Auto-load subtitles"),
                checked = defaultSubtitlesEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_default_subtitles"),
                tag = "settings_default_subtitles",
                onFocused = onFocused,
                onClick = { onToggleDefaultSubtitles(!defaultSubtitlesEnabled) },
            )
            RowGap()
            SettingsChoiceRow(
                title = t("首选字幕语言", "Preferred Subtitle Language"),
                value = subLangLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_subtitle_lang"),
                tag = "settings_subtitle_lang",
                onFocused = onFocused,
                onClick = onOpenSubtitleLangPicker,
            )
            RowGap()
            SettingsItem(
                text = audioEntryLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_audio_track"),
                tag = "settings_audio_track",
                onFocused = onFocused,
                onClick = onAudioTrackClick,
            )
            if (!audioSummary.isNullOrBlank()) {
                HelpText(t("当前：$audioSummary", "Current: $audioSummary"))
            }
            RowGap()
            SettingsChoiceRow(
                title = t("音频直通", "Audio Passthrough"),
                value = audioPassthroughMode.localizedLabel(lang),
                textScale = textScale,
                focusRequester = requesterOf("settings_audio_passthrough"),
                tag = "settings_audio_passthrough",
                onFocused = onFocused,
                onClick = onOpenAudioPassthroughPicker,
            )
            RowGap()
            SettingsChoiceRow(
                title = t("音频解码", "Audio Decoder"),
                value = audioDecoderMode.localizedLabel(lang),
                textScale = textScale,
                focusRequester = requesterOf("settings_audio_decoder"),
                tag = "settings_audio_decoder",
                onFocused = onFocused,
                onClick = onOpenAudioDecoderPicker,
            )
            RowGap()
            SettingsChoiceRow(
                title = t("音量增益", "Volume Boost"),
                value = if (audioBoostPct == 100) t("关闭", "Off") else "$audioBoostPct%",
                textScale = textScale,
                focusRequester = requesterOf("settings_audio_boost"),
                tag = "settings_audio_boost",
                onFocused = onFocused,
                onClick = onOpenAudioBoostPicker,
            )
            RowGap()
            SettingsChoiceRow(
                title = t("音画延迟 · ${audioOutputRoute.localizedLabel(lang)}", "Audio Delay · ${audioOutputRoute.localizedLabel(lang)}"),
                value = if (audioDelayMs == 0) "0 ms" else if (audioDelayMs > 0) "+$audioDelayMs ms" else "$audioDelayMs ms",
                textScale = textScale,
                focusRequester = requesterOf("settings_audio_delay"),
                tag = "settings_audio_delay",
                onFocused = onFocused,
                onClick = onOpenAudioDelayPicker,
            )
            if (qualityMenuEnabled) {
                RowGap()
                SettingsItem(
                    text = t("切换当前频道源", "Switch Channel Source"),
                    textScale = textScale,
                    focusRequester = requesterOf("settings_quality_menu"),
                    tag = "settings_quality_menu",
                    onFocused = onFocused,
                    onClick = onQualityMenuClick,
                )
            }
            SettingsGroupHeader(t("高级", "Advanced"))
            SettingsToggleRow(
                title = t("预连接相邻频道", "Neighbour Preconnect"),
                subtitle = t("加快换台，限流源建议关闭", "Faster zapping; off on strict servers"),
                checked = zapPreconnectEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_zap_preconnect"),
                tag = "settings_zap_preconnect",
                onFocused = onFocused,
                onClick = onToggleZapPreconnect,
            )
            RowGap()
            SettingsToggleRow(
                title = t("组播预热", "Multicast Prewarm"),
                subtitle = t("仅内网组播源使用", "Home ISP multicast only"),
                checked = multicastPrewarmEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_multicast_prewarm"),
                tag = "settings_multicast_prewarm",
                onFocused = onFocused,
                onClick = onToggleMulticastPrewarm,
            )
            RowGap()
            SettingsChoiceRow(
                title = t("码流兼容模式", "Stream Compatibility"),
                value = jingcaiLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_jingcai_experiment"),
                tag = "settings_jingcai_experiment",
                onFocused = onFocused,
                onClick = onOpenJingcaiPicker,
            )
            RowGap()
            SettingsToggleRow(
                title = t("性能监控浮层", "Performance HUD"),
                checked = perfHudEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_perf_hud"),
                tag = "settings_perf_hud",
                onFocused = onFocused,
                onClick = { onTogglePerfHud(!perfHudEnabled) },
            )
            RowGap()
            SettingsItem(
                text = t("码流诊断", "Stream Diagnostics"),
                textScale = textScale,
                focusRequester = requesterOf("settings_stream_diag"),
                tag = "settings_stream_diag",
                onFocused = onFocused,
                onClick = onOpenStreamDiag,
            )
        }
    }
}

@Composable
private fun SettingsRemotePage(
    lang: AppLang,
    upDownLabel: String,
    invertUpDown: Boolean,
    okLabel: String,
    digitsLabel: String,
    channelKeysEnabled: Boolean,
    onOpenUpDownPicker: () -> Unit,
    onToggleInvertUpDown: (Boolean) -> Unit,
    onOpenOkPicker: () -> Unit,
    onOpenDigitsPicker: () -> Unit,
    onToggleChannelKeys: () -> Unit,
    bindings: List<KeyBinding>,
    onOpenActionPicker: (RemoteAction) -> Unit,
    onResetCustomBindings: () -> Unit,
    onResetBindings: () -> Unit,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsPageHeader(SettingsPage.REMOTE, lang, textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            SettingsGroupHeader(t("常用设置", "Quick Settings"))
            SettingsChoiceRow(
                title = t("上下键", "Up / Down Keys"),
                value = upDownLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_remote_updown"),
                tag = "settings_remote_updown",
                onFocused = onFocused,
                onClick = onOpenUpDownPicker,
            )
            RowGap()
            SettingsToggleRow(
                title = t("上下键换台反转", "Invert Up / Down Zap"),
                subtitle = if (invertUpDown) {
                    t("↑ 频道+ · ↓ 频道-", "Up: CH+ · Down: CH-")
                } else {
                    t("↑ 频道- · ↓ 频道+", "Up: CH- · Down: CH+")
                },
                checked = invertUpDown,
                textScale = textScale,
                focusRequester = requesterOf("settings_remote_invert_updown"),
                tag = "settings_remote_invert_updown",
                onFocused = onFocused,
                onClick = { onToggleInvertUpDown(!invertUpDown) },
            )
            RowGap()
            SettingsChoiceRow(
                title = t("OK 键", "OK Key"),
                value = okLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_remote_ok"),
                tag = "settings_remote_ok",
                onFocused = onFocused,
                onClick = onOpenOkPicker,
            )
            RowGap()
            SettingsChoiceRow(
                title = t("数字键", "Numeric Keys"),
                value = digitsLabel,
                textScale = textScale,
                focusRequester = requesterOf("settings_remote_digits"),
                tag = "settings_remote_digits",
                onFocused = onFocused,
                onClick = onOpenDigitsPicker,
            )
            RowGap()
            SettingsToggleRow(
                title = t("遥控器频道 +/- 键", "Channel +/- Keys"),
                checked = channelKeysEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_remote_channel_keys"),
                tag = "settings_remote_channel_keys",
                onFocused = onFocused,
                onClick = onToggleChannelKeys,
            )

            SettingsGroupHeader(t("按键自定义", "Key Bindings"))
            for (action in RemoteBindings.CONFIGURABLE_ACTIONS) {
                val binding = bindings.firstOrNull { it.action == action }
                val shortStr = RemoteBindings.bindingSummary(binding, false, lang)
                val longStr = RemoteBindings.bindingSummary(binding, true, lang)
                val hasLong = binding?.longPressKeycodes?.isNotEmpty() == true
                val summary = if (!hasLong) {
                    t("短按：$shortStr", "Short: $shortStr")
                } else {
                    t("短按：$shortStr · 长按：$longStr", "Short: $shortStr · Long: $longStr")
                }
                SettingsChoiceRow(
                    title = action.localizedLabel(lang),
                    value = summary,
                    textScale = textScale,
                    focusRequester = requesterOf("settings_remote_action_${action.name}"),
                    tag = "settings_remote_action_${action.name}",
                    onFocused = onFocused,
                    onClick = { onOpenActionPicker(action) },
                )
                RowGap()
            }

            SettingsItem(
                text = t("重置自定义按键", "Reset Custom Keys"),
                textScale = textScale,
                focusRequester = requesterOf("settings_remote_bindings_reset"),
                tag = "settings_remote_bindings_reset",
                onFocused = onFocused,
                onClick = onResetCustomBindings,
            )
            RowGap()
            SettingsItem(
                text = t("恢复全部默认", "Restore All Defaults"),
                textScale = textScale,
                focusRequester = requesterOf("settings_remote_reset"),
                tag = "settings_remote_reset",
                onFocused = onFocused,
                onClick = onResetBindings,
            )
        }
    }
}

@Composable
private fun SettingsAboutPage(
    lang: AppLang,
    autoCheckUpdate: Boolean,
    updateState: InlineUpdateState,
    onToggleAutoCheckUpdate: (Boolean) -> Unit,
    onCheckUpdateClick: () -> Unit,
    onDownloadUpdateClick: () -> Unit,
    onOpenProjectInfo: () -> Unit,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onFocused: (String) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val versionDisplay = if (BuildConfig.VERSION_NAME.startsWith("v", ignoreCase = true)) {
        BuildConfig.VERSION_NAME
    } else {
        "v${BuildConfig.VERSION_NAME}"
    }
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsPageHeader(SettingsPage.ABOUT, lang, textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG)
        ) {
            SettingsAboutBrandHeader(
                lang = lang,
                versionDisplay = versionDisplay,
                textScale = textScale,
            )

            SettingsToggleRow(
                title = t("启动时自动检查更新", "Auto-check Updates"),
                checked = autoCheckUpdate,
                textScale = textScale,
                focusRequester = requesterOf("settings_auto_check_update"),
                tag = "settings_auto_check_update",
                onFocused = onFocused,
                onClick = { onToggleAutoCheckUpdate(!autoCheckUpdate) },
            )
            RowGap()

        val primaryLabel: String
        val primaryAction: () -> Unit
        when (updateState) {
            InlineUpdateState.Idle -> {
                primaryLabel = t("检查更新", "Check for Updates")
                primaryAction = onCheckUpdateClick
            }
            InlineUpdateState.Checking -> {
                primaryLabel = t("正在检查更新…", "Checking for updates…")
                primaryAction = {}
            }
            is InlineUpdateState.UpToDate -> {
                primaryLabel = t("重新检查更新", "Check Again")
                primaryAction = onCheckUpdateClick
            }
            is InlineUpdateState.Available -> {
                primaryLabel = t("下载并安装 ${updateState.info.latestTag}", "Download & Install ${updateState.info.latestTag}")
                primaryAction = onDownloadUpdateClick
            }
            is InlineUpdateState.Downloading -> {
                primaryLabel = t(
                    "正在下载 ${updateState.info.latestTag}… ${updateState.progress}%",
                    "Downloading ${updateState.info.latestTag}… ${updateState.progress}%"
                )
                primaryAction = {}
            }
            is InlineUpdateState.Failed -> {
                if (updateState.info != null) {
                    primaryLabel = t("重试下载 ${updateState.info.latestTag}", "Retry Download ${updateState.info.latestTag}")
                    primaryAction = onDownloadUpdateClick
                } else {
                    primaryLabel = t("重试检查更新", "Retry Update Check")
                    primaryAction = onCheckUpdateClick
                }
            }
        }

        SettingsItem(
            text = primaryLabel,
            textScale = textScale,
            focusRequester = requesterOf("settings_check_update"),
            tag = "settings_check_update",
            onFocused = onFocused,
            onClick = primaryAction,
        )

        val showRecheck = updateState is InlineUpdateState.Available ||
            (updateState is InlineUpdateState.Failed && updateState.info != null)
        if (showRecheck) {
            RowGap()
            SettingsItem(
                text = t("重新检查", "Check Again"),
                textScale = textScale,
                focusRequester = requesterOf("settings_recheck_update"),
                tag = "settings_recheck_update",
                onFocused = onFocused,
                onClick = onCheckUpdateClick,
            )
        }

        when (updateState) {
            InlineUpdateState.Idle -> Unit
            InlineUpdateState.Checking -> {
                HelpText(
                    text = t("正在连接 GitHub Releases，请稍候…", "Contacting GitHub Releases…"),
                    color = TvDesignTokens.TextSecondary,
                    start = 14.dp,
                )
            }
            is InlineUpdateState.UpToDate -> {
                val suffix = updateState.latestTag?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                InlineUpdateStatusBox(
                    text = t("当前已是最新版本$suffix", "Already up to date$suffix"),
                    bg = Color(0xFF16A34A).copy(alpha = 0.14f),
                    fg = Color(0xFF86EFAC),
                    textScale = textScale,
                )
            }
            is InlineUpdateState.Available -> {
                val info = updateState.info
                InlineUpdateStatusBox(
                    text = t(
                        "发现新版本 ${info.latestTag}（当前 ${info.currentVersion}）",
                        "Update ${info.latestTag} available (current ${info.currentVersion})"
                    ),
                    bg = TvDesignTokens.BrandLiteBlue.copy(alpha = 0.16f),
                    fg = TvDesignTokens.BrandLiteBlue,
                    textScale = textScale,
                )
            }
            is InlineUpdateState.Downloading -> {
                val pct = updateState.progress.coerceIn(0, 100)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(5.dp)
                            .clip(RoundedCornerShape(999.dp))
                            .background(Color.White.copy(alpha = 0.14f))
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth(pct / 100f)
                                .fillMaxHeight()
                                .clip(RoundedCornerShape(999.dp))
                                .background(TvDesignTokens.BrandLiteBlue)
                        )
                    }
                    Spacer(modifier = Modifier.height(6.dp))
                    Text(
                        text = t("下载完成后将自动拉起系统安装界面", "System installer will open automatically after download"),
                        style = MaterialTheme.typography.bodySmall.copy(fontSize = (11.5f * textScale).sp),
                        color = TvDesignTokens.TextMuted,
                    )
                }
            }
            is InlineUpdateState.Failed -> {
                InlineUpdateStatusBox(
                    text = t(updateState.messageZh, updateState.messageEn),
                    bg = Color(0xFFEF4444).copy(alpha = 0.14f),
                    fg = Color(0xFFFCA5A5),
                    textScale = textScale,
                )
            }
        }
            RowGap()
            SettingsChoiceRow(
                title = t("关于项目与开源协议", "About Project & License"),
                value = "GitHub · GPL-3.0",
                textScale = textScale,
                focusRequester = requesterOf("settings_about_project"),
                tag = "settings_about_project",
                onFocused = onFocused,
                onClick = onOpenProjectInfo,
            )
        }
    }
}
