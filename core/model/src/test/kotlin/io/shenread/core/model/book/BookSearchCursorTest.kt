package io.shenread.core.model.book

import org.junit.Assert.*
import org.junit.Test

class BookSearchCursorTest {
    @Test fun continuationBelongsToItsDocumentQueryCaseAndScope() {
        val query = BookSearchQuery("目标", true, 2)
        val cursor = query.cursor("document-revision-rules", 2, 501, readOffset = 300)
        val resumed = query.copy(continuation = cursor)
        assertEquals(cursor, resumed.resume("document-revision-rules"))
        val invalid = listOf(
            resumed.copy(text = "别的"),
            resumed.copy(matchCase = false),
            resumed.copy(chapterIndex = null),
            resumed.copy(continuation = cursor.copy(offset = -1)),
        )
        invalid.forEach { assertTrue(runCatching { it.resume("document-revision-rules") }.isFailure) }
        assertTrue(runCatching { resumed.resume("another-revision") }.isFailure)
    }
}
