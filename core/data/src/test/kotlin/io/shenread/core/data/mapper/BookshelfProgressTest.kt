package io.shenread.core.data.mapper

import io.shenread.core.database.dao.BookshelfRow
import io.shenread.core.database.entity.BookEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BookshelfProgressTest {
    private val row = BookshelfRow(
        book = BookEntity("book", "书", "作者", "loc_book:pdf", null, null, 0, 3, "重复标题", 1L, 0L),
        pinned = false, finished = false, archived = false, tags = "", contentUpdatedAt = 0L,
        refreshError = null, latestChapter = null, readIndex = null, cachedChapters = 0, fileName = "书.pdf",
        localRevision = "hash",
        readingLocatorJson = """{"revision":"hash","resource":"pdf-page-v1","chapterIndex":1}""",
    )

    @Test fun matchingImmutableLocalPositionWorksWithDuplicateChapterTitles() {
        assertEquals(1, row.savedReadingIndex())
        assertEquals(
            1,
            row.copy(
                book = row.book.copy(origin = "loc_book:epub"),
                readingLocatorJson = row.readingLocatorJson!!.replace("pdf-page-v1", "epub-v1"),
            ).savedReadingIndex(),
        )
    }

    @Test fun changedRevisionAndRemoteSourceNeverReuseOldChapterIndex() {
        assertNull(row.copy(localRevision = "new-hash").savedReadingIndex())
        assertNull(row.copy(book = row.book.copy(origin = "new-source")).savedReadingIndex())
        assertNull(
            row.copy(
                readingLocatorJson = row.readingLocatorJson!!.replace("pdf-page-v1", "page-v1"),
            ).savedReadingIndex(),
        )
    }

    @Test fun malformedMissingFractionalAndOutOfRangePositionsAreIgnored() {
        listOf("{", "null", "{}", "[]", """{"revision":"hash","resource":"pdf-page-v1"}""").forEach { json ->
            assertNull(row.copy(readingLocatorJson = json).savedReadingIndex())
        }
        listOf("-1", "3", "0.5", "2147483648", "null", "{}").forEach { index ->
            assertNull(
                row.copy(readingLocatorJson = row.readingLocatorJson!!.replace(":1", ":$index")).savedReadingIndex(),
            )
        }
    }
}
