package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.book.BookGroup
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ShelfDragTransferTest {
    @get:Rule val compose = createComposeRule()
    private fun book(id: String, group: Long = 0) = ShelfEntry(
        book = BookSummary(BookId(id), id, "作者", null, null).copy(groupId = group),
    )

    @Test fun draggingASelectedBookMovesTheWholeSelectionIntoAnExistingFolder() {
        val a = book("a")
        val b = book("b")
        val folder = ShelfEntry(group = BookGroup(9, "目标分组", 0))
        var committed: ShelfTransferDrop? = null
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    listOf(a, b, book("other"), folder), false, true, setOf(a.id, b.id), emptyMap(),
                    {}, {}, { _, _ -> }, onCommitDrop = { drop, done ->
                        committed = drop
                        done(true)
                    },
                    onReorder = {},
                )
            }
        }
        val sourceBounds = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot
        val source = sourceBounds.center
        val target = compose.onNodeWithTag("shelf-folder:9").fetchSemanticsNode().boundsInRoot.center
        val gesture = compose.onNodeWithTag("shelf-books")
        val origin = gesture.fetchSemanticsNode().boundsInRoot.topLeft
        gesture.performTouchInput {
            down(source - origin)
            advanceEventTime(800)
            moveTo(target - origin, delayMillis = 400)
        }
        compose.waitForIdle()
        assertNull("Do not mutate membership before release", committed)
        assertTrue(
            "The floating card must reveal the merge destination underneath",
            compose.onNodeWithTag("shelf-drag-preview").fetchSemanticsNode().boundsInRoot.width < sourceBounds.width,
        )
        gesture.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("a", "b"), committed!!.books.map { it.id.value })
        assertEquals(9L, committed!!.target!!.group!!.id)
    }

    @Test fun folderExitContinuesTheSameGestureAndCommitsTheChosenRootPositionOnlyOnRelease() {
        val drag = ShelfDragState()
        val a = book("a", 1)
        val b = book("b", 1)
        val group = BookGroup(1, "原分组", 0)
        val initial = listOf(ShelfEntry(group = group, members = listOf(a.book!!, b.book!!)), book("c"), book("d"))
        var root by mutableStateOf(initial)
        var open by mutableStateOf(true)
        var committed: ShelfTransferDrop? = null
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    ShelfDragBooks(
                        root, false, true, setOf(a.id, b.id), emptyMap(), {}, {}, { _, _ -> },
                        dragState = drag, externalDragOverlay = open, acceptTransfers = true,
                        onCommitDrop = { drop, done ->
                            committed = drop
                            val positions = drop.order.withIndex().associate { it.value to it.index }
                            root = projectShelfTransfer(initial, drop.books, 1).sortedBy { positions[it.id.value] }
                            open = false
                            done(true)
                        }, onReorder = {},
                    )
                    if (open) {
                        ShelfFolderWindow(group, {}, {}, dragState = drag) {
                            ShelfDragBooks(
                                listOf(a, b), false, true, setOf(a.id, b.id), emptyMap(), {
                                }, {}, { _, _ -> },
                                allowGrouping = false, dragState = drag, externalDragOverlay = true,
                                transferGroup = 1, onReorder = {},
                            )
                        }
                    }
                }
            }
        }
        val gesture = folderGesture()
        val localOrigin = gesture.fetchSemanticsNode().boundsInRoot.topLeft
        val windowOffset = dialogScreenOffset(drag)
        val source = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center - localOrigin
        gesture.performTouchInput {
            down(source)
            advanceEventTime(800)
            moveTo(Offset(1f, drag.folderBounds.center.y) - windowOffset - localOrigin, delayMillis = 400)
        }
        compose.waitForIdle()
        assertTrue("Crossing the window edge hands the pointer to the root shelf", drag.folderExited)
        assertNull(committed)
        val shadow = compose.onNodeWithTag("shelf-drag-preview").getUnclippedBoundsInRoot()
        val area = compose.onNodeWithTag("folder-dismiss-area").getUnclippedBoundsInRoot()
        assertTrue("The full preview stays visible at the left edge", shadow.left >= area.left)
        assertTrue(shadow.right <= area.right && shadow.top >= area.top && shadow.bottom <= area.bottom)
        val rootGesture = compose.onNode(hasTestTag("shelf-books") and !hasAnyAncestor(isDialog()))
        val rootOffset = drag.shelfBounds.topLeft - rootGesture.fetchSemanticsNode().boundsInRoot.topLeft
        val bounds = compose.onNodeWithTag("shelf-book:d").fetchSemanticsNode().boundsInRoot
        val destination = Offset(bounds.right - 2, bounds.top + 2) + rootOffset
        gesture.performTouchInput { moveTo(destination - windowOffset - localOrigin, delayMillis = 400) }
        compose.waitForIdle()
        assertNull(committed)
        gesture.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("c", "a", "b", "d"), committed!!.order)
        assertEquals(1L, committed!!.sourceGroup)
        assertNull(committed!!.target)
        compose.onNodeWithTag("folder-panel").assertDoesNotExist()
    }

    @Test fun cancellingAfterLeavingTheFolderRestoresThePanelWithoutCommitting() {
        assertEscapeCancelled(cancelGesture = true)
    }

    @Test fun releasingOverTheRootToolbarRestoresTheFolderWithoutCommitting() {
        assertEscapeCancelled(cancelGesture = false)
    }

    private fun assertEscapeCancelled(cancelGesture: Boolean) {
        val drag = ShelfDragState()
        val a = book("a", 1)
        val group = BookGroup(1, "原分组", 0)
        var commits = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    ShelfDragBooks(
                        listOf(ShelfEntry(group = group, members = listOf(a.book!!)), book("b")),
                        false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> }, dragState = drag,
                        externalDragOverlay = true, acceptTransfers = true,
                        onCommitDrop = { _, done ->
                            commits++
                            done(true)
                        }, onReorder = {},
                    )
                    ShelfFolderWindow(group, {}, {}, dragState = drag) {
                        ShelfDragBooks(
                            listOf(a), false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> },
                            allowGrouping = false, dragState = drag, externalDragOverlay = true,
                            transferGroup = 1, onReorder = {},
                        )
                    }
                }
            }
        }
        val gesture = folderGesture()
        val origin = gesture.fetchSemanticsNode().boundsInRoot.topLeft
        val offset = dialogScreenOffset(drag)
        val source = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center - origin
        gesture.performTouchInput {
            down(source)
            advanceEventTime(800)
            moveTo(Offset(1f, drag.folderBounds.center.y) - offset - origin, delayMillis = 400)
        }
        compose.waitForIdle()
        assertTrue(drag.folderExited)
        gesture.performTouchInput {
            if (cancelGesture) {
                cancel()
            } else {
                moveTo(Offset(drag.shelfBounds.center.x, drag.shelfBounds.top - 20f) - offset - origin)
                up()
            }
        }
        compose.waitForIdle()
        assertEquals(0, commits)
        assertFalse(drag.folderExited)
        compose.onNodeWithTag("folder-panel").assertIsDisplayed()
    }

    private fun folderGesture() = compose.onNode(hasTestTag("shelf-books") and hasAnyAncestor(isDialog()))
    private fun dialogScreenOffset(drag: ShelfDragState): Offset = drag.folderBounds.topLeft -
        compose.onNodeWithTag("folder-window").fetchSemanticsNode().boundsInRoot.topLeft
}
