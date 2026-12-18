package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.LocalDocumentEntity
import io.shenread.core.database.entity.ReadingPositionEntity

@Dao
interface LocalDocumentDao {
    @Query("SELECT * FROM local_documents WHERE bookUrl = :id")
    suspend fun get(id: String): LocalDocumentEntity?

    @Query("SELECT * FROM local_documents WHERE rawHash = :hash")
    suspend fun byHash(hash: String): LocalDocumentEntity?

    @Query("SELECT * FROM local_documents")
    suspend fun all(): List<LocalDocumentEntity>

    @Upsert
    suspend fun put(document: LocalDocumentEntity)

    @Query("SELECT * FROM reading_positions WHERE bookUrl = :id")
    suspend fun position(id: String): ReadingPositionEntity?

    @Query("SELECT * FROM reading_positions")
    suspend fun allPositions(): List<ReadingPositionEntity>

    @Upsert
    suspend fun savePosition(position: ReadingPositionEntity)

    @Query("DELETE FROM reading_positions WHERE bookUrl = :id")
    suspend fun deletePosition(id: String)
}
