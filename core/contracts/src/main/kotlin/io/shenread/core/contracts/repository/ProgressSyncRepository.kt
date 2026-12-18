package io.shenread.core.contracts.repository

import io.shenread.core.model.book.*
import kotlinx.coroutines.flow.Flow

interface ProgressSyncRepository {
    val settings: Flow<ProgressSyncSettings>
    val status: Flow<ProgressSyncStatus>
    val books: Flow<List<ProgressSyncBook>>
    fun observeBook(id: BookId): Flow<ProgressSyncBook?>
    suspend fun loadSettings(): ProgressSyncSettings

    /** Null preserves the saved password; an empty string explicitly clears it. */
    suspend fun configure(value: ProgressSyncSettings, password: String?)
    suspend fun selectProvider(provider: ProgressSyncProvider)
    suspend fun disconnect()
    suspend fun synchronize()
    fun requestSync()
    suspend fun resumeIfUnread(bookId: BookId): ReadingLocator? = null

    /** Recheck all displayed heads before resolving; a new arrival requires a fresh choice. */
    suspend fun choose(bookId: BookId, eventId: String, expectedHeads: Set<String>): ReadingLocator
}
