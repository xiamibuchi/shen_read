@file:Suppress("MagicNumber")

package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.sync.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.CloudOAuthClients
import io.shenread.core.model.book.ProgressSyncSettings
import io.shenread.core.model.source.SourceBackupRestoreMode
import kotlinx.coroutines.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Assume.assumeNotNull
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

class SourceBackupRepositoryTest {
    private lateinit var root: File
    private lateinit var context: Context
    private lateinit var database: ShenReadDatabase
    private lateinit var sources: RoomBookSourceRepository
    private lateinit var remote: SourceBackupRemote
    private lateinit var accounts: ProgressAccountStore
    private lateinit var backups: LocalSourceBackupRepository

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "source-backup-test-" + UUID.randomUUID()).apply { mkdirs() }
        context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        }
        database = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        sources = RoomBookSourceRepository(database.bookSourceDao(), Dispatchers.IO)
        val http = CloudHttp()
        val vault = CloudAccountVault(context)
        accounts = ProgressAccountStore(WebDavAccountStore(context), vault, CloudOAuthClients("", ""))
        remote = SourceBackupRemote(
            accounts,
            CloudStorageTransport(
                CloudTokens(context, vault, http),
                OneDriveProgressApi(http),
                GoogleDriveProgressApi(http),
                DropboxProgressApi(http),
            ),
            http,
        )
        backups = repository(sources)
    }

    @After fun cleanup() {
        database.close()
        root.deleteRecursively()
    }
    private fun repository(value: BookSourceRepository) =
        LocalSourceBackupRepository(context, value, database, remote, Dispatchers.IO)
    private fun json(name: String, enabled: Boolean = false, url: String = "https://a.invalid") =
        """{"bookSourceUrl":"$url","bookSourceName":"$name","enabled":$enabled,
            "bookSourceGroup":"保留分组","unmodelled":{"a":7},"ruleContent":{"content":"@js:throw 1"}}"""

    @Test fun mergeAndConfirmedOverwriteRestoreRulesGroupsAndEnabledWithoutDeletingOtherSources() = runBlocking {
        sources.import("[${json("归档源")},${json("归档源B", url = "https://b.invalid")}]")
        val file = backups.create()
        sources.replace("https://a.invalid", json("本机规则", true))
        sources.setEnabled("https://a.invalid", true)
        sources.delete("https://b.invalid")
        sources.import(json("仅本机", url = "https://local.invalid"))
        val preview = backups.prepareLocal(file.id)
        assertEquals(1, preview.added)
        assertEquals(1, preview.changed)
        val merged = backups.restore(preview.id, SourceBackupRestoreMode.KEEP_EXISTING)
        assertEquals(1, merged.added)
        assertEquals(0, merged.updated)
        assertEquals("本机规则", sources.getSource("https://a.invalid")!!.name)
        assertNotNull(sources.getSource("https://local.invalid"))
        val overwrite = backups.prepareLocal(file.id)
        val restored = backups.restore(overwrite.id, SourceBackupRestoreMode.UPDATE_MATCHING)
        assertEquals(1, restored.updated)
        val source = sources.getSource("https://a.invalid")!!
        assertEquals("归档源", source.name)
        assertFalse(source.enabled)
        assertTrue(source.rawJson!!.contains("unmodelled"))
        val safety = backups.prepareLocal(restored.safetyId!!)
        backups.restore(safety.id, SourceBackupRestoreMode.UPDATE_MATCHING)
        assertEquals("本机规则", sources.getSource("https://a.invalid")!!.name)
        assertTrue(sources.getSource("https://a.invalid")!!.enabled)
    }

    @Test fun aChangedLocalSourceInvalidatesThePreviewWithoutOverwritingIt() = runBlocking {
        sources.import(json("归档源"))
        val file = backups.create()
        val preview = backups.prepareLocal(file.id)
        sources.setGroup(setOf("https://a.invalid"), "新分组")
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { backups.restore(preview.id, SourceBackupRestoreMode.UPDATE_MATCHING) }
        }
        assertTrue(sources.exportAll().contains("新分组"))
    }

    @Test fun sqliteFailureRollsBackAllSourcesAndKeepsTheSafetyCopyAndPreviewForRetry() = runBlocking {
        sources.import("[${json("原A")},${json("原B", url = "https://b.invalid")}]")
        val file = backups.create()
        sources.replace("https://a.invalid", json("本机A"))
        sources.replace("https://b.invalid", json("本机B", url = "https://b.invalid"))
        val preview = backups.prepareLocal(file.id)
        database.openHelper.writableDatabase.execSQL(
            """CREATE TRIGGER backup_failure BEFORE INSERT ON book_sources
            WHEN NEW.source_url = 'https://b.invalid' BEGIN SELECT RAISE(ABORT, 'fixture rollback'); END""",
        )
        assertThrows(SQLiteException::class.java) {
            runBlocking { backups.restore(preview.id, SourceBackupRestoreMode.UPDATE_MATCHING) }
        }
        assertEquals("本机A", sources.getSource("https://a.invalid")!!.name)
        assertEquals("本机B", sources.getSource("https://b.invalid")!!.name)
        assertTrue(backups.history().any { it.safety })
        database.openHelper.writableDatabase.execSQL("DROP TRIGGER backup_failure")
        backups.restore(preview.id, SourceBackupRestoreMode.UPDATE_MATCHING)
        assertEquals("原A", sources.getSource("https://a.invalid")!!.name)
    }

    @Test fun cancellationAfterImportRollsBackAndLeavesTheSafetyCopy() = runBlocking {
        sources.import(json("原规则"))
        val file = backups.create()
        sources.replace("https://a.invalid", json("本机规则"))
        val cancelling = object : BookSourceRepository by sources {
            override suspend fun setEnabled(sourceUrl: String, enabled: Boolean): Unit =
                throw CancellationException("fixture")
        }
        val tested = repository(cancelling)
        val preview = tested.prepareLocal(file.id)
        assertThrows(CancellationException::class.java) {
            runBlocking { tested.restore(preview.id, SourceBackupRestoreMode.UPDATE_MATCHING) }
        }
        assertEquals("本机规则", sources.getSource("https://a.invalid")!!.name)
        assertTrue(backups.history().any { it.safety })
    }

    @Test fun exportedSnapshotIsIndependentAndDoesNotContainRuntimeSessionStorage() = runBlocking {
        sources.import(json("归档源"))
        context.getSharedPreferences(
            "source_sessions",
            Context.MODE_PRIVATE,
        ).edit().putString("variables:https://a.invalid", "runtime-login-secret").commit()
        val file = backups.create()
        val output = File(root, "backup.lgsb")
        backups.export(file.id, Uri.fromFile(output).toString())
        val text = output.readText()
        assertFalse(text.contains("runtime-login-secret"))
        assertEquals(file.id, SourceBackupFormat.decode(text).id)
        assertEquals(0, database.bookDao().getAllForProgressSync().size)
        context.getSharedPreferences(
            "source_sessions",
            Context.MODE_PRIVATE,
        ).edit().remove("variables:https://a.invalid").commit()
        Unit
    }

    @Test fun safetyFileFailurePreventsAnyDatabaseChanges() = runBlocking {
        sources.import(json("原规则"))
        val file = backups.create()
        sources.replace("https://a.invalid", json("本机规则"))
        val preview = backups.prepareLocal(file.id)
        val folder = File(context.noBackupFilesDir, "source-backups")
        val moved = File(context.noBackupFilesDir, "source-backups-saved")
        assertTrue(folder.renameTo(moved))
        folder.writeText("block directory")
        try {
            assertThrows(java.io.IOException::class.java) {
                runBlocking { backups.restore(preview.id, SourceBackupRestoreMode.UPDATE_MATCHING) }
            }
            assertEquals("本机规则", sources.getSource("https://a.invalid")!!.name)
        } finally {
            folder.delete()
            assertTrue(moved.renameTo(folder))
        }
    }

    @Test fun webDavTwoDeviceStage() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val stage = args.getString("sourceStage")
        assumeNotNull(stage)
        accounts.save(
            ProgressSyncSettings(
                endpoint = requireNotNull(args.getString("sourceEndpoint")),
                username = "test",
                deviceName = "Source test",
                enabled = false,
                allowLocalHttp = true,
            ),
            "test",
        )
        assertFalse(accounts.load().settings.enabled) // Source backups work with reading sync paused.
        val destination = backups.destination()
        if (stage == "upload") {
            sources.import("[${json("跨设备规则A")},${json("跨设备规则B", url = "https://b.invalid")}]")
            val file = backups.create()
            backups.upload(file.id, destination.space)
            backups.upload(file.id, destination.space)
            assertEquals(1, backups.listRemote(destination.space).count { it.name.contains(file.id) })
            InstrumentationRegistry.getInstrumentation().sendStatus(
                0,
                android.os.Bundle().apply {
                    putString("source_archive_id", file.id)
                },
            )
        } else {
            require(stage == "restore")
            sources.import(json("本机规则A", true))
            sources.import(json("仅本机源", url = "https://local.invalid"))
            val remoteFile = backups.listRemote(destination.space).single {
                it.name.contains(requireNotNull(args.getString("sourceArchiveId")))
            }
            val preview = backups.prepareRemote(remoteFile)
            assertEquals(1, preview.added)
            assertEquals(1, preview.changed)
            backups.restore(preview.id, SourceBackupRestoreMode.KEEP_EXISTING)
            assertEquals("本机规则A", sources.getSource("https://a.invalid")!!.name)
            assertEquals("跨设备规则B", sources.getSource("https://b.invalid")!!.name)
            val overwrite = backups.prepareRemote(remoteFile)
            backups.restore(overwrite.id, SourceBackupRestoreMode.UPDATE_MATCHING)
            assertEquals("跨设备规则A", sources.getSource("https://a.invalid")!!.name)
            assertFalse(sources.getSource("https://a.invalid")!!.enabled)
            assertNotNull(sources.getSource("https://local.invalid"))
            assertTrue(backups.history().any { it.safety })
            assertEquals(0, database.bookDao().getAllForProgressSync().size)
        }
    }
}
