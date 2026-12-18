package io.shenread.core.data.repository

import com.google.gson.JsonParser
import io.shenread.core.database.entity.*
import org.junit.Assert.*
import org.junit.Test

class ReadingArchiveCodecTest {
    @Test fun wireKeysAreExplicitAndDatabaseIdsAndDeviceCoverPathsDoNotTravel() {
        val book = BookEntity(
            "local://test", "标题", "作者", "loc_book:epub", "/data/private/cover.jpg", null, 9, 1, null, null, 1,
        )
        val archive = BookReadingArchive(
            createdAt = 123, book = book, onShelf = false, archived = false,
            bookmarks = listOf(
                BookmarkEntity(
                    91, book.bookUrl, 0, "第一章", 5, "书签备注", 7, "{}",
                    sourceMappingsJson = """{"source-a":{"sourceKey":"source-a","chapterIndex":2,"offset":8}}""",
                ),
            ),
            highlights = listOf(HighlightEntity(99, book.bookUrl, 0, 1, 4, 2, "批注", 8, "{}")),
            position = ReadingPositionEntity(book.bookUrl, """{"revision":"r"}"""), payload = "payload.epub",
            chapters = emptyList(), bodies = emptyMap(), overrides = emptyList(),
            hashes = mapOf(
                "payload.epub" to "a".repeat(64),
            ),
            appearance = ArchivedReadingAppearance("""{"size":27,"pageTurn":"SCROLL"}""", false, null, null),
            images = emptyList(), totalImages = 0, totalChapters = 1,
        )
        val encoded = ReadingArchiveCodec.encode(archive)
        val root = JsonParser.parseString(encoded).asJsonObject
        assertEquals(6, root["format"].asInt)
        assertFalse(encoded.contains("/data/"))
        assertFalse(root.getAsJsonArray("bookmarks")[0].asJsonObject.has("id"))
        val restored = ReadingArchiveCodec.decode(encoded)
        assertFalse(restored.onShelf)
        assertFalse(restored.archived)
        assertEquals(book.bookUrl, restored.book.bookUrl)
        assertEquals(0L, restored.book.groupId)
        assertNull(restored.book.coverUrl)
        assertEquals(0L, restored.bookmarks.single().id)
        assertEquals("书签备注", restored.bookmarks.single().note)
        assertEquals(archive.bookmarks.single().sourceMappingsJson, restored.bookmarks.single().sourceMappingsJson)
        assertEquals("批注", restored.highlights.single().note)
        assertEquals(archive.position, restored.position)
        assertEquals(archive.appearance, restored.appearance)
        assertEquals(archive.hashes, restored.hashes)
    }

    @Test fun oldAndFutureBackupVersionsAreRejectedWithoutMigration() {
        for (version in listOf(1, 2, 3, 4, 6)) {
            try {
                ReadingArchiveCodec.decode("{\"format\":" + version + "}")
                fail("Unsupported version accepted")
            } catch (error: IllegalArgumentException) {
                assertTrue(error.message!!.contains("当前版本的图书备份"))
            }
        }
    }
}
