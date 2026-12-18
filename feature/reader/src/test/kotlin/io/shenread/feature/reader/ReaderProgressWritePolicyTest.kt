package io.shenread.feature.reader

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderProgressWritePolicyTest {
    @Test
    fun `position writes require an active unblocked reader`() {
        assertTrue(allowed())
        assertFalse(allowed(active = false))
        assertFalse(allowed(restoreBlocked = true))
        assertFalse(allowed(sourceMutation = true))
        assertFalse(allowed(correctionBusy = true))
        assertFalse(allowed(speechOwnsProgress = true))
    }

    @Test
    fun `flush keeps accepted writes available while the reader is inactive`() {
        assertTrue(flushAllowed())
        assertFalse(flushAllowed(restoreBlocked = true))
        assertFalse(flushAllowed(speechOwnsProgress = true))
    }

    private fun allowed(
        active: Boolean = true,
        restoreBlocked: Boolean = false,
        sourceMutation: Boolean = false,
        correctionBusy: Boolean = false,
        speechOwnsProgress: Boolean = false,
    ) = ReaderProgressWritePolicy.canRecord(
        active,
        restoreBlocked,
        sourceMutation,
        correctionBusy,
        speechOwnsProgress,
    )

    private fun flushAllowed(
        restoreBlocked: Boolean = false,
        sourceMutation: Boolean = false,
        correctionBusy: Boolean = false,
        speechOwnsProgress: Boolean = false,
    ) = ReaderProgressWritePolicy.canFlush(
        restoreBlocked,
        sourceMutation,
        correctionBusy,
        speechOwnsProgress,
    )
}
