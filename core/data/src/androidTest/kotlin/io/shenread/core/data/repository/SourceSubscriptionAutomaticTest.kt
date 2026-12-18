package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.datastore.SourceSubscriptionStore
import io.shenread.core.model.source.SourceSubscriptionAutoSettings
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceSubscriptionAutomaticTest {
    @Test fun backgroundUpdatesUsePersistedBaselinesAndKeepLocalEditsAsDurableCandidates() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        val store = SourceSubscriptionStore(context)
        val previous = store.json.first()
        val previousSettings = store.autoSettings.first()
        val sources = RoomBookSourceRepository(db.bookSourceDao(), Dispatchers.IO)
        var response = definition("old")
        val remote = object : RemoteSourceFetcher {
            override suspend fun fetch(url: String) = response
        }
        val importer = SourceImportManager(db, sources, Dispatchers.IO)
        val merger = SourceSubscriptionAutoMerger(sources, importer, db)
        val repo = SourceSubscriptionRepository(store, sources, remote, merger)
        val url = "https://subscription.test/automatic.json"
        try {
            store.update { "[]" }
            repo.save("自动更新验收", url)
            repo.saveAutoSettings(SourceSubscriptionAutoSettings(enabled = true))
            assertEquals(1, repo.checkAutomatically().checked)
            assertEquals("old", sources.getSource(SOURCE)!!.ruleContent!!.content)
            sources.setGroup(setOf(SOURCE), "本地组")
            sources.setEnabled(SOURCE, false)
            response = definition("new")
            val reopened = SourceSubscriptionRepository(SourceSubscriptionStore(context), sources, remote, merger)
            reopened.checkAutomatically()
            assertEquals("new", sources.getSource(SOURCE)!!.ruleContent!!.content)
            assertFalse(sources.getSource(SOURCE)!!.enabled)
            assertTrue(sources.exportSelected(setOf(SOURCE)).contains("本地组"))
            sources.replace(SOURCE, definition("local-edit"))
            response = definition("remote-update")
            reopened.checkAutomatically()
            assertEquals("local-edit", sources.getSource(SOURCE)!!.ruleContent!!.content)
            assertNotNull(reopened.pending(url))
            assertTrue(reopened.subscriptions.first().single().result.contains("冲突待确认"))
            response = "not-json"
            assertEquals(1, reopened.checkAutomatically().failed)
            assertEquals("local-edit", sources.getSource(SOURCE)!!.ruleContent!!.content)
            assertNotNull(reopened.pending(url))
            val older = reopened.pending(url)!!
            response = definition("newer-update")
            reopened.checkAutomatically()
            val preview = importer.preview(older.json)
            importer.commit(preview, preview.map { it.index }.toSet(), SourceImportOptions(keepName = true))
            reopened.markApplied(url, older.json, setOf(SOURCE))
            assertNotNull("A newer candidate must survive confirming an older preview", reopened.pending(url))
            reopened.checkAutomatically()
            assertEquals("newer-update", sources.getSource(SOURCE)!!.ruleContent!!.content)
            assertNull(reopened.pending(url))
            response = definition("broken").replace("{\"content\":\"broken\"}", "[]")
            assertEquals(1, reopened.checkAutomatically().failed)
            assertEquals("newer-update", sources.getSource(SOURCE)!!.ruleContent!!.content)
            reopened.setAutoEnabled(url, false)
            assertEquals(0, reopened.checkAutomatically().checked)
            reopened.saveAutoSettings(SourceSubscriptionAutoSettings())
            assertEquals(0, reopened.checkAutomatically().checked)
        } finally {
            store.update { previous }
            store.saveAutoSettings(previousSettings)
            db.close()
        }
    }

    private fun definition(rule: String) = """{"bookSourceUrl":"$SOURCE","bookSourceName":"订阅验收",
        "ruleContent":{"content":"$rule"}}"""
    private companion object {
        const val SOURCE = "https://automatic-source.test"
    }
}
