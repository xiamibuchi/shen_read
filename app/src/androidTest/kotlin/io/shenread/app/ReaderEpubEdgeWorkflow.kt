@file:Suppress("MagicNumber")

package io.shenread.app

import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.*
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*

private fun copyEpubEdgeFixture(file: java.io.File) {
    InstrumentationRegistry.getInstrumentation().context.assets.open("reader/scroll-edge.epub").use { input ->
        file.outputStream().use { input.copyTo(it) }
    }
}

/** Same generated publication and search targets as the external Release failure reproduction. */
internal fun ContinuousReadingWorkflowTest.verifyChunkTailDragging() = workflow(
    "epub",
    createFixture = { file, _ -> copyEpubEdgeFixture(file) },
) { deps, id, _, activity ->
    fun ready() = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
    }
    fun search(marker: String) {
        showContinuousChrome(activity)
        compose.onNodeWithTag("book-search-open").performClick()
        compose.onNodeWithTag("book-search-query").performTextReplacement(marker)
        compose.onNodeWithTag("book-search-query").performImeAction()
        awaitSingleBookSearchResult()
        val hit = SemanticsMatcher("search hit") { node ->
            node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) { "" }
                .startsWith("book-search-hit:")
        }
        compose.onAllNodes(hit)[0].performClick()
        ready()
        compose.waitUntil(15_000) { largeEpubTargetVisible("p" + marker.substringAfter('P').toInt()) }
        SystemClock.sleep(500)
    }
    fun paragraph(): Int = runBlocking {
        deps.positions().position(id)?.epub?.cssSelector.orEmpty().substringAfterLast('p').toIntOrNull() ?: -1
    }
    ready()
    search("C01P0082")
    repeat(2) {
        realEpubSwipe()
        SystemClock.sleep(800)
    }
    compose.waitUntil(20_000) { paragraph() > 84 }
    assertEquals(0, deps.positions().position(id)?.chapterIndex)
    assertFalse(deps.positions().position(id)?.epub?.href.orEmpty().contains("_shenread_part="))
    val afterCrossing = paragraph()
    // Touching a normal paragraph still scrolls the native viewport, in either direction.
    realEpubSwipe(backward = true)
    compose.waitUntil(15_000) { paragraph() in 1 until afterCrossing }
    search("C01P1398")
    repeat(2) {
        realEpubSwipe()
        SystemClock.sleep(800)
    }
    compose.waitUntil(20_000) { runBlocking { deps.positions().position(id)?.chapterIndex == 1 } }
    val saved = requireNotNull(deps.positions().position(id))
    activity.recreate()
    ready()
    compose.waitUntil(15_000) {
        runBlocking { deps.positions().position(id)?.chapterIndex == saved.chapterIndex }
    }
    val restoredId = requireNotNull(saved.epub?.cssSelector).removePrefix("#")
    compose.waitUntil(20_000) { largeEpubTargetVisible(restoredId) }
}

internal fun ContinuousReadingWorkflowTest.verifyChunkedEpubChapterTail() = workflow(
    "epub",
    createFixture = { file, _ -> copyEpubEdgeFixture(file) },
) { deps, id, _, activity ->
    fun awaitInteractiveReader() = compose.waitUntil(30_000) {
        compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty() &&
            compose.onAllNodesWithTag("reader-loading").fetchSemanticsNodes().isEmpty()
    }
    awaitInteractiveReader()
    val session = epubFlowSession(activity)
    activity.onActivity {
        assertTrue(session.go(EpubLocation("OPS/c1.xhtml", fragments = listOf("p1398"), cssSelector = "#p1398")))
    }
    compose.waitUntil(20_000) {
        largeEpubTargetVisible("p1398", "C01P1398") &&
            runBlocking { deps.positions().position(id)?.epub?.cssSelector == "#p1398" }
    }
    // The locator may be saved before Compose draws the frame that removes the input overlay.
    awaitInteractiveReader()
    repeat(2) {
        realEpubSwipe()
        compose.waitForIdle()
        SystemClock.sleep(800)
    }
    compose.waitUntil(20_000) {
        runBlocking { deps.positions().position(id)?.epub?.href == "OPS/c2.xhtml" }
    }
    assertEquals(1, deps.positions().position(id)?.chapterIndex)
}

/** WebView and Compose receive the same real-time Android pointer sequence and clock. */
internal fun realEpubSwipe(backward: Boolean = false, horizontal: Boolean = false) {
    val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
    val down = SystemClock.uptimeMillis()
    val low = if (horizontal) 200f else 650f
    val high = if (horizontal) 900f else 1900f
    val start = if (backward) low else high
    val end = if (backward) high else low
    for (step in 0..22) {
        val target = down + step * 25L
        SystemClock.sleep((target - SystemClock.uptimeMillis()).coerceAtLeast(0))
        val action = when (step) {
            0 -> MotionEvent.ACTION_DOWN
            22 -> MotionEvent.ACTION_UP
            else -> MotionEvent.ACTION_MOVE
        }
        val event = MotionEvent.obtain(
            down,
            SystemClock.uptimeMillis(),
            action,
            if (horizontal) start + (end - start) * step / 22f else 540f,
            if (horizontal) 1100f else start + (end - start) * step / 22f,
            0,
        )
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            assertTrue(automation.injectInputEvent(event, true))
        } finally {
            event.recycle()
        }
    }
}
