package tv.iqtvlite.app

import android.util.Log
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class CatchupMode { APPEND, DEFAULT, SHIFT, FLUSSONIC, NONE }

data class CatchupPlayRequest(
    val catchupUrl: String,
    val liveUrl: String,
    val programTitle: String,
    val startMillis: Long,
    val endMillis: Long,
    val owner: Channel? = null,
    /** Wall-clock start of the currently loaded catchup stream (may advance after server-side seek). */
    val streamStartMillis: Long = startMillis,
    /** True when entered directly from Live via Timeshift (progress bar spans trailing live window). */
    val isTimeshift: Boolean = false,
)

object CatchupHelper {
    private const val TAG = "CatchupHelper"
    const val FALLBACK_HOURLY_CHANNEL_ID = "__fallback_hourly__"
    const val DEFAULT_TIMESHIFT_WINDOW_MS = 2L * 3600_000L
    const val DEFAULT_TIMESHIFT_INITIAL_OFFSET_MS = 60_000L
    const val DEFAULT_FALLBACK_DAYS = 7
    private const val MAX_FALLBACK_DAYS = 7

    private val YMDHMS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    private val JAVA_TOKEN_REGEX = Regex("""\$\{\(([be])\)([^}]+)\}""")
    private val KODI_TIME_REGEX = Regex("""\{(utc|utcend|start|end|lutc|now):([^}]+)\}""")

    private fun debugLog(msg: String) {
        runCatching { Log.d(TAG, msg) }
    }

    fun formatUtcYmdHms(i: Instant): String =
        i.atOffset(ZoneOffset.UTC).format(YMDHMS)

    fun formatCstYmdHms(i: Instant): String =
        i.atOffset(ZoneOffset.ofHours(8)).format(YMDHMS)

    internal fun resolveMode(raw: String?, sourceTemplate: String? = null): CatchupMode {
        return when (raw?.trim()?.lowercase(Locale.US)) {
            "append" -> CatchupMode.APPEND
            "default", "custom" -> CatchupMode.DEFAULT
            "shift", "timeshift" -> CatchupMode.SHIFT
            "flussonic", "flussonic-hls", "flussonic-ts", "fs" -> CatchupMode.FLUSSONIC
            "disabled", "none", "off" -> CatchupMode.NONE
            null, "" -> inferModeFromTemplate(sourceTemplate)
            else -> CatchupMode.NONE
        }
    }

    private fun inferModeFromTemplate(sourceTemplate: String?): CatchupMode {
        val t = sourceTemplate?.trim().orEmpty()
        if (t.isEmpty()) return CatchupMode.NONE
        return when {
            t.startsWith("http://", true) || t.startsWith("https://", true) ||
                t.startsWith("rtsp://", true) || t.startsWith("rtsps://", true) -> CatchupMode.DEFAULT
            t.startsWith("?") || t.startsWith("&") || t.startsWith("/") -> CatchupMode.APPEND
            else -> CatchupMode.NONE
        }
    }

    /** True if [channel] declares any usable catch-up / timeshift configuration. */
    fun supportsCatchup(channel: Channel?): Boolean {
        if (channel == null) return false
        if (channel.catchupDays == 0) return false
        val m = resolveMode(channel.catchupMode, channel.catchupSource)
        return when (m) {
            CatchupMode.NONE -> false
            CatchupMode.SHIFT, CatchupMode.FLUSSONIC -> channel.url.isNotBlank()
            CatchupMode.DEFAULT, CatchupMode.APPEND -> !channel.catchupSource.isNullOrBlank()
        }
    }

    fun available(channel: Channel, startMs: Long, endMs: Long, nowMs: Long): Boolean {
        if (endMs > nowMs || startMs >= endMs) return false
        if (!supportsCatchup(channel)) return false
        val days = channel.catchupDays ?: return true
        return startMs >= nowMs - days * 86_400_000L
    }

    /**
     * Generates a default 1-hour-granularity schedule across the channel's archive window when no
     * EPG data is available for a catchup-capable channel (GitHub Issue #3).
     */
    fun generateHourlyFallbackPrograms(
        channel: Channel,
        nowMs: Long,
        zoneId: ZoneId = ZoneId.systemDefault(),
        lang: AppLang = AppLang.ZH,
    ): List<EpgProgram> {
        if (!supportsCatchup(channel)) return emptyList()
        val days = (channel.catchupDays ?: DEFAULT_FALLBACK_DAYS).coerceIn(1, MAX_FALLBACK_DAYS)
        val today = Instant.ofEpochMilli(nowMs).atZone(zoneId).toLocalDate()
        val startDate = today.minusDays((days - 1).toLong())
        val out = ArrayList<EpgProgram>(days * 24)
        var date: LocalDate = startDate
        while (!date.isAfter(today)) {
            val dayStart = date.atStartOfDay(zoneId)
            val nextDayStart = date.plusDays(1).atStartOfDay(zoneId)
            var slotStart = dayStart
            while (slotStart.isBefore(nextDayStart)) {
                val slotEnd = slotStart.plusHours(1).let { if (it.isAfter(nextDayStart)) nextDayStart else it }
                val startMillis = slotStart.toInstant().toEpochMilli()
                val endMillis = slotEnd.toInstant().toEpochMilli()
                if (endMillis > startMillis) {
                    val title = if (lang == AppLang.EN) "Featured Program" else "精彩节目"
                    out.add(
                        EpgProgram(
                            channelId = FALLBACK_HOURLY_CHANNEL_ID,
                            startMillis = startMillis,
                            endMillis = endMillis,
                            title = title,
                            sourceOffsetSeconds = null,
                        )
                    )
                }
                slotStart = slotEnd
            }
            date = date.plusDays(1)
        }
        return out
    }

    /**
     * Builds a timeshift [CatchupPlayRequest] starting at [targetMs] inside `[windowStartMs, nowMs]`.
     */
    fun buildTimeshiftRequest(
        channel: Channel,
        targetMs: Long,
        nowMs: Long,
        windowStartMs: Long = (nowMs - DEFAULT_TIMESHIFT_WINDOW_MS).coerceAtLeast(0L),
        lang: AppLang = AppLang.ZH,
    ): CatchupPlayRequest? {
        if (!supportsCatchup(channel)) return null
        val archiveDays = channel.catchupDays?.takeIf { it > 0 }
        val minAllowed = if (archiveDays != null) nowMs - archiveDays * 86_400_000L else windowStartMs
        val effectiveStart = maxOf(windowStartMs, minAllowed)
        val clampedTarget = targetMs.coerceIn(effectiveStart, (nowMs - 5_000L).coerceAtLeast(effectiveStart))
        val url = buildCatchupUrl(
            liveUrl = channel.url,
            modeRaw = channel.catchupMode,
            sourceTemplate = channel.catchupSource,
            start = Instant.ofEpochMilli(clampedTarget),
            stop = Instant.ofEpochMilli(nowMs),
            now = Instant.ofEpochMilli(nowMs),
        ) ?: return null
        return CatchupPlayRequest(
            catchupUrl = url,
            liveUrl = channel.url,
            programTitle = if (lang == AppLang.EN) "Timeshift" else "直播时移",
            startMillis = effectiveStart,
            endMillis = nowMs,
            owner = channel,
            streamStartMillis = clampedTarget,
            isTimeshift = true,
        )
    }

    fun buildCatchupUrl(
        liveUrl: String,
        modeRaw: String?,
        sourceTemplate: String?,
        start: Instant,
        stop: Instant,
        now: Instant = Instant.now(),
    ): String? {
        debugLog("buildCatchupUrl: modeRaw=$modeRaw, start=$start, stop=$stop")

        val mode = resolveMode(modeRaw, sourceTemplate)
        if (mode == CatchupMode.NONE) {
            debugLog("Mode is NONE or unknown: $modeRaw")
            return null
        }

        if (mode == CatchupMode.SHIFT) {
            val sep = if ('?' in liveUrl) '&' else '?'
            return "$liveUrl${sep}utc=${start.epochSecond}&lutc=${now.epochSecond}"
        }

        if (mode == CatchupMode.FLUSSONIC) {
            return buildFlussonicUrl(liveUrl, start)
        }

        val template = sourceTemplate?.takeIf { it.isNotBlank() } ?: run {
            debugLog("Source template is empty")
            return null
        }

        val filled = renderTemplate(template, start, stop, now)
        debugLog("Filled template: $filled")

        return when (mode) {
            CatchupMode.APPEND -> {
                if (liveUrl.contains('?') && filled.startsWith('?')) {
                    liveUrl + "&" + filled.drop(1)
                } else if (!liveUrl.contains('?') && filled.startsWith('&')) {
                    liveUrl + "?" + filled.drop(1)
                } else {
                    liveUrl + filled
                }
            }
            CatchupMode.DEFAULT -> filled
            else -> null
        }
    }

    internal fun renderTemplate(
        template: String,
        start: Instant,
        stop: Instant,
        now: Instant = Instant.now(),
    ): String {
        val beginUtc = formatUtcYmdHms(start)
        val endUtc = formatUtcYmdHms(stop)
        val beginCst = formatCstYmdHms(start)
        val endCst = formatCstYmdHms(stop)
        val beginTs = start.epochSecond.toString()
        val endTs = stop.epochSecond.toString()
        val nowTs = now.epochSecond.toString()
        val durationSec = (stop.epochSecond - start.epochSecond).coerceAtLeast(0L)
        val offsetSec = (now.epochSecond - start.epochSecond).coerceAtLeast(0L)

        // 1. Generic APTV / China IPTV ${(b)<pattern>[:utc||UTC]} and ${(e)<pattern>[:utc||UTC]}
        var filled = JAVA_TOKEN_REGEX.replace(template) { m ->
            val which = m.groupValues[1]
            val spec = m.groupValues[2].trim()
            val instant = if (which == "b") start else stop
            formatJavaSpec(instant, spec)
        }

        // 2. Kodi {utc:<pattern>} / {utcend:<pattern>} / {start:<pattern>} / {end:<pattern>}
        filled = KODI_TIME_REGEX.replace(filled) { m ->
            val name = m.groupValues[1]
            val spec = m.groupValues[2].trim()
            val instant = when (name) {
                "utc", "start" -> start
                "utcend", "end" -> stop
                else -> now
            }
            formatKodiOrJavaSpec(instant, spec)
        }

        // 3. Standard & compatible simple placeholders
        filled = filled
            .replace("{begin_utc}", beginUtc)
            .replace("{end_utc}", endUtc)
            .replace("{begin_cst}", beginCst)
            .replace("{end_cst}", endCst)
            .replace("{begin_ts}", beginTs)
            .replace("{end_ts}", endTs)
            .replace("{utc}", beginTs)
            .replace("{utcend}", endTs)
            .replace("{lutc}", nowTs)
            .replace("{start}", beginTs)
            .replace("{end}", endTs)
            .replace("{now}", nowTs)
            .replace("{duration:60}", (durationSec / 60L).toString())
            .replace("{durmin}", (durationSec / 60L).toString())
            .replace("{duration}", durationSec.toString())
            .replace("{offset}", offsetSec.toString())
            .replace("\${start}", beginTs)
            .replace("\${end}", endTs)
            .replace("\${now}", nowTs)
            .replace("\${timestamp}", beginTs)
            .replace("\${duration}", durationSec.toString())
            .replace("\${offset}", offsetSec.toString())

        return filled
    }

    private fun formatJavaSpec(instant: Instant, rawSpec: String): String {
        val lower = rawSpec.lowercase(Locale.US)
        if (lower == "timestamp" || lower == "ts") return instant.epochSecond.toString()
        val (pattern, zone) = when {
            lower.endsWith(":utc") -> rawSpec.dropLast(4).trim() to ZoneOffset.UTC
            lower.endsWith("|utc") -> rawSpec.dropLast(4).trim() to ZoneOffset.UTC
            lower.endsWith(":gmt") -> rawSpec.dropLast(4).trim() to ZoneOffset.UTC
            lower.endsWith("|gmt") -> rawSpec.dropLast(4).trim() to ZoneOffset.UTC
            lower.endsWith(":local") -> rawSpec.dropLast(6).trim() to ZoneId.systemDefault()
            else -> rawSpec to ZoneOffset.ofHours(8) // China IPTV default CST (UTC+8)
        }
        val cleanPattern = pattern.ifEmpty { "yyyyMMddHHmmss" }
        return runCatching {
            instant.atZone(zone).format(DateTimeFormatter.ofPattern(cleanPattern, Locale.US))
        }.getOrElse {
            if (zone == ZoneOffset.UTC) formatUtcYmdHms(instant) else formatCstYmdHms(instant)
        }
    }

    private fun formatKodiOrJavaSpec(instant: Instant, spec: String): String {
        val isJava = listOf("yyyy", "dd", "HH", "mm", "ss").any { it in spec }
        val javaPattern = if (isJava) spec else buildString(spec.length * 2) {
            var i = 0
            while (i < spec.length) {
                var c = spec[i]
                if (c == '%' && i + 1 < spec.length) {
                    i++
                    c = spec[i]
                }
                when (c) {
                    'Y' -> append("yyyy")
                    'y' -> append("yy")
                    'm' -> append("MM")
                    'd' -> append("dd")
                    'H' -> append("HH")
                    'M' -> append("mm")
                    'S' -> append("ss")
                    in 'A'..'Z', in 'a'..'z' -> append('\'').append(c).append('\'')
                    else -> append(c)
                }
                i++
            }
        }
        return runCatching {
            instant.atOffset(ZoneOffset.UTC).format(DateTimeFormatter.ofPattern(javaPattern, Locale.US))
        }.getOrElse { instant.epochSecond.toString() }
    }

    private fun buildFlussonicUrl(liveUrl: String, start: Instant): String {
        val base = liveUrl.substringBefore('?')
        val query = if ('?' in liveUrl) "?" + liveUrl.substringAfter('?') else ""
        val lower = base.lowercase(Locale.US)
        val ts = start.epochSecond
        val replaced = when {
            lower.endsWith("/mpegts") -> base.dropLast("mpegts".length) + "timeshift_abs-$ts.ts"
            lower.endsWith("index.m3u8") -> base.dropLast("index.m3u8".length) + "timeshift_abs-$ts.m3u8"
            lower.endsWith("mono.m3u8") -> base.dropLast("mono.m3u8".length) + "mono-timeshift_abs-$ts.m3u8"
            lower.endsWith(".m3u8") -> base.dropLast(5) + "-timeshift_abs-$ts.m3u8"
            lower.contains("/mpegts/") -> {
                val idx = lower.lastIndexOf("/mpegts/")
                base.substring(0, idx + 1) + "timeshift_abs-$ts.ts" + base.substring(idx + "/mpegts".length)
            }
            else -> "$base/timeshift_abs-$ts.ts"
        }
        return replaced + query
    }
}
