package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import io.shenread.core.database.entity.BookGroupEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface BookGroupDao {
    @Query("SELECT * FROM book_groups ORDER BY sort_order, id")
    fun observeAll(): Flow<List<BookGroupEntity>>

    @Query("SELECT * FROM book_groups ORDER BY sort_order, id")
    suspend fun getAll(): List<BookGroupEntity>

    @Insert
    suspend fun insert(group: BookGroupEntity): Long

    @Query("UPDATE book_groups SET name = :name WHERE id = :id")
    suspend fun rename(id: Long, name: String)

    @Query("DELETE FROM book_groups WHERE id = :id")
    suspend fun delete(id: Long)

    @Query(
        "DELETE FROM book_groups WHERE id IN (:ids) AND NOT EXISTS (SELECT 1 FROM books WHERE group_id = book_groups.id)",
    )
    suspend fun deleteIfEmpty(ids: List<Long>)

    @Query("UPDATE book_groups SET sort_order = :order WHERE id = :id")
    suspend fun updateOrder(id: Long, order: Int)
}
