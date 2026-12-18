package io.shenread.core.database.dao

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert
import io.shenread.core.database.entity.PrivateBookTargetEntity
import io.shenread.core.database.entity.PrivateGroupTargetEntity
import kotlinx.coroutines.flow.Flow

@Dao
interface PrivacyTargetDao {
    @Query("SELECT book_id FROM private_book_targets")
    fun observePrivateBooks(): Flow<List<String>>

    @Query("SELECT group_id FROM private_group_targets")
    fun observePrivateGroups(): Flow<List<Long>>

    @Query("SELECT EXISTS(SELECT 1 FROM private_book_targets WHERE book_id = :bookId)")
    fun observeBookPrivate(bookId: String): Flow<Boolean>

    @Query("SELECT EXISTS(SELECT 1 FROM private_group_targets WHERE group_id = :groupId)")
    fun observeGroupPrivate(groupId: Long): Flow<Boolean>

    @Query(
        "SELECT EXISTS(SELECT 1 FROM books b JOIN private_group_targets p ON p.group_id = b.group_id " +
            "WHERE b.book_url = :bookId)",
    )
    fun observeGroupPrivateFlowForBook(bookId: String): Flow<Boolean>

    @Upsert
    suspend fun markBook(target: PrivateBookTargetEntity)

    @Query("DELETE FROM private_book_targets WHERE book_id = :bookId")
    suspend fun unmarkBook(bookId: String)

    @Upsert
    suspend fun markGroup(target: PrivateGroupTargetEntity)

    @Query("DELETE FROM private_group_targets WHERE group_id = :groupId")
    suspend fun unmarkGroup(groupId: Long)

    @Query("DELETE FROM private_book_targets WHERE book_id = :bookId")
    suspend fun deleteBook(bookId: String)

    @Query("DELETE FROM private_group_targets WHERE group_id = :groupId")
    suspend fun deleteGroup(groupId: Long)
}
