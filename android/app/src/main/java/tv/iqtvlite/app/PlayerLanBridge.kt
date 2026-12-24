package tv.iqtvlite.app

import android.view.KeyEvent

/**
 * Pure dispatcher for LAN WebUI remote-control actions (`/api/control`), extracted from
 * [PlayerActivity] so routing logic is independently unit-testable and keeps the screen lean.
 */
internal object PlayerLanRemoteController {

    interface Actions {
        fun channelUp(): Boolean
        fun channelDown(): Boolean
        fun togglePlayPause(): Boolean
        fun toggleMute(): Boolean
        fun volumeUp(): Boolean
        fun volumeDown(): Boolean
        fun backToLive(): Boolean
        fun seekBack(): Boolean
        fun seekForward(): Boolean
        fun toggleDrawer(): Boolean
        fun toggleInfoCard(): Boolean
        fun toggleSettings(): Boolean
        fun toggleSearch(): Boolean
        fun sendKey(keyCode: Int): Boolean
    }

    fun dispatch(action: String, actions: Actions): Boolean = when (action) {
        "ch_up" -> actions.channelUp()
        "ch_down" -> actions.channelDown()
        "play_pause" -> actions.togglePlayPause()
        "toggle_mute" -> actions.toggleMute()
        "vol_up" -> actions.volumeUp()
        "vol_down" -> actions.volumeDown()
        "back_live" -> actions.backToLive()
        "seek_back" -> actions.seekBack()
        "seek_forward" -> actions.seekForward()
        "open_drawer" -> actions.toggleDrawer()
        "open_info" -> actions.toggleInfoCard()
        "open_settings" -> actions.toggleSettings()
        "open_search" -> actions.toggleSearch()
        "key_up" -> actions.sendKey(KeyEvent.KEYCODE_DPAD_UP)
        "key_down" -> actions.sendKey(KeyEvent.KEYCODE_DPAD_DOWN)
        "key_left" -> actions.sendKey(KeyEvent.KEYCODE_DPAD_LEFT)
        "key_right" -> actions.sendKey(KeyEvent.KEYCODE_DPAD_RIGHT)
        "key_ok" -> actions.sendKey(KeyEvent.KEYCODE_DPAD_CENTER)
        "key_back" -> actions.sendKey(KeyEvent.KEYCODE_BACK)
        "key_menu" -> actions.sendKey(KeyEvent.KEYCODE_MENU)
        else -> false
    }
}

/**
 * Center-out bounded logo URL prefetch planner used by [PlayerActivity] after first frame.
 */
internal fun buildPrefetchLogoUrls(channels: List<Channel>, currentIndex: Int): List<String> {
    if (channels.isEmpty()) return emptyList()
    val maxUrls = 120
    val out = ArrayList<String>(minOf(maxUrls, channels.size))
    val seen = HashSet<String>(minOf(maxUrls, channels.size))
    fun addAt(index: Int) {
        if (out.size >= maxUrls) return
        val url = channels.getOrNull(index)?.logoUrl?.trim().orEmpty()
        if (url.isNotBlank() && seen.add(url)) out.add(url)
    }
    addAt(currentIndex)
    for (delta in 1..8) {
        addAt(currentIndex - delta)
        addAt(currentIndex + delta)
    }
    for (i in 0 until minOf(60, channels.size)) addAt(i)
    return out
}
