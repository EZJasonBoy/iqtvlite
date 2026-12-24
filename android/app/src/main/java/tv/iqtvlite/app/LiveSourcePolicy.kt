package tv.iqtvlite.app

import android.content.Context
import java.security.MessageDigest

internal object LiveSourcePolicy {
    const val LOSS_CHECK_MS = 3_000L
    const val START_TIMEOUT_MS = 6_000L
    const val REBUFFER_TIMEOUT_MS = 6_000L
    const val SINGLE_LINE_TIMEOUT_MS = 15_000L
    const val CONFIRM_PLAYBACK_MS = 2_000L
    /** Continuous healthy playback needed before resetting per-episode recovery budgets (e.g. token expiry). */
    const val SUSTAINED_PLAYBACK_MS = 30_000L
    /** Post-first-frame frozen video watchdog threshold (covers silent decoder/audio-clock freezes). */
    const val LIVE_STALL_TIMEOUT_MS = 12_000L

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

    fun nextIndex(
        group: ChannelGroup,
        after: Int,
        tried: Set<Line>,
        rankUntried: ((List<Int>) -> Int?)? = null,
    ): Int? {
        val count = group.variants.size
        val untried = (1..count).map { (after + it) % count }
            .filter { line(group.variants[it].channel) !in tried }
        if (untried.isEmpty()) return null
        return rankUntried?.invoke(untried)?.takeIf { it in untried } ?: untried.first()
    }

    fun preferredIndex(group: ChannelGroup, fingerprint: String?): Int? {
        if (fingerprint == null || group.variants.size < 2) return null
        return group.variants.indexOfFirst { line(it.channel).fingerprint() == fingerprint }
            .takeIf { it >= 0 }
    }

    /**
     * One failure-episode budget per user selection. Retrying or rebuilding keeps that budget
     * until [Attempts.onSustainedPlayback] confirms sustained healthy playback (so long-running
     * channels with expiring tokens or occasional network blips recover repeatedly without looping
     * forever on a broken channel).
     */
    sealed interface Recovery {
        data class Switch(val from: Int, val to: Int) : Recovery
        data object LiveEdge : Recovery
        /** Fast in-place live reconnect for transient mid-playback EOF/stall/IO glitches. */
        data object Reload : Recovery
        data object Refresh : Recovery
        data object Stop : Recovery
    }

    class Attempts {
        private val tried = mutableSetOf<Line>()
        private var refreshed = false
        private var liveEdgeRetries = 0
        private var reloaded = false

        val liveEdgeAttempts: Int get() = liveEdgeRetries

        /** Backoff before jumping back to live edge: immediate on 1st jump, gentle pause on rapid repeats. */
        fun liveEdgeBackoffMs(): Long = when (liveEdgeRetries) {
            1 -> 0L
            2 -> 400L
            else -> 1_000L
        }

        /** Returns true only while at least one untried backup line remains for [group]. */
        fun hasUntriedAlternate(group: ChannelGroup?, current: Line): Boolean {
            if (group == null || group.variants.size < 2) return false
            val from = group.variants.indexOfFirst { line(it.channel) == current }
            if (from < 0) return false
            return nextIndex(group, from, tried + current) != null
        }

        /** Called once the active live playback runs stably for [SUSTAINED_PLAYBACK_MS]. */
        fun onSustainedPlayback() {
            tried.clear()
            refreshed = false
            liveEdgeRetries = 0
            reloaded = false
        }

        fun onFailure(
            group: ChannelGroup?,
            failed: Line,
            errorCode: String,
            httpStatusCode: Int? = null,
            rankUntried: ((ChannelGroup, List<Int>) -> Int?)? = null,
        ): Recovery {
            if (errorCode == "ERROR_CODE_BEHIND_LIVE_WINDOW" && liveEdgeRetries < MAX_LIVE_EDGE_RETRIES) {
                liveEdgeRetries++
                return Recovery.LiveEdge
            }
            val authOrExpired = httpStatusCode in AUTH_OR_EXPIRED_HTTP_CODES
            if (group != null && group.variants.size > 1) {
                val from = group.variants.indexOfFirst { line(it.channel) == failed }
                if (from < 0) return Recovery.Stop
                tried.add(failed)
                val to = nextIndex(group, from, tried) { candidates -> rankUntried?.invoke(group, candidates) }
                if (to != null) return Recovery.Switch(from, to)
                // All backup lines failed: if they were rejected by expired auth tokens, refresh playlist once.
                if (authOrExpired && !refreshed && errorCode != "VIDEO_EXCEEDS_CAPABILITIES") {
                    refreshed = true
                    tried.clear()
                    return Recovery.Refresh
                }
                return Recovery.Stop
            }
            if (errorCode == "FIRST_FRAME_TIMEOUT" || errorCode == "VIDEO_EXCEEDS_CAPABILITIES") {
                return Recovery.Stop
            }
            // For transient mid-playback drops/stalls (not auth-expired 401/403/404/605), try one quick
            // in-place reload before refreshing the full playlist.
            if (!authOrExpired && !reloaded && isTransientReloadable(errorCode, httpStatusCode)) {
                reloaded = true
                return Recovery.Reload
            }
            if (refreshed) return Recovery.Stop
            refreshed = true
            return Recovery.Refresh
        }

        private companion object {
            const val MAX_LIVE_EDGE_RETRIES = 3
            val AUTH_OR_EXPIRED_HTTP_CODES = setOf(401, 403, 404, 410, 605)
            val TRANSIENT_RELOAD_CODES = setOf(
                "LIVE_STREAM_ENDED",
                "LIVE_PLAYBACK_STALLED",
                "LIVE_BUFFER_TIMEOUT",
                "ERROR_CODE_IO_NETWORK_CONNECTION_FAILED",
                "ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT",
                "ERROR_CODE_IO_UNSPECIFIED",
                "ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE",
            )

            fun isTransientReloadable(errorCode: String, httpStatusCode: Int?): Boolean =
                errorCode in TRANSIENT_RELOAD_CODES || (httpStatusCode != null && httpStatusCode in 500..599)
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
