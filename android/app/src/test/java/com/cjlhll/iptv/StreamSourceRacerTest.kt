package com.cjlhll.iptv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StreamSourceRacerTest {
    @Before
    fun setUp() {
        StreamSourceRacer.clearForTest()
    }

    private fun variant(url: String) = StreamEndpoint(url, emptyMap())

    @Test
    fun picksFastestRecentHealthyVariantAndSkipsCoolingDown() {
        val variants = listOf(
            variant("http://dead.example.com/1.m3u8"),
            variant("http://slow.example.com/2.m3u8"),
            variant("http://fast.example.com/3.m3u8"),
        )
        val t0 = 1_000_000L
        StreamSourceRacer.recordFailure(variants[0], nowMs = t0)
        StreamSourceRacer.recordSuccess(variants[1], ttffMs = 1200L, nowMs = t0)
        StreamSourceRacer.recordSuccess(variants[2], ttffMs = 320L, nowMs = t0)

        assertTrue(StreamSourceRacer.isCoolingDown(variants[0], nowMs = t0 + 5_000L))
        assertFalse(StreamSourceRacer.isCoolingDown(variants[0], nowMs = t0 + 31_000L))
        assertTrue(StreamSourceRacer.hasRecentHealthy(variants, nowMs = t0 + 5_000L))
        assertEquals(2, StreamSourceRacer.pickFastVariantIndex(variants, defaultIndex = 0, nowMs = t0 + 5_000L))
    }

    @Test
    fun selectsUpToThreeDistinctNonCoolingHostsForRacing() {
        val variants = listOf(
            variant("http://h1.example.com/a.m3u8"),
            variant("http://h1.example.com/b.m3u8"),
            variant("http://h2.example.com/c.m3u8"),
            variant("http://h3.example.com/d.m3u8"),
            variant("http://h4.example.com/e.m3u8"),
        )
        val t0 = 2_000_000L
        StreamSourceRacer.recordFailure(variants[2], nowMs = t0)

        val candidates = StreamSourceRacer.selectRaceCandidates(variants, nowMs = t0 + 1_000L)
        assertEquals(listOf(0, 3, 4), candidates)
    }
}
