package io.shenread.feature.bookinfo

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Surface
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.*
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import java.io.File

class BookInfoLayoutTest {
    @get:Rule val compose = createComposeRule()

    @Test fun narrowPhoneAndLargeTextKeepActionsAndPublicationFieldsReadableInBothThemes() {
        val variant = mutableIntStateOf(0)
        var reads = 0
        val book = Book(
            BookId("layout"), "一部书名很长的 EPUB 图书：山间与远方", "作者甲、作者乙",
            "loc_book:epub", null, "这是一本用于验证书籍详情的图书。", 0, 12, "第三章 山间", 1, 0,
        )
        val details = PublicationDetails(
            "山间与远方.epub",
            1024 * 1024,
            listOf(PublicationField("publisher", "出版社"), PublicationField("dcterms:modified", "2026-11-14T08:30:00Z")),
        )
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, if (variant.intValue == 2) 2f else 1f),
            ) {
                ShenReadTheme(darkTheme = variant.intValue != 0) {
                    Surface {
                        Box(Modifier.width(320.dp).fillMaxHeight()) {
                            BookInfoContent(book, { reads++ }, {}, {}, null, 16, {}, publicationDetails = details)
                        }
                    }
                }
            }
        }
        repeat(3) { index ->
            compose.runOnIdle { variant.intValue = index }
            compose.onNodeWithText("继续阅读").performScrollTo().assertIsDisplayed().performClick()
            compose.onNodeWithText("编辑时间").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("2026-11-14T08:30:00Z").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("文件名称").performScrollTo().assertIsDisplayed()
            compose.onNodeWithText("山间与远方.epub").performScrollTo().assertIsDisplayed()
            val context = InstrumentationRegistry.getInstrumentation().targetContext
            val file = File(context.filesDir, "book-details/layout-$index.png")
            file.parentFile?.mkdirs()
            compose.onRoot().captureToImage().asAndroidBitmap().let { bitmap ->
                file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
            }
        }
        assertTrue(reads == 3)
    }
}
