package com.cjlhll.iptv

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * t189 (MANUAL-POLICY-01 / SOURCE-SAVE-02): pure policy for the manual EPG refresh, the saved-source
 * flow and the "one network pass at a time" gate.
 */
object ManualRefreshPolicy {

    /** What a manual EPG request should do — exactly one of these per user action. */
    enum class Action { NONE, CONSUME_FLAG, CALL_SCHEDULER }

    /**
     * The settings row (and the legacy flag) only *raise* a request; the flow pump consumes it once
     * and calls the scheduler. Previously the scheduler was called from both places, which ran the
     * EPG twice (two Toasts, last-update advanced twice).
     */
    fun actionFor(manualFlagRaised: Boolean, pumpAlreadyConsumed: Boolean): Action = when {
        !manualFlagRaised -> Action.NONE
        pumpAlreadyConsumed -> Action.NONE
        else -> Action.CALL_SCHEDULER
    }

    /**
     * t182 (STARTUP-RESET-02): only a *saved* source may reset the startup gate and refresh.
     * Opening (or cancelling) the config screen must not.
     */
    fun shouldRefreshAfterSourceScreen(saved: Boolean): Boolean = saved

    /**
     * t189 (SOURCE-SAVE-02): a single ticket for the network pass, so a 60 s tick, a saved source and
     * a manual refresh can never run concurrently (and a save cannot be followed by a second startup
     * pass). Thread-safe because the scheduler touches it from IO coroutines.
     */
    class RefreshGate {
        private val lock = Mutex()
        private data class Request(val sourceVersion: Long, val playlist: Boolean, val epg: Boolean)
        private val pending = mutableSetOf<Request>()

        fun tryEnter(): Boolean = lock.tryLock()
        fun exit() = lock.unlock()
        fun isInFlight(): Boolean = lock.isLocked

        suspend fun afterCurrent(block: suspend () -> Unit) = lock.withLock { block() }

        // Reserve before waiting. Repeated clicks share one pass, but a distinct task still runs.
        suspend fun manual(sourceVersion: Long, playlist: Boolean, epg: Boolean, block: suspend () -> Unit) {
            val request = Request(sourceVersion, playlist, epg)
            if (!synchronized(pending) { pending.add(request) }) return
            try {
                afterCurrent(block)
            } finally {
                synchronized(pending) { pending.remove(request) }
            }
        }
    }
}
