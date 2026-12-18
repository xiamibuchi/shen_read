package io.shenread.core.ui.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.source.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class SourceBackupRestoreDialogTest {
    @get:Rule val compose = createComposeRule()
    private val preview = SourceBackupPreview("preview", 0, listOf(SourceBackupEntry("同地址规则", "url", true, true)))

    @Test fun defaultRestoreKeepsExistingSourcesAndOverwriteNeedsAnExplicitChoice() {
        var mode: SourceBackupRestoreMode? = null
        compose.setContent { MaterialTheme { SourceBackupRestoreDialog(preview, false, "", { mode = it }, {}) } }
        compose.runOnIdle { assertNull(mode) }
        compose.onNodeWithText("确认恢复书源").performClick()
        compose.runOnIdle { assertEquals(SourceBackupRestoreMode.KEEP_EXISTING, mode) }
        compose.onNode(isToggleable()).performScrollTo().performClick()
        compose.onNodeWithText("确认恢复书源").performClick()
        compose.runOnIdle { assertEquals(SourceBackupRestoreMode.UPDATE_MATCHING, mode) }
    }

    @Test fun cancellationDoesNotRestoreAndErrorsRemainVisibleInTheDialog() {
        var dismissed = false
        var restored = false
        compose.setContent {
            MaterialTheme {
                SourceBackupRestoreDialog(
                    preview,
                    false,
                    "本机书源已变化，请重新预览后恢复",
                    { restored = true },
                    { dismissed = true },
                )
            }
        }
        compose.onNodeWithText("本机书源已变化，请重新预览后恢复").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("取消").performClick()
        compose.runOnIdle {
            assertTrue(dismissed)
            assertFalse(restored)
        }
    }
}
