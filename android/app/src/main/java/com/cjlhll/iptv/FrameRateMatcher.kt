package com.cjlhll.iptv

import android.app.Activity
import android.hardware.display.DisplayManager
import android.os.Build
import android.util.Log
import android.view.View
import kotlin.math.abs

data class DisplayModeSpec(
    val modeId: Int,
    val width: Int,
    val height: Int,
    val refreshRateHz: Float,
)

object FrameRateMatcher {
    internal fun allowsMode(preference: Int, alternatives: FloatArray, hz: Float): Boolean =
        when (preference) {
            DisplayManager.MATCH_CONTENT_FRAMERATE_ALWAYS -> true
            DisplayManager.MATCH_CONTENT_FRAMERATE_SEAMLESSS_ONLY -> alternatives.any { it == hz }
            else -> false
        }

    fun matches(hz: Float, fps: Float): Boolean {
        if (fps !in 10f..120f) return false
        val multiple = kotlin.math.round(hz / fps)
        return multiple >= 1 && abs(hz / multiple - fps) <= 0.12f
    }

    // A 50 Hz display already renders 25 fps evenly. Switching to 25 Hz just blanks HDMI.
    fun selectBestDisplayMode(
        videoFps: Float,
        currentMode: DisplayModeSpec,
        supportedModes: List<DisplayModeSpec>,
    ): DisplayModeSpec? {
        if (matches(currentMode.refreshRateHz, videoFps)) return null
        return supportedModes.asSequence()
            .filter { it.width == currentMode.width && it.height == currentMode.height }
            .filter { matches(it.refreshRateHz, videoFps) }
            .minWithOrNull(compareBy<DisplayModeSpec>(
                // 25/30fps 内容优先匹配 50/60Hz（2× 零抖动且保持 TV 抽屉 UI 50–60fps 流畅），避免降到 25/30Hz
                { if (it.refreshRateHz < 45f) 1 else 0 },
                { abs(it.refreshRateHz / kotlin.math.round(it.refreshRateHz / videoFps) - videoFps) },
                { kotlin.math.round(it.refreshRateHz / videoFps) },
            ))
    }
}

/** Media3 manages Surface hints. Explicit AFR controls only the main window mode. */
class FrameRateController {
    private var requestedModeId = 0

    // Observe the actual HDMI/panel mode independently of our own requests. The
    // system can ignore a hint, or change modes even when app AFR is disabled.
    fun observeDisplay(activity: Activity, view: View): () -> Unit {
        val manager = activity.getSystemService(DisplayManager::class.java)
        var mode = view.display?.mode
        val listener = object : DisplayManager.DisplayListener {
            override fun onDisplayAdded(displayId: Int) = Unit
            override fun onDisplayRemoved(displayId: Int) = Unit
            override fun onDisplayChanged(displayId: Int) {
                val display = view.display ?: return
                if (display.displayId != displayId) return
                val next = display.mode
                if (mode == next) return
                mode = next
                if (PlaybackDiagCenter.afrEnabled) {
                    PlaybackDiagCenter.updateAfr(true, next.refreshRate)
                }
                report("display mode=${next.modeId} ${next.physicalWidth}x${next.physicalHeight}@${next.refreshRate}")
            }
        }
        manager.registerDisplayListener(listener, null)
        return { manager.unregisterDisplayListener(listener) }
    }

    fun match(activity: Activity, view: View, fps: Float) {
        val display = view.display ?: return
        val current = display.mode
        PlaybackDiagCenter.updateAfr(true, current.refreshRate)

        if (FrameRateMatcher.matches(current.refreshRate, fps)) return
        // preferredDisplayModeId can force an HDMI resync even with system matching off.
        val modes = if (Build.VERSION.SDK_INT >= 31) {
            val preference = activity.getSystemService(DisplayManager::class.java).matchContentFrameRateUserPreference
            val alternatives = current.alternativeRefreshRates
            display.supportedModes.filter { FrameRateMatcher.allowsMode(preference, alternatives, it.refreshRate) }
        } else display.supportedModes.toList()
        val mode = FrameRateMatcher.selectBestDisplayMode(fps, current.spec(), modes.map { it.spec() })
        if (mode == null) {
            // Do not pin the new stream to the last channel's incompatible mode.
            clearMode(activity)
            return
        }
        val window = activity.window
        if (window.attributes.preferredDisplayModeId == mode.modeId) return
        window.attributes = window.attributes.apply { preferredDisplayModeId = mode.modeId }
        requestedModeId = mode.modeId
        report("fps=$fps mode=${mode.modeId} hz=${mode.refreshRateHz}")
    }

    fun restoreDefault(activity: Activity?) {
        clearMode(activity)
        PlaybackDiagCenter.updateAfr(false, 0f)
    }

    private fun clearMode(activity: Activity?) {
        if (requestedModeId != 0) {
            val window = activity?.window
            if (window != null && window.attributes.preferredDisplayModeId == requestedModeId) {
                window.attributes = window.attributes.apply { preferredDisplayModeId = 0 }
            }
            requestedModeId = 0
        }
    }

    private fun android.view.Display.Mode.spec() =
        DisplayModeSpec(modeId, physicalWidth, physicalHeight, refreshRate)

    private fun report(message: String) {
        Log.i("IQTV-AFR", message)
        PlaybackDiagCenter.recordEvent("AFR", message)
    }

    companion object {
        const val DEBOUNCE_MS = 1_200L
    }
}
