package io.shenread.core.ui.component

import io.shenread.core.comic.*
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.ComicSpreadMode
import org.junit.Assert.*
import org.junit.Test

class ComicHostStateTest {
    private val settings = ComicReaderSettings(spreadMode = ComicSpreadMode.SPLIT)

    @Test fun oldReadyPagesCannotOverwriteAPendingHalfPageCommand() {
        val groups = comicSpreads(3, mapOf(1 to 2f), settings)
        val saved = ComicProgress(0, 1).displayed(ComicPanel(1, ComicPagePart.LEFT), PageViewport())
        val state = ComicHostState(saved, null)
        state.navigate(ComicPageNavigation(1, true), groups)
        assertEquals(ComicPagePart.RIGHT, state.focused.viewport?.comicPart)
        assertNull(state.settled(1, groups, ComicPanel(1, ComicPagePart.LEFT), PageViewport(), true))
        val accepted = state.settled(2, groups, ComicPanel(1, ComicPagePart.RIGHT), PageViewport(), true)
        assertEquals(1, accepted?.itemIndex)
        assertEquals(ComicPagePart.RIGHT, accepted?.viewport?.comicPart)
    }

    @Test fun imageMetadataRegroupingKeepsTheVisibleTargetInsteadOfThePreviousSavedPage() {
        val unknown = comicSpreads(4, emptyMap(), settings)
        val state = ComicHostState(ComicProgress(0, 0), null)
        state.selected(1, unknown)
        assertEquals(1, state.focused.itemIndex)
        val discovered = comicSpreads(4, mapOf(1 to 2f), settings)
        val group = discovered.spreadForSource(state.focused.itemIndex, state.focused.viewport)
        assertEquals(listOf(ComicPanel(1, ComicPagePart.LEFT)), discovered[group])
    }

    @Test fun reopeningWithAnOldCommandDoesNotReplayIt() {
        val groups = comicSpreads(4, mapOf(1 to 2f), settings)
        val saved = ComicProgress(0, 1).displayed(ComicPanel(1, ComicPagePart.RIGHT), PageViewport())
        val state = ComicHostState(saved, 3L)
        state.navigate(ComicPageNavigation(3, false), groups)
        assertEquals(saved, state.focused)
        assertEquals(0L, state.navigationRequest)
    }

    @Test fun aRejectedBoundaryCommandDoesNotKeepNavigationPending() {
        val groups = comicSpreads(2, emptyMap(), settings)
        val state = ComicHostState(ComicProgress(0, 0), null)
        state.navigate(ComicPageNavigation(1, false), groups)
        state.selected(1, groups)
        assertEquals(1, state.focused.itemIndex)
        assertNotNull(state.settled(1, groups, ComicPanel(1), PageViewport(), false))
    }

    @Test fun continuousCropPublishesOriginalCoordinatesAndRestoresThemOnce() {
        val groups = comicSpreads(1, emptyMap(), settings)
        val mapping = ComicViewportMapping(ComicImageRegion(10, 20, 190, 380), 200, 400)
        val layout = ComicHostLayout(groups, 1, mapOf(0 to .5f), mutableMapOf(ComicPanel(0) to mapping), true)
        val state = ComicHostState(ComicProgress(0, 0), null)
        var saved: ComicProgress? = null
        commitComicPosition(state, layout, 0, ComicPanel(0), PageViewport(.7f, .8f), { saved = it }, {})
        assertEquals(.77f, requireNotNull(saved?.viewport).y, .00001f)
        assertEquals(.8f, requireNotNull(layout.toSurface(0, saved?.viewport)).y, .00001f)
    }
}
