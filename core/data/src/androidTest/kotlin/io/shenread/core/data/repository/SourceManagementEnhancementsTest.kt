package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.database.ShenReadDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceManagementEnhancementsTest {
    private val db = Room.inMemoryDatabaseBuilder(
        ApplicationProvider.getApplicationContext(),
        ShenReadDatabase::class.java,
    ).build()
    private val repository = RoomBookSourceRepository(db.bookSourceDao(), Dispatchers.IO)

    @After fun close() = db.close()

    @Test fun groupEditsPreserveOtherGroupsAndUnknownRules() = runBlocking {
        repository.import(
            """[
            {"bookSourceUrl":"a","bookSourceName":"A","bookSourceGroup":"收藏,小说","unknown":"keep"},
            {"bookSourceUrl":"b","bookSourceName":"B","bookSourceGroup":"收藏夹"}
        ]""",
        )
        repository.changeGroups(setOf("a"), "收藏,常用", false)
        assertEquals("收藏,小说,常用", repository.getSource("a")!!.group)
        repository.changeGroups(setOf("a"), "小说", true)
        repository.renameGroup("收藏", "精选")
        assertEquals("精选,常用", repository.getSource("a")!!.group)
        assertEquals("收藏夹", repository.getSource("b")!!.group)
        repository.renameGroup("精选", "")
        assertEquals("常用", repository.getSource("a")!!.group)
        assertTrue(repository.exportAll().contains("keep"))
    }

    @Test fun newSourceNeverOverwritesAndDiscoveryDoesNotDisableSearch() = runBlocking {
        repository.create("""{"bookSourceUrl":"a","bookSourceName":"A"}""")
        repository.create("""{"bookSourceUrl":"b","bookSourceName":"B"}""")
        assertTrue(
            runCatching {
                repository.create("""{"bookSourceUrl":"a","bookSourceName":"覆盖"}""")
            }.isFailure,
        )
        assertEquals("A", repository.getSource("a")!!.name)
        repository.setExploreEnabled(setOf("a"), false)
        assertFalse(repository.getSource("a")!!.enabledExplore)
        assertTrue(repository.getSource("a")!!.enabled)
        repository.moveToEdge(setOf("b"), true)
        assertTrue(repository.getSource("b")!!.customOrder < repository.getSource("a")!!.customOrder)
        repository.moveToEdge(setOf("b"), false)
        assertTrue(repository.getSource("b")!!.customOrder > repository.getSource("a")!!.customOrder)
        repository.moveBy("b", -1)
        assertTrue(repository.getSource("b")!!.customOrder < repository.getSource("a")!!.customOrder)
        repository.moveBy("b", -1)
        assertEquals(0, repository.getSource("b")!!.customOrder)
        assertTrue(repository.exportAll().contains("\"enabledExplore\": false"))
    }
}
