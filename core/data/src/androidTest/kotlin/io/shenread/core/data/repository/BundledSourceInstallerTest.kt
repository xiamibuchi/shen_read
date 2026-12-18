package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.content.res.AssetManager
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.database.ShenReadDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.util.UUID

class BundledSourceInstallerTest {
    private lateinit var root: File
    private lateinit var database: ShenReadDatabase
    private lateinit var sources: RoomBookSourceRepository
    private lateinit var installer: BundledSourceInstaller

    @Before fun setup() {
        val base = ApplicationProvider.getApplicationContext<Context>()
        root = File(base.cacheDir, "bundled-sources-test-${UUID.randomUUID()}").apply { mkdirs() }
        val context = object : ContextWrapper(base) {
            override fun getNoBackupFilesDir() = root
            override fun getAssets(): AssetManager = InstrumentationRegistry.getInstrumentation().context.assets
        }
        database = Room.inMemoryDatabaseBuilder(base, ShenReadDatabase::class.java).build()
        sources = RoomBookSourceRepository(database.bookSourceDao(), Dispatchers.IO)
        installer = BundledSourceInstaller(
            context,
            database,
            SourceImportManager(database, sources, Dispatchers.IO),
            Dispatchers.IO,
        )
    }

    @After fun cleanup() {
        database.close()
        root.deleteRecursively()
    }

    @Test fun firstLaunchImportsThePackagedCollection() = runBlocking {
        installer.installIfPresent()
        assertEquals(2, sources.count())
        assertTrue(File(root, "bundled-sources/installed").exists())
    }

    @Test fun existingRulesGroupsAndDisabledStateAreNotOverwritten() = runBlocking {
        sources.import(
            """{"bookSourceUrl":"https://bundled-a.invalid","bookSourceName":"本机修改",
                "bookSourceGroup":"我的分组","enabled":false,"ruleContent":{"content":"本机规则"}}""",
        )
        val before = database.bookSourceDao().getByUrl("https://bundled-a.invalid")
        installer.installIfPresent()
        assertEquals(2, sources.count())
        assertEquals(before, database.bookSourceDao().getByUrl("https://bundled-a.invalid"))
    }

    @Test fun restartingDoesNotRestoreDeletedBundledSources() = runBlocking {
        installer.installIfPresent()
        sources.delete("https://bundled-a.invalid")
        installer.installIfPresent()
        assertEquals(1, sources.count())
        assertEquals(null, sources.getSource("https://bundled-a.invalid"))
    }

    @Test fun invalidCollectionDoesNotPartiallyImportOrMarkSuccess() = runBlocking {
        val result = runCatching {
            installer.install(
                """[{"bookSourceUrl":"https://valid.invalid","bookSourceName":"有效"},
                    {"bookSourceUrl":"https://invalid.invalid"}]""",
            )
        }
        assertTrue(result.isFailure)
        assertEquals(0, sources.count())
        assertFalse(File(root, "bundled-sources/installed").exists())
        installer.installIfPresent()
        assertEquals(2, sources.count())
    }
}
