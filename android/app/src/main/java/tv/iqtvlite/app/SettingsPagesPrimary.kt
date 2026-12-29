package tv.iqtvlite.app

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.key
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp

// ─── 二级页（全部对齐同一顶部标题基线，无挤占提示） ─────────────────────────

@Composable
internal fun SettingsGeneralPage(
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
internal fun SettingsPlaylistsPage(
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
internal fun SettingsEpgPage(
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
internal fun SettingsAppearancePage(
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
