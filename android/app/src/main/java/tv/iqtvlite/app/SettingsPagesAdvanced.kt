package tv.iqtvlite.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text

@Composable
internal fun SettingsPlaybackPage(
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
    webViewPlaybackEnabled: Boolean,
    webQualityPreference: WebQualityPreference,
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
    onToggleWebViewPlayback: (Boolean) -> Unit,
    onOpenWebQualityPicker: () -> Unit,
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
                title = t("网页频道播放", "Web Channels"),
                subtitle = t("自动播放仅支持网页的频道", "Play web-only channels automatically"),
                checked = webViewPlaybackEnabled,
                textScale = textScale,
                focusRequester = requesterOf("settings_webview_playback"),
                tag = "settings_webview_playback",
                onFocused = onFocused,
                onClick = { onToggleWebViewPlayback(!webViewPlaybackEnabled) },
            )
            if (webViewPlaybackEnabled) {
                RowGap()
                SettingsChoiceRow(
                    title = t("网页默认画质", "Default Web Quality"),
                    value = webQualityPreference.localizedLabel(lang),
                    textScale = textScale,
                    focusRequester = requesterOf("settings_webview_quality"),
                    tag = "settings_webview_quality",
                    onFocused = onFocused,
                    onClick = onOpenWebQualityPicker,
                )
            }
            RowGap()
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
internal fun SettingsRemotePage(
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
internal fun SettingsAboutPage(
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
