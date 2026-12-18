package io.shenread.feature.reader

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test

class ReaderPageTurnOptionsTest {
    @get:Rule val compose = createComposeRule()

    @Test fun effectsPreserveTypographyWithoutExposingAnimationTuning() {
        var settings by mutableStateOf(ReaderSettings(textSizeSp = 24f, fontWeight = 700))
        compose.setContent {
            MaterialTheme {
                Column { ReaderPageTurnOptions(settings, ReaderPageTurnEffect.entries) { settings = it } }
            }
        }
        compose.onNodeWithTag("appearance-翻页时长").assertDoesNotExist()
        compose.onNodeWithText("上下").performClick()
        compose.onNodeWithText("上下为连续纵向滚动", substring = true).assertExists()
        compose.onNodeWithTag("appearance-翻页时长").assertDoesNotExist()
        compose.runOnIdle {
            assertEquals(ReaderPageTurnEffect.SCROLL, settings.pageTurnEffect)
            assertEquals(24f, settings.textSizeSp)
            assertEquals(700, settings.fontWeight)
        }
        compose.onNodeWithText("无").performClick()
        compose.onNodeWithTag("appearance-翻页时长").assertDoesNotExist()
        compose.onNodeWithText("仿真").assertDoesNotExist()
        compose.onNodeWithText("覆盖").performClick()
        compose.onNodeWithText("翻页间隔至少 0.2 秒", substring = true).assertExists()
        compose.onNodeWithTag("appearance-翻页时长").assertDoesNotExist()
        compose.runOnIdle { assertEquals(ReaderPageTurnEffect.COVER, settings.pageTurnEffect) }
    }

    @Test fun unavailableModesAreNotOfferedOrReportedAsSelected() {
        compose.setContent {
            MaterialTheme {
                Column {
                    ReaderPageTurnOptions(
                        ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL),
                        listOf(ReaderPageTurnEffect.SLIDE, ReaderPageTurnEffect.NONE),
                    ) {}
                }
            }
        }
        compose.onNodeWithText("上下", substring = false).assertDoesNotExist()
        compose.onNodeWithText("不适用于本书", substring = true).assertExists()
        compose.onNodeWithText("平移").assertExists()
        compose.onNodeWithTag("appearance-翻页时长").assertDoesNotExist()
    }
}
