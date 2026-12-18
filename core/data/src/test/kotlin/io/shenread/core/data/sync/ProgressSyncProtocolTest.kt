@file:Suppress("MagicNumber")

package io.shenread.core.data.sync

import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Test

class ProgressSyncProtocolTest {
    private val a = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa"
    private val b = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb"
    private fun event(device: String, clock: Map<String, Long>, offset: Long, time: Long = 100) =
        ProgressEvent("a".repeat(64), device, device.take(4), clock, ReadingLocator("revision", offset, 0), time)

    @Test fun offlineBranchesRemainConflictingRegardlessOfTimeOrReadingDirection() {
        val forward = event(a, mapOf(a to 2, b to 1), 900, 1)
        val backward = event(b, mapOf(a to 1, b to 2), 10, Long.MAX_VALUE)
        assertEquals(listOf(forward, backward), ProgressClocks.heads(listOf(backward, forward)))
        assertFalse(ProgressClocks.dominates(forward.clock, backward.clock))
    }

    @Test fun explicitBackwardChoiceDominatesBothBranchesAndDoesNotResurrectOnDelayedRetry() {
        val forward = event(a, mapOf(a to 2, b to 1), 900)
        val backward = event(b, mapOf(a to 1, b to 2), 10)
        val merged = ProgressClocks.merge(listOf(forward.clock, backward.clock))
        val chosen = event(a, merged + (a to 3), 10)
        assertEquals(listOf(chosen), ProgressClocks.heads(listOf(backward, chosen, forward, forward)))
    }

    @Test fun aNewOfflineActionAfterResolutionRemainsARealConflictUntilUserChooses() {
        val chosen = event(a, mapOf(a to 3, b to 2), 10)
        val delayed = event(b, mapOf(a to 1, b to 3), 50)
        assertEquals(2, ProgressClocks.heads(listOf(chosen, delayed)).size)
    }

    @Test fun roundTripPreservesUnicodeQuotesAndCausalIdentity() {
        val original = event(
            a,
            mapOf(b to 4, a to 5),
            88,
        ).copy(deviceName = "平板", locator = ReadingLocator("正文修订一", 88, 0, quote = "𠮷与测试\n文本", sourceKey = "源"))
        assertEquals(original, ProgressWire.decode(ProgressWire.encode(original)))
        assertEquals(original.clock, ProgressWire.decodeClock(ProgressWire.clock(original.clock)))
    }

    @Test fun duplicateIdentityWithDifferentPayloadIsRejected() {
        val original = event(a, mapOf(a to 1), 10)
        assertThrows(IllegalArgumentException::class.java) {
            ProgressClocks.heads(listOf(original, original.copy(locator = original.locator.copy(offset = 20))))
        }
    }

    @Test fun malformedFractionalOverflowAndZeroCountersAreRejected() {
        listOf("1.5", "9223372036854775808", "0", "-1", "\"1\"").forEach { counter ->
            assertThrows(IllegalArgumentException::class.java) { ProgressWire.decodeClock("{\"$a\":$counter}") }
        }
    }

    @Test fun oversizedAndInvalidLocatorsAreRejected() {
        val original = event(a, mapOf(a to 1), 10)
        assertThrows(IllegalArgumentException::class.java) {
            ProgressWire.decode(" ".repeat(ProgressWire.MAX_BYTES + 1))
        }
        assertThrows(IllegalArgumentException::class.java) {
            ProgressWire.decode(ProgressWire.encode(original.copy(locator = original.locator.copy(offset = -1))))
        }
    }
}
