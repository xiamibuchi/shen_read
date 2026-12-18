package io.shenread.core.common.animation

import org.junit.Assert.*
import org.junit.Test

class ReaderTurnLimiterTest {
    @Test fun admitsAtMostOnePagePerTwoHundredMillisecondsWithoutQueuingRejectedRequests() {
        var time = 0L
        val limiter = ReaderTurnLimiter { time }
        assertNotNull(limiter.acquire())
        repeat(199) {
            time++
            assertNull(limiter.acquire())
        }
        time = 200
        assertNotNull(limiter.acquire())
        time = 399
        assertNull(limiter.acquire())
        time = 400
        assertNotNull(limiter.acquire())
    }

    @Test fun cancelledGestureRefundsOnlyItsOwnAdmission() {
        var time = 0L
        val limiter = ReaderTurnLimiter { time }
        val first = requireNotNull(limiter.acquire())
        first.cancel()
        assertTrue(limiter.canStart())
        first.cancel()
        val committed = requireNotNull(limiter.acquire())
        time = 200
        val cancelled = requireNotNull(limiter.acquire())
        cancelled.cancel()
        assertNotNull(limiter.acquire())
        committed.cancel()
        assertFalse(limiter.canStart())
    }
}
