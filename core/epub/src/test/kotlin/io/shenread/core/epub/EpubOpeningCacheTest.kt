package io.shenread.core.epub

import io.shenread.core.model.book.EpubMetadata
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.publication.services.PositionsService
import java.util.concurrent.atomic.AtomicInteger

class EpubOpeningCacheTest {
    private val value =
        EpubReadingData(EpubMetadata("book", "author", emptyList(), emptyList()), emptyList(), emptyList())
    private fun key(id: String, revision: String = "r1") =
        EpubReadingKey("$id-$revision", 10, 20, "3.4", "v2", "manifest")

    @Test fun recentEntriesSurviveWhileLeastRecentlyUsedAndOldRevisionsAreEvicted() {
        val cache = EpubReadingLru(maxEntries = 2)
        cache.put(key("a"), value)
        cache.put(key("b"), value)
        assertSame(value, cache.get(key("a")))
        cache.put(key("c"), value)
        assertNull(cache.get(key("b")))
        cache.put(key("a", "r2"), value.copy(metadata = value.metadata.copy(title = "edited")))
        assertNull(cache.get(key("a")))
        assertEquals("edited", cache.get(key("a", "r2"))?.metadata?.title)
        assertNull(cache.get(key("a", "r2").copy(bytes = 11)))
        assertNull(cache.get(key("a", "r2").copy(modified = 21)))
    }

    @Test fun oversizedResultsAreNotRetainedAndPressureClearsAllEntries() {
        val cache = EpubReadingLru(maxWeight = 1024)
        cache.put(key("small"), value)
        cache.put(key("large"), value.copy(metadata = value.metadata.copy(title = "x".repeat(1000))))
        assertNull(cache.get(key("large")))
        assertSame(value, cache.get(key("small")))
        cache.clear()
        assertNull(cache.get(key("small")))
    }

    @Test fun concurrentPositionRequestsPrepareOnlyOnceOffTheCallingThreadAndReuseReadyLists() = runBlocking {
        val count = AtomicInteger()
        val caller = Thread.currentThread()
        var worker: Thread? = null
        val service = PreparedEpubPositions(object : PositionsService {
            override suspend fun positionsByReadingOrder(): List<List<Locator>> {
                count.incrementAndGet()
                worker = Thread.currentThread()
                delay(20)
                return listOf(emptyList())
            }
        })
        val results = coroutineScope { List(8) { async { service.positionsByReadingOrder() } }.awaitAll() }
        assertEquals(1, count.get())
        assertNotSame(caller, worker)
        results.forEach { assertSame(results.first(), it) }
        assertSame(results.first(), service.positionsByReadingOrder())
        assertTrue(service.positions().isEmpty())
        service.close()
    }

    @Test fun cancelledPreparationIsNotPublishedAndClosedServicesCannotServeStaleResults() = runBlocking {
        val entered = CompletableDeferred<Unit>()
        val count = AtomicInteger()
        val service = PreparedEpubPositions(object : PositionsService {
            override suspend fun positionsByReadingOrder(): List<List<Locator>> {
                if (count.incrementAndGet() == 1) {
                    entered.complete(Unit)
                    awaitCancellation()
                }
                return listOf(emptyList())
            }
        })
        val pending = launch { service.positionsByReadingOrder() }
        entered.await()
        pending.cancelAndJoin()
        assertEquals(listOf(emptyList<Locator>()), service.positionsByReadingOrder())
        assertEquals(2, count.get())
        service.close()
        assertTrue(service.positionsByReadingOrder().isEmpty())
        assertTrue(service.positions().isEmpty())
        assertEquals(2, count.get())
    }
}
