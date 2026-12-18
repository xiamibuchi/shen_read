package io.shenread.core.data.repository

import androidx.room.withTransaction
import com.google.gson.Gson
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.dao.BookmarkDao
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.Bookmark
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.ReadingSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 书签存取。位置用字符偏移，换排版后不漂。 */
interface BookmarkRepository {

    fun observeByBook(bookId: BookId): Flow<List<Bookmark>>

    suspend fun isBookmarked(bookId: BookId, chapterIndex: Int, charOffset: Int): Boolean

    suspend fun add(
        bookId: BookId,
        chapterIndex: Int,
        chapterTitle: String,
        charOffset: Int,
        note: String? = null,
        locator: ReadingLocator? = null,
    ): Long

    suspend fun remove(id: Long)

    /** Changes only the note of a bookmark owned by this book; blank clears it. */
    suspend fun updateNote(bookId: BookId, id: Long, note: String?)

    /** The current source's confirmed anchor. Callers still validate its content before jumping. */
    suspend fun mappedLocator(bookId: BookId, id: Long): ReadingLocator?

    /** False if the bookmark, current source or chapter changed while resolving. */
    suspend fun saveMapping(bookId: BookId, id: Long, locator: ReadingLocator): Boolean
}

@Singleton
class RoomBookmarkRepository @Inject constructor(
    private val dao: BookmarkDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val database: ShenReadDatabase,
) : BookmarkRepository {

    override fun observeByBook(bookId: BookId): Flow<List<Bookmark>> =
        database.bookChanges.observe(bookId.value, io.shenread.core.database.BookChangeTopic.BOOKMARKS)
            .map { dao.getByBook(bookId.value).sortedWith(compareBy({ it.chapterIndex }, { it.charOffset })) }
            .distinctUntilChanged().map { list -> list.map { it.toModel() } }.flowOn(ioDispatcher)

    override suspend fun isBookmarked(bookId: BookId, chapterIndex: Int, charOffset: Int): Boolean =
        withContext(ioDispatcher) {
            dao.exists(bookId.value, chapterIndex, charOffset) >
                0
        }

    override suspend fun add(
        bookId: BookId,
        chapterIndex: Int,
        chapterTitle: String,
        charOffset: Int,
        note: String?,
        locator: ReadingLocator?,
    ): Long = withContext(ioDispatcher) {
        dao.insert(
            BookmarkEntity(
                bookUrl = bookId.value,
                chapterIndex = chapterIndex,
                chapterTitle = chapterTitle,
                charOffset = charOffset,
                note = note,
                createdAt = System.currentTimeMillis(),
                locatorJson = locator?.let { Gson().toJson(it) },
            ),
        )
    }

    override suspend fun remove(id: Long) {
        withContext(ioDispatcher) { dao.deleteById(id) }
    }

    override suspend fun updateNote(bookId: BookId, id: Long, note: String?) = withContext(ioDispatcher) {
        val value = note?.trim()?.takeIf { it.isNotEmpty() }
        require(value == null || value.length <= Bookmark.MAX_NOTE_LENGTH) { "书签备注最多 ${Bookmark.MAX_NOTE_LENGTH} 字" }
        check(dao.updateNote(bookId.value, id, value) == 1) { "书签已不存在，请重新打开书签列表" }
    }

    override suspend fun mappedLocator(bookId: BookId, id: Long): ReadingLocator? = withContext(ioDispatcher) {
        database.withTransaction {
            val book = database.bookDao().getByUrl(bookId.value) ?: return@withTransaction null
            val bookmark = dao.getById(bookId.value, id) ?: return@withTransaction null
            val source = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
            BookmarkSourceMappings.decode(bookmark.sourceMappingsJson)[source]
        }
    }

    override suspend fun saveMapping(bookId: BookId, id: Long, locator: ReadingLocator): Boolean =
        withContext(ioDispatcher) {
            database.withTransaction {
                val book = database.bookDao().getByUrl(bookId.value) ?: return@withTransaction false
                val bookmark = dao.getById(bookId.value, id) ?: return@withTransaction false
                val chapter = database.chapterDao().getChapter(bookId.value, locator.chapterIndex)
                    ?: return@withTransaction false
                val source = ReadingSource.key(book.origin, book.sourceBookUrl.ifBlank { book.bookUrl })
                if (locator.sourceKey != source || chapter.url != locator.chapterUrl ||
                    chapter.title != locator.chapterTitle || locator.offset < 0
                ) {
                    return@withTransaction false
                }
                val mappings = BookmarkSourceMappings.decode(bookmark.sourceMappingsJson) + (source to locator)
                dao.updateSourceMappings(bookId.value, id, BookmarkSourceMappings.encode(mappings)) == 1
            }
        }

    private fun BookmarkEntity.toModel(): Bookmark = Bookmark(
        id = id,
        bookId = BookId(bookUrl),
        chapterIndex = chapterIndex,
        chapterTitle = chapterTitle,
        charOffset = charOffset,
        note = note,
        createdAt = createdAt,
        locator = locatorJson?.let { runCatching { Gson().fromJson(it, ReadingLocator::class.java) }.getOrNull() },
    )
}
