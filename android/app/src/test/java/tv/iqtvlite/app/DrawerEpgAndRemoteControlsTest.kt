package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * JVM unit tests covering:
 * 1. GitHub Issue #7: drawer reopen resets group/focus back to currently playing channel after browsing without confirm.
 * 2. Up/Down full-screen channel zap direction inversion (`RemoteHabits.channelStepDelta`).
 * 3. EPG master switch + drawer right-panel display policy (`DrawerEpgMode` & `EpgDisplayPolicy`),
 *    including preserving channel-row subtitles when only the right drawer EPG panel is hidden.
 */
class DrawerEpgAndRemoteControlsTest {

    private fun makeGroup(title: String, group: String, url: String): ChannelGroup {
        val ch = Channel(title = title, url = url, group = group)
        return ChannelGroup(
            key = ChannelGrouper.channelIdentityKey(ch),
            displayTitle = title,
            logoUrl = null,
            group = group,
            variants = listOf(ChannelVariant(channel = ch, qualityLabel = "源 1/1")),
            defaultVariantIndex = 0,
        )
    }

    // ── 1. Issue #7: Drawer reopen group & focus reset ────────────────────────

    @Test
    fun issue7BrowseAnotherGroupAndBackReopensOnPlayingGroupAndChannel() {
        val cctv1 = makeGroup("CCTV-1", "央视", "http://example.com/cctv1")
        val hunan = makeGroup("湖南卫视", "卫视", "http://example.com/hunan")
        val hbo = makeGroup("HBO", "电影", "http://example.com/hbo")
        val allGroups = listOf(cctv1, hunan, hbo)
        val drawerGroups = listOf(SidebarState.ALL_GROUP, "央视", "卫视", "电影")

        val ctrl = SidebarController()
        ctrl.setChannelGroups(allGroups)
        ctrl.setSelection(groupIndex = 0, variantIndex = 0) // playing CCTV-1 (央视)

        // Open drawer, switch to 央视, browse to 电影 and move focus to HBO without pressing OK
        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = cctv1)
        ctrl.selectGroup("电影", resetFocus = true)
        ctrl.focusChannel(hbo.defaultChannel.url)
        assertEquals("电影", ctrl.value.selectedGroup)
        assertEquals(hbo.defaultChannel.url, ctrl.value.focusedChannelUrl)

        // User presses Back without confirming
        ctrl.closeDrawer()

        // Reopen drawer: must leave browsed group 电影 and return to a group containing CCTV-1 + focus CCTV-1
        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = cctv1)
        assertEquals("央视", ctrl.value.selectedGroup)
        assertEquals(cctv1.defaultChannel.url, ctrl.value.focusedChannelUrl)
    }

    @Test
    fun issue7BrowseSameGroupWithoutConfirmReopensOnPlayingChannel() {
        val cctv1 = makeGroup("CCTV-1", "央视", "http://example.com/cctv1")
        val cctv5 = makeGroup("CCTV-5", "央视", "http://example.com/cctv5")
        val allGroups = listOf(cctv1, cctv5)
        val drawerGroups = listOf(SidebarState.ALL_GROUP, "央视")

        val ctrl = SidebarController()
        ctrl.setChannelGroups(allGroups)
        ctrl.setSelection(groupIndex = 0, variantIndex = 0)

        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = cctv1)
        ctrl.selectGroup("央视", resetFocus = false)
        ctrl.focusChannel(cctv5.defaultChannel.url)
        ctrl.closeDrawer()

        // Reopen: stays in 央视 (contains playing CCTV-1) and resets focus back to CCTV-1
        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = cctv1)
        assertEquals("央视", ctrl.value.selectedGroup)
        assertEquals(cctv1.defaultChannel.url, ctrl.value.focusedChannelUrl)
    }

    @Test
    fun issue7FullscreenZapAcrossGroupsUpdatesReopenGroup() {
        val cctv1 = makeGroup("CCTV-1", "央视", "http://example.com/cctv1")
        val hunan = makeGroup("湖南卫视", "卫视", "http://example.com/hunan")
        val allGroups = listOf(cctv1, hunan)
        val drawerGroups = listOf(SidebarState.ALL_GROUP, "央视", "卫视")

        val ctrl = SidebarController()
        ctrl.setChannelGroups(allGroups)
        ctrl.setSelection(groupIndex = 0, variantIndex = 0)

        // User previously opened drawer on 央视
        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = cctv1)
        ctrl.selectGroup("央视", resetFocus = false)
        ctrl.closeDrawer()

        // User zaps in fullscreen to 湖南卫视 (卫视)
        ctrl.setSelection(groupIndex = 1, variantIndex = 0)

        // Reopen drawer: must switch from 央视 to 卫视 (or ALL if hidden) and focus 湖南卫视
        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = hunan)
        assertEquals("卫视", ctrl.value.selectedGroup)
        assertEquals(hunan.defaultChannel.url, ctrl.value.focusedChannelUrl)
    }

    @Test
    fun issue7FavoritesGroupPreservedWhenPlayingChannelIsFavorite() {
        val cctv1 = makeGroup("CCTV-1", "央视", "http://example.com/cctv1")
        val hunan = makeGroup("湖南卫视", "卫视", "http://example.com/hunan")
        val favs = setOf(cctv1.defaultChannel.url)
        val drawerGroups = listOf(SidebarState.FAVORITES_GROUP, SidebarState.ALL_GROUP, "央视", "卫视")

        val ctrl = SidebarController()
        ctrl.setChannelGroups(listOf(cctv1, hunan))
        ctrl.setSelection(groupIndex = 0, variantIndex = 0)
        ctrl.selectGroup(SidebarState.FAVORITES_GROUP, resetFocus = false)

        // Playing CCTV-1 IS in favorites -> stay in 收藏夹
        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = cctv1, favoriteUrls = favs)
        assertEquals(SidebarState.FAVORITES_GROUP, ctrl.value.selectedGroup)
        ctrl.closeDrawer()

        // Zap to 湖南卫视 (NOT in favorites) -> switch away from 收藏夹 to 卫视
        ctrl.setSelection(groupIndex = 1, variantIndex = 0)
        ctrl.openDrawer(availableGroups = drawerGroups, playingGroup = hunan, favoriteUrls = favs)
        assertEquals("卫视", ctrl.value.selectedGroup)
    }

    @Test
    fun issue7FallsBackToAllGroupWhenCategoryHidden() {
        val cctv1 = makeGroup("CCTV-1", "央视", "http://example.com/cctv1")
        val hunan = makeGroup("湖南卫视", "卫视", "http://example.com/hunan")
        val drawerGroups = listOf(SidebarState.ALL_GROUP, "卫视") // 央视 hidden

        val resolved = SidebarController().resolveGroupForPlayingChannel(
            currentGroup = "卫视",
            availableGroups = drawerGroups,
            playingGroup = cctv1,
            favoriteUrls = emptySet(),
        )
        assertEquals(SidebarState.ALL_GROUP, resolved)
    }

    // ── 2. Up/Down channel zap inversion ──────────────────────────────────────

    @Test
    fun remoteHabitsChannelStepDeltaDefaultAndInverted() {
        // Default (invertUpDown = false): UP -> -1 (previous channel), DOWN -> +1 (next channel)
        assertEquals(-1, RemoteHabits.channelStepDelta(isChannelUp = true, invertUpDown = false))
        assertEquals(1, RemoteHabits.channelStepDelta(isChannelUp = false, invertUpDown = false))

        // Inverted (invertUpDown = true): UP -> +1 (next channel), DOWN -> -1 (previous channel)
        assertEquals(1, RemoteHabits.channelStepDelta(isChannelUp = true, invertUpDown = true))
        assertEquals(-1, RemoteHabits.channelStepDelta(isChannelUp = false, invertUpDown = true))
    }

    @Test
    fun remoteHabitsDefaultDoesNotInvertUpDown() {
        assertFalse(RemoteHabits.DEFAULT.invertUpDown)
    }

    // ── 3. EPG master switch & drawer EPG display modes ───────────────────────

    @Test
    fun drawerEpgModeParseHandlesIdsNamesAndInvalidValues() {
        assertEquals(DrawerEpgMode.ALWAYS_SHOW, DrawerEpgMode.DEFAULT)
        assertEquals(DrawerEpgMode.ALWAYS_SHOW, DrawerEpgMode.parse("always"))
        assertEquals(DrawerEpgMode.ALWAYS_SHOW, DrawerEpgMode.parse("ALWAYS_SHOW"))
        assertEquals(DrawerEpgMode.ON_DEMAND_RIGHT, DrawerEpgMode.parse("on_demand"))
        assertEquals(DrawerEpgMode.ON_DEMAND_RIGHT, DrawerEpgMode.parse("ON_DEMAND_RIGHT"))
        assertEquals(DrawerEpgMode.HIDDEN, DrawerEpgMode.parse("hidden"))
        assertEquals(DrawerEpgMode.HIDDEN, DrawerEpgMode.parse("HIDDEN"))
        assertEquals(DrawerEpgMode.ALWAYS_SHOW, DrawerEpgMode.parse(null))
        assertEquals(DrawerEpgMode.ALWAYS_SHOW, DrawerEpgMode.parse("unknown_value"))
    }

    @Test
    fun epgDisplayPolicyAlwaysShowMatchesLegacyDefault() {
        assertEquals(DrawerEpgMode.ALWAYS_SHOW, EpgDisplayPolicy.effectiveDrawerMode(true, DrawerEpgMode.ALWAYS_SHOW))
        assertTrue(EpgDisplayPolicy.shouldShowDrawerProgramsOnOpen(true, DrawerEpgMode.ALWAYS_SHOW))
        assertTrue(EpgDisplayPolicy.shouldAllowRightExpandPrograms(true, DrawerEpgMode.ALWAYS_SHOW))
        assertFalse(EpgDisplayPolicy.shouldCollapseProgramsOnLeft(true, DrawerEpgMode.ALWAYS_SHOW))
        assertTrue(EpgDisplayPolicy.shouldShowChannelRowSubtitle(true))
        assertTrue(EpgDisplayPolicy.shouldShowBannerEpg(epgEnabled = true, isCatchup = false))
    }

    @Test
    fun epgDisplayPolicyOnDemandRightStartsCollapsedAndCollapsesOnLeft() {
        assertEquals(DrawerEpgMode.ON_DEMAND_RIGHT, EpgDisplayPolicy.effectiveDrawerMode(true, DrawerEpgMode.ON_DEMAND_RIGHT))
        assertFalse(EpgDisplayPolicy.shouldShowDrawerProgramsOnOpen(true, DrawerEpgMode.ON_DEMAND_RIGHT))
        assertTrue(EpgDisplayPolicy.shouldAllowRightExpandPrograms(true, DrawerEpgMode.ON_DEMAND_RIGHT))
        assertTrue(EpgDisplayPolicy.shouldCollapseProgramsOnLeft(true, DrawerEpgMode.ON_DEMAND_RIGHT))
        assertTrue(EpgDisplayPolicy.shouldShowChannelRowSubtitle(true))
        assertTrue(EpgDisplayPolicy.shouldShowBannerEpg(epgEnabled = true, isCatchup = false))
    }

    @Test
    fun epgDisplayPolicyDrawerHiddenKeepsChannelRowSubtitleAndInfoBanner() {
        assertEquals(DrawerEpgMode.HIDDEN, EpgDisplayPolicy.effectiveDrawerMode(true, DrawerEpgMode.HIDDEN))
        assertFalse(EpgDisplayPolicy.shouldShowDrawerProgramsOnOpen(true, DrawerEpgMode.HIDDEN))
        assertFalse(EpgDisplayPolicy.shouldAllowRightExpandPrograms(true, DrawerEpgMode.HIDDEN))
        assertTrue(EpgDisplayPolicy.shouldCollapseProgramsOnLeft(true, DrawerEpgMode.HIDDEN))
        // Per user requirement: hiding the drawer right EPG panel preserves channel-row now-playing subtitle & info banner
        assertTrue(EpgDisplayPolicy.shouldShowChannelRowSubtitle(true))
        assertTrue(EpgDisplayPolicy.shouldShowBannerEpg(epgEnabled = true, isCatchup = false))
    }

    @Test
    fun epgDisplayPolicyMasterSwitchOffHidesAllLiveEpgButPreservesCatchupBanner() {
        for (mode in DrawerEpgMode.entries) {
            assertEquals(DrawerEpgMode.HIDDEN, EpgDisplayPolicy.effectiveDrawerMode(false, mode))
            assertFalse(EpgDisplayPolicy.shouldShowDrawerProgramsOnOpen(false, mode))
            assertFalse(EpgDisplayPolicy.shouldAllowRightExpandPrograms(false, mode))
        }
        assertFalse(EpgDisplayPolicy.shouldShowChannelRowSubtitle(false))
        assertFalse(EpgDisplayPolicy.shouldShowBannerEpg(epgEnabled = false, isCatchup = false))
        assertTrue(EpgDisplayPolicy.shouldShowBannerEpg(epgEnabled = false, isCatchup = true))
    }
}
