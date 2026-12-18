package io.shenread.core.data.repository

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import io.shenread.core.contracts.source.RemoteSourceFetcher
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.datastore.SourceSubscriptionStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SourceManagementTest {
    @Test fun subscriptionsPersistMergeRetryAndDeleteWithoutRemovingSources() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        val store = SourceSubscriptionStore(context)
        val before = store.json.first()
        val sources = RoomBookSourceRepository(db.bookSourceDao(), Dispatchers.IO)
        var response: String? = """{"bookSourceUrl":"https://source.test","bookSourceName":"订阅源"}"""
        val remote = object : RemoteSourceFetcher {
            override suspend fun fetch(url: String): String? = response
        }
        val subscriptions = SourceSubscriptionRepository(store, sources, remote)
        val url = "https://subscription.test/sources.json"
        try {
            store.update { "[]" }
            assertTrue(runCatching { subscriptions.save("非法", "file:///tmp/test") }.isFailure)
            subscriptions.save("测试订阅", url)
            assertTrue(runCatching { subscriptions.save("重复", url) }.isFailure)
            subscriptions.refresh(url)
            assertEquals(1, sources.count())
            sources.setEnabled(setOf("https://source.test"), false)
            subscriptions.refresh(url)
            assertFalse(sources.getSource("https://source.test")!!.enabled)
            response = null
            subscriptions.refresh(url)
            assertTrue(subscriptions.subscriptions.first().single().result.startsWith("更新失败"))
            assertEquals(1, sources.count())
            response = """{"bookSourceUrl":"https://source.test","bookSourceName":"已更新"}"""
            subscriptions.refresh(url)
            assertEquals("已更新", sources.getSource("https://source.test")!!.name)
            val reopened = SourceSubscriptionRepository(SourceSubscriptionStore(context), sources, remote)
            assertEquals(1, reopened.subscriptions.first().size)
            assertTrue(reopened.subscriptions.first().single().updatedAt > 0)
            reopened.delete(url)
            assertTrue(reopened.subscriptions.first().isEmpty())
            assertEquals(1, sources.count())
            sources.replace("https://source.test", response!!)
            assertFalse(sources.getSource("https://source.test")!!.enabled)
            sources.delete(setOf("https://source.test"))
            assertEquals(0, sources.count())
        } finally {
            store.update { before }
            db.close()
        }
    }
}
