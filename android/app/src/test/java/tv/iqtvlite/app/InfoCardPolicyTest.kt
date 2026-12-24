package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * t4（docs/INFO_CARD_V2.md §7.2）：信息卡三态、自动隐藏、最近观看条可见性、焦点移动、外部换台、
 * 技术参数行。全部是纯逻辑，不需要 Compose/设备。
 */
class InfoCardPolicyTest {

    @Test
    fun autoHideIsSevenSecondsOnlyWhenIdle() {
        // t32 Bug3：主动 OK 与换台统一 7s 自动消失；聚焦不隐藏。
        assertEquals(7000L, InfoCardPolicy.AUTO_HIDE_MS)
        assertEquals(7000L, InfoCardPolicy.autoHideMs(InfoCardPolicy.State.IDLE))
        // t52 §⑦：FOCUSED 也 7s 静止自动收起（不再 null 常驻）
        assertEquals(7000L, InfoCardPolicy.autoHideMs(InfoCardPolicy.State.FOCUSED))
        assertNull(InfoCardPolicy.autoHideMs(InfoCardPolicy.State.HIDDEN))
        // 换台触发较快自动收起（4s），手动 OK 确认停留更久（7s）
        assertEquals(4000L, InfoCardPolicy.autoHideTimeoutMs(manual = false, focused = false))
        assertEquals(7000L, InfoCardPolicy.autoHideTimeoutMs(manual = true, focused = false))
        assertEquals(7000L, InfoCardPolicy.autoHideTimeoutMs(manual = false, focused = true))
    }

    @Test
    fun infoOkModeDefaultsToTwoStepRequiringDirectOptIn() {
        // 默认两段式（第一次 OK 展示信息卡，第二次 OK 才进入最近观看快切），可手动切 DIRECT。
        assertEquals(InfoCardPolicy.InfoOkMode.TWO_STEP, InfoCardPolicy.parseInfoOkMode(null))
        assertEquals(InfoCardPolicy.InfoOkMode.TWO_STEP, InfoCardPolicy.parseInfoOkMode("garbage"))
        assertEquals(InfoCardPolicy.InfoOkMode.DIRECT, InfoCardPolicy.parseInfoOkMode("DIRECT"))
        assertEquals(InfoCardPolicy.InfoOkMode.TWO_STEP, InfoCardPolicy.parseInfoOkMode("TWO_STEP"))
        assertTrue(InfoCardPolicy.openCardFocusesDirectly(InfoCardPolicy.InfoOkMode.DIRECT))
        assertFalse(InfoCardPolicy.openCardFocusesDirectly(InfoCardPolicy.InfoOkMode.TWO_STEP))
    }

    // ── t35：FOCUSED 态按键确定性闭环（绝不穿透到 OPEN_SETTINGS/换台） ──────
    @Test
    fun t35FocusedKeysMapToCardSemantics() {
        // RIGHT(22) → MOVE_RIGHT（选第二张卡，不打开设置）；LEFT(21) → MOVE_LEFT。
        assertEquals(
            InfoCardPolicy.FocusedKeyAction.MOVE_RIGHT,
            InfoCardPolicy.focusedKeyAction(22, isCenter = false),
        )
        assertEquals(
            InfoCardPolicy.FocusedKeyAction.MOVE_LEFT,
            InfoCardPolicy.focusedKeyAction(21, isCenter = false),
        )
        // OK/CENTER → SWITCH 切台。
        assertEquals(
            InfoCardPolicy.FocusedKeyAction.SWITCH,
            InfoCardPolicy.focusedKeyAction(23, isCenter = true),
        )
        // BACK(4)/UP(19) → 退聚焦；DOWN(20) 留在底部控制台内（NONE，由调度层消费不退出）。
        assertEquals(
            InfoCardPolicy.FocusedKeyAction.EXIT_FOCUS,
            InfoCardPolicy.focusedKeyAction(4, isCenter = false),
        )
        assertEquals(
            InfoCardPolicy.FocusedKeyAction.EXIT_FOCUS,
            InfoCardPolicy.focusedKeyAction(19, isCenter = false),
        )
        assertEquals(
            InfoCardPolicy.FocusedKeyAction.NONE,
            InfoCardPolicy.focusedKeyAction(20 /* DPAD_DOWN */, isCenter = false),
        )
        // 非信息键 → NONE（调用方据此不消费，但 FOCUSED 分支仍 return true 防穿透）。
        assertEquals(
            InfoCardPolicy.FocusedKeyAction.NONE,
            InfoCardPolicy.focusedKeyAction(82 /* MENU */, isCenter = false),
        )
    }

    @Test
    fun visibilityFollowsStateAndSeekOverlay() {
        assertTrue(InfoCardPolicy.isVisible(InfoCardPolicy.State.IDLE, seekOverlayVisible = false))
        assertTrue(InfoCardPolicy.isVisible(InfoCardPolicy.State.FOCUSED, seekOverlayVisible = false))
        assertFalse(InfoCardPolicy.isVisible(InfoCardPolicy.State.HIDDEN, seekOverlayVisible = false))
        assertTrue(
            "回看快进浮层出现时，卡片仍显示回看进度行",
            InfoCardPolicy.isVisible(InfoCardPolicy.State.HIDDEN, seekOverlayVisible = true)
        )
    }

    @Test
    fun focusRequiresANonEmptyRowAndLivePlayback() {
        assertFalse(InfoCardPolicy.canFocusRecent(recentCount = 0, catchup = false, seekOverlayVisible = false))
        assertFalse(InfoCardPolicy.canFocusRecent(recentCount = 3, catchup = true, seekOverlayVisible = false))
        assertFalse(InfoCardPolicy.canFocusRecent(recentCount = 3, catchup = false, seekOverlayVisible = true))
        assertTrue(InfoCardPolicy.canFocusRecent(recentCount = 3, catchup = false, seekOverlayVisible = false))
    }

    @Test
    fun recentRowVisibilityMatchesFocusRule() {
        val cases = listOf(
            Triple(0, false, false), Triple(6, false, false),
            Triple(3, true, false), Triple(3, false, true), Triple(0, true, true),
        )
        cases.forEach { (count, catchup, seek) ->
            assertEquals(
                "showRecentRow must agree with canFocusRecent ($count/$catchup/$seek)",
                InfoCardPolicy.canFocusRecent(count, catchup, seek),
                InfoCardPolicy.showRecentRow(count, catchup, seek),
            )
        }
    }

    @Test
    fun focusIndexClampsAndNeverWraps() {
        assertEquals("left at the head stays", 0, InfoCardPolicy.nextFocusIndex(0, 6, -1))
        assertEquals("right at the tail stays", 5, InfoCardPolicy.nextFocusIndex(5, 6, 1))
        assertEquals(3, InfoCardPolicy.nextFocusIndex(2, 6, 1))
        assertEquals(1, InfoCardPolicy.nextFocusIndex(2, 6, -1))
        assertEquals("no items → 0", 0, InfoCardPolicy.nextFocusIndex(0, 0, 1))
        assertEquals("single item", 0, InfoCardPolicy.nextFocusIndex(0, 1, 1))
        assertEquals("big delta still clamps", 5, InfoCardPolicy.nextFocusIndex(0, 6, 99))
    }

    @Test
    fun externalZapDropsFocusButKeepsHiddenHidden() {
        assertEquals(
            InfoCardPolicy.State.IDLE,
            InfoCardPolicy.onExternalZap(InfoCardPolicy.State.FOCUSED)
        )
        assertEquals(
            InfoCardPolicy.State.IDLE,
            InfoCardPolicy.onExternalZap(InfoCardPolicy.State.IDLE)
        )
        assertEquals(
            InfoCardPolicy.State.HIDDEN,
            InfoCardPolicy.onExternalZap(InfoCardPolicy.State.HIDDEN)
        )
    }

    @Test
    fun cardRecentItemsExcludeCurrentAndCapAtFive() {
        val items = (1..10).map { "ch$it" }
        val card = InfoCardPolicy.cardRecentItems(items) { it == "ch3" }
        assertEquals(listOf("ch1", "ch2", "ch4", "ch5", "ch6"), card)
    }

    @Test
    fun t69FiveBigLogosStillUnderHeightCap() {
        assertTrue("卡片高度 ${InfoCardPolicy.infoCardHeightV4(true)} 应 ≤140dp",
            InfoCardPolicy.infoCardHeightV4(true) <= 140)
        assertTrue(InfoCardPolicy.INFO_CARD_COMPACT_HEIGHT_DP <= 140)
    }

    @Test
    fun cardRecentItemsHandleEmptyAndAllCurrent() {
        assertTrue(InfoCardPolicy.cardRecentItems(emptyList<String>()) { false }.isEmpty())
        assertTrue("only the current channel → nothing to jump to", InfoCardPolicy.cardRecentItems(listOf("a")) { true }.isEmpty())
    }

    @Test
    fun techLineJoinsCodecsAndDynamicRangeAndOmitsEmptyParts() {
        assertEquals("", InfoCardPolicy.techLine(null, null, null, emptyList()))
        assertEquals("H.264", InfoCardPolicy.techLine("H.264", null, null, emptyList()))
        assertEquals(
            "H.264  ·  MPEG-L2  ·  SDR",
            InfoCardPolicy.techLine("H.264", "MPEG-L2", "SDR", emptyList()),
        )
        // 溢出徽标追加到末尾，仍单行
        assertEquals(
            "H.265  ·  AAC  ·  SDR  ·  8.3Mbps",
            InfoCardPolicy.techLine("H.265", "AAC", "SDR", listOf("8.3Mbps")),
        )
    }

    @Test
    fun codecAndDynamicRangeLabelsMapKnownValuesAndHideUnknown() {
        assertEquals("H.264", InfoCardPolicy.videoCodecLabel("video/avc", "avc1.640028"))
        assertEquals("H.265", InfoCardPolicy.videoCodecLabel("video/hevc", null))
        assertEquals("AV1", InfoCardPolicy.videoCodecLabel("video/av01", null))
        assertNull(InfoCardPolicy.videoCodecLabel("video/mp4v-es", null))
        assertEquals("MPEG-L2", InfoCardPolicy.audioCodecLabel("mpeg-L2 · 2ch · 1920x1080"))
        assertEquals("AAC", InfoCardPolicy.audioCodecLabel("aac · 2ch"))
        assertEquals("AC-3", InfoCardPolicy.audioCodecLabel("ac-3 · 6ch"))
        assertNull(InfoCardPolicy.audioCodecLabel(null))
        assertNull(InfoCardPolicy.dynamicRangeLabel(-1, false))
        assertEquals("SDR", InfoCardPolicy.dynamicRangeLabel(3, false))
        assertEquals("HDR10", InfoCardPolicy.dynamicRangeLabel(6, true))
        assertEquals("HLG", InfoCardPolicy.dynamicRangeLabel(7, false))
    }

    @Test
    fun entryHintMentionsBothEntries() {
        assertTrue(InfoCardPolicy.ENTRY_HINT.contains("频道列表"))
        assertTrue(InfoCardPolicy.ENTRY_HINT.contains("设置"))
        assertTrue(InfoCardPolicy.ENTRY_HINT.contains("←"))
        assertTrue(InfoCardPolicy.ENTRY_HINT.contains("→"))
    }

    @Test
    fun longPressRightMovesFromFiveRecentItemsToLastQuickAction() {
        val recent = InfoCardPolicy.cardRecentItems((1..7).toList()) { it == 1 }
        val actions = InfoCardQuickActionId.entries
        val firstActionIndex = InfoCardPolicy.nextFocusIndex(recent.lastIndex, recent.size + actions.size, +1)
        assertEquals(5, firstActionIndex)
        assertEquals(6, InfoCardPolicy.resolveRecentTarget(recent, firstActionIndex - 1))
        assertNull(InfoCardPolicy.resolveRecentTarget(recent, firstActionIndex))
        val totalSlots = recent.size + actions.size
        var idx = 0
        repeat(30) {
            idx = InfoCardPolicy.nextFocusIndex(idx, totalSlots, +1)
        }
        assertEquals(totalSlots - 1, idx)
        assertEquals(InfoCardQuickActionId.SETTINGS, actions[idx - recent.size])
    }

    @Test
    fun catchupProgramTimeLinePrependsConcreteSeekTimestampBeforeRange() {
        val zone = java.time.ZoneId.of("Asia/Shanghai")
        val startMs = java.time.Instant.parse("2026-12-18T10:00:00Z").toEpochMilli() // 18:00:00 CST
        val endMs = java.time.Instant.parse("2026-12-18T11:00:00Z").toEpochMilli()   // 19:00:00 CST
        val posMs = (24 * 60 + 35) * 1000L // +24m35s -> 18:24:35
        assertEquals("18:24:35", InfoCardPolicy.catchupCurrentTimeLabel(startMs, endMs, posMs, zone))
        assertEquals(
            "18:24:35 · 18:00–19:00",
            InfoCardPolicy.programTimeLine(startMs, endMs, endMs, catchup = true, lang = AppLang.ZH, catchupPositionMs = posMs, zoneId = zone),
        )
        // Clamps negative and overflow offsets cleanly to program bounds
        assertEquals("18:00:00", InfoCardPolicy.catchupCurrentTimeLabel(startMs, endMs, -5_000L, zone))
        assertEquals("19:00:00", InfoCardPolicy.catchupCurrentTimeLabel(startMs, endMs, 9_999_999L, zone))
        // Without positionMs falls back to range only
        assertEquals(
            "18:00–19:00",
            InfoCardPolicy.programTimeLine(startMs, endMs, endMs, catchup = true, lang = AppLang.ZH, catchupPositionMs = null, zoneId = zone),
        )
    }

    @Test
    fun sourceQuickActionLabelUsesCompactSourceCountFormat() {
        assertEquals("源 3/5", InfoCardPolicy.sourceQuickActionLabel(2, 5, AppLang.ZH))
        assertEquals("源 1/12", InfoCardPolicy.sourceQuickActionLabel(0, 12, AppLang.ZH))
        assertEquals("源 10/12", InfoCardPolicy.sourceQuickActionLabel(9, 12, AppLang.ZH))
        assertEquals("源 1/5", InfoCardPolicy.sourceQuickActionLabel(-3, 5, AppLang.ZH))
        assertEquals("源 5/5", InfoCardPolicy.sourceQuickActionLabel(99, 5, AppLang.ZH))
        assertEquals("换源", InfoCardPolicy.sourceQuickActionLabel(0, 1, AppLang.ZH))
        assertEquals("换源", InfoCardPolicy.sourceQuickActionLabel(0, 0, AppLang.ZH))

        assertEquals("Src 3/5", InfoCardPolicy.sourceQuickActionLabel(2, 5, AppLang.EN))
        assertEquals("Src 10/12", InfoCardPolicy.sourceQuickActionLabel(9, 12, AppLang.EN))
        assertEquals("Source", InfoCardPolicy.sourceQuickActionLabel(0, 1, AppLang.EN))
    }
}
