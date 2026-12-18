package io.shenread.core.comic

import org.junit.Assert.*
import org.junit.Test

class ComicZoomPolicyTest {
    @Test fun doubleTapAlwaysRestoresAnAlreadyMagnifiedPage() {
        assertEquals(2.5f, ComicZoomPolicy.doubleTapTarget(1f), 0f)
        assertEquals(1f, ComicZoomPolicy.doubleTapTarget(1.2f), 0f)
        assertEquals(1f, ComicZoomPolicy.doubleTapTarget(4f), 0f)
    }

    @Test fun zoomedPanStopsAtBothEdgesEvenForPagesSmallerThanTheViewport() {
        assertEquals(0, comicZoomedMainOffset(-200, 3000, 800))
        assertEquals(2200, comicZoomedMainOffset(6000, 3000, 800))
        assertEquals(0, comicZoomedMainOffset(100, 300, 800))
    }

    @Test fun readableLongPageFitDoesNotDependOnZoomOrReadingAxis() {
        assertTrue(ComicZoomPolicy.fitWidth(720, 24000))
        assertFalse(ComicZoomPolicy.fitWidth(720, 1080))
        assertFalse(ComicZoomPolicy.fitWidth(0, 1080))
    }
}
