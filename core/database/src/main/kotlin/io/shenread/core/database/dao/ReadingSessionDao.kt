package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.shenread.core.database.entity.ReadingSessionEntity

@Dao
interface ReadingSessionDao {
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(session: ReadingSessionEntity)

    @Query("SELECT * FROM reading_sessions WHERE sessionId = :id")
    suspend fun get(id: String): ReadingSessionEntity?

    @Query("SELECT * FROM reading_sessions WHERE bookId = :bookId ORDER BY startedAt DESC")
    suspend fun byBook(bookId: String): List<ReadingSessionEntity>

    @Query("SELECT * FROM reading_sessions ORDER BY startedAt DESC")
    suspend fun all(): List<ReadingSessionEntity>

    @Query("UPDATE reading_sessions SET bookId = :target WHERE bookId = :source")
    suspend fun reassignBook(source: String, target: String): Int

    @Query("DELETE FROM reading_sessions WHERE sessionId IN (:ids)")
    suspend fun delete(ids: List<String>)

    @Query(
        "SELECT COUNT(*) FROM reading_sessions WHERE bookId = :bookId",
    )
    suspend fun count(bookId: String): Int

    @Query(
        "SELECT COALESCE(SUM(durationMs), 0) FROM reading_sessions WHERE bookId = :bookId",
    )
    suspend fun duration(bookId: String): Long
}
