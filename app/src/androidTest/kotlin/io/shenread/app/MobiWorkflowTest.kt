@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.model.book.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.first
import org.json.JSONObject
import org.json.JSONTokener
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference
import java.util.zip.ZipFile

@HiltAndroidTest
class MobiWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()

    @Test fun importCompressedMobiReadLinksBookmarkReopenAndExport() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val title = "MOBI 验收-" + UUID.randomUUID()
        val source = mobiFixture(File(context.cacheDir, "$title.mobi"), title, compressed = true)
        val bytes = source.readBytes()
        val exported = File(context.cacheDir, "export-" + UUID.randomUUID() + ".mobi")
        var id: BookId? = null
        try {
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                deps.imports().start(Uri.fromFile(source).toString())
                waitText(title)
                id = deps.books().observeBookshelf().first().first { it.name == title }.id
                assertEquals("loc_book:mobi", deps.books().getBook(id!!)!!.origin)
                assertEquals("MOBI 测试作者", deps.books().getBook(id!!)!!.author)
                assertEquals(2, deps.books().getBook(id!!)!!.totalChapterCount)
                val converted = deps.publications().epub(id!!)!!
                assertEquals("mobi", converted.format)
                assertTrue(converted.revision.startsWith("mobi-v1:foliate-readest-"))
                ZipFile(converted.path).use { zip ->
                    assertEquals(0, zip.getEntry("mimetype").method)
                    val html = zip.getInputStream(zip.getEntry("chapter-0.xhtml")).reader().readText()
                    assertTrue(html.contains("chapter-1.xhtml#filepos"))
                    assertFalse(html.contains("blob:"))
                }
                compose.onNode(hasText(title) and hasClickAction()).performClick()
                waitIllustration(activity)
                followInternalLink(activity)
                waitPosition(deps, id!!) { it.chapterIndex == 1 }
                compose.onNodeWithText("目录").performClick()
                waitText("第一节")
                compose.onNodeWithText("第一节").performClick()
                waitIllustration(activity)
                compose.onNodeWithText("排版").performClick()
                waitText("排版与阅读背景")
                compose.onNodeWithText("完成").performScrollTo().performClick()
                compose.onNodeWithText("目录").performClick()
                compose.onNodeWithTag("reader-toc-panel").assertExists()
                compose.onNodeWithText("第二节").performClick()
                waitPosition(deps, id!!) { it.chapterIndex == 1 }
                compose.onNodeWithText("下一页").performClick()
                waitPosition(deps, id!!) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.1 }
                val saved = deps.positions().position(id!!)!!
                val duplicate = deps.publications().commit(
                    deps.publications().prepare(Uri.fromFile(source).toString()),
                    null,
                )
                assertEquals(id, duplicate.bookId)
                assertEquals(saved, deps.positions().position(id!!))
                compose.onNodeWithText("更多").performClick()
                waitText("添加书签")
                compose.onNodeWithText("添加书签").performClick()
                compose.waitUntil(15_000) { runBlocking { deps.bookmarks().observeByBook(id!!).first().size == 1 } }
                activity.recreate()
                waitText("目录")
                waitPosition(deps, id!!) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.1 }
                compose.onNodeWithText("目录").performClick()
                waitText("第一节")
                compose.onNodeWithText("第一节").performClick()
                waitIllustration(activity)
                compose.onNodeWithText("更多").performClick()
                waitText("书签")
                compose.onNodeWithText("书签").performClick()
                waitText("MOBI 书签")
                compose.onNode(hasText("%", substring = true) and hasClickAction()).performClick()
                waitPosition(deps, id!!) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.1 }
            }
            source.delete()
            ActivityScenario.launch(MainActivity::class.java).use {
                waitText(title)
                compose.onNode(hasText(title) and hasClickAction()).performClick()
                waitPosition(deps, id!!) { it.chapterIndex == 1 && (it.epub?.progression ?: 0.0) > 0.1 }
                deps.publications().exportOriginal(id!!, Uri.fromFile(exported).toString())
                assertArrayEquals(bytes, exported.readBytes())
            }
            val directory = File(context.filesDir, "local-publications/" + id!!.value.substringAfterLast('/'))
            deps.books().remove(id!!)
            assertFalse(directory.exists())
            id = null
        } finally {
            deps.imports().cancel()
            id?.let { deps.books().remove(it) }
            source.delete()
            exported.delete()
        }
    }

    @Test fun detectsRenamedUncompressedMobiAndRejectsDrmAndDamagedContainers() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val file = mobiFixture(File(context.cacheDir, "renamed-" + UUID.randomUUID() + ".txt"), "改名 MOBI")
        try {
            val preview = deps.publications().prepare(Uri.fromFile(file).toString()) as LocalPublicationPreview.Epub
            assertEquals("mobi", preview.format)
            assertEquals(2, preview.resourceCount)
            deps.publications().discard(preview)
            val before = deps.books().observeBookshelf().first().size
            mobiFixture(file, "受保护", protected = true)
            try {
                deps.publications().prepare(Uri.fromFile(file).toString())
                fail("DRM must be rejected")
            } catch (error: IllegalArgumentException) {
                assertTrue(error.message.orEmpty().contains("DRM"))
            }
            file.writeBytes(ByteArray(128).apply { "BOOKMOBI".toByteArray().copyInto(this, 60) })
            try {
                deps.publications().prepare(Uri.fromFile(file).toString())
                fail("Broken MOBI must be rejected")
            } catch (_: IllegalArgumentException) {
                assertEquals(before, deps.books().observeBookshelf().first().size)
            }
            assertTrue(
                File(context.filesDir, "local-publications").listFiles().orEmpty().none {
                    it.name.startsWith("staging-")
                },
            )
        } finally {
            file.delete()
        }
    }

    private fun waitText(text: String) {
        try {
            compose.waitUntil(60_000) { compose.onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty() }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError("等待 $text 超时：\n" + compose.onRoot().printToString(), error)
        }
    }
    private fun followInternalLink(activity: ActivityScenario<MainActivity>) {
        fun View.follow(): Boolean {
            if (this is WebView && url?.contains("chapter-0.xhtml") == true && getGlobalVisibleRect(Rect())) {
                evaluateJavascript("document.querySelector('a[href*=\"chapter-1\"]').click()", null)
                return true
            }
            return this is ViewGroup && (0 until childCount).any { getChildAt(it).follow() }
        }
        activity.onActivity { assertTrue(it.window.decorView.follow()) }
    }

    @Test fun cancelLeavesNoPublicationAndAllowsAnotherImport() = runBlocking {
        hilt.inject()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val file = mobiFixture(File(context.cacheDir, "cancel.mobi"), "取消转换")
        val started = CompletableDeferred<Unit>()
        var preview: LocalPublicationPreview? = null
        try {
            val before = deps.books().observeBookshelf().first().size
            val job = launch(Dispatchers.Default) {
                preview = deps.publications().prepare(Uri.fromFile(file).toString()) {
                    if (it.contains("转换 MOBI")) started.complete(Unit)
                }
            }
            withTimeout(15_000) { started.await() }
            delay(100)
            job.cancelAndJoin()
            preview?.let { deps.publications().discard(it) }
            assertEquals(before, deps.books().observeBookshelf().first().size)
            assertTrue(
                File(context.filesDir, "local-publications").listFiles().orEmpty().none {
                    it.name.startsWith("staging-")
                },
            )
            deps.publications().discard(deps.publications().prepare(Uri.fromFile(file).toString()))
        } finally {
            file.delete()
        }
    }

    @Test fun changedConversionIsRejectedWithoutReplacingOldRevisionOrOriginal() = runBlocking {
        hilt.inject()
        wakeReaderTestDevice()
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val file = mobiFixture(File(context.cacheDir, "integrity.mobi"), "转换版本校验")
        var id: BookId? = null
        ActivityScenario.launch(MainActivity::class.java).use {
            try {
                id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(file).toString()), null).bookId
                val artifact = deps.publications().epub(id!!)!!
                val stamp = File(File(artifact.path).parentFile, "mobi-conversion.json")
                val legacy = org.json.JSONObject(stamp.readText()).apply { remove("format") }
                stamp.writeText(legacy.toString())
                assertEquals(artifact.revision, deps.publications().epub(id!!)!!.revision)
                File(artifact.path).appendText("changed")
                try {
                    deps.publications().epub(id!!)
                    fail("Changed conversion must be rejected")
                } catch (error: IllegalArgumentException) {
                    assertTrue(error.message.orEmpty().contains("转换产物"))
                }
            } finally {
                id?.let { deps.books().remove(it) }
                file.delete()
            }
        }
    }
    private fun waitPosition(deps: EpubWorkflowDependencies, id: BookId, matches: (ReadingLocator) -> Boolean) {
        compose.waitUntil(20_000) { runBlocking { deps.positions().position(id)?.let(matches) == true } }
    }
    private fun waitIllustration(activity: ActivityScenario<MainActivity>) {
        val frame = AtomicReference<IllustrationFrame?>(null)
        val pending = AtomicBoolean(false)
        var signature = ""
        var stableSince = SystemClock.uptimeMillis()
        var waitingFrom: Pair<Int, Int>? = null
        var advances = 0
        try {
            compose.waitUntil(20_000) {
                requestIllustrationFrame(activity, frame, pending)
                val current = frame.get() ?: return@waitUntil false
                val now = SystemClock.uptimeMillis()
                if (signature != current.signature) {
                    signature = current.signature
                    stableSince = now
                }
                val stable = now - stableSince >= 500
                val nativePosition = current.nativeX to current.nativeY
                if (waitingFrom != null && waitingFrom != nativePosition && stable) waitingFrom = null
                val pixelsVisible = hasIllustrationPixels()
                if (current.ready && current.visible && stable && pixelsVisible) return@waitUntil true
                if (current.ready && current.ahead && stable && waitingFrom == null && advances < 2) {
                    waitingFrom = nativePosition
                    advances++
                    compose.onNodeWithText("下一页").performClick()
                    stableSince = SystemClock.uptimeMillis()
                }
                false
            }
        } catch (error: ComposeTimeoutException) {
            throw AssertionError(
                "MOBI 插图像素等待超时（已翻 $advances 页）：${frame.get()}\n" +
                    readerWorkflowFailureDiagnostics(activity, "mobi-image"),
                error,
            )
        }
    }

    private fun requestIllustrationFrame(
        activity: ActivityScenario<MainActivity>,
        frame: AtomicReference<IllustrationFrame?>,
        pending: AtomicBoolean,
    ) {
        if (!pending.compareAndSet(false, true)) return
        activity.onActivity { host ->
            val view = readerWorkflowWebViews(host.window.decorView)
                .firstOrNull { it.url?.contains("chapter-0.xhtml") == true && it.getGlobalVisibleRect(Rect()) }
            if (view == null) {
                pending.set(false)
            } else {
                view.evaluateJavascript(ILLUSTRATION_STATE_SCRIPT) { raw ->
                    runCatching { parseIllustrationFrame(view, JSONObject(JSONTokener(raw).nextValue() as String)) }
                        .getOrNull()?.let(frame::set)
                    pending.set(false)
                }
            }
        }
    }

    private fun parseIllustrationFrame(view: WebView, json: JSONObject): IllustrationFrame {
        val width = json.optDouble("width", 1.0)
        val height = json.optDouble("height", 1.0)
        val scale = view.width / width
        val left = json.optDouble("left") + json.optDouble("scrollX", 0.0) - view.scrollX / scale
        val right = json.optDouble("right") + json.optDouble("scrollX", 0.0) - view.scrollX / scale
        val top = json.optDouble("top") + json.optDouble("scrollY", 0.0) - view.scrollY / scale
        val bottom = json.optDouble("bottom") + json.optDouble("scrollY", 0.0) - view.scrollY / scale
        return IllustrationFrame(
            ready = json.optBoolean("loaded") && json.optBoolean("styled"),
            visible = right > 0 && left < width && bottom > 0 && top < height,
            ahead = left >= width,
            nativeX = view.scrollX,
            nativeY = view.scrollY,
            signature = "${view.scrollX},${view.scrollY},$left,$right,$top,$bottom,$width,$height",
        )
    }

    private fun hasIllustrationPixels(): Boolean {
        val pixels = compose.onRoot().captureToImage().toPixelMap()
        var count = 0
        for (y in 0 until pixels.height step 12) {
            for (x in 0 until pixels.width step 12) {
                val colour = pixels[x, y]
                if (colour.red > 0.8f && colour.green < 0.2f && colour.blue > 0.8f) count++
            }
        }
        return count > 20
    }

    private data class IllustrationFrame(
        val ready: Boolean,
        val visible: Boolean,
        val ahead: Boolean,
        val nativeX: Int,
        val nativeY: Int,
        val signature: String,
    )

    private companion object {
        val ILLUSTRATION_STATE_SCRIPT = """
            (() => {
              const image = Array.from(document.images).find(element => element.complete && element.naturalWidth > 0);
              if (!image) return JSON.stringify({loaded:false});
              const rect = image.getBoundingClientRect();
              return JSON.stringify({loaded:true,styled:!!document.getElementById('shenread-reader-appearance'),
                left:rect.left,right:rect.right,top:rect.top,bottom:rect.bottom,
                width:innerWidth,height:innerHeight,scrollX:scrollX,scrollY:scrollY});
            })()
        """.trimIndent()
    }
}
