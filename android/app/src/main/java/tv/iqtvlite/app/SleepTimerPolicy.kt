package tv.iqtvlite.app

/**
 * 睡眠定时关闭策略（纯 Kotlin，Android-free）。
 */
object SleepTimerPolicy {
    val PRESETS_MINUTES: List<Int> = listOf(0, 15, 30, 45, 60, 90, 120)

    fun presetLabel(minutes: Int, lang: AppLang): String = when {
        minutes <= 0 -> if (lang == AppLang.EN) "Off" else "关闭"
        minutes == 60 -> if (lang == AppLang.EN) "1 hour" else "1 小时"
        minutes == 120 -> if (lang == AppLang.EN) "2 hours" else "2 小时"
        else -> if (lang == AppLang.EN) "$minutes min" else "$minutes 分钟"
    }

    fun formatRemaining(remainingMs: Long, lang: AppLang): String {
        if (remainingMs <= 0L) return presetLabel(0, lang)
        val totalSeconds = ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
        return if (totalSeconds >= 60L) {
            val minutes = (totalSeconds + 59L) / 60L
            if (lang == AppLang.EN) "${minutes}m left" else "剩余 $minutes 分钟"
        } else {
            if (lang == AppLang.EN) "${totalSeconds}s left" else "剩余 $totalSeconds 秒"
        }
    }
}
