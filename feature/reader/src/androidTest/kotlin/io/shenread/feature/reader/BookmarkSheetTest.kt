package io.shenread.feature.reader

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class BookmarkSheetTest {
    @get:Rule val compose = createComposeRule()
    private val mark = Bookmark(
        1,
        BookId("book"),
        2,
        "第三节",
        0,
        null,
        0,
        ReadingLocator("r", 0, 2, resource = "epub-v1", epub = EpubLocation("3.xhtml", highlight = "值得记下的原文")),
    )

    @Test fun editCancelAndClearNoteKeepTheSavedPosition() {
        var marks by mutableStateOf(listOf(mark))
        compose.setContent {
            MaterialTheme {
                BookmarkSheet(marks, {}, {}, { id, note, complete ->
                    marks =
                        marks.map { if (it.id == id) it.copy(note = note) else it }
                    complete(true)
                }) {}
            }
        }
        compose.onNodeWithText("值得记下的原文", substring = true).assertIsDisplayed()
        compose.onNodeWithText("添加备注").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("  稍后再读  ")
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("备注：稍后再读", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(mark.copy(note = "稍后再读"), marks.single()) }
        compose.onNodeWithText("编辑备注").performClick()
        compose.onNode(hasSetTextAction()).performTextReplacement("不保存")
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle { assertEquals("稍后再读", marks.single().note) }
        compose.onNodeWithText("编辑备注").performClick()
        compose.onNodeWithText("清空备注").performClick()
        compose.onNodeWithText("保存").performClick()
        compose.runOnIdle { assertEquals(mark, marks.single()) }
    }

    @Test fun bookmarkActionsStaySeparateFromEditingAndDeletedBookmarksDismissTheEditor() {
        var marks by mutableStateOf(listOf(mark))
        var jumped: Bookmark? = null
        compose.setContent {
            MaterialTheme {
                BookmarkSheet(marks, { jumped = it }, { marks = emptyList() }, { _, _, _ -> }) {}
            }
        }
        compose.onNodeWithText("第三节", substring = true).performClick()
        compose.runOnIdle { assertEquals(mark, jumped) }
        compose.onNodeWithText("删除").performClick()
        compose.onNodeWithText("还没有书签，可在阅读菜单中标记当前位置").assertIsDisplayed()
    }

    @Test fun failedAsyncSaveKeepsDraftAndSuccessfulRetryClosesTheEditor() {
        var marks by mutableStateOf(listOf(mark))
        var complete: ((Boolean) -> Unit)? = null
        var submitted: String? = null
        compose.setContent {
            MaterialTheme {
                BookmarkSheet(marks, {}, {}, { _, note, callback ->
                    submitted = note
                    complete = callback
                }) {}
            }
        }
        compose.onNodeWithText("添加备注").performClick()
        compose.onNode(hasSetTextAction()).performTextInput("需要保留的草稿")
        compose.onNodeWithText("保存").performClick()
        compose.onNodeWithText("正在保存").assertIsNotEnabled()
        compose.runOnIdle { complete!!(false) }
        compose.onNodeWithText("备注未保存，内容已保留，请重试").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).assertTextContains("需要保留的草稿")
        compose.onNodeWithText("保存").performClick()
        compose.runOnIdle {
            marks = listOf(mark.copy(note = submitted))
            complete!!(true)
        }
        compose.onNodeWithText("书签备注").assertDoesNotExist()
        compose.onNodeWithText("备注：需要保留的草稿", substring = true).assertIsDisplayed()
        compose.runOnIdle { assertEquals(mark.locator, marks.single().locator) }
    }
}
