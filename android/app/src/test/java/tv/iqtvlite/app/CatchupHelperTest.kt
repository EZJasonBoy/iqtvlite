package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.ZoneId

class CatchupHelperTest {

    @Test
    fun buildsRtspDefaultCatchupUrlFromIssue3Example() {
        val ch = Channel(
            title = "CCTV-1 综合",
            url = "http://192.168.2.1:9527/rtp/233.50.201.118:5140",
            catchupMode = "default",
            catchupSource = "rtsp://115.233.40.137/TVOD/88888913/224/3221228078/10000100000000060000000002460690_0.smil?playseek=\${(b)yyyyMMddHHmmss}-\${(e)yyyyMMddHHmmss}",
        )
        assertTrue(CatchupHelper.supportsCatchup(ch))
        val start = Instant.parse("2026-12-15T12:00:00Z") // 20:00 CST
        val stop = Instant.parse("2026-12-15T13:00:00Z")  // 21:00 CST
        val url = CatchupHelper.buildCatchupUrl(ch.url, ch.catchupMode, ch.catchupSource, start, stop)
        assertEquals(
            "rtsp://115.233.40.137/TVOD/88888913/224/3221228078/10000100000000060000000002460690_0.smil?playseek=20261215200000-20261215210000",
            url,
        )
    }

    @Test
    fun supportsGenericJavaAndKodiAndShiftAndImplicitTemplates() {
        val start = Instant.parse("2026-12-15T04:30:00Z") // 12:30 CST
        val stop = Instant.parse("2026-12-15T05:30:00Z")  // 13:30 CST
        val now = Instant.parse("2026-12-15T06:00:00Z")

        // Implicit mode inferred from full rtsp:// catchup-source
        assertEquals(
            "rtsp://host/tvod?b=2026-12-15T04:30:00&e=2026-12-15T05:30:00",
            CatchupHelper.buildCatchupUrl(
                "http://live/1",
                modeRaw = null,
                sourceTemplate = "rtsp://host/tvod?b=\${(b)yyyy-MM-dd'T'HH:mm:ss|UTC}&e=\${(e)yyyy-MM-dd'T'HH:mm:ss:utc}",
                start = start,
                stop = stop,
                now = now,
            ),
        )

        // Shift mode without catchup-source
        val shiftCh = Channel("CCTV1", "http://host/live.m3u8?token=1", catchupMode = "shift")
        assertTrue(CatchupHelper.supportsCatchup(shiftCh))
        assertEquals(
            "http://host/live.m3u8?token=1&utc=${start.epochSecond}&lutc=${now.epochSecond}",
            CatchupHelper.buildCatchupUrl(shiftCh.url, shiftCh.catchupMode, null, start, stop, now),
        )

        // Kodi format spec + duration:60
        assertEquals(
            "http://host/live.m3u8?start=202612150430&dur=60",
            CatchupHelper.buildCatchupUrl(
                "http://host/live.m3u8",
                modeRaw = "append",
                sourceTemplate = "?start={utc:YmdHM}&dur={duration:60}",
                start = start,
                stop = stop,
                now = now,
            ),
        )
    }

    @Test
    fun generatesHourlyFallbackProgramsForCatchupChannelWithoutEpg() {
        val ch = Channel(
            title = "CCTV-1",
            url = "http://live/1",
            catchupMode = "default",
            catchupSource = "rtsp://host/tvod?playseek=\${(b)yyyyMMddHHmmss}-\${(e)yyyyMMddHHmmss}",
            catchupDays = 3,
        )
        val zone = ZoneId.of("Asia/Shanghai")
        val nowMs = Instant.parse("2026-12-16T09:30:00Z").toEpochMilli() // 17:30 CST
        val progs = CatchupHelper.generateHourlyFallbackPrograms(ch, nowMs, zone, AppLang.ZH)
        assertEquals(3 * 24, progs.size)
        assertEquals(CatchupHelper.FALLBACK_HOURLY_CHANNEL_ID, progs.first().channelId)
        assertTrue(progs.all { it.title == "精彩节目" && !it.title.contains("回看") })
        val enProgs = CatchupHelper.generateHourlyFallbackPrograms(ch, nowMs, zone, AppLang.EN)
        assertTrue(enProgs.all { it.title == "Featured Program" && !it.title.contains("Archive") })
        // Past hours should be catchup-available, future hours must not
        val pastCount = progs.count { CatchupHelper.available(ch, it.startMillis, it.endMillis, nowMs) }
        assertTrue("Expected > 48 past catchup slots, got $pastCount", pastCount >= 48)
        assertTrue(progs.filter { it.startMillis > nowMs }.none { CatchupHelper.available(ch, it.startMillis, it.endMillis, nowMs) })

        // Channel without catchup gets empty list
        val liveOnly = Channel("LiveOnly", "http://live/2")
        assertTrue(CatchupHelper.generateHourlyFallbackPrograms(liveOnly, nowMs, zone).isEmpty())
    }

    @Test
    fun buildsTimeshiftRequestClampedToWindow() {
        val ch = Channel(
            title = "CCTV-1",
            url = "http://live/1",
            catchupMode = "default",
            catchupSource = "rtsp://host/tvod?playseek=\${(b)yyyyMMddHHmmss}-\${(e)yyyyMMddHHmmss}",
            catchupDays = 3,
        )
        val nowMs = Instant.parse("2026-12-16T09:30:00Z").toEpochMilli()
        val req = CatchupHelper.buildTimeshiftRequest(ch, nowMs - 120_000L, nowMs)
        assertNotNull(req)
        assertTrue(req!!.isTimeshift)
        assertEquals(nowMs - 120_000L, req.streamStartMillis)
        assertEquals(nowMs, req.endMillis)
        assertTrue(req.catchupUrl.startsWith("rtsp://host/tvod?playseek="))

        assertNull(CatchupHelper.buildTimeshiftRequest(Channel("LiveOnly", "http://live/2"), nowMs - 60_000L, nowMs))
    }

    @Test
    fun formatsIso8601LiteralsInKodiCatchupSpec() {
        val start = Instant.parse("2026-12-16T08:05:09Z")
        val stop = Instant.parse("2026-12-16T09:00:00Z")
        val url = CatchupHelper.buildCatchupUrl(
            liveUrl = "https://example.test/live.m3u8",
            modeRaw = "default",
            sourceTemplate = "https://example.test/catchup?start={utc:Y-m-dTH:M:SZ}&end={utcend:%Y-%m-%dT%H:%M:%SZ}",
            start = start,
            stop = stop,
            now = stop.plusSeconds(60),
        )
        assertEquals(
            "https://example.test/catchup?start=2026-12-16T08:05:09Z&end=2026-12-16T09:00:00Z",
            url,
        )
    }

    @Test
    fun flussonicUrlDoesNotCorruptDomainsContainingMpegts() {
        val start = Instant.ofEpochSecond(1_700_000_000L)
        val stop = Instant.ofEpochSecond(1_700_003_600L)
        assertEquals(
            "http://mpegts.cdn.example/live/ch1/timeshift_abs-1700000000.m3u8?token=abc",
            CatchupHelper.buildCatchupUrl(
                liveUrl = "http://mpegts.cdn.example/live/ch1/index.m3u8?token=abc",
                modeRaw = "flussonic",
                sourceTemplate = null,
                start = start,
                stop = stop,
            ),
        )
        assertEquals(
            "http://cdn.example/live/ch1/timeshift_abs-1700000000.ts?token=abc",
            CatchupHelper.buildCatchupUrl(
                liveUrl = "http://cdn.example/live/ch1/mpegts?token=abc",
                modeRaw = "flussonic",
                sourceTemplate = null,
                start = start,
                stop = stop,
            ),
        )
    }
}
