@file:Suppress("MagicNumber")

package io.shenread.app

import android.os.Debug
import android.os.SystemClock
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File

/** A multi-megabyte XHTML chapter must remain reachable beyond the native/Compose height limit. */
internal fun ContinuousReadingWorkflowTest.profileLargeEpub() {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    assumeTrue(InstrumentationRegistry.getArguments().getString("readerStress") == "true")
    val start = SystemClock.elapsedRealtime()
    workflow("epub", createFixture = { file, title ->
        epubFixture(file, title, paragraphCount = 12_000)
    }) { deps, id, _, activity ->
        compose.waitUntil(60_000) {
            compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        }
        var largestView = 0
        onReaderMain { host ->
            largestView = readerWorkflowWebViews(host.window.decorView).maxOfOrNull { it.height } ?: 0
            assertTrue("分块视图必须在原生布局约束范围内", largestView in 1..128_000)
        }
        var liveParagraphs = largeEpubLiveParagraphCount()
        assertTrue("不得把 12000 段整章交给 WebView", liveParagraphs in 1..500)
        val originalSearch = InstrumentationRegistry.getArguments().getString("epubSearchOriginal") == "true"
        if (originalSearch) useOriginalEpubSearchForComparison()
        val openedMs = SystemClock.elapsedRealtime() - start
        val baseline = Debug.getPss()
        instrumentation.uiAutomation.executeShellCommand("dumpsys meminfo").use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { source ->
                File(instrumentation.targetContext.cacheDir, "reader-large-epub-open-processes.txt")
                    .outputStream().use { source.copyTo(it) }
            }
        }
        compose.onNodeWithTag("book-search-open").performClick()
        compose.onNodeWithTag("book-search-query").performTextReplacement("第 1 节，第 11990 段。")
        val searchStart = SystemClock.elapsedRealtime()
        val searchMemory = ReaderSearchMemoryProbe()
        try {
            compose.onNodeWithTag("book-search-query").performImeAction()
            compose.waitUntil(90_000) { compose.onAllNodesWithText("找到 1 处").fetchSemanticsNodes().isNotEmpty() }
        } finally {
            searchMemory.close()
        }
        val searchMs = SystemClock.elapsedRealtime() - searchStart
        val match = SemanticsMatcher("search result") { node ->
            node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }
                .startsWith("book-search-hit:")
        }
        val jumpStart = SystemClock.elapsedRealtime()
        compose.onAllNodes(match)[0].performClick()
        compose.waitUntil(45_000) {
            compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        }
        compose.waitUntil(30_000) { largeEpubTargetVisible("p11990") }
        liveParagraphs = maxOf(liveParagraphs, largeEpubLiveParagraphCount())
        val jumpMs = SystemClock.elapsedRealtime() - jumpStart
        val saved = requireNotNull(deps.positions().position(id))
        assertEquals(0, saved.chapterIndex)
        assertTrue(saved.epub?.cssSelector?.contains("p11990") == true)
        activity.recreate()
        compose.waitUntil(60_000) {
            compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(saved.epub?.cssSelector, deps.positions().position(id)?.epub?.cssSelector)
        compose.onNodeWithText("上一页").performClick()
        compose.waitUntil(20_000) {
            runBlocking { deps.positions().position(id)?.epub?.cssSelector != saved.epub?.cssSelector }
        }
        val beforeTouch = requireNotNull(deps.positions().position(id))
        compose.onNodeWithTag("epub-continuous-ready").performTouchInput { swipeDown(durationMillis = 600) }
        compose.waitUntil(20_000) {
            runBlocking { deps.positions().position(id)?.epub?.cssSelector != beforeTouch.epub?.cssSelector }
        }
        val reopenMemory = org.json.JSONArray()
        repeat(3) {
            onReaderMain { host ->
                host.application.onTrimMemory(android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW)
            }
            activity.recreate()
            compose.waitUntil(60_000) {
                compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
            }
            reopenMemory.put(Debug.getPss() / 1024.0)
        }
        val report = JSONObject().apply {
            put("paragraphsPerChapter", 12_000)
            put("searchImplementation", if (originalSearch) "original-resource" else "prepared-chunks")
            put("importAndOpenMs", openedMs)
            put("tailSearchJumpMs", jumpMs)
            put("wholeBookSearchMs", searchMs)
            put("searchMemory", searchMemory.report())
            put("recreateAndTrimAppPssMiB", reopenMemory)
            put("largestWebViewHeightPx", largestView)
            put("largestLiveParagraphCount", liveParagraphs)
            put("appPssOpenMiB", baseline / 1024.0)
            put("appPssAfterSearchRecreateMiB", Debug.getPss() / 1024.0)
            put("managedHeapMiB", (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0)
            put("nativeHeapMiB", Debug.getNativeHeapAllocatedSize() / 1048576.0)
        }
        File(instrumentation.targetContext.cacheDir, "reader-large-epub.json").writeText(report.toString(2))
        instrumentation.uiAutomation.executeShellCommand("dumpsys meminfo").use { descriptor ->
            java.io.FileInputStream(descriptor.fileDescriptor).use { source ->
                File(instrumentation.targetContext.cacheDir, "reader-large-epub-processes.txt")
                    .outputStream().use { source.copyTo(it) }
            }
        }
    }
}
