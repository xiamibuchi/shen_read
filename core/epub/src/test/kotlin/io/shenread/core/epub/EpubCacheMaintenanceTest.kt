package io.shenread.core.epub

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile

@OptIn(ExperimentalCoroutinesApi::class)
class EpubCacheMaintenanceTest {
    @get:Rule val temporary = TemporaryFolder()

    @Test fun requestsCoalesceAndOnlyGrowthOrLowFrequencyIntervalTriggersAnotherPass() = runTest {
        val cleaner = EpubCacheMaintenance(
            backgroundScope,
            { testScheduler.currentTime },
            intervalMs = 10_000,
            growthBytes = 100,
            delayMs = 100,
        )
        val root = temporary.newFolder()
        var runs = 0
        repeat(10) { cleaner.request(root, 1) { runs++ } }
        runCurrent()
        assertEquals(0, runs)
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, runs)
        repeat(9) { cleaner.request(root, 10) { runs++ } }
        advanceTimeBy(100)
        runCurrent()
        assertEquals(1, runs)
        cleaner.request(root, 10) { runs++ }
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(2, runs)
        advanceTimeBy(10_000)
        cleaner.request(root) { runs++ }
        runCurrent()
        advanceTimeBy(100)
        runCurrent()
        assertEquals(3, runs)
    }

    @Test fun growthDuringAPassIsNotLostAndIoFailureAllowsALaterRetry() = runTest {
        val root = temporary.newFolder()
        val cleaner =
            EpubCacheMaintenance(backgroundScope, { testScheduler.currentTime }, growthBytes = 100, delayMs = 10)
        var runs = 0
        cleaner.request(root) {
            runs++
            cleaner.request(root, 100) { runs++ }
            throw java.io.IOException("disk unavailable")
        }
        runCurrent()
        advanceTimeBy(10)
        runCurrent()
        advanceTimeBy(10)
        runCurrent()
        assertEquals(2, runs)
    }

    @Test fun backgroundEvictionProtectsActiveLeasesAndReleasesTheLockBeforeDeletion() {
        val root = temporary.newFolder()
        val source = temporary.newFile("leased.epub")
        val book = EpubChunkBook(root, source) {}
        val chunks = File(root, EPUB_CHUNK_CACHE_VERSION)
        val folder = File(
            chunks,
            readingOwnerPrefix(source.parentFile.absolutePath) +
                EpubChunkBook.digest(source.absolutePath + ":" + source.length() + ":" + source.lastModified()),
        ).apply {
            mkdirs()
        }
        RandomAccessFile(File(folder, "large.xhtml"), "rw").use { it.setLength(EpubChunkBook.CACHE_TARGET_BYTES + 1) }
        EpubChunkBook.prune(chunks)
        assertTrue(folder.exists())
        book.release()
        // Closing must not synchronously scan or evict.
        assertTrue(folder.exists())
        EpubChunkBook.prune(chunks)
        assertFalse(folder.exists())
    }
}
