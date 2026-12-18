package io.shenread.feature.reader

import com.google.common.truth.Truth.assertThat
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.ChapterContent
import org.junit.Test

class ReaderChapterNavigationTest {
    private val id = BookId("book")
    private fun chapter(index: Int, volume: Boolean = false) = BookChapter(id, index, "章$index", isVolume = volume)
    private val chapters = listOf(
        chapter(0, true),
        chapter(3),
        chapter(4, true),
        chapter(5, true),
        chapter(8),
        chapter(9, true),
    )

    @Test
    fun `opening volume headers and stale targets resolves actual readable indices`() {
        assertThat(readableChapterIndex(chapters, 0)).isEqualTo(3)
        assertThat(readableChapterIndex(chapters, 3)).isEqualTo(3)
        assertThat(readableChapterIndex(chapters, 4)).isEqualTo(8)
        assertThat(readableChapterIndex(chapters, 4, previous = true)).isEqualTo(3)
        assertThat(readableChapterIndex(chapters, 9)).isEqualTo(8)
        assertThat(readableChapterIndex(chapters, 100)).isEqualTo(8)
        assertThat(readableChapterIndex(chapters, -1)).isEqualTo(3)
    }

    @Test
    fun `sequential navigation skips consecutive headers and stops at real boundaries`() {
        assertThat(adjacentReadableChapterIndex(chapters, 3, previous = false)).isEqualTo(8)
        assertThat(adjacentReadableChapterIndex(chapters, 8, previous = true)).isEqualTo(3)
        assertThat(adjacentReadableChapterIndex(chapters, 3, previous = true)).isNull()
        assertThat(adjacentReadableChapterIndex(chapters, 8, previous = false)).isNull()
        assertThat(readableChapterIndex(emptyList(), 0)).isNull()
        assertThat(readableChapterIndex(listOf(chapter(0, true), chapter(1, true)), 0)).isNull()
    }

    @Test
    fun `continuous window keeps same chapter offsets and uses adjacent readable chapter ends`() {
        val complete = ChapterContent(chapter(3), "正文")
        assertThat(adjacentReadableTextWindow(complete, previous = false, chapters)).isEqualTo(8 to 0L)
        assertThat(adjacentReadableTextWindow(ChapterContent(chapter(8), "正文"), true, chapters))
            .isEqualTo(3 to Long.MAX_VALUE)
        assertThat(adjacentReadableTextWindow(complete, previous = true, chapters)).isNull()
        val window = complete.copy(windowOffset = 100, originalText = "原文", chapterLength = 200)
        assertThat(adjacentReadableTextWindow(window, false, chapters)).isEqualTo(3 to 102L)
        assertThat(adjacentReadableTextWindow(window, true, chapters)).isEqualTo(3 to 99L)
    }
}
