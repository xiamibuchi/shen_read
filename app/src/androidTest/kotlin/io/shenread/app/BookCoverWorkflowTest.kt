package io.shenread.app

import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.BookType
import io.shenread.core.ui.component.BOOK_COVER_ASPECT_RATIO
import io.shenread.core.ui.component.BookCover
import org.junit.Rule
import org.junit.Test

@HiltAndroidTest
class BookCoverWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun missingAndFailedCoversShowFormatAndTitleAtDifferentSizes() {
        hilt.inject()
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        initializeTestWorkManager(instrumentation.targetContext)
        ActivityScenario.launch(MainActivity::class.java).use { activity ->
            activity.onActivity {
                it.setContent {
                    ShenReadTheme {
                        Column(
                            Modifier.fillMaxSize().padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                BookCover("无封面小说标题", null, Modifier.width(112.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO))
                                BookCover(
                                    "",
                                    null,
                                    Modifier.width(112.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
                                    origin = "loc_book:pdf",
                                    fileName = "原文件验收.pdf",
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                                BookCover(
                                    "列表里的长书名测试",
                                    null,
                                    Modifier.width(80.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
                                    origin = "loc_book:epub",
                                )
                                BookCover(
                                    "菜单缩略图",
                                    null,
                                    Modifier.width(48.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
                                    origin = "loc_book",
                                )
                                BookCover(
                                    "失效封面漫画",
                                    "file:///missing-cover-acceptance.png",
                                    Modifier.width(112.dp).aspectRatio(BOOK_COVER_ASPECT_RATIO),
                                    type = BookType.IMAGE,
                                )
                            }
                        }
                    }
                }
            }
            compose.onNodeWithContentDescription("无封面小说标题，小说 默认封面").assertIsDisplayed()
            compose.onNodeWithContentDescription("原文件验收.pdf，PDF 默认封面").assertIsDisplayed()
            compose.onNodeWithContentDescription("列表里的长书名测试，EPUB 默认封面").assertIsDisplayed()
            compose.onNodeWithContentDescription("菜单缩略图，TXT 默认封面").assertIsDisplayed()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("重试封面").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("失效封面漫画，漫画 默认封面").assertIsDisplayed()
            compose.onNodeWithContentDescription("重试封面").performClick()
            compose.waitUntil(10_000) {
                compose.onAllNodesWithContentDescription("重试封面").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithContentDescription("失效封面漫画，漫画 默认封面").assertIsDisplayed()
            compose.waitForIdle()
            val bitmap = instrumentation.uiAutomation.takeScreenshot()
            java.io.File(instrumentation.targetContext.getExternalFilesDir(null), "cover-fallback-validation.png")
                .outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            bitmap.recycle()
        }
    }
}
