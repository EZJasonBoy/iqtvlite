package com.cjlhll.iptv

import android.hardware.display.DisplayManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DisplayTimingTest {
    @Test fun matchingRespectsSystemPolicyAndSeamlessAlternatives() {
        val seamless = DisplayManager.MATCH_CONTENT_FRAMERATE_SEAMLESSS_ONLY
        val rates = floatArrayOf(50f)
        assertFalse(FrameRateMatcher.allowsMode(DisplayManager.MATCH_CONTENT_FRAMERATE_NEVER, rates, 50f))
        assertFalse(FrameRateMatcher.allowsMode(DisplayManager.MATCH_CONTENT_FRAMERATE_UNKNOWN, rates, 50f))
        assertFalse(FrameRateMatcher.allowsMode(seamless, floatArrayOf(), 25f))
        assertFalse(FrameRateMatcher.allowsMode(seamless, rates, 25f))
        assertTrue(FrameRateMatcher.allowsMode(seamless, rates, 50f))
        assertTrue(FrameRateMatcher.allowsMode(DisplayManager.MATCH_CONTENT_FRAMERATE_ALWAYS, rates, 25f))
    }

    @Test fun keepCurrentCadenceEvenWhenExactModeIsAvailable() {
        for ((hz, fps) in listOf(50f to 25f, 60f to 30f, 59.94f to 29.97f, 120f to 24f, 30f to 15f)) {
            val current = DisplayModeSpec(1, 3840, 2160, hz)
            val exact = current.copy(modeId = 2, refreshRateHz = fps)
            assertNull(FrameRateMatcher.selectBestDisplayMode(fps, current, listOf(current, exact)))
        }
    }

    @Test fun explicitMatchingWorksInBothDirections() {
        val m60 = DisplayModeSpec(1, 3840, 2160, 60f)
        val m50 = m60.copy(modeId = 2, refreshRateHz = 50f)
        val modes = listOf(m60, m50)
        assertEquals(m50, FrameRateMatcher.selectBestDisplayMode(25f, m60, modes))
        assertEquals(m60, FrameRateMatcher.selectBestDisplayMode(30f, m50, modes))
        assertNull(FrameRateMatcher.selectBestDisplayMode(Float.NaN, m50, modes))
    }

    @Test fun preferExactFractionalRateOverRoundedRate() {
        val m60 = DisplayModeSpec(1, 3840, 2160, 60f)
        val m24 = m60.copy(modeId = 2, refreshRateHz = 24f)
        val m23976 = m60.copy(modeId = 3, refreshRateHz = 23.976f)
        val modes = listOf(m60, m24, m23976)
        assertEquals(m24, FrameRateMatcher.selectBestDisplayMode(24f, m60, modes))
        assertEquals(m23976, FrameRateMatcher.selectBestDisplayMode(23.976f, m60, modes))
    }

    @Test fun displayNeverChangesResolutionToMatchRate() {
        val current = DisplayModeSpec(1, 1920, 1080, 60f)
        val uhd = DisplayModeSpec(2, 3840, 2160, 50f)
        assertNull(FrameRateMatcher.selectBestDisplayMode(25f, current, listOf(uhd)))
    }

    @Test fun prefers50HzOver25HzFor25FpsContent() {
        val m60 = DisplayModeSpec(1, 1920, 1080, 60f)
        val m25 = m60.copy(modeId = 2, refreshRateHz = 25f)
        val m50 = m60.copy(modeId = 3, refreshRateHz = 50f)
        assertEquals(m50, FrameRateMatcher.selectBestDisplayMode(25f, m60, listOf(m60, m25, m50)))
        val m30 = m60.copy(modeId = 4, refreshRateHz = 30f)
        assertEquals(m60, FrameRateMatcher.selectBestDisplayMode(30f, m50, listOf(m50, m30, m60)))
    }
}
