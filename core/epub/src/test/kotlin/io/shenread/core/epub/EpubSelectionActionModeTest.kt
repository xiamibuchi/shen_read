package io.shenread.core.epub

import android.content.Context
import android.view.ActionMode
import android.view.MenuItem
import io.mockk.*
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test
import org.readium.r2.navigator.SelectableNavigator
import org.readium.r2.navigator.Selection

@OptIn(ExperimentalCoroutinesApi::class)
class EpubSelectionActionModeTest {
    @Test fun readAloudReceivesSelectionAnchorBeforeActionModeClearsIt() = runTest {
        val reader = mockk<SelectableNavigator>(relaxed = true)
        val mode = mockk<ActionMode>(relaxed = true)
        val item = mockk<MenuItem> { every { itemId } returns R.id.epub_read_aloud }
        val selection = mockk<Selection>(relaxed = true) { every { locator.text.highlight } returns "从这里朗读" }
        val target = io.shenread.core.model.book.EpubLocation(
            "chapter.xhtml",
            cssSelector = "#selected",
            highlight = "从这里朗读",
        )
        coEvery { reader.currentSelection() } returns selection
        var received: io.shenread.core.model.book.EpubLocation? = null
        val callback = EpubSelectionActionMode(mockk(), this, { reader }, onReadAloud = {
            verify(exactly = 0) { reader.clearSelection() }
            received = it
        }, selectionLocation = { target }, onLookup = null)
        assertTrue(callback.onActionItemClicked(mode, item))
        runCurrent()
        assertEquals(target, received)
        verify(exactly = 1) { mode.finish() }
        verify(exactly = 1) { reader.clearSelection() }
    }

    @Test fun selectionOwnershipTracksActualActionModeWithoutRequiringDictionary() = runTest {
        val active = mutableListOf<Boolean>()
        val menu = mockk<android.view.Menu>(relaxed = true)
        val reader = mockk<SelectableNavigator>(relaxed = true)
        val callback = EpubSelectionActionMode(
            mockk(),
            this,
            { reader },
            onSelectionModeChanged = { active += it != null },
            onLookup = null,
        )
        val mode = mockk<ActionMode>()
        assertTrue(callback.onCreateActionMode(mode, menu))
        callback.onDestroyActionMode(mode)
        runCurrent()
        assertEquals(listOf(true, false), active)
        verify(exactly = 0) { menu.add(any<Int>(), R.id.epub_lookup, any<Int>(), any<String>()) }
    }

    @Test fun editReceivesResourceAndContextBeforeSelectionIsCleared() = runTest {
        val reader = mockk<SelectableNavigator>(relaxed = true)
        val mode = mockk<ActionMode>(relaxed = true)
        val item = mockk<MenuItem> { every { itemId } returns R.id.epub_edit }
        val location = io.shenread.core.model.book.EpubLocation(
            "OPS/ch.xhtml",
            highlight = "错字",
            before = "前",
            after = "后",
        )
        val selection = mockk<Selection>(relaxed = true) {
            every { locator.href.toString() } returns location.href
            every { locator.text.highlight } returns location.highlight
            every { locator.text.before } returns location.before
            every { locator.text.after } returns location.after
        }
        coEvery { reader.currentSelection() } returns selection
        var edited: io.shenread.core.model.book.EpubLocation? = null
        val callback = EpubSelectionActionMode(mockk(), this, { reader }, onEdit = {
            verify(exactly = 0) { reader.clearSelection() }
            edited = it
        }, onLookup = {})
        assertTrue(callback.onActionItemClicked(mode, item))
        runCurrent()
        assertEquals(location.href, edited?.href)
        assertEquals(location.highlight, edited?.highlight)
        assertEquals(location.before, edited?.before)
        assertEquals(location.after, edited?.after)
        verify(exactly = 1) { mode.finish() }
        verify(exactly = 1) { reader.clearSelection() }
    }

    @Test fun selectionIsReadBeforeTheMenuFinishesAndOnlyItsHighlightIsLookedUp() = runTest {
        val reader = mockk<SelectableNavigator>(relaxed = true)
        val mode = mockk<ActionMode>(relaxed = true)
        val item = mockk<MenuItem> { every { itemId } returns R.id.epub_lookup }
        val selection = mockk<Selection> { every { locator.text.highlight } returns "龘" }
        val pending = CompletableDeferred<Selection?>()
        coEvery { reader.currentSelection() } coAnswers { pending.await() }
        var word: String? = null
        val callback = EpubSelectionActionMode(mockk<Context>(), this, { reader }) { word = it }

        assertTrue(callback.onActionItemClicked(mode, item))
        runCurrent()
        assertNull(word)
        verify(exactly = 0) { mode.finish() }
        verify(exactly = 0) { reader.clearSelection() }
        // A second tap must not start another lookup while JavaScript is reading the selection.
        callback.onActionItemClicked(mode, item)
        pending.complete(selection)
        runCurrent()
        assertEquals("龘", word)
        coVerify(exactly = 1) { reader.currentSelection() }
        verify(exactly = 1) { mode.finish() }
        verify(exactly = 1) { reader.clearSelection() }
    }

    @Test fun dismissingTheMenuClearsSelectionWithoutLookingUp() = runTest {
        val reader = mockk<SelectableNavigator>(relaxed = true)
        val lookup = mockk<(String) -> Unit>(relaxed = true)
        val callback = EpubSelectionActionMode(mockk(), this, { reader }, onLookup = lookup)
        val mode = mockk<ActionMode>()
        callback.onCreateActionMode(mode, mockk(relaxed = true))
        callback.onDestroyActionMode(mode)
        runCurrent()
        verify { reader.clearSelection() }
        verify(exactly = 0) { lookup(any()) }
    }

    @Test fun replacingFloatingMenuWhileExpandingDoesNotClearNewSelectionOrReleaseOwnership() = runTest {
        val reader = mockk<SelectableNavigator>(relaxed = true)
        val modes = mutableListOf<ActionMode?>()
        val callback =
            EpubSelectionActionMode(mockk(), this, {
                reader
            }, onSelectionModeChanged = { modes += it }, onLookup = null)
        val first = mockk<ActionMode>()
        val next = mockk<ActionMode>()
        val menu = mockk<android.view.Menu>(relaxed = true)
        callback.onCreateActionMode(first, menu)
        callback.onDestroyActionMode(first)
        callback.onCreateActionMode(next, menu)
        runCurrent()
        assertEquals(listOf(first, next), modes)
        verify(exactly = 0) { reader.clearSelection() }
        // A stale destroy delivered after the new menu must also leave its owner untouched.
        callback.onDestroyActionMode(first)
        runCurrent()
        verify(exactly = 0) { reader.clearSelection() }
        callback.onDestroyActionMode(next)
        runCurrent()
        assertNull(modes.last())
        verify(exactly = 1) { reader.clearSelection() }
    }

    @Test fun selectAllKeepsTheMenuAndSelectionAvailable() = runTest {
        val reader = mockk<SelectableNavigator>(relaxed = true)
        val mode = mockk<ActionMode>(relaxed = true)
        val item = mockk<MenuItem> { every { itemId } returns android.R.id.selectAll }
        var selectedAll = false
        val callback = EpubSelectionActionMode(
            mockk(),
            this,
            { reader },
            selectAll = { selectedAll = true },
            onLookup = {},
        )
        callback.onActionItemClicked(mode, item)
        runCurrent()
        assertTrue(selectedAll)
        verify(exactly = 0) { mode.finish() }
        verify(exactly = 0) { reader.clearSelection() }
    }
}
