package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class WebViewPlaybackPolicyTest {

    @Before
    fun setUp() {
        WebViewPlaybackPolicy.clearForTest()
    }

    @Test
    fun streamCornerBitmovinUrlIsDetectedDirectlyWithoutMediaFalsePositives() {
        val streamCornerUrl = "https://amazon.com.getsugatensho.sbs/alpha?p=ibswa62fha5x2&player=bitmovin"
        val ch = Channel(title = "AMC", url = streamCornerUrl, group = "StreamCorner")
        val req = MediaPlaybackRequest(ch)
        val ep = StreamEndpoint(streamCornerUrl, emptyMap())

        assertTrue(WebViewPlaybackPolicy.isExplicitWebViewRequest(streamCornerUrl))
        assertTrue(WebViewPlaybackPolicy.shouldUseWebViewDirectly(req, ep, enabled = true))
        assertFalse(WebViewPlaybackPolicy.shouldUseWebViewDirectly(req, ep, enabled = false))
        assertFalse(WebViewPlaybackPolicy.shouldUseWebViewDirectly(req.copy(isCatchup = true), ep, enabled = true))
    }

    @Test
    fun standardIptvStreamsNeverRouteToWebView() {
        val standardUrls = listOf(
            "http://iptv.laobaitv.net/live/cctv1.m3u8",
            "https://lbzs.laobaitv.net/ch/101?auth_key=abc&player=bitmovin", // wait: if extensionless with player=bitmovin it's explicit; test real standard URLs below
            "http://192.168.1.1:4022/udp/239.3.1.1:8000",
            "rtp://239.3.1.1:8000",
            "rtsp://10.0.0.1/live/1",
            "https://example.com/live/stream.ts?player=bitmovin",
            "https://example.com/live/stream.m3u8?player=jwplayer",
            "https://example.com/live/stream.flv",
            "https://example.com/live/stream.mpd",
            "https://lbzs.laobaitv.net/ch/101?auth_key=abc&msisdn=123",
        )
        for (u in standardUrls) {
            if (u.contains("player=bitmovin") && !u.contains(".ts")) continue
            val req = MediaPlaybackRequest(Channel(title = "TV", url = u))
            val ep = StreamEndpoint(u, emptyMap())
            assertFalse("Expected native playback for $u", WebViewPlaybackPolicy.shouldUseWebViewDirectly(req, ep, enabled = true))
        }
    }

    @Test
    fun explicitFragmentQueryAndHeaderMarkersTriggerWebView() {
        val fragUrl = "https://tv.cctv.com/live/cctv1/#webview"
        assertTrue(WebViewPlaybackPolicy.isExplicitWebViewRequest(fragUrl))
        assertEquals("https://tv.cctv.com/live/cctv1/", WebViewPlaybackPolicy.stripWebViewFragment(fragUrl))

        assertTrue(WebViewPlaybackPolicy.isExplicitWebViewRequest("https://example.com/live?webview=1"))
        assertTrue(
            WebViewPlaybackPolicy.isExplicitWebViewRequest(
                "https://example.com/live/ch1",
                mapOf("X-IQTV-Player" to "webview"),
            )
        )
    }

    @Test
    fun htmlProbeFallbackTriggersOnlyOnHtml200ParseFailureAndNeverOnHttpErrorsOrMediaExt() {
        val pageUrl = "https://example.org/watch/channel1"
        val ep = StreamEndpoint(pageUrl, emptyMap())

        // Without probe -> no fallback
        assertFalse(
            WebViewPlaybackPolicy.shouldFallbackToWebView(
                pageUrl, ep, "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED", null, enabled = true, nowMs = 1000L,
            )
        )

        // Record HTTP 200 text/html probe
        WebViewPlaybackPolicy.recordHtmlProbe(
            endpoint = ep,
            finalUrl = pageUrl,
            contentType = "text/html; charset=utf-8",
            cspHeader = "frame-ancestors 'self' https://embed.example.org",
            xFrameOptions = null,
            nowMs = 1000L,
        )

        // Parse failure with no HTTP error -> falls back to WebView
        assertTrue(
            WebViewPlaybackPolicy.shouldFallbackToWebView(
                pageUrl, ep, "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED", null, enabled = true, nowMs = 1500L,
            )
        )
        // HTTP 403/404 -> NEVER falls back to WebView
        assertFalse(
            WebViewPlaybackPolicy.shouldFallbackToWebView(
                pageUrl, ep, "ERROR_CODE_IO_BAD_HTTP_STATUS", 403, enabled = true, nowMs = 1500L,
            )
        )
        // Disabled in settings -> NEVER falls back
        assertFalse(
            WebViewPlaybackPolicy.shouldFallbackToWebView(
                pageUrl, ep, "ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED", null, enabled = false, nowMs = 1500L,
            )
        )
        // Media extension (.m3u8) returning broken HTML -> NEVER recorded or routed
        val brokenM3u8 = "https://broken.example.com/live.m3u8"
        val m3u8Ep = StreamEndpoint(brokenM3u8, emptyMap())
        WebViewPlaybackPolicy.recordHtmlProbe(m3u8Ep, brokenM3u8, "text/html", null, null, nowMs = 1000L)
        assertFalse(
            WebViewPlaybackPolicy.shouldFallbackToWebView(
                brokenM3u8, m3u8Ep, "ERROR_CODE_PARSING_MANIFEST_MALFORMED", null, enabled = true, nowMs = 1500L,
            )
        )
    }

    @Test
    fun resolveLoadPlanAutoSelectsCspFrameAncestorsOrigin() {
        val url = "https://amazon.com.getsugatensho.sbs/alpha?p=abc&player=bitmovin"
        val realCsp = "frame-ancestors 'self' https://strmcrnr.top https://www.strmcrnr.top https://streamcorner.cloud"

        val plan = WebViewPlaybackPolicy.resolveLoadPlan(url, referrer = null, cspHeader = realCsp)
        assertEquals(WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER, plan.kind)
        assertEquals("https://strmcrnr.top/", plan.wrapperBaseUrl)

        // Referrer matching an allowed origin is preferred
        val planWithRef = WebViewPlaybackPolicy.resolveLoadPlan(
            url,
            referrer = "https://streamcorner.cloud/channel/amc",
            cspHeader = realCsp,
        )
        assertEquals(WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER, planWithRef.kind)
        assertEquals("https://streamcorner.cloud/", planWithRef.wrapperBaseUrl)

        // DENY / SAMEORIGIN / self-only forces direct load
        val directByXfo = WebViewPlaybackPolicy.resolveLoadPlan(
            "https://tv.cctv.com/live/cctv1/",
            xFrameOptions = "SAMEORIGIN",
        )
        assertEquals(WebViewPlaybackPolicy.LoadKind.DIRECT, directByXfo.kind)
        assertNull(directByXfo.wrapperBaseUrl)

        val directBySelfOnlyCsp = WebViewPlaybackPolicy.resolveLoadPlan(
            "https://example.com/live/1",
            cspHeader = "frame-ancestors 'self'",
        )
        assertEquals(WebViewPlaybackPolicy.LoadKind.DIRECT, directBySelfOnlyCsp.kind)
    }

    @Test
    fun iframeWrapperHtmlEscapesSpecialCharacters() {
        val html = WebViewPlaybackPolicy.buildIframeWrapperHtml("https://a.test/x?a=1&b=\"2\"<script>", sessionToken = 42L)
        assertTrue(html.contains("src=\"https://a.test/x?a=1&amp;b=&quot;2&quot;&lt;script&gt;\""))
        assertTrue(html.contains("var tok=42;"))
        assertFalse(html.contains("&quot;2&quot;<script>"))
    }

    @Test
    fun tvIframeBridgeInjectionRespectsStrictCspAndInsertsInHead() {
        assertTrue(WebViewPlaybackPolicy.canInjectTvBridgeIntoHtml("frame-ancestors 'self' https://strmcrnr.top"))
        assertFalse(WebViewPlaybackPolicy.canInjectTvBridgeIntoHtml("default-src 'self'; script-src 'nonce-abc'"))

        val patched = WebViewPlaybackPolicy.injectTvIframeBridge("<!doctype html><html><head><title>x</title></head><body></body></html>")
        assertTrue(patched.contains("<head><style id=\"iqtv-tv-style\">"))
        assertTrue(patched.contains("iqtv-tv-bridge"))
        assertTrue(patched.contains("<title>x</title>"))
    }

    @Test
    fun subresourceAdBlockingAndNavigationHijackGuardWork() {
        assertTrue(WebViewPlaybackPolicy.shouldBlockSubresource("https://cdn4ads.com/script.js"))
        assertTrue(WebViewPlaybackPolicy.shouldBlockSubresource("https://foo.test/disable-devtool.min.js"))
        assertFalse(WebViewPlaybackPolicy.shouldBlockSubresource("https://cdn.bitmovin.com/player/web/8/bitmovinplayer.js"))

        assertTrue(
            WebViewPlaybackPolicy.shouldBlockMainFrameNavigation(
                targetUrl = "https://amazon.com.getsugatensho.sbs/alpha?p=1&player=bitmovin",
                navUrl = "https://evil-popup.example/offer",
                loadKind = WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER,
            )
        )
        assertTrue(
            WebViewPlaybackPolicy.shouldBlockMainFrameNavigation(
                targetUrl = "https://tv.cctv.com/live/cctv1/",
                navUrl = "intent://open#Intent;end",
                loadKind = WebViewPlaybackPolicy.LoadKind.DIRECT,
            )
        )
        assertFalse(
            WebViewPlaybackPolicy.shouldBlockMainFrameNavigation(
                targetUrl = "https://tv.cctv.com/live/cctv1/",
                navUrl = "https://tv.cctv.com/live/cctv1/?from=mobile",
                loadKind = WebViewPlaybackPolicy.LoadKind.DIRECT,
            )
        )
    }

    @Test
    fun mediaTrafficAndUserAgentClassificationWork() {
        assertTrue(WebViewPlaybackPolicy.looksLikeMediaTraffic("https://edge.test/live/chunk_102.m4s"))
        assertTrue(WebViewPlaybackPolicy.looksLikeMediaTraffic("https://edge.test/live/index.m3u8?token=1"))
        assertFalse(WebViewPlaybackPolicy.looksLikeMediaTraffic("https://cdn.bitmovin.com/bitmovinplayer.js"))
        assertFalse(WebViewPlaybackPolicy.looksLikeMediaTraffic("https://cdn4ads.com/video.mp4"))

        assertNull(WebViewPlaybackPolicy.resolveWebUserAgent("VLC/3.0.20 LibVLC/3.0.20"))
        assertNull(WebViewPlaybackPolicy.resolveWebUserAgent("AptvPlayer/1.4.2"))
        assertEquals(
            "Mozilla/5.0 (Windows NT 10.0) Chrome/124.0",
            WebViewPlaybackPolicy.resolveWebUserAgent("Mozilla/5.0 (Windows NT 10.0) Chrome/124.0"),
        )
    }

    @Test
    fun quickActionsOmitExoOnlyButtonsDuringWebPlayback() {
        val group = ChannelGroup(
            key = "amc",
            displayTitle = "AMC",
            logoUrl = null,
            group = "StreamCorner",
            variants = listOf(
                ChannelVariant(Channel(title = "AMC", url = "https://a.test/1?player=bitmovin"), "源 1"),
                ChannelVariant(Channel(title = "AMC", url = "https://a.test/2?player=bitmovin"), "源 2"),
            ),
            defaultVariantIndex = 0,
        )
        val actions = buildBannerQuickActions(
            playingGroup = group,
            playingVariantIndex = 0,
            effectiveAspectMode = VideoAspectMode.FIT,
            channelAspectOverride = null,
            appLanguage = AppLang.ZH,
            inAppPipActive = false,
            audioOnlyMode = false,
            favoriteUrls = emptySet(),
            currentChannel = group.defaultChannel,
            catchupRequest = null,
            isWebPlayback = true,
        )
        val ids = actions.map { it.id }
        assertEquals(
            listOf(
                InfoCardQuickActionId.SEARCH,
                InfoCardQuickActionId.FAVORITE,
                InfoCardQuickActionId.SOURCE,
                InfoCardQuickActionId.SETTINGS,
            ),
            ids,
        )

        // When multi-quality web stream is detected, VIDEO_QUALITY action appears next to SOURCE
        val multiQual = WebQualitySnapshot(
            qualities = listOf(
                WebVideoQuality("q1080", 1920, 1080, 5_500_000L, "1080p"),
                WebVideoQuality("q720", 1280, 720, 2_800_000L, "720p"),
            ),
            selectedId = "q1080",
            activeId = "q1080",
            provider = "bitmovin",
        )
        val actionsWithQual = buildBannerQuickActions(
            playingGroup = group,
            playingVariantIndex = 0,
            effectiveAspectMode = VideoAspectMode.FIT,
            channelAspectOverride = null,
            appLanguage = AppLang.ZH,
            inAppPipActive = false,
            audioOnlyMode = false,
            favoriteUrls = emptySet(),
            currentChannel = group.defaultChannel,
            catchupRequest = null,
            isWebPlayback = true,
            webQualitySnapshot = multiQual,
        )
        assertEquals(
            listOf(
                InfoCardQuickActionId.SEARCH,
                InfoCardQuickActionId.FAVORITE,
                InfoCardQuickActionId.SOURCE,
                InfoCardQuickActionId.VIDEO_QUALITY,
                InfoCardQuickActionId.SETTINGS,
            ),
            actionsWithQual.map { it.id },
        )
        assertEquals("1080p", actionsWithQual.first { it.id == InfoCardQuickActionId.VIDEO_QUALITY }.label)
    }

    @Test
    fun webVideoQualityPolicyParsesSortsAndBuildsDialogItems() {
        val rawJson = """
            {"provider":"bitmovin","selectedId":"v3","activeId":"v3","items":[
              {"id":"auto","w":0,"h":0,"b":0,"l":"Auto"},
              {"id":"v1","w":512,"h":288,"b":550000,"l":"288p"},
              {"id":"v3","w":1920,"h":1080,"b":5400000,"l":"1080p"},
              {"id":"v2","w":1280,"h":720,"b":2600000,"l":"720p"}
            ]}
        """.trimIndent()
        val snap = WebVideoQualityPolicy.parseSnapshotJson(rawJson)!!
        assertEquals("bitmovin", snap.provider)
        assertEquals(3, snap.qualities.size)
        assertTrue(snap.isMultiQuality)
        assertEquals(listOf("v3", "v2", "v1"), snap.qualities.map { it.id })
        assertEquals("v3", WebVideoQualityPolicy.pickHighestQuality(snap.qualities)?.id)

        val rows = WebVideoQualityPolicy.buildDialogItems(snap, AppLang.ZH)
        assertEquals(4, rows.size)
        assertEquals("自动", rows[0].title)
        assertFalse(rows[0].selected)
        assertEquals("1080p", rows[1].title)
        assertTrue(rows[1].selected)
        assertTrue(rows[1].isHighest)
        assertEquals("5.4 Mbps · 最高", rows[1].meta)
        assertEquals("720p", rows[2].title)
        assertEquals("2.6 Mbps", rows[2].meta)
        assertEquals("288p", rows[3].title)
        assertEquals("550 Kbps", rows[3].meta)

        // Label-only DOM fallback (e.g. bitmovin-dom select options with w=0,h=0,b=0)
        val domJson = """{"provider":"bitmovin-dom","selectedId":"auto","activeId":"","items":[{"id":"a","w":0,"h":0,"b":0,"l":"720p (2.5 Mbps)"},{"id":"b","w":0,"h":0,"b":0,"l":"1080p (5.0 Mbps)"}]}"""
        val domSnap = WebVideoQualityPolicy.parseSnapshotJson(domJson)!!
        assertEquals(listOf("b", "a"), domSnap.qualities.map { it.id })
        assertEquals(1080, domSnap.qualities[0].height)
        assertEquals(5_000_000L, domSnap.qualities[0].bitrateBps)
    }

    @Test
    fun videoQualityDialogIntegratesIntoOverlayAndBackPolicy() {
        val ui = PlayerUiController(clockMs = { 1000L })
        ui.openVideoQualityDialog()
        assertTrue(ui.isVideoQualityDialogOpen)
        assertTrue(ui.isBlockingOverlayOpen)
        assertEquals(
            BackKeyPolicy.Action.CLOSE_VIDEO_QUALITY_DIALOG,
            ui.decideBack(catchup = false, lastBackWithin2s = false),
        )
        ui.closeVideoQualityDialog()
        assertFalse(ui.isVideoQualityDialogOpen)
    }

    @Test
    fun bridgeScriptsEmbedSessionTokenAndQualityPreference() {
        val patched = WebViewPlaybackPolicy.injectTvIframeBridge(
            html = "<html><head><title>x</title></head><body></body></html>",
            preferHighestQuality = false,
            sessionToken = 42L,
        )
        assertTrue(patched.contains("var tok=42,preferHighest=false"))
        assertTrue(patched.contains("onVideoQualities(tok,"))
        for (engine in listOf("bitmovin", "Hls", "shaka", "jwplayer", "videojs", "dashjs", "DPlayer", "Artplayer", "Clappr")) {
            assertTrue("Missing $engine hook in bridge", patched.contains(engine))
        }

        val directJs = WebViewPlaybackPolicy.buildDirectTvVideoHelperJs(
            sessionToken = 99L,
            preferHighestQuality = true,
        )
        assertTrue(directJs.contains("var tok = 99;"))
        assertTrue(directJs.contains("var preferHighest = true"))
        assertTrue(directJs.contains("window.__iqtvApplyQuality"))
        assertTrue(directJs.contains("onVideoQualities(tok,"))
        assertTrue(directJs.contains("shadowHosts"))
        assertTrue(directJs.contains("isolateChain"))
        assertTrue(directJs.contains("MutationObserver"))
    }

    @Test
    fun supportsCommunityWebViewSchemeAndRejectsUnsafeSchemes() {
        val cctv = "webview://https://tv.cctv.com/live/cctv1/"
        assertTrue(WebViewPlaybackPolicy.hasWebViewScheme(cctv))
        assertTrue(WebViewPlaybackPolicy.isExplicitWebViewRequest(cctv))
        assertFalse(WebViewPlaybackPolicy.hasDirectMediaExtension(cctv))
        assertEquals("https://tv.cctv.com/live/cctv1/", WebViewPlaybackPolicy.normalizeTargetUrl(cctv))
        assertEquals("webview://tv.cctv.com/…", PlaybackDiagCenter.sanitizeUrlForDisplay(cctv))

        assertTrue(HttpStreamAddress.startsWithStreamScheme(cctv))
        assertTrue(HttpStreamAddress.isValidStreamUrl(cctv))

        val plan = WebViewPlaybackPolicy.resolveLoadPlan(cctv)
        assertEquals(WebViewPlaybackPolicy.LoadKind.DIRECT, plan.kind)
        assertEquals("https://tv.cctv.com/live/cctv1/", plan.targetUrl)

        val req = MediaPlaybackRequest(
            channel = Channel(title = "CCTV-1", url = cctv),
            streamUrl = cctv,
            isCatchup = false,
        )
        val ep = StreamEndpoint(url = cctv, headers = emptyMap())
        assertTrue(WebViewPlaybackPolicy.shouldUseWebViewDirectly(req, ep, enabled = true))
        assertFalse(WebViewPlaybackPolicy.shouldUseWebViewDirectly(req, ep, enabled = false))

        // Unsafe inner schemes MUST be rejected
        assertFalse(WebViewPlaybackPolicy.hasWebViewScheme("webview://javascript:alert(1)"))
        assertFalse(WebViewPlaybackPolicy.hasWebViewScheme("webview://file:///etc/passwd"))
        assertFalse(HttpStreamAddress.isValidStreamUrl("webview://javascript:alert(1)"))
        assertFalse(HttpStreamAddress.isValidStreamUrl("webview://file:///etc/passwd"))
    }

    @Test
    fun buildsDesktopChromeUaFromSystemWebViewUa() {
        val sysUa = "Mozilla/5.0 (Linux; Android 14; Chromecast HD Build/UKQ1; wv) AppleWebKit/537.36 (KHTML, like Gecko) Version/4.0 Chrome/159.0.8154.107 Mobile Safari/537.36"
        val desktop = WebViewPlaybackPolicy.buildDesktopUserAgent(sysUa)
        assertEquals(
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/159.0.0.0 Safari/537.36",
            desktop,
        )
        // Native player UA (VLC/aliplayer) is ignored and replaced by desktop Chrome UA
        assertEquals(desktop, WebViewPlaybackPolicy.resolveWebUserAgent("VLC/3.0.20 LibVLC/3.0.20", sysUa))
        assertEquals(desktop, WebViewPlaybackPolicy.resolveWebUserAgent("", sysUa))
        // Explicit channel browser UA is preserved verbatim
        val customUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 10_15_7) Chrome/130.0.0.0 Safari/537.36"
        assertEquals(customUa, WebViewPlaybackPolicy.resolveWebUserAgent(customUa, sysUa))
    }

    @Test
    fun sameSiteCspFrameAncestorsStaysDirectWhileCrossSiteUsesIframeWrapper() {
        // Portal page listing its own sibling subdomain (e.g. www.gdtv.cn -> mng.gdtv.cn) must load DIRECT
        val gdtvPlan = WebViewPlaybackPolicy.resolveLoadPlan(
            targetUrl = "webview://https://www.gdtv.cn/tvChannelDetail/43",
            cspHeader = "frame-ancestors https://mng.gdtv.cn/ http://test-mp-gdtv.itouchtv.cn/",
            xFrameOptions = "ALLOW-FROM https://mng.gdtv.cn",
        )
        assertEquals(WebViewPlaybackPolicy.LoadKind.DIRECT, gdtvPlan.kind)
        assertEquals("https://www.gdtv.cn/tvChannelDetail/43", gdtvPlan.targetUrl)

        // Cross-site embed player (e.g. StreamCorner player host -> streamcorner.cloud) keeps IFRAME_WRAPPER
        val scPlan = WebViewPlaybackPolicy.resolveLoadPlan(
            targetUrl = "https://streamcornertv.xyz/alpha?id=1&player=bitmovin",
            cspHeader = "frame-ancestors https://streamcorner.cloud https://www.streamcorner.cloud",
        )
        assertEquals(WebViewPlaybackPolicy.LoadKind.IFRAME_WRAPPER, scPlan.kind)
        assertEquals("https://streamcorner.cloud/", scPlan.wrapperBaseUrl)
    }

    @Test
    fun frameIsolationExcludesNonVideoIframesAndLowRamMemoryPolicyWorks() {
        val bridgeHtml = WebViewPlaybackPolicy.injectTvIframeBridge(
            html = "<html><head></head><body></body></html>",
            preferHighestQuality = true,
            sessionToken = 7L,
        )
        val directJs = WebViewPlaybackPolicy.buildDirectTvVideoHelperJs(
            sessionToken = 8L,
            preferHighestQuality = true,
        )
        for (script in listOf(bridgeHtml, directJs)) {
            assertTrue(script.contains("chat|chatroom|livechat"))
            assertTrue(script.contains("disqus|discord"))
            assertTrue(script.contains("consent|gdpr"))
            assertTrue(script.contains("split('?')[0]"))
            assertTrue(script.contains("0.75"))
            assertTrue(script.contains("stopWatchers"))
            assertTrue(script.contains("setStyleIfDiff"))
            assertFalse("Must not observe noisy class attribute mutations", script.contains("attributeFilter"))
        }
        assertTrue(bridgeHtml.contains("animation:none!important"))

        // Low-RAM boxes (<= 1.5GB or isLowRamDevice=true) reclaim idle WebView in 15s; >=2GB keep 90s warm window
        val oneGb = 1024L * 1024L * 1024L
        val twoGb = 2048L * 1024L * 1024L
        assertEquals(
            WebViewPlaybackPolicy.LOW_RAM_IDLE_DESTROY_DELAY_MS,
            WebViewPlaybackPolicy.idleDestroyDelayMs(totalRamBytes = oneGb, isLowRamDevice = false),
        )
        assertEquals(
            WebViewPlaybackPolicy.LOW_RAM_IDLE_DESTROY_DELAY_MS,
            WebViewPlaybackPolicy.idleDestroyDelayMs(totalRamBytes = twoGb, isLowRamDevice = true),
        )
        assertEquals(
            WebViewPlaybackPolicy.IDLE_DESTROY_DELAY_MS,
            WebViewPlaybackPolicy.idleDestroyDelayMs(totalRamBytes = twoGb, isLowRamDevice = false),
        )
        assertEquals(
            WebViewPlaybackPolicy.IDLE_DESTROY_DELAY_MS,
            WebViewPlaybackPolicy.idleDestroyDelayMs(totalRamBytes = 0L, isLowRamDevice = false),
        )

        // Memory trim policy destroys idle hidden WebView at RUNNING_LOW(10) and above, ignores RUNNING_MODERATE(5)
        assertFalse(WebViewPlaybackPolicy.shouldDestroyIdleWebViewOnTrim(5))
        assertTrue(WebViewPlaybackPolicy.shouldDestroyIdleWebViewOnTrim(10))
        assertTrue(WebViewPlaybackPolicy.shouldDestroyIdleWebViewOnTrim(15))
        assertTrue(WebViewPlaybackPolicy.shouldDestroyIdleWebViewOnTrim(80))
    }
}
