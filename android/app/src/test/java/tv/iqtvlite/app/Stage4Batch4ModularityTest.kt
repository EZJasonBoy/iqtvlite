package tv.iqtvlite.app

import android.view.KeyEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage4Batch4ModularityTest {

    @Test
    fun lanRemoteControllerDispatchesAllKnownActionsAndRejectsUnknown() {
        val log = ArrayList<String>()
        val actions = object : PlayerLanRemoteController.Actions {
            override fun channelUp() = log.add("ch_up")
            override fun channelDown() = log.add("ch_down")
            override fun togglePlayPause() = log.add("play_pause")
            override fun toggleMute() = log.add("toggle_mute")
            override fun volumeUp() = log.add("vol_up")
            override fun volumeDown() = log.add("vol_down")
            override fun backToLive() = log.add("back_live")
            override fun seekBack() = log.add("seek_back")
            override fun seekForward() = log.add("seek_forward")
            override fun toggleDrawer() = log.add("open_drawer")
            override fun toggleInfoCard() = log.add("open_info")
            override fun toggleSettings() = log.add("open_settings")
            override fun toggleSearch() = log.add("open_search")
            override fun sendKey(keyCode: Int) = log.add("key:$keyCode")
        }

        val named = listOf(
            "ch_up", "ch_down", "play_pause", "toggle_mute", "vol_up", "vol_down",
            "back_live", "seek_back", "seek_forward", "open_drawer", "open_info",
            "open_settings", "open_search",
        )
        for (a in named) {
            assertTrue(a, PlayerLanRemoteController.dispatch(a, actions))
        }
        assertTrue(PlayerLanRemoteController.dispatch("key_up", actions))
        assertTrue(PlayerLanRemoteController.dispatch("key_ok", actions))
        assertTrue(PlayerLanRemoteController.dispatch("key_back", actions))
        assertFalse(PlayerLanRemoteController.dispatch("unknown_cmd", actions))

        assertTrue(log.contains("key:${KeyEvent.KEYCODE_DPAD_UP}"))
        assertTrue(log.contains("key:${KeyEvent.KEYCODE_DPAD_CENTER}"))
        assertTrue(log.contains("key:${KeyEvent.KEYCODE_BACK}"))
        assertEquals(named.size + 3, log.size)
    }

    @Test
    fun buildPrefetchLogoUrlsPrioritizesNeighborsDeduplicatesAndCapsAt120() {
        val channels = (0 until 150).map { idx ->
            Channel(
                title = "CH-$idx",
                url = "http://10.0.0.1/$idx.ts",
                logoUrl = if (idx % 10 == 0) "https://logo.example/shared.png" else "https://logo.example/$idx.png",
                id = idx.toLong(),
            )
        }
        val urls = buildPrefetchLogoUrls(channels, currentIndex = 20)
        assertTrue(urls.size <= 120)
        assertEquals("https://logo.example/shared.png", urls.first())
        assertEquals("https://logo.example/19.png", urls[1])
        assertEquals("https://logo.example/21.png", urls[2])
        assertEquals(urls.size, urls.toSet().size)
    }

    @Test
    fun formatEpgOffsetLabelFormatsZeroHoursAndMinutesInZhAndEn() {
        assertEquals("不偏移", formatEpgOffsetLabel(0, AppLang.ZH))
        assertEquals("0h", formatEpgOffsetLabel(0, AppLang.EN))
        assertEquals("+2 小时", formatEpgOffsetLabel(120, AppLang.ZH))
        assertEquals("-1h", formatEpgOffsetLabel(-60, AppLang.EN))
        assertEquals("+30 分钟", formatEpgOffsetLabel(30, AppLang.ZH))
        assertEquals("-45 min", formatEpgOffsetLabel(-45, AppLang.EN))
    }
}
