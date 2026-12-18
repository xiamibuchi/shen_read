package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.LibraryTaskEntity
import io.shenread.core.database.entity.RemoteBookLinkEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface RemoteLibraryDao {
    @Query("SELECT * FROM library_tasks ORDER BY createdAt DESC, id")
    fun observeTasks(): Flow<List<LibraryTaskEntity>>

    @Query("SELECT * FROM library_tasks WHERE id = :id")
    suspend fun task(id: String): LibraryTaskEntity?

    @Query(
        "SELECT library_tasks.* FROM library_tasks JOIN download_tasks ON identity = 'library:' || library_tasks.id " +
            "WHERE operation = :operation AND input = :input AND serverId IS :server " +
            "AND download_tasks.state IN ('WAITING', 'RUNNING', 'PAUSED', 'WAITING_INPUT') LIMIT 1",
    )
    suspend fun active(operation: String, input: String, server: String?): LibraryTaskEntity?

    @Upsert
    suspend fun put(task: LibraryTaskEntity)

    @Query("DELETE FROM library_tasks WHERE id = :id")
    suspend fun deleteTask(id: String)

    @Query("UPDATE library_tasks SET state = :state, message = :message WHERE id = :id")
    suspend fun status(id: String, state: String, message: String)

    @Query(
        "UPDATE library_tasks SET bytes = :bytes, total = :total, message = :message " +
            "WHERE id = :id AND state = 'RUNNING'",
    )
    suspend fun progress(id: String, bytes: Long, total: Long, message: String)

    @Query("SELECT * FROM remote_book_links")
    fun observeLinks(): Flow<List<RemoteBookLinkEntity>>

    @Query("SELECT * FROM remote_book_links WHERE serverId = :server AND path = :path ORDER BY member LIMIT 1")
    suspend fun link(server: String, path: String): RemoteBookLinkEntity?

    @Query("SELECT * FROM remote_book_links WHERE serverId = :server AND path = :path ORDER BY member")
    suspend fun links(server: String, path: String): List<RemoteBookLinkEntity>

    @Upsert
    suspend fun put(link: RemoteBookLinkEntity)
}
