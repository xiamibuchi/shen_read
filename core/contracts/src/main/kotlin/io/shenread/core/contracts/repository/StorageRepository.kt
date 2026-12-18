package io.shenread.core.contracts.repository

import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.StorageKind
import io.shenread.core.model.settings.StorageSnapshot

interface StorageRepository {
    suspend fun snapshot(): StorageSnapshot
    suspend fun clear(kind: StorageKind, bookId: BookId? = null)
}

interface CacheMaintenance {
    suspend fun <T> exclusive(block: suspend () -> T): T
}

/** Host owns Coil, media playback and WorkManager; data never depends on features. */
interface StoragePlatform {
    suspend fun imageCacheBytes(): Long
    suspend fun clearImageCache()
    suspend fun mediaCacheBytes(): Long
    suspend fun clearMediaCache()
    suspend fun cancelDownloads(bookId: BookId?)
}
