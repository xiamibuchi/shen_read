@file:Suppress("MagicNumber")

package io.shenread.app

import android.net.Uri
import android.view.KeyEvent
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.BookId
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/** Real reader -> full-screen details -> same WebView and DOM, including the continue-reading action. */
@HiltAndroidTest
class BookDetailsWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun pagedReaderKeepsItsDomWhenReturningFromUneditedDetails() = verify(ReaderPageTurnEffect.COVER)

    @Test fun continuousReaderKeepsItsDomWhenContinuingFromUneditedDetails() = verify(ReaderPageTurnEffect.SCROLL)

    private fun verify(effect: ReaderPageTurnEffect) = runBlocking {
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val groups = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java).groups()
        val original = deps.settings().settings.first()
        val group = groups.selectedGroup.first()
        val title = "书籍详情验收-" + UUID.randomUUID()
        val source = epubFixture(File(context.cacheDir, "$title-source.epub"), title)
        val file = File(context.cacheDir, "$title.epub")
        withMetadata(source, file)
        var id: BookId? = null
        try {
            deps.settings().update(ReaderSettings(pageTurnEffect = effect))
            groups.selectGroup(0)
            id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(file).toString()), null).bookId
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                try {
                    val card = "shelf-book:" + id.value
                    waitTag(card)
                    compose.onNodeWithTag(card).performClick()
                    compose.waitUntil(30_000) { readerWeb() != null }
                    val web = requireNotNull(readerWeb())
                    compose.waitUntil(30_000) { evaluate(web, "document.body.innerText.length > 20") == "true" }
                    if (effect == ReaderPageTurnEffect.SCROLL) waitTag("epub-continuous-ready")
                    compose.waitUntil(15_000) { runBlocking { deps.positions().position(id) != null } }
                    evaluate(web, "window.__detailsIdentity = 'retained'; true")
                    val before = deps.positions().position(id)
                    openDetails()
                    instrumentation.runOnMainSync {
                        val appearance = WindowInspector.getGlobalWindowViews().last().windowInsetsController
                            ?.systemBarsAppearance ?: 0
                        val light = context.resources.configuration.uiMode and
                            android.content.res.Configuration.UI_MODE_NIGHT_MASK !=
                            android.content.res.Configuration.UI_MODE_NIGHT_YES
                        assertEquals(
                            "Details system bars must follow the surface theme",
                            light,
                            appearance and
                                android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS != 0,
                        )
                    }
                    compose.onNodeWithText("完整出版简介").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("编辑时间").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("2026-11-14T08:30:00Z").performScrollTo().assertIsDisplayed()
                    compose.onNodeWithText("验收出版社").performScrollTo().assertIsDisplayed()
                    screenshot("book-details-" + effect.name)
                    compose.onNodeWithText("文件名称").performScrollTo().assertIsDisplayed()
                    instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("书籍详情").fetchSemanticsNodes().isEmpty() }
                    assertSame("Returning rebuilt the reading WebView", web, readerWeb())
                    assertEquals("\"retained\"", evaluate(web, "window.__detailsIdentity"))
                    assertEquals(before?.epub?.href, deps.positions().position(id)?.epub?.href)
                    openDetails()
                    compose.onNodeWithText("继续阅读").performScrollTo().performClick()
                    compose.waitUntil(10_000) { compose.onAllNodesWithText("书籍详情").fetchSemanticsNodes().isEmpty() }
                    assertSame("Continue reading stacked a new reader", web, readerWeb())
                    assertEquals("\"retained\"", evaluate(web, "window.__detailsIdentity"))
                } catch (error: Throwable) {
                    readerWorkflowFailureDiagnostics(activity, "book-details-" + effect.name)
                    throw error
                }
            }
        } finally {
            id?.let { deps.books().remove(it) }
            deps.settings().update(original)
            groups.selectGroup(group)
            source.delete()
            file.delete()
        }
    }

    private fun openDetails() {
        compose.onNodeWithTag("epub-reader-viewport").performTouchInput { click(center) }
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("更多", useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()
        }
        compose.onNodeWithText("更多", useUnmergedTree = true).performClick()
        compose.onNodeWithTag("reader-more-menu").performTouchInput { swipeLeft() }
        compose.onNodeWithText("书籍信息").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("书籍详情").fetchSemanticsNodes().isNotEmpty() }
    }

    private fun readerWeb(): WebView? {
        val result = AtomicReference<WebView?>()
        instrumentation.runOnMainSync {
            result.set(
                WindowInspector.getGlobalWindowViews().asSequence().flatMap(::readerWorkflowWebViews)
                    .firstOrNull { it.isShown && it.url.orEmpty().contains("ch1.xhtml") },
            )
        }
        return result.get()
    }

    private fun evaluate(web: WebView, script: String): String? {
        val result = AtomicReference<String?>()
        val latch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            web.evaluateJavascript(script) {
                result.set(it)
                latch.countDown()
            }
        }
        assertTrue(latch.await(5, TimeUnit.SECONDS))
        return result.get()
    }

    private fun waitTag(tag: String) = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty()
    }

    private fun screenshot(name: String) {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return
        val file = File(instrumentation.targetContext.filesDir, "book-details/$name.png")
        file.parentFile?.mkdirs()
        file.outputStream().use { bitmap.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it) }
        bitmap.recycle()
    }

    private fun withMetadata(source: File, output: File) {
        ZipFile(source).use { input ->
            ZipOutputStream(output.outputStream()).use { zip ->
                input.entries().asSequence().forEach { entry ->
                    zip.putNextEntry(ZipEntry(entry.name))
                    val bytes = input.getInputStream(entry).use { it.readBytes() }
                    zip.write(
                        if (entry.name.endsWith(".opf")) {
                            bytes.toString(
                                Charsets.UTF_8,
                            ).replace("2026-11-08T00:00:00Z", "2026-11-14T08:30:00Z").replace(
                                "</metadata>",
                                """
                            <dc:publisher>验收出版社</dc:publisher>
                            <dc:description>完整出版简介</dc:description>
                            <dc:date>2020-01-02</dc:date>
                            <dc:rights>版权所有</dc:rights></metadata>
                                """.trimIndent(),
                            ).toByteArray()
                        } else {
                            bytes
                        },
                    )
                    zip.closeEntry()
                }
            }
        }
    }
}
