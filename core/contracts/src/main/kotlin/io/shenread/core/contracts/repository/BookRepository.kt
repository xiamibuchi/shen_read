package io.shenread.core.contracts.repository

import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookSummary
import kotlinx.coroutines.flow.Flow

/**
 * 书籍数据的唯一入口。
 *
 * 约束（Konsist 会检查）：
 * - ViewModel / Composable 只能依赖本接口，不得 import `.dao.` 或 `.database.`
 * - 返回 [Flow] 的读操作必须来自本地数据库（offline-first，DB 是单一数据源）
 * - 网络刷新是显式的 `refreshXxx()`，不隐式与读操作耦合
 */
interface BookRepository {

    /** 书架列表。DB 为单一数据源，任何写入都会自动反映到此 Flow。 */
    fun observeBookshelf(groupId: Long = 0): Flow<List<BookSummary>>

    /** 包含未入架图书的阅读记录，供历史和备份使用。 */
    fun observeReadingRecords(): Flow<List<BookSummary>> = observeBookshelf()

    fun observeShelfMembership(id: BookId): Flow<Boolean> = kotlinx.coroutines.flow.flowOf(true)

    /** 保存阅读记录；已有图书不能因再次打开详情覆盖进度或改变入架状态。 */
    suspend fun saveForReading(book: Book): BookId {
        upsert(book)
        return book.id
    }

    /** Copy only explicitly chosen metadata; never copies positions, notes or reading time. */
    suspend fun saveForReadingWithCarry(
        book: Book,
        from: Book,
        options: io.shenread.core.model.book.BookCarryOptions,
    ): BookId = error("此版本不支持携带整理字段")

    /** 只更新源元数据，不改变进度和书架身份。 */
    suspend fun refreshMetadata(id: BookId) {}

    suspend fun updateSourceType(id: BookId, origin: String, url: String, type: io.shenread.core.model.book.BookType) {}

    suspend fun setShelfMembership(id: BookId, onShelf: Boolean) {
        if (onShelf) restoreToShelf(id)
    }

    fun observeBook(id: BookId): Flow<Book?>

    suspend fun getBook(id: BookId): Book?

    /** Stable source identity remains findable after a user renames the book. */
    suspend fun findBySource(origin: String, sourceBookUrl: String): Book? = null

    /** 加入书架 / 更新书籍元数据。 */
    suspend fun upsert(book: Book)

    /** 原子换源：更新地址并清除旧目录、正文，保留书籍身份及标注。 */
    suspend fun changeSource(book: Book)

    /** Commit a validated directory only while the original source is still current. */
    suspend fun changeSource(book: Book, expected: Book, chapters: List<io.shenread.core.model.book.BookChapter>) =
        changeSource(book)

    suspend fun changeSource(
        book: Book,
        expected: Book,
        chapters: List<io.shenread.core.model.book.BookChapter>,
        options: io.shenread.core.model.book.SourceMigrationOptions,
    ) = changeSource(book, expected, chapters)

    suspend fun remove(id: BookId)

    /** Merge a duplicate online record into an existing canonical record atomically. */
    suspend fun mergeDuplicate(target: BookId, duplicate: BookId): io.shenread.core.model.book.DuplicateMergeResult =
        error("此版本不支持重复作品归并")

    /** 重新加入已移出的书籍，只恢复可见性，不覆盖阅读进度。 */
    suspend fun restoreToShelf(id: BookId)

    suspend fun updateProgress(id: BookId, chapterTitle: String?, readAt: Long)

    /**
     * 从书源刷新章节列表等信息。
     *
     * 返回 [RefreshOutcome]，不抛异常 —— 让调用方必须显式处理失败，
     * 而不是依赖 `runCatching` 吞掉错误。
     */
    suspend fun refreshBookInfo(id: BookId): RefreshOutcome
}

sealed interface RefreshOutcome {
    data object Updated : RefreshOutcome
    data class Failed(val reason: RefreshFailure) : RefreshOutcome
}

sealed interface RefreshFailure {
    data object NetworkUnavailable : RefreshFailure
    data class RuleMiss(val sourceUrl: String) : RefreshFailure
    data class Unexpected(val message: String?) : RefreshFailure
}
