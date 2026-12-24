package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage4Batch3PollingAndPrefsSyncTest {

    @Test
    fun inferredFpsPollingSkipsHiddenBannerAndKnownFormatFps() {
        // Hidden banner -> never polls
        assertFalse(PlayerPollingPolicy.shouldPollInferredFps(infoCardVisible = false, formatFps = -1f))
        assertFalse(PlayerPollingPolicy.shouldPollInferredFps(infoCardVisible = false, formatFps = 25f))

        // Visible banner with valid format FPS -> already resolved from Format, 0 polling needed
        assertFalse(PlayerPollingPolicy.shouldPollInferredFps(infoCardVisible = true, formatFps = 25f))
        assertFalse(PlayerPollingPolicy.shouldPollInferredFps(infoCardVisible = true, formatFps = 59.94f))

        // Visible banner with missing/invalid format FPS -> polls fast until locked, then slows down
        assertTrue(PlayerPollingPolicy.shouldPollInferredFps(infoCardVisible = true, formatFps = -1f))
        assertTrue(PlayerPollingPolicy.shouldPollInferredFps(infoCardVisible = true, formatFps = 0f))
        assertTrue(PlayerPollingPolicy.shouldPollInferredFps(infoCardVisible = true, formatFps = Float.NaN))

        assertEquals(PlayerPollingPolicy.FPS_POLL_FAST_MS, PlayerPollingPolicy.fpsPollIntervalMs(null))
        assertEquals(PlayerPollingPolicy.FPS_POLL_FAST_MS, PlayerPollingPolicy.fpsPollIntervalMs(0f))
        assertEquals(PlayerPollingPolicy.FPS_POLL_STEADY_MS, PlayerPollingPolicy.fpsPollIntervalMs(25f))
    }

    @Test
    fun catchupPositionPollingOnlyRunsWhenCatchupOverlayIsVisible() {
        // Live playback -> never polls
        assertFalse(PlayerPollingPolicy.shouldPollCatchupPosition(false, infoCardVisible = true, seekOverlayVisible = true))
        // Full-screen catchup/timeshift with overlays hidden -> 0 periodic 500ms wakeups
        assertFalse(PlayerPollingPolicy.shouldPollCatchupPosition(true, infoCardVisible = false, seekOverlayVisible = false))
        // Catchup with InfoCard or SeekOverlay visible -> active 500ms updates
        assertTrue(PlayerPollingPolicy.shouldPollCatchupPosition(true, infoCardVisible = true, seekOverlayVisible = false))
        assertTrue(PlayerPollingPolicy.shouldPollCatchupPosition(true, infoCardVisible = false, seekOverlayVisible = true))
        assertTrue(PlayerPollingPolicy.shouldPollCatchupPosition(true, infoCardVisible = true, seekOverlayVisible = true))
    }
}
