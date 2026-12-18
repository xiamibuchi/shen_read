package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.ProgressSyncEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ProgressSyncDao {
    @Query("SELECT * FROM progress_sync WHERE space = :space")
    fun observe(space: String): Flow<List<ProgressSyncEntity>>

    @Query("SELECT * FROM progress_sync WHERE space = :space AND bookId = :bookId")
    suspend fun get(space: String, bookId: String): ProgressSyncEntity?

    @Query("SELECT * FROM progress_sync WHERE space = :space AND bookId = :bookId")
    fun observeBook(space: String, bookId: String): Flow<ProgressSyncEntity?>

    @Upsert
    suspend fun put(value: ProgressSyncEntity)

    @Query("SELECT * FROM progress_sync WHERE space = :space")
    suspend fun all(space: String): List<ProgressSyncEntity>

    @Query("UPDATE progress_sync SET pending = 0 WHERE space = :space AND bookId = :bookId AND localEvent = :event")
    suspend fun acknowledge(space: String, bookId: String, event: String)
}
