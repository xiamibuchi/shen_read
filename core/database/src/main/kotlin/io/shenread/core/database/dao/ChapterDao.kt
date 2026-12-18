package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.ChapterContentEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChapterDao : ChapterContentQueries {
    @Query(
        "UPDATE book_chapters SET title = :title WHERE book_url = :bookUrl AND chapter_index = :index " +
            "AND url IS :chapterUrl AND EXISTS (SELECT 1 FROM books WHERE book_url = :bookUrl " +
            "AND origin = :origin AND CASE WHEN source_book_url = '' THEN book_url ELSE source_book_url END = :sourceBookUrl)",
    )
    suspend fun updateTitleIfSourceCurrent(
        bookUrl: String,
        index: Int,
        chapterUrl: String?,
        origin: String,
        sourceBookUrl: String,
        title: String,
    ): Int

    @Query("SELECT token FROM chapter_source_overrides WHERE bookId = :bookUrl AND chapterIndex = :index")
    suspend fun chapterSourceToken(bookUrl: String, index: Int): String?

    @Query(
        "UPDATE chapter_source_overrides SET pending = 1, token = lower(hex(randomblob(16))) " +
            "WHERE bookId = :bookUrl AND active = 1 AND pending = 0 " +
            "AND NOT EXISTS (SELECT 1 FROM book_chapters c JOIN books b ON b.book_url = c.book_url " +
            "WHERE c.book_url = bookId AND c.chapter_index = chapterIndex AND c.url IS logicalUrl " +
            "AND c.title = logicalTitle AND b.origin = baseOrigin " +
            "AND CASE WHEN b.source_book_url = '' THEN b.book_url ELSE b.source_book_url END = baseBookUrl)",
    )
    suspend fun markChangedChapterSources(bookUrl: String)

    @Query(
        "DELETE FROM chapter_contents WHERE book_url = :bookUrl AND chapter_index IN " +
            "(SELECT chapterIndex FROM chapter_source_overrides WHERE bookId = :bookUrl AND active = 1 AND pending = 1)",
    )
    suspend fun clearPendingSourceContents(bookUrl: String)

    @Transaction
    suspend fun cacheIfChapterSourceCurrent(
        content: ChapterContentEntity,
        origin: String,
        sourceBookUrl: String,
        chapterUrl: String?,
        token: String,
    ): Boolean {
        if (!isSourceCurrent(content.bookUrl, origin, sourceBookUrl) ||
            chapterSourceToken(content.bookUrl, content.chapterIndex).orEmpty() != token ||
            getChapter(content.bookUrl, content.chapterIndex)?.url != chapterUrl
        ) {
            return false
        }
        upsertContent(content)
        return true
    }

    @Query(
        "SELECT COUNT(*) AS chapters, COUNT(c.cache_key) AS cachedChapters, " +
            "COALESCE(SUM(length(CAST(c.content AS BLOB))), 0) AS bytes FROM book_chapters b " +
            "LEFT JOIN chapter_contents c ON c.book_url = b.book_url AND c.chapter_index = b.chapter_index " +
            "WHERE b.book_url = :bookUrl AND b.is_volume = 0",
    )
    suspend fun downloadStorage(bookUrl: String): ChapterDownloadStorage

    @Query(
        "SELECT b.book_url AS bookUrl, b.name AS name, COUNT(c.cache_key) AS chapters, " +
            "COALESCE(SUM(length(CAST(c.content AS BLOB))), 0) AS bytes FROM books b " +
            "JOIN chapter_contents c ON c.book_url = b.book_url WHERE b.origin NOT LIKE 'loc_book%' " +
            "GROUP BY b.book_url, b.name ORDER BY bytes DESC",
    )
    suspend fun storageByBook(): List<BookContentStorage>

    @Query(
        "DELETE FROM chapter_contents WHERE (:bookUrl IS NULL OR book_url = :bookUrl) " +
            "AND book_url IN (SELECT book_url FROM books WHERE origin NOT LIKE 'loc_book%')",
    )
    suspend fun clearNetworkContents(bookUrl: String?)

    @Query("SELECT * FROM book_chapters WHERE book_url = :bookUrl ORDER BY chapter_index ASC")
    fun observeChapters(bookUrl: String): Flow<List<BookChapterEntity>>

    @Query("SELECT * FROM book_chapters WHERE book_url = :bookUrl ORDER BY chapter_index ASC")
    suspend fun getChapters(bookUrl: String): List<BookChapterEntity>

    @Query("SELECT * FROM book_chapters WHERE book_url = :bookUrl AND chapter_index = :index")
    suspend fun getChapter(bookUrl: String, index: Int): BookChapterEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertChapters(chapters: List<BookChapterEntity>)

    @Query("DELETE FROM book_chapters WHERE book_url = :bookUrl")
    suspend fun deleteChapters(bookUrl: String)

    @Query("DELETE FROM chapter_contents WHERE book_url = :bookUrl")
    suspend fun clearContents(bookUrl: String)

    @Query(
        "SELECT EXISTS(SELECT 1 FROM books WHERE book_url = :bookUrl AND origin = :origin " +
            "AND CASE WHEN source_book_url = '' THEN book_url ELSE source_book_url END = :sourceBookUrl " +
            "AND (:type IS NULL OR type = :type))",
    )
    suspend fun isSourceCurrent(bookUrl: String, origin: String, sourceBookUrl: String, type: Int? = null): Boolean

    /** 换源清理完成后，旧请求不能把旧源正文重新写回缓存。 */
    @Transaction
    suspend fun cacheIfSourceCurrent(
        content: ChapterContentEntity,
        origin: String,
        sourceBookUrl: String,
        type: Int? = null,
    ): Boolean {
        if (!isSourceCurrent(content.bookUrl, origin, sourceBookUrl, type)) return false
        if (!chapterSourceToken(content.bookUrl, content.chapterIndex).isNullOrEmpty()) return false
        upsertContent(content)
        return true
    }

    @Query("UPDATE books SET total_chapter_count = :count WHERE book_url = :bookUrl")
    suspend fun updateChapterCount(bookUrl: String, count: Int)

    @Query("SELECT * FROM bookshelf_entries WHERE bookUrl = :bookUrl")
    suspend fun shelfEntry(bookUrl: String): io.shenread.core.database.entity.BookshelfEntryEntity?

    @androidx.room.Upsert
    suspend fun putShelfEntry(entry: io.shenread.core.database.entity.BookshelfEntryEntity)

    @Transaction
    suspend fun syncIfSourceCurrent(
        bookUrl: String,
        origin: String,
        sourceBookUrl: String,
        chapters: List<BookChapterEntity>,
    ): Int {
        if (!isSourceCurrent(bookUrl, origin, sourceBookUrl)) return 0
        val previous = getChapters(bookUrl)
        val changed = previous != chapters
        // 目录缩短时移除过期项，保留正文缓存及阅读锚点。
        deleteChapters(bookUrl)
        upsertChapters(chapters)
        markChangedChapterSources(bookUrl)
        clearPendingSourceContents(bookUrl)
        updateChapterCount(bookUrl, chapters.size)
        if (changed) {
            val entry = shelfEntry(bookUrl) ?: io.shenread.core.database.entity.BookshelfEntryEntity(bookUrl)
            putShelfEntry(entry.copy(contentUpdatedAt = System.currentTimeMillis(), refreshError = null))
        }
        return chapters.size
    }
}

data class BookContentStorage(val bookUrl: String, val name: String, val bytes: Long, val chapters: Int)

data class ChapterDownloadStorage(val chapters: Int, val cachedChapters: Int, val bytes: Long)

data class SearchCacheMetadata(val chapterIndex: Int, val cachedAt: Long, val bytes: Long)
