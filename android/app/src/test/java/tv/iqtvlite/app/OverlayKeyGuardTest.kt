package tv.iqtvlite.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OverlayKeyGuardTest {

    @Test
    fun `opening quality dialog from focused info card swallows paired key up`() {
        val before = PlayerOverlay.InfoCard(focused = true, focusIndex = 3, manual = true)
        val after = PlayerOverlay.QualityDialog(groupIndex = 0)
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(before, after))
    }

    @Test
    fun `opening audio subtitle search settings or recent dialog swallows paired key up`() {
        val infoCard = PlayerOverlay.InfoCard(focused = true, focusIndex = 4, manual = true)
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(infoCard, PlayerOverlay.AudioDialog))
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(infoCard, PlayerOverlay.SubtitleDialog))
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(infoCard, PlayerOverlay.SearchDialog))
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(infoCard, PlayerOverlay.Settings()))
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(PlayerOverlay.None, PlayerOverlay.RecentDialog))
    }

    @Test
    fun `staying inside quality dialog does not swallow key up so item click works`() {
        val dialog = PlayerOverlay.QualityDialog(groupIndex = 2)
        assertFalse(OverlayKeyGuard.shouldSwallowMatchingKeyUp(dialog, PlayerOverlay.QualityDialog(groupIndex = 2)))
    }

    @Test
    fun `info card focus state transition swallows key up while horizontal move does not`() {
        val idle = PlayerOverlay.InfoCard(focused = false, focusIndex = 0, manual = true)
        val focused0 = PlayerOverlay.InfoCard(focused = true, focusIndex = 0, manual = true)
        val focused1 = PlayerOverlay.InfoCard(focused = true, focusIndex = 1, manual = true)
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(idle, focused0))
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(focused0, idle))
        assertFalse(OverlayKeyGuard.shouldSwallowMatchingKeyUp(focused0, focused1))
    }

    @Test
    fun `settings page or picker transitions swallow key up while root focus move does not`() {
        val root0 = PlayerOverlay.Settings(page = null, rootFocusIndex = 0, picker = null)
        val root1 = PlayerOverlay.Settings(page = null, rootFocusIndex = 1, picker = null)
        val sub = PlayerOverlay.Settings(page = SettingsPage.PLAYBACK, rootFocusIndex = 1, picker = null)
        val picker = PlayerOverlay.Settings(page = SettingsPage.PLAYBACK, rootFocusIndex = 1, picker = "buffer")
        assertFalse(OverlayKeyGuard.shouldSwallowMatchingKeyUp(root0, root1))
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(root1, sub))
        assertTrue(OverlayKeyGuard.shouldSwallowMatchingKeyUp(sub, picker))
    }
}
