package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.data.dictionary.DictionaryEntry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalDictionaryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun noDictionariesOffersManagement() {
        var opened = 0
        compose.setContent {
            DictionaryPopoverContent(
                "book",
                emptyList(),
                false,
                320.dp,
                {},
                {},
                {},
                hasDictionaries = false,
                onManageDictionaries = { opened++ },
            )
        }
        val notice = compose.onNodeWithText("尚未安装离线词典").assertIsDisplayed()
        val label = compose.onNodeWithText("词典管理", useUnmergedTree = true).assertIsDisplayed()
        assertEquals(notice.fetchSemanticsNode().boundsInRoot.left, label.fetchSemanticsNode().boundsInRoot.left, 1f)
        compose.onNodeWithText("词典管理").assertIsDisplayed().performClick()
        compose.runOnIdle { assertEquals(1, opened) }
    }

    @Test fun missingWordKeepsTheNoDefinitionMessage() {
        compose.setContent {
            DictionaryPopoverContent("book", emptyList(), false, 320.dp, {}, {}, {}, onManageDictionaries = {})
        }
        compose.onNodeWithText("本地词典暂无“book”的释义").assertIsDisplayed()
        compose.onNodeWithText("词典管理").assertDoesNotExist()
    }

    @Test fun chineseExamplesShowReadableFormsAndPinyin() {
        val entry = DictionaryEntry(
            "汉英",
            "只有",
            listOf("zhǐ yǒu"),
            listOf("only (as in 只有屈服[zhi3 you3 qu1 fu2] \"give in\")"),
        )
        compose.setContent {
            DictionaryPopoverContent("只有", listOf(entry), false, 500.dp, {}, {}, {})
        }
        compose.onNodeWithText("读音：zhǐ yǒu").assertIsDisplayed()
        compose.onNodeWithText("1. only").assertIsDisplayed()
        compose.onNodeWithText("例：只有屈服\nzhǐ yǒu qū fú\ngive in").assertIsDisplayed()
    }

    @Test fun scrollingDefinitionsKeepsSearchActionsVisible() {
        val entry = DictionaryEntry("英汉", "book", listOf("bʊk"), List(80) { "释义 $it：这是较长的测试说明。" })
        compose.setContent {
            DictionaryPopoverContent("book", listOf(entry), false, 250.dp, {}, {}, {})
        }
        compose.onNodeWithTag("dictionary-definitions").performTouchInput { swipeUp() }
        listOf("Bing 搜索", "百度搜索", "文内搜索").forEach {
            compose.onNodeWithText(it).assertIsDisplayed()
        }
    }
}
