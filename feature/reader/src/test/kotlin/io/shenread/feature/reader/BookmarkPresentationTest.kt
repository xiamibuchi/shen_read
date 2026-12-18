package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.*
import org.junit.Test

class BookmarkPresentationTest {
    private val mark = Bookmark(1, BookId("book"), 4, "第五章", 0, null, 0)

    @Test fun `binary bookmarks show resource or page coordinates rather than character zero`() {
        val epub = mark.copy(locator = ReadingLocator("r", 0, 4, resource = "epub-v1", epub = EpubLocation("5.xhtml")))
        assertThat(epub.positionLabel()).isEqualTo("图文资源位置")
        assertThat(
            epub.copy(locator = epub.locator!!.copy(epub = EpubLocation("5.xhtml", progression = .35))).positionLabel(),
        )
            .isEqualTo("资源内进度 35%")
        val pdf = mark.copy(
            locator = ReadingLocator("r", 0, 4, resource = "pdf-page-v1", viewport = PageViewport(zoom = 2f)),
        )
        assertThat(pdf.positionLabel()).isEqualTo("第 5 页 · 缩放 2.0 倍")
        assertThat(pdf.copy(locator = pdf.locator!!.copy(resource = "page-v1", viewport = null)).positionLabel())
            .isEqualTo("第 5 页")
    }

    @Test fun `invalid saved progression does not display a fabricated percentage`() {
        val location = EpubLocation("5.xhtml", progression = Double.NaN)
        val epub = mark.copy(locator = ReadingLocator("r", 0, 4, resource = "epub-v1", epub = location))
        assertThat(epub.positionLabel()).isEqualTo("图文资源位置")
        assertThat(epub.copy(locator = epub.locator!!.copy(epub = location.copy(progression = 1.5))).positionLabel())
            .isEqualTo("图文资源位置")
    }

    @Test fun `excerpt uses saved selected text and skips empty context`() {
        assertThat(mark.excerpt()).isNull()
        val anchor = ReadingLocator("r", 0, 4, quote = "原文摘录", epub = EpubLocation("5.xhtml", highlight = "图文摘录"))
        assertThat(mark.copy(locator = anchor).excerpt()).isEqualTo("图文摘录")
        assertThat(mark.copy(locator = anchor.copy(epub = null)).excerpt()).isEqualTo("原文摘录")
    }
}
