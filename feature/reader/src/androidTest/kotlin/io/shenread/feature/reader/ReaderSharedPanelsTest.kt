package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.EdgeToEdgeSheet
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
class ReaderSharedPanelsTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun sharedSheetTouchesBothEdgesAndDismissesWithOutsideTapAndDrag() {
        var shown by mutableStateOf(true)
        compose.setContent {
            MaterialTheme {
                if (shown) {
                    EdgeToEdgeSheet({ shown = false }) {
                        Text("导出选项", Modifier.fillMaxWidth().height(140.dp))
                    }
                }
            }
        }
        val sheet = compose.onNodeWithTag("edge-sheet-surface")
        val bounds = sheet.fetchSemanticsNode().boundsInRoot
        assertEquals(0f, bounds.left, 1f)
        assertEquals(compose.activity.window.decorView.width.toFloat(), bounds.width, 1f)
        compose.onNodeWithText("关闭").assertDoesNotExist()
        compose.onNodeWithContentDescription("Close sheet").performTouchInput { click(center.copy(y = height * .2f)) }
        sheet.assertDoesNotExist()
        compose.runOnIdle { shown = true }
        sheet.performTouchInput { swipeDown(durationMillis = 120) }
        sheet.assertDoesNotExist()
    }

    @Test fun moreTogglesAnExtraToolbarRowWithoutMovingThePaper() {
        val chrome = ReaderChromeState().apply { visible = true }
        compose.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalReaderChrome provides chrome) {
                    ReaderMoreContent {
                        ReaderBookMenu(null, { chrome.visible = false }, {}, {}, {}, onExport = {}, onEditChapter = {})
                    }
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.fillMaxSize().testTag("paper"))
                        ReaderChrome("河岸来信", "32%", {}, {}, {}, {}, {}, {})
                    }
                }
            }
        }
        val paper = compose.onNodeWithTag("paper").fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("reader-more-menu").assertDoesNotExist()
        repeat(2) {
            compose.onNodeWithText("更多").performClick()
            compose.onNodeWithText("导出").assertIsDisplayed()
            assertEquals(paper, compose.onNodeWithTag("paper").fetchSemanticsNode().boundsInRoot)
            val row = compose.onNodeWithTag("reader-more-menu").fetchSemanticsNode().boundsInRoot
            assertTrue(row.bottom <= compose.onNodeWithText("更多").fetchSemanticsNode().boundsInRoot.top + 1f)
            compose.onNodeWithText("更多").performClick()
            compose.onNodeWithTag("reader-more-menu").assertDoesNotExist()
            compose.runOnIdle { assertTrue(chrome.visible) }
        }
    }
}
