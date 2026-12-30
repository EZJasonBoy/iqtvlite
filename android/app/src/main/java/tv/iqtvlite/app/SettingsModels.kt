package tv.iqtvlite.app

import android.graphics.Bitmap

internal const val SETTINGS_LIST_TAG = "settings_list"

/** 三级展开单选项数据模型（点击展开列表单选，取代盲目循环切换）。 */
data class SettingsPickerOption(
    val id: String,
    val title: String,
    val description: String = "",
    val selected: Boolean,
    val onSelect: () -> Unit,
)

/** 设置「关于」面板内联检查更新状态（无弹窗、无 Toast）。 */
sealed interface InlineUpdateState {
    data object Idle : InlineUpdateState
    data object Checking : InlineUpdateState
    data class UpToDate(val latestTag: String?) : InlineUpdateState
    data class Available(val info: UpdateChecker.UpdateInfo) : InlineUpdateState
    data class Downloading(val info: UpdateChecker.UpdateInfo, val progress: Int) : InlineUpdateState
    data class Failed(
        val messageZh: String,
        val messageEn: String,
        val info: UpdateChecker.UpdateInfo? = null,
    ) : InlineUpdateState
}

/** 设置抽屉不可变展示状态。 */
data class SettingsUiState(
    val visible: Boolean,
    val page: SettingsPage?,
    val picker: String?,
    val rootFocusIndex: Int,
    val language: AppLang = AppLang.ZH,
    val uiScale: UiScalePreset,
    val infoOkMode: InfoCardPolicy.InfoOkMode,
    val playbackBufferMin: Int,
    val qualityMenuEnabled: Boolean,
    val recentCount: Int,
    val logoCacheSummary: String,
    val logoPrefetchEnabled: Boolean,
    val logoLoadEnabled: Boolean,
    val audioSummary: String?,
    val audioEntryLabel: String,
    val audioSelectable: Boolean,
    val zapPreconnectEnabled: Boolean,
    val multicastPrewarmEnabled: Boolean,
    val jingcaiExperiment: JingcaiExperiment.Mode,
    val remoteBindings: List<KeyBinding>,
    val remoteDigits: RemoteHabits.Digits,
    val remoteInvertUpDown: Boolean = false,
    val captureRequest: Pair<RemoteAction, Boolean>?,
    val autoUpdatePlaylist: AutoUpdateConfig.Interval,
    val autoUpdateEpg: AutoUpdateConfig.Interval,
    val lastUpdateSummary: String,
    val sources: List<PlaylistSource> = emptyList(),
    val activeSourceId: String? = null,
    val globalUserAgent: String = "",
    val globalCustomHeaders: String = "",
    val autoCheckUpdate: Boolean = true,
    val updateState: InlineUpdateState = InlineUpdateState.Idle,
    val notice: String? = null,
    // v0.2.0 7-category settings state
    val autoStartOnBoot: Boolean = false,
    val resumeLastChannel: Boolean = true,
    val homePipEnabled: Boolean = false,
    val doubleBackExitEnabled: Boolean = true,
    val epgRetentionDays: Int = 7,
    val epgUpdateOnPlaylistChange: Boolean = true,
    val epgEnabled: Boolean = true,
    val drawerEpgMode: DrawerEpgMode = DrawerEpgMode.DEFAULT,
    val uiTransparencyPct: Int = 18,
    val infoPanelTimeoutSec: Int = 5,
    val showInfoOnZap: Boolean = true,
    val showClockInPlayer: Boolean = true,
    val showExactResolution: Boolean = false,
    val showFavoritesGroup: Boolean = true,
    val showAllChannelsGroup: Boolean = true,
    val videoDecoderMode: String = "HARDWARE",
    val videoAspectMode: VideoAspectMode = VideoAspectMode.FIT,
    val perfHudEnabled: Boolean = false,
    val rebuildOn4kZap: Boolean = false,
    val defaultSubtitlesEnabled: Boolean = true,
    val subtitlePreferredLang: String = "auto",
    val allGroupNames: List<String> = emptyList(),
    val activeGroupConfig: Prefs.SourceGroupConfig = Prefs.SourceGroupConfig(),
    val ipStackPreference: IpStackPreference = IpStackPreference.IPV6_FIRST,
    val dnsMode: DnsMode = DnsMode.SYSTEM,
    val epgOffsetMinutes: Int = 0,
    val currentChannelTitle: String = "",
    val channelDecoderOverride: String = "auto",
    val autoFrameRateEnabled: Boolean = false,
    val audioOutputRoute: AudioOutputRoute = AudioOutputRoute.SPEAKER,
    val audioPassthroughMode: AudioPassthroughMode = AudioPassthroughMode.AUTO,
    val audioDecoderMode: AudioDecoderMode = AudioDecoderMode.AUTO,
    val audioBoostPct: Int = AudioPcmMath.DEFAULT_BOOST_PCT,
    val audioDelayMs: Int = 0,
    val sleepTimerRemainingLabel: String = "",
    val sleepTimerMinutes: Int = 0,
    val webuiBackgroundEnabled: Boolean = true,
    val webViewPlaybackEnabled: Boolean = true,
    val webQualityPreference: WebQualityPreference = WebQualityPreference.HIGHEST,
)

/** 设置抽屉动作集合。 */
data class SettingsActions(
    val onOpenPage: (SettingsPage) -> Unit,
    val onOpenPicker: (String) -> Unit,
    val onClosePicker: () -> Unit,
    val onBackToRoot: () -> Unit,
    val onRootFocusChanged: (Int) -> Unit,
    val onClose: () -> Unit,
    val onSelectLanguage: (AppLang) -> Unit = {},
    val onSelectUiScale: (UiScalePreset) -> Unit,
    val onSelectInfoOkMode: (InfoCardPolicy.InfoOkMode) -> Unit,
    val onSelectPlaybackBuffer: (Int) -> Unit,
    val onSelectJingcaiExperiment: (JingcaiExperiment.Mode) -> Unit,
    val onSelectPlaylistInterval: (AutoUpdateConfig.Interval) -> Unit,
    val onSelectEpgInterval: (AutoUpdateConfig.Interval) -> Unit,
    val onSelectRemoteUpDown: (RemoteHabits.UpDown) -> Unit,
    val onToggleRemoteInvertUpDown: (Boolean) -> Unit = {},
    val onSelectRemoteOk: (RemoteHabits.Ok) -> Unit,
    val onSelectRemoteDigits: (RemoteHabits.Digits) -> Unit,
    val onSourceConfigClick: () -> Unit,
    val onSwitchSource: (PlaylistSource) -> Unit,
    val onToggleSourceEnabled: (String) -> Unit,
    val onSelectGlobalUserAgent: (String) -> Unit,
    val onClearGlobalCustomHeaders: () -> Unit,
    val onQualityMenuClick: () -> Unit,
    val onToggleAutoCheckUpdate: (Boolean) -> Unit = {},
    val onCheckUpdateClick: () -> Unit,
    val onDownloadUpdateClick: () -> Unit = {},
    val onOpenRecent: () -> Unit,
    val onRefreshLogos: () -> Unit,
    val onClearLogoCache: () -> Unit,
    val onToggleLogoPrefetch: (Boolean) -> Unit,
    val onToggleLogoLoad: (Boolean) -> Unit,
    val onToggleZapPreconnect: () -> Unit,
    val onToggleMulticastPrewarm: () -> Unit,
    val onAudioTrackClick: () -> Unit,
    val onToggleRemoteChannelKeys: () -> Unit,
    val onStartCapture: (RemoteAction, Boolean) -> Unit,
    val onClearBinding: (RemoteAction, Boolean) -> Unit,
    val onCancelCapture: () -> Unit,
    val onResetRemoteBindings: () -> Unit,
    val onRefreshPlaylistNow: () -> Unit,
    val onRefreshEpgNow: () -> Unit,
    // v0.2.0 7-category actions
    val onToggleAutoStart: (Boolean) -> Unit = {},
    val onToggleResumeLast: (Boolean) -> Unit = {},
    val onToggleHomePip: (Boolean) -> Unit = {},
    val onToggleDoubleBackExit: (Boolean) -> Unit = {},
    val onSelectEpgRetentionDays: (Int) -> Unit = {},
    val onToggleEpgOnPlaylistChange: (Boolean) -> Unit = {},
    val onToggleEpgEnabled: (Boolean) -> Unit = {},
    val onSelectDrawerEpgMode: (DrawerEpgMode) -> Unit = {},
    val onSelectUiTransparencyPct: (Int) -> Unit = {},
    val onSelectInfoPanelTimeoutSec: (Int) -> Unit = {},
    val onToggleShowInfoOnZap: (Boolean) -> Unit = {},
    val onToggleShowClock: (Boolean) -> Unit = {},
    val onToggleShowExactResolution: (Boolean) -> Unit = {},
    val onToggleShowFavoritesGroup: (Boolean) -> Unit = {},
    val onToggleShowAllGroup: (Boolean) -> Unit = {},
    val onSelectVideoDecoderMode: (String) -> Unit = {},
    val onCycleGlobalAspectMode: () -> Unit = {},
    val onTogglePerfHud: (Boolean) -> Unit = {},
    val onToggleRebuild4kZap: (Boolean) -> Unit = {},
    val onToggleDefaultSubtitles: (Boolean) -> Unit = {},
    val onSelectSubtitlePreferredLang: (String) -> Unit = {},
    val onUpdateSourceGroupConfig: (String, Prefs.SourceGroupConfig) -> Unit = { _, _ -> },
    val onWebStateSynced: () -> Unit = {},
    val onWebPushSource: (String, String) -> Unit = { _, _ -> },
    val onWebPlayChannel: (String) -> Unit = {},
    val onSelectSleepTimerMinutes: (Int) -> Unit = {},
    val onResetAllSettings: () -> Unit = {},
    val onSelectIpStackPreference: (IpStackPreference) -> Unit = {},
    val onSelectDnsMode: (DnsMode) -> Unit = {},
    val onSelectEpgOffsetMinutes: (Int) -> Unit = {},
    val onSelectChannelDecoderOverride: (String) -> Unit = {},
    val onToggleAutoFrameRate: (Boolean) -> Unit = {},
    val onSelectAudioPassthroughMode: (AudioPassthroughMode) -> Unit = {},
    val onSelectAudioDecoderMode: (AudioDecoderMode) -> Unit = {},
    val onSelectAudioBoostPct: (Int) -> Unit = {},
    val onSelectAudioDelayMs: (Int) -> Unit = {},
    val onResetCustomBindings: () -> Unit = {},
    val onRefreshSingleSource: (PlaylistSource) -> Unit = {},
    val onToggleWebUiBackground: (Boolean) -> Unit = {},
    val onToggleWebViewPlayback: (Boolean) -> Unit = {},
    val onSelectWebQualityPreference: (WebQualityPreference) -> Unit = {},
    val onSaveManualSource: (editingId: String?, name: String, url: String, epgUrl: String) -> Unit = { _, _, _, _ -> },
    val onDeleteSource: (String) -> Unit = {},
    val onSaveGlobalCustomHeaders: (String) -> Unit = {},
)


// ─── 三级展开选择器路由 ────────────────────────────────────────────────────

internal const val PICKER_LANGUAGE = "language"
internal const val PICKER_UI_SCALE = "ui_scale"
internal const val PICKER_INFO_OK_MODE = "info_ok_mode"
internal const val PICKER_PLAYBACK_BUFFER = "playback_buffer"
internal const val PICKER_JINGCAI = "jingcai"
internal const val PICKER_AUTO_PLAYLIST = "auto_playlist"
internal const val PICKER_AUTO_EPG = "auto_epg"
internal const val PICKER_REMOTE_UPDOWN = "remote_updown"
internal const val PICKER_REMOTE_OK = "remote_ok"
internal const val PICKER_REMOTE_DIGITS = "remote_digits"
internal const val PICKER_REMOTE_ACTION_PREFIX = "remote_action:"
internal const val PICKER_SOURCES_MANAGE = SettingsNavPolicy.PICKER_SOURCES_MANAGE
internal const val PICKER_SOURCE_DETAIL_PREFIX = SettingsNavPolicy.PICKER_SOURCE_DETAIL_PREFIX
internal const val PICKER_SOURCE_MANUAL_ADD = SettingsNavPolicy.PICKER_SOURCE_MANUAL_ADD
internal const val PICKER_SOURCE_MANUAL_EDIT_PREFIX = SettingsNavPolicy.PICKER_SOURCE_MANUAL_EDIT_PREFIX
internal const val PICKER_GLOBAL_UA = "global_ua"
internal const val PICKER_GLOBAL_HEADERS = SettingsNavPolicy.PICKER_GLOBAL_HEADERS
internal const val PICKER_GLOBAL_HEADERS_MANUAL = SettingsNavPolicy.PICKER_GLOBAL_HEADERS_MANUAL
internal const val PICKER_EPG_RETENTION = "epg_retention"
internal const val PICKER_DRAWER_EPG_MODE = "drawer_epg_mode"
internal const val PICKER_UI_TRANSPARENCY = "ui_transparency"
internal const val PICKER_INFO_TIMEOUT = "info_timeout"
internal const val PICKER_VIDEO_DECODER = "video_decoder"
internal const val PICKER_SUBTITLE_LANG = "subtitle_lang"
internal const val PICKER_GROUP_MANAGE = "group_manage"
internal const val PICKER_GROUP_SORT = "group_sort"
internal const val PICKER_WEB_QR = "web_qr"
internal const val PICKER_IP_STACK = "ip_stack"
internal const val PICKER_DNS_MODE = "dns_mode"
internal const val PICKER_EPG_OFFSET = "epg_offset"
internal const val PICKER_CHANNEL_DECODER = "channel_decoder"
internal const val PICKER_AUDIO_PASSTHROUGH = "audio_passthrough"
internal const val PICKER_AUDIO_DECODER = "audio_decoder"
internal const val PICKER_AUDIO_BOOST = "audio_boost"
internal const val PICKER_AUDIO_DELAY = "audio_delay"
internal const val PICKER_STREAM_DIAG = "stream_diag"
internal const val PICKER_ABOUT_PROJECT = "about_project"
internal const val PICKER_SLEEP_TIMER = "sleep_timer"
internal const val PICKER_RESET_DEFAULTS = "reset_defaults"
internal const val PICKER_WEBVIEW_QUALITY = "webview_quality"

internal data class UaPreset(
    val value: String,
    val titleZh: String,
    val titleEn: String,
    val descZh: String,
    val descEn: String,
)

internal val GLOBAL_UA_PRESETS: List<UaPreset> = listOf(
    UaPreset("auto", "自动", "Auto", "默认", "Default"),
    UaPreset("VLC/3.0.20 LibVLC/3.0.20", "VLC", "VLC", "VLC/3.0.20", "VLC/3.0.20"),
    UaPreset("aliplayer", "Aliplayer", "Aliplayer", "aliplayer", "aliplayer"),
    UaPreset("AptvPlayer/1.4.2", "APTV", "APTV", "AptvPlayer/1.4.2", "AptvPlayer/1.4.2"),
    UaPreset("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36", "Chrome", "Chrome", "桌面浏览器", "Desktop browser"),
)


internal fun formatEpgOffsetLabel(minutes: Int, lang: AppLang): String = when {
    minutes == 0 -> if (lang == AppLang.EN) "0h" else "不偏移"
    minutes % 60 == 0 -> {
        val h = minutes / 60
        val sign = if (h > 0) "+" else ""
        if (lang == AppLang.EN) "$sign${h}h" else "$sign${h} 小时"
    }
    else -> {
        val sign = if (minutes > 0) "+" else ""
        if (lang == AppLang.EN) "$sign$minutes min" else "$sign$minutes 分钟"
    }
}
