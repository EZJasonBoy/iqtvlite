package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage4PlaybackHardeningTest {

    @Test
    fun rtspElementaryCacheExpiresEntriesAfterTtl() {
        val ep = StreamEndpoint("rtsp://10.0.0.5/live/ch1", emptyMap())
        StreamPlayback.clearRtspElementaryUri(ep)
        try {
            StreamPlayback.rememberRtspElementaryUri(ep, "rtsp://10.0.0.6/live/ch1?token=t1", nowMs = 10_000L)
            assertEquals("rtsp://10.0.0.6/live/ch1?token=t1", StreamPlayback.cachedRtspElementaryUri(ep, nowMs = 10_000L + 60_000L))
            // After 5 minutes TTL expires so stale 302 tokens are re-resolved cleanly.
            assertNull(StreamPlayback.cachedRtspElementaryUri(ep, nowMs = 10_000L + 5 * 60_000L + 1L))
        } finally {
            StreamPlayback.clearRtspElementaryUri(ep)
        }
    }

    @Test
    fun sourcePlaylistCacheTrimToActiveRetainsOnlyActiveSource() {
        SourcePlaylistCache.clear()
        try {
            val fakeGroup = ChannelGroup(
                key = "cctv1",
                displayTitle = "CCTV-1",
                logoUrl = null,
                group = "央视",
                variants = listOf(
                    ChannelVariant(
                        channel = Channel(title = "CCTV-1", url = "http://127.0.0.1/1.ts", group = "央视", id = 1L),
                        qualityLabel = "HD",
                    ),
                ),
                defaultVariantIndex = 0,
            )
            SourcePlaylistCache.putForTest("https://iptv.laobaitv.net", listOf(fakeGroup))
            SourcePlaylistCache.putForTest("https://lbzs.laobaitv.net", listOf(fakeGroup))
            SourcePlaylistCache.putForTest("https://iptv.laobaitv.net?mc=1", listOf(fakeGroup))
            assertEquals(3, SourcePlaylistCache.sizeForTest())

            SourcePlaylistCache.trimToActive("https://lbzs.laobaitv.net")
            assertEquals(1, SourcePlaylistCache.sizeForTest())
            assertTrue(SourcePlaylistCache.containsForTest("https://lbzs.laobaitv.net"))

            SourcePlaylistCache.trimToActive("")
            assertEquals(0, SourcePlaylistCache.sizeForTest())
        } finally {
            SourcePlaylistCache.clear()
        }
    }
}
