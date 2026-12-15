package com.cjlhll.iptv

import android.content.Context
import java.security.MessageDigest

internal object LiveSourcePolicy {
    const val LOSS_CHECK_MS = 3_000L
    const val START_TIMEOUT_MS = 6_000L
    const val REBUFFER_TIMEOUT_MS = 6_000L
    const val SINGLE_LINE_TIMEOUT_MS = 15_000L
    const val CONFIRM_PLAYBACK_MS = 2_000L

    data class Line(
        val url: String,
        val userAgent: String?,
        val referrer: String?,
        val headers: Map<String, String>,
    ) {
        // Use length-prefixed fields and sorted headers so identities survive playlist reordering.
        fun fingerprint(): String {
            val fields = listOf(url, userAgent.orEmpty(), referrer.orEmpty()) +
                headers.toSortedMap().flatMap { (key, value) -> listOf(key, value) }
            val encoded = fields.joinToString("") { "${it.length}:$it" }
            return MessageDigest.getInstance("SHA-256").digest(encoded.toByteArray())
                .toHexString()
        }
    }

    fun line(channel: Channel): Line =
        Line(channel.url, channel.userAgent, channel.referrer, channel.customHeaders)

    fun nextIndex(group: ChannelGroup, after: Int, tried: Set<Line>): Int? {
        val count = group.variants.size
        return (1..count).asSequence().map { (after + it) % count }
            .firstOrNull { line(group.variants[it].channel) !in tried }
    }

    fun preferredIndex(group: ChannelGroup, fingerprint: String?): Int? {
        if (fingerprint == null || group.variants.size < 2) return null
        return group.variants.indexOfFirst { line(it.channel).fingerprint() == fingerprint }
            .takeIf { it >= 0 }
    }

    /** One budget per user selection. Retrying or rebuilding a player keeps that budget. */
    sealed interface Recovery {
        data class Switch(val from: Int, val to: Int) : Recovery
        data object LiveEdge : Recovery
        data object Refresh : Recovery
        data object Stop : Recovery
    }

    class Attempts {
        private val tried = mutableSetOf<Line>()
        private var refreshed = false
        private var returnedToLiveEdge = false

        fun onFailure(group: ChannelGroup?, failed: Line, errorCode: String): Recovery {
            if (errorCode == "ERROR_CODE_BEHIND_LIVE_WINDOW" && !returnedToLiveEdge) {
                returnedToLiveEdge = true
                return Recovery.LiveEdge
            }
            if (group != null && group.variants.size > 1) {
                val from = group.variants.indexOfFirst { line(it.channel) == failed }
                if (from < 0) return Recovery.Stop
                tried.add(failed)
                val to = nextIndex(group, from, tried) ?: return Recovery.Stop
                return Recovery.Switch(from, to)
            }
            if (refreshed || errorCode == "FIRST_FRAME_TIMEOUT" || errorCode == "VIDEO_EXCEEDS_CAPABILITIES") return Recovery.Stop
            refreshed = true
            return Recovery.Refresh
        }
    }

    fun hasSevereLoss(sample: RtpDiagnostics.Snapshot, streamUrl: String): Boolean =
        streamUrl.startsWith("rtp://", ignoreCase = true) && sample.uri == streamUrl &&
            sample.receivedPackets >= 100 && sample.lossPercent >= FirstFrameWatchdogPolicy.SEVERE_RTP_LOSS_PERCENT

    private fun preferences(context: Context) =
        context.getSharedPreferences("iptv_working_lines", Context.MODE_PRIVATE)

    private fun key(context: Context, group: ChannelGroup): String {
        val playlist = Prefs.getActiveSourceId(context)
            ?: Prefs.getLiveSource(context).ifBlank { Prefs.getPlaylistFileName(context).orEmpty() }
        return "${playlist.length}:$playlist${group.key}"
    }

    fun preferredIndex(context: Context, group: ChannelGroup): Int? {
        if (group.variants.size < 2) return null
        val prefs = preferences(context)
        val current = key(context, group)
        val saved = prefs.getString(current, null)
        if (saved != null || !group.key.startsWith("station:")) return preferredIndex(group, saved)
        // Old row numbers are only a lookup hint. Require a matching full stream fingerprint.
        val old = current.removeSuffix(group.key) + "entry:${group.defaultChannel.entryIndex}"
        val fingerprint = prefs.getString(old, null) ?: return null
        val index = preferredIndex(group, fingerprint) ?: return null
        prefs.edit().putString(current, fingerprint).apply()
        return index
    }

    fun remember(context: Context, group: ChannelGroup, line: Line) {
        val prefs = preferences(context)
        val key = key(context, group)
        val value = line.fingerprint()
        if (prefs.getString(key, null) != value) prefs.edit().putString(key, value).apply()
    }
}
