package tv.iqtvlite.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag

@Composable
internal fun SettingsPickerRouter(
    pickerId: String,
    state: SettingsUiState,
    actions: SettingsActions,
    remoteUpDownHabit: RemoteHabits.UpDown,
    remoteOkHabit: RemoteHabits.Ok,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onGroupFocusChanged: (String?) -> Unit = {},
) {
    val lang = state.language
    fun t(zh: String, en: String): String = if (lang == AppLang.EN) en else zh

    if (pickerId == PICKER_WEB_QR) {
        SettingsWebQrView(
            lang = lang,
            webuiBackgroundEnabled = state.webuiBackgroundEnabled,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onToggleWebUiBackground = actions.onToggleWebUiBackground,
            onClose = actions.onClosePicker,
        )
        return
    }
    if (pickerId == PICKER_ABOUT_PROJECT) {
        SettingsAboutProjectView(
            lang = lang,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onClose = actions.onClosePicker,
        )
        return
    }
    if (pickerId == PICKER_STREAM_DIAG) {
        SettingsStreamDiagView(
            lang = lang,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onClose = actions.onClosePicker,
        )
        return
    }
    if (pickerId == PICKER_RESET_DEFAULTS) {
        SettingsResetDefaultsView(
            lang = lang,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onConfirm = {
                actions.onResetAllSettings()
                actions.onClosePicker()
            },
            onCancel = actions.onClosePicker,
        )
        return
    }
    if (pickerId == PICKER_SOURCES_MANAGE) {
        SettingsSourcesManageView(
            lang = lang,
            sources = state.sources,
            activeSourceId = state.activeSourceId,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onOpenDetail = { src -> actions.onOpenPicker("$PICKER_SOURCE_DETAIL_PREFIX${src.id}") },
            onOpenManualAdd = { actions.onOpenPicker(PICKER_SOURCE_MANUAL_ADD) },
            onOpenWebConfig = actions.onSourceConfigClick,
        )
        return
    }
    if (pickerId == PICKER_SOURCE_MANUAL_ADD) {
        SettingsSourceManualEditorView(
            lang = lang,
            initialName = "",
            initialUrl = "",
            initialEpgUrl = "",
            isEditing = false,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onSave = { name, url, epg ->
                actions.onSaveManualSource(null, name, url, epg)
                actions.onOpenPicker(PICKER_SOURCES_MANAGE)
            },
            onCancel = { actions.onOpenPicker(PICKER_SOURCES_MANAGE) },
        )
        return
    }
    if (pickerId.startsWith(PICKER_SOURCE_MANUAL_EDIT_PREFIX)) {
        val id = pickerId.removePrefix(PICKER_SOURCE_MANUAL_EDIT_PREFIX)
        val source = state.sources.firstOrNull { it.id == id }
        if (source != null) {
            SettingsSourceManualEditorView(
                lang = lang,
                initialName = source.name,
                initialUrl = source.url,
                initialEpgUrl = source.epgUrl,
                isEditing = true,
                textScale = textScale,
                scroll = scroll,
                requesterOf = requesterOf,
                onSave = { name, url, epg ->
                    actions.onSaveManualSource(source.id, name, url, epg)
                    actions.onOpenPicker("$PICKER_SOURCE_DETAIL_PREFIX${source.id}")
                },
                onCancel = { actions.onOpenPicker("$PICKER_SOURCE_DETAIL_PREFIX${source.id}") },
            )
            return
        }
    }
    if (pickerId.startsWith(PICKER_SOURCE_DETAIL_PREFIX)) {
        val id = pickerId.removePrefix(PICKER_SOURCE_DETAIL_PREFIX)
        val source = state.sources.firstOrNull { it.id == id }
        if (source != null) {
            SettingsSourceDetailView(
                lang = lang,
                source = source,
                isActive = source.id == state.activeSourceId,
                canDelete = state.sources.size > 1,
                textScale = textScale,
                scroll = scroll,
                requesterOf = requesterOf,
                onSwitchActive = {
                    actions.onSwitchSource(source)
                    actions.onClosePicker()
                },
                onToggleEnabled = { actions.onToggleSourceEnabled(source.id) },
                onRefreshSource = { actions.onRefreshSingleSource(source) },
                onOpenManualEdit = { actions.onOpenPicker("$PICKER_SOURCE_MANUAL_EDIT_PREFIX${source.id}") },
                onOpenWebConfig = actions.onSourceConfigClick,
                onDelete = {
                    actions.onDeleteSource(source.id)
                    actions.onOpenPicker(PICKER_SOURCES_MANAGE)
                },
            )
            return
        }
    }
    if (pickerId == PICKER_GLOBAL_HEADERS) {
        SettingsGlobalHeadersView(
            lang = lang,
            rawHeaders = state.globalCustomHeaders,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onOpenManualEdit = { actions.onOpenPicker(PICKER_GLOBAL_HEADERS_MANUAL) },
            onOpenWebConfig = actions.onSourceConfigClick,
            onClearAll = actions.onClearGlobalCustomHeaders,
        )
        return
    }
    if (pickerId == PICKER_GLOBAL_HEADERS_MANUAL) {
        SettingsGlobalHeadersManualView(
            lang = lang,
            initialHeaders = state.globalCustomHeaders,
            textScale = textScale,
            scroll = scroll,
            requesterOf = requesterOf,
            onSave = { raw ->
                actions.onSaveGlobalCustomHeaders(raw)
                actions.onOpenPicker(PICKER_GLOBAL_HEADERS)
            },
            onCancel = { actions.onOpenPicker(PICKER_GLOBAL_HEADERS) },
        )
        return
    }
    if (pickerId.startsWith(PICKER_REMOTE_ACTION_PREFIX)) {
        val actionName = pickerId.removePrefix(PICKER_REMOTE_ACTION_PREFIX)
        val action = RemoteAction.entries.firstOrNull { it.name == actionName }
        if (action != null) {
            SettingsRemoteActionPickerView(
                lang = lang,
                action = action,
                binding = state.remoteBindings.firstOrNull { it.action == action },
                captureRequest = state.captureRequest,
                textScale = textScale,
                scroll = scroll,
                requesterOf = requesterOf,
                onStartCapture = { longPress -> actions.onStartCapture(action, longPress) },
                onClearBinding = { longPress -> actions.onClearBinding(action, longPress) },
            )
            return
        }
    }

    val (title, options) = when (pickerId) {
        PICKER_LANGUAGE -> t("语言 / Language", "Language / 语言") to AppLang.entries.map { optionLang ->
            SettingsPickerOption(
                id = optionLang.code,
                title = optionLang.nativeName,
                description = "",
                selected = state.language == optionLang,
                onSelect = {
                    actions.onSelectLanguage(optionLang)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_UI_SCALE -> t("字体与台标大小", "Font & Logo Size") to UiScalePreset.entries.map { preset ->
            SettingsPickerOption(
                id = preset.id,
                title = preset.localizedLabel(lang),
                description = preset.localizedDescription(lang),
                selected = state.uiScale == preset,
                onSelect = {
                    actions.onSelectUiScale(preset)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_INFO_OK_MODE -> t("信息卡 OK 键", "Info Card OK Key") to listOf(
            SettingsPickerOption(
                id = "two_step",
                title = t("先显示信息", "Info First"),
                description = t("默认 · 再按 OK 进入操作栏", "Default · Press OK again for controls"),
                selected = state.infoOkMode == InfoCardPolicy.InfoOkMode.TWO_STEP,
                onSelect = {
                    actions.onSelectInfoOkMode(InfoCardPolicy.InfoOkMode.TWO_STEP)
                    actions.onClosePicker()
                },
            ),
            SettingsPickerOption(
                id = "direct",
                title = t("直达操作栏", "Direct Controls"),
                description = t("直接聚焦最近观看与快捷操作", "Focus recent channels & actions"),
                selected = state.infoOkMode == InfoCardPolicy.InfoOkMode.DIRECT,
                onSelect = {
                    actions.onSelectInfoOkMode(InfoCardPolicy.InfoOkMode.DIRECT)
                    actions.onClosePicker()
                },
            ),
        )
        PICKER_PLAYBACK_BUFFER -> t("起播缓冲", "Playback Buffer") to LoadControlTuning.TIERS.map { tier ->
            val desc = when (tier) {
                LoadControlTuning.TIER_FAST_MS -> t("默认 · 切台最快", "Default · Fastest zap")
                LoadControlTuning.TIER_BALANCED_MS -> t("速度与稳定兼顾", "Balanced")
                else -> t("弱网或高码率", "Slower networks / 4K")
            }
            SettingsPickerOption(
                id = "buf_$tier",
                title = LoadControlTuning.tierLabel(tier, lang),
                description = desc,
                selected = LoadControlTuning.sanitize(state.playbackBufferMin) == tier,
                onSelect = {
                    actions.onSelectPlaybackBuffer(tier)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_IP_STACK -> t("网络协议", "IP Protocol") to IpStackPreference.entries.map { pref ->
            SettingsPickerOption(
                id = pref.id,
                title = pref.shortLabel(lang),
                description = if (pref == IpStackPreference.IPV6_FIRST) {
                    t("默认 · 失败回退 IPv4", "Default · Fallback to IPv4")
                } else {
                    t("失败回退 IPv6", "Fallback to IPv6")
                },
                selected = state.ipStackPreference == pref,
                onSelect = {
                    actions.onSelectIpStackPreference(pref)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_DNS_MODE -> t("安全 DNS", "Encrypted DNS") to DnsMode.entries.map { mode ->
            SettingsPickerOption(
                id = mode.id,
                title = mode.shortLabel(lang),
                description = mode.description(lang),
                selected = state.dnsMode == mode,
                onSelect = {
                    actions.onSelectDnsMode(mode)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_EPG_OFFSET -> t("时间偏移", "Time Offset") to listOf(
            -720, -480, -240, -120, -60, -30, 0, 30, 60, 120, 240, 480, 720
        ).map { mins ->
            SettingsPickerOption(
                id = "epg_off_$mins",
                title = formatEpgOffsetLabel(mins, lang),
                description = if (mins == 0) t("默认", "Default") else "",
                selected = state.epgOffsetMinutes == mins,
                onSelect = {
                    actions.onSelectEpgOffsetMinutes(mins)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_CHANNEL_DECODER -> {
            val chName = state.currentChannelTitle.ifBlank { t("当前频道", "Current Channel") }
            val opts = listOf(
                Triple("auto", t("跟随全局", "Follow Global"), t("默认", "Default")),
                Triple("HARDWARE", t("强制硬解", "Force Hardware"), ""),
                Triple("SOFTWARE", t("强制软解", "Force Software"), ""),
            ).map { (modeId, titleTxt, descTxt) ->
                SettingsPickerOption(
                    id = "ch_dec_$modeId",
                    title = titleTxt,
                    description = descTxt,
                    selected = state.channelDecoderOverride.equals(modeId, ignoreCase = true),
                    onSelect = {
                        actions.onSelectChannelDecoderOverride(modeId)
                        actions.onClosePicker()
                    },
                )
            }
            t("本台解码：$chName", "Channel Decoder: $chName") to opts
        }
        PICKER_AUDIO_PASSTHROUGH -> t("音频直通", "Audio Passthrough") to AudioPassthroughMode.entries.map { mode ->
            SettingsPickerOption(
                id = "audio_pt_${mode.id}",
                title = mode.localizedLabel(lang),
                description = mode.description(lang),
                selected = state.audioPassthroughMode == mode,
                onSelect = {
                    actions.onSelectAudioPassthroughMode(mode)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_AUDIO_DECODER -> t("音频解码", "Audio Decoder") to AudioDecoderMode.entries.map { mode ->
            SettingsPickerOption(
                id = "audio_dec_${mode.id}",
                title = mode.localizedLabel(lang),
                description = mode.description(lang),
                selected = state.audioDecoderMode == mode,
                onSelect = {
                    actions.onSelectAudioDecoderMode(mode)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_AUDIO_BOOST -> t("音量增益", "Volume Boost") to listOf(100, 110, 120, 135, 150).map { pct ->
            SettingsPickerOption(
                id = "boost_$pct",
                title = if (pct == 100) t("关闭", "Off") else "$pct%",
                description = if (pct == 100) t("默认", "Default") else "",
                selected = state.audioBoostPct == pct,
                onSelect = {
                    actions.onSelectAudioBoostPct(pct)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_AUDIO_DELAY -> {
            val routeTitle = state.audioOutputRoute.localizedLabel(lang)
            val delays = listOf(-500, -300, -200, -100, -50, 0, 50, 100, 150, 200, 300, 500)
            t("音画延迟 · $routeTitle", "Audio Delay · $routeTitle") to delays.map { ms ->
                val label = when {
                    ms == 0 -> "0 ms"
                    ms > 0 -> "+$ms ms"
                    else -> "$ms ms"
                }
                SettingsPickerOption(
                    id = "delay_$ms",
                    title = label,
                    description = when {
                        ms > 0 -> t("声音延后", "Delay audio")
                        ms < 0 -> t("声音提前", "Advance audio")
                        else -> t("默认", "Default")
                    },
                    selected = state.audioDelayMs == ms,
                    onSelect = {
                        actions.onSelectAudioDelayMs(ms)
                        actions.onClosePicker()
                    },
                )
            }
        }
        PICKER_JINGCAI -> t("码流兼容模式", "Stream Compatibility") to JingcaiExperiment.Mode.entries
            .filter { mode ->
                // C 与 H 为纯占位/手动对照模式，默认隐藏，除非当前已经选中
                (mode != JingcaiExperiment.Mode.C && mode != JingcaiExperiment.Mode.H) || state.jingcaiExperiment == mode
            }
            .map { mode ->
                SettingsPickerOption(
                    id = mode.id,
                    title = mode.localizedLabel(lang),
                    description = if (mode == JingcaiExperiment.Mode.OFF) {
                        t("默认", "Default")
                    } else {
                        t("仅播放异常时尝试", "Use only on playback issues")
                    },
                    selected = state.jingcaiExperiment == mode,
                    onSelect = {
                        actions.onSelectJingcaiExperiment(mode)
                        actions.onClosePicker()
                    },
                )
            }
        PICKER_AUTO_PLAYLIST -> t("自动更新", "Auto-update") to AutoUpdateConfig.Interval.entries.map { iv ->
            SettingsPickerOption(
                id = iv.name,
                title = iv.localizedLabel(lang),
                description = if (iv == AutoUpdateConfig.DEFAULT) t("默认", "Default") else "",
                selected = state.autoUpdatePlaylist == iv,
                onSelect = {
                    actions.onSelectPlaylistInterval(iv)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_AUTO_EPG -> t("自动更新", "Auto-update") to AutoUpdateConfig.EPG_HOURS_ORDER.map { iv ->
            SettingsPickerOption(
                id = iv.name,
                title = iv.localizedLabel(lang),
                description = if (iv == AutoUpdateConfig.DEFAULT) t("默认", "Default") else "",
                selected = state.autoUpdateEpg == iv,
                onSelect = {
                    actions.onSelectEpgInterval(iv)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_DRAWER_EPG_MODE -> t("右侧节目单", "Right EPG Panel") to DrawerEpgMode.entries.map { mode ->
            SettingsPickerOption(
                id = "drawer_epg_${mode.id}",
                title = mode.localizedLabel(lang),
                description = mode.localizedDescription(lang),
                selected = state.drawerEpgMode == mode,
                onSelect = {
                    actions.onSelectDrawerEpgMode(mode)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_EPG_RETENTION -> t("保留历史天数", "Keep Past Days") to listOf(1, 3, 5, 7, 14, 21).map { d ->
            SettingsPickerOption(
                id = "epg_days_$d",
                title = t("$d 天", "$d days"),
                description = if (d == 7) t("默认", "Default") else "",
                selected = state.epgRetentionDays == d,
                onSelect = {
                    actions.onSelectEpgRetentionDays(d)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_UI_TRANSPARENCY -> t("界面透明度", "UI Transparency") to listOf(0, 10, 18, 30, 45, 60).map { pct ->
            SettingsPickerOption(
                id = "alpha_$pct",
                title = "$pct%",
                description = if (pct == 18) t("默认", "Default") else "",
                selected = state.uiTransparencyPct == pct,
                onSelect = {
                    actions.onSelectUiTransparencyPct(pct)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_INFO_TIMEOUT -> t("信息卡显示时长", "Info Card Timeout") to listOf(3, 5, 8, 12, 15).map { sec ->
            SettingsPickerOption(
                id = "timeout_$sec",
                title = t("${sec} 秒", "${sec}s"),
                description = if (sec == 5) t("默认", "Default") else "",
                selected = state.infoPanelTimeoutSec == sec,
                onSelect = {
                    actions.onSelectInfoPanelTimeoutSec(sec)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_VIDEO_DECODER -> t("视频解码", "Video Decoder") to listOf(
            SettingsPickerOption(
                id = "HARDWARE",
                title = t("硬件解码", "Hardware"),
                description = t("默认", "Default"),
                selected = state.videoDecoderMode != "SOFTWARE",
                onSelect = {
                    actions.onSelectVideoDecoderMode("HARDWARE")
                    actions.onClosePicker()
                },
            ),
            SettingsPickerOption(
                id = "SOFTWARE",
                title = t("软件解码", "Software"),
                description = t("仅异常或黑屏时使用", "Fallback for playback issues"),
                selected = state.videoDecoderMode == "SOFTWARE",
                onSelect = {
                    actions.onSelectVideoDecoderMode("SOFTWARE")
                    actions.onClosePicker()
                },
            ),
        )
        PICKER_WEBVIEW_QUALITY -> t("网页默认画质", "Default Web Quality") to WebQualityPreference.entries.map { pref ->
            SettingsPickerOption(
                id = "webview_quality_${pref.id}",
                title = pref.localizedLabel(lang),
                description = pref.localizedDescription(lang),
                selected = state.webQualityPreference == pref,
                onSelect = {
                    actions.onSelectWebQualityPreference(pref)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_SUBTITLE_LANG -> t("首选字幕语言", "Preferred Subtitle Language") to listOf(
            SettingsPickerOption(
                id = "auto",
                title = t("自动", "Auto"),
                description = t("默认", "Default"),
                selected = state.subtitlePreferredLang == "auto",
                onSelect = { actions.onSelectSubtitlePreferredLang("auto"); actions.onClosePicker() },
            ),
            SettingsPickerOption(
                id = "zh",
                title = t("中文", "Chinese"),
                selected = state.subtitlePreferredLang == "zh",
                onSelect = { actions.onSelectSubtitlePreferredLang("zh"); actions.onClosePicker() },
            ),
            SettingsPickerOption(
                id = "en",
                title = t("英文", "English"),
                selected = state.subtitlePreferredLang == "en",
                onSelect = { actions.onSelectSubtitlePreferredLang("en"); actions.onClosePicker() },
            ),
        )
        PICKER_GROUP_SORT -> t("分组排序", "Group Sorting") to listOf(
            Triple("DEFAULT", t("按播放源顺序", "Playlist Order"), t("默认", "Default")),
            Triple("NAME", t("按名称排序", "By Name"), ""),
            Triple("MANUAL", t("手动排序", "Manual Order"), t("←/→ 调整顺序", "←/→ to reorder")),
        ).map { (mode, label, desc) ->
            SettingsPickerOption(
                id = mode,
                title = label,
                description = desc,
                selected = state.activeGroupConfig.sortMode == mode,
                onSelect = {
                    val sid = state.activeSourceId ?: "default"
                    actions.onUpdateSourceGroupConfig(sid, state.activeGroupConfig.copy(sortMode = mode))
                    actions.onClosePicker()
                },
            )
        }
        PICKER_GROUP_MANAGE -> {
            val sid = state.activeSourceId ?: "default"
            val cfg = state.activeGroupConfig
            val sortLabel = when (cfg.sortMode) {
                "NAME" -> t("按名称", "By Name")
                "MANUAL" -> t("手动排序", "Manual")
                else -> t("默认", "Default")
            }
            val opts = buildList {
                add(
                    SettingsPickerOption(
                        id = "grp_sort_mode",
                        title = t("排序方式：$sortLabel", "Sort: $sortLabel"),
                        selected = false,
                        onSelect = { actions.onOpenPicker(PICKER_GROUP_SORT) },
                    )
                )
                add(
                    SettingsPickerOption(
                        id = "grp_show_all",
                        title = t("全部显示", "Show All"),
                        selected = cfg.hiddenGroups.isEmpty(),
                        onSelect = {
                            actions.onUpdateSourceGroupConfig(sid, cfg.copy(hiddenGroups = emptySet()))
                        },
                    )
                )
                add(
                    SettingsPickerOption(
                        id = "grp_hide_all",
                        title = t("全部隐藏", "Hide All"),
                        selected = state.allGroupNames.isNotEmpty() && cfg.hiddenGroups.containsAll(state.allGroupNames),
                        onSelect = {
                            actions.onUpdateSourceGroupConfig(sid, cfg.copy(hiddenGroups = state.allGroupNames.toSet()))
                        },
                    )
                )
                val orderedNames = if (cfg.sortMode == "MANUAL" && cfg.manualOrder.isNotEmpty()) {
                    val kept = cfg.manualOrder.filter { it in state.allGroupNames }
                    kept + state.allGroupNames.filter { it !in kept }
                } else {
                    state.allGroupNames
                }
                orderedNames.forEach { gName ->
                    val visible = gName !in cfg.hiddenGroups
                    val desc = if (cfg.sortMode == "MANUAL") {
                        val visLabel = if (visible) t("显示", "Visible") else t("隐藏", "Hidden")
                        "$visLabel · ${t("←/→ 排序", "←/→ Move")}"
                    } else {
                        if (visible) t("显示", "Visible") else t("隐藏", "Hidden")
                    }
                    add(
                        SettingsPickerOption(
                            id = "grp_toggle_$gName",
                            title = gName,
                            description = desc,
                            selected = visible,
                            onSelect = {
                                val nextHidden = if (visible) cfg.hiddenGroups + gName else cfg.hiddenGroups - gName
                                actions.onUpdateSourceGroupConfig(sid, cfg.copy(hiddenGroups = nextHidden))
                            },
                        )
                    )
                }
            }
            t("频道分组管理", "Channel Groups") to opts
        }
        PICKER_REMOTE_UPDOWN -> t("上下键", "Up / Down Keys") to RemoteHabits.UpDown.entries.map { h ->
            SettingsPickerOption(
                id = h.name,
                title = h.localizedLabel(lang),
                description = if (h == RemoteHabits.UpDown.CHANNEL_STEP) t("默认", "Default") else "",
                selected = remoteUpDownHabit == h,
                onSelect = {
                    actions.onSelectRemoteUpDown(h)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_REMOTE_OK -> t("OK 键", "OK Key") to RemoteHabits.Ok.entries.map { h ->
            SettingsPickerOption(
                id = h.name,
                title = h.localizedLabel(lang),
                description = if (h == RemoteHabits.Ok.CONFIRM) t("默认", "Default") else "",
                selected = remoteOkHabit == h,
                onSelect = {
                    actions.onSelectRemoteOk(h)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_REMOTE_DIGITS -> t("数字键", "Numeric Keys") to RemoteHabits.Digits.entries.map { h ->
            SettingsPickerOption(
                id = h.name,
                title = h.localizedLabel(lang),
                description = if (h == RemoteHabits.Digits.DIRECT) {
                    t("默认 · 停顿后跳台", "Default · Jump after pause")
                } else {
                    t("输入后按 OK 跳台", "Press OK after typing")
                },
                selected = state.remoteDigits == h,
                onSelect = {
                    actions.onSelectRemoteDigits(h)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_GLOBAL_UA -> {
            val current = state.globalUserAgent.trim()
            val presetValues = GLOBAL_UA_PRESETS.map { if (it.value == "auto") "" else it.value }
            val isCustom = current.isNotEmpty() && current !in presetValues
            val baseOpts = GLOBAL_UA_PRESETS.map { preset ->
                val actual = if (preset.value == "auto") "" else preset.value
                SettingsPickerOption(
                    id = "ua_${preset.value}",
                    title = if (lang == AppLang.EN) preset.titleEn else preset.titleZh,
                    description = if (lang == AppLang.EN) preset.descEn else preset.descZh,
                    selected = current == actual,
                    onSelect = {
                        actions.onSelectGlobalUserAgent(actual)
                        actions.onClosePicker()
                    },
                )
            }
            val allOpts = if (isCustom) {
                listOf(
                    SettingsPickerOption(
                        id = "ua_custom",
                        title = t("自定义：$current", "Custom: $current"),
                        description = "",
                        selected = true,
                        onSelect = { actions.onClosePicker() },
                    )
                ) + baseOpts
            } else baseOpts
            "User-Agent" to allOpts
        }
        PICKER_SLEEP_TIMER -> {
            val curMinutes = state.sleepTimerMinutes
            t("定时关闭", "Sleep Timer") to SleepTimerPolicy.PRESETS_MINUTES.map { mins ->
                SettingsPickerOption(
                    id = "sleep_$mins",
                    title = SleepTimerPolicy.presetLabel(mins, lang),
                    selected = curMinutes == mins && (mins > 0 || state.sleepTimerRemainingLabel.isBlank()),
                    onSelect = {
                        actions.onSelectSleepTimerMinutes(mins)
                        actions.onClosePicker()
                    },
                )
            }
        }
        else -> t("选项", "Options") to emptyList()
    }

    SettingsOptionPickerView(
        pickerId = pickerId,
        title = title,
        options = options,
        textScale = textScale,
        scroll = scroll,
        requesterOf = requesterOf,
        useOptionIdFocus = pickerId == PICKER_GROUP_MANAGE,
        onOptionFocused = { id ->
            val grp = if (id.startsWith("grp_toggle_")) id.removePrefix("grp_toggle_") else null
            onGroupFocusChanged(grp)
        },
    )
}

@Composable
private fun SettingsOptionPickerView(
    pickerId: String,
    title: String,
    options: List<SettingsPickerOption>,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    useOptionIdFocus: Boolean = false,
    onOptionFocused: (String) -> Unit = {},
) {
    // 打开选择器时默认聚焦到当前已选中项（非分组多选列表），避免长列表永远停在第 0 项
    LaunchedEffect(pickerId) {
        if (!useOptionIdFocus) {
            val selectedIdx = options.indexOfFirst { it.selected }
            if (selectedIdx > 0) {
                repeat(2) { androidx.compose.runtime.withFrameNanos { } }
                runCatching { requesterOf("picker_opt_$selectedIdx").requestFocus() }
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = title, tag = "settings_picker_title", textScale = textScale)
        options.forEachIndexed { index, opt ->
            val focusKey = if (useOptionIdFocus && index > 0) "picker_id_${opt.id}" else "picker_opt_$index"
            androidx.compose.runtime.key(if (useOptionIdFocus) opt.id else index) {
                SettingsRadioRow(
                    title = opt.title,
                    description = opt.description,
                    selected = opt.selected,
                    textScale = textScale,
                    focusRequester = requesterOf(focusKey),
                    tag = "picker_opt_$index",
                    onFocus = { onOptionFocused(opt.id) },
                    onClick = opt.onSelect,
                )
            }
            if (index != options.lastIndex) RowGap()
        }
    }
}
