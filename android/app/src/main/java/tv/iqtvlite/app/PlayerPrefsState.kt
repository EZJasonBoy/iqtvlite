package tv.iqtvlite.app

import android.content.Context
import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.util.UnstableApi

/**
 * 播放器可持久化设置与 UI 偏好单一状态容器（`@Stable` + Compose `MutableState` 委托）。
 *
 * 将原先分散在 `VideoPlayerScreen` 内的 50+ 个 `remember { mutableStateOf(...) }` 本地变量收口到
 * 单个对象，一方面保持完全一致的 Compose 细粒度快照订阅语义（零额外重组），另一方面大幅降低
 * `VideoPlayerScreen` 字节码指令数与闭包捕获参数，使其回归 ART 16K 编译器上限之内。
 */
@Stable
internal class PlayerPrefsState(context: Context) {
    private val initial = PlayerPrefsSync.read(context)
    private val initialRoute = AudioOutputRoute.detect(context)

    var appLanguage by mutableStateOf(initial.appLanguage)
    var sources by mutableStateOf(initial.sources)
    var activeSourceId by mutableStateOf(initial.activeSourceId)
    var globalUserAgent by mutableStateOf(initial.globalUserAgent)
    var globalCustomHeaders by mutableStateOf(initial.globalCustomHeaders)
    var uiScale by mutableStateOf(initial.uiScale)
    var uiTransparencyPct by mutableIntStateOf(initial.uiTransparencyPct)
    var infoPanelTimeoutSec by mutableIntStateOf(initial.infoPanelTimeoutSec)
    var showInfoOnZap by mutableStateOf(initial.showInfoOnZap)
    var showClockInPlayer by mutableStateOf(initial.showClockInPlayer)
    var showExactResolution by mutableStateOf(initial.showExactResolution)
    var showFavoritesGroup by mutableStateOf(initial.showFavoritesGroup)
    var showAllChannelsGroup by mutableStateOf(initial.showAllChannelsGroup)
    var infoOkMode by mutableStateOf(initial.infoOkMode)
    var playbackBufferMin by mutableStateOf(initial.playbackBufferMin)
    var autoUpdatePlaylist by mutableStateOf(initial.autoUpdatePlaylist)
    var autoUpdateEpg by mutableStateOf(initial.autoUpdateEpg)
    var autoCheckUpdate by mutableStateOf(initial.autoCheckUpdate)
    var logoPrefetchEnabled by mutableStateOf(initial.logoPrefetchEnabled)
    var logoLoadEnabled by mutableStateOf(initial.logoLoadEnabled)
    var zapPreconnectEnabled by mutableStateOf(initial.zapPreconnectEnabled)
    var multicastPrewarmEnabled by mutableStateOf(initial.multicastPrewarmEnabled)
    var jingcaiExperiment by mutableStateOf(initial.jingcaiExperiment)
    var videoAspectMode by mutableStateOf(initial.videoAspectMode)
    var perfHudEnabled by mutableStateOf(initial.perfHudEnabled)
    var webuiBackgroundEnabled by mutableStateOf(initial.webuiBackgroundEnabled)
    var webViewPlaybackEnabled by mutableStateOf(initial.webViewPlaybackEnabled)
    var webQualityPreference by mutableStateOf(initial.webQualityPreference)
    var favoriteUrls by mutableStateOf(initial.favoriteUrls)
    var ipStackPreference by mutableStateOf(initial.ipStackPreference)
    var dnsMode by mutableStateOf(initial.dnsMode)
    var epgOffsetMinutes by mutableIntStateOf(initial.epgOffsetMinutes)
    var autoFrameRateEnabled by mutableStateOf(initial.autoFrameRateEnabled)
    var autoStartOnBoot by mutableStateOf(initial.autoStartOnBoot)
    var resumeLastChannel by mutableStateOf(initial.resumeLastChannel)
    var homePipEnabled by mutableStateOf(initial.homePipEnabled)
    var doubleBackExitEnabled by mutableStateOf(initial.doubleBackExitEnabled)
    var epgRetentionDays by mutableIntStateOf(initial.epgRetentionDays)
    var epgUpdateOnPlaylistChange by mutableStateOf(initial.epgUpdateOnPlaylistChange)
    var epgEnabled by mutableStateOf(initial.epgEnabled)
    var drawerEpgMode by mutableStateOf(initial.drawerEpgMode)
    var videoDecoderMode by mutableStateOf(initial.videoDecoderMode)
    var rebuildOn4kZap by mutableStateOf(initial.rebuildOn4kZap)
    var defaultSubtitlesEnabled by mutableStateOf(initial.defaultSubtitlesEnabled)
    var subtitlePreferredLang by mutableStateOf(initial.subtitlePreferredLang)
    var epgSourceConfigured by mutableStateOf(initial.epgSourceConfigured)
    var remoteHabits by mutableStateOf(initial.remoteHabits)

    var audioOutputRoute by mutableStateOf(initialRoute)
    var audioPassthroughMode by mutableStateOf(Prefs.getAudioPassthroughMode(context))
    var audioDecoderMode by mutableStateOf(Prefs.getAudioDecoderMode(context))
    var audioBoostPct by mutableIntStateOf(Prefs.getAudioBoostPct(context))
    var audioDelayMs by mutableIntStateOf(Prefs.getAudioDelayMs(context, initialRoute))

    var channelAspectVersion by mutableIntStateOf(0)
    var groupConfigsVersion by mutableIntStateOf(0)
    var channelDecoderVersion by mutableIntStateOf(0)
    var logoCacheTick by mutableIntStateOf(0)
    var autoUpdateTick by mutableIntStateOf(0)

    var sleepTimerMinutes by mutableIntStateOf(0)
    var sleepTimerEndMs by mutableLongStateOf(0L)
    var sleepTimerRemainingMs by mutableLongStateOf(0L)

    var inlineUpdateState by mutableStateOf<InlineUpdateState>(InlineUpdateState.Idle)
    var settingsNotice by mutableStateOf<String?>(null)
    var settingsNoticeSeq by mutableIntStateOf(0)
    val refreshingSourceIds = HashSet<String>()

    fun notifySettings(text: String) {
        settingsNotice = text
        settingsNoticeSeq++
    }

    @OptIn(UnstableApi::class)
    fun syncAudioProcessorConfig(
        context: Context,
        audioProcessor: AudioSyncBoostProcessor,
        streamWillFlush: Boolean = false,
    ) {
        val route = AudioOutputRoute.detect(context)
        audioOutputRoute = route
        val delay = Prefs.getAudioDelayMs(context, route)
        val boost = Prefs.getAudioBoostPct(context)
        val passthrough = Prefs.getAudioPassthroughMode(context)
        val audioDec = Prefs.getAudioDecoderMode(context)
        audioDelayMs = delay
        audioBoostPct = boost
        audioPassthroughMode = passthrough
        audioDecoderMode = audioDec
        audioProcessor.updateConfig(delay, boost, streamWillFlush = streamWillFlush)
        PlaybackDiagCenter.updateAudio(route, delay, boost, passthrough, audioDec)
    }

    @OptIn(UnstableApi::class)
    fun applySnapshot(
        context: Context,
        snap: PlayerPrefsSnapshot,
        audioProcessor: AudioSyncBoostProcessor,
        remoteCbs: RemoteCallbacks,
        includeSourcesAndFavorites: Boolean = true,
        streamWillFlush: Boolean = false,
        forceBindingsNotify: Boolean = false,
    ) {
        if (snap.appLanguage != appLanguage) {
            appLanguage = snap.appLanguage
        }
        AppStrings.set(snap.appLanguage)
        if (includeSourcesAndFavorites) {
            sources = snap.sources
            activeSourceId = snap.activeSourceId
            favoriteUrls = snap.favoriteUrls
        }
        globalUserAgent = snap.globalUserAgent
        globalCustomHeaders = snap.globalCustomHeaders
        uiScale = snap.uiScale
        uiTransparencyPct = snap.uiTransparencyPct
        infoPanelTimeoutSec = snap.infoPanelTimeoutSec
        showInfoOnZap = snap.showInfoOnZap
        showClockInPlayer = snap.showClockInPlayer
        showExactResolution = snap.showExactResolution
        showFavoritesGroup = snap.showFavoritesGroup
        showAllChannelsGroup = snap.showAllChannelsGroup
        infoOkMode = snap.infoOkMode
        playbackBufferMin = snap.playbackBufferMin
        autoUpdatePlaylist = snap.autoUpdatePlaylist
        autoUpdateEpg = snap.autoUpdateEpg
        autoCheckUpdate = snap.autoCheckUpdate
        logoPrefetchEnabled = snap.logoPrefetchEnabled
        logoLoadEnabled = snap.logoLoadEnabled
        LogoLoader.setLogoLoadEnabledRuntime(snap.logoLoadEnabled)
        zapPreconnectEnabled = snap.zapPreconnectEnabled
        multicastPrewarmEnabled = snap.multicastPrewarmEnabled
        jingcaiExperiment = snap.jingcaiExperiment
        videoAspectMode = snap.videoAspectMode
        perfHudEnabled = snap.perfHudEnabled
        webuiBackgroundEnabled = snap.webuiBackgroundEnabled
        webViewPlaybackEnabled = snap.webViewPlaybackEnabled
        webQualityPreference = snap.webQualityPreference
        ipStackPreference = snap.ipStackPreference
        dnsMode = snap.dnsMode
        epgOffsetMinutes = snap.epgOffsetMinutes
        autoFrameRateEnabled = snap.autoFrameRateEnabled
        syncAudioProcessorConfig(context, audioProcessor, streamWillFlush = streamWillFlush)
        channelDecoderVersion++
        autoStartOnBoot = snap.autoStartOnBoot
        resumeLastChannel = snap.resumeLastChannel
        homePipEnabled = snap.homePipEnabled
        doubleBackExitEnabled = snap.doubleBackExitEnabled
        epgRetentionDays = snap.epgRetentionDays
        epgUpdateOnPlaylistChange = snap.epgUpdateOnPlaylistChange
        epgEnabled = snap.epgEnabled
        drawerEpgMode = snap.drawerEpgMode
        videoDecoderMode = snap.videoDecoderMode
        rebuildOn4kZap = snap.rebuildOn4kZap
        defaultSubtitlesEnabled = snap.defaultSubtitlesEnabled
        subtitlePreferredLang = snap.subtitlePreferredLang
        epgSourceConfigured = snap.epgSourceConfigured
        remoteHabits = snap.remoteHabits
        remoteCbs.onRemoteSettingsChanged(snap.remoteHabits)
        if (forceBindingsNotify || snap.remoteBindings != remoteCbs.remoteBindings) {
            remoteCbs.onBindingsChanged(snap.remoteBindings)
        }
        groupConfigsVersion++
    }
}
