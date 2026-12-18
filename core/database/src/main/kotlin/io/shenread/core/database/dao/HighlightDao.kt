package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.HighlightEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface HighlightDao {
    @Query("SELECT * FROM highlights WHERE book_url = :bookUrl")
    suspend fun getByBook(bookUrl: String): List<HighlightEntity>

    @Query("SELECT * FROM highlights WHERE book_url = :bookUrl ORDER BY chapter_index ASC, start_offset ASC")
    fun observeByBook(bookUrl: String): Flow<List<HighlightEntity>>

    @Query("SELECT * FROM highlights WHERE book_url = :bookUrl AND chapter_index = :chapterIndex")
    suspend fun getByChapter(bookUrl: String, chapterIndex: Int): List<HighlightEntity>

    @Upsert
    suspend fun upsert(highlight: HighlightEntity): Long

    @Query("UPDATE highlights SET color_index = :colorIndex WHERE id = :id")
    suspend fun updateColor(id: Long, colorIndex: Int)

    @Query("UPDATE highlights SET note = :note WHERE id = :id")
    suspend fun updateNote(id: Long, note: String?)

    @Query("SELECT * FROM highlights WHERE id = :id")
    suspend fun getById(id: Long): HighlightEntity?

    @Query("DELETE FROM highlights WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("UPDATE highlights SET book_url = :target WHERE book_url = :source")
    suspend fun reassignBook(source: String, target: String): Int
}
