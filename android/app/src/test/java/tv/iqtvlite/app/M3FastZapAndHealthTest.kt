package tv.iqtvlite.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import java.net.InetAddress

class M3FastZapAndHealthTest {

    @Before
    fun setUp() {
        StreamSourceRacer.clearForTest()
        SourceLatencyProber.clearCacheForTest()
        NetUtil.clearSystemDnsCache()
        ZapPreconnect.clearCooldownsForTest()
    }

    @After
    fun tearDown() {
        StreamSourceRacer.clearForTest()
        SourceLatencyProber.clearCacheForTest()
        NetUtil.clearSystemDnsCache()
        ZapPreconnect.clearCooldownsForTest()
    }

    @Test
    fun originRootUrl_stripsStreamPathAndTokensSafely() {
        assertEquals("https://cdn.example.com/", ZapPreconnect.originRootUrl("https://cdn.example.com/live/cctv1.m3u8?token=secret"))
        assertEquals("https://cdn.example.com:8443/", ZapPreconnect.originRootUrl("https://cdn.example.com:8443/live/ch1.ts|User-Agent=VLC"))
        assertEquals("http://192.168.2.1:4022/", ZapPreconnect.originRootUrl("http://192.168.2.1:4022/rtp/239.0.0.1:5000"))
        assertEquals("http://cdn.example.com/", ZapPreconnect.originRootUrl("http://cdn.example.com:80/stream.flv"))
        assertNull(ZapPreconnect.originRootUrl("rtp://239.0.0.1:5000"))
        assertNull(ZapPreconnect.originRootUrl("rtsp://10.0.0.1:554/live"))
        assertNull(ZapPreconnect.originRootUrl("   "))
    }

    @Test
    fun resolveSystemCached_cachesWithinTtlAndEvictsOnFailure() {
        var calls = 0
        val fakeAddr = listOf(InetAddress.getByAddress("iptv.example.com", byteArrayOf(10, 0, 0, 1)))
        val r1 = NetUtil.resolveSystemCached("iptv.example.com", nowMs = 1_000L) { calls++; fakeAddr }
        val r2 = NetUtil.resolveSystemCached("iptv.example.com", nowMs = 30_000L) { calls++; fakeAddr }
        assertEquals(1, calls)
        assertEquals(r1, r2)

        // Evict on connect failure forces immediate fresh lookup
        NetUtil.evictSystemDnsHost("iptv.example.com")
        NetUtil.resolveSystemCached("iptv.example.com", nowMs = 31_000L) { calls++; fakeAddr }
        assertEquals(2, calls)

        // After 90s TTL expires, re-queries
        NetUtil.resolveSystemCached("iptv.example.com", nowMs = 130_000L) { calls++; fakeAddr }
        assertEquals(3, calls)
    }

    @Test
    fun pickFastVariantAndFailover_prefersHealthyThenLowestLatencySkippingCooldown() {
        val e0 = StreamEndpoint("http://a.example/1.m3u8", emptyMap())
        val e1 = StreamEndpoint("http://b.example/1.m3u8", emptyMap())
        val e2 = StreamEndpoint("http://c.example/1.m3u8", emptyMap())
        val variants = listOf(e0, e1, e2)
        val now = 10_000_000L

        // e1 is cooling down; e2 has lower probed latency than e0 -> pick e2
        StreamSourceRacer.recordFailure(e1, nowMs = now)
        SourceLatencyProber.recordObservedLatency(e0, 280, nowMs = now)
        SourceLatencyProber.recordObservedLatency(e2, 45, nowMs = now)
        assertEquals(2, StreamSourceRacer.pickFastVariantIndex(variants, defaultIndex = 0, nowMs = now))

        // Failover from e0 with untried [1, 2] skips cooling e1 and picks e2 directly
        assertEquals(2, StreamSourceRacer.pickBestFailoverIndex(variants, listOf(1, 2), nowMs = now))

        // LiveSourcePolicy.Attempts.onFailure honors rankUntried to jump over cooling e1 -> e2
        val ch0 = Channel("CCTV-1", e0.url)
        val ch1 = Channel("CCTV-1", e1.url)
        val ch2 = Channel("CCTV-1", e2.url)
        val group = ChannelGroup(
            key = "g1",
            displayTitle = "CCTV-1",
            logoUrl = null,
            group = "央视",
            variants = listOf(ChannelVariant(ch0, "源 1"), ChannelVariant(ch1, "源 2"), ChannelVariant(ch2, "源 3")),
            defaultVariantIndex = 0,
        )
        val attempts = LiveSourcePolicy.Attempts()
        val rec = attempts.onFailure(group, LiveSourcePolicy.line(ch0), "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED") { _, untried ->
            StreamSourceRacer.pickBestFailoverIndex(variants, untried, nowMs = now)
        }
        assertEquals(LiveSourcePolicy.Recovery.Switch(0, 2), rec)
    }
}
