package io.shenread.feature.reader

import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import java.io.IOException

class ReaderSelectionTranslationTest {
    @get:Rule val compose = createComposeRule()

    @Test fun retryAndDismissKeepTheSameReadingContent() {
        val sent = mutableListOf<String>()
        compose.setContent {
            var selected by remember { mutableStateOf(true) }
            var lookup by remember { mutableStateOf(false) }
            var translation by remember { mutableStateOf<String?>(null) }
            Text("原有阅读页")
            if (selected) {
                ReaderSelectionMenu(
                    anchor = null, copy = {}, selectAll = {}, readAloud = {}, mark = {}, lookup = { lookup = true },
                    share = {},
                    dismiss = { selected = false },
                    lookupContent = if (lookup) {
                        { host ->
                            host {
                                DictionaryPopoverContent(
                                    "Selected sentence",
                                    emptyList(),
                                    false,
                                    320.dp,
                                    {},
                                    {},
                                    {},
                                    onTranslate = {
                                        translation = "Selected sentence"
                                        selected = false
                                    },
                                )
                            }
                        }
                    } else {
                        null
                    },
                )
            }
            translation?.let {
                ReaderSelectionTranslationDialog(it, translate = { text, _ ->
                    sent.add(text)
                    if (sent.size == 1) throw IOException("offline")
                    SelectionTranslation.Done("这是一句译文", "简体中文")
                }) { translation = null }
            }
        }

        compose.onNodeWithText("翻译").assertDoesNotExist()
        compose.onNodeWithText("查词").performClick()
        compose.onNodeWithText("翻译").assertIsDisplayed().performClick()
        compose.onNodeWithText("翻译失败，请检查网络或翻译服务设置后重试。").assertIsDisplayed()
        compose.onNodeWithText("Selected sentence").assertIsDisplayed()
        compose.onNodeWithText("重试").performClick()
        compose.onNodeWithText("这是一句译文").assertIsDisplayed()
        compose.onNodeWithText("关闭").performClick()
        compose.onNodeWithText("原有阅读页").assertIsDisplayed()
        compose.runOnIdle { assertEquals(listOf("Selected sentence", "Selected sentence"), sent) }
    }
}
