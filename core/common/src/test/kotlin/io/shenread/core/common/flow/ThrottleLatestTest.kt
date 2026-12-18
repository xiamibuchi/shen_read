package io.shenread.core.common.flow

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.*
import org.junit.Assert.assertEquals
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ThrottleLatestTest {
    @Test fun deliversFinalPositionAndHasNoRecurringIdleWakeups() = runTest {
        val source = Channel<Int>(Channel.UNLIMITED)
        val values = mutableListOf<Int>()
        val job = launch { source.receiveAsFlow().throttleLatest(80).collect { values += it } }
        source.send(1)
        runCurrent()
        assertEquals(listOf(1), values)
        repeat(50) { source.send(it + 2) }
        runCurrent()
        advanceUntilIdle()
        assertEquals(listOf(1, 51), values)
        // advanceUntilIdle would never finish with a periodic sampling ticker.
        assertEquals(160L, currentTime)
        advanceTimeBy(1_000_000)
        assertEquals(listOf(1, 51), values)
        job.cancel()
    }
}
