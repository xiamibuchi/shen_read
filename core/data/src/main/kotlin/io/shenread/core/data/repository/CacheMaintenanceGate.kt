package io.shenread.core.data.repository

import io.shenread.core.contracts.repository.CacheMaintenance
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import javax.inject.Inject
import javax.inject.Singleton

/** Download batches and destructive maintenance share this lock; cancel jobs before acquiring it. */
@Singleton
class CacheMaintenanceGate @Inject constructor() : CacheMaintenance {
    private val mutex = Mutex()
    override suspend fun <T> exclusive(block: suspend () -> T): T = mutex.withLock { block() }
}
