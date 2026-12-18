package io.shenread.core.data.localbook

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.common.performance.readerStartupWork
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.database.ShenReadDatabase
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

class TxtOpeningTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase
    private lateinit var reader: ManagedLocalBookRepository
    private lateinit var opening: AutoCloseable

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "txt-opening-${UUID.randomUUID()}").apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getFilesDir() = root
        }
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        opening = readerStartupWork.begin()
        reader = newReader()
    }

    private fun newReader() = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)

    @After fun cleanup() {
        Perf.sink = null
        opening.close()
        database.close()
        root.deleteRecursively()
    }

    @Test fun importAndFreshRepositoryOpensReuseReceiptButChangedTextIsRejected() = runBlocking {
        val source = File(root, "source.txt").apply { writeText("第一章 原文\n" + "本地原文广告。".repeat(20_000)) }
        val id = reader.commit(reader.prepare(Uri.fromFile(source).toString()).token, "UTF-8").bookId
        val events = CopyOnWriteArrayList<Perf.Event>()
        Perf.sink = events::add
        repeat(3) {
            reader = newReader()
            val content = requireNotNull(reader.content(id, 0, 0))
            assertFalse(content.applyReplacements)
            assertTrue(content.text.contains("本地原文广告"))
        }
        assertTrue(events.any { it.name == "publication.verify.hit" })
        assertFalse(events.any { it.name == "publication.verify.sha256" })
        val doc = requireNotNull(database.localDocumentDao().get(id.value))
        val body = File(LocalTextFiles(context).directory(id.value, doc.revision), "content.utf8")
        body.appendText("已被修改")
        assertTrue(runCatching { newReader().content(id, 0, 0) }.isFailure)
    }

    @Test fun cleanupWaitsForFirstPageAndPreservesAPendingImport() = runBlocking {
        val source = File(root, "source.txt").apply { writeText("第一章 正文\n原文") }
        val preview = reader.prepare(Uri.fromFile(source).toString())
        val storage = File(root, "local-books")
        val staging = File(storage, "staging-${preview.token}").apply { setLastModified(1) }
        val orphan = File(storage, "staging-old").apply {
            mkdirs()
            setLastModified(1)
        }
        assertTrue(staging.isDirectory)
        delay(700)
        assertTrue("首屏完成前不能清理", orphan.exists())
        opening.close()
        withTimeout(10_000) { while (orphan.exists()) delay(25) }
        assertTrue("清理不能删除正在导入的文件", staging.isDirectory)
        val id = reader.commit(preview.token, "UTF-8").bookId
        assertTrue(requireNotNull(reader.content(id, 0, 0)).text.contains("原文"))
    }
}
