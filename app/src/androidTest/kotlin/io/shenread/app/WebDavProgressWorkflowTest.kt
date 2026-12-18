@file:Suppress("MagicNumber")

package io.shenread.app

import android.app.Application
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.ProgressSyncRepository
import io.shenread.core.model.book.*
import io.shenread.sync.work.ProgressSyncRuntime
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.io.IOException

@EntryPoint
@InstallIn(SingletonComponent::class)
interface WebDavProgressDependencies {
    fun sync(): ProgressSyncRepository
    fun runtime(): ProgressSyncRuntime
}

/** Invoked in stages on two separate emulators; each stage uses a new process and the real durable DB. */
@HiltAndroidTest
@SpecialDeviceTest
class WebDavProgressWorkflowTest {
    @get:Rule val hilt = HiltAndroidRule(this)

    // A staged entry point preserves state across separate device processes.
    @Suppress("LongMethod", "CyclomaticComplexMethod")
    @Test
    fun twoDeviceStage() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("syncStage")
        assumeNotNull(stage)
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, BookExportWorkflowDependencies::class.java)
        val syncDeps = EntryPointAccessors.fromApplication(context, WebDavProgressDependencies::class.java)
        val sync = syncDeps.sync()
        if (stage == "cloudReady") {
            val settings = sync.loadSettings()
            assertEquals(args.getString("syncProvider"), settings.provider.name)
            assertTrue("需要先在应用内连接真实云盘账号", settings.connected)
            assertTrue(settings.accountFingerprint.isNotBlank())
            InstrumentationRegistry.getInstrumentation().sendStatus(
                0,
                android.os.Bundle().apply {
                    putString("cloud_space", settings.accountFingerprint)
                    putString("cloud_provider", settings.provider.name)
                },
            )
            return@runBlocking
        }
        val marker = File(context.noBackupFilesDir, "webdav-test-book")
        if (stage == "init") {
            val file = File(context.cacheDir, "双设备同步验收.txt").apply {
                writeText("第一章 同步验收\n" + "离线进度不能丢失，回看位置也应保留。".repeat(100))
            }
            val preview = deps.publications().prepare(Uri.fromFile(file).toString())
            val id = try {
                deps.publications().commit(preview, null).bookId
            } finally {
                deps.publications().discard(preview)
                file.delete()
            }
            marker.writeText(id.value)
            val content = requireNotNull(deps.chapters().getContent(id, 0))
            deps.positions().savePosition(id, ReadingLocator(content.revision, 0, 0, chapterTitle = "同步验收"))
            val provider = args.getString("syncProvider")
            if (provider != null) {
                val settings = sync.loadSettings()
                require(settings.provider.name == provider && settings.connected) { "请先连接指定真实云盘账号" }
                sync.configure(
                    settings.copy(deviceName = requireNotNull(args.getString("syncDevice")), enabled = true),
                    null,
                )
            } else {
                sync.configure(
                    ProgressSyncSettings(
                        endpoint = requireNotNull(args.getString("syncEndpoint")),
                        username = "test",
                        deviceName = requireNotNull(args.getString("syncDevice")),
                        enabled = true,
                        allowLocalHttp = true,
                    ),
                    "test",
                )
            }
            sync.synchronize()
            assertFalse(sync.observeBook(id).first()!!.pendingUpload)
            return@runBlocking
        }
        val id = BookId(marker.readText())
        sync.loadSettings()
        suspend fun snapshot() = requireNotNull(sync.observeBook(id).first())
        suspend fun move(offset: Long) {
            val previous = requireNotNull(deps.positions().position(id))
            val session = deps.positions().openPositionSession(id)
            session.recordLocal(previous)
            session.record(previous.copy(offset = offset, offsetInChapter = offset))
            session.flush()
            assertTrue(snapshot().pendingUpload)
        }
        suspend fun select(offset: Long) {
            val book = snapshot()
            val selected = book.choices.first { it.locator.offset == offset }
            val obsolete = deps.positions().openPositionSession(id)
            sync.choose(id, selected.id, book.choices.map { it.id }.toSet())
            obsolete.record(selected.locator.copy(offset = 1500))
            obsolete.flush()
            assertEquals(offset, deps.positions().position(id)!!.offset)
        }
        when (stage) {
            "queue" -> move(args.getString("syncOffset")!!.toLong())

            "baseline" -> {
                sync.synchronize()
                if (snapshot().needsChoice) select(0)
                sync.synchronize()
                assertFalse(snapshot().conflict)
            }

            "offline" -> {
                val offset = args.getString("syncOffset")!!.toLong()
                move(offset)
                assertThrows(IOException::class.java) { runBlocking { sync.synchronize() } }
                assertEquals(offset, deps.positions().position(id)!!.offset)
                assertTrue(snapshot().pendingUpload)
            }

            "retry" -> {
                assertTrue(snapshot().pendingUpload)
                val before = deps.positions().position(id)
                sync.synchronize()
                sync.synchronize() // Repeated requests must not create another version.
                assertFalse(snapshot().pendingUpload)
                assertEquals(before, deps.positions().position(id)) // Pulling never jumps.
            }

            "conflict" -> {
                sync.synchronize()
                val book = snapshot()
                assertTrue(book.conflict)
                assertEquals(setOf(10L, 900L), book.choices.map { it.locator.offset }.toSet())
                val obsoleteHeads = book.choices.map { it.id }.toSet()
                select(10) // Explicitly prefer the earlier reading position.
                assertTrue(snapshot().pendingUpload)
                assertTrue(snapshot().history.any { it.locator.offset == 900L })
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { sync.choose(id, book.choices.first().id, obsoleteHeads) }
                }
                sync.synchronize()
                assertFalse(snapshot().conflict)
            }

            "adopt" -> {
                val before = deps.positions().position(id)
                sync.synchronize()
                assertEquals(before, deps.positions().position(id))
                assertFalse(snapshot().conflict)
                select(args.getString("syncOffset", "10").toLong())
                assertFalse(snapshot().pendingUpload) // Adopting a descendant does not echo an event.
            }

            "lostAck" -> {
                move(55)
                assertThrows(IOException::class.java) { runBlocking { sync.synchronize() } }
                assertTrue(snapshot().pendingUpload)
            }

            "refusal" -> {
                move(args.getString("syncOffset", "66").toLong())
                assertThrows(IOException::class.java) { runBlocking { sync.synchronize() } }
                assertTrue(snapshot().pendingUpload)
            }

            "rejectRetry" -> {
                assertTrue(snapshot().pendingUpload)
                assertThrows(IOException::class.java) { runBlocking { sync.synchronize() } }
                assertTrue(snapshot().pendingUpload)
            }

            "stale" -> {
                val before = snapshot()
                val session = deps.positions().openPositionSession(id)
                session.recordLocal(requireNotNull(deps.positions().position(id)))
                session.record(requireNotNull(deps.positions().position(id)).copy(offset = 70, offsetInChapter = 70))
                assertThrows(IllegalArgumentException::class.java) {
                    runBlocking { sync.choose(id, before.choices.first().id, before.choices.map { it.id }.toSet()) }
                }
                assertEquals(70L, deps.positions().position(id)!!.offset)
                assertTrue(snapshot().pendingUpload)
                sync.synchronize()
            }

            "atomic" -> {
                val database = deps.database()
                val before = requireNotNull(database.localDocumentDao().position(id.value))
                val space = database.openHelper.readableDatabase
                    .query("SELECT space FROM progress_sync WHERE bookId=?", arrayOf(id.value))
                    .use {
                        check(it.moveToFirst())
                        it.getString(0)
                    }
                val outbox = requireNotNull(database.progressSyncDao().get(space, id.value))
                val session = deps.positions().openPositionSession(id)
                database.openHelper.writableDatabase.execSQL(
                    "CREATE TRIGGER sync_test_abort BEFORE INSERT ON progress_sync BEGIN SELECT RAISE(ABORT, 'sync test abort'); END",
                )
                try {
                    val locator = requireNotNull(deps.positions().position(id))
                    session.recordLocal(locator)
                    session.record(locator.copy(offset = 71, offsetInChapter = 71))
                    assertThrows(SQLiteException::class.java) { runBlocking { session.flush() } }
                    assertEquals(before, database.localDocumentDao().position(id.value))
                    assertEquals(outbox, database.progressSyncDao().get(outbox.space, id.value))
                } finally {
                    database.openHelper.writableDatabase.execSQL("DROP TRIGGER sync_test_abort")
                }
                assertEquals(70L, JSONObject(before.locatorJson).getLong("offset"))
                session.flush()
                assertEquals(71L, deps.positions().position(id)!!.offset)
                assertTrue(snapshot().pendingUpload)
                sync.synchronize()
            }

            "automatic" -> {
                assertTrue(snapshot().pendingUpload)
                initializeTestWorkManager(context)
                syncDeps.runtime().start(context.applicationContext as Application)
                withTimeout(100_000) {
                    while (snapshot().pendingUpload) delay(500)
                }
                assertEquals(55L, deps.positions().position(id)!!.offset)
            }

            "history" -> {
                sync.synchronize()
                val book = snapshot()
                val earlier = book.history.first { it.locator.offset == 900L }
                sync.choose(id, earlier.id, book.choices.map { it.id }.toSet())
                assertEquals(900L, deps.positions().position(id)!!.offset)
                assertTrue(snapshot().pendingUpload)
                sync.synchronize()
                assertFalse(snapshot().conflict)
            }

            "pause" -> sync.configure(sync.loadSettings().copy(enabled = false), null)

            else -> error("Unknown syncStage: $stage")
        }
    }
}
