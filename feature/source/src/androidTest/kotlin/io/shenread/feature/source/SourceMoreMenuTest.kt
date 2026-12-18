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
        compose.setContent {
            MaterialTheme { SourceTopBar({}, {}, {}, {}, {}, { created++ }, {}, {}) }
        }
        compose.onNodeWithText("更多").performTouchInput { click() }
        compose.onNodeWithTag("edge-sheet-surface").assertIsDisplayed()
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        compose.onNodeWithTag("edge-sheet-surface").assertDoesNotExist()
        compose.onNodeWithText("更多").performTouchInput { click() }
        compose.onNodeWithText("新建书源").performClick()
        compose.onNodeWithTag("edge-sheet-surface").assertDoesNotExist()
        assertEquals(1, created)
    }
}
