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
                description = if (optionLang == AppLang.ZH) "使用简体中文显示菜单、节目单与网页控制台" else "Use English for TV UI, EPG badges & Web Console",
                selected = state.language == optionLang,
                onSelect = {
                    actions.onSelectLanguage(optionLang)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_UI_SCALE -> t("文字与台标大小", "Text & Logo Size") to UiScalePreset.entries.map { preset ->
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
        PICKER_INFO_OK_MODE -> t("信息卡 OK 行为", "Info Card OK Action") to listOf(
            SettingsPickerOption(
                id = "two_step",
                title = t("两段式", "Two-step"),
                description = t("按一次确认键显示频道信息，再按一次进入最近观看快切", "First OK shows channel info, second OK opens recent channels"),
                selected = state.infoOkMode == InfoCardPolicy.InfoOkMode.TWO_STEP,
                onSelect = {
                    actions.onSelectInfoOkMode(InfoCardPolicy.InfoOkMode.TWO_STEP)
                    actions.onClosePicker()
                },
            ),
            SettingsPickerOption(
                id = "direct",
                title = t("直达最近观看", "Direct Recent Strip"),
                description = t("按一次确认键直接聚焦最近观看与快捷控制", "Single OK jumps directly to recent channels and quick controls"),
                selected = state.infoOkMode == InfoCardPolicy.InfoOkMode.DIRECT,
                onSelect = {
                    actions.onSelectInfoOkMode(InfoCardPolicy.InfoOkMode.DIRECT)
                    actions.onClosePicker()
                },
            ),
        )
        PICKER_PLAYBACK_BUFFER -> t("起播缓冲", "Playback Buffer") to LoadControlTuning.TIERS.map { tier ->
            val desc = when (tier) {
                LoadControlTuning.TIER_FAST_MS -> t("切台最快，适合高速稳定网络", "Fastest channel switching on stable networks")
                LoadControlTuning.TIER_BALANCED_MS -> t("兼顾切台速度与播放稳定性", "Balanced speed and stability")
                else -> t("弱网或高码率 4K 更不易卡顿", "More resilient on slower networks or 4K streams")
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
        PICKER_IP_STACK -> t("网络协议优先级", "IP Protocol Priority") to IpStackPreference.entries.map { pref ->
            SettingsPickerOption(
                id = pref.id,
                title = pref.shortLabel(lang),
                description = if (pref == IpStackPreference.IPV6_FIRST) {
                    t("默认优先 IPv6 连接，不可用时自动回退 IPv4", "Prefer IPv6 first and automatically fall back to IPv4")
                } else {
                    t("优先 IPv4 连接，不可用时自动回退 IPv6", "Prefer IPv4 first and automatically fall back to IPv6")
                },
                selected = state.ipStackPreference == pref,
                onSelect = {
                    actions.onSelectIpStackPreference(pref)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_DNS_MODE -> t("加密 DNS (DoH)", "Encrypted DNS (DoH)") to DnsMode.entries.map { mode ->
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
        PICKER_EPG_OFFSET -> t("EPG 时区偏移", "EPG Timezone Offset") to listOf(
            -720, -480, -240, -120, -60, -30, 0, 30, 60, 120, 240, 480, 720
        ).map { mins ->
            SettingsPickerOption(
                id = "epg_off_$mins",
                title = formatEpgOffsetLabel(mins, lang),
                description = if (mins == 0) t("使用节目单原始时间戳", "Use original EPG timestamps") else t("整体平移 EPG 显示与当前节目匹配窗口", "Shift displayed EPG schedule times"),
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
                Triple("auto", t("跟随全局设置", "Follow Global Setting"), t("使用全局视频解码偏好", "Use global decoder setting")),
                Triple("HARDWARE", t("仅此频道强制硬解", "Force Hardware (This Channel)"), t("即使失败也不降级，直接优先 MediaCodec 硬解", "Prefer MediaCodec hardware decoder for this channel")),
                Triple("SOFTWARE", t("仅此频道强制软解", "Force Software (This Channel)"), t("切到此频道立即启用软件/FFmpeg 解码，免除等待", "Use software/FFmpeg decoder directly for this channel")),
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
            t("当前频道解码：$chName", "Channel Decoder: $chName") to opts
        }
        PICKER_AUDIO_PASSTHROUGH -> t("音频直通 (Passthrough)", "Audio Passthrough") to AudioPassthroughMode.entries.map { mode ->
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
                description = if (pct == 100) t("原声旁路，零额外音频处理", "Bypass, zero DSP overhead") else t("软限幅响度增强，防止爆音", "Soft-clipped PCM gain boost"),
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
                        ms > 0 -> t("声音比画面快时选正值", "Delay audio when sound leads video")
                        ms < 0 -> t("声音比画面慢时选负值", "Advance audio when sound lags video")
                        else -> t("保持原始音画同步时间轴", "Keep original A/V sync")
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
                        t("常规频道保持关闭即可", "Keep off for normal channels")
                    } else {
                        t("仅当个别频道只出声不出画或卡死时尝试，下次切台生效", "Try only if a stream has audio without video or freezes; applies on next tune")
                    },
                    selected = state.jingcaiExperiment == mode,
                    onSelect = {
                        actions.onSelectJingcaiExperiment(mode)
                        actions.onClosePicker()
                    },
                )
            }
        PICKER_AUTO_PLAYLIST -> t("自动更新列表", "Auto-update Playlist") to AutoUpdateConfig.Interval.entries.map { iv ->
            SettingsPickerOption(
                id = iv.name,
                title = iv.localizedLabel(lang),
                selected = state.autoUpdatePlaylist == iv,
                onSelect = {
                    actions.onSelectPlaylistInterval(iv)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_AUTO_EPG -> t("更新频率", "Update Frequency") to AutoUpdateConfig.EPG_HOURS_ORDER.map { iv ->
            SettingsPickerOption(
                id = iv.name,
                title = iv.localizedLabel(lang),
                selected = state.autoUpdateEpg == iv,
                onSelect = {
                    actions.onSelectEpgInterval(iv)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_DRAWER_EPG_MODE -> t("选台列表节目单", "Channel Drawer EPG") to DrawerEpgMode.entries.map { mode ->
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
        PICKER_EPG_RETENTION -> t("保存节目预告天数", "EPG Retention Days") to listOf(1, 3, 5, 7, 14, 21).map { d ->
            SettingsPickerOption(
                id = "epg_days_$d",
                title = t("$d 天", "$d days"),
                selected = state.epgRetentionDays == d,
                onSelect = {
                    actions.onSelectEpgRetentionDays(d)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_UI_TRANSPARENCY -> t("用户界面透明度", "UI Transparency") to listOf(0, 10, 18, 30, 45, 60).map { pct ->
            SettingsPickerOption(
                id = "alpha_$pct",
                title = "$pct%",
                description = if (pct == 18) t("默认通透质感", "Default balanced opacity") else "",
                selected = state.uiTransparencyPct == pct,
                onSelect = {
                    actions.onSelectUiTransparencyPct(pct)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_INFO_TIMEOUT -> t("信息面板消失时间", "Info Panel Timeout") to listOf(3, 5, 8, 12, 15).map { sec ->
            SettingsPickerOption(
                id = "timeout_$sec",
                title = t("${sec} 秒", "${sec}s"),
                selected = state.infoPanelTimeoutSec == sec,
                onSelect = {
                    actions.onSelectInfoPanelTimeoutSec(sec)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_VIDEO_DECODER -> t("视频解码器", "Video Decoder") to listOf(
            SettingsPickerOption(
                id = "HARDWARE",
                title = t("硬件解码", "Hardware"),
                description = t("省电流畅，适合绝大多数电视与盒子", "Smooth and power-efficient for most devices"),
                selected = state.videoDecoderMode != "SOFTWARE",
                onSelect = {
                    actions.onSelectVideoDecoderMode("HARDWARE")
                    actions.onClosePicker()
                },
            ),
            SettingsPickerOption(
                id = "SOFTWARE",
                title = t("软件解码", "Software"),
                description = t("兼容极少数特殊视频格式，耗电与占用较高", "Fallback for uncommon video formats; higher CPU usage"),
                selected = state.videoDecoderMode == "SOFTWARE",
                onSelect = {
                    actions.onSelectVideoDecoderMode("SOFTWARE")
                    actions.onClosePicker()
                },
            ),
        )
        PICKER_SUBTITLE_LANG -> t("首选字幕语言", "Preferred Subtitle Language") to listOf(
            SettingsPickerOption(
                id = "auto",
                title = t("自动", "Auto"),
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
        PICKER_GROUP_SORT -> t("频道组排序方式", "Group Sorting") to listOf(
            "DEFAULT" to t("按节目列表顺序", "Playlist Order"),
            "NAME" to t("按名称排序", "By Name"),
            "MANUAL" to t("手动排序", "Manual Order"),
        ).map { (mode, label) ->
            SettingsPickerOption(
                id = mode,
                title = label,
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
                "NAME" -> t("按名称排序", "By Name")
                "MANUAL" -> t("手动排序", "Manual Order")
                else -> t("按节目列表顺序", "Playlist Order")
            }
            val opts = buildList {
                add(
                    SettingsPickerOption(
                        id = "grp_sort_mode",
                        title = t("分组排序：$sortLabel", "Sort: $sortLabel"),
                        selected = false,
                        onSelect = { actions.onOpenPicker(PICKER_GROUP_SORT) },
                    )
                )
                add(
                    SettingsPickerOption(
                        id = "grp_show_all",
                        title = t("显示所有频道组", "Show All Groups"),
                        selected = cfg.hiddenGroups.isEmpty(),
                        onSelect = {
                            actions.onUpdateSourceGroupConfig(sid, cfg.copy(hiddenGroups = emptySet()))
                        },
                    )
                )
                add(
                    SettingsPickerOption(
                        id = "grp_hide_all",
                        title = t("隐藏所有频道组", "Hide All Groups"),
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
                        val visLabel = if (visible) t("可见 · OK 隐藏", "Visible · OK hide") else t("已隐藏 · OK 显示", "Hidden · OK show")
                        "$visLabel · ${t("←/→ 调整顺序", "←/→ Reorder")}"
                    } else {
                        if (visible) t("可见", "Visible") else t("已隐藏", "Hidden")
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
            t("管理频道组", "Manage Channel Groups") to opts
        }
        PICKER_REMOTE_UPDOWN -> t("上下键预设", "Up / Down Preset") to RemoteHabits.UpDown.entries.map { h ->
            SettingsPickerOption(
                id = h.name,
                title = h.localizedLabel(lang),
                description = if (h == RemoteHabits.UpDown.CHANNEL_STEP) {
                    t("全屏按 ↑ / ↓ 直接切上一台 / 下一台", "Up / Down zaps previous / next channel")
                } else {
                    t("全屏按 ↑ / ↓ 呼出频道列表", "Up / Down opens channel list drawer")
                },
                selected = remoteUpDownHabit == h,
                onSelect = {
                    actions.onSelectRemoteUpDown(h)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_REMOTE_OK -> t("OK 键预设", "OK Key Preset") to RemoteHabits.Ok.entries.map { h ->
            SettingsPickerOption(
                id = h.name,
                title = h.localizedLabel(lang),
                description = if (h == RemoteHabits.Ok.CONFIRM) {
                    t("全屏按 OK 显示底部信息卡", "OK opens bottom info card")
                } else {
                    t("全屏按 OK 直接打开频道列表", "OK opens channel list drawer")
                },
                selected = remoteOkHabit == h,
                onSelect = {
                    actions.onSelectRemoteOk(h)
                    actions.onClosePicker()
                },
            )
        }
        PICKER_REMOTE_DIGITS -> t("数字键行为", "Numeric Keys") to RemoteHabits.Digits.entries.map { h ->
            SettingsPickerOption(
                id = h.name,
                title = h.localizedLabel(lang),
                description = if (h == RemoteHabits.Digits.DIRECT) {
                    t("输入频道号后停顿自动跳转", "Auto-tune shortly after typing digits")
                } else {
                    t("输入频道号后需按 OK 确认跳转", "Press OK to confirm channel number")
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
                        description = t("通过扫码网页配置的全局 User-Agent", "Configured via Web Console"),
                        selected = true,
                        onSelect = { actions.onClosePicker() },
                    )
                ) + baseOpts
            } else baseOpts
            t("全局 User-Agent", "Global User-Agent") to allOpts
        }
        PICKER_SLEEP_TIMER -> {
            val curMinutes = state.sleepTimerMinutes
            t("定时休眠关闭", "Sleep Timer") to SleepTimerPolicy.PRESETS_MINUTES.map { mins ->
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

/** 多播放源管理列表（查看当前源、隐藏/展示状态、点进配置或扫码新增）。 */
@Composable
private fun SettingsSourcesManageView(
    lang: AppLang,
    sources: List<PlaylistSource>,
    activeSourceId: String?,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onOpenDetail: (PlaylistSource) -> Unit,
    onOpenManualAdd: () -> Unit,
    onOpenWebConfig: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("播放源管理", "Playlist Sources"), tag = "settings_picker_title", textScale = textScale)
        sources.forEachIndexed { index, src ->
            val isActive = src.id == activeSourceId
            val statusText = buildString {
                if (isActive) append(t("● 当前播放 · ", "● Active · "))
                append(if (src.enabled) t("选台列表显示", "Visible in drawer") else t("已在选台列表隐藏", "Hidden in drawer"))
            }
            SettingsChoiceRow(
                title = src.name,
                value = statusText,
                valueColor = if (isActive) TvDesignTokens.BrandLiteBlue else null,
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_$index"),
                tag = "picker_opt_$index",
                onClick = { onOpenDetail(src) },
            )
            RowGap()
        }
        SettingsGroupHeader(t("添加播放源", "Add Playlist Source"))
        SettingsChoiceRow(
            title = t("手动输入添加播放源", "Add Manually (URL Input)"),
            value = t("直接输入名称、直播源与 EPG 地址", "Enter name, playlist URL & EPG directly"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_${sources.size}"),
            tag = "picker_opt_${sources.size}",
            onClick = onOpenManualAdd,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("扫码网页添加 / 编辑播放源", "Scan QR · Web Console"),
            value = t("手机扫码浏览器批量维护", "Use phone browser via QR code"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_${sources.size + 1}"),
            tag = "picker_opt_${sources.size + 1}",
            onClick = onOpenWebConfig,
        )
    }
}

/** 遥控器友好的设置输入框：聚焦高亮，按 OK 打开系统输入法，失焦退出编辑态。 */
@Composable
private fun SettingsTextInputField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    placeholder: String,
    singleLine: Boolean,
    textScale: Float,
    focusRequester: FocusRequester,
    tag: String,
) {
    val keyboardController = LocalSoftwareKeyboardController.current
    var editing by remember { mutableStateOf(false) }
    var focused by remember { mutableStateOf(false) }

    TextField(
        value = value,
        onValueChange = onValueChange,
        label = {
            Text(
                label,
                fontSize = (12f * textScale).sp,
                color = if (focused) TvDesignTokens.BrandLiteBlue else TvDesignTokens.TextSecondary,
            )
        },
        placeholder = { Text(placeholder, fontSize = (12f * textScale).sp, color = TvDesignTokens.TextSecondary) },
        singleLine = singleLine,
        minLines = if (singleLine) 1 else 3,
        maxLines = if (singleLine) 1 else 6,
        shape = RoundedCornerShape(8.dp),
        modifier = Modifier
            .fillMaxWidth()
            .testTag(tag)
            .focusRequester(focusRequester)
            .onFocusChanged {
                focused = it.isFocused
                if (!it.isFocused) editing = false
            }
            .onKeyEvent { event ->
                if (event.type == KeyEventType.KeyUp &&
                    (event.key == Key.DirectionCenter || event.key == Key.Enter || event.key == Key.NumPadEnter)
                ) {
                    if (!editing) {
                        editing = true
                        keyboardController?.show()
                    }
                    true
                } else {
                    false
                }
            },
        colors = TextFieldDefaults.colors(
            focusedContainerColor = BrandFocus.FocusBgColor,
            unfocusedContainerColor = Color(0xFF1A2230),
            focusedTextColor = Color.White,
            unfocusedTextColor = TvDesignTokens.TextPrimary,
            focusedLabelColor = TvDesignTokens.BrandLiteBlue,
            unfocusedLabelColor = TvDesignTokens.TextMuted,
            cursorColor = TvDesignTokens.BrandLiteBlue,
            focusedIndicatorColor = TvDesignTokens.BrandLiteBlue,
            unfocusedIndicatorColor = Color(0x26FFFFFF),
        ),
        readOnly = !editing,
    )
}

/** 遥控器手动新增 / 编辑播放源视图（无需依赖手机网页）。 */
@Composable
private fun SettingsSourceManualEditorView(
    lang: AppLang,
    initialName: String,
    initialUrl: String,
    initialEpgUrl: String,
    isEditing: Boolean,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onSave: (name: String, url: String, epgUrl: String) -> Unit,
    onCancel: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    var name by remember(initialName) { mutableStateOf(initialName) }
    var url by remember(initialUrl) { mutableStateOf(initialUrl) }
    var epgUrl by remember(initialEpgUrl) { mutableStateOf(initialEpgUrl) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(
            title = if (isEditing) t("手动编辑播放源", "Edit Source Manually") else t("手动添加播放源", "Add Source Manually"),
            tag = "settings_picker_title",
            textScale = textScale,
        )
        SettingsTextInputField(
            value = name,
            onValueChange = { name = it },
            label = t("名称（可选，留空自动识别）", "Name (optional)"),
            placeholder = t("例如：家庭直播源", "e.g. Home IPTV"),
            singleLine = true,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsTextInputField(
            value = url,
            onValueChange = {
                url = it
                if (errorMsg != null) errorMsg = null
            },
            label = t("直播源地址（M3U / TXT URL）", "Playlist URL (M3U / TXT)"),
            placeholder = "http://.../playlist.m3u",
            singleLine = true,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsTextInputField(
            value = epgUrl,
            onValueChange = { epgUrl = it },
            label = t("EPG 节目单地址（可选）", "EPG XMLTV URL (optional)"),
            placeholder = "http://.../epg.xml.gz",
            singleLine = true,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_2"),
            tag = "picker_opt_2",
        )
        if (errorMsg != null) {
            Spacer(modifier = Modifier.height(6.dp))
            HelpText(errorMsg!!, color = Color(0xFFFCA5A5), start = 4.dp)
        } else {
            HelpText(t("在输入框按 OK 键呼出键盘，完成后选择下方保存即可立即加载。", "Press OK on a field to open the keyboard, then select Save below."), start = 4.dp)
        }
        Spacer(modifier = Modifier.height(10.dp))
        SettingsItem(
            text = if (isEditing) t("保存修改并播放", "Save & Play") else t("保存并切换播放", "Save & Play"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_3"),
            tag = "picker_opt_3",
            onClick = {
                val trimmedUrl = url.trim()
                if (trimmedUrl.isBlank()) {
                    errorMsg = t("请输入有效的直播源 URL", "Please enter a valid playlist URL")
                } else {
                    onSave(name.trim(), trimmedUrl, epgUrl.trim())
                }
            },
        )
        RowGap()
        SettingsItem(
            text = t("取消", "Cancel"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_4"),
            tag = "picker_opt_4",
            onClick = onCancel,
        )
    }
}

/** 单个播放源详情操作页（设为当前源 / 选台列表展示或隐藏 / 单源立即更新 / 手动或扫码编辑 / 删除）。 */
@Composable
private fun SettingsSourceDetailView(
    lang: AppLang,
    source: PlaylistSource,
    isActive: Boolean,
    canDelete: Boolean,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onSwitchActive: () -> Unit,
    onToggleEnabled: () -> Unit,
    onRefreshSource: () -> Unit,
    onOpenManualEdit: () -> Unit,
    onOpenWebConfig: () -> Unit,
    onDelete: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val isLocalSource = PlaylistSources.isLocalSourceUrl(source.url)
    var optIdx = 0
    fun nextTag(): String = "picker_opt_${optIdx++}"
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = source.name, tag = "settings_picker_title", textScale = textScale)
        val switchTag = nextTag()
        SettingsRadioRow(
            title = if (isActive) t("当前正在使用此源", "Currently active") else t("切换为此播放源", "Switch to this source"),
            description = source.url,
            selected = isActive,
            textScale = textScale,
            focusRequester = requesterOf(switchTag),
            tag = switchTag,
            onClick = onSwitchActive,
        )
        RowGap()
        val visTag = nextTag()
        SettingsChoiceRow(
            title = t("在选台列表显示", "Show in channel drawer"),
            value = if (source.enabled) t("已展示", "Visible") else t("已隐藏", "Hidden"),
            valueColor = if (source.enabled) TvDesignTokens.BrandLiteBlue else null,
            showChevron = false,
            textScale = textScale,
            focusRequester = requesterOf(visTag),
            tag = visTag,
            onClick = onToggleEnabled,
        )
        if (!isLocalSource) {
            RowGap()
            val refreshTag = nextTag()
            SettingsChoiceRow(
                title = t("更新此节目列表", "Update This Playlist"),
                value = t("立即从网络拉取最新频道", "Fetch latest channels now"),
                showChevron = false,
                textScale = textScale,
                focusRequester = requesterOf(refreshTag),
                tag = refreshTag,
                onClick = onRefreshSource,
            )
        }
        RowGap()
        val editTag = nextTag()
        SettingsChoiceRow(
            title = t("手动编辑此播放源", "Edit Source Manually"),
            value = t("直接修改名称 / URL / EPG", "Modify name, URL or EPG here"),
            textScale = textScale,
            focusRequester = requesterOf(editTag),
            tag = editTag,
            onClick = onOpenManualEdit,
        )
        RowGap()
        val webTag = nextTag()
        SettingsChoiceRow(
            title = t("扫码网页编辑", "Scan QR · Web Console"),
            value = t("手机浏览器编辑或备份", "Edit via phone browser"),
            textScale = textScale,
            focusRequester = requesterOf(webTag),
            tag = webTag,
            onClick = onOpenWebConfig,
        )
        if (canDelete) {
            RowGap()
            val delTag = nextTag()
            SettingsItem(
                text = t("删除此播放源", "Delete Source"),
                textScale = textScale,
                focusRequester = requesterOf(delTag),
                tag = delTag,
                onClick = onDelete,
            )
        }
        if (isLocalSource) {
            HelpText(t("本地上传文件不支持在线更新，请通过扫码网页重新上传覆盖。", "Local uploaded files cannot be refreshed online."))
        }
        if (source.epgUrl.isNotBlank()) {
            HelpText("EPG: ${source.epgUrl}")
        }
    }
}

/** 扫码 WebUI 访问向导页（后台局域网服务随应用常驻运行，退出此页不中断手机遥控与电脑调试）。 */
@Composable
private fun SettingsWebQrView(
    lang: AppLang,
    webuiBackgroundEnabled: Boolean,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onToggleWebUiBackground: (Boolean) -> Unit,
    onClose: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val context = LocalContext.current
    val appContext = context.applicationContext
    val lanState by LanWebServerManager.state.collectAsState()
    var qrBitmap by remember { mutableStateOf<Bitmap?>(null) }

    LaunchedEffect(webuiBackgroundEnabled) {
        if (webuiBackgroundEnabled) {
            LanWebServerManager.ensureRunningIfEnabled(appContext)
        }
    }

    val lanUrl = (lanState as? LanWebServerManager.ServerState.Running)?.info?.url
    val lanError = (lanState as? LanWebServerManager.ServerState.Error)?.message

    LaunchedEffect(lanUrl) {
        val url = lanUrl
        qrBitmap = if (url.isNullOrBlank()) {
            null
        } else {
            withContext(Dispatchers.Default) {
                runCatching { QrCode.toBitmap(url, 520) }.getOrNull()
            }
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        SettingsTopTitle(title = t("扫码网页配置", "Scan QR · WebUI"), tag = "settings_picker_title", textScale = textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            val bmp = qrBitmap
            if (webuiBackgroundEnabled && bmp != null) {
                Box(
                    modifier = Modifier
                        .padding(top = 6.dp, bottom = 12.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color.White)
                        .padding(10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = t("局域网配置二维码", "LAN WebUI QR Code"),
                        modifier = Modifier.size(192.dp),
                    )
                }
            } else if (!webuiBackgroundEnabled) {
                HelpText(t("后台局域网服务已关闭，开启下方开关后即可使用手机遥控与电脑调试。", "Background WebUI service is off. Turn it on below to use remote control and diagnostics."), start = 4.dp)
            } else if (lanError != null) {
                HelpText(lanError, color = Color(0xFFFCA5A5), start = 4.dp)
            } else {
                HelpText(t("正在启动局域网配置服务…", "Starting LAN WebUI server…"), start = 4.dp)
            }

            if (webuiBackgroundEnabled && !lanUrl.isNullOrBlank()) {
                Text(
                    text = lanUrl,
                    style = MaterialTheme.typography.bodyMedium.copy(
                        fontSize = (13.5f * textScale).sp,
                        fontWeight = FontWeight.Medium,
                    ),
                    color = TvDesignTokens.BrandLiteBlue,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }

            HelpText(
                text = t(
                    "WebUI 随应用默认常驻后台，退出此向导页后依然可以一边看电视一边用手机遥控换台、管理源或电脑访问 /api/diag 调试。",
                    "WebUI stays running in the background while the app is open. You can close this guide and keep using your phone as a remote or inspect /api/diag anytime.",
                ),
                start = 4.dp,
            )
            Spacer(modifier = Modifier.height(10.dp))
            SettingsChoiceRow(
                title = t("后台局域网控制（WebUI）", "Background WebUI Server"),
                value = if (webuiBackgroundEnabled) t("常驻开启", "Always On") else t("已关闭", "Off"),
                valueColor = if (webuiBackgroundEnabled) TvDesignTokens.BrandLiteBlue else null,
                showChevron = false,
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_0"),
                tag = "picker_opt_0",
                onClick = { onToggleWebUiBackground(!webuiBackgroundEnabled) },
            )
            RowGap()
            SettingsItem(
                text = t("返回上一级", "Back"),
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_1"),
                tag = "picker_opt_1",
                onClick = onClose,
            )
        }
    }
}

/** 关于项目与开源许可证详情页。 */
@Composable
private fun SettingsResetDefaultsView(
    lang: AppLang,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onConfirm: () -> Unit,
    onCancel: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("还原默认设置", "Restore Default Settings"), tag = "settings_picker_title", textScale = textScale)
        HelpText(
            text = t(
                "将外观、播放解码、遥控按键等全部设置恢复为出厂默认状态。已添加的节目列表、收藏与观看记录不会被删除。",
                "Resets appearance, playback, and remote settings back to defaults. Your playlists, favorites, and watch history will be kept.",
            ),
            color = TvDesignTokens.TextSecondary,
            start = 4.dp,
        )
        Spacer(modifier = Modifier.height(10.dp))
        SettingsItem(
            text = t("确认还原默认设置", "Confirm Restore Defaults"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = onConfirm,
        )
        RowGap()
        SettingsItem(
            text = t("取消", "Cancel"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
            onClick = onCancel,
        )
    }
}

@Composable
private fun SettingsAboutProjectView(
    lang: AppLang,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onClose: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val versionDisplay = if (BuildConfig.VERSION_NAME.startsWith("v", ignoreCase = true)) {
        BuildConfig.VERSION_NAME
    } else {
        "v${BuildConfig.VERSION_NAME}"
    }
    Column(modifier = Modifier.fillMaxSize()) {
        SettingsTopTitle(title = t("关于与开源协议", "Project & License"), tag = "settings_picker_title", textScale = textScale)
        Column(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .verticalScroll(scroll)
                .testTag(SETTINGS_LIST_TAG),
        ) {
            SettingsAboutBrandHeader(
                lang = lang,
                versionDisplay = versionDisplay,
                textScale = textScale,
            )
            SettingsGroupHeader(t("项目仓库", "Repository"))
            HelpText(
                text = "https://github.com/zqs1qiwan/iqtvlite",
                color = TvDesignTokens.BrandLiteBlue,
                start = 12.dp,
            )
            SettingsGroupHeader(t("开源许可证", "Open Source License"))
            HelpText(
                text = "GNU General Public License v3.0 (GPL-3.0)",
                color = TvDesignTokens.TextPrimary,
                start = 12.dp,
            )
            HelpText(
                text = t(
                    "IQTV Lite 为轻量级 Android TV 开源直播播放器，源码与二进制分发遵循 GPL-3.0 开源协议。",
                    "IQTV Lite is an open-source lightweight Android TV live player distributed under GPL-3.0.",
                ),
                start = 12.dp,
            )
            Spacer(modifier = Modifier.height(10.dp))
            SettingsItem(
                text = t("返回上一级", "Back"),
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_0"),
                tag = "picker_opt_0",
                onClick = onClose,
            )
        }
    }
}

/** 全局自定义 HTTP Header 管理页（查看生效条数、扫码编辑或清空）。 */
@Composable
private fun SettingsGlobalHeadersView(
    lang: AppLang,
    rawHeaders: String,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onOpenManualEdit: () -> Unit,
    onOpenWebConfig: () -> Unit,
    onClearAll: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val parsed = remember(rawHeaders) { PlaylistSources.parseCustomHeaders(rawHeaders) }
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("全局自定义 Header", "Global Custom Headers"), tag = "settings_picker_title", textScale = textScale)
        SettingsChoiceRow(
            title = t("手动输入自定义 Header", "Edit Headers Manually"),
            value = t("按行填写 Key: Value", "Enter Key: Value per line"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = onOpenManualEdit,
        )
        RowGap()
        SettingsChoiceRow(
            title = t("扫码网页编辑自定义 Header", "Scan QR · Web Console"),
            value = t("手机浏览器编辑更快捷", "Edit via phone browser"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
            onClick = onOpenWebConfig,
        )
        if (parsed.isNotEmpty()) {
            RowGap()
            SettingsItem(
                text = t("清空全局 Header · ${parsed.size} 条", "Clear global headers · ${parsed.size}"),
                textScale = textScale,
                focusRequester = requesterOf("picker_opt_2"),
                tag = "picker_opt_2",
                onClick = onClearAll,
            )
            SettingsGroupHeader(t("当前已配置", "Configured"))
            parsed.forEach { (k, v) ->
                HelpText("$k: $v")
            }
        } else {
            HelpText(t("当前未配置全局自定义 Header。", "No global custom headers configured."))
        }
        HelpText(t("优先级：播放地址 | 后参数 > #EXTINF 属性 > 全局 Header。支持 Referer、Origin、Cookie 等任意字段。", "Priority: stream | params > #EXTINF attributes > global headers."))
    }
}

@Composable
private fun SettingsGlobalHeadersManualView(
    lang: AppLang,
    initialHeaders: String,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onSave: (String) -> Unit,
    onCancel: () -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    var headersText by remember(initialHeaders) { mutableStateOf(initialHeaders) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("手动输入全局 Header", "Edit Global Headers"), tag = "settings_picker_title", textScale = textScale)
        SettingsTextInputField(
            value = headersText,
            onValueChange = { headersText = it },
            label = t("每行一条（Key: Value 或 Key=Value）", "One per line (Key: Value or Key=Value)"),
            placeholder = "Referer: https://example.com/\nOrigin: https://example.com",
            singleLine = false,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
        )
        HelpText(t("按 OK 呼出键盘输入；留空并保存即清空所有自定义 Header。", "Press OK to type; save empty text to clear all custom headers."), start = 4.dp)
        Spacer(modifier = Modifier.height(10.dp))
        SettingsItem(
            text = t("保存 Header", "Save Headers"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_1"),
            tag = "picker_opt_1",
            onClick = { onSave(headersText) },
        )
        RowGap()
        SettingsItem(
            text = t("返回", "Back"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_2"),
            tag = "picker_opt_2",
            onClick = onCancel,
        )
    }
}

/** 单个功能的短按/长按指定面板（点击即可监听按键或清除）。 */
@Composable
private fun SettingsRemoteActionPickerView(
    lang: AppLang,
    action: RemoteAction,
    binding: KeyBinding?,
    captureRequest: Pair<RemoteAction, Boolean>?,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onStartCapture: (Boolean) -> Unit,
    onClearBinding: (Boolean) -> Unit,
) {
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    val capturingShort = captureRequest?.let { it.first == action && !it.second } == true
    val capturingLong = captureRequest?.let { it.first == action && it.second } == true
    val shortSummary = if (capturingShort) t("请按下遥控器任意键（按 Back 取消）…", "Press any remote key (Back to cancel)…") else RemoteBindings.bindingSummary(binding, false, lang)
    val longSummary = if (capturingLong) t("请按下遥控器任意键（按 Back 取消）…", "Press any remote key (Back to cancel)…") else RemoteBindings.bindingSummary(binding, true, lang)

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = action.localizedLabel(lang), tag = "settings_picker_title", textScale = textScale)

        SettingsChoiceRow(
            title = t("指定短按按键", "Assign short press"),
            value = shortSummary,
            valueColor = if (capturingShort) TvDesignTokens.BrandLiteBlue else null,
            showChevron = false,
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = { onStartCapture(false) },
        )
        RowGap()
        SettingsChoiceRow(
            title = t("指定长按按键", "Assign long press"),
            value = longSummary,
            valueColor = if (capturingLong) TvDesignTokens.BrandLiteBlue else null,
            showChevron = false,
            textScale = textScale,
            focusRequester = requesterOf("settings_remote_bind_long_${action.name}"),
            tag = "settings_remote_bind_long_${action.name}",
            onClick = { onStartCapture(true) },
        )
        RowGap()
        SettingsItem(
            text = t("清除短按绑定", "Clear short press"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_clear_short"),
            tag = "picker_opt_clear_short",
            onClick = { onClearBinding(false) },
        )
        RowGap()
        SettingsItem(
            text = t("清除长按绑定", "Clear long press"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_clear_long"),
            tag = "picker_opt_clear_long",
            onClick = { onClearBinding(true) },
        )
        if (capturingShort || capturingLong) {
            HelpText(
                text = t("正在等待按键输入，直接按下目标遥控器按键即可绑定；按返回键取消。", "Listening for key press… Press target remote key or Back to cancel."),
                color = TvDesignTokens.BrandLiteBlue,
            )
        }
    }
}

@Composable
private fun SettingsStreamDiagView(
    lang: AppLang,
    textScale: Float,
    scroll: ScrollState,
    requesterOf: (String) -> FocusRequester,
    onClose: () -> Unit,
) {
    val context = LocalContext.current
    fun t(zh: String, en: String) = if (lang == AppLang.EN) en else zh
    var tick by remember { androidx.compose.runtime.mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            kotlinx.coroutines.delay(1000L)
            tick++
        }
    }
    val rows = remember(lang, tick) { PlaybackDiagCenter.uiRows(context, lang) }
    val events = remember(tick) { PlaybackDiagCenter.recentEvents().takeLast(6).reversed() }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .testTag(SETTINGS_LIST_TAG)
    ) {
        SettingsTopTitle(title = t("实时码流诊断", "Stream Diagnostics"), tag = "settings_picker_title", textScale = textScale)
        rows.forEach { (k, v) ->
            Column(modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp)) {
                Text(
                    text = k,
                    style = MaterialTheme.typography.labelSmall.copy(fontSize = (11f * textScale).sp),
                    color = TvDesignTokens.TextMuted,
                )
                Text(
                    text = v,
                    style = MaterialTheme.typography.bodyMedium.copy(fontSize = (13.5f * textScale).sp),
                    color = TvDesignTokens.TextPrimary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        if (events.isNotEmpty()) {
            SettingsGroupHeader(t("最近事件", "Recent Events"))
            events.forEach { ev ->
                HelpText("[${ev.tag}] ${ev.message}", start = 4.dp)
            }
        }
        HelpText(t("也可在手机浏览器打开局域网控制台导出完整 /api/diag JSON 日志。", "Full /api/diag JSON export is also available in LAN WebUI."), start = 4.dp)
        RowGap()
        SettingsItem(
            text = t("返回", "Back"),
            textScale = textScale,
            focusRequester = requesterOf("picker_opt_0"),
            tag = "picker_opt_0",
            onClick = onClose,
        )
    }
}
