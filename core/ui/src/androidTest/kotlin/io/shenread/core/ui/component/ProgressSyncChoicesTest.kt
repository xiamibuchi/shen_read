@file:Suppress("MagicNumber")

package io.shenread.core.ui.component

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ProgressSyncChoicesTest {
    @get:Rule val compose = createComposeRule()
    private val first = ProgressEvent("book", "phone", "手机", mapOf("phone" to 1), ReadingLocator("v", 900, 0), 1)
    private val second = ProgressEvent("book", "tablet", "平板", mapOf("tablet" to 1), ReadingLocator("v", 10, 0), 2)
    private val book = ProgressSyncBook(BookId("book"), "验收图书", false, listOf(first, second), true)

    @Test fun onlyAnExplicitChoiceAppliesAnEarlierOfflinePosition() {
        var selected: ProgressEvent? = null
        compose.setContent { MaterialTheme { ProgressSyncChoices(book, false, { selected = it }, {}) } }
        compose.runOnIdle { assertNull(selected) }
        compose.onNodeWithText("章内位置 10").performScrollTo().performClick()
        compose.runOnIdle { assertEquals(second, selected) }
    }

    @Test fun postponingDoesNotApplyAnyCandidate() {
        var dismissed = false
        var selected: ProgressEvent? = null
        compose.setContent {
            MaterialTheme { ProgressSyncChoices(book, false, { selected = it }, { dismissed = true }) }
        }
        compose.onNodeWithText("稍后处理").performClick()
        compose.runOnIdle {
            assertTrue(dismissed)
            assertNull(selected)
        }
    }

    @Test fun failedChoiceExplainsHowToRetryInTheDialog() {
        compose.setContent {
            MaterialTheme { ProgressSyncChoices(book, false, {}, {}, "阅读进度已变化，请重新选择继续位置") }
        }
        compose.onNodeWithText("阅读进度已变化，请重新选择继续位置").assertIsDisplayed()
    }
}
