package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.window.DialogWindowProvider
import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderNavigationDrawerTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()
    private val book = Book(BookId("book"), "河岸来信", "作者", "loc_book", null, null, 0, 100, null, null, 0)
    private val bookmark = Bookmark(7, book.id, 3, "第四章", 120, null, 0, ReadingLocator("r", 120, 3))

    @Test fun drawerWindowStaysStillWhileItsContentOpensAndCloses() {
        var animations: Int? = null
        var shown by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (shown) {
                    ReaderTocDrawer({ shown = false }) {
                        val view = LocalView.current
                        SideEffect {
                            animations = generateSequence(view.parent) { it.parent }
                                .filterIsInstance<DialogWindowProvider>().first().window.attributes.windowAnimations
                        }
                        Text("章节")
                    }
                }
            }
        }
        compose.onNodeWithTag("reader-toc-panel").assertIsDisplayed()
        compose.runOnIdle { assertEquals(0, animations) }
        compose.onNodeWithTag("reader-toc-overlay").performTouchInput { click(center.copy(x = width - 1f)) }
        compose.onNodeWithTag("reader-toc-panel").assertDoesNotExist()
    }

    @Test fun tabsKeepTheSameDrawerBoundsAndDirectoryScrollWhileBookmarkChangesPersist() {
        var bookmarks by mutableStateOf(emptyList<Bookmark>())
        var firstIndex = { 0 }
        compose.setContent {
            MaterialTheme {
                val list = rememberLazyListState()
                SideEffect { firstIndex = { list.firstVisibleItemIndex } }
                ReaderNavigationDrawer(
                    book,
                    bookmarks,
                    bookmarks.firstOrNull(),
                    { bookmarks = listOf(bookmark) },
                    {},
                    { bookmarks = emptyList() },
                    { _, _, done -> done(true) },
                    {},
                ) {
                    LazyColumn(
                        Modifier.fillMaxWidth().weight(1f).testTag("test-chapters"),
                        state = list,
                        overscrollEffect = null,
                    ) {
                        items(100) { index -> ReaderDirectoryRow("章节 $index", index == 3) {} }
                    }
                }
            }
        }
        compose.onAllNodesWithText(book.name)[0].assertIsDisplayed()
        val panel = compose.onNodeWithTag("reader-toc-panel")
        val before = panel.fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("test-chapters").performTouchInput { swipeUp() }
        var index = 0
        compose.runOnIdle {
            index = firstIndex()
            assertTrue(index > 0)
        }
        compose.onNodeWithTag("reader-navigation-tab-1").performClick().assertIsSelected()
        compose.onNodeWithText("暂无书签").assertIsDisplayed()
        compose.onNodeWithTag("reader-current-bookmark").performClick()
        compose.onNodeWithText("删除当前页书签").assertIsDisplayed()
        compose.onNodeWithText("第四章").assertIsDisplayed()
        assertEquals(before, panel.fetchSemanticsNode().boundsInRoot)
        compose.onNodeWithTag("reader-navigation-tab-0").performClick().assertIsSelected()
        compose.runOnIdle { assertEquals(index, firstIndex()) }
        compose.onNodeWithTag("reader-navigation-tab-1").performClick()
        compose.onNodeWithTag("reader-current-bookmark").performClick()
        compose.onNodeWithText("暂无书签").assertIsDisplayed()
    }

    @Test fun bookmarkActionsKeepNotesEditingAndDeletionReachable() {
        var bookmarks by mutableStateOf(listOf(bookmark))
        var deleted = false
        compose.setContent {
            MaterialTheme {
                ReaderNavigationDrawer(
                    book,
                    bookmarks,
                    null,
                    {},
                    {},
                    {
                        deleted = true
                        bookmarks = emptyList()
                    },
                    { _, note, done ->
                        bookmarks = listOf(bookmark.copy(note = note))
                        done(true)
                    },
                    {},
                ) { Text("章节") }
            }
        }
        compose.onNodeWithTag("reader-navigation-tab-1").performClick()
        compose.onNodeWithTag("reader-bookmark-actions-7").performClick()
        compose.onNodeWithText("编辑备注").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("阅读感想")
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("阅读感想").assertIsDisplayed()
        compose.onNodeWithTag("reader-bookmark-actions-7").performClick()
        compose.onNodeWithText("删除书签").performClick()
        compose.onNodeWithText("暂无书签").assertIsDisplayed()
        compose.runOnIdle { assertTrue(deleted) }
    }
}
