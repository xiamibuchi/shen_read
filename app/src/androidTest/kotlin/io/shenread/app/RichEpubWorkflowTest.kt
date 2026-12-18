@file:Suppress("MagicNumber")

package io.shenread.app

import android.content.pm.ActivityInfo
import android.net.Uri
import android.os.SystemClock
import android.view.MotionEvent
import android.view.inspector.WindowInspector
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.ReaderColumnMode
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

private typealias RichBookAction = suspend (EpubWorkflowDependencies, BookId, ActivityScenario<MainActivity>) -> Unit

/** Real Readium clicks, independent popup WebView, Room progress and WebView geometry. */
@HiltAndroidTest
class RichEpubWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()

    @Test fun crossResourceAndRoleNotesKeepProgressThroughLinksCloseAndRecreation() = withBook(::verifyNotes)

    @Test fun noteImageLongPressKeepsTheNoteAndOriginalReadingPosition() = withBook { deps, id, _ ->
        val before = deps.positions().position(id)!!
        tap("ch1.xhtml", "#standard")
        waitNote()
        SystemClock.sleep(500)
        pressReaderImage(note = true)
        compose.waitForReaderImage()
        compose.onNodeWithTag("reader-image-zoom").performTouchInput { doubleClick() }
        assertEquals(before, deps.positions().position(id))
        androidx.test.espresso.Espresso.pressBack()
        compose.onNodeWithTag("epub-note-dialog").assertExists()
        instrumentation.runOnMainSync {
            assertFalse(webViews().first { it.tag == "shenread-epub-note" }.settings.javaScriptEnabled)
        }
        compose.onNodeWithTag("epub-note-close").performClick()
        assertEquals(before, deps.positions().position(id))
    }

    @Test fun largeChunkedChapterKeepsDistantNotesAndRichMarkupInPagedAndScrollModes() = withBook(12_000) {
            deps,
            id,
            activity,
        ->
        assertTrue(largeEpubLiveParagraphCount() < 500)
        verifyNotes(deps, id, activity)
        assertRichGeometry(1)
        deps.settings().update(
            ReaderSettings(pageTurnEffect = io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL),
        )
        compose.waitUntil(25_000) {
            compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        }
        waitMain()
        verifyNotes(deps, id, activity)
        assertRichGeometry(1)
    }

    @Test fun continuousNotesKeepProgressThroughLinksCloseAndRecreation() = withBook { deps, id, activity ->
        deps.settings().update(
            ReaderSettings(pageTurnEffect = io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL),
        )
        compose.waitUntil(25_000) {
            compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        }
        waitMain()
        verifyNotes(deps, id, activity)
    }

    private suspend fun verifyNotes(
        deps: EpubWorkflowDependencies,
        id: BookId,
        activity: ActivityScenario<MainActivity>,
    ) {
        val origin = deps.positions().position(id)!!
        tap("ch1.xhtml", "#standard")
        waitNote()
        assertEquals(origin, deps.positions().position(id))
        // Javascript stays disabled in the note renderer, so inspect the accessibility text.
        compose.onNodeWithTag("epub-note-dialog").assertExists()
        val popup = AtomicReference<WebView?>()
        compose.waitUntil(10_000) {
            instrumentation.runOnMainSync { popup.set(webViews().firstOrNull { it.tag == "shenread-epub-note" }) }
            popup.get() != null
        }
        assertNotNull(popup.get())
        instrumentation.runOnMainSync {
            assertFalse(popup.get()!!.settings.javaScriptEnabled)
            assertFalse(popup.get()!!.settings.allowFileAccess)
            assertTrue(popup.get()!!.settings.blockNetworkLoads)
        }
        tapNoteFixtureLink()
        compose.waitUntil(10_000) { compose.onAllNodesWithText("返回注释").fetchSemanticsNodes().isNotEmpty() }
        assertEquals(origin, deps.positions().position(id))
        compose.onNodeWithText("返回注释").performClick()
        activity.recreate()
        waitNote()
        assertEquals(origin, deps.positions().position(id))
        compose.onNodeWithTag("epub-note-close").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("epub-note-dialog").fetchSemanticsNodes().isEmpty() }
        waitMain()
        tap("ch1.xhtml", "#role-note")
        waitNote()
        assertEquals(origin, deps.positions().position(id))
        compose.onNodeWithTag("epub-note-close").performClick()
        compose.waitUntil(10_000) { compose.onAllNodesWithTag("epub-note-dialog").fetchSemanticsNodes().isEmpty() }
        waitMain()
        tap("ch1.xhtml", "#missing")
        waitNote()
        compose.waitUntil(10_000) {
            compose.onAllNodesWithText("找不到这条注释，原阅读位置已保留")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertEquals(origin, deps.positions().position(id))
        compose.onNodeWithTag("epub-note-close").performClick()
        assertEquals(origin, deps.positions().position(id))
    }

    @Test fun richMarkupRetainsTableSpansRubyAndCodeWhitespaceInActualRenderer() = withBook { deps, id, _ ->
        compose.waitUntil(15_000) {
            evaluate("ch1.xhtml", "!!document.querySelector('.shenread-reader-overflow')") ==
                "true"
        }
        assertEquals(
            "true",
            evaluate(
                "ch1.xhtml",
                "(function(){var t=document.querySelector('#wide');" +
                    "return t.rows.length===3&&t.rows[0].cells[0].colSpan===2&&t.rows[1].cells[0].rowSpan===2&&" +
                    "t.parentElement.classList.contains('shenread-reader-overflow')&&" +
                    "t.parentElement.scrollWidth>t.parentElement.clientWidth&&" +
                    "getComputedStyle(t).display==='table';})()",
            ),
        )
        assertEquals(
            evaluate(
                "ch1.xhtml",
                "JSON.stringify(Array.from(document.querySelectorAll('#ruby,rt')).map(function(e){" +
                    "var s=getComputedStyle(e),r=e.getBoundingClientRect();return [s.display,s.fontSize,r.y,r.height];}))",
            ),
            "true",
            evaluate(
                "ch1.xhtml",
                "(function(){var r=document.querySelector('#ruby'),t=r.querySelector('rt');" +
                    "return t.textContent==='hàn'&&parseFloat(getComputedStyle(t).fontSize)<" +
                    "parseFloat(getComputedStyle(r).fontSize)&&t.getBoundingClientRect().height>0;})()",
            ),
        )
        assertEquals(
            "true",
            evaluate(
                "ch1.xhtml",
                "(function(){var p=document.querySelector('#code');return " +
                    "p.parentElement.classList.contains('shenread-reader-overflow')&&" +
                    "getComputedStyle(p).whiteSpace==='pre';})()",
            ),
        )
        val poem = "document.querySelector('.poem').hasAttribute('data-shenread-special')"
        assertEquals("true", evaluate("ch1.xhtml", poem))
        val origin = deps.positions().position(id)
        scrollTable()
        compose.waitUntil(10_000) {
            evaluate("ch1.xhtml", "document.querySelector('#wide').parentElement.scrollLeft>20") == "true"
        }
        assertEquals(origin, deps.positions().position(id))
    }

    @Test fun tabletLandscapeAutoColumnsManualSingleAndRotationKeepNavigationUsable() = withBook { deps, id, activity ->
        org.junit.Assume.assumeTrue(instrumentation.targetContext.resources.configuration.smallestScreenWidthDp >= 600)
        activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
        waitMain()
        compose.waitUntil(20_000) { columns() == "\"2\"" }
        compose.onNodeWithText("下一页").performClick()
        compose.waitUntil(15_000) {
            runBlocking { (deps.positions().position(id)?.epub?.progression ?: 0.0) > .01 }
        }
        val position = deps.positions().position(id)!!
        val settings = deps.settings() as ScopedReaderSettingsRepository
        settings.updateBook(id, ReaderSettings(columnMode = ReaderColumnMode.SINGLE))
        compose.waitUntil(20_000) { columns() == "\"1\"" }
        waitMain()
        compose.onNodeWithText("下一页").performClick()
        compose.waitUntil(15_000) {
            runBlocking {
                (deps.positions().position(id)?.epub?.progression ?: 0.0) > position.epub!!.progression!!
            }
        }
        activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
        waitMain()
        assertEquals("\"1\"", columns())
        assertEquals(0, deps.positions().position(id)!!.chapterIndex)
        assertTrue((deps.positions().position(id)!!.epub!!.progression ?: 0.0) > .01)
    }

    private fun columns() = evaluate(
        "ch1.xhtml",
        "getComputedStyle(document.documentElement).getPropertyValue('--USER__colCount').trim()",
    )

    @Test fun tableAndRubyScaleThroughFontExtremesAndRepeatedPortraitChanges() = withBook { deps, id, activity ->
        org.junit.Assume.assumeTrue(instrumentation.targetContext.resources.configuration.smallestScreenWidthDp >= 600)
        val scoped = deps.settings() as ScopedReaderSettingsRepository
        for (size in listOf(12f, 18f, 24f, 32f)) {
            activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            scoped.updateBook(id, ReaderSettings(textSizeSp = size))
            compose.waitUntil(20_000) { columns() == "\"2\"" }
            val expected = size / 18f * 100
            compose.waitUntil(20_000) {
                evaluate(
                    "ch1.xhtml",
                    "Math.abs(parseFloat(getComputedStyle(document.documentElement)" +
                        ".getPropertyValue('--USER__fontSize'))-" + expected + ")<.1",
                ) == "true"
            }
            waitMain()
            assertRichGeometry(2)
            activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            if (android.os.Build.VERSION.SDK_INT < 36) {
                compose.waitUntil(20_000) { columns() == "\"1\"" }
                waitMain()
                assertRichGeometry(1)
                assertEquals(0, deps.positions().position(id)!!.chapterIndex)
            }
        }
    }

    @Test fun continuousTableAndRubySurviveFontChangesAndPortraitRotation() = withBook { deps, id, activity ->
        for (size in listOf(12f, 24f, 32f)) {
            activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE }
            deps.settings().update(
                ReaderSettings(
                    textSizeSp = size,
                    pageTurnEffect = io.shenread.core.model.settings.ReaderPageTurnEffect.SCROLL,
                ),
            )
            waitMain()
            assertRichGeometry(1)
            activity.onActivity { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
            waitMain()
            assertRichGeometry(1)
            assertEquals(0, deps.positions().position(id)!!.chapterIndex)
        }
    }

    private fun assertRichGeometry(columns: Int) {
        val diagnostic = evaluate(
            "ch1.xhtml",
            "JSON.stringify(Array.from(document.querySelectorAll('#wide,#wide>tbody>tr,#ruby,rt')).map(function(e){" +
                "var s=getComputedStyle(e),r=e.getBoundingClientRect();return [e.localName,s.fontSize," +
                "s.display,r.height,e.parentElement.className,e.parentElement.clientHeight];}))",
        )
        assertEquals(
            "表格或注音在分栏、字号变化后失真：" + diagnostic,
            "true",
            evaluate(
                "ch1.xhtml",
                "(function(){var t=document.querySelector('#wide'),e=t.parentElement," +
                    "r=document.querySelector('#ruby'),rt=r.querySelector('rt')," +
                    "base=parseFloat(getComputedStyle(r).fontSize),note=parseFloat(getComputedStyle(rt).fontSize);" +
                    "return e.classList.contains('shenread-reader-overflow')&&e.clientWidth<=innerWidth/" +
                    columns + "+1&&e.scrollWidth>e.clientWidth&&t.rows[0].cells[0].colSpan===2&&" +
                    "t.rows[1].cells[0].rowSpan===2&&" +
                    "!e.parentElement.classList.contains('shenread-reader-overflow')&&" +
                    "Math.abs(note-Math.max(8,base*.5))<.6&&rt.getBoundingClientRect().height>0&&" +
                    "e.clientHeight<=innerHeight;})()",
            ),
        )
    }

    private fun withBook(action: RichBookAction) = withBook(150, action)

    private fun withBook(paragraphCount: Int, action: RichBookAction) = runBlocking {
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, EpubWorkflowDependencies::class.java)
        val groups = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java).groups()
        val original = deps.settings().settings.first()
        val group = groups.selectedGroup.first()
        val title = "富文本验收-" + UUID.randomUUID()
        val file = richEpubFixture(File(context.cacheDir, title + ".epub"), title, paragraphCount)
        var id: BookId? = null
        try {
            deps.settings().update(ReaderSettings())
            groups.selectGroup(0)
            id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(file).toString()), null).bookId
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                try {
                    val tag = "shelf-book:" + id.value
                    compose.waitUntil(20_000) { compose.onAllNodesWithTag(tag).fetchSemanticsNodes().isNotEmpty() }
                    compose.onNodeWithTag(tag).performClick()
                    waitMain()
                    compose.waitUntil(15_000) { runBlocking { deps.positions().position(id) != null } }
                    action(deps, id, activity)
                } catch (error: Throwable) {
                    readerWorkflowFailureDiagnostics(activity, "rich-epub")
                    throw error
                }
            }
        } finally {
            id?.let { deps.books().remove(it) }
            deps.settings().update(original)
            groups.selectGroup(group)
            file.delete()
        }
    }
    private fun waitNote() {
        compose.waitUntil(15_000) { compose.onAllNodesWithTag("epub-note-dialog").fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
    }

    @Suppress("DEPRECATION") // Use the actual WebView CSS-pixel scale; production Javascript stays disabled.
    private fun tapNoteFixtureLink() {
        val point = FloatArray(2)
        instrumentation.runOnMainSync {
            val web = webViews().first { it.tag == "shenread-epub-note" }
            val location = IntArray(2)
            web.getLocationOnScreen(location)
            // Fixed fixture: first-line link follows six bold CJK characters, ruby and superscript.
            point[0] = location[0] + 214f * web.scale
            point[1] = location[1] + 43f * web.scale
        }
        sendTap(point)
    }
    private fun waitMain() {
        compose.waitUntil(20_000) {
            evaluate(
                "ch1.xhtml",
                "document.readyState==='complete'&&" +
                    "document.documentElement.hasAttribute('data-shenread-rich')",
            ) == "true"
        }
        compose.waitUntil(20_000) {
            val ready = java.util.concurrent.atomic.AtomicBoolean(false)
            instrumentation.runOnMainSync {
                val web = webViews().firstOrNull { it.isShown && it.url.orEmpty().contains("ch1.xhtml") }
                val host = generateSequence(web?.parent as? android.view.View) { it.parent as? android.view.View }
                    .firstOrNull { it.javaClass.simpleName == "EpubPageTurnHost" }
                ready.set(
                    host?.javaClass?.getDeclaredField("layoutReady")?.apply { isAccessible = true }
                        ?.getBoolean(host) == true,
                )
            }
            ready.get() || compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        }
    }
    private fun webViews() = WindowInspector.getGlobalWindowViews().asSequence().flatMap(::readerWorkflowWebViews)
    private fun evaluate(resource: String, script: String): String? {
        val value = AtomicReference<String?>()
        val latch = CountDownLatch(1)
        instrumentation.runOnMainSync {
            val web = webViews().firstOrNull { it.isShown && it.url.orEmpty().contains(resource) }
            if (web == null) {
                latch.countDown()
            } else {
                web.evaluateJavascript(script) {
                    value.set(it)
                    latch.countDown()
                }
            }
        }
        latch.await(1, TimeUnit.SECONDS)
        return value.get()
    }
    private fun tap(resource: String, selector: String) {
        val point = JSONArray(
            evaluate(
                resource,
                "(function(){var r=Array.from(document.querySelector('" + selector +
                    "').getClientRects()).find(function(r){return r.right>0&&r.x<innerWidth&&" +
                    "r.bottom>0&&r.y<innerHeight;});return [(Math.max(0,r.x)+" +
                    "Math.min(innerWidth,r.right))/2/innerWidth,(Math.max(0,r.y)+" +
                    "Math.min(innerHeight,r.bottom))/2/innerHeight];})()",
            ),
        )
        val coords = FloatArray(2)
        instrumentation.runOnMainSync {
            val web = webViews().first { it.isShown && it.url.orEmpty().contains(resource) }
            val location = IntArray(2)
            web.getLocationOnScreen(location)
            coords[0] = location[0] + point.getDouble(0).toFloat() * web.width
            coords[1] = location[1] + point.getDouble(1).toFloat() * web.height
        }
        sendTap(coords)
    }
    private fun sendTap(coords: FloatArray) {
        val now = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val event = MotionEvent.obtain(
                now,
                now + if (action == MotionEvent.ACTION_UP) 80 else 0,
                action,
                coords[0],
                coords[1],
                0,
            )
            instrumentation.sendPointerSync(event)
            event.recycle()
        }
        instrumentation.waitForIdleSync()
    }

    private fun scrollTable() {
        val rect = JSONArray(
            evaluate(
                "ch1.xhtml",
                "(function(){var e=document.querySelector('#wide').parentElement," +
                    "r=Array.from(e.getClientRects()).find(function(r){return r.right>0&&r.x<innerWidth&&" +
                    "r.bottom>0&&r.y<innerHeight;}),l=Math.max(0,r.x),w=Math.min(innerWidth,r.right)-l;" +
                    "return [(l+w*.8)/innerWidth,(Math.max(0,r.y)+Math.min(innerHeight,r.bottom))" +
                    "/2/innerHeight,w*.6/innerWidth];})()",
            ),
        )
        val point = FloatArray(3)
        instrumentation.runOnMainSync {
            val web = webViews().first { it.isShown && it.url.orEmpty().contains("ch1.xhtml") }
            val origin = IntArray(2)
            web.getLocationOnScreen(origin)
            val visible = android.graphics.Rect()
            check(web.getGlobalVisibleRect(visible)) { "EPUB 页面不可见" }
            val margin = 8f
            point[0] = (origin[0] + rect.getDouble(0).toFloat() * web.width)
                .coerceIn(visible.left + margin, visible.right - margin)
            point[1] = (origin[1] + rect.getDouble(1).toFloat() * web.height)
                .coerceIn(visible.top + margin, visible.bottom - margin)
            point[2] = (rect.getDouble(2).toFloat() * web.width).coerceAtMost(point[0] - visible.left - margin)
            check(point[2] > 0f) { "表格没有可滑动的屏幕空间" }
            check(web.hasWindowFocus()) { "EPUB 窗口未获得焦点，请保持测试设备处于应用前台" }
        }
        val hit = evaluate(
            "ch1.xhtml",
            "(function(){var e=document.elementFromPoint(${rect.getDouble(0)}*innerWidth," +
                "${rect.getDouble(1)}*innerHeight);return !!(e&&e.closest('.shenread-reader-overflow'));})()",
        )
        assertEquals("滑动起点未命中表格", "true", hit)
        val down = SystemClock.uptimeMillis()
        for (index in 0..11) {
            val action = when (index) {
                0 -> MotionEvent.ACTION_DOWN
                11 -> MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            val event = MotionEvent.obtain(
                down,
                SystemClock.uptimeMillis(),
                action,
                point[0] - point[2] * index / 11f,
                point[1],
                0,
            )
            event.source = android.view.InputDevice.SOURCE_TOUCHSCREEN
            instrumentation.sendPointerSync(event)
            event.recycle()
            SystemClock.sleep(25)
        }
    }
}
