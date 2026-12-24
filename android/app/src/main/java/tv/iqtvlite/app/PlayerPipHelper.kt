package tv.iqtvlite.app

import android.content.Context
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer

/**
 * 应用内双台画中画（PiP）选台策略与辅播放器工厂（从 `VideoPlayerScreen` 拆出）。
 */
internal object PlayerPipHelper {

    fun formatLabel(ch: Channel, appLanguage: AppLang): String =
        "${ch.title} · ${AppStrings.tr(appLanguage, "→ 切换", "→ Swap")}"

    /**
     * 优先挑选上一观看或相邻不同频道作为画中画，避免同台重复建连触发单连接账号 403 或抢占单播 UDP 端口。
     */
    fun selectPipCandidate(
        groups: List<ChannelGroup>,
        liveGroupIndex: Int,
        liveChannel: Channel,
        recentEntries: List<RecentChannels.Entry>,
    ): Channel {
        val currentKey = groups.getOrNull(liveGroupIndex)?.key
        return RecentChannels.previousResolved(recentEntries, groups, currentKey)
            ?.takeIf { it.groupIndex != liveGroupIndex }
            ?.let { groups.getOrNull(it.groupIndex)?.defaultChannel }
            ?.takeIf { it.url != liveChannel.url }
            ?: if (groups.size >= 2) groups[(liveGroupIndex + 1) % groups.size].defaultChannel else liveChannel
    }

    @OptIn(UnstableApi::class)
    fun createAuxiliaryPlayer(
        context: Context,
        onError: (ExoPlayer, PlaybackException) -> Unit,
    ): ExoPlayer {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(1500, 6000, 500, 1000)
            .build()
        val renderersFactory = JingcaiRenderersFactory(context, softVideo = false)
            .setEnableDecoderFallback(true)
        val p = ExoPlayer.Builder(context, renderersFactory)
            .setLoadControl(loadControl)
            .setAudioAttributes(AudioAttributes.DEFAULT, false)
            .build()
        p.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                onError(p, error)
            }
        })
        return p
    }
}
