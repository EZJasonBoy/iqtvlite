package tv.iqtvlite.app

import android.media.MediaFormat
import android.os.SystemClock
import android.util.Log
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.video.VideoFrameMetadataListener
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.math.abs

/** One listener per prepare. Only the playback thread mutates the estimator. */
@androidx.annotation.OptIn(UnstableApi::class)
internal class VideoCadence(private val mediaId: String) : VideoFrameMetadataListener {
    @Volatile var rendered = false
    /** Elapsed-realtime timestamp of the most recent video frame delivered to the renderer. */
    @Volatile var lastFrameElapsedMs = 0L
    val stable = MutableStateFlow<Float?>(null)
    private val tracker = FrameRateEstimator.PtsFrameRateTracker()
    private var candidate = 0f
    private var samples = 0
    private var lastFormat: Format? = null

    override fun onVideoFrameAboutToBeRendered(
        presentationTimeUs: Long, releaseTimeNs: Long, format: Format, mediaFormat: MediaFormat?,
    ) {
        if (!rendered || !PlaybackSession.isCurrent(mediaId)) return
        lastFrameElapsedMs = SystemClock.elapsedRealtime()
        if (lastFormat !== format) {
            lastFormat = format
            tracker.reset()
            candidate = 0f
            samples = 0
        }
        val fps = tracker.onFramePtsUs(presentationTimeUs) ?: return
        if (abs(fps - candidate) > 0.12f) {
            candidate = fps
            samples = 0
        }
        if (++samples != 5 || abs(fps - (stable.value ?: 0f)) <= 0.12f) return
        val first = stable.value == null
        stable.value = fps
        PlaybackDiagCenter.updateMeasuredFps(fps)
        if (first) {
            val sample = "pts_fps=${"%.2f".format(fps)} format_fps=${format.frameRate} size=${format.width}x${format.height}"
            Log.i("IQTV-FPS", sample)
            PlaybackDiagCenter.recordEvent("FPS", sample)
        }
    }
}
