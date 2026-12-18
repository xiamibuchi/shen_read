package io.shenread.core.ui.component

import androidx.compose.foundation.layout.*
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.settings.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class FixedPageSpreadTest {
    @get:Rule val compose = createComposeRule()

    @Test fun rightPageTargetWaitsForBothPagesAndKeepsFocusWhenSwitchingToSingle() {
        val context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        org.junit.Assume.assumeTrue(context.resources.configuration.screenWidthDp >= 700)
        var ready by mutableStateOf(false)
        var mode by mutableStateOf(ReaderColumnMode.DOUBLE)
        val reported = mutableListOf<Int>()
        compose.setContent {
            FixedPageReaderHost(
                3, 1, "focus", ReaderPageTurnEffect.NONE, 0, null,
                { index, _ -> reported += index },
                Modifier.fillMaxSize(), columnMode = mode,
            ) { index, _, callbacks ->
                LaunchedEffect(index, ready) {
                    if (index == 1 || ready) callbacks.onPosition(PageViewport())
                }
                Text("Page " + index)
            }
        }
        compose.onNodeWithTag("fixed-columns-2").assertExists()
        compose.waitForIdle()
        assertTrue("另一页未加载完成时不得提交", reported.isEmpty())
        compose.runOnIdle { ready = true }
        compose.waitUntil(10_000) { reported.lastOrNull() == 1 }
        compose.onNodeWithText("Page 0").assertIsDisplayed()
        compose.onNodeWithText("Page 1").assertIsDisplayed()
        compose.runOnIdle { mode = ReaderColumnMode.SINGLE }
        compose.onNodeWithTag("fixed-columns-2").assertDoesNotExist()
        compose.onNodeWithText("Page 1").assertIsDisplayed()
        compose.onNodeWithText("Page 0").assertDoesNotExist()
        compose.waitUntil(10_000) { reported.lastOrNull() == 1 }
        assertTrue(reported.all { it == 1 })
    }
}
