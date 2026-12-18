package io.shenread.core.model.book

import org.junit.Assert.*
import org.junit.Test

class MediaIdentityTest {
    private val book = Book(BookId("stable"), "书", "作者", "source-a", null, null, 0, 2, null, null, 0)
    private val chapter = BookChapter(book.id, 1, "第二集", url = "episode/2")

    @Test fun sameIndexAfterSourceChangeDoesNotAcceptOldTimeOrDownload() {
        val old = MediaIdentity.of(book, chapter)
        val next = book.copy(origin = "source-b", sourceBookUrl = "new-book")
        assertFalse(MediaIdentity.of(next, chapter).accepts(old.locator(chapter, 30_000)))
        assertNotEquals(MediaIdentity.download(book, "episode/2", 0), MediaIdentity.download(next, "episode/2", 0))
    }

    @Test fun episodeUrlSurvivesDirectoryReorderingButNeverMatchesAnotherEpisode() {
        val identity = MediaIdentity.of(book, chapter)
        val saved = identity.locator(chapter, 42_000)
        assertTrue(MediaIdentity.of(book, chapter.copy(index = 4)).accepts(saved))
        assertFalse(MediaIdentity.of(book, chapter.copy(url = "episode/other")).accepts(saved))
        assertEquals("第二集", saved.chapterTitle)
        assertEquals(42_000L, saved.offset)
    }

    @Test fun articleResourcesAndSourceNamespacesHaveIndependentPositions() {
        val first = MediaIdentity.article("source-a", "article", "audio-1")
        assertNotEquals(first.key, MediaIdentity.article("source-a", "article", "audio-2").key)
        assertNotEquals(first.key, MediaIdentity.article("source-b", "article", "audio-1").key)
        assertNotEquals(first.key, MediaIdentity.article("source-a", "other-article", "audio-1").key)
    }
}
