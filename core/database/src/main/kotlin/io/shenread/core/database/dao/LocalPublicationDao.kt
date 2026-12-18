package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.LocalPublicationEntity

@Dao
interface LocalPublicationDao {
    @Query("SELECT * FROM local_publications WHERE bookUrl = :bookUrl")
    suspend fun get(bookUrl: String): LocalPublicationEntity?

    @Query("SELECT * FROM local_publications WHERE rawHash = :hash")
    suspend fun byHash(hash: String): LocalPublicationEntity?

    @Query("SELECT * FROM local_publications")
    suspend fun all(): List<LocalPublicationEntity>

    @Insert
    suspend fun insert(publication: LocalPublicationEntity)

    @Upsert
    suspend fun put(publication: LocalPublicationEntity)
}
