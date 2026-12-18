package io.shenread.core.ui.component

import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicSpreadMode
import org.junit.Assert.assertEquals
import org.junit.Test

class ComicHostLayoutTest {
    private fun layout(direction: ComicReadingDirection, mappings: MutableMap<ComicPanel, ComicViewportMapping>) =
        ComicHostLayout(
            comicSpreads(
                2,
                mapOf(1 to 2f),
                ComicReaderSettings(direction = direction, spreadMode = ComicSpreadMode.SPLIT),
            ),
            2,
            mapOf(1 to 2f),
            mappings,
            true,
        )

    @Test fun aLateMangaSpreadStartsAtTheRightHalfCentreInsteadOfTheSeam() {
        val mappings = mutableMapOf<ComicPanel, ComicViewportMapping>()
        val layout = layout(ComicReadingDirection.RIGHT_TO_LEFT, mappings)
        assertEquals(.5f, requireNotNull(layout.toSurface(1, PageViewport())).x, .001f)
        mappings[ComicPanel(1, ComicPagePart.RIGHT)] =
            ComicViewportMapping(ComicImageRegion(200, 20, 380, 180), 400, 200)
        assertEquals(100f / 180f, requireNotNull(layout.toSurface(1, PageViewport())).x, .001f)
    }

    @Test fun aLateLeftToRightSpreadStartsAtTheLeftHalfCentre() {
        assertEquals(
            .5f,
            requireNotNull(layout(ComicReadingDirection.LEFT_TO_RIGHT, mutableMapOf()).toSurface(1, PageViewport())).x,
            .001f,
        )
    }

    @Test fun anExplicitSavedHalfCoordinateIsNotReplacedByADefaultAnchor() {
        val layout = layout(ComicReadingDirection.RIGHT_TO_LEFT, mutableMapOf())
        val saved = PageViewport(x = .55f, comicPart = ComicPagePart.RIGHT)
        assertEquals(.1f, requireNotNull(layout.toSurface(1, saved)).x, .001f)
        assertEquals(0f, requireNotNull(layout.toSurface(1, PageViewport(x = .5f, zoom = 2f))).x, .001f)
    }
}
