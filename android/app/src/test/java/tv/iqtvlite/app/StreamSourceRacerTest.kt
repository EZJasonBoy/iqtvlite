package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy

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

    @Test fun invalidCandidateCannotCancelWorkingLine() = runBlocking {
        MockWebServer().use { server ->
            server.enqueue(MockResponse().setResponseCode(206))
            val candidates = listOf(variant("http://:123"), variant(server.url("/live").toString()))
            assertEquals(1, StreamSourceRacer.raceBestVariantIndex(candidates, 0))
            assertTrue(StreamSourceRacer.isCoolingDown(candidates[0]))
            assertFalse(StreamSourceRacer.isCoolingDown(candidates[1]))
        }
    }

    @Test fun cancellingOutstandingCallsDoesNotCoolDownEitherLine() = runBlocking {
        MockWebServer().use { server ->
            repeat(2) { server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE)) }
            val url = server.url("/live")
            val candidates = listOf("127.0.0.1", "localhost").map {
                variant(url.newBuilder().host(it).build().toString())
            }
            val race = launch { StreamSourceRacer.raceBestVariantIndex(candidates, 0) }
            withContext(Dispatchers.IO) {
                repeat(2) { checkNotNull(server.takeRequest(2, TimeUnit.SECONDS)) }
            }
            withTimeout(1000) { race.cancelAndJoin() }
            assertTrue(candidates.none { StreamSourceRacer.isCoolingDown(it) })
        }
    }

    @Test fun treatsHttp416RangeNotSatisfiableAsReachableWithoutCoolingDown() = runBlocking {
        assertTrue(StreamSourceRacer.isProbeReachableCode(200))
        assertTrue(StreamSourceRacer.isProbeReachableCode(206))
        assertTrue(StreamSourceRacer.isProbeReachableCode(416))
        assertFalse(StreamSourceRacer.isProbeReachableCode(403))
        assertFalse(StreamSourceRacer.isProbeReachableCode(404))
        assertFalse(StreamSourceRacer.isProbeReachableCode(503))

        MockWebServer().use { badServer ->
            MockWebServer().use { nonRangeLiveServer ->
                badServer.enqueue(MockResponse().setResponseCode(503))
                nonRangeLiveServer.enqueue(MockResponse().setResponseCode(416))
                val candidates = listOf(
                    variant(badServer.url("/dead").newBuilder().host("127.0.0.1").build().toString()),
                    variant(nonRangeLiveServer.url("/live.ts").newBuilder().host("localhost").build().toString()),
                )
                assertEquals(1, StreamSourceRacer.raceBestVariantIndex(candidates, 0))
                assertFalse(StreamSourceRacer.isCoolingDown(candidates[1]))
            }
        }
    }
}
