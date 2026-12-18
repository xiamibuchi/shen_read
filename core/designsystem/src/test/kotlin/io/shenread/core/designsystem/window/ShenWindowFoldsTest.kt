package io.shenread.core.designsystem.window

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Test

class ShenWindowFoldsTest {
    private val window = IntRect(0, 0, 1200, 800)

    @Test
    fun verticalHingeKeepsBothSidesOutsideTheOcclusion() {
        val folds = listOf(SeparatingFold(IntRect(580, 0, 620, 800), vertical = true))

        assertEquals(IntRect(0, 0, 580, 800), paneForAnchor(window, IntOffset(300, 100), folds))
        assertEquals(IntRect(620, 0, 1200, 800), paneForAnchor(window, IntOffset(900, 100), folds))
    }

    @Test
    fun horizontalFoldKeepsThePanelInTheAnchorsHalf() {
        val folds = listOf(SeparatingFold(IntRect(0, 400, 1200, 400), vertical = false))

        assertEquals(IntRect(0, 0, 1200, 400), paneForAnchor(window, IntOffset(700, 100), folds))
        assertEquals(IntRect(0, 400, 1200, 800), paneForAnchor(window, IntOffset(700, 700), folds))
    }

    @Test
    fun noSeparatingFoldUsesTheEntireWindow() {
        assertEquals(window, paneForAnchor(window, IntOffset(700, 100), emptyList()))
    }
}
