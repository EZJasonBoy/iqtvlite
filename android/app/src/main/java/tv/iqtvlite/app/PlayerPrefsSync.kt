package tv.iqtvlite.app

import android.content.Context

/**
 * Single source of truth for syncing persisted player preferences into [PlayerActivity] across
 * `ON_RESUME`, LAN WebUI sync, and "Reset all settings" — eliminating multi-site drift bugs.
 */
internal data class PlayerPrefsSnapshot(
    val appLanguage: AppLang,
    val sources: List<PlaylistSource>,
    val activeSourceId: String?,
    val globalUserAgent: String,
    val globalCustomHeaders: String,
    val uiScale: UiScalePreset,
    val uiTransparencyPct: Int,
    val infoPanelTimeoutSec: Int,
    val showInfoOnZap: Boolean,
    val showClockInPlayer: Boolean,
    val showExactResolution: Boolean,
    val showFavoritesGroup: Boolean,
    val showAllChannelsGroup: Boolean,
    val infoOkMode: InfoCardPolicy.InfoOkMode,
    val playbackBufferMin: Int,
    val autoUpdatePlaylist: AutoUpdateConfig.Interval,
    val autoUpdateEpg: AutoUpdateConfig.Interval,
    val autoCheckUpdate: Boolean,
    val logoPrefetchEnabled: Boolean,
    val logoLoadEnabled: Boolean,
    val zapPreconnectEnabled: Boolean,
    val multicastPrewarmEnabled: Boolean,
    val jingcaiExperiment: JingcaiExperiment.Mode,
    val videoAspectMode: VideoAspectMode,
    val perfHudEnabled: Boolean,
    val webuiBackgroundEnabled: Boolean,
    val webViewPlaybackEnabled: Boolean,
    val webQualityPreference: WebQualityPreference,
    val favoriteUrls: Set<String>,
    val ipStackPreference: IpStackPreference,
    val dnsMode: DnsMode,
    val epgOffsetMinutes: Int,
    val autoFrameRateEnabled: Boolean,
    val autoStartOnBoot: Boolean,
    val resumeLastChannel: Boolean,
    val homePipEnabled: Boolean,
    val doubleBackExitEnabled: Boolean,
    val epgRetentionDays: Int,
    val epgUpdateOnPlaylistChange: Boolean,
    val epgEnabled: Boolean,
    val drawerEpgMode: DrawerEpgMode,
    val videoDecoderMode: String,
    val rebuildOn4kZap: Boolean,
    val defaultSubtitlesEnabled: Boolean,
    val subtitlePreferredLang: String,
    val epgSourceConfigured: Boolean,
    val remoteHabits: RemoteHabits.Settings,
    val remoteBindings: List<KeyBinding>,
)

internal object PlayerPrefsSync {
    fun read(context: Context): PlayerPrefsSnapshot = PlayerPrefsSnapshot(
        appLanguage = Prefs.getAppLanguage(context),
        sources = Prefs.getSources(context),
        activeSourceId = Prefs.getActiveSourceId(context),
        globalUserAgent = Prefs.getGlobalUserAgent(context),
        globalCustomHeaders = Prefs.getGlobalCustomHeaders(context),
        uiScale = Prefs.getUiScale(context),
        uiTransparencyPct = Prefs.getUiTransparencyPct(context),
        infoPanelTimeoutSec = Prefs.getInfoPanelTimeoutSec(context),
        showInfoOnZap = Prefs.isShowInfoOnZap(context),
        showClockInPlayer = Prefs.isShowClockInPlayer(context),
        showExactResolution = Prefs.isShowExactResolution(context),
        showFavoritesGroup = Prefs.isShowFavoritesGroup(context),
        showAllChannelsGroup = Prefs.isShowAllChannelsGroup(context),
        infoOkMode = Prefs.getInfoOkMode(context),
        playbackBufferMin = Prefs.getPlaybackBufferMin(context),
        autoUpdatePlaylist = Prefs.getAutoUpdatePlaylist(context),
        autoUpdateEpg = Prefs.getAutoUpdateEpg(context),
        autoCheckUpdate = Prefs.isAutoCheckUpdateEnabled(context),
        logoPrefetchEnabled = Prefs.isLogoPrefetchEnabled(context),
        logoLoadEnabled = Prefs.isLogoLoadEnabled(context),
        zapPreconnectEnabled = Prefs.getZapPreconnectEnabled(context),
        multicastPrewarmEnabled = Prefs.getMulticastPrewarmEnabled(context),
        jingcaiExperiment = JingcaiExperiment.parse(Prefs.getJingcaiExperiment(context)),
        videoAspectMode = Prefs.getVideoAspectMode(context),
        perfHudEnabled = Prefs.isPerfHudEnabled(context),
        webuiBackgroundEnabled = Prefs.isWebUiBackgroundEnabled(context),
        webViewPlaybackEnabled = Prefs.isWebViewPlaybackEnabled(context),
        webQualityPreference = Prefs.getWebQualityPreference(context),
        favoriteUrls = Prefs.getFavoriteUrls(context),
        ipStackPreference = Prefs.getIpStackPreference(context),
        dnsMode = Prefs.getDnsMode(context),
        epgOffsetMinutes = Prefs.getEpgOffsetMinutes(context),
        autoFrameRateEnabled = Prefs.isAutoFrameRateEnabled(context),
        autoStartOnBoot = Prefs.isAutoStartOnBoot(context),
        resumeLastChannel = Prefs.isResumeLastChannel(context),
        homePipEnabled = Prefs.isHomePipEnabled(context),
        doubleBackExitEnabled = Prefs.isDoubleBackExitEnabled(context),
        epgRetentionDays = Prefs.getEpgRetentionDays(context),
        epgUpdateOnPlaylistChange = Prefs.isEpgUpdateOnPlaylistChange(context),
        epgEnabled = Prefs.isEpgEnabled(context),
        drawerEpgMode = Prefs.getDrawerEpgMode(context),
        videoDecoderMode = Prefs.getVideoDecoderMode(context),
        rebuildOn4kZap = Prefs.isRebuildOn4kZap(context),
        defaultSubtitlesEnabled = Prefs.isDefaultSubtitlesEnabled(context),
        subtitlePreferredLang = Prefs.getSubtitlePreferredLang(context),
        epgSourceConfigured = Prefs.getEpgSource(context).isNotBlank(),
        remoteHabits = Prefs.getRemoteSettings(context),
        remoteBindings = Prefs.getRemoteBindings(context),
    )
}

/**
 * Pure gating helpers for playback-time Compose polling loops so steady full-screen playback
 * incurs zero periodic timer wakeups or recompositions.
 */
internal object PlayerPollingPolicy {
    const val FPS_POLL_FAST_MS = 400L
    const val FPS_POLL_STEADY_MS = 1_200L
    const val CATCHUP_POLL_MS = 500L
    const val SETTINGS_EXIT_UNMOUNT_DELAY_MS = 180L

    fun shouldPollInferredFps(infoCardVisible: Boolean, formatFps: Float): Boolean =
        infoCardVisible && !(formatFps > 0f && !formatFps.isNaN())

    fun fpsPollIntervalMs(currentInferredFps: Float?): Long =
        if (currentInferredFps != null && currentInferredFps > 0f) FPS_POLL_STEADY_MS else FPS_POLL_FAST_MS

    fun shouldPollCatchupPosition(
        hasCatchupRequest: Boolean,
        infoCardVisible: Boolean,
        seekOverlayVisible: Boolean,
    ): Boolean = hasCatchupRequest && (infoCardVisible || seekOverlayVisible)
}
