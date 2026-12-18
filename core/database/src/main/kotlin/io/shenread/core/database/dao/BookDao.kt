package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import io.shenread.core.database.entity.BookEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BookDao {
    @Query(
        """
        SELECT b.* FROM books b LEFT JOIN bookshelf_entries s ON s.bookUrl = b.book_url
        WHERE COALESCE(s.archived, 0) = 0 AND COALESCE(s.onShelf, 1) = 1
          AND (:groupId = 0 OR (:groupId = -1 AND b.group_id = 0) OR b.group_id = :groupId)
          AND (:query = '' OR instr(lower(b.name), lower(:query)) > 0 OR instr(lower(b.author), lower(:query)) > 0)
        ORDER BY COALESCE(s.pinned, 0) DESC,
          CASE WHEN :sort = 'name' THEN lower(b.name) END ASC,
          CASE WHEN :sort = 'author' THEN lower(b.author) END ASC,
          CASE WHEN :sort = 'updated' THEN b.updated_at END DESC,
          CASE WHEN :sort = 'recent' THEN b.last_read_at END DESC,
          b.updated_at DESC, b.book_url
        LIMIT :limit OFFSET :offset
    """,
    )
    suspend fun managementPage(
        query: String,
        groupId: Long,
        limit: Int,
        offset: Int,
        sort: String = "recent",
    ): List<BookEntity>

    @Query(
        """
        SELECT COUNT(*) FROM books b LEFT JOIN bookshelf_entries s ON s.bookUrl = b.book_url
        WHERE COALESCE(s.archived, 0) = 0 AND COALESCE(s.onShelf, 1) = 1
          AND (:groupId = 0 OR (:groupId = -1 AND b.group_id = 0) OR b.group_id = :groupId)
          AND (:query = '' OR instr(lower(b.name), lower(:query)) > 0 OR instr(lower(b.author), lower(:query)) > 0)
    """,
    )
    suspend fun managementCount(query: String, groupId: Long): Int

    @Query("SELECT * FROM books")
    suspend fun getAllForProgressSync(): List<BookEntity>

    /**
     * 书架列表。
     *
     * 返回 [Flow] 而非 suspend 列表：Room 会在表变更时自动重新发射，
     * 这样 Repository 无需手动通知，UI 也无需轮询 —— 单一数据源的基础。
     */
    @Query(
        """
        SELECT * FROM books
        WHERE (:groupId = 0 OR (:groupId = -1 AND group_id = 0) OR group_id = :groupId)
        ORDER BY
            CASE WHEN last_read_at IS NULL THEN 1 ELSE 0 END,
            last_read_at DESC,
            updated_at DESC
        """,
    )
    fun observeAll(groupId: Long = 0): Flow<List<BookEntity>>

    @Query("SELECT * FROM books WHERE book_url = :bookUrl")
    fun observeByUrl(bookUrl: String): Flow<BookEntity?>

    @Query("SELECT * FROM books WHERE book_url = :bookUrl")
    suspend fun getByUrl(bookUrl: String): BookEntity?

    @Query("SELECT * FROM books WHERE origin = :origin AND source_book_url = :url LIMIT 1")
    suspend fun findSourceBook(origin: String, url: String): BookEntity?

    @Query(
        """UPDATE books SET name = :name, author = :author, cover_url = COALESCE(:cover, cover_url),
        intro = COALESCE(:intro, intro) WHERE book_url = :id AND origin = :origin AND source_book_url = :sourceUrl""",
    )
    suspend fun updateSourceMetadata(
        id: String,
        origin: String,
        sourceUrl: String,
        name: String,
        author: String,
        cover: String?,
        intro: String?,
    )

    @Query(
        """UPDATE books SET type = :type WHERE book_url = :id AND origin = :origin AND type != :type
           AND CASE WHEN source_book_url = '' THEN book_url ELSE source_book_url END = :url""",
    )
    suspend fun updateSourceType(id: String, origin: String, url: String, type: Int): Int

    @Upsert
    suspend fun upsertEntity(book: BookEntity)

    @Transaction
    suspend fun upsert(book: BookEntity) {
        val existing = getByUrl(book.bookUrl)
        val cover = if (existing == null) book.customCoverUrl else existing.customCoverUrl
        val addedAt = existing?.addedAt ?: book.addedAt.takeIf { it > 0 } ?: System.currentTimeMillis()
        upsertEntity(book.copy(customCoverUrl = cover, addedAt = addedAt))
    }

    @Query("UPDATE books SET custom_cover_url = :cover WHERE book_url = :id")
    suspend fun setCustomCover(id: String, cover: String?): Int

    @Query("SELECT custom_cover_url FROM books WHERE custom_cover_url IS NOT NULL")
    suspend fun customCovers(): List<String>

    @Query("DELETE FROM books WHERE book_url = :bookUrl")
    suspend fun deleteByUrl(bookUrl: String)

    @Query("UPDATE books SET last_read_chapter_title = :title, last_read_at = :at WHERE book_url = :bookUrl")
    suspend fun updateProgress(bookUrl: String, title: String?, at: Long)

    @Query("UPDATE books SET added_at = :at WHERE book_url = :bookUrl")
    suspend fun updateAddedAt(bookUrl: String, at: Long)

    @Query("SELECT DISTINCT group_id FROM books WHERE book_url IN (:ids) AND group_id > 0")
    suspend fun groupsForBooks(ids: List<String>): List<Long>

    @Query("UPDATE books SET group_id = :groupId WHERE book_url IN (:ids)")
    suspend fun moveToGroup(ids: List<String>, groupId: Long)

    @Query("UPDATE books SET group_id = 0 WHERE group_id = :groupId")
    suspend fun ungroup(groupId: Long)
}
