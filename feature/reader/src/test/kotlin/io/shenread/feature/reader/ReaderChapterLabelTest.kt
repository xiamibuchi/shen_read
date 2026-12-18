package io.shenread.feature.reader

import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.book.EpubMetadata
import io.shenread.core.model.book.EpubTocEntry
import org.junit.Assert.*
import org.junit.Test

class ReaderChapterLabelTest {
    private val first = EpubLocation("one.xhtml", title = "第一章")
    private val second = EpubLocation("two.xhtml", title = "第二章")
    private val metadata = EpubMetadata(
        "测试书",
        "作者",
        listOf(first, second),
        listOf(EpubTocEntry("上卷", null, listOf(EpubTocEntry("第一章", first), EpubTocEntry("第二章", second)))),
    )

    @Test fun navigatorChapterWinsWhenAvailable() {
        assertEquals("当前小节", metadata.readerChapterLabel(second.copy(title = "当前小节")))
    }

    @Test fun nestedTocFillsMissingOrBookLevelTitles() {
        assertEquals("第二章", metadata.readerChapterLabel(second.copy(title = null)))
        assertEquals("第二章", metadata.readerChapterLabel(second.copy(title = "测试书")))
    }

    @Test fun missingChapterIsNotReplacedByTheBookNameOrAResourcePath() {
        assertNull(metadata.readerChapterLabel(null))
        assertNull(metadata.readerChapterLabel(EpubLocation("unknown.xhtml", title = "测试书")))
        assertNull(metadata.readerChapterLabel(EpubLocation("unknown.xhtml", title = "unknown.xhtml")))
    }
}
