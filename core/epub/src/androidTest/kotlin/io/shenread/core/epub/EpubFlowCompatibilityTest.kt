@file:Suppress("MagicNumber", "LongMethod")

package io.shenread.core.epub

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.lifecycle.Lifecycle
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Real Readium locators, selection callbacks, recycler races and stopped state. */
class EpubFlowCompatibilityTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val report = JSONObject()
    private suspend fun <T> main(action: suspend () -> T): T = withContext(Dispatchers.Main) { action() }
    private fun activity() = requireNotNull(FlowCompatibilityState.current)
    private fun flow() = activity().flow
    private suspend fun awaitReady(): Unit = withTimeout(20_000) {
        while (main {
                flow().session?.continuous == null || flow().failure != null ||
                    flow().view?.hasWindowFocus() != true ||
                    !flow().chapters.values.any { it.ready && it.index in flow().visuals }
            }
        ) {
            main { check(flow().failure == null) { flow().failure.orEmpty() } }
            delay(30)
        }
        while (main {
                flow().javaClass.getDeclaredField("pending").apply { isAccessible = true }.get(flow()) != null
            }
        ) {
            main { check(flow().failure == null) { flow().failure.orEmpty() } }
            delay(30)
        }
        delay(150)
        main {
            flow().chapters.values.filter { it.ready }.forEach {
                assertTrue(
                    "原生 WebView 必须保持有限窗口：${it.web()?.height}/${flow().viewportHeight}",
                    (it.web()?.height ?: 0) in 1..flow().viewportHeight,
                )
            }
        }
    }
    private suspend fun go(at: Int, progression: Double = 0.0) {
        main {
            assertTrue(
                FlowCompatibilityState.session.go(
                    FlowCompatibilityState.session.metadata.readingOrder[at].copy(progression = progression),
                ),
            )
        }
        delay(250)
        main {
            val f = flow()
            report.put(
                "navigationState",
                JSONObject().put("target", at).put("count", f.list.adapter?.itemCount)
                    .put(
                        "first",
                        f.layout.findFirstVisibleItemPosition(),
                    ).put("layoutRequested", f.list.isLayoutRequested)
                    .put("suppressed", f.list.isLayoutSuppressed).put("computing", f.list.isComputingLayout)
                    .put(
                        "pendingPosition",
                        f.layout.javaClass.superclass!!.getDeclaredField("mPendingScrollPosition").apply {
                            isAccessible =
                                true
                        }.get(f.layout),
                    )
                    .put(
                        "rows",
                        org.json.JSONArray(
                            (0 until f.list.childCount).map {
                                f.list.getChildAt(it).let { v -> "${v.tag}:${v.top},${v.height}" }
                            },
                        ),
                    ),
            )
        }
        awaitReady()
    }

    @Test fun bookmarkLookupAndSelectionEditingKeepOriginalCoordinatesAfterRecycling() = exercise(
        "business",
    ) { scenario ->
        go(1, .45)
        val bounds = main { android.graphics.Rect().also { flow().list.getGlobalVisibleRect(it) } }
        val down = SystemClock.uptimeMillis()
        pointer(down, MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
        delay(50)
        pointer(down, MotionEvent.ACTION_UP, bounds.exactCenterX(), bounds.exactCenterY())
        withTimeout(3_000) { while (FlowCompatibilityState.taps == 0) delay(20) }
        val saved = main { requireNotNull(FlowCompatibilityState.session.editingLocation()) }
        report.put("bookmark", saved.toString())
        assertEquals("OPS/c1.xhtml", saved.href)
        assertFalse(saved.highlight.isNullOrBlank())
        assertFalse(saved.cssSelector.isNullOrBlank())
        go(7)
        assertFalse(main { 1 in flow().chapters })
        main { assertTrue(FlowCompatibilityState.session.go(saved)) }
        awaitReady()
        val top = main { requireNotNull(flow().chapters[1]).topOf(saved) }
        val offset = main { -(flow().layout.findViewByPosition(1)?.top ?: 0) }
        assertTrue("书签返回应定位原文字：$top / $offset", kotlin.math.abs(top - offset) < 8)
        selectWord("lookup")
        val expectedWord =
            main {
                flow().chapters.values.first {
                    it.selection != null
                }.navigator?.currentSelection()?.locator?.text?.highlight
            }
        toolbar("查词")
        awaitSelectionStage("lookup-callback-received") { !FlowCompatibilityState.lookup.isNullOrBlank() }
        assertEquals(expectedWord, FlowCompatibilityState.lookup)
        awaitReady()
        report.put(
            "afterLookup",
            FlowCompatibilityState.location.toString(),
        ).put("lookup", FlowCompatibilityState.lookup)
        selectWord("edit")
        toolbar("修改")
        awaitSelectionStage("edit-callback-received") { FlowCompatibilityState.edit != null }
        val edit = requireNotNull(FlowCompatibilityState.edit)
        assertEquals(saved.href, edit.href)
        assertFalse(edit.highlight.isNullOrBlank())
        assertNotNull(edit.cssSelector)
        assertFalse(edit.href.contains("_shenread_part="))
        report.put(
            "bookmark",
            saved.toString(),
        ).put("lookup", FlowCompatibilityState.lookup).put("selection", edit.toString())
        scenario.recreate()
        awaitReady()
        assertEquals(saved.href, FlowCompatibilityState.location?.href)
    }

    @Test fun rapidReverseFlingStopResumeAndLateCallbacksDoNotResurrectReleasedChapters() =
        exercise("lifecycle") { scenario ->
            repeat(12) { at ->
                go(if (at % 2 == 0) 1 else 6, .8)
                gesture(up = at % 2 == 0, cancel = at % 3 == 0)
                gesture(up = at % 2 != 0)
            }
            go(3, .4)
            val saved = main { requireNotNull(FlowCompatibilityState.session.editingLocation()) }
            repeat(4) { cycle ->
                scenario.moveToState(Lifecycle.State.CREATED)
                main {
                    // A user/app navigation can arrive while FragmentManager has saved its state.
                    assertTrue(FlowCompatibilityState.session.go(saved))
                    flow().chapters.values.forEach { chapter ->
                        chapter.web()?.evaluateJavascript(
                            "var d=document.createElement('div');d.style.height='20px';document.body.appendChild(d);",
                            null,
                        )
                    }
                }
                delay(180)
                scenario.moveToState(Lifecycle.State.RESUMED)
                awaitReady()
                assertEquals(saved.href, FlowCompatibilityState.location?.href)
                main {
                    assertTrue("后台恢复不能复活大量离屏容器", flow().chapters.size <= 3)
                    assertNull(flow().failure)
                    assertTrue(flow().chapters.all { (index, child) -> child.index == index && child.isAdded })
                }
                if (cycle == 1) {
                    scenario.recreate()
                    awaitReady()
                }
            }
            go(7)
            delay(400)
            assertFalse(main { 3 in flow().chapters })
            report.put("rapidGestureSequences", 24).put("stopResumeCycles", 4).put(
                "residentAtEnd",
                main {
                    flow().chapters.size
                },
            )
        }

    @Test fun scrollingPublishesProgressBeforeResolvingTheSettledTextAnchor() = exercise("scroll-anchor") {
        go(1, .25)
        val start = requireNotNull(FlowCompatibilityState.location?.progression)
        main { flow().list.smoothScrollBy(0, flow().viewportHeight / 2, null, 1400) }
        withTimeout(10_000) {
            while (main {
                    val position = FlowCompatibilityState.location
                    flow().list.scrollState == RecyclerView.SCROLL_STATE_IDLE ||
                        (position?.progression ?: 0.0) <= start || position?.cssSelector != null
                }
            ) {
                delay(20)
            }
        }
        withTimeout(10_000) {
            while (main {
                    val position = FlowCompatibilityState.location
                    flow().list.scrollState != RecyclerView.SCROLL_STATE_IDLE ||
                        position?.cssSelector.isNullOrBlank() || position?.highlight.isNullOrBlank()
                }
            ) {
                delay(20)
            }
        }
        main {
            val settled = requireNotNull(FlowCompatibilityState.location)
            assertEquals("OPS/c1.xhtml", settled.href)
            assertTrue(requireNotNull(settled.progression) > start)
            assertEquals(settled, FlowCompatibilityState.session.editingLocation())
        }
    }

    @Test fun captureReadsTheVisibleScrollPositionBeforeTheNextProgressCallback() = exercise("capture-scroll") {
        go(1, .25)
        main { flow().list.smoothScrollBy(0, flow().viewportHeight / 2, null, 1400) }
        withTimeout(10_000) {
            while (main {
                    val published = FlowCompatibilityState.location?.progression ?: 0.0
                    val captured = FlowCompatibilityState.session.captureReadingLocation()?.progression ?: 0.0
                    flow().list.scrollState != RecyclerView.SCROLL_STATE_SETTLING || captured <= published
                }
            ) {
                delay(16)
            }
        }
    }

    @Test fun coldRequestsReflowAndNarrowViewportKeepTheLatestTextAnchor() = exercise("reflow") { scenario ->
        go(0)
        main { FlowCompatibilityState.session.backward() }
        delay(250)
        main {
            assertEquals(0, flow().layout.findFirstVisibleItemPosition())
            assertEquals(0, flow().layout.findViewByPosition(0)?.top)
        }
        go(7, 1.0)
        val tail = main { requireNotNull(flow().layout.findViewByPosition(7)).top }
        main { FlowCompatibilityState.session.forward() }
        delay(300)
        main { assertEquals(tail, requireNotNull(flow().layout.findViewByPosition(7)).top) }
        report.put("firstLastEdgeStable", true)
        repeat(4) {
            go(1, .8)
            go(0, .1)
        }
        repeat(16) { at ->
            main {
                assertTrue(
                    FlowCompatibilityState.session.go(
                        FlowCompatibilityState.session.metadata.readingOrder[
                            at %
                                8,
                        ].copy(progression = .6),
                    ),
                )
            }
            delay(20)
        }
        go(4, .6)
        val saved = main { requireNotNull(FlowCompatibilityState.session.editingLocation()) }
        report.put("bookmark", saved.toString())
        main {
            FlowCompatibilityState.settings = FlowCompatibilityState.settings.copy(textSizeSp = 30f)
            activity().bind()
        }
        awaitReady()
        val afterFont = main {
            requireNotNull(flow().chapters[4]).topOf(saved) +
                requireNotNull(flow().layout.findViewByPosition(4)).top
        }
        assertTrue("改字号后原文字应留在首行附近：$afterFont", kotlin.math.abs(afterFont) < 100)
        main {
            flow().list.layoutParams =
                flow().list.layoutParams.apply { width = (384 * activity().resources.displayMetrics.density).toInt() }
        }
        delay(200)
        awaitReady()
        val afterNarrow = main {
            requireNotNull(flow().chapters[4]).topOf(saved) +
                requireNotNull(flow().layout.findViewByPosition(4)).top
        }
        assertTrue("窄视口恢复应保持原文字：$afterNarrow", kotlin.math.abs(afterNarrow) < 100)
        assertEquals(saved.href, FlowCompatibilityState.location?.href)
        assertEquals(saved.cssSelector, FlowCompatibilityState.location?.cssSelector)
        assertEquals(saved.highlight, FlowCompatibilityState.location?.highlight)
        report.put("cancelledColdRequests", 16).put("afterFontTextY", afterFont).put("afterNarrowTextY", afterNarrow)
    }

    private fun exercise(label: String, test: suspend (ActivityScenario<FlowCompatibilityActivity>) -> Unit): Unit =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val file = File(context.filesDir, "flow-business-${UUID.randomUUID()}.epub")
            fixture(file)
            val session = withContext(Dispatchers.IO) { EpubEngines.create(context).open(file.path) as ReadiumSession }
            FlowCompatibilityState.session = session
            FlowCompatibilityState.location = null
            FlowCompatibilityState.lookup = null
            FlowCompatibilityState.edit = null
            FlowCompatibilityState.taps = 0
            FlowCompatibilityState.settings = ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL)
            var scenario: ActivityScenario<FlowCompatibilityActivity>? = null
            try {
                scenario = ActivityScenario.launch(FlowCompatibilityActivity::class.java)
                awaitReady()
                test(scenario)
                report.put("success", true)
            } catch (error: Throwable) {
                report.put("success", false).put("error", error.stackTraceToString())
                withContext(NonCancellable) {
                    main {
                        FlowCompatibilityState.current?.flow?.let { f ->
                            report.put(
                                "list",
                                "${f.list.width}x${f.list.height}, count=${f.list.childCount}, " +
                                    "scroll=${f.list.scrollState}",
                            )
                            report.put("visuals", f.visuals.toString()).put("heights", f.heights.toString())
                            for (name in listOf("pending", "paused", "appearanceKey", "width", "height")) {
                                report.put(
                                    name,
                                    f.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(f)?.toString()
                                        ?: "null",
                                )
                            }
                            report.put(
                                "chapters",
                                org.json.JSONArray(
                                    f.chapters.map { (at, ch) ->
                                        JSONObject().put("index", at)
                                            .put("ready", ch.ready).put("view", "${ch.view?.width}x${ch.view?.height}")
                                            .put("web", "${ch.web()?.width}x${ch.web()?.height}")
                                            .put(
                                                "dom",
                                                ch.navigator?.evaluateJavascript(
                                                    "JSON.stringify({state:document.readyState," +
                                                        "generation:window.__shenreadFlowGeneration," +
                                                        "height:document.body&&document.body.scrollHeight})",
                                                ),
                                            )
                                    },
                                ),
                            )
                        }
                    }
                }
                throw error
            } finally {
                withContext(NonCancellable) {
                    scenario?.close()
                    main { session.close() }
                    File(context.filesDir, "flow-$label.json").writeText(report.toString(2))
                    file.delete()
                }
            }
        }

    private fun selectionStage(stage: String) {
        report.put("selectionStage", stage)
        android.util.Log.i("EpubSelectionTest", stage)
    }

    private suspend fun awaitSelectionStage(stage: String, reached: suspend () -> Boolean) {
        selectionStage("waiting-for-$stage")
        val completed = withTimeoutOrNull(8_000) {
            while (!reached()) delay(30)
            true
        }
        assertEquals("Timed out waiting for $stage", true, completed)
        selectionStage(stage)
    }

    private suspend fun selectWord(action: String) {
        selectionStage("finding-visible-text-for-$action")
        val point = main {
            val at = flow().layout.findFirstVisibleItemPosition()
            val chapter = flow().chapters.getValue(at)
            val web = requireNotNull(chapter.web())
            val visible = Rect()
            check(web.getGlobalVisibleRect(visible)) { "The chapter WebView is outside the viewport" }
            val origin = IntArray(2).also(web::getLocationOnScreen)
            val raw = requireNotNull(chapter.navigator).evaluateJavascript(
                """
                (()=>{const scale=${web.width}/innerWidth;
                  const left=(${visible.left - origin[0]}+${visible.width()}*.3)/scale;
                  const right=(${visible.right - origin[0]}-${visible.width()}*.3)/scale;
                  const top=(${visible.top - origin[1]}+${visible.height()}*.2)/scale;
                  const bottom=(${visible.bottom - origin[1]}-${visible.height()}*.2)/scale;
                  const walker=document.createTreeWalker(document.body,NodeFilter.SHOW_TEXT);
                  const range=document.createRange();let node;
                  while(node=walker.nextNode()){
                    if(!node.textContent.trim()||!node.parentElement.getClientRects().length)continue;
                    for(let i=0;i<node.length;i++){
                      if(/\s/.test(node.textContent[i]))continue;
                      range.setStart(node,i);range.setEnd(node,i+1);
                      const rect=range.getBoundingClientRect();
                      if(rect.width>0&&rect.left>left&&rect.right<right&&rect.top>top&&rect.bottom<bottom){
                        return {x:(rect.left+rect.right)/2,y:(rect.top+rect.bottom)/2,width:innerWidth};
                      }
                    }
                  }
                  return null;
                })();
                """.trimIndent(),
            )
            check(raw != null && raw != "null") { "No visible text in the middle of the chapter viewport" }
            val p = JSONObject(raw)
            val scale = web.width / p.getDouble("width")
            Pair(
                (origin[0] + p.getDouble("x") * scale).toFloat(),
                (origin[1] + p.getDouble("y") * scale).toFloat(),
            )
        }
        val down = SystemClock.uptimeMillis()
        pointer(down, MotionEvent.ACTION_DOWN, point.first, point.second)
        delay(ViewConfiguration.getLongPressTimeout().toLong() + 300)
        pointer(down, MotionEvent.ACTION_UP, point.first, point.second)
        awaitSelectionStage("$action-action-mode-started") {
            main { flow().chapters.values.any { it.selection != null } }
        }
        delay(250)
    }
    private suspend fun toolbar(label: String) {
        val action = if (label == "查词") "lookup" else "edit"
        main {
            val current = flow()
            val mode = requireNotNull(current.chapters.values.firstNotNullOfOrNull { it.selection })
            val id = if (label == "查词") R.id.epub_lookup else R.id.epub_edit
            // 选文菜单由上层界面绘制；此处检查真实选区与适配层回调。
            assertNull(mode.menu.findItem(id))
            val session = requireNotNull(current.session)
            selectionStage("reading-selection-for-$action")
            val selection = requireNotNull(session.currentTextSelection())
            selectionStage("dispatching-$action")
            if (label == "查词") current.lookup(selection.text) else current.edit(selection.location)
            session.clearTextSelection()
        }
    }
    private suspend fun gesture(up: Boolean, cancel: Boolean = false) {
        val bounds = main { android.graphics.Rect().also { flow().list.getGlobalVisibleRect(it) } }
        val x = bounds.exactCenterX()
        val y = bounds.top + bounds.height() * if (up) .8f else .2f
        val end = bounds.top + bounds.height() * if (up) .2f else .8f
        val down = SystemClock.uptimeMillis()
        pointer(down, MotionEvent.ACTION_DOWN, x, y)
        for (at in 1..8) {
            delay(10)
            pointer(down, MotionEvent.ACTION_MOVE, x, y + (end - y) * at / 8)
        }
        pointer(down, if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, x, end)
        delay(60)
    }
    private fun pointer(down: Long, action: Int, x: Float, y: Float) {
        val properties = arrayOf(
            MotionEvent.PointerProperties().apply {
                id = 0
                toolType = MotionEvent.TOOL_TYPE_FINGER
            },
        )
        val coords = arrayOf(
            MotionEvent.PointerCoords().apply {
                this.x = x
                this.y = y
                pressure = 1f
                size = 1f
            },
        )
        val event = MotionEvent.obtain(
            down, SystemClock.uptimeMillis(), action, 1, properties, coords, 0, 0, 1f, 1f, 0, 0,
            InputDevice.SOURCE_TOUCHSCREEN, 0,
        )
        try {
            instrumentation.sendPointerSync(event)
        } finally {
            event.recycle()
        }
    }
    private fun fixture(file: File) = ZipOutputStream(file.outputStream()).use { zip ->
        fun entry(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        entry("mimetype", "application/epub+zip")
        entry(
            "META-INF/container.xml",
            """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">""" +
                """<rootfiles><rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/>""" +
                "</rootfiles></container>",
        )
        entry(
            "OPS/book.opf",
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">""" +
                """<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""" +
                """<dc:identifier id="id">flow-business</dc:identifier><dc:title>Flow business</dc:title>""" +
                """<dc:language>en</dc:language><meta property="dcterms:modified">2026-11-12T00:00:00Z</meta>""" +
                "</metadata><manifest>" +
                (0..7).joinToString("") { "<item id='c$it' href='c$it.xhtml' media-type='application/xhtml+xml'/>" } +
                "</manifest><spine>" + (0..7).joinToString("") { "<itemref idref='c$it'/>" } + "</spine></package>",
        )
        for (at in 0..7) {
            entry(
                "OPS/c$at.xhtml",
                """<html xmlns="http://www.w3.org/1999/xhtml"><head>""" +
                    "<title>Chapter $at</title></head><body>" +
                    (0..139).joinToString("") {
                        "<p id='p$it'>chapter $at paragraph $it. Reading selection and correction must " +
                            "keep the original chapter and precise text position. " +
                            "Stable bookmarks survive recycling and background restoration.</p>"
                    } + "</body></html>",
            )
        }
    }
}
