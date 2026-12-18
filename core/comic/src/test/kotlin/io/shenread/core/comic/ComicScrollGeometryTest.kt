package io.shenread.core.comic

import org.junit.Assert.*
import org.junit.Test

class ComicScrollGeometryTest {
    @Test fun veryTallPagesOnlyRenderAViewportSizedWindow() {
        val window = comicPageWindow(-90_000, 120_000, 2400)
        assertEquals(90_000, window.topPx)
        assertEquals(2400, window.heightPx)
        assertEquals(.76f, window.centreY, .0001f)
        assertEquals(117_600, comicPageWindow(-119_000, 120_000, 2400).topPx)
        assertEquals(600, comicPageWindow(1200, 600, 2400).heightPx)
    }

    @Test fun zoomKeepsThePointUnderTheFingersAndRoundTrips() {
        val offset = comicZoomScrollOffset(300, 600f, 1f, 2.5f)
        assertEquals(1650, offset)
        assertEquals(300, comicZoomScrollOffset(offset, 600f, 2.5f, 1f))
        assertEquals(-300f, comicZoomPan(0f, 800f, 1200f, 1f, 2.5f), .001f)
        assertEquals(0f, comicZoomPan(-300f, 800f, 1200f, 2.5f, 1f), .001f)
    }
}
