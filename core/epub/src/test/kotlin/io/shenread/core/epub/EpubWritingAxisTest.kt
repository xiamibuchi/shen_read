package io.shenread.core.epub

import org.junit.Assert.*
import org.junit.Test

class EpubWritingAxisTest {
    @Test fun normalProseKeepsItsExistingHorizontalGesture() {
        val axis = EpubWritingAxis.fromCss("horizontal-tb")
        assertFalse(axis.vertical)
        assertTrue(axis.gestureForward(-100f))
        assertFalse(axis.gestureForward(100f))
    }

    @Test fun verticalColumnsAdvanceInTheirOwnBlockDirection() {
        val right = EpubWritingAxis.fromCss("vertical-rl")
        assertTrue(right.vertical)
        assertEquals(-1, right.scrollSign(true))
        assertEquals(1, right.scrollSign(false))
        assertTrue(right.gestureForward(100f))
        val left = EpubWritingAxis.fromCss("vertical-lr")
        assertEquals(1, left.scrollSign(true))
        assertTrue(left.gestureForward(-100f))
    }

    @Test fun mixedResourcesCanReturnToHorizontalWithoutKeepingThePreviousAxis() {
        assertEquals(EpubWritingAxis.VERTICAL_RL, EpubWritingAxis.fromCss("sideways-rl"))
        assertEquals(EpubWritingAxis.HORIZONTAL, EpubWritingAxis.fromCss("horizontal-tb"))
        assertEquals(EpubWritingAxis.HORIZONTAL, EpubWritingAxis.fromCss(""))
    }
}
