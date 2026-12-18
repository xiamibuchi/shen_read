package io.shenread.feature.reader

import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.*
import org.junit.Test

class SelectionPanelGeometryTest {
    @Test fun simulatorSelectionAtY697KeepsTheToolbarTopAtY499WhenLookupOpens() {
        val geometry = SelectionPanelGeometry(
            IntRect(770, 697, 820, 755),
            IntSize(1080, 2340),
            IntRect(44, 44, 44, 44),
            66,
            992,
            880,
            132,
            3,
        )
        val toolbar = geometry.placement(132, SelectionPanelMode.TOOLBAR)
        val dictionary = geometry.placement(132, SelectionPanelMode.DICTIONARY)
        assertEquals(499, toolbar.offset.y)
        assertEquals(toolbar.offset, dictionary.offset)
        assertEquals(1015, dictionary.height)
    }

    @Test fun dictionaryExpandsFromTheExistingToolbarInsteadOfReanchoringToTheSelection() {
        val geometry = geometry(IntRect(100, 1000, 240, 1050))
        val toolbar = geometry.placement(132, SelectionPanelMode.TOOLBAR)
        val dictionary = geometry.placement(132, SelectionPanelMode.DICTIONARY)
        assertEquals(1015, dictionary.height)
        assertEquals(toolbar.offset, dictionary.offset)
    }

    @Test fun togglingPanelsReusesPlansAndRestoresTheToolbarBase() {
        val geometry = geometry(IntRect(100, 1170, 240, 1220))
        val toolbar = geometry.placement(132, SelectionPanelMode.TOOLBAR)
        val dictionary = geometry.placement(132, SelectionPanelMode.DICTIONARY)
        val more = geometry.placement(132, SelectionPanelMode.MORE)
        assertEquals(972, toolbar.offset.y)
        assertEquals(toolbar.offset, dictionary.offset)
        assertEquals(1015, dictionary.height)
        assertEquals(toolbar.offset, more.offset)
        repeat(20) {
            assertSame(dictionary, geometry.placement(132, SelectionPanelMode.DICTIONARY))
            assertSame(more, geometry.placement(132, SelectionPanelMode.MORE))
            assertSame(toolbar, geometry.placement(132, SelectionPanelMode.TOOLBAR))
        }
    }

    @Test fun topSelectionKeepsItsBaseWhileBottomSelectionGrowsUpward() {
        val top = geometry(IntRect(100, 200, 240, 250))
        assertEquals(316, top.placement(132, SelectionPanelMode.TOOLBAR).offset.y)
        assertEquals(316, top.placement(132, SelectionPanelMode.DICTIONARY).offset.y)
        val bottom = geometry(IntRect(100, 2090, 240, 2140))
        val collapsed = bottom.placement(132, SelectionPanelMode.TOOLBAR)
        val expanded = bottom.placement(132, SelectionPanelMode.DICTIONARY)
        assertEquals(collapsed.offset.y + collapsed.height, expanded.offset.y + expanded.height)
    }

    @Test fun resizedAndWrappedToolbarsHaveNewPlansWithinTheirWindow() {
        val window = IntSize(1920, 1080)
        val insets = IntRect(44, 50, 44, 80)
        val geometry = SelectionPanelGeometry(IntRect(1500, 500, 1700, 550), window, insets, 66, 992, 880, 132, 3)
        val original = geometry.placement(132, SelectionPanelMode.DICTIONARY)
        val wrapped = geometry.placement(264, SelectionPanelMode.DICTIONARY)
        assertNotSame(original, wrapped)
        SelectionPanelMode.entries.forEach {
            val plan = geometry.placement(264, it)
            assertTrue(plan.offset.x >= insets.left)
            assertTrue(plan.offset.x + geometry.width <= window.width - insets.right)
            assertTrue(plan.offset.y >= insets.top)
            assertTrue(plan.offset.y + plan.height <= window.height - insets.bottom)
        }
    }

    private fun geometry(anchor: IntRect) = SelectionPanelGeometry(
        anchor,
        IntSize(1080, 2340),
        IntRect(44, 189, 44, 176),
        66,
        992,
        880,
        132,
        3,
    )
}
