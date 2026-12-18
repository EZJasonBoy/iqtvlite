package com.cjlhll.iptv

import org.junit.Assert.*
import org.junit.Test

class PlaylistRegressionTest {
    private val a = Channel("北京卫视", "http://shared", id = 65, userAgent = "a")
    private val b = Channel("湖南卫视", a.url, id = 66, userAgent = "b")
    private val c = Channel("新闻", "http://news", id = 67)
    private fun groups(vararg rows: Channel) =
        ChannelGrouper.group(rows.mapIndexed { i, ch -> ch.copy(entryIndex = i) })

    @Test fun sameUrlNumberAndQueryStayInDialOrder() {
        val list = groups(a, b, c)
        val index = ChannelSearchEngine.Index(list)
        assertEquals(1, index.search("bjws").single().channelNumber)
        assertEquals(2, index.search("hnws").single().channelNumber)
        assertEquals(listOf(1, 2), index.search("卫视").map { it.channelNumber })
        assertEquals(0, index.search("1").first().groupIndex)
        assertEquals(1, ChannelSearchEngine.row(0, list.first()).channelNumber)
        assertEquals(1 to 0, ChannelGrouper.findBestGroupVariant(list, a.url, b.title))
    }

    @Test fun recentEntriesAndPipSurviveInsertAndReorderButNeverBorrowAnotherStation() {
        val original = groups(a, b)
        val recent = RecentChannels.push(emptyList(), original[0], 1, 0)
        val saved = RecentChannels.decode(RecentChannels.encode(recent))
        val updated = groups(b, c, a)
        assertEquals(2, RecentChannels.resolvedDistinct(saved, updated).single().groupIndex)
        assertEquals(2 to 0, ChannelGrouper.positionOfLine(updated, a))
        assertNull(ChannelGrouper.positionOfLine(groups(b, c), a))
        assertTrue(RecentChannels.resolveOne(saved, groups(b, c)).isEmpty())
        assertTrue(RecentChannels.resolveOne(saved, groups(a.copy(id = 101))).isEmpty())
        val old = saved.map { it.copy(groupKey = "entry:0") }
        assertEquals(2, RecentChannels.resolveOne(old, updated).single().groupIndex)
        assertTrue(RecentChannels.resolveOne(old, groups(b, c)).isEmpty())
    }

    @Test fun lineIdentityUsesEffectiveHeadersAndHonorsCooldown() {
        val defaults = StreamDefaults("source-agent", mapOf("X-Source" to "local"))
        val urls = listOf(defaults.resolve(a), defaults.resolve(b))
        assertNotEquals(urls[0], urls[1])
        assertEquals("source-agent", defaults.resolve(c).requestBuilder().build().header("User-Agent"))
        assertEquals("a", urls[0].requestBuilder().build().header("User-Agent"))
        assertEquals("local", urls[1].requestBuilder().build().header("X-Source"))
        StreamSourceRacer.clearForTest()
        StreamSourceRacer.recordFailure(urls[0], nowMs = 1000L)
        assertFalse(StreamSourceRacer.isCoolingDown(urls[1], 2000L))
        assertEquals(1, StreamSourceRacer.immediateIndex(urls, 0, 0, 2000L))
        assertEquals(0, StreamSourceRacer.immediateIndex(urls, 0, 0, 40000L))
        StreamSourceRacer.clearForTest()
    }

    @Test fun oldAndSecondarySocketsCannotOverwriteMainLoss() {
        val old = RtpDiagnostics.beginMain()
        val pip = RtpDiagnostics.Session()
        val main = RtpDiagnostics.beginMain()
        main.record("rtp://main", 200, 150, 75, 0)
        pip.record("rtp://pip", 100, 0, 0, 0)
        old.record("rtp://old", 100, 0, 0, 0)
        assertEquals(75, RtpDiagnostics.currentLossPercent())
        assertEquals("rtp://main", RtpDiagnostics.snapshot().uri)
        assertEquals("rtp://pip", pip.snapshot().uri)
        RtpDiagnostics.beginMain()
    }

    @Test fun catchupRequiresSupportedModeTemplateAndTimeWindow() {
        val ch = a.copy(catchupMode = "append", catchupSource = "?utc={begin_ts}", catchupDays = 1)
        val now = 172_800_000L
        assertTrue(CatchupHelper.available(ch, now - 86_400_000L, now, now))
        assertFalse(CatchupHelper.available(ch, now - 86_400_001L, now, now))
        assertFalse(CatchupHelper.available(ch, now - 2, now + 1, now))
        assertFalse(CatchupHelper.available(ch.copy(catchupMode = "unsupported"), now - 2, now, now))
        assertFalse(CatchupHelper.available(ch.copy(catchupMode = "disabled"), now - 2, now, now))
        assertTrue(CatchupHelper.available(ch.copy(catchupMode = "shift"), now - 2, now, now))
        assertFalse(CatchupHelper.available(ch.copy(catchupSource = ""), now - 2, now, now))
    }
}
