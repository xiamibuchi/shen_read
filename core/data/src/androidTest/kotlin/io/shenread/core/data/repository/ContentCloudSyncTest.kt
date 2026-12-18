@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.core.data.repository

import io.shenread.core.data.sync.CloudCredentials
import io.shenread.core.model.book.ProgressSyncProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.Parameterized
import java.io.IOException

/** Two isolated installation identities, actual provider adapters, deterministic cloud responses. */
@RunWith(Parameterized::class)
class ContentCloudSyncTest(private val provider: ProgressSyncProvider) {
    @Test fun reopeningPersistentInstallationRecoversItsIdentityPendingSnapshotAndSequence() = runBlocking {
        val remote = ContentCloudFixture(provider)
        val initial = ContentWorkspaceTest.Workspace(persistent = true, keepFiles = true)
        val directory = initial.root
        val identity: String
        val id: String
        initial.use { a ->
            val sync = connect(a, remote)
            identity = a.accounts.load().deviceId
            a.repo.import(RULE)
            id = a.repo.refresh(SOURCE).articles.single().id
            a.repo.star(id, true)
            remote.loseReceipt = true
            assertThrows(IOException::class.java) { runBlocking { sync.exchange() } }
        }
        ContentWorkspaceTest.Workspace(directory, persistent = true).use { reopened ->
            assertEquals(identity, reopened.accounts.load().deviceId)
            assertTrue(reopened.repo.article(id)!!.starred)
            val sync = reopened.sync(remote.client(), provider)
            sync.exchange()
            assertEquals(1, remote.uploads)
            assertTrue(remote.files.keys.all { it.contains(identity) })
            reopened.repo.markRead(id, true)
            sync.exchange()
            assertEquals(2, remote.uploads)
        }
    }

    @Test fun twoInstallationsRecoverLostReceiptsPaginateAndMergeConcurrentFields() = runBlocking {
        val remote = ContentCloudFixture(provider)
        ContentWorkspaceTest.Workspace().use { a ->
            ContentWorkspaceTest.Workspace().use { b ->
                val first = connect(a, remote)
                val second = connect(b, remote)
                a.repo.import(RULE)
                val id = a.repo.refresh(SOURCE).articles.single().id
                a.repo.markRead(id, true)
                a.repo.position(id, 0.8f)
                remote.loseReceipt = true
                assertThrows(IOException::class.java) { runBlocking { first.exchange() } }
                // New synchronizer instance: the same persistent installation retries without another upload.
                a.sync(remote.client(), provider).exchange()
                assertEquals(1, remote.uploads)
                second.exchange()
                assertTrue(b.repo.article(id)!!.read)
                b.db.subscriptionDao().content(id, "<p>本机离线正文必须保留</p>")
                a.repo.markRead(id, false)
                b.repo.star(id, true)
                b.repo.favoriteGroup(listOf(id), "云端收藏")
                b.repo.position(id, 0.2f)
                first.exchange()
                second.exchange()
                first.exchange()
                assertEquals(a.db.contentWorkspaceDao().states().toSet(), b.db.contentWorkspaceDao().states().toSet())
                assertFalse(a.repo.article(id)!!.read)
                assertTrue(a.repo.article(id)!!.starred)
                assertEquals(0.2f, a.repo.article(id)!!.scrollFraction)
                assertEquals("云端收藏", a.repo.article(id)!!.favoriteGroup)
                assertTrue(b.repo.article(id)!!.content!!.contains("必须保留"))
                assertTrue(remote.pages > 3)
                a.repo.deleteArticles(listOf(id))
                first.exchange()
                second.exchange()
                first.exchange()
                assertNull(a.repo.article(id))
                assertNull(b.repo.article(id))
                assertTrue(remote.files.size <= 4)
            }
        }
    }

    @Test fun offlineFailureCorruptSnapshotsAndAccountReplacementPreserveLocalChanges() = runBlocking {
        val remote = ContentCloudFixture(provider)
        ContentWorkspaceTest.Workspace().use { a ->
            ContentWorkspaceTest.Workspace().use { b ->
                val first = connect(a, remote)
                val second = connect(b, remote)
                a.repo.import(RULE)
                val id = a.repo.refresh(SOURCE).articles.single().id
                first.exchange()
                second.exchange()
                b.repo.star(id, true)
                remote.offline = true
                assertThrows(IOException::class.java) { runBlocking { second.exchange() } }
                assertTrue(b.repo.article(id)!!.starred)
                assertTrue(b.db.subscriptionDao().get("content-sync", "content-sync")!!.error!!.contains("offline"))
                remote.offline = false
                second.exchange()
                remote.corruptReads = true
                assertThrows(Exception::class.java) { runBlocking { first.exchange() } }
                assertFalse(a.repo.article(id)!!.starred)
                remote.corruptReads = false
                first.exchange()
                assertTrue(a.repo.article(id)!!.starred)
                val before = remote.methods.size
                a.vault.connect(credentials().copy(accountId = "replacement-account"))
                assertEquals("订阅同步已暂停", first.exchange())
                assertEquals(before, remote.methods.size)
                assertTrue(a.repo.article(id)!!.starred)
            }
        }
    }

    @Test fun concurrentSameFieldEditsConvergeAndProviderRefreshDoesNotLoseThePendingSnapshot() = runBlocking {
        val remote = ContentCloudFixture(provider)
        ContentWorkspaceTest.Workspace().use { a ->
            ContentWorkspaceTest.Workspace().use { b ->
                val first = connect(a, remote)
                val second = connect(b, remote)
                a.repo.import(RULE)
                val id = a.repo.refresh(SOURCE).articles.single().id
                first.exchange()
                second.exchange()
                a.repo.position(id, 0.6f)
                b.repo.position(id, 0.3f)
                // Save a competing offline snapshot before either installation sees the other edit.
                val concurrent = b.db.contentWorkspaceDao().states()
                first.exchange()
                b.journal.merge(concurrent)
                second.exchange()
                first.exchange()
                assertEquals(a.repo.article(id)!!.scrollFraction, b.repo.article(id)!!.scrollFraction)
                if (provider != ProgressSyncProvider.GOOGLE_DRIVE) {
                    remote.rejectToken = true
                    a.repo.favoriteGroup(listOf(id), "令牌更新后")
                    first.exchange()
                    second.exchange()
                    assertEquals("令牌更新后", b.repo.article(id)!!.favoriteGroup)
                    assertEquals(2, remote.refreshes)
                    assertEquals("mock-refresh-rotated", a.vault.load(provider)!!.refreshToken)
                }
            }
        }
    }

    private suspend fun connect(w: ContentWorkspaceTest.Workspace, remote: ContentCloudFixture) =
        w.sync(remote.client(), provider).also {
            w.vault.connect(credentials())
            w.accounts.select(provider)
            it.configure(true)
        }

    private fun credentials() = CloudCredentials(
        provider, "mock-client", "mock-account", "mock cloud", "mock-root", "mock-access", "mock-refresh",
        Long.MAX_VALUE, "mock@example.invalid",
    )

    companion object {
        private const val SOURCE = "https://content.test"
        private const val RULE = """{"sourceUrl":"https://content.test","sourceName":"云盘验收",
            "sortUrl":"/list","ruleArticles":"li","ruleTitle":"a@text","ruleLink":"a@href"}"""

        @JvmStatic
        @Parameterized.Parameters(name = "{0}")
        fun providers() =
            listOf(ProgressSyncProvider.ONEDRIVE, ProgressSyncProvider.GOOGLE_DRIVE, ProgressSyncProvider.DROPBOX)
    }
}
