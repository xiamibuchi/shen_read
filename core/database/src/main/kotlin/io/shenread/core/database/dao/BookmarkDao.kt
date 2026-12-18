package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.shenread.core.database.entity.BookmarkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BookmarkDao {
    @Query("SELECT * FROM bookmarks WHERE book_url = :bookUrl AND id = :id")
    suspend fun getById(bookUrl: String, id: Long): BookmarkEntity?

    @Query("UPDATE bookmarks SET source_mappings_json = :mappings WHERE book_url = :bookUrl AND id = :id")
    suspend fun updateSourceMappings(bookUrl: String, id: Long, mappings: String): Int

    @Query("SELECT * FROM bookmarks WHERE book_url = :bookUrl")
    suspend fun getByBook(bookUrl: String): List<BookmarkEntity>

    @Query("SELECT * FROM bookmarks WHERE book_url = :bookUrl ORDER BY chapter_index ASC, char_offset ASC")
    fun observeByBook(bookUrl: String): Flow<List<BookmarkEntity>>

    @Query(
        """
        SELECT COUNT(*) FROM bookmarks
        WHERE book_url = :bookUrl AND chapter_index = :chapterIndex AND char_offset = :charOffset
        """,
    )
    suspend fun exists(bookUrl: String, chapterIndex: Int, charOffset: Int): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(bookmark: BookmarkEntity): Long

    @Query("UPDATE bookmarks SET note = :note WHERE id = :id AND book_url = :bookUrl")
    suspend fun updateNote(bookUrl: String, id: Long, note: String?): Int

    @Query("DELETE FROM bookmarks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE bookmarks SET book_url = :target WHERE book_url = :source")
    suspend fun reassignBook(source: String, target: String): Int
}
