package io.shenread.core.model.book

import org.junit.Assert.*
import org.junit.Test

class BookUserCoverTest {
    private val book = Book(BookId("book"), "书", "作者", "source", "publisher", null, 0, 1, null, null, 0)

    @Test fun userCoverTakesPriorityWithoutReplacingPublisherMetadata() {
        val changed = book.copy(customCoverUrl = "file:/managed/user.jpg")
        assertEquals("file:/managed/user.jpg", changed.effectiveCoverUrl)
        assertEquals("publisher", changed.coverUrl)
        assertEquals(book.id, changed.id)
        assertEquals("publisher", changed.copy(customCoverUrl = null).effectiveCoverUrl)
    }

    @Test fun emptyPublisherAndUserCoversFallBackNaturally() {
        assertNull(book.copy(coverUrl = null).effectiveCoverUrl)
        assertEquals("user", book.copy(coverUrl = null, customCoverUrl = "user").effectiveCoverUrl)
    }

    @Test fun shelfProjectionUsesTheSamePriorityAsDetails() {
        val summary = BookSummary(book.id, book.name, book.author, "publisher", null, customCoverUrl = "user")
        assertEquals("user", summary.effectiveCoverUrl)
        assertEquals("publisher", summary.coverUrl)
        assertEquals("publisher", summary.copy(customCoverUrl = null).effectiveCoverUrl)
    }
}
