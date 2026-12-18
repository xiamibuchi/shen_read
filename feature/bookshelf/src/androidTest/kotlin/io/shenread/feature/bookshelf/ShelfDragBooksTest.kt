package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ShelfDragBooksTest {
    @get:Rule val compose = createComposeRule()

    @Test fun longDragReordersGrid() {
        val books = listOf("a", "b", "c").map { BookSummary(BookId(it), it, "作者", null, null) }
        var result = emptyList<BookId>()
        compose.setContent {
            MaterialTheme {
                androidx.compose.foundation.layout.Box(Modifier.fillMaxSize()) {
                    ShelfDragBooks(
                        books.map {
                            ShelfEntry(book = it)
                        },
                        false,
                        false,
                        emptySet(),
                        emptyMap(),
                        {},
                        {},
                        { _, _ -> },
                    ) {
                        result =
                            it
                    }
                }
            }
        }
        compose.waitForIdle()
        val first = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center
        val secondBounds = compose.onNodeWithTag("shelf-book:b").fetchSemanticsNode().boundsInRoot
        val second = androidx.compose.ui.geometry.Offset(secondBounds.right - 4, secondBounds.top + 4)
        val root = compose.onNodeWithTag("shelf-books").fetchSemanticsNode().boundsInRoot.topLeft
        compose.onNodeWithTag("shelf-books").performTouchInput {
            down(first - root)
            advanceEventTime(800)
            moveTo(second - root)
            advanceEventTime(100)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c").map(::BookId), result)
    }

    @Test fun longPressShowsSelectionAndDragHidesCheckboxes() {
        val books = listOf("a", "b", "c").map { BookSummary(BookId(it), it, "作者", null, null) }
        var choosing by mutableStateOf(false)
        var result = emptyList<BookId>()
        var reads = 0
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    books.map {
                        ShelfEntry(book = it)
                    },
                    false, choosing, emptySet(), emptyMap(), { reads++ }, {}, { _, _ -> },
                    onLongPress = { choosing = true },
                    onReorder = { result = it },
                )
            }
        }
        val firstNode = compose.onNodeWithTag("shelf-book:a")
        firstNode.performTouchInput {
            down(center)
            advanceEventTime(800)
            up()
        }
        compose.waitForIdle()
        assertEquals(0, reads)
        compose.onNodeWithContentDescription("选择a", useUnmergedTree = true).assertExists().assertIsOff()
        val first = firstNode.fetchSemanticsNode().boundsInRoot.center
        val secondBounds = compose.onNodeWithTag("shelf-book:b").fetchSemanticsNode().boundsInRoot
        val second = androidx.compose.ui.geometry.Offset(secondBounds.right - 4, secondBounds.top + 4)
        val root = compose.onNodeWithTag("shelf-books").fetchSemanticsNode().boundsInRoot.topLeft
        compose.onNodeWithTag("shelf-books").performTouchInput {
            down(first - root)
            advanceEventTime(800)
            moveTo(second - root)
        }
        compose.onNodeWithContentDescription("选择a", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithContentDescription("选择b", useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithTag("shelf-books").performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c").map(::BookId), result)
        compose.onNodeWithContentDescription("选择a", useUnmergedTree = true).assertExists().assertIsOff()
    }

    @Test fun longDragReordersList() {
        val books = listOf("a", "b", "c").map { BookSummary(BookId(it), it, "作者", null, null) }
        var result = emptyList<BookId>()
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    books.map {
                        ShelfEntry(book = it)
                    },
                    true,
                    false,
                    emptySet(),
                    emptyMap(),
                    {},
                    {},
                    { _, _ -> },
                ) {
                    result =
                        it
                }
            }
        }
        compose.waitForIdle()
        val first = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center
        val secondBounds = compose.onNodeWithTag("shelf-book:b").fetchSemanticsNode().boundsInRoot
        val second = androidx.compose.ui.geometry.Offset(secondBounds.right - 4, secondBounds.top + 4)
        val root = compose.onNodeWithTag("shelf-books").fetchSemanticsNode().boundsInRoot.topLeft
        compose.onNodeWithTag("shelf-books").performTouchInput {
            down(first - root)
            advanceEventTime(800)
            moveTo(second - root)
            advanceEventTime(100)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c").map(::BookId), result)
    }

    @Test fun dropBookOnBookAndFolderUsesMergeTarget() {
        val a = BookSummary(BookId("a"), "a", "", null, null)
        val b = a.copy(id = BookId("b"), name = "b")
        val folder = ShelfEntry(group = io.shenread.core.model.book.BookGroup(91, "folder", 0), members = listOf(b))
        var result: ShelfEntry? = null
        var folders by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    listOf(ShelfEntry(book = a), if (folders) folder else ShelfEntry(book = b)),
                    false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> },
                    onDrop = { _, target -> result = target }, onReorder = {},
                )
            }
        }
        fun drop(targetTag: String) {
            compose.waitForIdle()
            val source = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center
            val target = compose.onNodeWithTag(targetTag).fetchSemanticsNode().boundsInRoot.center
            val root = compose.onNodeWithTag("shelf-books").fetchSemanticsNode().boundsInRoot.topLeft
            compose.onNodeWithTag("shelf-books").performTouchInput {
                down(source - root)
                advanceEventTime(800)
                moveTo(target - root)
                advanceEventTime(100)
                up()
            }
            compose.waitForIdle()
        }
        drop("shelf-book:b")
        assertEquals(b.id, result?.book?.id)
        compose.runOnIdle {
            folders = true
            result = null
        }
        drop("shelf-folder:91")
        assertEquals(91L, result?.group?.id)
    }

    @Test fun folderCanBeDraggedAndShowsSelectionAtLongPress() {
        val entries = listOf(91L, 92L).map {
            ShelfEntry(group = io.shenread.core.model.book.BookGroup(it, "分组$it", 0))
        }
        var choosing by mutableStateOf(false)
        var selected by mutableStateOf(emptySet<Long>())
        var opened = 0
        var result = emptyList<BookId>()
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    entries, false, choosing, emptySet(), emptyMap(), {}, {}, { _, _ -> },
                    onLongPress = { choosing = true }, selectedFolders = selected,
                    onSelectFolder = { selected = setOf(it) }, onReorder = { result = it },
                    onFolder = { opened++ },
                )
            }
        }
        val source = compose.onNodeWithTag("shelf-folder:91").fetchSemanticsNode().boundsInRoot.center
        val target = compose.onNodeWithTag("shelf-folder:92").fetchSemanticsNode().boundsInRoot.center
        val origin = compose.onNodeWithTag("shelf-books").fetchSemanticsNode().boundsInRoot.topLeft
        compose.onNodeWithTag("shelf-books").performTouchInput {
            down(source - origin)
            advanceEventTime(800)
            moveTo(target - origin)
            advanceEventTime(100)
            up()
        }
        compose.waitForIdle()
        assertEquals(listOf("shelf-folder:92", "shelf-folder:91").map(::BookId), result)
        compose.onNodeWithTag("shelf-folder:91").performTouchInput { longClick() }
        compose.onNodeWithContentDescription("选择分组分组91", useUnmergedTree = true).assertIsOff()
        compose.onNodeWithTag("shelf-folder:91").performClick()
        assertEquals(1, opened)
        compose.onNodeWithContentDescription("选择分组分组91", useUnmergedTree = true).assertIsOff().performClick()
        compose.onNodeWithContentDescription("选择分组分组91", useUnmergedTree = true).assertIsOn()
    }

    @Test fun slowDragAndStationaryHoverKeepTheSameMergeTarget() {
        val entries = listOf("a", "b", "c").map {
            ShelfEntry(book = BookSummary(BookId(it), it, "", null, null))
        }
        var dropped: BookId? = null
        var reorders = 0
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    entries, false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> },
                    onDrop = { _, target -> dropped = target.id }, onReorder = { reorders++ },
                )
            }
        }
        val source = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center
        val target = compose.onNodeWithTag("shelf-book:b").fetchSemanticsNode().boundsInRoot.center
        val root = compose.onNodeWithTag("shelf-books")
        val origin = root.fetchSemanticsNode().boundsInRoot.topLeft
        root.performTouchInput {
            down(source - origin)
            advanceEventTime(800)
            moveTo(target - origin, delayMillis = 400)
        }
        // Let multiple layout/auto-scroll frames run while the finger stays down.
        Thread.sleep(600)
        compose.waitForIdle()
        val after = compose.onNodeWithTag("shelf-book:b").fetchSemanticsNode().boundsInRoot.center
        assertEquals(target.x, after.x, 1f)
        assertEquals(target.y, after.y, 1f)
        root.performTouchInput {
            moveTo(target - origin + androidx.compose.ui.geometry.Offset(2f, -2f))
            up()
        }
        compose.waitForIdle()
        assertEquals(BookId("b"), dropped)
        assertEquals(0, reorders)
    }

    @Test fun stationaryFingerDoesNotReverseACompletedReorder() {
        val entries = listOf("a", "b", "c").map {
            ShelfEntry(book = BookSummary(BookId(it), it, "", null, null))
        }
        var result = emptyList<BookId>()
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    entries, false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> },
                    allowGrouping = false, onReorder = { result = it },
                )
            }
        }
        val source = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center
        val target = compose.onNodeWithTag("shelf-book:b").fetchSemanticsNode().boundsInRoot.center
        val root = compose.onNodeWithTag("shelf-books")
        val origin = root.fetchSemanticsNode().boundsInRoot.topLeft
        root.performTouchInput {
            down(source - origin)
            advanceEventTime(800)
            moveTo(target - origin)
        }
        Thread.sleep(900)
        compose.waitForIdle()
        root.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf("b", "a", "c").map(::BookId), result)
    }

    @Test fun edgeScrollKeepsDraggingAfterSourceLeavesViewport() {
        val entries = (1..40).map {
            ShelfEntry(book = BookSummary(BookId("book-$it"), "书籍$it", "", null, null))
        }
        var result = emptyList<BookId>()
        compose.setContent {
            MaterialTheme {
                ShelfDragBooks(
                    entries, false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> },
                    allowGrouping = false, onReorder = { result = it },
                )
            }
        }
        val root = compose.onNodeWithTag("shelf-books")
        val bounds = root.fetchSemanticsNode().boundsInRoot
        val source =
            compose.onNodeWithTag("shelf-book:book-1").fetchSemanticsNode().boundsInRoot.center - bounds.topLeft
        root.performTouchInput {
            down(source)
            advanceEventTime(800)
            moveTo(androidx.compose.ui.geometry.Offset(source.x, bounds.height - 12))
        }
        compose.mainClock.advanceTimeBy(1800)
        compose.waitForIdle()
        compose.onNodeWithTag("shelf-book:book-2").assertIsNotDisplayed()
        val visible = compose.onAllNodes(
            SemanticsMatcher("visible book") {
                it.config.getOrNull(androidx.compose.ui.semantics.SemanticsProperties.TestTag)
                    ?.startsWith("shelf-book:book-") == true
            },
        ).fetchSemanticsNodes().filter {
            bounds.contains(it.boundsInRoot.center)
        }
        val destination = visible.maxBy { it.boundsInRoot.center.y }.boundsInRoot.center - bounds.topLeft
        root.performTouchInput {
            moveTo(destination)
            up()
        }
        compose.waitForIdle()
        org.junit.Assert.assertTrue(
            "Dragged book should follow the scrolled shelf",
            result.indexOf(BookId("book-1")) > 2,
        )
        assertEquals(entries.map { it.id }.toSet(), result.toSet())
    }

    @Test fun historyLongPressShowsUncheckedSelection() {
        val book = BookSummary(BookId("a"), "a", "作者", null, null)
        var choosing by mutableStateOf(false)
        var reads = 0
        compose.setContent {
            MaterialTheme {
                ShelfHistory(
                    books = listOf(book),
                    choosing = choosing,
                    selection = emptySet(),
                    downloads = emptyMap(),
                    sessionStats = emptyMap(),
                    onSessionDetails = {},
                    onRead = { reads++ },
                    onSelect = {},
                    onMore = { _, _ -> },
                    onLongPress = { choosing = true },
                )
            }
        }
        compose.onNodeWithTag("shelf-book:a").performTouchInput {
            down(center)
            advanceEventTime(800)
            up()
        }
        compose.waitForIdle()
        assertEquals(0, reads)
        compose.onNodeWithContentDescription("选择a", useUnmergedTree = true).assertExists().assertIsOff()
    }
}
