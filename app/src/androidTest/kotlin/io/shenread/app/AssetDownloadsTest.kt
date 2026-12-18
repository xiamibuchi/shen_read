@file:Suppress("MagicNumber")

package io.shenread.app

import android.content.Context
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.*
import io.shenread.core.contracts.source.SourceParser
import io.shenread.core.data.download.*
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.database.ShenReadDatabase
import io.shenread.core.database.entity.DownloadTaskEntity
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList

@EntryPoint
@InstallIn(SingletonComponent::class)
interface AssetTestDependencies {
    fun records(): io.shenread.core.database.dao.DownloadTaskDao
    fun scheduler(): AssetDownloadScheduler
    fun runner(): AssetDownloadRunner
    fun books(): BookRepository
    fun sources(): BookSourceRepository
    fun chapters(): ChapterRepository
    fun parser(): SourceParser
    fun media(): AdaptiveMediaDownloader
}

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltAndroidTest
class AssetDownloadsTest {
    @get:Rule val hilt = HiltAndroidRule(this)
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val dependencies get() = EntryPointAccessors.fromApplication(context, AssetTestDependencies::class.java)

    private fun runner(db: ShenReadDatabase) = AssetDownloadRunner(
        db.downloadTaskDao(),
        DirectFileDownloader(),
        dependencies.media(),
        dependencies.books(),
        dependencies.sources(),
        dependencies.chapters(),
        dependencies.parser(),
        DownloadFiles(context),
        DownloadExecutionLimiter(),
        javax.inject.Provider { error("This fixture only executes ordinary file and media transfers") },
    )

    private val scheduled = mutableListOf<Long>()
    private val scheduler = object : AssetDownloadScheduler {
        override fun schedule(id: Long, userInitiated: Boolean) {
            scheduled.add(id)
        }
        override fun cancel(id: Long) {
            scheduled.remove(id)
        }
    }

    private fun manager(db: ShenReadDatabase, runner: AssetDownloadRunner) = BookAssetDownloads(
        context,
        dependencies.books(),
        dependencies.sources(),
        db.downloadTaskDao(),
        runner,
        scheduler,
        dependencies.chapters(),
    )

    @Test fun legacyPartialNamesMigrateWithoutConfusingARealDownloadPartFile() = runBlocking {
        hilt.inject()
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        val transfer = runner(db)
        val id = db.downloadTaskDao().insert(task("https://example.com/legacy.bin").copy(state = "PAUSED"))
        try {
            val record = db.downloadTaskDao().get(id)!!
            val partial = transfer.partial(record)
            partial.parentFile!!.mkdirs()
            val legacy = java.io.File(partial.parentFile, record.fileName + ".part").apply { writeText("legacy") }
            assertEquals("legacy", transfer.partial(record).readText())
            assertFalse(legacy.exists())
            val reserved = record.copy(fileName = "download.part")
            assertNotEquals(transfer.completed(reserved), transfer.partial(reserved))
            assertFalse(transfer.completed(record).exists())
        } finally {
            transfer.partial(db.downloadTaskDao().get(id)!!).delete()
            db.close()
        }
    }

    @Test fun systemQueueRefillsBeyondItsSubmissionLimit() = runBlocking {
        org.junit.Assume.assumeTrue(android.os.Build.VERSION.SDK_INT >= 34)
        hilt.inject()
        initializeTestWorkManager(context)
        val records = dependencies.records()
        val scheduler = dependencies.scheduler()
        val ids = mutableListOf<Long>()
        AssetFixtureServer().use { server ->
            androidx.test.core.app.ActivityScenario.launch(MainActivity::class.java).use {
                try {
                    repeat(12) { index ->
                        val id = records.insert(task(server.base + "/queue.bin?index=" + index).copy(id = 0))
                        ids.add(id)
                        scheduler.schedule(id)
                    }
                    withTimeout(120_000) {
                        while (ids.any { records.get(it)?.state != "COMPLETED" }) delay(100)
                    }
                    ids.forEach { id ->
                        val task = checkNotNull(records.get(id))
                        assertArrayEquals(server.payload, dependencies.runner().completed(task).readBytes())
                    }
                } finally {
                    ids.forEach { id ->
                        records.cancel(id)
                        scheduler.cancel(id)
                        dependencies.runner().stop(id)
                        records.get(id)?.let { task -> dependencies.runner().completed(task).delete() }
                        records.delete(id)
                    }
                }
            }
        }
    }

    @Test fun pausedDownloadSurvivesDatabaseReopenAndResumesOnlyMissingBytes() = runBlocking {
        hilt.inject()
        val dbName = "asset-pause-test.db"
        context.deleteDatabase(dbName)
        AssetFixtureServer().use { server ->
            var db = Room.databaseBuilder(context, ShenReadDatabase::class.java, dbName).build()
            var transfer = runner(db)
            val id = db.downloadTaskDao().insert(task(server.base + "/slow.bin"))
            try {
                val job = launch(Dispatchers.IO) { transfer.run(id) }
                waitFor { (db.downloadTaskDao().get(id)?.downloaded ?: 0) > 0 }
                manager(db, transfer).pause(id)
                job.join()
                assertEquals("PAUSED", db.downloadTaskDao().get(id)?.state)
                val length = transfer.partial(checkNotNull(db.downloadTaskDao().get(id))).length()
                assertTrue(length in 1 until server.payload.size)
                db.close()
                db = Room.databaseBuilder(context, ShenReadDatabase::class.java, dbName).build()
                transfer = runner(db)
                assertEquals("PAUSED", db.downloadTaskDao().get(id)?.state)
                manager(db, transfer).recover()
                assertTrue(scheduled.isEmpty())
                manager(db, transfer).resume(id)
                assertEquals(listOf(id), scheduled)
                transfer.run(id)
                val completed = checkNotNull(db.downloadTaskDao().get(id))
                assertEquals("COMPLETED", completed.state)
                assertArrayEquals(server.payload, transfer.completed(completed).readBytes())
                assertTrue(server.ranges.any { it == "bytes=$length-" })
            } finally {
                transfer.stop(id)
                db.close()
                context.deleteDatabase(dbName)
            }
        }
    }

    @Test fun systemInterruptionRetainsRetryBudgetAndCheckpoint() = runBlocking {
        hilt.inject()
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        AssetFixtureServer().use { server ->
            val transfer = runner(db)
            val id = db.downloadTaskDao().insert(task(server.base + "/slow.bin").copy(retries = 2))
            try {
                val job = launch(Dispatchers.IO) { transfer.run(id) }
                waitFor { (db.downloadTaskDao().get(id)?.downloaded ?: 0) > 0 }
                job.cancelAndJoin()
                val interrupted = checkNotNull(db.downloadTaskDao().get(id))
                assertEquals("WAITING", interrupted.state)
                assertEquals(2, interrupted.retries)
                assertTrue(transfer.partial(interrupted).length() > 0)
                transfer.run(id)
                assertEquals("COMPLETED", db.downloadTaskDao().get(id)?.state)
            } finally {
                transfer.stop(id)
                db.close()
            }
        }
    }

    @Test fun hlsAndDashDownloadAllRequiredResourcesThenPlayWithoutTheServer() = runBlocking {
        hilt.inject()
        for (path in listOf("hls/video.m3u8", "dash/audio.mpd", "hls/master.m3u8")) {
            val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
            val server = AssetFixtureServer()
            val transfer = runner(db)
            val mime = if (path.endsWith("m3u8")) "application/x-mpegURL" else "application/dash+xml"
            val record = task(server.base + "/" + path).copy(kind = "ADAPTIVE", mimeType = mime, quality = 144)
            val id = db.downloadTaskDao().insert(record)
            try {
                withTimeout(30_000) { transfer.run(id) }
                val saved = checkNotNull(db.downloadTaskDao().get(id))
                assertEquals(saved.message, "COMPLETED", saved.state)
                assertTrue(saved.downloaded > 0)
                assertTrue(saved.streamKeys != null)
                if (path.endsWith("master.m3u8")) {
                    assertFalse(server.paths.any { it.contains("higher") })
                }
                server.close()
                withContext(Dispatchers.Main) {
                    val item = MediaItem.Builder().setUri(saved.url).setMimeType(mime)
                        .setStreamKeys(decodeStreamKeys(checkNotNull(saved.streamKeys))).build()
                    val factory = DefaultMediaSourceFactory(dependencies.media().dataSource(id))
                    val player = ExoPlayer.Builder(context).setMediaSourceFactory(factory).build()
                    try {
                        player.setMediaItem(item)
                        player.prepare()
                        player.play()
                        withTimeout(15_000) {
                            while (player.currentPosition < 800) {
                                check(player.playerError == null) { player.playerError.toString() }
                                delay(50)
                            }
                        }
                        player.seekTo(3000)
                        withTimeout(10_000) {
                            while (player.playbackState != Player.STATE_ENDED) {
                                check(player.playerError == null) { player.playerError.toString() }
                                delay(50)
                            }
                        }
                    } finally {
                        player.release()
                    }
                }
            } finally {
                transfer.stop(id)
                dependencies.media().remove(id)
                server.close()
                db.close()
            }
        }
    }

    @Test fun transientFailuresRetryButAnExpiredLinkIsRefreshedOnlyOnce() = runBlocking {
        hilt.inject()
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        AssetFixtureServer().use { server ->
            val transfer = runner(db)
            val retryId = db.downloadTaskDao().insert(task(server.base + "/retry.bin"))
            try {
                server.failuresRemaining = 2
                transfer.run(retryId)
                val recovered = checkNotNull(db.downloadTaskDao().get(retryId))
                assertEquals(recovered.message, "COMPLETED", recovered.state)
                assertEquals(2, recovered.retries)
                val book = Book(
                    BookId(server.base + "/book"), "链接刷新验收", "作者", server.base,
                    null, null, 0, 1, null, null, 0, type = BookType.FILE,
                )
                dependencies.books().upsert(book)
                try {
                    val rule = org.json.JSONObject().put("downloadUrls", "@js:'" + server.base + "/file.bin'")
                    val source = org.json.JSONObject().put("bookSourceUrl", server.base)
                        .put("bookSourceName", "下载测试").put("bookSourceType", 3).put("ruleBookInfo", rule)
                    dependencies.sources().import("[" + source + "]")
                    val chapter = BookChapter(book.id, 0, "文件", url = server.base + "/book")
                    dependencies.chapters().cacheChapters(book.id, listOf(chapter))
                    val id = db.downloadTaskDao().insert(
                        task(server.base + "/expired.bin")
                            .copy(
                                bookId = book.id.value,
                                chapterIndex = 0,
                                sourceSnapshot = AssetSourceSnapshot(
                                    book.origin,
                                    book.sourceBookUrl,
                                    chapter.url,
                                ).encode(),
                            ),
                    )
                    transfer.run(id)
                    val refreshed = checkNotNull(db.downloadTaskDao().get(id))
                    assertEquals(refreshed.message, "COMPLETED", refreshed.state)
                    assertEquals(1, refreshed.refreshes)
                    assertTrue(refreshed.url.endsWith("/file.bin"))
                    rule.put("downloadUrls", "@js:'" + server.base + "/expired.bin'")
                    source.put("ruleBookInfo", rule)
                    dependencies.sources().import("[" + source + "]")
                    val failed = db.downloadTaskDao().insert(
                        task(server.base + "/expired.bin?again=1")
                            .copy(
                                bookId = book.id.value,
                                chapterIndex = 0,
                                sourceSnapshot = AssetSourceSnapshot(
                                    book.origin,
                                    book.sourceBookUrl,
                                    chapter.url,
                                ).encode(),
                            ),
                    )
                    transfer.run(failed)
                    assertEquals("FAILED", db.downloadTaskDao().get(failed)?.state)
                    assertEquals(1, db.downloadTaskDao().get(failed)?.refreshes)
                } finally {
                    dependencies.books().remove(book.id)
                    dependencies.sources().delete(server.base)
                }
            } finally {
                transfer.stop(retryId)
                db.close()
            }
        }
    }

    @Test fun chapterHistorySharesDurableRecordsAndCannotUndoAPause() = runBlocking {
        hilt.inject()
        val db = Room.inMemoryDatabaseBuilder(context, ShenReadDatabase::class.java).build()
        try {
            val store = io.shenread.core.datastore.DownloadTaskStore(db.downloadTaskDao())
            val paused = io.shenread.core.datastore.StoppedDownload(
                java.util.UUID.randomUUID().toString(),
                true,
                4,
                10,
                0,
                "history-book",
                2,
                1,
            )
            store.save(paused)
            store.record(listOf(paused.copy(paused = false, state = "RUNNING")))
            assertEquals("PAUSED", store.history.first().getValue(paused.id).state)
            store.save(paused.copy(paused = false, state = "CANCELLED"))
            store.record(listOf(paused))
            assertEquals("CANCELLED", store.history.first().getValue(paused.id).state)
            store.save(paused)
            store.record(listOf(paused.copy(paused = false, state = "CANCELLED")))
            assertEquals("PAUSED", store.history.first().getValue(paused.id).state)
            store.record(listOf(paused.copy(paused = false, state = "COMPLETED", completed = 10)))
            assertTrue(store.stopped.first().isEmpty())
            assertEquals("COMPLETED", store.history.first().getValue(paused.id).state)
            store.record(listOf(paused.copy(paused = false, state = "RUNNING")))
            assertEquals("COMPLETED", store.history.first().getValue(paused.id).state)
            store.delete(paused.bookUrl, setOf(paused.id))
            store.record(listOf(paused))
            assertTrue(store.history.first().isEmpty())
            assertEquals(setOf(paused.id), store.deletedIds.first())
            val replacement = paused.copy(id = java.util.UUID.randomUUID().toString(), startedAt = 2)
            store.record(listOf(replacement))
            assertEquals(replacement.id, store.history.first().values.single().id)
        } finally {
            db.close()
        }
    }

    private fun task(url: String) = DownloadTaskEntity(
        id = System.nanoTime(),
        identity = url,
        bookId = "asset-test",
        chapterIndex = null,
        title = "下载验收",
        url = url,
        fileName = "fixture.bin",
    )

    private suspend fun waitFor(condition: suspend () -> Boolean) = withTimeout(15_000) {
        while (!condition()) delay(30)
    }
}

internal class AssetFixtureServer(private val extraResources: Map<String, ByteArray> = emptyMap()) : java.io.Closeable {
    private val server = ServerSocket(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val base = "http://127.0.0.1:" + server.localPort
    val payload = ByteArray(2 * 1024 * 1024) { (it % 251).toByte() }
    val ranges = CopyOnWriteArrayList<String>()
    val paths = CopyOnWriteArrayList<String>()

    @Volatile var failuresRemaining = 0
    init {
        scope.launch {
            while (isActive) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                launch {
                    runCatching {
                        socket.use {
                            val input = it.getInputStream().bufferedReader()
                            val request = input.readLine().orEmpty()
                            val path = request.substringAfter(' ').substringBefore(' ').substringBefore('?')
                            paths.add(path)
                            val headers = generateSequence { input.readLine()?.takeIf(String::isNotEmpty) }.toList()
                            val range = headers.firstOrNull {
                                it.startsWith("Range:", true)
                            }?.substringAfter(':')?.trim()
                            if (range != null) ranges.add(range)
                            val failed = path == "/expired.bin" || (path == "/retry.bin" && failuresRemaining-- > 0)
                            if (failed) {
                                val status = if (path == "/expired.bin") "403 Forbidden" else "503 Service Unavailable"
                                it.getOutputStream().write(
                                    (
                                        "HTTP/1.1 $status\r\nContent-Length: 0\r\n" +
                                            "Connection: close\r\n\r\n"
                                        ).toByteArray(),
                                )
                                return@use
                            }
                            val data = extraResources[path] ?: if (path.endsWith(".bin")) {
                                payload
                            } else if (path == "/book") {
                                "fixture".toByteArray()
                            } else {
                                val assets = InstrumentationRegistry.getInstrumentation().context.assets
                                assets.open("download-fixtures" + path).use { file -> file.readBytes() }
                            }
                            val offset = range?.substringAfter("bytes=")?.substringBefore('-')?.toIntOrNull() ?: 0
                            val mime = when {
                                path.endsWith("m3u8") -> "application/x-mpegURL"
                                path.endsWith("mpd") -> "application/dash+xml"
                                path.endsWith("ts") -> "video/mp2t"
                                else -> "application/octet-stream"
                            }
                            val status = if (offset > 0) "206 Partial Content" else "200 OK"
                            val head = "HTTP/1.1 $status\r\nContent-Length: " + (data.size - offset) +
                                "\r\nContent-Type: $mime\r\nETag: \"fixture\"\r\nConnection: close\r\n" +
                                (
                                    if (offset >
                                        0
                                    ) {
                                        "Content-Range: bytes $offset-" + (data.size - 1) + "/" + data.size + "\r\n"
                                    } else {
                                        ""
                                    }
                                    ) +
                                "\r\n"
                            val out = it.getOutputStream()
                            out.write(head.toByteArray())
                            var position = offset
                            while (position < data.size) {
                                val length = minOf(8192, data.size - position)
                                out.write(data, position, length)
                                out.flush()
                                position += length
                                if (path == "/slow.bin") delay(10)
                            }
                        }
                    }
                }
            }
        }
    }
    override fun close() {
        server.close()
        scope.cancel()
    }
}
