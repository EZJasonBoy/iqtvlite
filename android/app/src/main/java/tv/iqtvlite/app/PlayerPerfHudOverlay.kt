package tv.iqtvlite.app

import android.net.TrafficStats
import android.os.Process
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.delay

/**
 * YouTube "Stats for Nerds" 风格实时性能监控浮层：
 * - 独立 Composable 每秒采样一次（零主播放界面重组开销）；
 * - 通过 `TrafficStats.getUidRxBytes` 计算真实实时比特率（兼容 HTTP/HLS/RTSP/组播全协议）；
 * - 展示分辨率/FPS/AFR、实时与标称比特率、视频编码/HDR/解码器、音频编码/声道/采样率/码率、缓冲/首帧、丢帧/卡顿。
 */
@Composable
internal fun PlayerPerfHudOverlay(
    player: ExoPlayer?,
    lang: AppLang,
    modifier: Modifier = Modifier,
) {
    var rows by remember(lang) {
        mutableStateOf(PlaybackDiagCenter.statsForNerdsRows(-1L, -1L, lang))
    }

    LaunchedEffect(player, lang) {
        val uid = Process.myUid()
        // 3 秒滑动窗口平滑 HLS 分片下载波动，合并 TrafficStats 与 ExoPlayer Loader 实读字节
        val samples = ArrayDeque<Pair<Long, Long>>(4)
        fun sampleTotalBytes(): Long {
            val uidRx = runCatching { TrafficStats.getUidRxBytes(uid) }.getOrDefault(-1L).coerceAtLeast(0L)
            val loaderRx = PlaybackDiagCenter.totalLoadedBytes().coerceAtLeast(0L)
            return maxOf(uidRx, loaderRx)
        }
        samples.addLast(System.currentTimeMillis() to sampleTotalBytes())
        while (true) {
            delay(1000L)
            val nowMs = System.currentTimeMillis()
            val curBytes = sampleTotalBytes()
            samples.addLast(nowMs to curBytes)
            while (samples.size > 4) samples.removeFirst()
            val oldest = samples.first()
            val liveBps = if (nowMs > oldest.first && curBytes > oldest.second) {
                ((curBytes - oldest.second) * 8000L) / (nowMs - oldest.first)
            } else {
                -1L
            }

            val buffered = runCatching {
                val p = player ?: return@runCatching -1L
                (p.bufferedPosition - p.currentPosition).coerceAtLeast(0L)
            }.getOrDefault(-1L)

            rows = PlaybackDiagCenter.statsForNerdsRows(buffered, liveBps, lang)
        }
    }

    val shape = remember { RoundedCornerShape(8.dp) }
    Column(
        modifier = modifier
            .widthIn(min = 320.dp, max = 480.dp)
            .testTag("perf_hud_overlay")
            .clip(shape)
            .background(Color(0xC2090C11))
            .border(1.dp, Color(0x22FFFFFF), shape)
            .padding(horizontal = 12.dp, vertical = 9.dp),
    ) {
        Text(
            text = if (lang == AppLang.EN) "Stats for Nerds" else "性能指标",
            color = Color(0xFFB4C2D6),
            fontSize = 11.sp,
            fontWeight = FontWeight.SemiBold,
            fontFamily = FontFamily.Monospace,
            maxLines = 1,
        )
        Spacer(modifier = Modifier.height(5.dp))
        rows.forEach { (label, value) ->
            Row(
                verticalAlignment = Alignment.Top,
                modifier = Modifier.padding(vertical = 1.5.dp),
            ) {
                Text(
                    text = label,
                    color = Color(0xFF8393AA),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 1,
                    modifier = Modifier.width(74.dp),
                )
                Text(
                    text = value,
                    color = Color(0xFFDDE6F2),
                    fontSize = 10.5.sp,
                    lineHeight = 14.sp,
                    fontFamily = FontFamily.Monospace,
                    maxLines = 5,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
