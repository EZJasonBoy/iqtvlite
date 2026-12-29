package tv.iqtvlite.app

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.ExoPlayer

/**
 * 音轨/字幕轨切换、默认字幕匹配与终止态播放错误文案构建（纯函数 + 主线程 ExoPlayer 辅助，
 * 从 `VideoPlayerScreen` 拆出以降低方法复杂度并支持 JVM 单元测试）。
 */
internal object PlayerTrackHelper {

    data class SubtitleSelectionResult(
        val disabled: Boolean,
        val overrideGroup: Int,
        val overrideTrack: Int,
    )

    fun pickPreferredSubtitleTrack(
        subtitleTracks: List<SubtitleTrackUi.Raw>,
        prefLang: String,
    ): SubtitleTrackUi.Raw? {
        if (subtitleTracks.isEmpty()) return null
        return when (prefLang) {
            "zh" -> subtitleTracks.firstOrNull {
                val l = it.language.orEmpty().lowercase()
                val lb = it.label.orEmpty().lowercase()
                l.startsWith("zh") || l.startsWith("chi") || l == "zho" ||
                    lb.contains("中") || lb.contains("简") || lb.contains("繁") || lb.contains("chs") || lb.contains("cht")
            }
            "en" -> subtitleTracks.firstOrNull {
                val l = it.language.orEmpty().lowercase()
                val lb = it.label.orEmpty().lowercase()
                l.startsWith("en") || l == "eng" || lb.contains("eng") || lb.contains("英")
            }
            else -> null
        } ?: subtitleTracks.firstOrNull()
    }

    fun applyDefaultSubtitlePreference(
        context: Context,
        player: ExoPlayer,
        tracks: Tracks,
        subtitleTracks: List<SubtitleTrackUi.Raw>,
    ): SubtitleSelectionResult? {
        if (subtitleTracks.isEmpty()) return null
        val prefEnabled = Prefs.isDefaultSubtitlesEnabled(context)
        if (!prefEnabled) {
            player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
                .build()
            return SubtitleSelectionResult(disabled = true, overrideGroup = -1, overrideTrack = -1)
        }
        val target = pickPreferredSubtitleTrack(subtitleTracks, Prefs.getSubtitlePreferredLang(context))
            ?: return null
        val g = tracks.groups.getOrNull(target.groupIndex) ?: return null
        if (g.type != C.TRACK_TYPE_TEXT || target.trackIndex !in 0 until g.length || !g.isTrackSupported(target.trackIndex)) {
            return null
        }
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, target.trackIndex))
            .build()
        return SubtitleSelectionResult(
            disabled = false,
            overrideGroup = target.groupIndex,
            overrideTrack = target.trackIndex,
        )
    }

    fun applyAudioOverride(player: ExoPlayer, groupIndex: Int, trackIndex: Int): Pair<Int, Int>? {
        val builder = player.trackSelectionParameters.buildUpon()
        val result = if (groupIndex < 0) {
            builder.clearOverridesOfType(C.TRACK_TYPE_AUDIO)
            -1 to -1
        } else {
            val group = player.currentTracks.groups.getOrNull(groupIndex) ?: return null
            if (group.type != C.TRACK_TYPE_AUDIO || trackIndex !in 0 until group.length || !group.isTrackSupported(trackIndex)) {
                return null
            }
            builder.setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, trackIndex))
            groupIndex to trackIndex
        }
        player.trackSelectionParameters = builder.build()
        return result
    }

    fun applySubtitleOverride(player: ExoPlayer, item: SubtitleTrackUi.Item): SubtitleSelectionResult? {
        val builder = player.trackSelectionParameters.buildUpon()
        val result = if (item.isOff) {
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT)
                .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            SubtitleSelectionResult(disabled = true, overrideGroup = -1, overrideTrack = -1)
        } else {
            val group = player.currentTracks.groups.getOrNull(item.groupIndex) ?: return null
            if (group.type != C.TRACK_TYPE_TEXT || item.trackIndex !in 0 until group.length || !group.isTrackSupported(item.trackIndex)) {
                return null
            }
            builder.setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                .setOverrideForType(TrackSelectionOverride(group.mediaTrackGroup, item.trackIndex))
            SubtitleSelectionResult(disabled = false, overrideGroup = item.groupIndex, overrideTrack = item.trackIndex)
        }
        player.trackSelectionParameters = builder.build()
        return result
    }

    fun buildTerminalErrorState(
        channelTitle: String,
        httpStatusCode: Int?,
        errorCodeName: String,
        message: String?,
        appLanguage: AppLang,
    ): PlaybackErrorScreenState {
        val chTitle = channelTitle.ifBlank { AppStrings.tr(appLanguage, "当前频道", "Current channel") }
        val codeText = when {
            httpStatusCode != null -> "HTTP $httpStatusCode · ${errorCodeName.ifBlank { "SOURCE_ERROR" }}"
            errorCodeName.isNotBlank() -> errorCodeName
            else -> "PLAYBACK_ERROR"
        }
        val detailText = when (httpStatusCode) {
            403 -> AppStrings.tr(appLanguage, "播放源拒绝访问（403 鉴权或防盗链）", "Access denied (HTTP 403)")
            404 -> AppStrings.tr(appLanguage, "频道地址不存在或已失效（404）", "Stream not found (HTTP 404)")
            401 -> AppStrings.tr(appLanguage, "需要有效授权凭据（401）", "Unauthorized (HTTP 401)")
            500, 502, 503, 504 -> AppStrings.tr(appLanguage, "上游服务器异常（HTTP $httpStatusCode）", "Upstream server error (HTTP $httpStatusCode)")
            else -> when (errorCodeName) {
                "VIDEO_EXCEEDS_CAPABILITIES" -> AppStrings.tr(
                    appLanguage,
                    "此视频超出设备解码能力，请尝试较低清晰度的源",
                    "Video exceeds device capabilities. Try a lower resolution.",
                )
                "FIRST_FRAME_TIMEOUT", "LIVE_BUFFER_TIMEOUT" -> message
                "WEBVIEW_UNAVAILABLE" -> AppStrings.tr(
                    appLanguage,
                    "当前设备未安装或已停用系统 WebView，无法播放网页频道",
                    "Android System WebView is unavailable on this device",
                )
                "WEBVIEW_TIMEOUT" -> AppStrings.tr(
                    appLanguage,
                    "网页频道加载超时，请重试或切换其他频道",
                    "Web channel timed out before playback started",
                )
                "WEBVIEW_RENDER_CRASH" -> AppStrings.tr(
                    appLanguage,
                    "内置网页渲染异常退出，请重新切换频道",
                    "Built-in web renderer exited unexpectedly",
                )
                "WEBVIEW_LOAD_ERROR" -> AppStrings.tr(
                    appLanguage,
                    "网页频道加载失败，请检查网络连接",
                    "Failed to load web channel",
                )
                else -> null
            } ?: AppStrings.tr(appLanguage, "当前频道暂时无法播放", "Channel temporarily unavailable")
        }
        return PlaybackErrorScreenState(chTitle, codeText, detailText, appLanguage)
    }
}
