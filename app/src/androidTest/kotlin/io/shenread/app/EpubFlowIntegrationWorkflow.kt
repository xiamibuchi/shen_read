@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.app

import android.net.Uri
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import androidx.compose.ui.test.*
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.util.zip.ZipFile

/** Full repository/UI acceptance after the isolated production-adapter contract tests. */
internal fun ContinuousReadingWorkflowTest.verifyFlowBusinessIntegration(): Unit = workflow("epub", long = true) {
        deps,
        id,
        _,
        scenario,
    ->
    val context = InstrumentationRegistry.getInstrumentation().targetContext
    val business = EntryPointAccessors.fromApplication(context, CorrectionWorkflowDependencies::class.java)
    flowReady()
    realEpubSwipe()
    compose.waitUntil(15_000) { runBlocking { (deps.positions().position(id)?.epub?.progression ?: 0.0) > .01 } }
    SystemClock.sleep(300)
    flowChrome(scenario)
    compose.onNodeWithText("目录").performClick()
    compose.onNodeWithTag("reader-navigation-tab-1").performClick()
    compose.onNodeWithTag("reader-current-bookmark").performClick()
    compose.waitUntil(10_000) { runBlocking { business.bookmarks().observeByBook(id).first().size == 1 } }
    val mark = business.bookmarks().observeByBook(id).first().single()
    val saved = requireNotNull(mark.locator?.epub)
    assertFalse(saved.cssSelector.isNullOrBlank())
    assertFalse(saved.highlight.isNullOrBlank())
    closeFlowDrawer()

    flowChrome(scenario)
    compose.onNodeWithTag("book-search-open").performClick()
    compose.onNodeWithTag("book-search-query").performTextReplacement("第 2 节，第 80 段。")
    compose.onNodeWithTag("book-search-query").performImeAction()
    compose.waitUntil(30_000) { compose.onAllNodesWithText("找到 1 处").fetchSemanticsNodes().isNotEmpty() }
    val hit = SemanticsMatcher("book search hit") { node ->
        node.config.getOrElse(androidx.compose.ui.semantics.SemanticsProperties.TestTag) {
            ""
        }.startsWith("book-search-hit:")
    }
    compose.onAllNodes(hit)[0].performClick()
    flowReady()
    compose.waitUntil(10_000) { runBlocking { deps.positions().position(id)?.chapterIndex == 1 } }
    flowChrome(scenario)
    compose.onNodeWithText("目录").performClick()
    compose.onNodeWithTag("reader-navigation-tab-1").performClick()
    compose.onNode(hasText(mark.chapterTitle) and hasAnyAncestor(hasTestTag("reader-bookmarks-list"))).performClick()
    flowReady()
    compose.waitUntil(10_000) { runBlocking { sameFlowAnchor(saved, deps.positions().position(id)?.epub) } }
    scenario.recreate()
    flowReady()
    assertTrue(sameFlowAnchor(saved, deps.positions().position(id)?.epub))

    val corrections = business.corrections()
    val before = requireNotNull(deps.publications().epub(id))
    val original = File(before.path).readBytes()
    val replacement = "连续滚动精校验收" + System.currentTimeMillis()
    longPressFlowText(scenario)
    compose.waitUntil(10_000) { compose.onAllNodesWithTag("reader-selection-menu").fetchSemanticsNodes().isNotEmpty() }
    compose.onNodeWithTag("reader-selection-more").performClick()
    compose.onNodeWithText("修改").performClick()
    compose.waitUntil(15_000) { compose.onAllNodesWithText("保存并继续阅读").fetchSemanticsNodes().isNotEmpty() }
    compose.onAllNodes(hasSetTextAction())[0].performTextReplacement(replacement)
    compose.onNodeWithText("保存并继续阅读").performClick()
    compose.waitUntil(25_000) { runBlocking { deps.publications().epub(id)?.revision != before.revision } }
    flowReady()
    val edited = requireNotNull(deps.positions().position(id)?.epub)
    assertEquals(saved.href, edited.href)
    val export = File.createTempFile("flow-corrected-", ".epub", context.cacheDir)
    val raw = File.createTempFile("flow-original-", ".epub", context.cacheDir)
    try {
        corrections.export(id, Uri.fromFile(export).toString())
        assertTrue(
            ZipFile(export).use { zip ->
                zip.entries().asSequence().filter { it.name.endsWith(".xhtml") }
                    .any { zip.getInputStream(it).reader().use { reader -> reader.readText().contains(replacement) } }
            },
        )
        deps.publications().exportOriginal(id, Uri.fromFile(raw).toString())
        assertArrayEquals(original, raw.readBytes())
        flowChrome(scenario)
        compose.onNodeWithText("更多").performClick()
        compose.onNodeWithTag("reader-more-action-编辑").performClick()
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("correction-undo").fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithTag("correction-undo").performClick()
        compose.waitUntil(25_000) { runBlocking { deps.publications().epub(id)?.revision == before.revision } }
        compose.onNodeWithText("取消").performClick()
        flowReady()
        assertEquals(saved.href, deps.positions().position(id)?.epub?.href)
        assertEquals(1, business.bookmarks().observeByBook(id).first().size)
    } finally {
        export.delete()
        raw.delete()
    }
}

internal fun ContinuousReadingWorkflowTest.verifyFlowBackgroundRestoration(): Unit = workflow("epub", long = true) {
        deps,
        id,
        _,
        scenario,
    ->
    flowReady()
    repeat(4) {
        realEpubSwipe()
        realEpubSwipe(backward = true)
        flowBackgroundAndReturn(scenario)
        flowReady()
    }
    realEpubSwipe()
    flowChrome(scenario)
    compose.onNodeWithTag("reader-menu-dismiss").performClick()
    longPressFlowText(scenario)
    val before = currentFlowViewport(scenario)
    assertTrue((before.progression ?: 0.0) > 0.0)
    flowBackgroundAndReturn(scenario)
    flowReady()
    compose.waitUntil(15_000) { runBlocking { sameFlowAnchor(before, deps.positions().position(id)?.epub) } }
    scenario.recreate()
    flowReady()
    compose.waitUntil(15_000) { runBlocking { sameFlowAnchor(before, deps.positions().position(id)?.epub) } }
    var resident = 0
    scenario.onActivity { host ->
        fun count(manager: androidx.fragment.app.FragmentManager) {
            manager.fragments.forEach { f ->
                if (f.javaClass.simpleName == "EpubFlowChapterFragment") resident++
                count(f.childFragmentManager)
            }
        }
        count(host.supportFragmentManager)
    }
    assertTrue("恢复后不能保留大量离屏章节：$resident", resident in 1..3)
}

private fun ContinuousReadingWorkflowTest.flowReady() = compose.waitUntil(30_000) {
    compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
}
private fun ContinuousReadingWorkflowTest.flowChrome(scenario: ActivityScenario<MainActivity>) =
    showContinuousChrome(scenario)
private fun ContinuousReadingWorkflowTest.closeFlowDrawer() {
    compose.onNodeWithTag("reader-toc-overlay").performTouchInput {
        click(androidx.compose.ui.geometry.Offset(width - 8f, centerY))
    }
    compose.waitUntil(10_000) { compose.onAllNodesWithTag("reader-toc-panel").fetchSemanticsNodes().isEmpty() }
}
private fun sameFlowAnchor(first: EpubLocation, second: EpubLocation?) = second != null && first.href == second.href &&
    first.cssSelector == second.cssSelector && first.highlight == second.highlight

private suspend fun currentFlowViewport(scenario: ActivityScenario<MainActivity>): EpubLocation {
    val reader = epubFlowSession(scenario)
    return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
        requireNotNull(reader.editingLocation())
    }
}

internal fun epubFlowSession(scenario: ActivityScenario<MainActivity>): io.shenread.core.epub.EpubSession {
    var reader: io.shenread.core.epub.EpubSession? = null
    scenario.onActivity { activity ->
        fun find(manager: androidx.fragment.app.FragmentManager) {
            manager.fragments.forEach { fragment ->
                if (fragment.javaClass.simpleName == "EpubFlowFragment") {
                    reader =
                        fragment.javaClass.getDeclaredField("session").apply {
                            isAccessible = true
                        }.get(fragment) as io.shenread.core.epub.EpubSession
                }
                find(fragment.childFragmentManager)
            }
        }
        find(activity.supportFragmentManager)
    }
    return requireNotNull(reader)
}

/** Keep the same ActivityScenario owner across backgrounding and the later recreation. */
private fun flowBackgroundAndReturn(scenario: ActivityScenario<MainActivity>) {
    scenario.moveToState(Lifecycle.State.CREATED)
    SystemClock.sleep(180)
    scenario.moveToState(Lifecycle.State.RESUMED)
}

private fun longPressFlowText(scenario: ActivityScenario<MainActivity>) {
    var point: Pair<Float, Float>? = null
    runBlocking {
        val completed = kotlinx.coroutines.CompletableDeferred<Pair<Float, Float>>()
        scenario.onActivity { host ->
            val web = readerWorkflowWebViews(host.window.decorView).first {
                it.getGlobalVisibleRect(android.graphics.Rect()) &&
                    it.width > 100
            }
            web.evaluateJavascript(
                """
                (function(){var w=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT),n;
                  while(n=w.nextNode()){if(n.textContent.trim().length<10)continue;
                    var r=document.createRange();r.selectNodeContents(n);
                    var q=Array.from(r.getClientRects()).find(function(a){return a.width>80&&a.top>25&&a.bottom<innerHeight-25;});
                    if(q)return {x:q.left+25,y:(q.top+q.bottom)/2,width:innerWidth};}return {};})();
                """.trimIndent(),
            ) { raw ->
                runCatching {
                    val p = JSONObject(raw)
                    val origin = IntArray(2).also(web::getLocationOnScreen)
                    Pair(
                        (origin[0] + p.getDouble("x") * web.width / p.getDouble("width")).toFloat(),
                        (origin[1] + p.getDouble("y") * web.width / p.getDouble("width")).toFloat(),
                    )
                }.onSuccess(completed::complete).onFailure(completed::completeExceptionally)
            }
        }
        point = kotlinx.coroutines.withTimeout(10_000) { completed.await() }
    }
    val (x, y) = requireNotNull(point)
    val down = SystemClock.uptimeMillis()
    fun send(action: Int) {
        val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply {
            source =
                InputDevice.SOURCE_TOUCHSCREEN
        }
        try {
            InstrumentationRegistry.getInstrumentation().sendPointerSync(event)
        } finally {
            event.recycle()
        }
    }
    send(MotionEvent.ACTION_DOWN)
    SystemClock.sleep(750)
    send(MotionEvent.ACTION_UP)
    SystemClock.sleep(300)
}
