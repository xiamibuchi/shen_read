// Small fixed times, ports and PCM header fields are part of the test fixture.
@file:Suppress("MagicNumber")

package io.shenread.app

import android.content.Context
import android.content.Intent
import androidx.activity.compose.setContent
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.lifecycle.Lifecycle
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.EntryPoint
import dagger.hilt.InstallIn
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import dagger.hilt.components.SingletonComponent
import io.shenread.core.contracts.repository.*
import io.shenread.core.data.repository.BookAssetDownloads
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.*
import io.shenread.core.ui.component.bookImages
import io.shenread.feature.reader.media.BookMediaService
import io.shenread.feature.reader.navigation.ReaderRoute
import io.shenread.feature.reader.navigation.readerScreen
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.nio.ByteOrder

@EntryPoint
@InstallIn(SingletonComponent::class)
interface BookTypeTestDependencies {
    fun downloadRecords(): io.shenread.core.database.dao.DownloadTaskDao
    fun storage(): StorageRepository
    fun images(): BookImageRepository
    fun books(): BookRepository
    fun sources(): BookSourceRepository
    fun chapters(): ChapterRepository
    fun positions(): LocalBookRepository
    fun downloads(): BookAssetDownloads
}

/** Local HTTP fixtures exercise real Room, source parsing, Media3 and the app-owned download queue. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
@HiltAndroidTest
class BookTypeIntegrationTest {
    @get:Rule(order = 1)
    val imageCompose = createEmptyComposeRule()

    @Test
    fun encryptedSourceImagesOpenFromCacheAfterServerStopsWithoutChangingProgress() = runBlocking {
        val settings = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java).settings()
        val original = settings.settings.first()
        try {
            for (effect in listOf(
                io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL,
                io.shenread.core.model.settings.ReaderPageTurnEffect.COVER,
            )) {
                settings.update(io.shenread.core.model.settings.ReaderSettings(pageTurnEffect = effect))
                FixtureServer().use { server ->
                    val book = seed(server, BookType.IMAGE, encrypted = true)
                    try {
                        ActivityScenario.launch(MainActivity::class.java).use { activity ->
                            activity.onActivity { host ->
                                host.setContent {
                                    ShenReadTheme {
                                        NavHost(
                                            rememberNavController(),
                                            startDestination = ReaderRoute(book.id.value),
                                        ) {
                                            readerScreen(onOpenReplaceRules = {})
                                        }
                                    }
                                }
                            }
                            imageCompose.waitUntil(20_000) { hasImagePixels() }
                            imageCompose.waitUntil(15_000) {
                                runBlocking {
                                    dependencies.positions().position(book.id) !=
                                        null
                                }
                            }
                            delay(800)
                            val before = dependencies.positions().position(book.id)!!
                            server.close()
                            imageCompose.onAllNodesWithContentDescription("第 1 张")[0].performTouchInput { longClick() }
                            imageCompose.waitUntil(15_000) {
                                imageCompose.onAllNodesWithTag("reader-image-open").fetchSemanticsNodes().any {
                                    !it.config.contains(androidx.compose.ui.semantics.SemanticsProperties.Disabled)
                                }
                            }
                            imageCompose.onNodeWithTag("reader-image-open").performClick()
                            imageCompose.waitUntil(15_000) {
                                imageCompose.onAllNodesWithTag("reader-image-ready").fetchSemanticsNodes().isNotEmpty()
                            }
                            imageCompose.onNodeWithTag("reader-image-zoom").performTouchInput { doubleClick() }
                            imageCompose.onNodeWithTag("reader-image-close").performClick()
                            assertEquals(before, dependencies.positions().position(book.id))
                        }
                    } finally {
                        dependencies.books().remove(book.id)
                        dependencies.sources().delete(server.base)
                    }
                }
            }
        } finally {
            settings.update(original)
        }
    }

    @Test
    fun downloadedEncryptedMangaLoadsWithoutTheServerAndCanBeCleared() = runBlocking {
        FixtureServer().use { server ->
            val book = seed(server, BookType.IMAGE, encrypted = true)
            try {
                val work = androidx.work.OneTimeWorkRequestBuilder<io.shenread.sync.work.DownloadBookWorker>()
                    .setInputData(
                        androidx.work.workDataOf(
                            io.shenread.sync.work.DownloadBookWorker.KEY_BOOK_URL to book.id.value,
                        ),
                    )
                    .build()
                val manager = androidx.work.WorkManager.getInstance(context)
                manager.enqueue(work).result.get()
                val completed = withTimeout(20_000) {
                    var state = manager.getWorkInfoById(work.id).get()!!
                    while (!state.state.isFinished) {
                        delay(100)
                        state = manager.getWorkInfoById(work.id).get()!!
                    }
                    state
                }
                assertEquals(androidx.work.WorkInfo.State.SUCCEEDED, completed.state)
                assertEquals(3, completed.outputData.getInt(io.shenread.sync.work.DownloadBookWorker.KEY_COMPLETED, 0))
                assertEquals(0, completed.outputData.getInt(io.shenread.sync.work.DownloadBookWorker.KEY_FAILED, -1))
                val request = io.shenread.core.model.source.BookImageRequest(
                    "${server.base}/encrypted.png",
                    bookId = book.id,
                    isCover = false,
                )
                server.close()
                val image = dependencies.images().prepare(request)
                val bytes = dependencies.images().load(image)
                val bitmap = android.graphics.BitmapFactory.decodeByteArray(bytes, 0, bytes.size)
                assertNotNull(bitmap)
                assertEquals(android.graphics.Color.MAGENTA, bitmap.getPixel(0, 0))
                bitmap.recycle()
                assertTrue(dependencies.storage().snapshot().imageBytes > 0)
                dependencies.storage().clear(io.shenread.core.model.settings.StorageKind.IMAGES)
                assertTrue(runCatching { dependencies.images().load(image) }.isFailure)
                assertEquals(3, dependencies.chapters().observeChapters(book.id).first().size)
            } finally {
                dependencies.books().remove(book.id)
                dependencies.sources().delete(server.base)
            }
        }
    }

    @Test
    fun mediaCacheCanBeClearedDuringPlaybackAndPlaybackCanRestart() = runBlocking {
        FixtureServer().use { server ->
            val book = seed(server, BookType.AUDIO)
            try {
                ActivityScenario.launch(MainActivity::class.java).use {
                    instrumentation.runOnMainSync { BookMediaService.start(context, book.id.value, 0) }
                    withTimeout(15_000) {
                        while (BookMediaService.playback.value.body == null) delay(100)
                    }
                    delay(500)
                    assertNull(BookMediaService.playback.value.error)
                    dependencies.storage().clear(io.shenread.core.model.settings.StorageKind.MEDIA)
                    assertNull(BookMediaService.playback.value.bookId)
                    assertEquals(0L, dependencies.storage().snapshot().mediaBytes)
                    instrumentation.runOnMainSync { BookMediaService.start(context, book.id.value, 0) }
                    withTimeout(15_000) {
                        while (BookMediaService.playback.value.body == null) delay(100)
                    }
                    assertNull(BookMediaService.playback.value.error)
                }
            } finally {
                context.stopService(Intent(context, BookMediaService::class.java))
                dependencies.books().remove(book.id)
                dependencies.sources().delete(server.base)
            }
        }
    }

    @Test
    fun imageSourceRendersDecodedPixelsInTheReader() = runBlocking {
        FixtureServer().use { server ->
            val book = seed(server, BookType.IMAGE)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    activity.onActivity { host ->
                        host.setContent {
                            ShenReadTheme {
                                NavHost(rememberNavController(), startDestination = ReaderRoute(book.id.value)) {
                                    readerScreen(onOpenReplaceRules = {})
                                }
                            }
                        }
                    }
                    imageCompose.waitUntil(20_000) { hasImagePixels() }
                }
            } finally {
                dependencies.books().remove(book.id)
                dependencies.sources().delete(server.base)
            }
        }
    }

    @Test
    fun encryptedCoverDecodesAndRuleChangesInvalidateTheCache() = runBlocking {
        FixtureServer().use { server ->
            val source = org.json.JSONObject()
                .put("bookSourceUrl", server.base).put("bookSourceName", "封面解密测试")
                .put("header", org.json.JSONObject().put("Referer", "${server.base}/").toString())
                .put(
                    "coverDecodeJs",
                    "Packages.cn.hutool.crypto.SecureUtil.aes(java.strToBytes('0123456789abcdef')).decrypt(result);",
                )
                .put("ruleContent", org.json.JSONObject().put("imageDecode", "throw 'wrong rule';"))
            try {
                dependencies.sources().import("[$source]")
                val loader = coil3.SingletonImageLoader.get(context)
                val request = coil3.request.ImageRequest.Builder(context).data(
                    io.shenread.core.model.source.BookImageRequest("${server.base}/encrypted.png", server.base),
                ).size(320, 1200).build()
                val first = loader.execute(request)
                assertTrue(first.toString(), first is coil3.request.SuccessResult)
                assertEquals(320, first.image!!.width)
                assertEquals(1200, first.image!!.height)
                val second = loader.execute(request) as coil3.request.SuccessResult
                assertEquals(coil3.decode.DataSource.MEMORY_CACHE, second.dataSource)
                val diskLoader = coil3.ImageLoader.Builder(context).bookImages(dependencies.images())
                    .memoryCache(null).diskCache(loader.diskCache).build()
                try {
                    val disk = diskLoader.execute(request) as coil3.request.SuccessResult
                    assertEquals(coil3.decode.DataSource.DISK, disk.dataSource)
                } finally {
                    diskLoader.shutdown()
                }
                source.put("coverDecodeJs", "throw 'changed rule';")
                dependencies.sources().import("[$source]")
                assertTrue(loader.execute(request) is coil3.request.ErrorResult)
            } finally {
                dependencies.sources().delete(server.base)
            }
        }
    }

    private fun hasImagePixels(): Boolean {
        val screenshot = instrumentation.uiAutomation.takeScreenshot() ?: return false
        val pixels = screenshot.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
        screenshot.recycle()
        return try {
            var matches = 0
            for (x in 0 until pixels.width step 20) {
                for (y in 0 until pixels.height step 20) {
                    if (pixels.getPixel(x, y) == android.graphics.Color.MAGENTA) matches++
                }
            }
            matches > 50
        } finally {
            pixels.recycle()
        }
    }

    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @Before fun inject() {
        hilt.inject()
        initializeTestWorkManager(context)
        coil3.SingletonImageLoader.setUnsafe(
            coil3.ImageLoader.Builder(context).bookImages(dependencies.images()).build(),
        )
    }
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val dependencies get() = EntryPointAccessors.fromApplication(context, BookTypeTestDependencies::class.java)

    @Test
    fun audioPlaysThreeEpisodesInBackgroundAndSavesMilliseconds() = runBlocking {
        FixtureServer().use { server ->
            val book = seed(server, BookType.AUDIO)
            try {
                ActivityScenario.launch(MainActivity::class.java).use { activity ->
                    instrumentation.runOnMainSync { BookMediaService.start(context, book.id.value, 0) }
                    withTimeout(15_000) {
                        while (BookMediaService.playback.value.body == null) delay(100)
                    }
                    activity.moveToState(Lifecycle.State.CREATED)
                    withTimeout(20_000) {
                        while (BookMediaService.playback.value.chapter < 2) delay(100)
                    }
                    delay(1200)
                    assertNull(BookMediaService.playback.value.error)
                    val saved = dependencies.positions().position(book.id)
                    assertEquals("media", saved?.resource)
                    assertEquals(2, saved?.chapterIndex)
                    assertTrue((saved?.offset ?: 0) > 0)
                }
            } finally {
                context.stopService(Intent(context, BookMediaService::class.java))
                dependencies.books().remove(book.id)
                dependencies.sources().delete(server.base)
            }
        }
    }

    @Test
    fun fileSourceDownloadsActualBytes() = runBlocking {
        FixtureServer().use { server ->
            val book = seed(server, BookType.FILE)
            val activity = ActivityScenario.launch(MainActivity::class.java)
            var download = -1L
            try {
                val body = dependencies.chapters().getContent(book.id, 0)?.body as ChapterBody.File
                download = dependencies.downloads().enqueue(book.id, body.url)
                withTimeout(20_000) {
                    while (true) {
                        val task = dependencies.downloads().tasks.first().firstOrNull { it.id == download }
                        check(task?.status != io.shenread.core.data.repository.AssetDownloadTask.FAILED) {
                            task?.message.orEmpty()
                        }
                        if (task?.status == io.shenread.core.data.repository.AssetDownloadTask.COMPLETED) break
                        delay(100)
                    }
                }
                context.contentResolver.openInputStream(dependencies.downloads().fileUri(download)).use { stream ->
                    checkNotNull(stream).let {
                        assertArrayEquals(server.wav, stream.readBytes())
                    }
                }
                val task = dependencies.downloads().tasks.first().first { it.id == download }
                assertEquals(io.shenread.core.data.repository.AssetDownloadTask.COMPLETED, task.status)
                assertEquals(server.wav.size.toLong(), task.downloaded)
                assertFalse(task.canCancel)
                dependencies.downloads().cancel(setOf(download))
                assertTrue(dependencies.downloads().tasks.first().any { it.id == download })
            } finally {
                if (download >= 0) dependencies.downloadRecords().delete(download)
                activity.close()
                dependencies.books().remove(book.id)
                dependencies.sources().delete(server.base)
            }
        }
    }

    private suspend fun seed(server: FixtureServer, type: BookType, encrypted: Boolean = false): Book {
        val path = if (type == BookType.IMAGE) {
            if (encrypted) "encrypted.png" else "image.png"
        } else {
            "audio.wav"
        }
        val source = org.json.JSONObject().put("bookSourceUrl", server.base).put("bookSourceName", "类型集成测试")
            .put("bookSourceType", type.sourceValue)
            .put(
                if (type == BookType.FILE) "ruleBookInfo" else "ruleContent",
                org.json.JSONObject().put(
                    if (type ==
                        BookType.FILE
                    ) {
                        "downloadUrls"
                    } else {
                        "content"
                    },
                    "@js:'${server.base}/$path'",
                ),
            )
        if (encrypted) {
            source.put("header", org.json.JSONObject().put("Referer", "${server.base}/").toString())
            source.put("coverDecodeJs", "throw 'wrong rule';")
            source.getJSONObject("ruleContent").put(
                "imageDecode",
                "Packages.cn.hutool.crypto.SecureUtil.aes(java.strToBytes('0123456789abcdef')).decrypt(result);",
            )
        }
        dependencies.sources().import("[$source]")
        val book = Book(
            BookId("${server.base}/book"), "类型集成测试", "测试", server.base, null, null, 0, 3, null, null, 0,
            type = type,
        )
        dependencies.books().upsert(book)
        dependencies.chapters().cacheChapters(
            book.id,
            (0..2).map { BookChapter(book.id, it, "第 $it 集", url = "${server.base}/chapter/$it") },
        )
        return book
    }
}

private class FixtureServer : java.io.Closeable {
    private val server = ServerSocket(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val base = "http://127.0.0.1:${server.localPort}"
    private val png = java.io.ByteArrayOutputStream().apply {
        val image = android.graphics.Bitmap.createBitmap(320, 1200, android.graphics.Bitmap.Config.ARGB_8888)
        image.eraseColor(android.graphics.Color.MAGENTA)
        image.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, this)
        image.recycle()
    }.toByteArray()
    private val encryptedPng = javax.crypto.Cipher.getInstance("AES/ECB/PKCS5Padding").run {
        init(javax.crypto.Cipher.ENCRYPT_MODE, javax.crypto.spec.SecretKeySpec("0123456789abcdef".toByteArray(), "AES"))
        doFinal(png)
    }
    val wav: ByteArray = ByteBuffer.allocate(44 + 16000).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray())
        putInt(36 + 16000)
        put("WAVEfmt ".toByteArray())
        putInt(16)
        putShort(1)
        putShort(1)
        putInt(8000)
        putInt(16000)
        putShort(2)
        putShort(16)
        put("data".toByteArray())
        putInt(16000)
        put(ByteArray(16000))
    }.array()
    init {
        scope.launch {
            while (isActive) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                launch {
                    socket.use {
                        val reader = it.getInputStream().bufferedReader()
                        val request = reader.readLine().orEmpty()
                        val requestHeaders = generateSequence {
                            reader.readLine()?.takeIf { line -> line.isNotEmpty() }
                        }.toList()
                        val allowed = !request.contains("/encrypted.png") || requestHeaders.any { header ->
                            header.equals("Referer: $base/", ignoreCase = true)
                        }
                        val data = when {
                            request.contains("/audio.wav") -> wav
                            request.contains("/image.png") -> png
                            request.contains("/encrypted.png") -> encryptedPng
                            else -> "fixture".toByteArray()
                        }
                        it.getOutputStream().apply {
                            val mime = if (request.contains("/image.png")) "image/png" else "audio/wav"
                            val status = if (allowed) "200 OK" else "403 Forbidden"
                            val headers = "HTTP/1.1 $status\r\nContent-Length: ${data.size}\r\n" +
                                "Content-Type: $mime\r\nConnection: close\r\n\r\n"
                            write(headers.toByteArray())
                            write(data)
                            flush()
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
