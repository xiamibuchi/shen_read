package io.shenread.feature.reader

import io.shenread.core.model.settings.ReaderScreenTimeout
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ReaderScreenLeaseTest {
    @Test fun autoTurnKeepsTheScreenOnWithSystemTimeoutOnlyWhileResumed() = runTest {
        var awake = false
        val lease = ReaderScreenLease(backgroundScope, false) { awake = it }
        lease.configure(ReaderScreenTimeout.SYSTEM, true, autoTurn = true)
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue(awake)
        lease.setActive(false)
        assertFalse(awake)
        lease.setActive(true)
        assertTrue(awake)
        lease.configure(ReaderScreenTimeout.SYSTEM, true, autoTurn = false)
        assertFalse(awake)
    }

    @Test fun finishingAutoTurnRestartsTheConfiguredIdleTimeout() = runTest {
        var awake = false
        val lease = ReaderScreenLease(backgroundScope, false) { awake = it }
        lease.configure(ReaderScreenTimeout.ONE_MINUTE, true)
        runCurrent()
        advanceTimeBy(50_000)
        lease.configure(ReaderScreenTimeout.ONE_MINUTE, true, autoTurn = true)
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue(awake)
        lease.configure(ReaderScreenTimeout.ONE_MINUTE, true, autoTurn = false)
        runCurrent()
        advanceTimeBy(59_000)
        assertTrue(awake)
        advanceTimeBy(1_000)
        runCurrent()
        assertFalse(awake)
    }

    @Test fun interactionRenewsTheLeaseAndIdleExpiryReleasesIt() = runTest {
        var awake = false
        val lease = ReaderScreenLease(backgroundScope, false) { awake = it }
        lease.configure(ReaderScreenTimeout.ONE_MINUTE, true)
        runCurrent()
        assertTrue(awake)
        advanceTimeBy(40_000)
        lease.interaction()
        runCurrent()
        advanceTimeBy(40_000)
        runCurrent()
        assertTrue(awake)
        advanceTimeBy(20_000)
        runCurrent()
        assertFalse(awake)
        lease.interaction()
        assertTrue(awake)
        lease.release()
        assertFalse(awake)
    }

    @Test fun pauseResumeAndExitDoNotLeaveTheScreenHeldAwake() = runTest {
        var awake = false
        val lease = ReaderScreenLease(backgroundScope, false) { awake = it }
        lease.configure(ReaderScreenTimeout.ALWAYS, true)
        assertTrue(awake)
        advanceTimeBy(86_400_000)
        runCurrent()
        assertTrue(awake)
        lease.setActive(false)
        assertFalse(awake)
        lease.setActive(true)
        assertTrue(awake)
        lease.release()
        assertFalse(awake)
        advanceTimeBy(3_600_000)
        runCurrent()
        assertFalse(awake)
    }

    @Test fun switchingToSystemCancelsTheOldTimerAndRetainsAnExistingOwnersFlag() = runTest {
        var awake = true
        val lease = ReaderScreenLease(backgroundScope, true) { awake = it }
        lease.configure(ReaderScreenTimeout.ONE_MINUTE, true)
        lease.configure(ReaderScreenTimeout.SYSTEM, true)
        advanceTimeBy(120_000)
        runCurrent()
        assertTrue(awake)
        lease.release()
        assertTrue(awake)
    }

    @Test fun changingTimeoutDiscardsTheEarlierDeadline() = runTest {
        var awake = false
        val lease = ReaderScreenLease(backgroundScope, false) { awake = it }
        lease.configure(ReaderScreenTimeout.ONE_MINUTE, true)
        runCurrent()
        advanceTimeBy(40_000)
        lease.configure(ReaderScreenTimeout.TWO_MINUTES, true)
        runCurrent()
        advanceTimeBy(40_000)
        runCurrent()
        assertTrue(awake)
        advanceTimeBy(80_000)
        runCurrent()
        assertFalse(awake)
    }
}
