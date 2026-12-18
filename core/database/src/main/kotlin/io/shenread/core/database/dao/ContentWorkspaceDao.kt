package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.shenread.core.database.entity.ContentOfflineTaskEntity
import io.shenread.core.database.entity.ContentStateEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface ContentWorkspaceDao {
    @Query("SELECT COALESCE(MAX(counter), 0) FROM content_state")
    fun observeVersion(): Flow<Long>

    @Query("SELECT * FROM content_state")
    suspend fun states(): List<ContentStateEntity>

    @Query("SELECT * FROM content_state WHERE `key` = :key AND field = :field")
    suspend fun state(key: String, field: String): ContentStateEntity?

    @Query("SELECT COALESCE(MAX(counter), 0) FROM content_state")
    suspend fun counter(): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun state(value: ContentStateEntity)

    @Query("SELECT * FROM content_state WHERE field = 'favoriteGroup'")
    fun groups(): Flow<List<ContentStateEntity>>

    @Query("SELECT * FROM content_offline_tasks ORDER BY articleId")
    fun tasks(): Flow<List<ContentOfflineTaskEntity>>

    @Query("SELECT * FROM content_offline_tasks WHERE articleId = :id")
    suspend fun task(id: String): ContentOfflineTaskEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun task(value: ContentOfflineTaskEntity)

    @Query("UPDATE content_offline_tasks SET state = 'WAITING' WHERE state = 'RUNNING'")
    suspend fun recoverTasks()

    @Query("DELETE FROM content_offline_tasks WHERE articleId = :id")
    suspend fun deleteTask(id: String)
}
