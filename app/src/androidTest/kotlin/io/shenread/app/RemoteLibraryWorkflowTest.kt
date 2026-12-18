package io.shenread.app

import android.content.Context
import android.graphics.pdf.PdfDocument
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.BookRepository
import io.shenread.core.data.repository.RemoteLibraryRepository
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.BookmarkEntity
import io.shenread.core.database.entity.ReadingPositionEntity
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.BookUrlMode
import io.shenread.core.model.book.LibraryServer
import io.shenread.feature.bookshelf.BookshelfScreen
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.net.ServerSocket
import java.net.Socket
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

@EntryPoint
@InstallIn(SingletonComponent::class)
interface LibraryWorkflowDependencies {
    fun runner(): io.shenread.core.data.download.AssetDownloadRunner
    fun libraryDownloads(): io.shenread.core.data.repository.BookAssetDownloads
    fun library(): RemoteLibraryRepository
    fun database(): ShenReadDatabase
    fun books(): BookRepository
}

@HiltAndroidTest
class RemoteLibraryWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun libraryInterruptionKeepsTheSharedFiniteRetryBudget(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, LibraryWorkflowDependencies::class.java)
        val library = deps.library()
        val records = deps.database().downloadTaskDao()
        NasFixture().use { fixture ->
            fixture.getFailures.set(100)
            val task = library.enqueueUrls(fixture.url + "retry.pdf", BookUrlMode.FILE).single()
            val id = library.transferId(task)
            try {
                val first = launch(Dispatchers.Default) { deps.runner().run(id) }
                withTimeout(5000) { while (records.get(id)?.retries != 1) delay(10) }
                first.cancelAndJoin()
                assertEquals("WAITING", records.get(id)!!.state)
                assertEquals(1, records.get(id)!!.retries)
                deps.runner().run(id)
                val failed = records.get(id)!!
                assertEquals("FAILED", failed.state)
                assertEquals(3, failed.retries)
                assertEquals(4, fixture.methods.count { it == "GET" })
                assertEquals(
                    io.shenread.core.model.book.LibraryTaskState.FAILED,
                    library.tasks.first().single { it.id == task }.state,
                )
                fixture.getFailures.set(0)
                library.retry(task)
                deps.runner().run(id)
                assertEquals("COMPLETED", records.get(id)!!.state)
                assertEquals(0, records.get(id)!!.retries)
            } finally {
                records.get(id)?.bookId?.takeIf { it.isNotBlank() }?.let {
                    deps.books().remove(io.shenread.core.model.book.BookId(it))
                }
                clearTasks(deps.database(), "unused", fixture.url)
            }
        }
    }

    @Test fun libraryPauseResumeUsesCommonCheckpointAndManagementControls(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, LibraryWorkflowDependencies::class.java)
        val library = deps.library()
        val records = deps.database().downloadTaskDao()
        NasFixture().use { fixture ->
            fixture.extraFiles["/dav/shared.txt"] = "第一章 共用下载\n正文内容。\n".repeat(8192).toByteArray()
            val task = library.enqueueUrls(fixture.url + "shared.txt", BookUrlMode.FILE).single()
            val id = library.transferId(task)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    activity.onActivity { screen ->
                        screen.setContent {
                            ShenReadTheme {
                                io.shenread.feature.bookshelf.downloads.DownloadsScreen(onBack = {})
                            }
                        }
                    }
                    // Existing download management recovers the same persisted transfer.
                    withTimeout(20_000) {
                        while (records.get(
                                id,
                            )?.state != "RUNNING" || !deps.runner().partial(records.get(id)!!).isFile ||
                            deps.runner().partial(records.get(id)!!).length() == 0L
                        ) {
                            delay(50)
                        }
                    }
                    deps.libraryDownloads().pause(id)
                    fixture.releaseDownload.countDown()
                    val paused = records.get(id)!!
                    val offset = deps.runner().partial(paused).length()
                    assertTrue(offset > 0)
                    assertEquals("PAUSED", paused.state)
                    assertEquals(task, deps.libraryDownloads().tasks.first().single { it.id == id }.libraryId)
                    activity.recreate()
                    assertEquals("PAUSED", records.get(id)!!.state)
                    deps.libraryDownloads().resume(id)
                    withTimeout(20_000) {
                        while (records.get(id)?.state !in listOf("WAITING_INPUT", "FAILED")) delay(50)
                    }
                    assertEquals(records.get(id)?.message, "WAITING_INPUT", records.get(id)?.state)
                    assertTrue(fixture.ranges.contains("bytes=$offset-"))
                    // Reattach the screen after recreation, then exercise the common filters and batch action.
                    activity.onActivity { screen ->
                        screen.setContent {
                            ShenReadTheme {
                                io.shenread.feature.bookshelf.downloads.DownloadsScreen(onBack = {})
                            }
                        }
                    }
                    compose.onNodeWithContentDescription("筛选").performClick()
                    compose.onNodeWithText("文件").performScrollTo().performClick()
                    compose.onNodeWithText("已完成").performScrollTo().performClick()
                    compose.onNodeWithContentDescription("关闭筛选").performClick()
                    compose.onNodeWithText(fixture.url + "shared.txt").assertDoesNotExist()
                    compose.onNodeWithContentDescription("筛选").performClick()
                    compose.onNodeWithText("等待中").performScrollTo().performClick()
                    compose.onNodeWithContentDescription("关闭筛选").performClick()
                    waitText("下载完成，等待导入确认")
                    screenshot(context, "common-download-library-workflow.png")
                    click("全选")
                    waitText("已选 1 个任务")
                    click("批量取消")
                    click("确认取消")
                    withTimeout(10_000) { while (records.get(id)?.state != "CANCELLED") delay(50) }
                    assertFalse(deps.runner().completed(records.get(id)!!).exists())
                }
            } finally {
                fixture.releaseDownload.countDown()
                deps.libraryDownloads().cancel(setOf(id))
                clearTasks(deps.database(), "unused", fixture.url)
            }
        }
    }

    @Test fun cancelledQueuedTaskDoesNotDownloadAndCanBeExplicitlyRetried(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, LibraryWorkflowDependencies::class.java)
        val library = deps.library()
        NasFixture().use { fixture ->
            val task = library.enqueueUrls(fixture.url + "cancel-test.pdf", BookUrlMode.FILE).single()
            try {
                deps.libraryDownloads().cancel(setOf(library.transferId(task)))
                deps.runner().run(library.transferId(task))
                assertEquals("CANCELLED", deps.database().downloadTaskDao().get(library.transferId(task))!!.state)
                assertFalse(library.pending().contains(task))
                assertTrue(fixture.methods.isEmpty())
                library.retry(task)
                deps.runner().run(library.transferId(task))
                assertEquals("COMPLETED", deps.database().remoteLibraryDao().task(task)!!.state)
            } finally {
                deps.database().remoteLibraryDao().task(task)?.bookId?.let {
                    deps.books().remove(io.shenread.core.model.book.BookId(it))
                }
                clearTasks(deps.database(), "unused", fixture.url)
            }
        }
    }

    @Suppress("LongMethod") // Exercise the entire download/update/rollback lifecycle against one isolated NAS fixture.
    @Test
    fun authenticatedReadonlyLibraryDeduplicatesAndUpdatesWithoutLosingBookIdentity(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, LibraryWorkflowDependencies::class.java)
        val library = deps.library()
        val db = deps.database()
        val serverId = "workflow-" + UUID.randomUUID()
        val imported = mutableSetOf<String>()
        NasFixture().use { fixture ->
            library.accounts.save(LibraryServer(serverId, "NAS流程验收", fixture.url, "reader", allowHttp = true), "secret")
            try {
                val rows = library.browse(serverId)
                assertEquals(setOf("book.pdf", "folder/", "broken.txt"), rows.map { it.path }.toSet())
                assertFalse(fixture.methods.contains("MKCOL"))
                val first = library.enqueue(serverId, rows.filter { it.path == "book.pdf" }).single()
                deps.runner().run(library.transferId(first))
                val task = db.remoteLibraryDao().task(first)!!
                assertEquals(task.message, "COMPLETED", task.state)
                val id = task.bookId!!
                imported += id
                val duplicate = library.enqueueUrls(fixture.url + "book.pdf", BookUrlMode.FILE).single()
                deps.runner().run(library.transferId(duplicate))
                assertEquals(id, db.remoteLibraryDao().task(duplicate)!!.bookId)
                val nested = library.browse(serverId, "folder/").single()
                val other = library.enqueue(serverId, listOf(nested)).single()
                deps.runner().run(library.transferId(other))
                if (db.remoteLibraryDao().task(other)!!.state == "WAITING_INPUT") {
                    library.resolveConflict(other) { _, _, _ ->
                        io.shenread.core.model.book.BookIntakeChoice(
                            io.shenread.core.model.book.BookIntakeAction.COEXIST,
                        )
                    }
                }
                val otherId = db.remoteLibraryDao().task(other)!!.bookId!!
                imported += otherId
                assertNotEquals(id, otherId)
                db.bookDao().upsert(db.bookDao().getByUrl(id)!!.copy(name = "自定义书名", groupId = 12))
                val locator = org.json.JSONObject().put("revision", "old").put("offset", 0)
                    .put("chapterIndex", 0).put("resource", "pdf").put("pageId", "pdf-page:0")
                    .put("quote", "").put("before", "").put("after", "")
                    .put("endQuote", "").put("endBefore", "").put("endAfter", "").toString()
                db.localDocumentDao().savePosition(ReadingPositionEntity(id, locator))
                db.bookmarkDao().insert(BookmarkEntity(bookUrl = id, chapterIndex = 0, chapterTitle = "原书签"))
                val oldHash = db.localPublicationDao().get(id)!!.rawHash
                fixture.version.set("2")
                fixture.mainPdf.set("broken PDF".toByteArray())
                val bad = library.enqueue(
                    serverId,
                    library.browse(serverId).filter {
                        it.path == "book.pdf"
                    },
                    true,
                ).single()
                deps.runner().run(library.transferId(bad))
                assertEquals("FAILED", db.downloadTaskDao().get(library.transferId(bad))!!.state)
                assertEquals(oldHash, db.localPublicationDao().get(id)!!.rawHash)
                assertEquals(locator, db.localDocumentDao().position(id)!!.locatorJson)
                fixture.version.set("3")
                fixture.mainPdf.set(pdf("updated original"))
                val update = library.enqueue(
                    serverId,
                    library.browse(serverId).filter {
                        it.path == "book.pdf"
                    },
                    true,
                ).single()
                deps.runner().run(library.transferId(update))
                assertEquals(
                    db.remoteLibraryDao().task(update)!!.message,
                    "COMPLETED",
                    db.remoteLibraryDao().task(update)!!.state,
                )
                assertEquals(id, db.remoteLibraryDao().task(update)!!.bookId)
                assertEquals("自定义书名", db.bookDao().getByUrl(id)!!.name)
                assertEquals(12L, db.bookDao().getByUrl(id)!!.groupId)
                assertNotEquals(oldHash, db.localPublicationDao().get(id)!!.rawHash)
                assertEquals("原书签", db.bookmarkDao().getByBook(id).single().chapterTitle)
                assertTrue(db.localDocumentDao().position(id)!!.locatorJson.contains("pdf-page:0"))
                assertEquals(id, db.remoteLibraryDao().link(serverId, "book.pdf")!!.bookId)
                val upload = library.enqueueUpload(serverId, "", id, "uploaded.pdf", false)
                deps.runner().run(library.transferId(upload))
                assertEquals("COMPLETED", db.remoteLibraryDao().task(upload)!!.state)
                assertArrayEquals(fixture.mainPdf.get(), fixture.extraFiles["/dav/uploaded.pdf"])
                val conflict = library.enqueueUpload(serverId, "", otherId, "uploaded.pdf", false)
                deps.runner().run(library.transferId(conflict))
                assertEquals("FAILED", db.downloadTaskDao().get(library.transferId(conflict))!!.state)
                val replace = library.enqueueUpload(serverId, "", otherId, "uploaded.pdf", true)
                deps.runner().run(library.transferId(replace))
                assertEquals("COMPLETED", db.remoteLibraryDao().task(replace)!!.state)
                val archiveBytes = ByteArrayOutputStream().use { output ->
                    java.util.zip.ZipOutputStream(output).use { zip ->
                        listOf(
                            "folder/a.pdf" to fixture.mainPdf.get(),
                            "b.pdf" to fixture.extraFiles["/dav/uploaded.pdf"]!!,
                        )
                            .forEach { (name, bytes) ->
                                zip.putNextEntry(java.util.zip.ZipEntry(name))
                                zip.write(bytes)
                                zip.closeEntry()
                            }
                    }
                    output.toByteArray()
                }
                fixture.extraFiles["/dav/bundle.zip"] = archiveBytes
                val bundle = io.shenread.core.model.book.LibraryEntry(
                    "bundle.zip",
                    "bundle.zip",
                    false,
                    archiveBytes.size.toLong(),
                    etag = "\"3\"",
                )
                val bundleTask = library.enqueue(serverId, listOf(bundle)).single()
                deps.runner().run(library.transferId(bundleTask))
                assertEquals("WAITING_INPUT", db.remoteLibraryDao().task(bundleTask)!!.state)
                assertEquals(setOf("folder/a.pdf", "b.pdf"), library.archiveChoices(bundleTask).toSet())
                val members = library.selectArchive(bundleTask, setOf("folder/a.pdf", "b.pdf"))
                members.forEach { deps.runner().run(library.transferId(it)) }
                assertTrue(members.all { db.remoteLibraryDao().task(it)!!.state == "COMPLETED" })
                assertEquals(2, db.remoteLibraryDao().links(serverId, "bundle.zip").size)
                library.accounts.save(
                    LibraryServer(serverId, "NAS流程验收", fixture.url, "reader", allowHttp = true),
                    "wrong",
                )
                assertTrue(runCatching { library.browse(serverId) }.exceptionOrNull()!!.message!!.contains("认证"))
            } finally {
                library.accounts.delete(serverId)
                imported.forEach { deps.books().remove(io.shenread.core.model.book.BookId(it)) }
                clearTasks(db, serverId, fixture.url)
            }
        }
    }

    @Test fun shelfEntriesAndMultilineImportShowPerItemResultsAndEncodingConfirmation(): Unit = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, LibraryWorkflowDependencies::class.java)
        val serverId = "ui-" + UUID.randomUUID()
        NasFixture().use { fixture ->
            deps.library().accounts.save(
                LibraryServer(serverId, "界面验收NAS", fixture.url, "reader", allowHttp = true),
                "secret",
            )
            try {
                ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                    val dark = androidx.compose.runtime.mutableStateOf(false)
                    scenario.onActivity { activity ->
                        activity.setContent {
                            ShenReadTheme(darkTheme = dark.value, dynamicColor = false) {
                                BookshelfScreen({}, {}, {})
                            }
                        }
                    }
                    compose.onNodeWithContentDescription("更多操作", useUnmergedTree = true).performClick()
                    compose.onNodeWithText("网址加书").performClick()
                    compose.onNodeWithTag("library-url-input").performTextInput(fixture.url + "plain.txt\ninvalid-url")
                    compose.onNodeWithText("开始添加").performClick()
                    compose.onNodeWithTag("library-list").performScrollToNode(hasText("确认编码并导入"))
                    waitText("确认编码并导入")
                    compose.onNodeWithText("确认编码并导入").performClick()
                    waitText("文本编码与预览")
                    compose.onNode(hasText("确认") and hasClickAction()).performClick()
                    compose.waitUntil(20_000) {
                        runBlocking {
                            deps.database().remoteLibraryDao().observeTasks().first().any {
                                it.input == fixture.url + "plain.txt" && it.state == "COMPLETED"
                            }
                        }
                    }
                    waitText("已导入《plain》")
                    screenshot(context, "remote-library-url-workflow.png")
                    compose.onNodeWithContentDescription("返回").performClick()
                    compose.waitUntil(5000) {
                        compose.onAllNodesWithContentDescription("更多操作", useUnmergedTree = true)
                            .fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithContentDescription("更多操作", useUnmergedTree = true).performClick()
                    compose.onNodeWithText("远程书库").performClick()
                    compose.onNodeWithText("选择书库").performClick()
                    compose.onNodeWithText("界面验收NAS").performClick()
                    waitText("book.pdf")
                    compose.onNodeWithText("目录 · folder").performClick()
                    waitText("folder/")
                    compose.onNodeWithText("上一级").performClick()
                    waitText("broken.txt")
                    screenshot(context, "remote-library-nas-workflow.png")
                    scenario.onActivity { activity ->
                        dark.value = true
                        androidx.core.view.WindowCompat.getInsetsController(activity.window, activity.window.decorView)
                            .isAppearanceLightStatusBars = false
                    }
                    compose.waitForIdle()
                    screenshot(context, "remote-library-nas-dark-workflow.png")
                }
            } finally {
                val tasks = deps.database().remoteLibraryDao().observeTasks().first().filter {
                    it.input.startsWith(fixture.url)
                }
                tasks.mapNotNull {
                    it.bookId
                }.distinct().forEach { deps.books().remove(io.shenread.core.model.book.BookId(it)) }
                deps.library().accounts.delete(serverId)
                clearTasks(deps.database(), serverId, fixture.url)
            }
        }
    }

    private fun waitText(text: String) = compose.waitUntil(20_000) {
        compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
    }

    private fun click(text: String) {
        waitText(text)
        compose.onNodeWithText(text).performClick()
    }

    private fun screenshot(context: Context, name: String) {
        val bitmap = InstrumentationRegistry.getInstrumentation().uiAutomation.takeScreenshot()
        File(context.getExternalFilesDir(null), name).outputStream().use {
            bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
        }
        bitmap.recycle()
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        automation.executeShellCommand("mkdir -p /data/local/tmp/shenread-library-tests").use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
        val source = File(context.getExternalFilesDir(null), name).absolutePath
        automation.executeShellCommand("cp $source /data/local/tmp/shenread-library-tests/$name").use { descriptor ->
            android.os.ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { it.readBytes() }
        }
    }

    private suspend fun clearTasks(database: ShenReadDatabase, server: String, prefix: String) {
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM download_tasks WHERE identity IN (SELECT 'library:' || id FROM library_tasks " +
                "WHERE serverId = ? OR input LIKE ? OR input = 'invalid-url')",
            arrayOf(server, "$prefix%"),
        )
        database.openHelper.writableDatabase.execSQL(
            "DELETE FROM library_tasks WHERE serverId = ? OR input LIKE ? OR input = 'invalid-url'",
            arrayOf(server, "$prefix%"),
        )
    }

    private class NasFixture : AutoCloseable {
        private val server = ServerSocket(0)
        val url = "http://127.0.0.1:${server.localPort}/dav/"
        val methods = CopyOnWriteArrayList<String>()
        val version = AtomicReference("1")
        val mainPdf = AtomicReference(pdf("first original"))
        private val otherPdf = pdf("same name different original")
        val extraFiles = java.util.concurrent.ConcurrentHashMap<String, ByteArray>()
        val ranges = CopyOnWriteArrayList<String>()
        val getFailures = java.util.concurrent.atomic.AtomicInteger(0)
        val releaseDownload = java.util.concurrent.CountDownLatch(1)
        private val firstSharedDownload = java.util.concurrent.atomic.AtomicBoolean(true)
        private val runner = thread(isDaemon = true) {
            while (!server.isClosed) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { socket.use { runCatching { serve(it) } } }
            }
        }

        // Deterministic protocol fixture, including deliberately stalled responses and conditional writes.
        @Suppress("CyclomaticComplexMethod", "CognitiveComplexMethod", "LongMethod", "ReturnCount")
        private fun serve(socket: Socket) {
            socket.soTimeout = 5000
            val input = socket.getInputStream()
            fun line(): String {
                val out = ByteArrayOutputStream()
                while (true) {
                    val byte = input.read()
                    if (byte < 0 ||
                        byte == 10
                    ) {
                        break
                    }
                    if (byte != 13) out.write(byte)
                }
                return out.toString("UTF-8")
            }
            val first = line().split(' ')
            if (first.size < 2) return
            val headers = linkedMapOf<String, String>()
            while (true) {
                val line = line()
                if (line.isEmpty()) break
                headers[line.substringBefore(':').lowercase()] = line.substringAfter(':').trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val requestBody = ByteArray(length)
            var offset = 0
            while (offset <
                length
            ) {
                val count = input.read(requestBody, offset, length - offset)
                if (count <
                    0
                ) {
                    break
                }
                offset += count
            }
            val method = first[0]
            val path = first[1]
            methods += method
            val bytes = extraFiles[path] ?: if (path.contains("folder/book.pdf")) otherPdf else mainPdf.get()
            if (method == "GET" && getFailures.getAndUpdate { (it - 1).coerceAtLeast(0) } > 0) {
                respond(socket, 503, ByteArray(0), extra = "Retry-After: 1\r\n")
                return
            }
            if (method == "GET" && path.endsWith("shared.txt")) {
                val range = headers["range"]
                range?.let { ranges += it }
                val start = range?.removePrefix("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                if (firstSharedDownload.getAndSet(false)) {
                    socket.getOutputStream().apply {
                        write(
                            (
                                "HTTP/1.1 200 OK\r\nContent-Type: text/plain\r\nContent-Length: ${bytes.size}\r\n" +
                                    "ETag: \"1\"\r\nConnection: close\r\n\r\n"
                                ).toByteArray(),
                        )
                        write(bytes, 0, 1024)
                        flush()
                        releaseDownload.await(20, java.util.concurrent.TimeUnit.SECONDS)
                        write(bytes, 1024, bytes.size - 1024)
                    }
                } else {
                    val extra =
                        "ETag: \"1\"\r\n" +
                            if (start > 0) "Content-Range: bytes $start-${bytes.size - 1}/${bytes.size}\r\n" else ""
                    respond(
                        socket,
                        if (start >
                            0
                        ) {
                            206
                        } else {
                            200
                        },
                        bytes.copyOfRange(start, bytes.size),
                        "text/plain",
                        extra,
                    )
                }
                return
            }
            if (method == "PROPFIND" && headers["authorization"] != "Basic cmVhZGVyOnNlY3JldA==") {
                respond(socket, 401, ByteArray(0), extra = "WWW-Authenticate: Basic realm=\"nas\"\r\n")
                return
            }
            if (method == "PUT") {
                if (extraFiles.containsKey(path) && headers["if-none-match"] == "*") {
                    respond(socket, 412, ByteArray(0))
                } else {
                    extraFiles[path] = requestBody
                    respond(socket, 201, ByteArray(0))
                }
                return
            }
            if (method == "PROPFIND" &&
                path !in setOf("/dav/", "/dav/folder/", "/dav/book.pdf", "/dav/folder/book.pdf", "/dav/broken.txt") &&
                !extraFiles.containsKey(path)
            ) {
                respond(socket, 404, ByteArray(0))
                return
            }
            if (method == "PROPFIND") {
                val items = when (path) {
                    "/dav/" -> item("book.pdf", false, bytes.size) + item("folder/", true, 0) +
                        item("broken.txt", false, 5)

                    "/dav/folder/" -> item("folder/book.pdf", false, otherPdf.size)

                    else -> item(path.removePrefix("/dav/"), false, bytes.size)
                }
                respond(socket, 207, ("<d:multistatus xmlns:d='DAV:'>$items</d:multistatus>").toByteArray())
            } else if (path.endsWith("plain.txt")) {
                respond(socket, 200, "第一章 测试\n这是远程导入正文。\n".toByteArray(), "text/plain")
            } else if (path.endsWith("broken.txt")) {
                respond(socket, 200, "<html>login</html>".toByteArray(), "text/html")
            } else {
                respond(socket, 200, bytes, "application/pdf")
            }
        }

        private fun item(path: String, folder: Boolean, size: Int) =
            "<d:response><d:href>/dav/$path</d:href><d:propstat><d:prop>" +
                "<d:resourcetype>${if (folder) "<d:collection/>" else ""}</d:resourcetype>" +
                "<d:getcontentlength>$size</d:getcontentlength><d:getetag>\"${version.get()}\"</d:getetag>" +
                "</d:prop><d:status>HTTP/1.1 200 OK</d:status></d:propstat></d:response>"
        private fun respond(
            socket: Socket,
            code: Int,
            bytes: ByteArray,
            mime: String = "application/xml",
            extra: String = "",
        ) {
            socket.getOutputStream().apply {
                val head = "HTTP/1.1 $code Status\r\nContent-Type: $mime\r\nContent-Length: ${bytes.size}\r\n" +
                    "${extra}Connection: close\r\n\r\n"
                write(head.toByteArray())
                write(bytes)
                flush()
            }
        }
        override fun close() {
            server.close()
            runner.join(1000)
        }
    }

    private companion object {
        fun pdf(text: String): ByteArray {
            val document = PdfDocument()
            try {
                val page = document.startPage(PdfDocument.PageInfo.Builder(300, 400, 1).create())
                page.canvas.drawText(text, 10f, 40f, android.graphics.Paint())
                document.finishPage(page)
                return ByteArrayOutputStream().use {
                    document.writeTo(it)
                    it.toByteArray()
                }
            } finally {
                document.close()
            }
        }
    }
}
