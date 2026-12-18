package io.shenread.core.ui.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.book.BookBackupContent
import io.shenread.core.model.book.BookBackupRestoreMode
import io.shenread.core.model.book.ReadingBackupPreview
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReadingBackupRestoreDialogTest {
    @get:Rule val compose = createComposeRule()

    @Test fun partialArchiveShowsCoverageAndDefaultsToKeepingGlobalAppearance() {
        var selected: Boolean? = null
        compose.setContent { MaterialTheme { ReadingBackupRestoreDialog(preview(), false, { selected = it }, {}) } }
        compose.onNodeWithText("已缓存 1 / 2 章").assertIsDisplayed()
        compose.onNodeWithText("缓存节选，缺失内容不会自动下载。").assertIsDisplayed()
        compose.onNodeWithTag("reading-backup-confirm").performClick()
        compose.runOnIdle { assertEquals(false, selected) }
    }

    @Test fun userCanExplicitlyRestoreGlobalAppearance() {
        var selected: Boolean? = null
        compose.setContent { MaterialTheme { ReadingBackupRestoreDialog(preview(), false, { selected = it }, {}) } }
        compose.onNode(isToggleable()).performScrollTo().performClick()
        compose.onNodeWithTag("reading-backup-confirm").performClick()
        compose.runOnIdle { assertEquals(true, selected) }
    }

    @Test fun existingBookDisablesRestoreWithoutDiscardingCurrentData() {
        compose.setContent {
            MaterialTheme { ReadingBackupRestoreDialog(preview().copy(conflict = true), false, {}, {}) }
        }
        compose.onNodeWithTag("reading-backup-confirm").assertIsNotEnabled()
    }

    @Test fun matchingBookDefaultsToMergeInsteadOfReplacingProgress() {
        var selected: BookBackupRestoreMode? = null
        compose.setContent {
            MaterialTheme {
                ReadingBackupRestoreDialog(
                    preview().copy(conflict = true, existingCompatible = true),
                    false,
                    {},
                    {},
                    restoreExisting = { selected = it },
                )
            }
        }
        compose.onNodeWithTag("reading-backup-confirm").assertIsEnabled().performClick()
        compose.runOnIdle { assertEquals(BookBackupRestoreMode.MERGE_NOTES, selected) }
    }

    @Test fun dataOnlyArchiveNeedsAnExistingOriginal() {
        compose.setContent {
            MaterialTheme {
                ReadingBackupRestoreDialog(preview().copy(content = BookBackupContent.READING_DATA), false, {}, {})
            }
        }
        compose.onNodeWithTag("reading-backup-confirm").assertIsNotEnabled()
        compose.onNodeWithText("仅阅读数据，不含正文；需要本机已有对应原书。").assertIsDisplayed()
    }

    private fun preview() = ReadingBackupPreview(
        "test", "备份书籍", "作者", false, 1, 2, 0, 0, 3, 2, false, true, null, "白色", 1, false,
    )
}
