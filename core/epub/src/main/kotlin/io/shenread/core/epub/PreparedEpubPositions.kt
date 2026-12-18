package io.shenread.core.epub

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.services.PositionsService
import java.util.concurrent.atomic.AtomicBoolean

/** Eagerly prepared on IO before publishing a reading session; UI requests only return ready lists. */
internal class PreparedEpubPositions(private val delegate: PositionsService) : PositionsService {
    private data class Snapshot(val grouped: List<List<Locator>>, val flat: List<Locator>)

    @Volatile private var ready: Snapshot? = null
    private val lock = Mutex()
    private val closed = AtomicBoolean(false)
    suspend fun seed(groups: List<List<Locator>>) = withContext(Dispatchers.IO) {
        lock.withLock {
            if (!closed.get() && ready == null) ready = Snapshot(groups.map { it.toList() }, groups.flatten())
        }
    }
    private suspend fun snapshot(): Snapshot {
        // Readium may deliver a debounced location query while the closing fragment is detaching.
        if (closed.get()) return EMPTY
        ready?.let { return it }
        return withContext(Dispatchers.IO) {
            lock.withLock {
                if (closed.get()) return@withLock EMPTY
                ready ?: delegate.positionsByReadingOrder().let { groups ->
                    currentCoroutineContext().ensureActive()
                    if (closed.get()) return@withLock EMPTY
                    Snapshot(groups.map { it.toList() }, groups.flatten()).also { ready = it }
                }
            }
        }
    }
    override suspend fun positionsByReadingOrder(): List<List<Locator>> = snapshot().grouped
    override suspend fun positions(): List<Locator> = snapshot().flat
    override fun close() {
        if (closed.compareAndSet(false, true)) {
            ready = null
            delegate.close()
        }
    }
    private companion object {
        val EMPTY = Snapshot(emptyList(), emptyList())
    }
}
