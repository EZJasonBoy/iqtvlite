package tv.iqtvlite.app

import org.junit.Assert.assertEquals
import org.junit.Test

class SleepTimerPolicyTest {
    @Test
    fun presetLabelsCoverOffAndMinutesAndHours() {
        assertEquals("关闭", SleepTimerPolicy.presetLabel(0, AppLang.ZH))
        assertEquals("Off", SleepTimerPolicy.presetLabel(0, AppLang.EN))
        assertEquals("30 分钟", SleepTimerPolicy.presetLabel(30, AppLang.ZH))
        assertEquals("30 min", SleepTimerPolicy.presetLabel(30, AppLang.EN))
        assertEquals("1 小时", SleepTimerPolicy.presetLabel(60, AppLang.ZH))
        assertEquals("2 hours", SleepTimerPolicy.presetLabel(120, AppLang.EN))
    }

    @Test
    fun formatRemainingHandlesSubMinuteAndMinutes() {
        assertEquals("关闭", SleepTimerPolicy.formatRemaining(0L, AppLang.ZH))
        assertEquals("剩余 45 秒", SleepTimerPolicy.formatRemaining(45_000L, AppLang.ZH))
        assertEquals("剩余 15 分钟", SleepTimerPolicy.formatRemaining(14 * 60_000L + 1_000L, AppLang.ZH))
        assertEquals("15m left", SleepTimerPolicy.formatRemaining(14 * 60_000L + 1_000L, AppLang.EN))
    }
}
