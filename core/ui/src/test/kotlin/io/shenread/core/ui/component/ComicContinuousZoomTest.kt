package io.shenread.core.ui.component

import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicReadingAxis
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicContinuousZoomTest {
    @Test fun lateNeighbourMetadataDoesNotReuseTheEntryPagesSavedCoordinate() {
        val saved = PageViewport(y = .8f)
        val zoom = ComicContinuousZoom(saved, ComicReadingAxis.HORIZONTAL)
        zoom.initialize(800f, saved, 24_000f, 0)
        zoom.initialize(800f, saved, 800f, 1)
        zoom.initialize(800f, saved, 24_000f, 1)
        assertEquals(400f / 24_000f, zoom.centreForPage(1, 800f), .001f)
    }

    @Test fun aTallNeighbourStartsAtTheTopBeforeAndAfterBecomingCurrent() {
        val zoom = ComicContinuousZoom(null, ComicReadingAxis.HORIZONTAL)
        zoom.initialize(800f, null, 800f, 0)
        assertEquals(0f, zoom.centreForPage(1, 800f), .001f)
        zoom.initialize(800f, null, 24_000f, 1)
        assertEquals(400f / 24_000f, zoom.centreForPage(1, 800f), .001f)
    }

    @Test fun returningToTheTallPageKeepsItsOwnCrossPosition() {
        val saved = PageViewport(y = .75f)
        val zoom = ComicContinuousZoom(saved, ComicReadingAxis.HORIZONTAL)
        zoom.initialize(800f, saved, 24_000f, 0)
        zoom.initialize(800f, saved, 800f, 1)
        assertEquals(.75f, zoom.centreForPage(0, 800f), .001f)
        zoom.initialize(800f, saved, 24_000f, 0)
        assertEquals(.75f, zoom.centreForPage(0, 800f), .001f)
    }

    @Test fun lateTallPageMetadataRestoresTheSavedSourceCoordinate() {
        val saved = PageViewport(y = .8f)
        val zoom = ComicContinuousZoom(saved, ComicReadingAxis.HORIZONTAL)
        zoom.initialize(800f, saved, 800f)
        zoom.initialize(800f, saved, 24_000f)
        assertEquals(.8f, zoom.centreForPage(0, 800f), .001f)
    }
}
