package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.ime
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.text.TextRange
import io.shenread.core.model.book.BookGroup
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

class ShelfFolderWindowTest {
    @get:Rule val compose = createComposeRule()

    @Test fun coverRatioCenteredNameInternalScrollAndOutsideDismissal() {
        var open by mutableStateOf(true)
        val entries = (1..24).map { ShelfEntry(book = BookSummary(BookId("folder-$it"), "书籍$it", "", null, null)) }
        compose.setContent {
            MaterialTheme {
                if (open) {
                    ShelfFolderWindow(BookGroup(1, "我的分组", 0), { open = false }, {}) {
                        ShelfDragBooks(
                            entries, false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> }, onReorder = {},
                        )
                    }
                }
            }
        }
        val panel = compose.onNodeWithTag("folder-panel").fetchSemanticsNode().boundsInRoot
        val name = compose.onNodeWithTag("folder-name").fetchSemanticsNode().boundsInRoot
        assertEquals(panel.center.x, name.center.x, 1f)
        assertEquals(5f / 7f, panel.width / panel.height, 0.02f)
        compose.onNode(hasScrollToIndexAction() and hasAnyAncestor(hasTestTag("folder-panel")))
            .performScrollToKey("folder-24")
        compose.onNodeWithTag("shelf-book:folder-24").assertIsDisplayed()
        compose.onNodeWithText("关闭").assertDoesNotExist()
        compose.onNodeWithTag("folder-dismiss-area").performTouchInput { click(Offset(4f, 4f)) }
        compose.onNodeWithTag("folder-panel").assertDoesNotExist()
    }

    @Test fun draggingOutsideMovesOnlyOnReleaseAndDraggingBackOrCancelKeepsBook() {
        val entry = ShelfEntry(book = BookSummary(BookId("a"), "a", "", null, null))
        var moved = emptyList<BookId>()
        compose.setContent {
            MaterialTheme {
                val drag = remember { ShelfDragState() }
                ShelfFolderWindow(BookGroup(1, "分组", 0), {}, {}, dragState = drag) {
                    ShelfDragBooks(
                        listOf(entry), false, false, emptySet(), emptyMap(), {}, {}, { _, _ -> },
                        allowGrouping = false, dragState = drag, externalDragOverlay = true,
                        onDragOut = { moved = moved + it }, onReorder = {},
                    )
                }
            }
        }
        val root = compose.onNodeWithTag("shelf-books")
        val origin = root.fetchSemanticsNode().boundsInRoot.topLeft
        val source = compose.onNodeWithTag("shelf-book:a").fetchSemanticsNode().boundsInRoot.center - origin
        val panel = compose.onNodeWithTag("folder-panel").fetchSemanticsNode().boundsInRoot
        val outside = Offset(panel.center.x, panel.top - 24f) - origin
        fun start() = root.performTouchInput {
            down(source)
            advanceEventTime(800)
            moveTo(outside, delayMillis = 400)
        }
        start()
        compose.waitForIdle()
        assertEquals(emptyList<BookId>(), moved)
        if (androidx.test.platform.app.InstrumentationRegistry.getArguments().getString("shelfDragCapture") == "true") {
            val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
            val file = java.io.File(context.externalCacheDir, "folder-drag-preview.png")
            val bitmap = compose.onNode(isDialog()).captureToImage()
            file.outputStream().use {
                bitmap.asAndroidBitmap().compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
            }
        }
        root.performTouchInput {
            moveTo(source)
            up()
        }
        compose.waitForIdle()
        assertEquals(emptyList<BookId>(), moved)
        start()
        root.performTouchInput { cancel() }
        compose.waitForIdle()
        assertEquals(emptyList<BookId>(), moved)
        start()
        root.performTouchInput { up() }
        compose.waitForIdle()
        assertEquals(listOf(BookId("a")), moved)
    }

    @Test fun nameEditingSelectsTextAndKeyboardShrinksScrollablePanel() {
        var group by mutableStateOf(BookGroup(1, "原来的分组", 0))
        var imeBottom = 0
        compose.setContent {
            MaterialTheme {
                ShelfFolderWindow(group, {}, { group = group.copy(name = it) }) {
                    val inset = WindowInsets.ime.getBottom(LocalDensity.current)
                    SideEffect { imeBottom = inset }
                }
            }
        }
        val before = compose.onNodeWithTag("folder-panel").fetchSemanticsNode().boundsInRoot.height
        compose.onNodeWithTag("folder-name").performClick()
        compose.onNodeWithTag("folder-name-editor").assertTextEquals("原来的分组")
        compose.waitUntil(10_000) { imeBottom > 0 }
        val after = compose.onNodeWithTag("folder-panel").fetchSemanticsNode().boundsInRoot.height
        assertTrue("Keyboard must reduce panel height", after < before)
        compose.onNodeWithTag("folder-name-editor").performTextReplacement("改好的分组")
        compose.onNodeWithTag("folder-name-editor").performImeAction()
        compose.waitUntil { compose.onAllNodesWithTag("folder-name").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("folder-name").assertTextEquals("改好的分组")
    }

    @Test fun nameEditorSelectsExistingTextAndSubmitsOncePerEdit() {
        val initialName = "原来的分组"
        val submissions = mutableListOf<String>()
        var group by mutableStateOf(BookGroup(1, initialName, 0))
        compose.setContent {
            MaterialTheme {
                ShelfFolderWindow(group, {}, { name ->
                    submissions.add(name)
                    group = group.copy(name = name)
                }) {}
            }
        }

        val title = compose.onNodeWithTag("folder-name")
        val editor = compose.onNodeWithTag("folder-name-editor")
        title.performClick()
        editor.assertIsFocused().assert(
            SemanticsMatcher.expectValue(SemanticsProperties.TextSelectionRange, TextRange(0, initialName.length)),
        )
        compose.onNodeWithContentDescription("清空分组名").performClick()
        editor.assertIsFocused().assertTextEquals("")
        editor.performTextInput("按完成保存")
        editor.performImeAction()
        title.assertTextEquals("按完成保存")

        title.performClick()
        editor.performTextInput("失焦时保存")
        compose.onNodeWithTag("folder-panel").performTouchInput { click() }
        title.assertTextEquals("失焦时保存")
        compose.runOnIdle { assertEquals(listOf("按完成保存", "失焦时保存"), submissions) }
    }
}
