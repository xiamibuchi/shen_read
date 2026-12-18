package io.shenread.core.data.mapper

import com.google.common.truth.Truth.assertThat
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.model.book.BookId
import org.junit.Test

/**
 * 映射函数是纯函数，可以在纯 JVM 测试里验证，无需 Robolectric。
 * 这正是「core:model 零 Android 依赖」带来的直接收益。
 */
class BookMappersTest {

    private val entity = BookEntity(
        bookUrl = "https://example.com/book/1",
        name = "剑来",
        author = "烽火戏诸侯",
        origin = "https://example.com/source",
        coverUrl = null,
        intro = "简介",
        groupId = 3,
        totalChapterCount = 1024,
        lastReadChapterTitle = "第一章",
        lastReadAt = 1_700_000_000_000,
        updatedAt = 1_700_000_000_000,
    )

    @Test
    fun `entity to book preserves identity and metadata`() {
        val book = entity.toBook()

        assertThat(book.id).isEqualTo(BookId(entity.bookUrl))
        assertThat(book.name).isEqualTo("剑来")
        assertThat(book.author).isEqualTo("烽火戏诸侯")
        assertThat(book.groupId).isEqualTo(3)
        assertThat(book.totalChapterCount).isEqualTo(1024)
    }

    @Test
    fun `entity to summary keeps only list fields`() {
        val summary = entity.toBookSummary()

        assertThat(summary.id).isEqualTo(BookId(entity.bookUrl))
        assertThat(summary.name).isEqualTo("剑来")
        assertThat(summary.progressLabel).isEqualTo("第一章")
    }

    @Test
    fun `book round trip through entity keeps all fields`() {
        val original = entity.toBook()

        assertThat(original.toEntity()).isEqualTo(entity)
    }

    @Test
    fun `local book origin is recognized`() {
        val local = entity.copy(origin = "loc_book::archive.zip").toBook()

        assertThat(local.isLocal).isTrue()
    }

    @Test
    fun `unread book has null progress label`() {
        val unread = entity.copy(lastReadChapterTitle = null).toBookSummary()

        assertThat(unread.progressLabel).isNull()
    }
}
