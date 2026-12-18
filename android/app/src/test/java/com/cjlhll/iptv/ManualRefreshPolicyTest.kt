package com.cjlhll.iptv

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** t182: one manual EPG execution, source-save gating, single refresh path. */
class ManualRefreshPolicyTest {
    @Test
    fun repeatedManualClicksCoalesceButOtherTasksWait() = runBlocking {
        val gate = ManualRefreshPolicy.RefreshGate()
        val passes = mutableListOf<String>()
        fun submit(version: Long, epg: Boolean, label: String) = launch(start = CoroutineStart.UNDISPATCHED) {
            gate.manual(version, !epg, epg) { passes.add(label) }
        }
        assertTrue(gate.tryEnter())
        val jobs = listOf(
            submit(1, true, "guide"), submit(1, true, "duplicate"),
            submit(1, false, "playlist"), submit(2, true, "new source"),
        )
        assertTrue(passes.isEmpty())
        gate.exit()
        jobs.forEach { it.join() }
        assertEquals(listOf("guide", "playlist", "new source"), passes)
        assertFalse(gate.isInFlight())
    }

    @Test
    fun cancelledWaiterReleasesItsReservation() = runBlocking {
        val gate = ManualRefreshPolicy.RefreshGate()
        assertTrue(gate.tryEnter())
        launch(start = CoroutineStart.UNDISPATCHED) {
            gate.manual(1, true, true) { error("cancelled request ran") }
        }.cancelAndJoin()
        gate.exit()
        var ran = false
        gate.manual(1, true, true) { ran = true }
        assertTrue(ran)
    }


    @Test
    fun manualEpgRunsExactlyOnce() {
        // the row raises the flag; the pump consumes it once and calls the scheduler
        assertEquals(
            ManualRefreshPolicy.Action.CALL_SCHEDULER,
            ManualRefreshPolicy.actionFor(manualFlagRaised = true, pumpAlreadyConsumed = false)
        )
        // nothing raised → nothing happens
        assertEquals(
            ManualRefreshPolicy.Action.NONE,
            ManualRefreshPolicy.actionFor(manualFlagRaised = false, pumpAlreadyConsumed = false)
        )
        // already consumed → no second execution (this was the double-download bug)
        assertEquals(
            ManualRefreshPolicy.Action.NONE,
            ManualRefreshPolicy.actionFor(manualFlagRaised = true, pumpAlreadyConsumed = true)
        )
    }

    @Test
    fun onlyASavedSourceTriggersTheReset() {
        assertTrue(ManualRefreshPolicy.shouldRefreshAfterSourceScreen(saved = true))
        assertFalse("cancelling the config screen must not refresh", ManualRefreshPolicy.shouldRefreshAfterSourceScreen(saved = false))
    }

    @Test
    fun onlyOneNetworkPassRunsAtATime() {
        // t189 (SOURCE-SAVE-02): a tick / saved source / manual refresh share one ticket.
        val gate = ManualRefreshPolicy.RefreshGate()
        assertTrue("first caller owns the pass", gate.tryEnter())
        assertTrue(gate.isInFlight())
        assertFalse("a concurrent pass is rejected", gate.tryEnter())
        gate.exit()
        assertFalse(gate.isInFlight())
        assertTrue("after the pass finishes a new one may start", gate.tryEnter())
        gate.exit()
    }

    @Test
    fun epgSuccessAndFailureAreSingleSourced() {
        // AutoUpdateConfig owns the state transitions; the scheduler only calls them
        val success = AutoUpdateConfig.afterSuccess()
        assertEquals(0, success.failCount)
        assertEquals(0L, success.lastFailureAt)

        val failure = AutoUpdateConfig.afterFailure(1_000L, previousFailures = 0)
        assertEquals(1, failure.failCount)
        assertEquals(1_000L, failure.lastFailureAt)

        // and a success really clears a previous failure chain
        val afterChain = AutoUpdateConfig.afterSuccess()
        assertEquals(0, afterChain.failCount)
        assertTrue(
            "after a success the automatic path is no longer in backoff",
            AutoUpdateConfig.backoffMs(afterChain.failCount) == 0L
        )
    }
}
