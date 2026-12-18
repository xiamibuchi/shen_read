package io.shenread.core.data.repository

import androidx.room.withTransaction
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.ChapterRepository
import io.shenread.core.data.mapper.toBook
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookshelfEntryEntity
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 只改书架管理数据；移出书架不删除原件、正文、进度或标注。 */
@Singleton
class BookshelfManagementRepository @Inject constructor(
    private val database: ShenReadDatabase,
    private val books: BookRepository,
    private val chapters: ChapterRepository,
    @IoDispatcher private val io: CoroutineDispatcher,
    private val publications: ManagedLocalPublicationRepository,
    private val covers: javax.inject.Provider<BookCoverRepository>? = null,
    private val sourceEvents: javax.inject.Provider<io.shenread.core.contracts.source.SourceEvents>? = null,
) {
    suspend fun setPinned(ids: List<BookId>, value: Boolean) = edit(ids) { it.copy(pinned = value) }
    suspend fun setFinished(ids: List<BookId>, value: Boolean) = edit(ids) { it.copy(finished = value) }
    suspend fun setArchived(ids: List<BookId>, value: Boolean) =
        edit(ids) { it.copy(archived = value, onShelf = !value) }

    suspend fun removeFromReadingHistory(ids: List<BookId>, clearLocalCache: Boolean): Int = withContext(io) {
        database.withTransaction {
            val shelf = database.bookshelfDao()
            ids.distinct().count { id ->
                val book = database.bookDao().getByUrl(id.value) ?: return@count false
                val entry = shelf.get(id.value) ?: BookshelfEntryEntity(id.value)
                val hiddenThrough = maxOf(entry.historyHiddenThrough ?: 0L, book.lastReadAt ?: 0L)
                shelf.put(entry.copy(historyHiddenThrough = hiddenThrough))
                if (clearLocalCache && !book.origin.startsWith("loc_book")) chapters.clearChapters(id)
                true
            }
        }
    }

    /** 仅清网络正文缓存，保留目录、原件、阅读位置和标注。 */
    suspend fun clearDownloads(ids: List<BookId>, intercept: Boolean = true): Int = withContext(io) {
        val pending = ids.distinct().filter {
            !intercept || sourceEvents?.get()?.dispatch(it, "clickClearCache") != true
        }
        database.withTransaction {
            pending.count { id ->
                val book = database.bookDao().getByUrl(id.value)
                if (book != null && !book.origin.startsWith("loc_book")) {
                    database.chapterDao().clearNetworkContents(id.value)
                    true
                } else {
                    false
                }
            }
        }
    }

    /** 删除应用内书籍及级联数据，不删除用户导入的外部原文件。 */
    suspend fun deleteBooks(ids: List<BookId>): Int = withContext(io) {
        val snapshots = if (sourceEvents == null) {
            emptyList()
        } else {
            ids.distinct().mapNotNull {
                database.bookDao().getByUrl(it.value)?.toBook()
            }
        }
        val deleted = database.withTransaction {
            ids.distinct().count { id ->
                if (database.bookDao().getByUrl(id.value) != null) {
                    database.chapterDao().clearContents(id.value)
                    database.chapterDao().deleteChapters(id.value)
                    database.bookDao().deleteByUrl(id.value)
                    true
                } else {
                    false
                }
            }
        }
        snapshots.forEach { sourceEvents?.get()?.enqueueSnapshot(it, "delBookShelf") }
        publications.removeOrphans()
        covers?.get()?.removeOrphans()
        deleted
    }
    suspend fun setTags(ids: List<BookId>, tags: String) {
        val normalized = tags.split(',', '，').map { it.trim() }.filter { it.isNotBlank() }.distinct().joinToString(", ")
        edit(ids) { it.copy(tags = normalized) }
    }

    /** 返回 null 表示成功；缺书源和空目录也作为失败呈现。 */
    suspend fun refresh(id: BookId): String? {
        val before = books.getBook(id) ?: return "书籍不存在"
        if (before.isLocal) return null
        val result = runCatching {
            check(chapters.syncChapters(id) > 0) { "目录获取失败，请检查网络或书源" }
        }
        result.exceptionOrNull()?.let { if (it is kotlinx.coroutines.CancellationException) throw it }
        val error = result.exceptionOrNull()?.let { "检查更新失败：${it.message ?: "请检查网络或书源后重试"}" }
        withContext(io) {
            database.withTransaction {
                val current = books.getBook(id)
                if (current?.origin == before.origin && current.sourceBookUrl == before.sourceBookUrl) {
                    val entry = database.bookshelfDao().get(id.value) ?: BookshelfEntryEntity(id.value)
                    database.bookshelfDao().put(
                        entry.copy(checkedAt = System.currentTimeMillis(), refreshError = error),
                    )
                }
            }
        }
        return error
    }

    private suspend fun edit(ids: List<BookId>, transform: (BookshelfEntryEntity) -> BookshelfEntryEntity) =
        withContext(io) {
            val changed = mutableListOf<Pair<BookId, Boolean>>()
            database.withTransaction {
                ids.distinct().forEach { id ->
                    if (database.bookDao().getByUrl(id.value) != null) {
                        val entry = database.bookshelfDao().get(id.value) ?: BookshelfEntryEntity(id.value)
                        val updated = transform(entry)
                        database.bookshelfDao().put(updated)
                        if (entry.onShelf != updated.onShelf) changed += id to updated.onShelf
                    }
                }
            }
            changed.forEach { (id, onShelf) ->
                sourceEvents?.get()?.enqueue(id, if (onShelf) "addBookShelf" else "delBookShelf")
            }
        }
}
