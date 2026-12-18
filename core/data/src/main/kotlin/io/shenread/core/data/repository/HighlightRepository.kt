package io.shenread.core.data.repository

import com.google.gson.Gson
import io.shenread.core.common.di.IoDispatcher
import io.shenread.core.database.dao.HighlightDao
import io.shenread.core.database.entity.HighlightEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.CharOffset
import io.shenread.core.model.book.Highlight
import io.shenread.core.model.book.ReadingLocator
import io.shenread.core.model.book.TextRange
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import javax.inject.Inject
import javax.inject.Singleton

/** 高亮存取。 */
interface HighlightRepository {

    fun observeByBook(bookId: BookId): Flow<List<Highlight>>

    suspend fun getByChapter(bookId: BookId, chapterIndex: Int): List<Highlight>
    suspend fun getByBook(bookId: BookId): List<Highlight>

    suspend fun add(
        bookId: BookId,
        chapterIndex: Int,
        range: TextRange,
        colorIndex: Int = 0,
        note: String? = null,
        locator: ReadingLocator? = null,
    ): Long

    suspend fun updateNote(id: Long, note: String?)

    suspend fun updateColor(id: Long, colorIndex: Int)

    suspend fun remove(id: Long)
}

@Singleton
class RoomHighlightRepository @Inject constructor(
    private val dao: HighlightDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    private val changes: io.shenread.core.database.BookChanges,
) : HighlightRepository {
    override suspend fun getByBook(bookId: BookId): List<Highlight> = withContext(ioDispatcher) {
        dao.getByBook(bookId.value).map { it.toModel() }
    }

    override fun observeByBook(bookId: BookId): Flow<List<Highlight>> =
        changes.observe(bookId.value, io.shenread.core.database.BookChangeTopic.HIGHLIGHTS)
            .map { dao.getByBook(bookId.value).sortedWith(compareBy({ it.chapterIndex }, { it.startOffset })) }
            .distinctUntilChanged().map { list -> list.map { it.toModel() } }.flowOn(ioDispatcher)

    override suspend fun getByChapter(bookId: BookId, chapterIndex: Int): List<Highlight> = withContext(ioDispatcher) {
        dao.getByChapter(bookId.value, chapterIndex).map { it.toModel() }
    }

    override suspend fun add(
        bookId: BookId,
        chapterIndex: Int,
        range: TextRange,
        colorIndex: Int,
        note: String?,
        locator: ReadingLocator?,
    ): Long = withContext(ioDispatcher) {
        dao.upsert(
            HighlightEntity(
                bookUrl = bookId.value,
                chapterIndex = chapterIndex,
                startOffset = range.start.value,
                endOffset = range.end.value,
                colorIndex = colorIndex,
                note = note,
                createdAt = System.currentTimeMillis(),
                locatorJson = locator?.let { Gson().toJson(it) },
            ),
        )
    }

    override suspend fun updateNote(id: Long, note: String?) = withContext(ioDispatcher) {
        require(note == null || note.length <= io.shenread.core.model.book.Bookmark.MAX_NOTE_LENGTH)
        dao.updateNote(id, note?.trim()?.takeIf { it.isNotEmpty() })
    }

    override suspend fun updateColor(id: Long, colorIndex: Int) {
        withContext(ioDispatcher) { dao.updateColor(id, colorIndex) }
    }

    override suspend fun remove(id: Long) {
        withContext(ioDispatcher) { dao.deleteById(id) }
    }

    private fun HighlightEntity.toModel(): Highlight = Highlight(
        id = id,
        bookId = BookId(bookUrl),
        chapterIndex = chapterIndex,
        range = TextRange(CharOffset(startOffset), CharOffset(endOffset)),
        colorIndex = colorIndex,
        note = note,
        createdAt = createdAt,
        locator = locatorJson?.let { runCatching { Gson().fromJson(it, ReadingLocator::class.java) }.getOrNull() },
    )
}
