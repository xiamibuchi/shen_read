package io.shenread.feature.source

import android.view.KeyEvent
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class SourceMoreMenuTest {
    @get:Rule val compose = createComposeRule()

    @Test fun phoneSheetDismissesOnBackAndAfterAnAction() {
        var created = 0
        var checkedAddresses = 0
        var exports = 0
        compose.setContent {
            MaterialTheme {
                SourceTopBar(
                    {}, {}, {}, {}, {}, { created++ }, {},
                    onExportValid = { exports++ },
                    onImportCheckedAddresses = { checkedAddresses++ },
                )
            }
        }
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithTag("edge-sheet-surface").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("edge-sheet-surface").assertDoesNotExist()
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithText("新建书源").performClick()
        compose.onNodeWithTag("edge-sheet-surface").assertDoesNotExist()
        assertEquals(1, created)
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithText("导入已校验地址清单").performClick()
        assertEquals(1, checkedAddresses)
        compose.onNodeWithContentDescription("更多操作").performClick()
        compose.onNodeWithText("导出有效书源").performClick()
        assertEquals(1, exports)
    }
}

