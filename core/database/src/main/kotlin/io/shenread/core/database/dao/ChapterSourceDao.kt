package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.ChapterSourceOverrideEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ChapterSourceDao {
    @Query("SELECT * FROM chapter_source_overrides WHERE bookId = :bookId ORDER BY chapterIndex")
    fun observe(bookId: String): Flow<List<ChapterSourceOverrideEntity>>

    @Query("SELECT * FROM chapter_source_overrides WHERE bookId = :bookId ORDER BY chapterIndex")
    suspend fun all(bookId: String): List<ChapterSourceOverrideEntity>

    @Query("SELECT * FROM chapter_source_overrides WHERE bookId = :bookId AND chapterIndex = :index")
    suspend fun get(bookId: String, index: Int): ChapterSourceOverrideEntity?

    @Upsert
    suspend fun put(value: ChapterSourceOverrideEntity)

    @Query(
        "UPDATE chapter_source_overrides SET pending = 1, token = lower(hex(randomblob(16))) " +
            "WHERE bookId = :bookId AND active = 1",
    )
    suspend fun invalidate(bookId: String)
}
