package io.shenread.core.data.download

import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import javax.inject.Inject
import javax.inject.Singleton

/** All persistent transfer runners share these slots. A chapter task retains its own per-source request limits. */
@Singleton
class DownloadExecutionLimiter @Inject constructor() {
    private val slots = Semaphore(2)
    suspend fun <T> execute(block: suspend () -> T): T = slots.withPermit { block() }
}
