package io.shenread.core.model.book

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReadingProgressSummaryTest {
    private val book = BookSummary(
        id = BookId("book"),
        name = "书",
        author = "作者",
        coverUrl = null,
        lastReadChapterTitle = "相遇",
        lastReadAt = 1L,
        readIndex = 1,
        totalChapterCount = 10,
    )

    @Test fun pageAndFlowFormatsUseTheirActualUnits() {
        listOf("pdf", "azw4", "cbz", "cbr", "rar", "7z").forEach { format ->
            assertEquals("第 2 / 10 页", book.copy(origin = "loc_book:$format").resumeLabel)
        }
        listOf("epub", "mobi").forEach { format ->
            assertEquals("第 2 / 10 节", book.copy(origin = "loc_book:$format").resumeLabel)
        }
        assertEquals("第 2 / 10 章", book.copy(origin = "loc_book").resumeLabel)
        assertEquals("第 2 / 10 章", book.copy(origin = "remote-source").resumeLabel)
    }

    @Test fun unavailableOrInvalidIndexKeepsChapterTitleInsteadOfInventingPosition() {
        assertEquals("相遇", book.copy(readIndex = null).resumeLabel)
        assertEquals("相遇", book.copy(readIndex = -1).resumeLabel)
        assertEquals("相遇", book.copy(readIndex = 10).resumeLabel)
        assertEquals("相遇", book.copy(totalChapterCount = 0).resumeLabel)
    }

    @Test fun videoProgressUsesEpisodes() {
        assertEquals("第 2 / 10 集", book.copy(type = BookType.VIDEO).resumeLabel)
    }

    @Test fun unreadBooksHaveNoResumePosition() {
        assertNull(book.copy(lastReadChapterTitle = null, lastReadAt = null).resumeLabel)
        assertNull(book.copy(lastReadChapterTitle = "  ", lastReadAt = null).resumeLabel)
    }
}
