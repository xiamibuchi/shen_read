package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Embedded
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookshelfEntryEntity

@Dao
interface BookshelfDao {
    @Query(
        """
        SELECT b.*, COALESCE(s.pinned, 0) AS pinned, COALESCE(s.finished, 0) AS finished,
          COALESCE(s.archived, 0) AS archived, COALESCE(s.onShelf, 1) AS onShelf, COALESCE(s.tags, '') AS tags,
          COALESCE(s.contentUpdatedAt, 0) AS contentUpdatedAt, COALESCE(s.checkedAt, 0) AS checkedAt,
          s.refreshError,
          (SELECT c.title FROM book_chapters c WHERE c.book_url = b.book_url
            AND c.is_volume = 0 ORDER BY c.chapter_index DESC LIMIT 1) AS latestChapter,
          (SELECT CASE WHEN COUNT(*) = 1 THEN MIN(c.chapter_index) ELSE NULL END FROM book_chapters c
            WHERE c.book_url = b.book_url AND c.title = b.last_read_chapter_title) AS readIndex,
          (SELECT COUNT(*) FROM chapter_contents c WHERE c.book_url = b.book_url) AS cachedChapters,
          COALESCE(d.fileName, p.fileName) AS fileName, r.locatorJson AS readingLocatorJson,
          COALESCE(d.revision, p.rawHash) AS localRevision,
          CASE WHEN pb.book_id IS NULL THEN 0 ELSE 1 END AS bookPrivate,
          CASE WHEN pg.group_id IS NULL THEN 0 ELSE 1 END AS groupPrivate
        FROM books b LEFT JOIN bookshelf_entries s ON s.bookUrl = b.book_url
        LEFT JOIN local_documents d ON d.bookUrl = b.book_url
        LEFT JOIN local_publications p ON p.bookUrl = b.book_url
        LEFT JOIN reading_positions r ON r.bookUrl = b.book_url
        LEFT JOIN private_book_targets pb ON pb.book_id = b.book_url
        LEFT JOIN private_group_targets pg ON pg.group_id = b.group_id
        WHERE (:groupId = 0 OR (:groupId = -1 AND b.group_id = 0) OR b.group_id = :groupId)
          AND (:historyOnly = 0 OR s.historyHiddenThrough IS NULL OR b.last_read_at > s.historyHiddenThrough)
        ORDER BY b.last_read_at DESC, b.updated_at DESC, b.book_url
        """,
    )
    suspend fun get(groupId: Long, historyOnly: Boolean = false): List<BookshelfRow>

    @Query("SELECT * FROM bookshelf_entries WHERE bookUrl = :id")
    suspend fun get(id: String): BookshelfEntryEntity?

    @Query("SELECT COALESCE((SELECT onShelf FROM bookshelf_entries WHERE bookUrl = :id), 1)")
    fun observeMembership(id: String): kotlinx.coroutines.flow.Flow<Boolean>

    @Upsert
    suspend fun put(entry: BookshelfEntryEntity)

    @Query("SELECT * FROM bookshelf_entries")
    suspend fun all(): List<BookshelfEntryEntity>

    @Query("UPDATE bookshelf_entries SET archived = 0, onShelf = 1 WHERE bookUrl = :id")
    suspend fun restore(id: String)
}

data class BookshelfRow(
    @Embedded val book: BookEntity,
    val pinned: Boolean,
    val finished: Boolean,
    val archived: Boolean,
    val onShelf: Boolean = true,
    val tags: String,
    val contentUpdatedAt: Long,
    val checkedAt: Long = 0,
    val refreshError: String?,
    val latestChapter: String?,
    val readIndex: Int?,
    val cachedChapters: Int,
    val fileName: String?,
    val readingLocatorJson: String? = null,
    val localRevision: String? = null,
    val bookPrivate: Boolean = false,
    val groupPrivate: Boolean = false,
)
