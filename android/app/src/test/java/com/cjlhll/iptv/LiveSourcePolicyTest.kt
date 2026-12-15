package com.cjlhll.iptv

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
    fun staleWindowGetsOneFreshLivePositionBeforeOrdinaryRecovery() {
        val a = Channel("News", "https://example.test/live.m3u8")
        val owner = PlaybackIntent()
        val code = "ERROR_CODE_BEHIND_LIVE_WINDOW"
        fun fail() = owner.liveAttempts.onFailure(group(a), LiveSourcePolicy.line(a), code)
        assertEquals(LiveSourcePolicy.Recovery.LiveEdge, fail())
        owner.prepared(MediaPlaybackRequest(a), "new-window")
        assertEquals(LiveSourcePolicy.Recovery.Refresh, fail())
        assertEquals(LiveSourcePolicy.Recovery.Stop, fail())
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
}
