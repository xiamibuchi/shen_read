package io.shenread.feature.bookshelf

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.designsystem.component.StableLinearProgress
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class ShelfMoreMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test fun loadingIndicatorKeepsContentInPlace() {
        var loading by mutableStateOf(false)
        compose.setContent {
            MaterialTheme {
                Column {
                    StableLinearProgress(loading)
                    Text("进度条下方")
                }
            }
        }
        val initial = compose.onNodeWithText("进度条下方").fetchSemanticsNode().positionInRoot.y
        compose.runOnIdle { loading = true }
        val during = compose.onNodeWithText("进度条下方").fetchSemanticsNode().positionInRoot.y
        compose.runOnIdle { loading = false }
        val after = compose.onNodeWithText("进度条下方").fetchSemanticsNode().positionInRoot.y
        assertEquals(initial, during)
        assertEquals(initial, after)
    }

    @Test fun bookSheetKeepsUsefulActionsAndClosesAfterDelete() {
        var visible by mutableStateOf(true)
        var deleted = 0
        var finished = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize()) {
                    if (visible) {
                        ShelfBookActions(
                            book = BookSummary(BookId("menu"), "测试图书", "作者", null, null),
                            downloading = false,
                            onDismiss = { visible = false },
                            onRead = {}, onDetail = {}, onSwitchSource = {},
                            onPin = {}, onFinish = { finished++ }, onRefresh = {},
                            onDownload = {}, onCancelDownload = {}, onArchive = {}, onRestore = {},
                            onDelete = { deleted++ }, onClearDownloads = {}, onSend = {}, onBackup = {},
                        )
                    }
                }
            }
        }
        compose.onAllNodesWithText("测试图书").onFirst().assertIsDisplayed()
        compose.onNodeWithText("继续阅读").assertIsDisplayed()
        compose.onNodeWithText("分组").assertDoesNotExist()
        compose.onNodeWithText("编辑标签").assertDoesNotExist()
        compose.onNodeWithText("阅读与图书").assertDoesNotExist()
        compose.onNodeWithText("整理").assertDoesNotExist()
        compose.onNodeWithText("标记已读").performScrollTo().performClick()
        assertEquals(1, finished)
        compose.runOnIdle { visible = true }
        compose.onNodeWithText("删除书籍").performScrollTo().performClick()
        compose.onNodeWithText("删除书籍").assertDoesNotExist()
        assertEquals(1, deleted)
    }

    @Test fun shelfMenuOpensBackupPageDirectly() {
        var opened = 0
        compose.setContent {
            MaterialTheme {
                Box(Modifier.fillMaxSize()) { ShelfMoreMenu({}, onBackupPage = { opened++ }) }
            }
        }
        compose.onNodeWithContentDescription("更多操作").performTouchInput { click() }
        compose.onNodeWithTag("more-menu-panel").assertIsDisplayed()
        compose.onNodeWithText("备份与恢复").performClick()
        compose.onNodeWithTag("more-menu-panel").assertDoesNotExist()
        assertEquals(1, opened)
    }

    @Test fun backupPageListsAllActions() {
        var backups = 0
        compose.setContent {
            MaterialTheme {
                ShelfBackupPage({}, {}, { backups++ }, {}, {})
            }
        }
        compose.onNodeWithText("发送书架").assertIsDisplayed()
        compose.onNodeWithText("恢复书架清单").assertIsDisplayed()
        compose.onNodeWithText("恢复阅读备份").assertIsDisplayed()
        compose.onNodeWithText("备份书架清单").performClick()
        assertEquals(1, backups)
    }
}
