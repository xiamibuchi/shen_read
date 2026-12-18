package io.shenread.core.ui.component

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.atomic.AtomicLong

/** Serialize disk-cache writes with clearing, rejecting requests started before a clear. */
object BookImageCacheEpoch {
    private val epoch = AtomicLong()
    private val writes = Mutex()
    fun current(): Long = epoch.get()
    suspend fun clear(block: () -> Unit) = writes.withLock {
        epoch.incrementAndGet()
        block()
    }
    suspend fun writeIfCurrent(generation: Long, block: () -> Unit) = writes.withLock {
        if (generation == epoch.get()) block()
    }
}
