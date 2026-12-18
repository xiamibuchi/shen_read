package io.shenread.feature.reader

import io.shenread.core.comic.*
import org.junit.Assert.*
import org.junit.Test

class ComicReadingControllerTest {
    @Test fun aNavigationRequestDoesNotAdvanceDisplayedOrSavedProgress() {
        val controller = ComicReadingController()
        val displayed = ComicPageDisplay(ComicProgress(0, 3), listOf(3), 10, 4, 12, ComicPagePart.RIGHT)
        controller.presented(displayed)
        controller.turn(true)
        assertEquals(displayed, controller.display.value)
        assertEquals(ComicPageNavigation(1, true), controller.navigation.value)
    }

    @Test fun firstAndLastScreenCommandsStayInsideTheBook() {
        val controller = ComicReadingController()
        controller.turn(true)
        assertNull(controller.navigation.value)
        controller.presented(ComicPageDisplay(ComicProgress(0, 0), listOf(0), 2, 0, 2, ComicPagePart.WHOLE))
        controller.turn(false)
        assertNull(controller.navigation.value)
        controller.presented(ComicPageDisplay(ComicProgress(0, 1), listOf(1), 2, 1, 2, ComicPagePart.WHOLE))
        controller.turn(true)
        assertNull(controller.navigation.value)
        controller.turn(false)
        assertEquals(ComicPageNavigation(1, false), controller.navigation.value)
        controller.clear()
        assertNull(controller.display.value)
    }
}
