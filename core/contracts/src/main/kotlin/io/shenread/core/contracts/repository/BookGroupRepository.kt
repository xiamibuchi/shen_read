package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookGroup
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.flow.Flow

interface BookGroupRepository {
    fun observeGroups(): Flow<List<BookGroup>>
    val selectedGroup: Flow<Long>
    suspend fun selectGroup(id: Long)
    suspend fun create(name: String): Long
    suspend fun rename(id: Long, name: String)
    suspend fun delete(id: Long)
    suspend fun moveBooks(ids: List<BookId>, groupId: Long)
    suspend fun reorder(ids: List<Long>)
}
