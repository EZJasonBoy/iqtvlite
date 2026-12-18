package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveSourcePolicyTest {
    private fun group(vararg channels: Channel) = ChannelGroup(
        key = "news",
        displayTitle = "News",
        logoUrl = null,
        group = null,
        variants = channels.mapIndexed { index, channel -> ChannelVariant(channel, "Line ${index + 1}") },
        defaultVariantIndex = 0,
    )

    @Test
    fun exhaustsAllDistinctLinesEvenBeyondFiveAndWraps() {
        val channels = List(7) { Channel("News", "https://example.test/$it") }
        val group = group(*channels.toTypedArray(), channels[5].copy(id = 42))
        val tried = mutableSetOf(LiveSourcePolicy.line(channels[4]))
        var index = 4
        for (expected in listOf(5, 6, 0, 1, 2, 3)) {
            index = LiveSourcePolicy.nextIndex(group, index, tried) ?: error("Missing backup line")
            assertEquals(expected, index)
            tried.add(LiveSourcePolicy.line(channels[index]))
        }
        assertNull(LiveSourcePolicy.nextIndex(group, index, tried))
    }

    @Test
    fun rememberedLineSurvivesReorderingAndDistinguishesRequestsAtTheSameUrl() {
        val first = Channel("News", "https://example.test/live", userAgent = "first")
        val working = first.copy(userAgent = "second", customHeaders = linkedMapOf("A" to "1", "B" to "2"))
        val reloaded = working.copy(id = 42, customHeaders = linkedMapOf("B" to "2", "A" to "1"))
        val fingerprint = LiveSourcePolicy.line(working).fingerprint()
        assertEquals(1, LiveSourcePolicy.preferredIndex(group(first, working), fingerprint))
        assertEquals(0, LiveSourcePolicy.preferredIndex(group(reloaded, first), fingerprint))
        assertNull(LiveSourcePolicy.preferredIndex(group(first, first.copy(userAgent = "third")), fingerprint))
    }

    @Test
    fun retriesAndRebuildsKeepOneBudgetUntilTheNextSelection() {
        val a = Channel("News", "https://example.test/a")
        val b = a.copy(url = "https://example.test/b")
        val owner = PlaybackIntent()
        val line = LiveSourcePolicy.line(a)
        owner.beginSelection()
        assertEquals(LiveSourcePolicy.Recovery.Switch(0, 1), owner.liveAttempts.onFailure(group(a, b), line, "FIRST_FRAME_TIMEOUT"))
        owner.prepared(MediaPlaybackRequest(b), "b")
        assertEquals(LiveSourcePolicy.Recovery.Stop, owner.liveAttempts.onFailure(group(b, a), LiveSourcePolicy.line(b), "HTTP"))
        owner.beginSelection()
        assertEquals(LiveSourcePolicy.Recovery.Refresh, owner.liveAttempts.onFailure(group(a), line, "HTTP"))
        owner.prepared(MediaPlaybackRequest(a), "retry")
        assertEquals(LiveSourcePolicy.Recovery.Stop, owner.liveAttempts.onFailure(group(a), line, "HTTP"))
        owner.beginSelection()
        assertEquals(LiveSourcePolicy.Recovery.Stop, owner.liveAttempts.onFailure(null, line, "FIRST_FRAME_TIMEOUT"))
    }

    @Test
    fun staleWindowGetsBoundedLiveEdgeRetriesBeforeOrdinaryRecovery() {
        val a = Channel("News", "https://example.test/live.m3u8")
        val owner = PlaybackIntent()
        val code = "ERROR_CODE_BEHIND_LIVE_WINDOW"
        fun fail() = owner.liveAttempts.onFailure(group(a), LiveSourcePolicy.line(a), code)
        assertEquals(LiveSourcePolicy.Recovery.LiveEdge, fail())
        assertEquals(0L, owner.liveAttempts.liveEdgeBackoffMs())
        owner.prepared(MediaPlaybackRequest(a), "new-window-1")
        assertEquals(LiveSourcePolicy.Recovery.LiveEdge, fail())
        assertEquals(400L, owner.liveAttempts.liveEdgeBackoffMs())
        owner.prepared(MediaPlaybackRequest(a), "new-window-2")
        assertEquals(LiveSourcePolicy.Recovery.LiveEdge, fail())
        assertEquals(1_000L, owner.liveAttempts.liveEdgeBackoffMs())
        owner.prepared(MediaPlaybackRequest(a), "new-window-3")
        assertEquals(LiveSourcePolicy.Recovery.Refresh, fail())
        assertEquals(LiveSourcePolicy.Recovery.Stop, fail())
        // Sustained healthy playback resets the live-edge budget so long sessions never die from repeated jumps.
        owner.liveAttempts.onSustainedPlayback()
        assertEquals(LiveSourcePolicy.Recovery.LiveEdge, fail())
        assertEquals(0L, owner.liveAttempts.liveEdgeBackoffMs())
        owner.beginSelection()
        assertEquals(LiveSourcePolicy.Recovery.LiveEdge, fail())
    }

    @Test
    fun earlyLossCheckRequiresAUsableSampleFromTheActiveRtpLine() {
        val url = "rtp://239.3.1.249:8001"
        val sample = RtpDiagnostics.Snapshot(uri = url, receivedPackets = 256, lostPackets = 131, lossPercent = 33)
        assertTrue(LiveSourcePolicy.hasSevereLoss(sample, url))
        assertFalse(LiveSourcePolicy.hasSevereLoss(sample, "rtp://239.3.1.250:8001"))
        assertFalse(LiveSourcePolicy.hasSevereLoss(sample.copy(receivedPackets = 16), url))
        assertFalse(LiveSourcePolicy.hasSevereLoss(sample.copy(lossPercent = 8), url))
    }

    @Test fun decoderLimitSwitchesToBackupWithoutRefreshingAnUnsupportedSingleLine() {
        val first = Channel("News", "https://example.test/4k")
        val second = Channel("News", "https://example.test/hd")
        val line = LiveSourcePolicy.line(first)
        val code = "VIDEO_EXCEEDS_CAPABILITIES"
        assertEquals(LiveSourcePolicy.Recovery.Stop, LiveSourcePolicy.Attempts().onFailure(group(first), line, code))
        assertEquals(LiveSourcePolicy.Recovery.Switch(0, 1),
            LiveSourcePolicy.Attempts().onFailure(group(first, second), line, code))
    }

    @Test fun newSelectionInvalidatesRebuildWhileCandidateRaceIsRunning() {
        val intent = PlaybackIntent()
        val a = intent.prepared(MediaPlaybackRequest(Channel("A", "https://example.test/a")), "a")
        intent.rebuildLadder.advance("a")
        val b = intent.beginSelection()
        assertFalse(intent.isCurrent(a))
        assertTrue(intent.matches(b))
        assertEquals(ZapRebuildPolicy.Stage.NORMAL, intent.rebuildLadder.stageFor("a"))
    }

    @Test fun sustainedPlaybackResetsRecoveryBudgetForRecurringExpiringTokens() {
        val a = Channel("CCTV-1", "https://example.test/live.m3u8?auth_key=1")
        val line = LiveSourcePolicy.line(a)
        val attempts = LiveSourcePolicy.Attempts()
        // First 403 skips transient reload and refreshes tokens immediately
        assertEquals(LiveSourcePolicy.Recovery.Refresh, attempts.onFailure(group(a), line, "ERROR_CODE_IO_BAD_HTTP_STATUS", 403))
        // Immediate second 403 without sustained playback stops
        assertEquals(LiveSourcePolicy.Recovery.Stop, attempts.onFailure(group(a), line, "ERROR_CODE_IO_BAD_HTTP_STATUS", 403))
        // After sustained healthy playback, budget resets so the next rolling token expiry recovers cleanly
        attempts.onSustainedPlayback()
        assertEquals(LiveSourcePolicy.Recovery.Refresh, attempts.onFailure(group(a), line, "ERROR_CODE_IO_BAD_HTTP_STATUS", 403))
    }

    @Test fun transientMidPlaybackErrorReloadsBeforeFullPlaylistRefresh() {
        val a = Channel("Movie", "https://example.test/live.flv")
        val line = LiveSourcePolicy.line(a)
        val attempts = LiveSourcePolicy.Attempts()
        assertEquals(LiveSourcePolicy.Recovery.Reload, attempts.onFailure(group(a), line, "LIVE_STREAM_ENDED"))
        assertEquals(LiveSourcePolicy.Recovery.Refresh, attempts.onFailure(group(a), line, "LIVE_STREAM_ENDED"))
        assertEquals(LiveSourcePolicy.Recovery.Stop, attempts.onFailure(group(a), line, "LIVE_STREAM_ENDED"))
    }

    @Test fun multiLineChannelRefreshesPlaylistAfterAllLinesFailWithAuthExpiry() {
        val a = Channel("CCTV-1", "https://example.test/a?auth_key=old")
        val b = a.copy(url = "https://example.test/b?auth_key=old")
        val g = group(a, b)
        val attempts = LiveSourcePolicy.Attempts()
        assertEquals(LiveSourcePolicy.Recovery.Switch(0, 1), attempts.onFailure(g, LiveSourcePolicy.line(a), "ERROR_CODE_IO_BAD_HTTP_STATUS", 403))
        assertEquals(LiveSourcePolicy.Recovery.Refresh, attempts.onFailure(g, LiveSourcePolicy.line(b), "ERROR_CODE_IO_BAD_HTTP_STATUS", 403))
    }

    @Test fun liveLoadErrorPolicyFailsFastOnTerminalHttpCodesAndRetriesTransient() {
        for (code in listOf(401, 403, 404, 410, 605)) {
            assertTrue("HTTP $code should fail fast", StreamPlayback.LiveLoadErrorHandlingPolicy.isTerminalHttpStatus(code))
        }
        for (code in listOf(408, 429, 500, 502, 503, 504)) {
            assertFalse("HTTP $code should allow retry backoff", StreamPlayback.LiveLoadErrorHandlingPolicy.isTerminalHttpStatus(code))
        }
    }

    @Test fun redirected403RetryAppliesOnlyToCrossHostRedirects() {
        val originReq = okhttp3.Request.Builder().url("https://redirector.example.test/live/1").build()
        val edgeReq = okhttp3.Request.Builder().url("https://edge.cdn.example.test/src/test.flv").build()
        val prior302 = okhttp3.Response.Builder()
            .request(originReq)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(302)
            .message("Found")
            .build()
        val crossHost403 = okhttp3.Response.Builder()
            .request(edgeReq)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(403)
            .message("Forbidden")
            .priorResponse(prior302)
            .build()
        val direct403 = okhttp3.Response.Builder()
            .request(originReq)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(403)
            .message("Forbidden")
            .build()
        val sameHostRedirect403 = okhttp3.Response.Builder()
            .request(originReq)
            .protocol(okhttp3.Protocol.HTTP_1_1)
            .code(403)
            .message("Forbidden")
            .priorResponse(prior302)
            .build()

        assertTrue(StreamPlayback.shouldRetryRedirected403(originReq.url.host, crossHost403))
        assertFalse(StreamPlayback.shouldRetryRedirected403(originReq.url.host, direct403))
        assertFalse(StreamPlayback.shouldRetryRedirected403(originReq.url.host, sameHostRedirect403))
    }

    @Test fun hasUntriedAlternateTurnsFalseOnLastRemainingLine() {
        val a = Channel("CCTV-1", "https://example.test/a")
        val b = a.copy(url = "https://example.test/b")
        val g = group(a, b)
        val attempts = LiveSourcePolicy.Attempts()
        assertTrue(attempts.hasUntriedAlternate(g, LiveSourcePolicy.line(a)))
        assertEquals(LiveSourcePolicy.Recovery.Switch(0, 1), attempts.onFailure(g, LiveSourcePolicy.line(a), "TIMEOUT"))
        assertFalse("Last remaining variant must not report untried alternates", attempts.hasUntriedAlternate(g, LiveSourcePolicy.line(b)))
        attempts.onSustainedPlayback()
        assertTrue("Sustained playback resets tried set", attempts.hasUntriedAlternate(g, LiveSourcePolicy.line(b)))
    }
}
