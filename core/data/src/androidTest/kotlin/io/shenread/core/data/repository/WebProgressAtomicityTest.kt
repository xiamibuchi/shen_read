@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.data.localbook.LocalTextFiles
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.ProgressSyncEntity
import io.shenread.core.model.book.ReadingLocator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.UUID

/** Actual Room rollback and reader-session ownership, including a failed durable response write. */
class WebProgressAtomicityTest {
    @Test fun failedReceiptWriteRollsBackPositionAndKeepsThePhoneSessionUsable() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val root = File(base.cacheDir, "web-progress-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = root
        }
        val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        try {
            val reader = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
            val source = File(root, "source.txt").apply { writeText("第一章 接续\n" + "手机与电脑的阅读正文。".repeat(30)) }
            val id = reader.commit(reader.prepare(Uri.fromFile(source).toString()).token, "UTF-8").bookId
            val content = requireNotNull(reader.content(id, 0, 0))
            val before = ReadingLocator(content.revision, 10, 0, offsetInChapter = 10)
            val proposed = before.copy(offset = 20, offsetInChapter = 20)
            val phone = reader.openPositionSession(id)
            phone.record(before)
            phone.flush()
            var failed = false
            try {
                reader.acceptWebHandoff(id, before, proposed, validate = {}, onCommitted = {
                    database.progressSyncDao().put(
                        ProgressSyncEntity(
                            "web-receipt-test",
                            id.value,
                            "{}",
                            "receipt",
                            "[]",
                            false,
                            0,
                            "[]",
                        ),
                    )
                    error("模拟回执写入失败")
                })
            } catch (_: IllegalStateException) {
                failed = true
            }
            assertTrue(failed)
            assertEquals(before, reader.position(id))
            assertNull(database.progressSyncDao().get("web-receipt-test", id.value))
            val next = before.copy(offset = 11, offsetInChapter = 11)
            phone.record(next)
            phone.flush()
            assertEquals(next, reader.position(id))
        } finally {
            database.close()
            root.deleteRecursively()
        }
    }

    @Test fun successfulReceiptAndPositionCommitTogetherAndFenceTheOldPhoneReader() = runBlocking {
        val base = ApplicationProvider.getApplicationContext<Context>()
        val root = File(base.cacheDir, "web-progress-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getFilesDir() = root
        }
        val database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        try {
            val reader = ManagedLocalBookRepository(context, database, LocalTextFiles(context), Dispatchers.IO)
            val source = File(root, "source.txt").apply { writeText("第一章 接续\n" + "手机与电脑的阅读正文。".repeat(30)) }
            val id = reader.commit(reader.prepare(Uri.fromFile(source).toString()).token, "UTF-8").bookId
            val content = requireNotNull(reader.content(id, 0, 0))
            val before = ReadingLocator(content.revision, 10, 0, offsetInChapter = 10)
            val proposed = before.copy(offset = 20, offsetInChapter = 20)
            val phone = reader.openPositionSession(id)
            phone.record(before)
            phone.flush()
            reader.acceptWebHandoff(id, before, proposed, validate = {}, onCommitted = {
                database.progressSyncDao().put(
                    ProgressSyncEntity(
                        "web-receipt-test",
                        id.value,
                        "{}",
                        "receipt",
                        "[]",
                        false,
                        0,
                        "[]",
                    ),
                )
            })
            assertEquals(proposed, reader.position(id))
            assertEquals("receipt", database.progressSyncDao().get("web-receipt-test", id.value)?.localEvent)
            phone.record(before)
            phone.flush()
            assertEquals(proposed, reader.position(id))
        } finally {
            database.close()
            root.deleteRecursively()
        }
    }
}
