@file:Suppress("MagicNumber")

package io.shenread.app

import android.content.Intent
import android.net.Uri
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.room.withTransaction
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.contracts.repository.LanEpubResourceRequest
import io.shenread.core.contracts.repository.LanEpubResourcesRepository
import io.shenread.core.contracts.repository.LanErrorCode
import io.shenread.core.contracts.repository.LanFailure
import io.shenread.core.contracts.repository.LanNoteCreate
import io.shenread.core.contracts.repository.LocalBookRepository
import io.shenread.core.contracts.repository.LocalPublicationRepository
import io.shenread.core.contracts.repository.WebHandoff
import io.shenread.core.contracts.repository.WebReadingRepository
import io.shenread.core.data.repository.ManagedLocalBookRepository
import io.shenread.core.data.repository.ManagedLocalPublicationRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.lan.LanHost
import io.shenread.core.lan.LanHostService
import io.shenread.core.lan.LanReadingNotesService
import io.shenread.core.model.book.BookId
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withTimeout
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LanReadingDependencies {
    fun books(): BookRepository
    fun positions(): LocalBookRepository
    fun publications(): LocalPublicationRepository
    fun web(): WebReadingRepository
    fun host(): LanHost
    fun epubResources(): LanEpubResourcesRepository
    fun readingNotes(): LanReadingNotesService
    fun database(): ShenReadDatabase
}

/** Real Android database, TXT index, Readium EPUB anchors, encrypted identity and HTTP pairing. */
@HiltAndroidTest
class LanReadingWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private fun dependencies(): LanReadingDependencies {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        return EntryPointAccessors.fromApplication(context, LanReadingDependencies::class.java)
    }

    @Test fun settingsStartsAndStopsTheActualForegroundService() {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                compose.onNodeWithTag("root-tab-2").performClick()
                compose.onNodeWithTag("settings-section-LAN").performScrollTo().performClick()
                compose.onNodeWithText("开启局域网服务").performClick()
                compose.waitUntil(20_000) { deps.host().status.value.running }
                // The LAN page is split into three internal tabs so pairing and transfers stay findable.
                compose.onNodeWithText("服务与配对").assertIsDisplayed()
                compose.onNodeWithText("配对方式").performScrollTo().assertIsDisplayed()
                compose.onNodeWithText("设备与接续").performClick()
                compose.onNodeWithText("传输任务").performClick()
                compose.onNodeWithText("服务与配对").performClick()
                compose.onNodeWithText("停止局域网服务").performScrollTo().performClick()
                compose.waitUntil(10_000) { !deps.host().status.value.running }
            } finally {
                context.startService(Intent(context, LanHostService::class.java).setAction(LanHostService.STOP))
            }
        }
    }

    @Test fun txtHandoffRejectsChangedPhonePositionAndPreservesSessionAfterFailure() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = File(context.cacheDir, "LAN-${UUID.randomUUID()}.txt").apply {
            writeText("第一章 测试\n手机正在阅读。\n我在电脑阅读这里😀。\n下一段可继续阅读。".repeat(30))
        }
        val preview = deps.positions().prepare(Uri.fromFile(file).toString())
        val id = deps.positions().commit(preview.token, null).bookId
        try {
            val before = deps.positions().position(id)
            val web = deps.web().read(id.value, null, null)
            assertEquals(before, deps.positions().position(id))
            val phone = deps.positions().openPositionSession(id)
            val phoneAt = requireNotNull(
                deps.positions().resolve(
                    id,
                    io.shenread.core.model.book.ReadingLocator(web.revision, 10, web.index),
                ),
            )
            phone.record(phoneAt)
            phone.flush()
            val at = web.text.indexOf("我在电脑").toLong()
            assertTrue(at >= 0)
            var rejected = false
            try {
                deps.web().handoff(id.value, WebHandoff(web.index, at, web.revision, web.basePosition))
            } catch (_: IllegalArgumentException) {
                rejected = true
            }
            assertTrue("A stale browser must not overwrite phone progress", rejected)
            assertEquals(phoneAt, deps.positions().position(id))
            val next = phoneAt.copy(offset = phoneAt.offset + 1, offsetInChapter = (phoneAt.offsetInChapter ?: 0) + 1)
            phone.record(next)
            phone.flush()
            assertEquals(next, deps.positions().position(id))
            val refreshed = deps.web().read(id.value, null, null)
            val saved = deps.web().handoff(id.value, WebHandoff(web.index, at, web.revision, refreshed.basePosition))
            assertEquals(at, saved.offsetInChapter)
            assertEquals(saved.offset, deps.positions().resolve(id, saved)?.offset)
            phone.record(phoneAt)
            phone.flush()
            assertEquals(saved, deps.positions().position(id))
            val reopened = deps.positions().openPositionSession(id)
            reopened.record(saved.copy(offset = saved.offset + 1))
            reopened.flush()
            assertEquals(saved.offset + 1, deps.positions().position(id)?.offset)
        } finally {
            deps.books().remove(id)
            file.delete()
        }
    }

    @Test fun epubTextAnchorRoundTripsThroughOriginalPublication() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = epubFixture(
            File(context.cacheDir, "LAN-${UUID.randomUUID()}.epub"),
            "局域网 EPUB 验收",
            paragraphCount = 8,
        )
        val preview = deps.publications().prepare(Uri.fromFile(file).toString())
        val id = deps.publications().commit(preview, null).bookId
        try {
            val chapter = deps.web().read(id.value, null, null)
            assertEquals("epub", chapter.format)
            val originalHref = requireNotNull(chapter.epubHref)
            val manifest = deps.epubResources().manifest(id.value, chapter.revision)
            assertEquals(chapter.revision, manifest.revision)
            assertEquals(id.value, manifest.bookId)
            assertTrue(manifest.readingOrder.any { it.href == originalHref && it.index == chapter.index })
            assertTrue(manifest.resources.any { it.href == originalHref && it.mediaType == "application/xhtml+xml" })
            val resource = deps.epubResources().resource(
                LanEpubResourceRequest(id.value, chapter.revision, originalHref),
            )
            assertEquals("application/xhtml+xml", resource.mediaType)
            assertTrue(resource.bytes.toString(Charsets.UTF_8).contains("<p"))
            assertTrue(
                runCatching {
                    deps.epubResources().resource(LanEpubResourceRequest(id.value, chapter.revision, "../book.opf"))
                }.isFailure,
            )
            val stale = runCatching { deps.epubResources().manifest(id.value, "stale-revision") }.exceptionOrNull()
            assertTrue(stale is LanFailure && stale.code == LanErrorCode.VERSION_MISMATCH)
            assertTrue(chapter.spans.size > 1)
            val span = chapter.spans[1]
            val saved = deps.web().handoff(
                id.value,
                WebHandoff(chapter.index, span.start.toLong(), chapter.revision, chapter.basePosition),
            )
            assertEquals("epub-v1", saved.resource)
            assertEquals(span.location.href, saved.epub?.href)
            assertFalse(saved.epub?.highlight.isNullOrBlank())
            val resumed = deps.web().read(id.value, null, null)
            assertEquals(span.start.toLong(), resumed.resumeOffset)
            assertEquals(saved, deps.positions().position(id))
        } finally {
            deps.books().remove(id)
            file.delete()
        }
    }

    @Test fun epubAnnotationWireRangePreservesNativeLocalRangeAndOriginalLocator() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = notesEpubFixture(File(context.cacheDir, "LAN-notes-${UUID.randomUUID()}.epub"))
        val preview = deps.publications().prepare(Uri.fromFile(file).toString())
        val id = deps.publications().commit(preview, null).bookId
        try {
            val chapter = deps.web().read(id.value, null, null)
            val quote = "选择这段文字😀"
            assertEquals(quote, chapter.text.substring(15, 23))
            val beforePosition = deps.positions().position(id)
            val snapshot = deps.readingNotes().list(id.value, chapter.index, chapter.revision)
            val request = LanNoteCreate(
                id.value, chapter.revision, snapshot.bookVersion, "HIGHLIGHT", chapter.index,
                15, 23, quote, "保留原生局部范围",
            )
            val created = deps.readingNotes().create(request)
            assertEquals(15L, created.offset)
            assertEquals(23L, created.endOffset)
            val listed = deps.readingNotes().list(id.value, chapter.index, chapter.revision).items.single {
                it.kind == "HIGHLIGHT" && it.id == created.id
            }
            assertEquals(15L, listed.offset)
            assertEquals(23L, listed.endOffset)
            assertEquals(quote, listed.quote)
            assertTrue(listed.exact)
            assertTrue(listed.jumpable)
            assertEquals(created.locator, listed.locator)
            val row = requireNotNull(deps.database().highlightDao().getById(created.id))
            assertEquals(0, row.startOffset)
            assertEquals(8, row.endOffset)
            val locator = JSONObject(requireNotNull(row.locatorJson))
            assertEquals(chapter.revision, locator.getString("revision"))
            assertEquals("epub-v1", locator.getString("resource"))
            assertEquals(15L, locator.getLong("offset"))
            assertEquals(23L, locator.getLong("endOffset"))
            val epub = locator.getJSONObject("epub")
            assertEquals(chapter.epubHref, epub.getString("href"))
            assertEquals(chapter.spans.first().location.cssSelector, epub.getString("cssSelector"))
            assertEquals(15, epub.getInt("textOffset"))
            assertEquals(quote, epub.getString("highlight"))
            assertTrue(runCatching { deps.readingNotes().create(request.copy(quote = quote + "错误")) }.isFailure)
            assertEquals(1, deps.database().highlightDao().getByBook(id.value).size)
            assertEquals(beforePosition, deps.positions().position(id))
        } finally {
            deps.books().remove(id)
            file.delete()
        }
    }

    @Test fun anotherRepositoryRecoveryCannotDeleteAnActiveFixedTitleEpubPreview() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val directory = File(context.filesDir, "local-publications").apply { mkdirs() }
        val before = directory.listFiles().orEmpty().map { it.name }.toSet()
        val first = deps.publications()
        val firstCreatedBy = System.currentTimeMillis()
        val source = epubFixture(
            File(context.cacheDir, "LAN-recovery-${UUID.randomUUID()}.epub"),
            "局域网 EPUB 验收",
            paragraphCount = 8,
        )
        val preview = first.prepare(Uri.fromFile(source).toString())
        val staging = directory.listFiles().orEmpty().single { it.name.startsWith("staging-") && it.name !in before }
        assertTrue(staging.setLastModified(1))
        withTimeout(1000) { while (System.currentTimeMillis() <= firstCreatedBy) delay(1) }
        val betweenRepositories = System.currentTimeMillis()
        val abandoned = File(directory, "staging-abandoned-${UUID.randomUUID()}").apply {
            check(mkdir())
            check(setLastModified(betweenRepositories))
        }
        var imported: BookId? = null
        val exported = File(context.cacheDir, "LAN-recovery-export-${UUID.randomUUID()}.epub")
        try {
            val database = EntryPointAccessors.fromApplication(
                context,
                BookExportWorkflowDependencies::class.java,
            ).database()
            withTimeout(1000) { while (System.currentTimeMillis() <= betweenRepositories) delay(1) }
            val second = ManagedLocalPublicationRepository(
                context,
                database,
                deps.positions() as ManagedLocalBookRepository,
                Dispatchers.IO,
            )
            assertNull(second.epub(BookId("not-an-imported-book")))
            withTimeout(15_000) { while (abandoned.exists()) delay(20) }
            // Take another immutable snapshot after observing the inactive directory cleanup.
            assertNull(second.epub(BookId("not-an-imported-book")))
            assertTrue("Recovery from another graph must retain active staging", staging.isDirectory)
            val id = deps.publications().commit(preview, null).bookId
            imported = id
            val duplicate = second.prepare(Uri.fromFile(source).toString())
            assertEquals(id, withTimeout(10_000) { second.commit(duplicate, null).bookId })
            deps.publications().exportOriginal(id, Uri.fromFile(exported).toString())
            assertArrayEquals(source.readBytes(), exported.readBytes())
        } finally {
            deps.publications().discard(preview)
            imported?.let { deps.books().remove(it) }
            abandoned.deleteRecursively()
            source.delete()
            exported.delete()
        }
    }

    @Test fun transactionalProgressRevisionReadCannotDeadlockAConcurrentPublicationImport() = runBlocking {
        val deps = dependencies()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val database = EntryPointAccessors.fromApplication(
            context,
            BookExportWorkflowDependencies::class.java,
        ).database()
        val publications = deps.publications() as ManagedLocalPublicationRepository
        val first = epubFixture(
            File(context.cacheDir, "LAN-lock-read-${UUID.randomUUID()}.epub"),
            "已导入原件 ${UUID.randomUUID()}",
            paragraphCount = 4,
        )
        val second = epubFixture(
            File(context.cacheDir, "LAN-lock-import-${UUID.randomUUID()}.epub"),
            "并发导入原件 ${UUID.randomUUID()}",
            paragraphCount = 4,
        )
        val original = publications.commit(publications.prepare(Uri.fromFile(first).toString()), null).bookId
        val preview = publications.prepare(Uri.fromFile(second).toString())
        val mutex = ManagedLocalPublicationRepository::class.java.getDeclaredField("lock").let {
            it.isAccessible = true
            it.get(publications) as Mutex
        }
        val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        var importing: kotlinx.coroutines.Deferred<io.shenread.core.model.book.LocalPublicationResult>? = null
        try {
            database.withTransaction {
                assertNotNull(database.bookDao().getByUrl(original.value))
                importing = worker.async { publications.commit(preview, null) }
                withTimeout(5000) { while (!mutex.isLocked) delay(1) }
                // The importer owns publicationLock and awaits this transaction; this read must not await that lock.
                assertNotNull(withTimeout(3000) { publications.epub(original) })
            }
            val added = withTimeout(10_000) { requireNotNull(importing).await() }
            deps.books().remove(added.bookId)
        } finally {
            worker.cancel()
            importing?.let {
                runCatching { it.await() }.getOrNull()?.let { result -> deps.books().remove(result.bookId) }
            }
            publications.discard(preview)
            deps.books().remove(original)
            first.delete()
            second.delete()
        }
    }

    @Test fun androidHttpPairingSurvivesRestartAndRenameAndRevocationRejectsOldCookie() = runBlocking {
        val deps = dependencies()
        var host = deps.host()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        var peerId: String? = null
        var client: OkHttpClient? = null
        host.refresh()
        val originalName = host.status.value.name
        val browserCookies = object : CookieJar {
            var saved = emptyList<Cookie>()
            override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                saved = saved.filterNot { old -> cookies.any { it.name == old.name } } + cookies
            }
            override fun loadForRequest(url: HttpUrl) = saved.filter {
                it.matches(url) && it.expiresAt > System.currentTimeMillis()
            }
        }
        try {
            host.start()
            val before = host.status.value
            assertTrue(before.url.startsWith("http://"))
            client = httpClient(browserCookies)
            fun get(path: String): Pair<Int, String> {
                val builder = Request.Builder().url(before.url + path)
                return requireNotNull(client).newCall(builder.build()).execute().use { it.code to it.body.string() }
            }
            fun post(path: String, body: String): Pair<Int, String> = requireNotNull(client).newCall(
                Request.Builder().url(before.url + path).header("Origin", before.url)
                    .post(body.toRequestBody("application/json".toMediaType())).build(),
            ).execute().use {
                it.code to it.body.string()
            }
            assertEquals(401, get("/api/v1/library/books").first)
            assertTrue(get("/").second.contains("神羊阅读"))
            host.openPairing()
            val requested = post(
                "/api/v1/pairing/request",
                JSONObject()
                    .put("code", host.status.value.pairingCode).put("name", "LAN 测试浏览器").toString(),
            )
            assertEquals(200, requested.first)
            val ticket = JSONObject(requested.second)
            peerId = ticket.getString("id")
            host.refresh()
            assertTrue(host.status.value.requests.any { it.id == peerId })
            host.decide(requireNotNull(peerId), true)
            assertEquals(200, post("/api/v1/pairing/result", ticket.toString()).first)
            val parsed = browserCookies.saved.single { it.name == "shenread_lan_http" }
            assertFalse(parsed.secure)
            assertTrue(parsed.httpOnly)
            assertTrue(parsed.matches(before.url.toHttpUrl()))
            assertTrue(browserCookies.saved.any { it.name == "shenread_lan_recovery_a" })
            assertTrue(browserCookies.saved.any { it.name == "shenread_lan_recovery_owner" })
            assertEquals(200, get("/api/v1/library/session").first)
            host.rename("LAN 重命名验收")
            host.renamePeer(requireNotNull(peerId), "LAN 已记住的电脑")
            host.stop()
            // Reconstruct the host and decrypt the persisted vault; do not reuse its in-memory pairing map.
            host = LanHost(context, deps.web(), Dispatchers.IO)
            host.start()
            assertEquals(before.url, host.status.value.url)
            client?.dispatcher?.executorService?.shutdown()
            client?.connectionPool?.evictAll()
            client = httpClient(browserCookies)
            // The memory-only access session cannot survive server reconstruction, but recovery cookies do.
            assertEquals(401, get("/api/v1/library/session").first)
            assertEquals(200, post("/api/v1/auth/restore", "{}").first)
            val resumed = get("/api/v1/library/session")
            assertEquals(200, resumed.first)
            assertTrue(resumed.second.contains("LAN 已记住的电脑"))
            host.refresh()
            assertTrue(host.status.value.requests.isEmpty())
            assertEquals(1, host.status.value.peers.count { it.id == peerId })
            host.revoke(requireNotNull(peerId))
            assertEquals(401, get("/api/v1/library/session").first)
            val rejected = post("/api/v1/auth/restore", "{\"resume\":true}")
            assertEquals(401, rejected.first)
            assertTrue(rejected.second.contains("DEVICE_UNAUTHORIZED"))
            host.start("old-service")
            host.start("new-service")
            host.stop("old-service")
            assertTrue("Old service cleanup must not close a restarted host", host.status.value.running)
            host.stop("new-service")
            assertFalse(host.status.value.running)
        } finally {
            peerId?.let { host.revoke(it) }
            host.rename(originalName)
            host.stop()
            client?.dispatcher?.executorService?.shutdown()
            client?.connectionPool?.evictAll()
        }
    }

    private fun notesEpubFixture(file: File): File {
        val entries = linkedMapOf(
            "mimetype" to "application/epub+zip",
            "META-INF/container.xml" to """
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container" version="1.0">
                <rootfiles><rootfile full-path="book.opf" media-type="application/oebps-package+xml"/></rootfiles>
                </container>
            """.trimIndent(),
            "book.opf" to """
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">
                <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                <dc:identifier id="id">${UUID.randomUUID()}</dc:identifier><dc:title>EPUB 批注原文范围验收</dc:title>
                <dc:language>zh-CN</dc:language></metadata><manifest>
                <item id="body" href="chapter.xhtml" media-type="application/xhtml+xml"/>
                </manifest><spine><itemref idref="body"/></spine></package>
            """.trimIndent(),
            "chapter.xhtml" to """
                <html xmlns="http://www.w3.org/1999/xhtml"><head><title>正文</title></head><body>
                <p id="start">神羊阅读全资源验收第一章开始。选择这段文字😀完成跨端批注。</p>
                <p id="next">后续正文，用于验证原始资源和段内字符坐标。</p></body></html>
            """.trimIndent(),
        )
        ZipOutputStream(file.outputStream()).use { zip ->
            entries.forEach { (name, text) ->
                val bytes = text.toByteArray(Charsets.UTF_8)
                val entry = ZipEntry(name)
                if (name == "mimetype") {
                    entry.method = ZipEntry.STORED
                    entry.size = bytes.size.toLong()
                    entry.crc = CRC32().apply { update(bytes) }.value
                }
                zip.putNextEntry(entry)
                zip.write(bytes)
                zip.closeEntry()
            }
        }
        return file
    }

    private fun httpClient(cookies: CookieJar = CookieJar.NO_COOKIES) = OkHttpClient.Builder().cookieJar(cookies)
        .dns(Dns { listOf(InetAddress.getByName("127.0.0.1")) }).build()
}
