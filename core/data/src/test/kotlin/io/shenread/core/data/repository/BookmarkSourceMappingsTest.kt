package io.shenread.core.data.repository

import io.shenread.core.model.book.ReadingLocator
import org.junit.Assert.*
import org.junit.Test

class BookmarkSourceMappingsTest {
    @Test fun multipleSourcesRoundTripWithContentCoordinates() {
        val first = ReadingLocator("r1", 17, 3, quote = "位置原文", offsetInChapter = 17, sourceKey = "source-a")
        val second = first.copy(revision = "r2", offset = 29, chapterIndex = 9, sourceKey = "source-b")
        val mappings = mapOf("source-a" to first, "source-b" to second)
        assertEquals(mappings, BookmarkSourceMappings.decode(BookmarkSourceMappings.encode(mappings)))
        assertTrue(BookmarkSourceMappings.decode(null).isEmpty())
    }

    @Test fun mismatchedSourceAndInvalidCoordinatesAreRejected() {
        val invalid = listOf(
            """{"a":{"sourceKey":"b","chapterIndex":0,"offset":0}}""",
            """{"a":{"sourceKey":"a","chapterIndex":-1,"offset":0}}""",
            """{"a":{"sourceKey":"a","chapterIndex":0,"offset":-1}}""",
        )
        invalid.forEach { json ->
            assertTrue(
                runCatching {
                    BookmarkSourceMappings.decode(json)
                }.exceptionOrNull() is IllegalArgumentException,
            )
        }
    }
}
