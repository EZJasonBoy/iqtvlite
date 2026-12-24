package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHelpersTest {

    private fun sampleChannel(
        title: String,
        url: String,
        catchupMode: String? = null,
        catchupSource: String? = null,
    ): Channel = Channel(
        title = title,
        url = url,
        group = "央视",
        catchupMode = catchupMode,
        catchupSource = catchupSource,
    )

    @Test
    fun buildBannerQuickActions_formatsSourceCountAndOptionalTimeshift() {
        val ch1 = sampleChannel("CCTV-1", "http://example.com/1.m3u8")
        val ch2 = sampleChannel("CCTV-1 备用", "http://example.com/1b.m3u8")
        val group = ChannelGroup(
            key = "cctv1",
            displayTitle = "CCTV-1",
            logoUrl = null,
            group = "央视",
            variants = listOf(
                ChannelVariant(ch1, "源 1"),
                ChannelVariant(ch2, "源 2"),
            ),
            defaultVariantIndex = 0,
        )

        val actionsNoCatchup = buildBannerQuickActions(
            playingGroup = group,
            playingVariantIndex = 1,
            effectiveAspectMode = VideoAspectMode.FIT,
            channelAspectOverride = null,
            appLanguage = AppLang.ZH,
            inAppPipActive = false,
            audioOnlyMode = false,
            favoriteUrls = setOf(ch1.url),
            currentChannel = ch1,
            catchupRequest = null,
        )
        assertFalse(actionsNoCatchup.any { it.id == InfoCardQuickActionId.TIMESHIFT })
        val fav = actionsNoCatchup.first { it.id == InfoCardQuickActionId.FAVORITE }
        assertTrue(fav.active)
        assertEquals("已收藏", fav.label)
        val src = actionsNoCatchup.first { it.id == InfoCardQuickActionId.SOURCE }
        assertEquals("源 2/2", src.label)

        val catchupCh = sampleChannel("CCTV-1", "http://example.com/1.m3u8", catchupMode = "append", catchupSource = "?playseek={utc}-{utcend}")
        val actionsWithCatchup = buildBannerQuickActions(
            playingGroup = group,
            playingVariantIndex = 0,
            effectiveAspectMode = VideoAspectMode.FILL,
            channelAspectOverride = VideoAspectMode.FILL,
            appLanguage = AppLang.EN,
            inAppPipActive = true,
            audioOnlyMode = true,
            favoriteUrls = emptySet(),
            currentChannel = catchupCh,
            catchupRequest = null,
        )
        assertTrue(actionsWithCatchup.any { it.id == InfoCardQuickActionId.TIMESHIFT && !it.active })
        assertTrue(actionsWithCatchup.first { it.id == InfoCardQuickActionId.ASPECT }.active)
        assertTrue(actionsWithCatchup.first { it.id == InfoCardQuickActionId.AUDIO_ONLY }.active)
        assertTrue(actionsWithCatchup.first { it.id == InfoCardQuickActionId.PIP }.active)
    }

    @Test
    fun buildManualSourceToSave_createsOrUpdatesSafely() {
        val existing = listOf(
            PlaylistSource(id = "src1", name = "家里", url = "https://iptv.laobaitv.net", enabled = true),
        )
        assertNull(PlayerSettingsOps.buildManualSourceToSave(existing, null, "空", "   ", ""))

        val created = PlayerSettingsOps.buildManualSourceToSave(existing, null, "", " https://example.com/live.m3u ", " https://example.com/epg.xml ")
        assertNotNull(created)
        assertEquals("https://example.com/live.m3u", created!!.url)
        assertEquals("https://example.com/epg.xml", created.epgUrl)
        assertTrue(created.enabled)
        assertTrue(created.id != "src1")

        val edited = PlayerSettingsOps.buildManualSourceToSave(existing, "src1", "主源", "https://iptv.laobaitv.net?mc=1", "")
        assertNotNull(edited)
        assertEquals("src1", edited!!.id)
        assertEquals("主源", edited.name)
        assertEquals("https://iptv.laobaitv.net?mc=1", edited.url)
    }

    @Test
    fun pickPreferredSubtitleTrack_matchesLanguageAndFallsBack() {
        val tracks = listOf(
            SubtitleTrackUi.Raw(0, 0, "jpn", "日本語", "text/vtt"),
            SubtitleTrackUi.Raw(0, 1, "zh-CN", "简体中文", "text/vtt"),
            SubtitleTrackUi.Raw(0, 2, "eng", "English", "text/vtt"),
        )
        assertEquals(1, PlayerTrackHelper.pickPreferredSubtitleTrack(tracks, "zh")?.trackIndex)
        assertEquals(2, PlayerTrackHelper.pickPreferredSubtitleTrack(tracks, "en")?.trackIndex)
        assertEquals(0, PlayerTrackHelper.pickPreferredSubtitleTrack(tracks, "auto")?.trackIndex)
        assertNull(PlayerTrackHelper.pickPreferredSubtitleTrack(emptyList(), "zh"))
    }

    @Test
    fun buildTerminalErrorState_formatsHttpAndCapabilities() {
        val s403 = PlayerTrackHelper.buildTerminalErrorState("CCTV-5", 403, "ERROR_CODE_IO_BAD_HTTP_STATUS", "", AppLang.ZH)
        assertEquals("CCTV-5", s403.channelTitle)
        assertEquals("HTTP 403 · ERROR_CODE_IO_BAD_HTTP_STATUS", s403.code)
        assertTrue(s403.detail.contains("403"))

        val cap = PlayerTrackHelper.buildTerminalErrorState("", null, "VIDEO_EXCEEDS_CAPABILITIES", "", AppLang.EN)
        assertEquals("Current channel", cap.channelTitle)
        assertTrue(cap.detail.contains("capabilities"))
    }

    @Test
    fun selectPipCandidate_avoidsSameChannelAndPrefersNeighbour() {
        val c1 = sampleChannel("CCTV-1", "http://example.com/1.ts")
        val c2 = sampleChannel("CCTV-2", "http://example.com/2.ts")
        val g1 = ChannelGroup("g1", "CCTV-1", null, "央视", listOf(ChannelVariant(c1, "源 1")), 0)
        val g2 = ChannelGroup("g2", "CCTV-2", null, "央视", listOf(ChannelVariant(c2, "源 1")), 0)
        val candidate = PlayerPipHelper.selectPipCandidate(listOf(g1, g2), 0, c1, emptyList())
        assertEquals(c2.url, candidate.url)
    }
}
