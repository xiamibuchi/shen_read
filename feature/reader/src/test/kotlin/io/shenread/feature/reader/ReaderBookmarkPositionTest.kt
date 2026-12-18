package io.shenread.feature.reader

import io.shenread.core.model.book.*
import org.junit.Assert.*
import org.junit.Test

class ReaderBookmarkPositionTest {
    private val anchor = ReadingLocator("edition", 120, 3)
    private fun mark(location: ReadingLocator) = Bookmark(1, BookId("book"), 3, "第四章", 120, null, 0, location)

    @Test fun textMatchesOnlyTheSameEditionSourceAndOffset() {
        val bookmark = mark(anchor)
        assertTrue(bookmark.matchesPosition(anchor.copy(quote = "正文上下文")))
        for (other in listOf(
            null,
            anchor.copy(offset = 121),
            anchor.copy(revision = "other"),
            anchor.copy(sourceKey = "other-source"),
        )) {
            assertFalse(bookmark.matchesPosition(other))
        }
    }

    @Test fun epubMarksOnDifferentPagesNeverMatchByTheirZeroTextOffset() {
        val current = anchor.copy(
            resource = "epub-v1",
            offset = 0,
            epub = EpubLocation("chapter.xhtml", progression = .3, fragments = listOf("chapter")),
        )
        assertTrue(mark(current).matchesPosition(current))
        assertFalse(mark(current).matchesPosition(current.copy(epub = current.epub!!.copy(progression = .8))))
        assertFalse(mark(current).matchesPosition(current.copy(epub = current.epub!!.copy(href = "another.xhtml"))))
        assertFalse(mark(current).matchesPosition(current.copy(revision = "other")))
    }

    @Test fun fixedPageBookmarksMatchThePageAcrossViewportChanges() {
        val current = anchor.copy(resource = "pdf-page-v1", pageId = "page-4", viewport = PageViewport())
        assertTrue(mark(current).matchesPosition(current.copy(viewport = PageViewport(zoom = 2f))))
        assertFalse(mark(current).matchesPosition(current.copy(pageId = "page-5")))
    }
}
