package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Test

class HttpStreamAddressTest {

    @Test
    fun inheritsExtinfHeadersAcrossMultipleUrlsUnderSingleExtinfAndRespectsPipeOverride() {
        val m3u = """
            #EXTM3U x-tvg-url="https://epg.example.com/e.xml"
            #EXTINF:-1 tvg-id="dongfangweishi" tvg-name="东方卫视" http-user-agent="VLC" http-referer="https://base.example/",东方卫视
            http://audiovisual.vsd.gehua.net.cn/1111111
            http://audiovisual.vsd.gehua.net.cn/222222|Referer=https://override.example/&Origin=https://override.example
            http://audiovisual.vsd.gehua.net.cn/333333
            #EXTINF:-1 tvg-id="dongfangweishi" tvg-name="东方卫视" group-title="卫视频道",东方卫视
            http://audiovisual.vsd.gehua.net.cn/444444
        """.trimIndent()

        val extras = HttpStreamAddress.extractM3uExtras(m3u)
        assertEquals("https://epg.example.com/e.xml", extras.headerEpgUrl)

        val h1 = extras.perRawUrlHeaders["http://audiovisual.vsd.gehua.net.cn/1111111"]!!
        assertEquals("https://base.example/", h1["Referer"])
        assertEquals(HttpStreamAddress.DEFAULT_USER_AGENT, h1["User-Agent"])

        val h3 = extras.perRawUrlHeaders["http://audiovisual.vsd.gehua.net.cn/333333"]!!
        assertEquals("https://base.example/", h3["Referer"])

        val resolved2 = HttpStreamAddress.resolve(
            url = "http://audiovisual.vsd.gehua.net.cn/222222|Referer=https://override.example/&Origin=https://override.example",
            extinfUserAgent = h1["User-Agent"],
            extinfReferrer = h1["Referer"],
            extinfHeaders = extras.perRawUrlHeaders["http://audiovisual.vsd.gehua.net.cn/222222"] ?: emptyMap(),
        )
        assertEquals("http://audiovisual.vsd.gehua.net.cn/222222", resolved2.url)
        assertEquals(HttpStreamAddress.DEFAULT_USER_AGENT, resolved2.userAgent)
        assertEquals("https://override.example/", resolved2.referrer)
        assertEquals("https://override.example", resolved2.headers["Origin"])

        // 第二个独立 #EXTINF 没有声明头，不应污染继承上一个 #EXTINF 的头
        assertEquals(null, extras.perRawUrlHeaders["http://audiovisual.vsd.gehua.net.cn/444444"])
    }

    @Test
    fun parsesAptvExtinfHttpHeaderAndDetectsDynamicHlsRetry() {
        val m3u = """
            #EXTM3U x-tvg-url="https://epg.aptv.app/pp.xml.gz,https://epg.aptv.app/xml"
            #EXTINF:-1 tvg-id="五星体育" http-user-agent="iPhone" http-header="Referer=https://live.kankanews.com/&Origin=https://live.kankanews.com" group-title="卫视IPV4",五星体育
            http://101.35.240.114:88/live.php?id=五星体育
        """.trimIndent()

        val extras = HttpStreamAddress.extractM3uExtras(m3u)
        assertEquals("https://epg.aptv.app/pp.xml.gz", extras.headerEpgUrl)
        val h = extras.perEntryHeaders.single()
        assertEquals("iPhone", h["User-Agent"])
        assertEquals("https://live.kankanews.com/", h["Referer"])
        assertEquals("https://live.kankanews.com", h["Origin"])

        val resolved = HttpStreamAddress.resolve(
            url = "http://101.35.240.114:88/live.php?id=五星体育",
            extinfUserAgent = h["User-Agent"],
            extinfReferrer = h["Referer"],
            extinfHeaders = h,
        )
        assertEquals("iPhone", resolved.userAgent)
        assertEquals("https://live.kankanews.com/", resolved.referrer)
        assertEquals("https://live.kankanews.com", resolved.headers["Origin"])

        // 动态 .php 302 跳转 .m3u8 -> 失败再回退 .mpd（DASH）-> 终止
        assertEquals(
            androidx.media3.common.MimeTypes.APPLICATION_M3U8,
            StreamPlayback.nextMimeFallback(
                "http://101.35.240.114:88/live.php?id=CCTV1",
                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                null,
                currentMimeHint = null,
            ),
        )
        assertEquals(
            androidx.media3.common.MimeTypes.APPLICATION_MPD,
            StreamPlayback.nextMimeFallback(
                "http://101.35.240.114:88/live.php?id=CCTV1",
                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                null,
                currentMimeHint = androidx.media3.common.MimeTypes.APPLICATION_M3U8,
            ),
        )
        assertEquals(
            null,
            StreamPlayback.nextMimeFallback(
                "http://101.35.240.114:88/live.php?id=CCTV1",
                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED,
                null,
                currentMimeHint = androidx.media3.common.MimeTypes.APPLICATION_MPD,
            ),
        )
        assertEquals(
            null,
            StreamPlayback.nextMimeFallback(
                "http://example.com/live/index.m3u8",
                androidx.media3.common.PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED,
                null,
                currentMimeHint = null,
            ),
        )
    }

    @Test
    fun fallsBackToBuiltinDefaultEpgOnlyWhenConfiguredAndDetectedAreBlank() {
        assertEquals(
            "https://custom.example/epg.xml",
            BackgroundSourceUpdater.selectEffectiveEpgUrl("https://custom.example/epg.xml", "https://playlist.example/epg.xml"),
        )
        assertEquals(
            "https://playlist.example/epg.xml",
            BackgroundSourceUpdater.selectEffectiveEpgUrl("", "https://playlist.example/epg.xml"),
        )
        assertEquals(
            "https://epg.laobaitv.net",
            BackgroundSourceUpdater.selectEffectiveEpgUrl("", ""),
        )
    }

    @Test
    fun extractsGlobalExtm3uCatchupAndJoinsQueryAmpersand() {
        val m3u = """
            #EXTM3U x-tvg-url="https://epg.aptv.app/pp.xml.gz" catchup="append" catchup-source="?playseek=${'$'}{(b)yyyyMMddHHmmss}-${'$'}{(e)yyyyMMddHHmmss}"
            #EXTINF:-1 tvg-id="CCTV1",CCTV1
            http://101.35.240.114:88/live.php?id=CCTV1
        """.trimIndent()
        val extras = HttpStreamAddress.extractM3uExtras(m3u)
        assertEquals("append", extras.headerCatchupMode)
        assertEquals("?playseek=\${(b)yyyyMMddHHmmss}-\${(e)yyyyMMddHHmmss}", extras.headerCatchupSource)

        val start = java.time.Instant.parse("2026-12-01T00:00:00Z")
        val stop = java.time.Instant.parse("2026-12-01T01:00:00Z")
        val built = CatchupHelper.buildCatchupUrl(
            liveUrl = "http://101.35.240.114:88/live.php?id=CCTV1",
            modeRaw = extras.headerCatchupMode,
            sourceTemplate = extras.headerCatchupSource,
            start = start,
            stop = stop,
        )
        assertEquals(
            "http://101.35.240.114:88/live.php?id=CCTV1&playseek=20261201080000-20261201090000",
            built,
        )
    }

    @Test
    fun extractM3uExtrasSkipsTxtGenreAndChannelsWithoutShiftingExtinfHeaders() {
        val hybrid = """
            #EXTM3U x-tvg-url="https://epg.example/e.xml"
            #EXTINF:-1 http-origin="https://first.example",Ch1
            http://m3u.example/1.m3u8
            央视频道,#genre#
            CCTV5+,http://8.138.7.223/so/tool/live/20261201111447_00004.m3u8
            CCTV5+,http://219.147.245.238:25480/newlive/live/hls/6/live.m3u8
            公告,仅供测试
            #EXTINF:-1 http-origin="https://second.example",Ch2
            http://m3u.example/2.m3u8
        """.trimIndent()

        val extras = HttpStreamAddress.extractM3uExtras(hybrid)
        assertEquals("https://epg.example/e.xml", extras.headerEpgUrl)
        assertEquals(2, extras.perEntryHeaders.size)
        assertEquals("https://first.example", extras.perEntryHeaders[0]["Origin"])
        assertEquals("https://second.example", extras.perEntryHeaders[1]["Origin"])
    }
}
