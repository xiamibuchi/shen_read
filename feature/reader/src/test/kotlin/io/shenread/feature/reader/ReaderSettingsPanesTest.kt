package io.shenread.feature.reader

import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import io.shenread.core.designsystem.window.SeparatingFold
import io.shenread.core.designsystem.window.ShenWindowWidth
import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderSettingsPanesTest {
    @Test fun compactAndMediumWindowsKeepTheReaderFullWidthUnderTheBottomSheet() {
        val phone = IntRect(0, 0, 412, 900)
        val tablet = IntRect(0, 0, 760, 900)
        assertEquals(ReaderSettingsPanes(phone), panes(phone, ShenWindowWidth.Compact))
        assertEquals(ReaderSettingsPanes(tablet), panes(tablet, ShenWindowWidth.Medium))
    }

    @Test fun expandedWindowsReserve440DpForSettingsOnlyWhileOpen() {
        val window = IntRect(0, 0, 1000, 900)
        assertEquals(
            ReaderSettingsPanes(IntRect(0, 0, 560, 900), IntRect(560, 0, 1000, 900)),
            panes(window, ShenWindowWidth.Expanded),
        )
        assertEquals(
            ReaderSettingsPanes(window),
            readerSettingsPanes(window, emptyList(), IntOffset.Zero, false, 1f, ShenWindowWidth.Expanded),
        )
    }

    @Test fun separatingFoldTakesPrecedenceOverTheWindowWidth() {
        val window = IntRect(0, 0, 800, 700)
        val hinge = SeparatingFold(IntRect(405, 20, 425, 720), vertical = true)
        assertEquals(
            ReaderSettingsPanes(IntRect(0, 0, 395, 700), IntRect(415, 0, 800, 700)),
            readerSettingsPanes(window, listOf(hinge), IntOffset(10, 20), true, 1f, ShenWindowWidth.Medium),
        )
    }

    @Test fun tabletopKeepsTheSettingsBelowTheHinge() {
        val window = IntRect(0, 0, 800, 700)
        val hinge = SeparatingFold(IntRect(0, 320, 800, 340), vertical = false)
        assertEquals(
            ReaderSettingsPanes(IntRect(0, 0, 800, 320), IntRect(0, 340, 800, 700)),
            readerSettingsPanes(window, listOf(hinge), IntOffset.Zero, true, 1f, ShenWindowWidth.Medium),
        )
    }

    private fun panes(window: IntRect, width: ShenWindowWidth) =
        readerSettingsPanes(window, emptyList(), IntOffset.Zero, true, 1f, width)
}
