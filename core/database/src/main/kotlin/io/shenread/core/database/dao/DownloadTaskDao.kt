package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import io.shenread.core.database.entity.DownloadTaskEntity
import kotlinx.coroutines.flow.Flow

@Dao
@Suppress("TooManyFunctions") // Atomic state transitions and checkpoints for the single persistent queue.
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY createdAt DESC, id DESC")
    fun observe(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE kind='MODEL'")
    suspend fun retiredModelDownloads(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE id = :id")
    suspend fun get(id: Long): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE identity = :identity")
    suspend fun byIdentity(identity: String): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE kind NOT IN ('CHAPTER','MODEL') AND state IN ('WAITING','RUNNING')")
    suspend fun pending(): List<DownloadTaskEntity>

    @Query("UPDATE download_tasks SET state='RUNNING' WHERE id=:id AND state IN ('WAITING','RUNNING')")
    suspend fun claim(id: Long): Int

    @Query("UPDATE download_tasks SET state='PAUSED', message=NULL WHERE id=:id AND state IN ('WAITING','RUNNING')")
    suspend fun pause(id: Long): Int

    @Query(
        "UPDATE download_tasks SET state='CANCELLED', message=NULL WHERE id=:id " +
            "AND state IN ('WAITING','RUNNING','PAUSED','WAITING_INPUT')",
    )
    suspend fun cancel(id: Long): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(task: DownloadTaskEntity): Long

    @Query("UPDATE download_tasks SET state=:state, message=:message WHERE id=:id")
    suspend fun state(id: Long, state: String, message: String? = null)

    @Query(
        "UPDATE download_tasks SET state='WAITING', retries=0, refreshes=0, retryAt=0, message=NULL " +
            "WHERE id=:id AND state IN ('PAUSED','FAILED','CANCELLED','WAITING_INPUT')",
    )
    suspend fun resume(id: Long)

    @Query(
        "UPDATE download_tasks SET downloaded=:bytes, total=:total, etag=:etag, lastModified=:modified, percent=:percent WHERE id=:id AND state='RUNNING'",
    )
    suspend fun progress(id: Long, bytes: Long, total: Long, etag: String?, modified: String?, percent: Float = -1f)

    @Query(
        "UPDATE download_tasks SET retries=:retries, retryAt=:retryAt, message=:message WHERE id=:id AND state='RUNNING'",
    )
    suspend fun retry(id: Long, retries: Int, retryAt: Long, message: String)

    @Query("UPDATE download_tasks SET retryAt=0, message=NULL WHERE id=:id AND state='RUNNING'")
    suspend fun clearRetry(id: Long)

    @Query(
        "UPDATE download_tasks SET url=:url, refreshes=refreshes+1, streamKeys=NULL WHERE id=:id AND state='RUNNING'",
    )
    suspend fun refreshed(id: Long, url: String)

    @Query("UPDATE download_tasks SET kind='ADAPTIVE', mimeType=:mime WHERE id=:id")
    suspend fun adaptive(id: Long, mime: String)

    @Query("UPDATE download_tasks SET streamKeys=:keys WHERE id=:id AND state='RUNNING'")
    suspend fun tracks(id: Long, keys: String)

    @Query("UPDATE download_tasks SET state=:state, message=:message, retryAt=0 WHERE id=:id AND state='RUNNING'")
    suspend fun finish(id: Long, state: String, message: String? = null)

    @Query("SELECT * FROM download_tasks WHERE kind='CHAPTER'")
    fun chapterRecords(): Flow<List<DownloadTaskEntity>>

    @Query("UPDATE download_tasks SET chapterSnapshot=:snapshot, state=:state, createdAt=:createdAt WHERE id=:id")
    suspend fun chapterSnapshot(id: Long, snapshot: String, state: String, createdAt: Long)

    @Query("DELETE FROM download_tasks WHERE id=:id")
    suspend fun delete(id: Long)

    @Query("UPDATE download_tasks SET fileName=:name, mimeType=:mime WHERE id=:id AND state='RUNNING'")
    suspend fun fileMetadata(id: Long, name: String, mime: String?)

    @Query(
        "UPDATE download_tasks SET url=:url, downloaded=0, total=-1, etag=NULL, lastModified=NULL " +
            "WHERE id=:id AND url != :url AND state='RUNNING'",
    )
    suspend fun retarget(id: Long, url: String): Int

    @Query(
        "UPDATE download_tasks SET state='COMPLETED', bookId=:book, message=:message, retryAt=0 " +
            "WHERE identity=:identity AND kind='LIBRARY'",
    )
    suspend fun libraryResult(identity: String, book: String, message: String)
}
