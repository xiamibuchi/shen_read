package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.unit.dp
import io.shenread.core.designsystem.component.TextButton
import io.shenread.core.model.book.Bookmark
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class HighlightEditorSheetTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun editorUsesSheetWithAlignedContentAndPlaceholder() {
        var saved: String? = null
        var deleted = false
        compose.setContent {
            MaterialTheme {
                HighlightEditor(
                    quote = "原文摘录",
                    save = { note, done ->
                        saved = note
                        done(false)
                    },
                    dismiss = {},
                    delete = { deleted = true },
                )
            }
        }
        compose.onNodeWithTag("edge-sheet-surface").assertIsDisplayed()
        val title = compose.onNodeWithText("编辑标注").getUnclippedBoundsInRoot()
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val delete = compose.onNodeWithText("删除标注", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals(title.left.value, field.left.value, 1f)
        assertEquals(title.left.value, delete.left.value, 1f)
        val counter = compose.onNodeWithText("0／${Bookmark.MAX_NOTE_LENGTH}").getUnclippedBoundsInRoot()
        assertEquals(delete.top.value + delete.bottom.value, counter.top.value + counter.bottom.value, 2f)
        compose.onNodeWithText("写下想法（可选）").assertIsDisplayed()
        compose.onNode(hasSetTextAction()).performTextInput("阅读想法")
        compose.onNodeWithText("写下想法（可选）").assertDoesNotExist()
        compose.onNodeWithText("4／${Bookmark.MAX_NOTE_LENGTH}").assertExists()
        compose.onNodeWithText("保存标注").performScrollTo().performClick()
        compose.onNodeWithText("标注未保存，内容已保留，请重试").assertExists()
        assertEquals("阅读想法", saved)
        compose.onNodeWithText("删除标注").performScrollTo().performClick()
        compose.runOnIdle { assertTrue(deleted) }
    }

    @Test fun textButtonDoesNotPaintBackgroundWhilePressed() {
        compose.setContent {
            MaterialTheme {
                Surface {
                    Box(Modifier.testTag("text-button-sample")) {
                        TextButton(onClick = {}, modifier = Modifier.width(160.dp)) { Text("文字操作") }
                    }
                }
            }
        }
        val sample = compose.onNodeWithTag("text-button-sample")
        val normal = sample.captureToImage().toPixelMap()
        val button = compose.onNodeWithText("文字操作")
        button.performTouchInput { down(center) }
        compose.mainClock.advanceTimeBy(300)
        val pressed = sample.captureToImage().toPixelMap()
        button.performTouchInput { up() }
        listOf(2, normal.width - 3).forEach { x ->
            assertEquals(normal[x, normal.height / 2], pressed[x, pressed.height / 2])
        }
    }
}
