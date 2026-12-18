package io.shenread.core.epub

import android.content.Context
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.verify
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

class EpubPersistentCacheTest {
    @get:Rule val temporary = TemporaryFolder()
    private val key = EpubReadingKey("revision", 100, 200, "readium-3.4", "chunks-v2", "manifest")
    private val location = EpubLocation(
        "OPS/a.xhtml", title = "第一章", fragments = listOf("a", "中文"),
        progression = .25,
        totalProgression = .5,
        position = 2,
        cssSelector = "#p1",
        before = "前文",
        highlight = "正文",
        after = "后文",
    )
    private val value = EpubReadingData(
        EpubMetadata(
            "书名",
            "作者",
            listOf(location),
            listOf(EpubTocEntry("分卷", null, listOf(EpubTocEntry("第一章", location)))),
        ),
        listOf(location),
        listOf(listOf(location)),
    )

    @Test fun firstOpenReturnsBeforePersistenceAndImmediateReopenUsesMemory() = runBlocking {
        val root = temporary.newFolder()
        val delayed = mutableListOf<suspend () -> Unit>()
        val cache = EpubReadingCache(root, deferWrite = { delayed += it })
        assertSame(value, cache.getOrBuild(key) { value })
        assertFalse(File(root, key.fileName).exists())
        assertSame(value, cache.getOrBuild(key) { error("重复打开不应重新准备") })
        assertEquals(1, delayed.size)
        delayed.single().invoke()
        assertEquals(value, EpubReadingCache(root).getOrBuild(key) { error("应命中磁盘") })
    }

    @Test fun clearingOrRemovingOwnerCancelsQueuedWritesWithoutResurrectingDeletedCaches() = runBlocking {
        val root = temporary.newFolder()
        val delayed = mutableListOf<suspend () -> Unit>()
        val cache = EpubReadingCache(root, deferWrite = { delayed += it })
        cache.getOrBuild(key) { value }
        cache.clear()
        delayed.removeAt(0).invoke()
        assertEquals(0L, cache.diskSize())
        cache.getOrBuild(key) { value }
        cache.removeOwner(key.owner)
        delayed.removeAt(0).invoke()
        assertEquals(0L, cache.diskSize())
    }

    @Test fun validatedMemorySkipsDeepChecksButStillChecksSourceIdentity() = runBlocking {
        val cache = EpubReadingCache(temporary.newFolder())
        var deepChecks = 0
        var sameSource = true
        suspend fun load() = cache.getOrBuild(
            key,
            valid = {
                deepChecks++
                true
            },
            validMemory = { sameSource },
        ) { value }
        load()
        val checks = deepChecks
        repeat(3) { load() }
        assertEquals(checks, deepChecks)
        sameSource = false
        load()
        assertTrue(deepChecks > checks)
    }

    @Test fun deferredSnapshotsAreBoundedAndMemoryPressureReleasesThem() = runBlocking {
        val root = temporary.newFolder()
        val delayed = mutableListOf<suspend () -> Unit>()
        val cache = EpubReadingCache(root, deferWrite = { delayed += it })
        repeat(8) { n -> cache.getOrBuild(key.copy(revision = "r$n")) { value } }
        delayed.forEach { it() }
        assertTrue(root.listFiles().orEmpty().count { it.extension == "cache" } <= 4)
        delayed.clear()
        val other = key.copy(revision = "memory-pressure")
        cache.getOrBuild(other) { value }
        cache.clearMemory()
        delayed.single().invoke()
        assertFalse(File(root, other.fileName).exists())
    }

    @Test fun valuesRoundTripWithFullCoordinatesAndGroupingNodes() {
        assertEquals(value, EpubReadingCodec.decode(key, EpubReadingCodec.encode(key, value)))
    }

    @Test fun wrongVersionChecksumTruncationTrailingBytesAndIdentityAreRejected() {
        val encoded = EpubReadingCodec.encode(key, value)
        val invalid = listOf(
            encoded.copyOf().also { it[7] = 99 },
            encoded.copyOf().also { it[it.lastIndex] = 0 },
            encoded.copyOf(20),
            encoded + byteArrayOf(1),
        )
        invalid.forEach {
            assertTrue(runCatching { EpubReadingCodec.decode(key, it) }.exceptionOrNull() is IOException)
        }
        assertTrue(
            runCatching {
                EpubReadingCodec.decode(key.copy(engineVersion = "next"), encoded)
            }.exceptionOrNull() is IOException,
        )
    }

    @Test fun oversizedFieldsAndInvalidFractionsAreNotSerialized() {
        assertTrue(
            runCatching {
                EpubReadingCodec.encode(key, value.copy(metadata = value.metadata.copy(title = "x".repeat(300_000))))
            }
                .exceptionOrNull() is IOException,
        )
        assertTrue(
            runCatching {
                EpubReadingCodec.encode(key, value.copy(renderOrder = listOf(location.copy(progression = Double.NaN))))
            }
                .exceptionOrNull() is IOException,
        )
    }

    @Test fun memoryThenDiskAvoidRebuildingAfterARepositoryRestart() = runBlocking {
        val root = temporary.newFolder()
        val count = AtomicInteger()
        val events = mutableListOf<String>()
        val cache = EpubReadingCache(root, event = events::add)
        suspend fun load(cache: EpubReadingCache) = cache.getOrBuild(key) {
            count.incrementAndGet()
            value
        }
        assertSame(value, load(cache))
        assertSame(value, load(cache))
        assertEquals(value, load(EpubReadingCache(root, event = events::add)))
        assertEquals(1, count.get())
        assertTrue("memory.hit" in events)
        assertTrue("disk.hit" in events)
    }

    @Test fun maintenanceBeforeFirstOpenSharesTheReaderInstanceAndClearsItsMemory() = runBlocking {
        val context = mockk<Context>()
        every { context.noBackupFilesDir } returns temporary.newFolder()
        every { context.applicationContext } returns context
        every { context.registerComponentCallbacks(any()) } just Runs
        val maintenance = EpubReadingCaches.maintenance(context)
        val reader = EpubReadingCaches.get(context)
        assertSame(maintenance, reader)
        assertSame(reader, EpubReadingCaches.get(context))
        verify(exactly = 1) { context.registerComponentCallbacks(any()) }
        var builds = 0
        suspend fun open() = reader.getOrBuild(key) {
            builds++
            value
        }
        open()
        open()
        assertEquals(1, builds)
        maintenance.clear()
        open()
        assertEquals(2, builds)
    }

    @Test fun everyIdentityChangeRebuildsInsteadOfServingAnotherVersion() = runBlocking {
        val root = temporary.newFolder()
        val cache = EpubReadingCache(root)
        var builds = 0
        val keys = listOf(
            key,
            key.copy(revision = "edited"),
            key.copy(bytes = 101),
            key.copy(modified = 201),
            key.copy(engineVersion = "next"),
            key.copy(chunkVersion = "next"),
            key.copy(manifest = "split-again"),
            key.copy(rulesVersion = 3),
        )
        for (identity in keys) {
            cache.getOrBuild(identity) {
                builds++
                value
            }
        }
        assertEquals(keys.size, builds)
    }

    @Test fun deletingOneBookRemovesAllItsRevisionsFromBothLayersAndKeepsOtherBooks() = runBlocking {
        val root = temporary.newFolder()
        val cache = EpubReadingCache(root)
        val old = key.copy(owner = "book-a", revision = "first")
        val corrected = old.copy(revision = "corrected")
        val other = key.copy(owner = "book-b")
        for (identity in listOf(old, corrected, other)) cache.getOrBuild(identity) { value }
        cache.removeOwner(old.owner)
        assertFalse(File(root, old.fileName).exists())
        assertFalse(File(root, corrected.fileName).exists())
        assertTrue(File(root, other.fileName).exists())
        cache.getOrBuild(other) { error("不能移除其他图书的内存缓存") }
        var builds = 0
        cache.getOrBuild(old) {
            builds++
            value
        }
        assertEquals(1, builds)
        cache.retainOwners(setOf(other.owner))
        assertFalse(File(root, old.fileName).exists())
        cache.getOrBuild(other) { error("孤立清理不能移除仍在库中的书") }
        Unit
    }

    @Test fun deletedBookChunksRemainLeasedUntilTheLastRendererCloses() {
        val cacheRoot = temporary.newFolder()
        val source = temporary.newFile("book.epub")
        val book = EpubChunkBook(cacheRoot, source) {}
        val digest = sha256((source.absolutePath + ":" + source.length() + ":" + source.lastModified()).toByteArray())
        val folder = File(
            File(cacheRoot, EPUB_CHUNK_CACHE_VERSION),
            readingOwnerPrefix(source.parentFile.absolutePath) + digest,
        ).apply { mkdirs() }
        File(folder, "part-0.xhtml").writeText("leased content")
        EpubChunkBook.removeOwner(cacheRoot, source.parentFile.absolutePath)
        assertTrue(folder.isDirectory)
        book.release()
        assertFalse(folder.exists())
    }

    @Test fun corruptDiskRebuildsAndReplacesTheBrokenEntry() = runBlocking {
        val root = temporary.newFolder()
        val events = mutableListOf<String>()
        File(root, key.fileName).writeBytes(byteArrayOf(1, 2, 3))
        val cache = EpubReadingCache(root, event = events::add)
        assertEquals(value, cache.getOrBuild(key) { value })
        assertTrue("invalid" in events)
        assertEquals(value, EpubReadingCodec.decode(key, File(root, key.fileName).readBytes()))
        assertFalse(root.listFiles()!!.any { it.name.endsWith(".tmp") })
    }

    @Test fun structurallyWrongButChecksummedDataIsRebuilt() = runBlocking {
        val root = temporary.newFolder()
        File(root, key.fileName).writeBytes(EpubReadingCodec.encode(key, value.copy(renderOrder = emptyList())))
        val loaded = EpubReadingCache(root).getOrBuild(key, { it.renderOrder.size == 1 }) { value }
        assertEquals(value, loaded)
    }

    @Test fun concurrentRequestsShareOneBuildAndCancellationLeavesNoPartialEntry() = runBlocking {
        val root = temporary.newFolder()
        val cache = EpubReadingCache(root)
        val builds = AtomicInteger()
        coroutineScope {
            List(8) {
                async {
                    cache.getOrBuild(key) {
                        builds.incrementAndGet()
                        delay(20)
                        value
                    }
                }
            }.awaitAll()
        }
        assertEquals(1, builds.get())
        val other = key.copy(revision = "cancelled")
        val entered = CompletableDeferred<Unit>()
        val request = launch {
            cache.getOrBuild(other) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        request.cancelAndJoin()
        assertFalse(File(root, other.fileName).exists())
        assertFalse(root.listFiles()!!.any { it.name.endsWith(".tmp") })
        assertEquals(value, cache.getOrBuild(other) { value })
    }

    @Test fun cacheStorageFailureCannotBlockReadingAndDiskCapacityIsBounded() = runBlocking {
        val fileRoot = temporary.newFile()
        assertEquals(value, EpubReadingCache(fileRoot).getOrBuild(key) { value })
        val root = temporary.newFolder()
        val cache = EpubReadingCache(
            root,
            diskEntries = 2,
            maintenance = { _, _, clean -> clean() },
        )
        repeat(4) { cache.getOrBuild(key.copy(revision = "r$it")) { value } }
        assertEquals(2, root.listFiles()!!.count { it.name.endsWith(".cache") })
        val byteBound = temporary.newFolder()
        EpubReadingCache(byteBound, diskBytes = 1, maintenance = { _, _, clean -> clean() }).getOrBuild(key) { value }
        assertFalse(byteBound.listFiles()!!.any { it.name.endsWith(".cache") })
    }

    @Test fun explicitCleanupWaitsForInFlightBuildAndClearsBothLayersWithoutDeletingForeignFiles() = runBlocking {
        val root = temporary.newFolder()
        val cache = EpubReadingCache(root)
        val entered = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val opening = async {
            cache.getOrBuild(key) {
                entered.complete(Unit)
                release.await()
                value
            }
        }
        entered.await()
        val cleanup = async { cache.clear() }
        release.complete(Unit)
        opening.await()
        cleanup.await()
        val unrelated = File(root, "unrelated.txt").apply { writeText("preserve") }
        assertEquals(0L, cache.diskSize())
        var rebuilt = false
        cache.getOrBuild(key) {
            rebuilt = true
            value
        }
        assertTrue(rebuilt)
        assertTrue(cache.diskSize() > 0)
        cache.clear()
        assertEquals("preserve", unrelated.readText())
    }
}
