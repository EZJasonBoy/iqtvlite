package com.cjlhll.iptv

import android.util.Log
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class CatchupMode { APPEND, DEFAULT, NONE }

data class CatchupPlayRequest(
    val catchupUrl: String,
    val liveUrl: String,
    val programTitle: String,
    val startMillis: Long,
    val endMillis: Long,
    val owner: Channel? = null
)

object CatchupHelper {
    private const val TAG = "CatchupHelper"
    private val YMDHMS = DateTimeFormatter.ofPattern("yyyyMMddHHmmss")
    private fun debugLog(msg: String) {
        runCatching { Log.d(TAG, msg) }
    }

    fun formatUtcYmdHms(i: Instant): String =
        i.atOffset(ZoneOffset.UTC).format(YMDHMS)

    fun formatCstYmdHms(i: Instant): String =
        i.atOffset(ZoneOffset.ofHours(8)).format(YMDHMS)

    private fun mode(raw: String?) = when (raw?.trim()?.lowercase()) {
        "append" -> CatchupMode.APPEND
        "default" -> CatchupMode.DEFAULT
        else -> CatchupMode.NONE
    }

    fun available(channel: Channel, startMs: Long, endMs: Long, nowMs: Long): Boolean {
        if (endMs > nowMs || startMs >= endMs) return false
        if (channel.catchupSource.isNullOrBlank() || mode(channel.catchupMode) == CatchupMode.NONE) return false
        val days = channel.catchupDays ?: return true
        return startMs >= nowMs - days * 86_400_000L
    }

    fun buildCatchupUrl(
        liveUrl: String,
        modeRaw: String?,
        sourceTemplate: String?,
        start: Instant,
        stop: Instant
    ): String? {
        debugLog("buildCatchupUrl: modeRaw=$modeRaw, start=$start, stop=$stop")

        val mode = mode(modeRaw)
        if (mode == CatchupMode.NONE) {
            debugLog("Mode is NONE or unknown: $modeRaw")
            return null
        }
        val template = sourceTemplate?.takeIf { it.isNotBlank() } ?: run {
            debugLog("Source template is empty")
            return null
        }

        // 格式化时间
        val beginUtc = formatUtcYmdHms(start)
        val endUtc = formatUtcYmdHms(stop)
        val beginCst = formatCstYmdHms(start)
        val endCst = formatCstYmdHms(stop)
        val beginTs = start.epochSecond.toString()
        val endTs = stop.epochSecond.toString()

        debugLog("Time params: beginUtc=$beginUtc, endUtc=$endUtc, beginCst=$beginCst, endCst=$endCst, beginTs=$beginTs, endTs=$endTs")

        // 替换标准占位符
        var filled = template
            .replace("{begin_utc}", beginUtc)
            .replace("{end_utc}", endUtc)
            .replace("{begin_cst}", beginCst)
            .replace("{end_cst}", endCst)
            .replace("{begin_ts}", beginTs)
            .replace("{end_ts}", endTs)

        // 替换 APTV 风格占位符 (兼容)
        // ${ (b) yyyyMMddHHmmss : utc }
        // 默认不带 :utc 的视为 CST (UTC+8)
        filled = filled
            .replace("\${(b)yyyyMMddHHmmss:utc}", beginUtc)
            .replace("\${(e)yyyyMMddHHmmss:utc}", endUtc)
            .replace("\${(b)yyyyMMddHHmmss}", beginCst)
            .replace("\${(e)yyyyMMddHHmmss}", endCst)
            .replace("\${start}", beginTs)
            .replace("\${end}", endTs)
            .replace("\${timestamp}", beginTs) // 有些源可能用 timestamp

        debugLog("Filled template: $filled")

        return when (mode) {
            CatchupMode.APPEND -> {
                if (liveUrl.contains('?') && filled.startsWith('?')) {
                    liveUrl + "&" + filled.drop(1)
                } else {
                    liveUrl + filled
                }
            }
            CatchupMode.DEFAULT -> filled
            else -> null
        }
    }
}
