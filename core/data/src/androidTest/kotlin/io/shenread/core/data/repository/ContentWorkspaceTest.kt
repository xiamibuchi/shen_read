@file:Suppress("MagicNumber", "LongMethod", "TooGenericExceptionCaught")

package io.shenread.core.data.repository

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.contracts.repository.BookImageRepository
import io.shenread.core.data.source.*
import io.shenread.core.data.sync.*
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.model.book.CloudOAuthClients
import io.shenread.core.model.book.ProgressSyncProvider
import io.shenread.core.model.book.ProgressSyncSettings
import io.shenread.core.model.source.*
import io.shenread.engine.js.HostServices
import io.shenread.engine.url.HttpResult
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import okhttp3.*
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream

class ContentWorkspaceTest {
    @Test fun boundedCatchupAndHistoricalBackfillResumeFromTheirDurableCursor() = runBlocking {
        Workspace().use { w ->
            w.repo.import(RULE)
            w.repo.refresh(SOURCE)
            w.phase = 1
            w.requests.clear()
            repeat(3) { w.repo.catchUp(SOURCE, maxPages = 1) }
            assertEquals(listOf(1, 2, 3), w.requests)
            w.requests.clear()
            repeat(4) { w.repo.catchUp(SOURCE, history = true, maxPages = 1) }
            assertEquals(listOf(1, 2, 3, 4), w.requests)
        }
    }

    @Test fun catchUpStopsAtKnownPagesHistoryBackfillsAndDeletionSurvivesRefresh() = runBlocking {
        Workspace().use { w ->
            w.repo.import(RULE)
            w.repo.refresh(SOURCE)
            w.phase = 1
            w.requests.clear()
            assertEquals(3, w.repo.catchUp(SOURCE, maxPages = 10).size)
            assertEquals(listOf(1, 2, 3), w.requests)
            w.requests.clear()
            w.repo.catchUp(SOURCE, history = true, maxPages = 10)
            assertEquals(listOf(1, 2, 3, 4), w.requests)
            val id = ContentSourceParser.key(SOURCE, "$SOURCE/a2")
            w.repo.deleteArticles(listOf(id))
            w.repo.catchUp(SOURCE, history = true, maxPages = 10)
            assertNull(w.repo.article(id))
            assertTrue(w.repo.observeQuery(SOURCE, ContentQuery()).first().none { it.id == id })
            assertEquals("true", w.db.contentWorkspaceDao().state("a:$id", "deleted")!!.value)
        }
    }

    @Test fun favoriteGroupRenameMergeAndDeleteKeepFavoritesAndOrphanCleanupProtectsStars() = runBlocking {
        Workspace().use { w ->
            w.repo.import(RULE)
            val source = w.repo.observeSources().first().single()
            w.repo.saveAll(listOf(source.withGroups(source.groups() + "批量组").copy(intervalHours = 6)))
            assertTrue("批量组" in w.repo.observeSources().first().single().groups())
            val id = w.repo.refresh(SOURCE).articles.single().id
            w.repo.star(id, true)
            w.repo.favoriteGroup(listOf(id), "旧组")
            w.repo.editFavoriteGroup(null, "空组")
            assertTrue("空组" in w.repo.observeFavoriteGroups().first())
            w.repo.editFavoriteGroup("旧组", "新组")
            assertEquals("新组", w.repo.article(id)!!.favoriteGroup)
            w.repo.editFavoriteGroup("新组", "空组")
            w.repo.editFavoriteGroup("空组", null)
            assertEquals("", w.repo.article(id)!!.favoriteGroup)
            assertTrue(w.repo.article(id)!!.starred)
            w.repo.remove(SOURCE)
            assertEquals(0, w.repo.cleanupOrphans())
            assertEquals(1, w.repo.cleanupOrphans(includeStarred = true))
            assertNull(w.repo.article(id))
        }
    }

    @Test fun independentJournalsMergeFieldsAndBackwardsPositionsWithoutResurrectingDeletes() = runBlocking {
        Workspace().use { a ->
            Workspace().use { b ->
                a.repo.import(RULE)
                b.repo.import(RULE)
                val id = a.repo.refresh(SOURCE).articles.single().id
                b.repo.refresh(SOURCE)
                a.repo.markRead(id, true)
                b.repo.star(id, true)
                a.journal.seed()
                b.journal.seed()
                val left = a.db.contentWorkspaceDao().states()
                val right = b.db.contentWorkspaceDao().states()
                a.journal.merge(right)
                b.journal.merge(left)
                assertTrue(a.repo.article(id)!!.starred && b.repo.article(id)!!.read)
                a.repo.position(id, 0.9f)
                b.journal.merge(a.db.contentWorkspaceDao().states())
                b.repo.position(id, 0.2f)
                a.journal.merge(b.db.contentWorkspaceDao().states())
                assertEquals(0.2f, a.repo.article(id)!!.scrollFraction)
                val stale = b.db.contentWorkspaceDao().states()
                a.repo.deleteArticles(listOf(id))
                b.journal.merge(a.db.contentWorkspaceDao().states())
                a.journal.merge(stale)
                assertNull(a.repo.article(id))
                assertNull(b.repo.article(id))
            }
        }
    }

    @Test fun completeArchiveRestoresStatesOfflineBytesAndUnknownRulesAndRejectsTraversal() = runBlocking {
        Workspace().use { a ->
            Workspace().use { b ->
                a.repo.import(RULE)
                val id = a.repo.refresh(SOURCE).articles.single().id
                a.db.subscriptionDao().content(id, "<p>仅正文中可查的关键词</p><img src='/cover.png'>")
                a.repo.markRead(id, true)
                a.repo.star(id, true)
                a.repo.position(id, 0.42f)
                a.repo.favoriteGroup(listOf(id), "备份组")
                a.repo.saveOffline(id, images = true)
                val backup = File(a.root, "full.srsb")
                a.archive.export(a.archive.create(), Uri.fromFile(backup).toString())
                val preview = b.archive.prepare(Uri.fromFile(backup).toString())
                assertEquals(1, preview.sources)
                assertEquals(1, preview.articles)
                assertTrue(preview.resources > 0)
                b.archive.restore(preview.id, false)
                val restored = b.repo.article(id)!!
                assertTrue(restored.read && restored.starred)
                assertEquals("备份组", restored.favoriteGroup)
                assertEquals(0.42f, restored.scrollFraction)
                assertTrue(restored.content!!.contains("关键词"))
                assertNotNull(b.assets.file(id, "$SOURCE/cover.png"))
                assertTrue(b.repo.export().contains("unknownField"))
                b.repo.position(id, 0.1f)
                b.repo.clearOffline(listOf(id))
                b.archive.restore(b.archive.prepare(Uri.fromFile(backup).toString()).id, false)
                assertEquals(0.1f, b.repo.article(id)!!.scrollFraction)
                assertTrue(b.repo.article(id)!!.content!!.contains("关键词"))
                b.archive.restore(b.archive.prepare(Uri.fromFile(backup).toString()).id, true)
                assertEquals(0.42f, b.repo.article(id)!!.scrollFraction)
                val invalid = File(a.root, "invalid.zip")
                ZipOutputStream(invalid.outputStream()).use { zip ->
                    zip.putNextEntry(ZipEntry("resources/../escape"))
                    zip.write(byteArrayOf(1))
                    zip.closeEntry()
                }
                val failure = runCatching {
                    runBlocking { b.archive.prepare(Uri.fromFile(invalid).toString()) }
                }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException || failure is ZipException)
                assertFalse(File(b.root, "escape").exists())
            }
        }
    }

    @Test fun offlineTasksPauseResumeAndRetryWithoutLosingCompletedResources() = runBlocking {
        Workspace().use { w ->
            w.repo.import(RULE)
            val id = w.repo.refresh(SOURCE).articles.single().id
            w.db.subscriptionDao().content(id, "<img src='/first.png'><img src='/second.png'>")
            w.failImages = true
            w.queue.enqueue(listOf(id), "IMAGES")
            w.queue.run(id)
            assertEquals("FAILED", w.queue.tasks.first().single().state)
            assertEquals(listOf(id), w.queue.failed())
            w.queue.pause(id)
            assertEquals("PAUSED", w.queue.tasks.first().single().state)
            w.failImages = false
            w.queue.resume(id)
            w.queue.run(id)
            val result = w.queue.tasks.first().single()
            assertEquals("COMPLETED", result.state)
            assertEquals(2, result.completed)
            assertEquals("IMAGES", w.repo.article(id)!!.offlineState)
            assertNotNull(w.assets.file(id, "$SOURCE/second.png"))
        }
    }

    @Test fun webDavExchangeRecoversLostAcknowledgementAndConvergesTwoInstallations() = runBlocking {
        val remote = DavFixture()
        Workspace().use { a ->
            Workspace().use { b ->
                val first = a.sync(remote)
                val second = b.sync(remote)
                a.repo.import(RULE)
                val id = a.repo.refresh(SOURCE).articles.single().id
                a.repo.markRead(id, true)
                a.repo.favoriteGroup(listOf(id), "同步分组")
                first.configure(true)
                second.configure(true)
                remote.loseReceipt = true
                assertThrows(java.io.IOException::class.java) { runBlocking { first.exchange() } }
                first.exchange()
                assertEquals(1, remote.uploads)
                second.exchange()
                assertTrue(b.repo.article(id)!!.read)
                assertEquals("同步分组", b.repo.article(id)!!.favoriteGroup)
                b.repo.star(id, true)
                b.repo.position(id, 0.7f)
                second.exchange()
                first.exchange()
                assertTrue(a.repo.article(id)!!.starred)
                assertEquals(0.7f, a.repo.article(id)!!.scrollFraction)
                a.repo.position(id, 0.1f)
                first.exchange()
                second.exchange()
                assertEquals(0.1f, b.repo.article(id)!!.scrollFraction)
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

    internal class Workspace(
        directory: File? = null,
        persistent: Boolean = false,
        private val keepFiles: Boolean = false,
    ) : AutoCloseable {
        val root = (
            directory ?: File(
                ApplicationProvider.getApplicationContext<Context>().cacheDir,
                "content-workspace-" + UUID.randomUUID(),
            )
            ).apply { mkdirs() }
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun getFilesDir() = File(root, "files").apply { mkdirs() }
            override fun getNoBackupFilesDir() = File(root, "private").apply { mkdirs() }
            override fun getCacheDir() = File(root, "cache").apply { mkdirs() }
        }
        val db = if (persistent) {
            Room.databaseBuilder(context, ShenReadDatabase::class.java, File(root, "workspace.db").absolutePath).build()
        } else {
            Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        }
        var phase = 0
        val requests = mutableListOf<Int>()
        var failImages = false
        private val host = object : HostServices by HostServices.Empty {
            override suspend fun fetch(spec: RequestSpec): HttpResult {
                val page = Uri.parse(spec.url).getQueryParameter("page")?.toIntOrNull() ?: 1
                requests += page
                val item = if (phase == 0) 1 else 4 - page
                return HttpResult(
                    spec.url,
                    spec.url,
                    if (item >
                        0
                    ) {
                        "<li><a href='/a$item'>标题$item</a></li>"
                    } else {
                        ""
                    },
                    200,
                )
            }
        }
        val parser = ContentSourceParser(host)
        private val images = object : BookImageRepository {
            override suspend fun prepare(request: BookImageRequest) =
                PreparedBookImage(request, null, null, request.url, emptyMap(), "fixture")
            override suspend fun load(image: PreparedBookImage): ByteArray {
                if (failImages) throw java.io.IOException("fixture image unavailable")
                val bitmap = android.graphics.Bitmap.createBitmap(2, 2, android.graphics.Bitmap.Config.ARGB_8888)
                return java.io.ByteArrayOutputStream().use { out ->
                    bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, out)
                    bitmap.recycle()
                    out.toByteArray()
                }
            }
        }
        val assets = ContentOfflineAssets(context, images)
        val journal = ContentStateJournal(db, WebDavAccountStore(context))
        val repo = RoomContentSubscriptions(db, parser, Dispatchers.IO, assets, journal)
        val archive = ContentSubscriptionArchive(context, db, assets, journal)
        val queue = ContentOfflineQueue(db, repo, assets, parser)
        fun sync(fixture: DavFixture): ContentSubscriptionSync = sync(fixture.client())
        val vault = CloudAccountVault(context)
        val accounts = ProgressAccountStore(WebDavAccountStore(context), vault, CloudOAuthClients("", ""))
        fun sync(
            client: OkHttpClient,
            provider: ProgressSyncProvider = ProgressSyncProvider.WEBDAV,
        ): ContentSubscriptionSync {
            val http = CloudHttp(client)
            if (provider == ProgressSyncProvider.WEBDAV) {
                accounts.save(
                    ProgressSyncSettings(endpoint = "https://dav.test/", username = "fixture", allowLocalHttp = true),
                    "fixture",
                )
            }
            val cloud =
                CloudStorageTransport(
                    CloudTokens(context, vault, http),
                    OneDriveProgressApi(http),
                    GoogleDriveProgressApi(http),
                    DropboxProgressApi(http),
                )
            return ContentSubscriptionSync(db, journal, accounts, cloud, http)
        }
        override fun close() {
            db.close()
            if (!keepFiles) root.deleteRecursively()
        }
    }

    internal class DavFixture {
        val files = linkedMapOf<String, String>()
        var uploads = 0
        var loseReceipt = false
        fun client(): OkHttpClient = OkHttpClient.Builder().followRedirects(false).addInterceptor { chain ->
            val request = chain.request()
            assertNotNull(request.header("Authorization"))
            val name = request.url.pathSegments.last()
            var code = 200
            val text = when (request.method) {
                "MKCOL" -> {
                    code = 201
                    ""
                }

                "PROPFIND" -> {
                    code = 207
                    "<d:multistatus xmlns:d='DAV:'>" + files.keys.joinToString("") {
                        "<d:response><d:href>/shenread-content-state-v1/$it</d:href></d:response>"
                    } + "</d:multistatus>"
                }

                "PUT" -> {
                    val body = okio.Buffer().let {
                        request.body!!.writeTo(it)
                        it.readUtf8()
                    }
                    if (name in files) {
                        code = 412
                    } else {
                        files[name] = body
                        uploads++
                    }
                    if (loseReceipt) {
                        loseReceipt = false
                        throw java.io.IOException("fixture lost receipt")
                    }
                    ""
                }

                "DELETE" -> {
                    files.remove(name)
                    code = 204
                    ""
                }

                else -> files[name] ?: run {
                    code = 404
                    ""
                }
            }
            Response.Builder().request(
                request,
            ).protocol(Protocol.HTTP_1_1).code(code).message("fixture").body(text.toResponseBody()).build()
        }.build()
    }
    private companion object {
        const val SOURCE = "https://content.test"
        const val RULE = """{"sourceUrl":"https://content.test","sourceName":"规则兼容",
            "sortUrl":"/list?page={{page}}","ruleArticles":"li","ruleTitle":"a@text","ruleLink":"a@href",
            "ruleNextPage":"PAGE","cacheFirst":true,"unknownField":{"retain":true},"sourceIcon":"/icon.png",
            "articleStyle":3,"sourceGroup":"技术,阅读"}"""
    }
}
