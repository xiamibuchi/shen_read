package io.shenread.core.lan

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.PageViewport
import io.shenread.core.model.book.ProgressEvent
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.comic.ComicPagePart
import org.junit.Test

class LanReadingProtoTest {
    @Test fun locatorAndProgressPreserveOptionalPositionsAndClocks() {
        val locator = ReadingLocator(
            revision = "revision", offset = 123, chapterIndex = 2, endOffset = 125,
            quote = "正文", offsetInChapter = 23, pageId = "page",
            viewport = PageViewport(0.2f, 0.3f, 1.4f, ComicPagePart.RIGHT),
            epub = EpubLocation(
                href = "chapter.xhtml", title = "章", fragments = listOf("p1"), progression = 0.5,
                totalProgression = 0.2, position = 3, cssSelector = "p", highlight = "正文", textOffset = 2,
            ),
            chapterTitle = "章", chapterUrl = "url", sourceKey = "source",
        )
        assertThat(locator.toProto().toModel()).isEqualTo(locator)
        val event = ProgressEvent("book", "device", "手机", mapOf("device" to 7L), locator, 1234)
        assertThat(event.toProto().toModel()).isEqualTo(event)
        val oldLocator = locator.copy(viewport = locator.viewport?.copy(comicPart = null))
        assertThat(oldLocator.toProto().toModel()).isEqualTo(oldLocator)
    }
}
