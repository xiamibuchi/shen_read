@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
import android.util.Base64
import androidx.activity.compose.setContent
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.rememberNavController
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.designsystem.theme.ShenReadTheme
import io.shenread.core.model.book.Book
import io.shenread.core.model.book.BookChapter
import io.shenread.core.model.book.BookId
import io.shenread.core.model.book.BookType
import io.shenread.core.model.book.ChapterBody
import io.shenread.core.model.settings.ComicLayoutMode
import io.shenread.core.model.settings.ComicReadingDirection
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.ui.component.bookImages
import io.shenread.feature.reader.navigation.ReaderRoute
import io.shenread.feature.reader.navigation.readerScreen
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.net.ServerSocket

/** Real-device viewport capture for the Webtoon strip renderer. */
@HiltAndroidTest
class ComicWebtoonVisualAcceptanceTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun webtoonViewportIsCapturedFromRealDevice() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookTypeTestDependencies::class.java)
        coil3.SingletonImageLoader.setUnsafe(
            coil3.ImageLoader.Builder(context).bookImages(deps.images()).build(),
        )
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val settings = appearance.settings() as ScopedReaderSettingsRepository
        val original = settings.settings.first()
        WebtoonFixtureServer().use { server ->
            val source = org.json.JSONObject()
                .put("bookSourceUrl", server.base)
                .put("bookSourceName", "Webtoon 真机验收")
                .put("bookSourceType", BookType.IMAGE.sourceValue)
                .put("ruleContent", org.json.JSONObject().put("content", "@js:'${server.dataUrl}'"))
            deps.sources().import("[$source]")
            val book = Book(
                BookId("${server.base}/book"), "Webtoon 真机验收", "验收", server.base, null, null,
                0, 1, null, null, 0, type = BookType.IMAGE,
            )
            deps.books().upsert(book)
            deps.chapters().cacheChapters(
                book.id,
                listOf(BookChapter(book.id, 0, "第一话", url = "${server.base}/chapter")),
            )
            try {
                settings.update(original.copy(comicLayout = ComicLayoutMode.WEBTOON))
                val body = deps.chapters().getContent(book.id, 0)?.body
                check(body is ChapterBody.Images && body.urls.single() == server.dataUrl) {
                    "image fixture body was not resolved: $body"
                }
                ActivityScenario.launch(MainActivity::class.java).use {
                    it.onActivity { host ->
                        host.setContent {
                            ShenReadTheme {
                                NavHost(rememberNavController(), startDestination = ReaderRoute(book.id.value)) {
                                    readerScreen(onOpenReplaceRules = {})
                                }
                            }
                        }
                    }
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithTag("comic-continuous-viewport").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.waitUntil(20_000) {
                        runCatching {
                            val image = compose.onNodeWithTag("comic-continuous-viewport").captureToImage()
                            val pixel = image.asAndroidBitmap().getPixel(image.width / 2, image.height / 2)
                            pixel == Color.rgb(230, 60, 80)
                        }.getOrDefault(false)
                    }
                    compose.onNodeWithTag("comic-continuous-viewport").performTouchInput { click(center) }
                    compose.waitUntil(5_000) {
                        compose.onAllNodesWithTag("reader-menu").fetchSemanticsNodes().isNotEmpty()
                    }
                    compose.onNodeWithTag("reader-menu").assertExists()
                    compose.onNodeWithText("目录").assertExists()
                    saveViewport(
                        context,
                        compose.onNodeWithTag("comic-continuous-viewport").captureToImage().asAndroidBitmap(),
                    )
                    val changed = original.copy(
                        comicDirection = ComicReadingDirection.RIGHT_TO_LEFT,
                        comicLayout = ComicLayoutMode.VERTICAL_PAGED,
                        comicPageSpacingDp = 24,
                        comicPreloadPages = 5,
                    )
                    settings.update(changed)
                    compose.waitUntil(20_000) {
                        compose.onAllNodesWithTag(
                            "comic-settings-VERTICAL_PAGED-RIGHT_TO_LEFT-24-5",
                        ).fetchSemanticsNodes().isNotEmpty()
                    }
                    val applied = settings.settings.first()
                    check(applied.comicDirection == ComicReadingDirection.RIGHT_TO_LEFT)
                    check(applied.comicLayout == ComicLayoutMode.VERTICAL_PAGED)
                    check(applied.comicPageSpacingDp == 24)
                    check(applied.comicPreloadPages == 5)
                }
            } finally {
                settings.update(original)
                deps.books().remove(book.id)
                deps.sources().delete(server.base)
            }
        }
    }

    private fun saveViewport(context: android.content.Context, bitmap: Bitmap) {
        val target = File(context.cacheDir, "webtoon-viewport.png")
        target.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
}

private class WebtoonFixtureServer : AutoCloseable {
    private val server = ServerSocket(0)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val base = "http://127.0.0.1:${server.localPort}"
    private val png = java.io.ByteArrayOutputStream().also { out ->
        Bitmap.createBitmap(720, 2400, Bitmap.Config.ARGB_8888).also { bitmap ->
            bitmap.eraseColor(Color.rgb(230, 60, 80))
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
        }
    }.toByteArray()
    val dataUrl = "data:image/png;base64," + Base64.encodeToString(png, Base64.NO_WRAP)

    init {
        scope.launch {
            while (isActive) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                launch {
                    socket.use {
                        val input = it.getInputStream().bufferedReader()
                        input.readLine()
                        while (input.readLine()?.isNotEmpty() == true) Unit
                        it.getOutputStream().apply {
                            val headers = "HTTP/1.1 200 OK\r\nContent-Type: image/png\r\n" +
                                "Content-Length: ${png.size}\r\nConnection: close\r\n\r\n"
                            write(headers.toByteArray())
                            write(png)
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
