package io.shenread.core.data.localbook

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookChapterEntity
import io.shenread.core.database.entity.BookEntity
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.ChapterContentEntity
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.locatorAt
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

class ManagedTxtTest {
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase
    private lateinit var files: LocalTextFiles
    private lateinit var repository: ManagedLocalBookRepository
    private lateinit var testRoot: File
    private val text = "第一章 开始\r\n<p>字面正文😀</p> &nbsp;\r\n第二章 继续\r\n唯一尾部内容ABC"

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        testRoot = File(base.cacheDir, "txt-test-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getFilesDir(): File = testRoot
        }
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        files = LocalTextFiles(context)
        repository = ManagedLocalBookRepository(context, database, files, Dispatchers.IO)
    }

    @After fun cleanup() {
        database.close()
        testRoot.deleteRecursively()
    }
    private fun input(value: String = text, encoding: String = "UTF-8"): String = Uri.fromFile(
        File(testRoot, "source-${UUID.randomUUID()}.txt").apply {
            writeBytes(value.toByteArray(charset(encoding)))
        },
    ).toString()
    private suspend fun import(value: String = text, encoding: String? = null): BookId {
        val preview = repository.prepare(input(value, encoding ?: "UTF-8"))
        return repository.commit(preview.token, encoding).bookId
    }

    @Test fun importedAssetSurvivesSourceDeletionAndNetworkCacheClear() = runBlocking {
        val uri = input()
        val preview = repository.prepare(uri)
        val id = repository.commit(preview.token, null).bookId
        File(Uri.parse(uri).path!!).delete()
        database.chapterDao().clearContents(id.value)
        val content = repository.content(id, 0, 0)!!
        assertTrue(content.isLocal)
        assertFalse(content.hasImage)
        assertTrue(content.text.contains("<p>字面正文😀</p> &nbsp;"))
        assertFalse(content.text.contains('\r'))
        assertTrue(database.chapterDao().getContent("${id.value}#0") == null)
    }

    @Test fun repeatedImportPreservesIdentityProgressAndBookmarks() = runBlocking {
        val first = import()
        val content = repository.content(first, 0, 0)!!
        val locator = content.locatorAt(8)
        repository.savePosition(first, locator)
        database.bookmarkDao().insert(
            BookmarkEntity(bookUrl = first.value, chapterIndex = 0, chapterTitle = "第一章", charOffset = 8),
        )
        val second = import()
        assertEquals(first, second)
        assertEquals(locator, repository.position(first))
        assertEquals(1, database.bookmarkDao().getByBook(first.value).size)
        assertEquals(1, database.bookDao().observeAll().first().size)
    }

    @Test fun gbkManualChoiceIsRememberedAndInvalidSwitchKeepsPublishedVersion() = runBlocking {
        val id = import("第一章 开始\n中文正文\n第二章 继续\n尾部", "GBK")
        val before = database.localDocumentDao().get(id.value)!!
        val preview = repository.prepareEncoding(id)
        assertEquals("GBK", preview.charsetOverride)
        assertTrue(repository.preview(preview.token, "UTF-8").text.isEmpty())
        assertTrue(runCatching { repository.commit(preview.token, "UTF-8") }.isFailure)
        assertEquals(before, database.localDocumentDao().get(id.value))
        assertTrue(repository.content(id, 0, 0)!!.text.contains("中文正文"))
    }

    @Test fun transactionFailureLeavesNoHalfVisibleBookAndCanRetry() = runBlocking {
        val preview = repository.prepare(input())
        database.openHelper.writableDatabase.execSQL(
            "CREATE TRIGGER fail_txt BEFORE INSERT ON local_documents BEGIN SELECT RAISE(ABORT, 'test rollback'); END",
        )
        assertTrue(runCatching { repository.commit(preview.token, null) }.isFailure)
        assertTrue(database.bookDao().observeAll().first().isEmpty())
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER fail_txt")
        val result = repository.commit(preview.token, null)
        assertNotNull(repository.content(result.bookId, 0, 0))
    }

    @Test fun reindexPreservesGlobalLocationEvenWhenChapterNumbersChange() = runBlocking {
        val id = import()
        val content = repository.content(id, 1, 0)!!
        val anchor = content.locatorAt(8)
        repository.rebuildToc(id, "WHOLE")
        val resolved = repository.resolve(id, anchor)!!
        assertEquals(anchor.revision, resolved.revision)
        assertEquals(anchor.offset, resolved.offset)
        assertEquals(0, resolved.chapterIndex)
        assertEquals(1, database.chapterDao().getChapters(id.value).size)
    }

    @Test fun backupRoundTripIncludesRebuiltTocAnnotationsAndPosition() = runBlocking {
        val id = import()
        repository.rebuildToc(id, "WHOLE")
        val anchor = repository.content(id, 0, 0)!!.locatorAt(10)
        repository.savePosition(id, anchor)
        database.bookmarkDao().insert(
            BookmarkEntity(
                bookUrl = id.value,
                chapterIndex = 0,
                chapterTitle = "全文",
                charOffset = 10,
                locatorJson = files.gson.toJson(anchor),
            ),
        )
        val archive = File(testRoot, "book.shenreadtxt")
        repository.export(id, Uri.fromFile(archive).toString())
        database.bookDao().deleteByUrl(id.value)
        val preview = repository.prepare(Uri.fromFile(archive).toString())
        assertTrue(preview.isBackup)
        val restored = repository.commit(preview.token, null).bookId
        assertEquals(id, restored)
        assertEquals(1, database.chapterDao().getChapters(id.value).size)
        assertEquals("全文", repository.content(id, 0, 0)!!.chapter.title)
        assertEquals(anchor, repository.position(id))
        assertEquals(1, database.bookmarkDao().getByBook(id.value).size)
    }

    @Test fun legacyHugeSqliteChapterMigratesWithoutCursorWindowOverflow() = runBlocking {
        val id = "legacy-book"
        database.bookDao().upsert(BookEntity(id, "旧书", "", "loc_book", null, null, 0, 1, null, null, 0))
        database.chapterDao().upsertChapters(listOf(BookChapterEntity(id, 0, "全文")))
        val oldText = "<p>字面文本</p>\r\n" + "正文😀".repeat(400000)
        database.chapterDao().upsertContent(ChapterContentEntity("$id#0", id, 0, oldText, 0))
        database.bookmarkDao().insert(
            BookmarkEntity(bookUrl = id, chapterIndex = 0, chapterTitle = "全文", charOffset = 15),
        )
        val content = repository.content(BookId(id), 0, 0)!!
        assertTrue(content.text.startsWith("<p>字面文本</p>\r\n"))
        assertTrue(content.originalText.length <= TxtFileCodec.MAX_WINDOW)
        assertNotNull(database.localDocumentDao().get(id))
        assertNull(database.chapterDao().getContent("$id#0"))
        assertNotNull(database.bookmarkDao().getByBook(id).single().locatorJson)
        assertTrue(runCatching { repository.prepareEncoding(BookId(id)) }.isFailure)
    }

    @Test fun concurrentIdenticalImportsPublishOneBook() = runBlocking {
        val first = repository.prepare(input())
        val second = repository.prepare(input())
        val results = coroutineScope {
            val a = async { repository.commit(first.token, null).bookId }
            val b = async { repository.commit(second.token, null).bookId }
            listOf(a.await(), b.await())
        }
        assertEquals(results[0], results[1])
        assertEquals(1, database.bookDao().observeAll().first().size)
    }

    @Test fun cancelDuringCopyLeavesNoBookOrStagingDirectory() = runBlocking {
        assertTrue(
            runCatching {
                repository.prepare(input()) { throw CancellationException("cancel") }
            }.exceptionOrNull() is CancellationException,
        )
        assertTrue(database.bookDao().observeAll().first().isEmpty())
        assertTrue(files.root.listFiles().orEmpty().none { it.name.startsWith("staging-") })
    }

    @Test fun replacingOriginalKeepsBookIdAndResolvesUniqueTextByContext() = runBlocking {
        val id = import()
        val old = repository.content(id, 1, 0)!!
        val anchor = old.locatorAt(8)
        val replacement = repository.prepareReplacement(id, input("更新说明\r\n" + text))
        val result = repository.commit(replacement.token, null)
        assertEquals(id, result.bookId)
        val resolved = repository.resolve(id, anchor)!!
        assertEquals(anchor.offset + "更新说明\n".length, resolved.offset)
        assertNotEquals(anchor.revision, resolved.revision)
    }

    @Test fun completedBookBoundaryRestoresBeforeAndAfterOriginalReplacement() = runBlocking {
        val id = import()
        val last = repository.content(id, 1, Long.MAX_VALUE)!!
        val completed = last.locatorAt(last.text.length)
        repository.savePosition(id, completed)
        assertEquals(completed.offset, repository.resolve(id, repository.position(id)!!)!!.offset)
        assertNull(repository.resolve(id, completed.copy(offset = completed.offset + 1)))
        val prefix = "更新说明\n"
        val replacement = repository.prepareReplacement(id, input(prefix + text))
        repository.commit(replacement.token, null)
        val restored = repository.resolve(id, completed)!!
        assertEquals(completed.offset + prefix.length, restored.offset)
        assertEquals(last.chapterLength, restored.offsetInChapter)
    }

    @Test fun changingRawEncodingWithoutChangingCanonicalTextKeepsCorrectOriginalAndBackup() = runBlocking {
        val id = import()
        val before = database.localDocumentDao().get(id.value)!!
        val stale = repository.prepareEncoding(id)
        val replacement = repository.prepareReplacement(id, input(text.replace("\r\n", "\n"), "UTF-16LE"))
        repository.commit(replacement.token, "UTF-16LE")
        val after = database.localDocumentDao().get(id.value)!!
        assertEquals(before.revision, after.revision)
        assertNotEquals(before.rawHash, after.rawHash)
        assertTrue(runCatching { repository.commit(stale.token, "UTF-8") }.isFailure)
        val preview = repository.prepareEncoding(id)
        assertEquals("UTF-16LE", preview.charsetOverride)
        assertTrue(preview.text.contains("字面正文😀"))
        val archive = File(testRoot, "reencoded.shenreadtxt")
        repository.export(id, Uri.fromFile(archive).toString())
        database.bookDao().deleteByUrl(id.value)
        val backup = repository.prepare(Uri.fromFile(archive).toString())
        val restored = repository.commit(backup.token, null).bookId
        assertEquals("UTF-16LE", repository.prepareEncoding(restored).charsetOverride)
        assertTrue(repository.content(restored, 0, 0)!!.text.contains("字面正文😀"))
    }

    @Test fun oneTwentyAndHundredMiBImportsKeepWindowsBounded() = runBlocking {
        for (size in listOf(1, 20, 100)) {
            val source = File(testRoot, "large-$size.txt")
            val part = "正文😀没有标题和换行".repeat(128).toByteArray()
            source.outputStream().buffered().use { output ->
                repeat((size * 1024 * 1024 / part.size) + 1) { output.write(part) }
            }
            val start = android.os.SystemClock.elapsedRealtime()
            val preview = repository.prepare(Uri.fromFile(source).toString())
            val id = repository.commit(preview.token, null).bookId
            val first = repository.content(id, 0, 0)!!
            val last = repository.content(id, 0, Long.MAX_VALUE)!!
            assertEquals(1, database.chapterDao().getChapters(id.value).size)
            assertTrue(first.text.length <= TxtFileCodec.MAX_WINDOW)
            assertTrue(last.text.length <= TxtFileCodec.MAX_WINDOW)
            assertEquals(last.chapterLength, last.windowOffset + last.originalText.length)
            assertFalse(Character.isHighSurrogate(last.text.last()))
            android.util.Log.i(
                "TxtBenchmark",
                "$size MiB: ${android.os.SystemClock.elapsedRealtime() - start} ms, last window ${last.text.length} UTF-16",
            )
        }
    }

    @Test fun cachedIndexDoesNotHideCorruptionOrDirectoryRebuild() = runBlocking {
        val id = import()
        val doc = database.localDocumentDao().get(id.value)!!
        val first = files.manifest(id.value, doc.revision, doc.indexName)
        assertSame(first, files.manifest(id.value, doc.revision, doc.indexName))
        repository.rebuildToc(id, "WHOLE")
        val rebuilt = database.localDocumentDao().get(id.value)!!
        val next = files.manifest(id.value, rebuilt.revision, rebuilt.indexName)
        assertEquals(doc.revision, rebuilt.revision)
        assertEquals(1, next.chapters.size)
        assertNotSame(first, next)
        val body = File(files.directory(id.value, doc.revision), "content.utf8")
        java.io.RandomAccessFile(body, "rw").use { it.write('X'.code) }
        body.setLastModified(body.lastModified() + 2000)
        assertTrue(runCatching { files.manifest(id.value, rebuilt.revision, rebuilt.indexName) }.isFailure)
    }

    @Test fun mergedProgressRetainsEachBookAndExplicitSaveWins() = runBlocking {
        val a = import("第一本正文😀")
        val b = import("第二本正文😀")
        val ac = repository.content(a, 0, 0)!!
        val bc = repository.content(b, 0, 0)!!
        repeat(100) { repository.recordPosition(a, ac.locatorAt(it % 4)) }
        repository.recordPosition(b, bc.locatorAt(2))
        repository.savePosition(a, ac.locatorAt(5))
        kotlinx.coroutines.delay(400)
        assertEquals(5L, repository.position(a)!!.offset)
        assertEquals(2L, repository.position(b)!!.offset)
    }

    @Test fun fractionalJumpAndBatchResolutionKeepCanonicalPositions() = runBlocking {
        val id = import()
        val length = repository.length(id)!!
        val middle = repository.locateFraction(id, 0.5)!!
        assertEquals(((length - 1) * 0.5).toLong(), middle.offset)
        assertEquals(length - 1, repository.locateFraction(id, 1.0)!!.offset)
        val anchors = listOf(repository.content(id, 0, 0)!!.locatorAt(10), middle)
        assertEquals(anchors.map { repository.resolve(id, it) }, repository.resolveAll(id, anchors))
    }

    @Test fun completeGraphemeWindowsJoinWithoutGapsAndPreviousWindowIsStable() = runBlocking {
        val text = "A".repeat(65535) + "👩‍👩‍👧‍👦e\u0301" + "B".repeat(180000)
        val id = import(text)
        val result = StringBuilder()
        var offset = 0L
        var firstEnd = 0L
        while (offset < text.length) {
            val part = repository.content(id, 0, offset)!!
            assertEquals(offset, part.windowOffset)
            assertTrue(part.originalText.isNotEmpty())
            result.append(part.originalText)
            offset += part.originalText.length
            if (firstEnd == 0L) firstEnd = offset
        }
        assertEquals(text, result.toString())
        assertEquals(0L, repository.content(id, 0, firstEnd - 1)!!.windowOffset)
    }

    @Test fun batchMigrationShiftsUniqueAnchorsAndPreservesAmbiguity() = runBlocking {
        val text = "开头唯一A\n中间唯一B\n重复词\n重复词\n尾部"
        val id = import(text)
        val content = repository.content(id, 0, 0)!!
        val a = content.locatorAt(2)
        val b = content.locatorAt(10)
        val ambiguous = a.copy(quote = "重复词", before = "", after = "")
        val preview = repository.prepareReplacement(id, input("新增前言\n" + text))
        repository.commit(preview.token, "UTF-8")
        val resolved = repository.resolveAll(id, listOf(a, b, ambiguous))
        assertEquals(a.offset + 5, resolved[0]!!.offset)
        assertEquals(b.offset + 5, resolved[1]!!.offset)
        assertNull(resolved[2])
    }
}
