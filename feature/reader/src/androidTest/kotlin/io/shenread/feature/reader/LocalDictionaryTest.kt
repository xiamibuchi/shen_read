package io.shenread.feature.reader

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.data.dictionary.DictionaryEntry
import io.shenread.core.data.dictionary.LocalDictionary
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LocalDictionaryTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun bundledDictionariesFindChineseAndEnglishOffline() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dictionary = LocalDictionary(context)
        val chinese = dictionary.lookup("争胜")
        assertTrue(chinese.any { it.headword == "争胜" && it.senses.any { sense -> "竞争" in sense } })

        val english = dictionary.lookup("book")
        assertTrue(english.any { it.headword.equals("book", ignoreCase = true) && it.senses.isNotEmpty() })
        assertEquals(emptyList<Any>(), dictionary.lookup(""))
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
