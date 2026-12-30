package tv.iqtvlite.app

import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color as ComposeColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.tv.material3.Text

internal class PlayerModalDialogsState(
    val isInPipMode: Boolean,
    val appLanguage: AppLang,
    val uiScale: UiScalePreset,
    val uiTransparencyPct: Int,
    val audioDialogOpen: Boolean,
    val audioTracks: List<AudioTrackUi.Raw>,
    val audioOverrideGroup: Int,
    val audioOverrideTrack: Int,
    val subtitleDialogOpen: Boolean,
    val subtitleTracks: List<SubtitleTrackUi.Raw>,
    val subtitleDisabled: Boolean,
    val subtitleOverrideGroup: Int,
    val subtitleOverrideTrack: Int,
    val searchDialogOpen: Boolean,
    val channelGroups: List<ChannelGroup>,
    val currentGroupIndex: Int,
    val recentChannelsOpen: Boolean,
    val recentResolved: List<RecentChannelUi>,
    val qualityDialogOpen: Boolean,
    val qualityChannelTitle: String,
    val qualityVariants: List<SourceVariantUi>,
    val videoQualityDialogOpen: Boolean = false,
    val videoQualityChannelTitle: String = "",
    val videoQualityItems: List<WebVideoQualityPolicy.DialogItem> = emptyList(),
)

internal class PlayerModalDialogsActions(
    val onSelectAudio: (AudioTrackUi.Item) -> Unit,
    val onCloseAudio: () -> Unit,
    val onSelectSubtitle: (SubtitleTrackUi.Item) -> Unit,
    val onCloseSubtitle: () -> Unit,
    val onSelectSearchResult: (ChannelSearchResult) -> Unit,
    val onCloseSearch: () -> Unit,
    val onSelectRecent: (Int) -> Unit,
    val onClearRecent: () -> Unit,
    val onCloseRecent: () -> Unit,
    val onSelectQuality: (Int) -> Unit,
    val onCloseQuality: () -> Unit,
    val onSelectVideoQuality: (WebVideoQualityPolicy.DialogItem) -> Unit = {},
    val onCloseVideoQuality: () -> Unit = {},
)

internal class PlayerInfoBannerState(
    val isInPipMode: Boolean,
    val infoCardState: InfoCardPolicy.State,
    val infoCardManual: Boolean,
    val isSeekOverlayVisible: Boolean,
    val catchupRequest: CatchupPlayRequest?,
    val catchupPositionMs: Long,
    val allChannels: List<Channel>,
    val currentChannel: Channel?,
    val channelGroups: List<ChannelGroup>,
    val playingGroupIndex: Int,
    val playingGroup: ChannelGroup?,
    val currentLiveNumber: Int,
    val retainedOutsideList: Boolean,
    val nowProgramByUrl: Map<String, NowProgramUi>,
    val videoFormat: Format?,
    val inferredFrameRate: Float?,
    val audioSummaryText: String?,
    val audioTracks: List<AudioTrackUi.Raw>,
    val audioOverrideGroup: Int,
    val audioOverrideTrack: Int,
    val nowMillis: Long,
    val cardRecentItems: List<RecentChannelUi>,
    val cardQuickActions: List<InfoCardQuickAction>,
    val infoCardFocusIndex: Int,
    val appLanguage: AppLang,
    val uiScale: UiScalePreset,
    val uiTransparencyPct: Int,
    val showExactResolution: Boolean,
    val showEpgInfo: Boolean = true,
    val isWebPlayback: Boolean = false,
    val webVideoSize: Pair<Int, Int>? = null,
)

internal class PlayerInfoBannerActions(
    val onMoveFocus: (Int) -> Unit,
    val onSwitchRecent: (Int) -> Unit,
    val onTriggerQuickAction: (InfoCardQuickActionId) -> Unit,
    val onExitFocus: () -> Unit,
)

/**
 * 纯音频收听态居中提示卡片（从 `VideoPlayerScreen` 拆出以收窄重组边界）。
 */
@Composable
internal fun PlayerAudioOnlyOverlay(
    channelTitle: String,
    appLanguage: AppLang,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier = modifier
            .background(ComposeColor(0xD90E131D), RoundedCornerShape(14.dp))
            .border(1.dp, ComposeColor.White.copy(alpha = 0.14f), RoundedCornerShape(14.dp))
            .padding(horizontal = 28.dp, vertical = 18.dp),
    ) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(
                text = channelTitle,
                style = TextStyle(
                    fontSize = 22.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = ComposeColor(0xFFF3F6FA),
                ),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = AppStrings.tr(appLanguage, "纯音频收听模式（视频解码已关闭）", "Audio-Only Mode (Video Decoding Disabled)"),
                style = TextStyle(
                    fontSize = 13.5.sp,
                    color = ComposeColor(0xFF9EB4CC),
                ),
                modifier = Modifier.padding(top = 6.dp),
            )
            Text(
                text = AppStrings.tr(appLanguage, "按 OK 打开底部快捷栏即可恢复画面", "Press OK and toggle Audio Only to restore video"),
                style = TextStyle(
                    fontSize = 12.sp,
                    color = ComposeColor(0xFF7D8FA8),
                ),
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

/**
 * 播放器 5 类居中模态弹窗统一宿主（音轨 / 字幕 / 搜台 / 最近观看 / 换源）。
 * 参数控制在 2 个容器对象，避免 API 28/29 ART 多参 VerifyError 并保持 Compose 单槽快速跳过。
 */
@Composable
internal fun PlayerModalDialogsHost(
    state: PlayerModalDialogsState,
    actions: PlayerModalDialogsActions,
) {
    AudioTrackDialog(
        visible = state.audioDialogOpen,
        items = if (state.audioDialogOpen) {
            AudioTrackUi.buildItems(state.audioTracks, state.audioOverrideGroup, state.audioOverrideTrack, state.appLanguage)
        } else {
            emptyList()
        },
        hasAudio = state.audioTracks.isNotEmpty(),
        textScale = state.uiScale.textScale,
        onSelect = actions.onSelectAudio,
        onClose = actions.onCloseAudio,
    )

    SubtitleTrackDialog(
        visible = state.subtitleDialogOpen && !state.isInPipMode,
        items = if (state.subtitleDialogOpen && !state.isInPipMode) {
            SubtitleTrackUi.buildItems(
                state.subtitleTracks,
                state.subtitleDisabled,
                state.subtitleOverrideGroup,
                state.subtitleOverrideTrack,
                state.appLanguage,
            )
        } else {
            emptyList()
        },
        hasSubtitles = state.subtitleTracks.isNotEmpty(),
        textScale = state.uiScale.textScale,
        onSelect = actions.onSelectSubtitle,
        onClose = actions.onCloseSubtitle,
    )

    ChannelSearchDialog(
        visible = state.searchDialogOpen && !state.isInPipMode,
        groups = state.channelGroups,
        lang = state.appLanguage,
        textScale = state.uiScale.textScale,
        currentGroupIndex = state.currentGroupIndex,
        uiTransparencyPct = state.uiTransparencyPct,
        onSelect = actions.onSelectSearchResult,
        onClose = actions.onCloseSearch,
    )

    RecentChannelsDialog(
        visible = state.recentChannelsOpen,
        items = state.recentResolved,
        textScale = state.uiScale.textScale,
        onSelect = actions.onSelectRecent,
        onClear = actions.onClearRecent,
        onClose = actions.onCloseRecent,
    )

    QualitySelectorDialog(
        visible = state.qualityDialogOpen,
        channelTitle = state.qualityChannelTitle,
        variants = state.qualityVariants,
        textScale = state.uiScale.textScale,
        uiAlpha = Prefs.uiSurfaceAlpha(state.uiTransparencyPct),
        onSelect = actions.onSelectQuality,
        onClose = actions.onCloseQuality,
    )

    VideoQualityDialog(
        visible = state.videoQualityDialogOpen && !state.isInPipMode,
        channelTitle = state.videoQualityChannelTitle,
        items = state.videoQualityItems,
        textScale = state.uiScale.textScale,
        uiAlpha = Prefs.uiSurfaceAlpha(state.uiTransparencyPct),
        onSelect = actions.onSelectVideoQuality,
        onClose = actions.onCloseVideoQuality,
    )
}

/**
 * 底部信息卡独立渲染宿主（将回看标题格式化、帧率融合与 `ChannelInfoBanner` 装配移出 `VideoPlayerScreen`）。
 */
@OptIn(UnstableApi::class)
@Composable
internal fun PlayerInfoBannerHost(
    state: PlayerInfoBannerState,
    actions: PlayerInfoBannerActions,
    modifier: Modifier = Modifier,
) {
    val req = state.catchupRequest
    val effectiveReqEnd = req?.let { if (it.isTimeshift) maxOf(it.endMillis, System.currentTimeMillis()) else it.endMillis }
    val catchupConfig = req?.let {
        CatchupConfiguration(it.startMillis, effectiveReqEnd ?: it.endMillis, state.catchupPositionMs)
    }
    val displayChannel = if (req != null) {
        state.allChannels.firstOrNull { it.url == req.liveUrl }
    } else state.currentChannel

    val bannerChannel = displayChannel?.let { ch ->
        val cleanTitle = state.channelGroups.getOrNull(state.playingGroupIndex)?.displayTitle
            ?: EpgNormalize.displayName(ch.title)
        if (cleanTitle == ch.title) ch else ch.copy(title = cleanTitle)
    }
    val displayTitle = if (req != null) {
        if (req.isTimeshift) {
            val behindSec = (((effectiveReqEnd ?: req.endMillis) - (req.startMillis + state.catchupPositionMs)).coerceAtLeast(0L)) / 1000L
            val behindMin = behindSec / 60L
            val behindRemSec = behindSec % 60L
            val offsetText = "-%02d:%02d".format(behindMin, behindRemSec)
            "${req.programTitle} ($offsetText)"
        } else {
            "${req.programTitle} (${AppStrings.tr(state.appLanguage, "回看中", "Catchup")})"
        }
    } else {
        if (state.retainedOutsideList) null else displayChannel?.let { state.nowProgramByUrl[it.url]?.title }
    }
    val displayProgress = if (req != null || state.retainedOutsideList) null else {
        displayChannel?.let { state.nowProgramByUrl[it.url]?.progress }
    }
    val displayNumber = if (req != null) {
        val idx = state.channelGroups.indexOfFirst { g -> g.variants.any { it.channel.url == req.liveUrl } }
        if (idx >= 0) idx + 1 else 0
    } else state.currentLiveNumber

    val bannerProgram = if (req != null) null else bannerChannel?.let { state.nowProgramByUrl[it.url] }
    val bannerGroup = if (req != null) {
        state.channelGroups.firstOrNull { g -> g.variants.any { it.channel.url == req.liveUrl } }
    } else state.playingGroup

    // The channel badge describes the source. AFR and rendering diagnostics use output cadence.
    val sourceFps = remember(state.videoFormat) {
        state.videoFormat?.let { AvcFieldTiming.missingRate(it) ?: it.frameRate } ?: -1f
    }
    val fpsResolution = FrameRateEstimator.resolve(sourceFps, state.inferredFrameRate, fallback = -1f)

    ChannelInfoBanner(
        state = if (state.isInPipMode) InfoCardPolicy.State.HIDDEN else state.infoCardState,
        manual = state.infoCardManual,
        seekOverlayVisible = state.isSeekOverlayVisible && !state.isInPipMode,
        channel = bannerChannel,
        programTitle = displayTitle,
        nextProgramTitle = bannerProgram?.nextTitle,
        nextProgramStartMs = bannerProgram?.nextStartMillis ?: 0L,
        programProgress = displayProgress,
        channelNumber = displayNumber,
        videoFormat = state.videoFormat,
        frameRateFallback = fpsResolution.value,
        audioLabel = state.audioSummaryText,
        audioChannelCount = AudioTrackUi.selectedChannelCount(state.audioTracks, state.audioOverrideGroup, state.audioOverrideTrack),
        catchupConfiguration = catchupConfig,
        programStartMs = catchupConfig?.startMillis ?: (bannerProgram?.startMillis ?: 0L),
        programEndMs = catchupConfig?.endMillis ?: (bannerProgram?.endMillis ?: 0L),
        nowMillis = state.nowMillis,
        groupLabel = bannerGroup?.let { ChannelGrouper.displayGroupName(it) },
        recentCards = state.cardRecentItems,
        quickActions = state.cardQuickActions,
        focusIndex = state.infoCardFocusIndex,
        onMoveFocus = actions.onMoveFocus,
        onSwitchRecent = actions.onSwitchRecent,
        onTriggerQuickAction = actions.onTriggerQuickAction,
        onExitFocus = actions.onExitFocus,
        onFocusedChanged = { /* 单源状态已在 uiController，无需反向镜像 */ },
        uiScale = state.uiScale,
        uiAlpha = Prefs.uiSurfaceAlpha(state.uiTransparencyPct),
        showExactResolution = state.showExactResolution,
        showEpgInfo = state.showEpgInfo,
        isWebPlayback = state.isWebPlayback,
        webVideoSize = state.webVideoSize,
        animate = true,
        modifier = modifier.fillMaxWidth(),
    )
}
