package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import io.shenread.core.database.entity.BookChangeEntity

@Dao
interface BookChangeDao {
    @Query("SELECT * FROM book_changes WHERE sequence > :after ORDER BY sequence")
    suspend fun after(after: Long): List<BookChangeEntity>
}
