package io.shenread.core.common.performance

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderStartupGateTest {
    @Test fun maintenanceWaitsForEveryFirstPageAndCloseIsIdempotent() = runTest {
        val gate = ReaderStartupGate(backgroundScope, quietMillis = 10)
        val first = gate.begin()
        val second = gate.begin()
        var ran = false
        gate.defer { ran = true }
        advanceTimeBy(100)
        runCurrent()
        assertFalse(ran)
        first.close()
        first.close()
        advanceTimeBy(100)
        runCurrent()
        assertFalse(ran)
        second.close()
        runCurrent()
        advanceTimeBy(10)
        runCurrent()
        assertTrue(ran)
    }

    @Test fun openingAnotherBookDuringQuietPeriodPostponesWork() = runTest {
        val gate = ReaderStartupGate(backgroundScope, quietMillis = 10)
        var ran = false
        gate.defer { ran = true }
        runCurrent()
        advanceTimeBy(5)
        val opening = gate.begin()
        advanceTimeBy(100)
        runCurrent()
        assertFalse(ran)
        opening.close()
        runCurrent()
        advanceTimeBy(10)
        runCurrent()
        assertTrue(ran)
    }
}
