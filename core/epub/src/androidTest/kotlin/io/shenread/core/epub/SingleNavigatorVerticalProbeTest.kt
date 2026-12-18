@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewGroup
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Real Readium, native WebViews and real-time pointer input in an isolated test-only Activity. */
class SingleNavigatorVerticalProbeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val report = JSONObject().put("readiumVersion", BuildConfig.READIUM_VERSION)
    private suspend fun current() = withContext(Dispatchers.Main) { requireNotNull(SingleNavigatorProbe.activity) }
    private suspend fun ready(): SingleNavigatorProbeActivity = withTimeout(20_000) {
        while (true) {
            withContext(Dispatchers.Main) {
                check(SingleNavigatorProbe.failures.isEmpty()) { SingleNavigatorProbe.failures.joinToString() }
                SingleNavigatorProbe.activity?.takeUnless { it.paper.inFlight || !it.paper.hasWindowFocus() }
            }?.let { return@withTimeout it }
            delay(20)
        }
        error("unreachable")
    }
    private suspend fun jump(at: Int, end: Boolean = false, label: String = "prepare") {
        withContext(Dispatchers.Main) { assertTrue(current().jump(at, end, label)) }
        ready()
    }
    private suspend fun href(): String = withContext(Dispatchers.Main) {
        current().navigator.currentLocator.value.href.toString()
    }
    private suspend fun js(code: String): String =
        withContext(Dispatchers.Main) { script(requireNotNull(current().visibleWeb()), code) }

    @Test fun validateOneFullPublicationNavigatorWithVerticalEdgeHandoffAndRestoration() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.filesDir, "single-navigator-${UUID.randomUUID()}.epub")
        fixture(file)
        val events = Collections.synchronizedList(mutableListOf<Perf.Event>())
        val session =
            withContext(Dispatchers.IO) {
                EpubEngines.create(context).open(file.path, revision = sha256(file.readBytes())) as ReadiumSession
            }
        SingleNavigatorProbe.session = session
        SingleNavigatorProbe.activity = null
        SingleNavigatorProbe.initial = null
        SingleNavigatorProbe.switches.clear()
        SingleNavigatorProbe.failures.clear()
        var activity: ActivityScenario<SingleNavigatorProbeActivity>? = null
        Perf.sink = events::add
        try {
            activity = ActivityScenario.launch(SingleNavigatorProbeActivity::class.java)
            val first = ready()
            val navigatorId = withContext(Dispatchers.Main) { System.identityHashCode(first.navigator) }
            delay(800)
            val initialHref = href()
            val preloaded = withContext(Dispatchers.Main) {
                JSONArray(
                    current().allWebs().map { web ->
                        JSONObject().put("url", web.url).put("progress", web.progress)
                            .put("visible", web.getGlobalVisibleRect(Rect()))
                    },
                )
            }
            report.put("preloadedResources", preloaded)
            assertEquals("预加载不能改变当前阅读章节", "OPS/c0.xhtml", initialHref)
            assertTrue(preloaded.toString().contains("c1.xhtml"))
            report.put("geometryBeforeDrag", js(GEOMETRY))
            report.put(
                "nativeCanScrollBeforeDrag",
                withContext(Dispatchers.Main) {
                    requireNotNull(current().visibleWeb()).canScrollVertically(1)
                },
            )

            // Chapter content scrolls natively without replacing its navigation container.
            gesture(up = true)
            delay(200)
            val withinY = withContext(Dispatchers.Main) { requireNotNull(current().visibleWeb()).scrollY }
            report.put("geometryAfterDrag", js(GEOMETRY)).put("hrefAfterDrag", href()).put("nativeYAfterDrag", withinY)
            assertTrue("章内没有发生原生纵向滚动", withinY > 0)
            report.put("nativeScrollYAfterDrag", withinY)

            jump(0, end = true)
            withContext(Dispatchers.Main) { current().paper.enabledAdapter = false }
            gesture(up = true)
            delay(300)
            report.put("nativeVerticalEdgeCrossesAutomatically", href() != initialHref)
            assertEquals("基线使用禁用分页手势的纵向配置", initialHref, href())
            withContext(Dispatchers.Main) { current().paper.enabledAdapter = true }

            val beforeCancel = SingleNavigatorProbe.switches.size
            gesture(up = true, cancel = true)
            delay(100)
            assertEquals(initialHref, href())
            assertEquals(beforeCancel, SingleNavigatorProbe.switches.size)
            gesture(up = true, fraction = .025f)
            delay(100)
            assertEquals("小幅章尾拖动不应误切章", initialHref, href())
            report.put("cancelAndShortDragKeepChapter", true)

            gesture(up = true)
            ready()
            assertEquals("OPS/c1.xhtml", href())
            withContext(Dispatchers.Main) { assertEquals(0, requireNotNull(current().visibleWeb()).scrollY) }
            delay(220)
            gesture(up = false)
            ready()
            assertEquals(initialHref, href())
            withContext(Dispatchers.Main) {
                assertFalse("返回上一章必须定位章尾", requireNotNull(current().visibleWeb()).canScrollVertically(1))
            }
            report.put("edgeNextAndPreviousTail", true)

            delay(220)
            withContext(Dispatchers.Main) {
                assertTrue(current().requestResource(true))
                assertFalse("进行中的切章不能排队第二次请求", current().requestResource(true))
            }
            ready()
            assertEquals("OPS/c1.xhtml", href())
            report.put("rapidRequestDoesNotSkipChapter", true)

            delay(220)
            jump(0)
            withContext(Dispatchers.Main) {
                assertFalse(current().requestResource(false))
                assertTrue("无效书首请求不能阻止立即反向", current().requestResource(true))
            }
            ready()
            delay(220)
            jump(3, end = true)
            withContext(Dispatchers.Main) {
                assertFalse(current().requestResource(true))
                assertTrue("无效书尾请求不能阻止立即反向", current().requestResource(false))
            }
            ready()
            report.put("bookEndsReleaseImmediately", true)

            val selectedHref = href()
            val word = JSONObject(
                js(
                    "(function(){var e=document.querySelector('#p40'),r=document.createRange();" +
                        "r.setStart(e.firstChild,0);r.setEnd(e.firstChild,8);var b=r.getBoundingClientRect();" +
                        "return {x:(b.left+b.right)/2,y:(b.top+b.bottom)/2,scale:devicePixelRatio};})()",
                ),
            )
            val bounds =
                withContext(Dispatchers.Main) {
                    Rect().also { requireNotNull(current().visibleWeb()).getGlobalVisibleRect(it) }
                }
            hold(
                bounds.left + (word.getDouble("x") * word.getDouble("scale")).toFloat(),
                bounds.top + (word.getDouble("y") * word.getDouble("scale")).toFloat(),
            )
            withTimeout(3_000) { while (withContext(Dispatchers.Main) { current().selectionMode == null }) delay(20) }
            assertEquals("true", js("getSelection().toString().length>0"))
            gesture(up = true)
            delay(200)
            assertEquals("选文手势不能触发章尾切换", selectedHref, href())
            withContext(Dispatchers.Main) {
                current().selectionMode?.finish()
                current().navigator.clearSelection()
            }
            report.put("longPressSelectionDoesNotTurnChapter", true)

            // The target is not resident after moving to the other end of the publication.
            repeat(3) { at ->
                jump(3)
                val resident =
                    withContext(Dispatchers.Main) {
                        current().allWebs().any { it.url.orEmpty().endsWith("OPS/c1.xhtml") }
                    }
                jump(1, label = if (resident) "retained-target-$at" else "cold-dom-$at")
            }
            repeat(3) { at ->
                jump(0)
                jump(1, label = "warm-next-$at")
                jump(0, end = true, label = "warm-previous-$at")
            }
            withContext(Dispatchers.Main) {
                assertEquals(navigatorId, System.identityHashCode(current().navigator))
                assertEquals(
                    1,
                    current().supportFragmentManager.fragments.count {
                        it is org.readium.r2.navigator.epub.EpubNavigatorFragment
                    },
                )
            }
            report.put("oneNavigatorAcrossResources", true)

            val anchor = EpubLocation("OPS/c1.xhtml", fragments = listOf("p20"))
            withContext(Dispatchers.Main) { assertTrue(current().go(anchor, "anchor")) }
            ready()
            delay(200)
            val firstVisible = js(FIRST_VISIBLE)
            val bookmark =
                withContext(Dispatchers.Main) {
                    requireNotNull(current().navigator.firstVisibleElementLocator()).toApp()
                }
            report.put("firstVisibleBeforeResize", firstVisible)
            withContext(Dispatchers.Main) {
                val host = current()
                host.paper.layoutParams =
                    android.widget.FrameLayout.LayoutParams(
                        (384 * host.resources.displayMetrics.density).toInt(),
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
            }
            delay(350)
            report.put("narrowWidthPx", withContext(Dispatchers.Main) { current().paper.width })
            report.put("firstVisibleAfterAutomaticResize", js(FIRST_VISIBLE))
            withContext(Dispatchers.Main) { assertTrue(current().go(bookmark, "narrow-anchor")) }
            ready()
            delay(100)
            assertEquals("窄屏重排后应能回到同一段落", firstVisible, js(FIRST_VISIBLE))
            withContext(Dispatchers.Main) {
                current().paper.layoutParams =
                    android.widget.FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT,
                    )
            }
            delay(350)
            report.put("wideWidthPx", withContext(Dispatchers.Main) { current().paper.width })
            withContext(Dispatchers.Main) { assertTrue(current().go(bookmark, "wide-anchor")) }
            ready()
            delay(100)
            assertEquals(firstVisible, js(FIRST_VISIBLE))
            report.put("explicitAnchorRestoresAfterWidthChanges", true)

            val old = current()
            withContext(Dispatchers.Main) { old.recreate() }
            withTimeout(15_000) {
                while (SingleNavigatorProbe.activity == null ||
                    SingleNavigatorProbe.activity === old
                ) {
                    delay(20)
                }
            }
            ready()
            delay(200)
            val nativeRestored = js(FIRST_VISIBLE)
            report.put("firstVisibleAfterActivityRecreation", nativeRestored)
                .put("sdkProgressOnlyRestorationExact", nativeRestored == firstVisible)
            withContext(Dispatchers.Main) { assertTrue(current().go(bookmark, "recreated-rich-anchor")) }
            ready()
            delay(100)
            assertEquals("样式稳定后使用完整锚点必须回到原段落", firstVisible, js(FIRST_VISIBLE))
            report.put("richAnchorRestorationAfterRecreation", true)
            assertTrue(events.none { it.name == "epub.snapshot" })
            report.put("snapshotEvents", events.count { it.name == "epub.snapshot" }).put("success", true)
        } finally {
            report.put(
                "switches",
                JSONArray(SingleNavigatorProbe.switches),
            ).put("failures", JSONArray(SingleNavigatorProbe.failures))
            File(context.filesDir, "single-navigator-vertical-report.json").writeText(report.toString(2))
            Perf.sink = null
            withContext(Dispatchers.Main) { SingleNavigatorProbe.activity?.finish() }
            activity?.close()
            withContext(Dispatchers.Main) { session.close() }
            file.delete()
        }
        Unit
    }

    /** Optional read-only copy of a user's real publication; never opens its main-app record. */
    @Test fun measureSingleNavigatorOnRealPublicationCopy() = runBlocking {
        assumeTrue(InstrumentationRegistry.getArguments().getString("diagnoseSingleNavigatorRealBook") == "true")
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.filesDir, "single-navigator-reference.epub")
        assumeTrue(file.isFile)
        val session =
            withContext(Dispatchers.IO) {
                EpubEngines.create(context).open(file.path, revision = sha256(file.readBytes())) as ReadiumSession
            }
        SingleNavigatorProbe.session = session
        SingleNavigatorProbe.activity = null
        val original = session.metadata.readingOrder[2].copy(progression = 1.0)
        SingleNavigatorProbe.initial = original
        val rendered = session.renderLocation(original)
        val at = session.renderOrder.indexOfFirst { it.href == rendered.href }
        check(at >= 0 && at < session.renderOrder.lastIndex)
        SingleNavigatorProbe.switches.clear()
        SingleNavigatorProbe.failures.clear()
        var activity: ActivityScenario<SingleNavigatorProbeActivity>? = null
        val result = JSONObject().put(
            "sourceBytes",
            file.length(),
        ).put("originalChapters", session.metadata.readingOrder.size)
            .put("renderResources", session.renderOrder.size).put("startOriginalHref", original.href)
            .put("nextOriginalHref", session.originalLocation(session.renderOrder[at + 1]).href)
        try {
            activity = ActivityScenario.launch(SingleNavigatorProbeActivity::class.java)
            val first = ready()
            val id = withContext(Dispatchers.Main) { System.identityHashCode(first.navigator) }
            repeat(3) { round ->
                jump(at, end = true)
                jump(at + 1, label = "real-next-$round")
                jump(at, end = true, label = "real-previous-$round")
            }
            withContext(Dispatchers.Main) { assertEquals(id, System.identityHashCode(current().navigator)) }
            result.put("oneNavigator", true).put("success", true)
        } finally {
            result.put(
                "switches",
                JSONArray(SingleNavigatorProbe.switches),
            ).put("failures", JSONArray(SingleNavigatorProbe.failures))
            File(context.filesDir, "single-navigator-real-report.json").writeText(result.toString(2))
            withContext(Dispatchers.Main) { SingleNavigatorProbe.activity?.finish() }
            activity?.close()
            withContext(Dispatchers.Main) { session.close() }
            file.delete()
        }
        Unit
    }

    /** 上一条中断的注入手势可能仍占用系统指针；只清理测试设备上的注入状态。 */
    private fun resetInjectedTouch(x: Float, y: Float) {
        val now = SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, x, y, 0).also {
            it.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                instrumentation.uiAutomation.injectInputEvent(it, true)
            } finally {
                it.recycle()
            }
        }
    }

    private suspend fun hold(x: Float, y: Float) {
        resetInjectedTouch(x, y)
        val down = SystemClock.uptimeMillis()
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).also {
                it.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue(instrumentation.uiAutomation.injectInputEvent(it, true))
                } finally {
                    it.recycle()
                }
            }
            if (action == MotionEvent.ACTION_DOWN) delay(android.view.ViewConfiguration.getLongPressTimeout() + 200L)
        }
    }

    private suspend fun gesture(up: Boolean, cancel: Boolean = false, fraction: Float = .4f) {
        val bounds = withContext(Dispatchers.Main) { Rect().also { current().paper.getGlobalVisibleRect(it) } }
        val x = bounds.exactCenterX()
        val start = bounds.top + bounds.height() * if (up) .75f else .25f
        val end = start + bounds.height() * fraction * if (up) -1 else 1
        resetInjectedTouch(x, start)
        val down = SystemClock.uptimeMillis()
        for (step in 0..12) {
            val time = down + step * 18
            delay((time - SystemClock.uptimeMillis()).coerceAtLeast(0))
            val action = when (step) {
                0 -> MotionEvent.ACTION_DOWN
                12 -> if (cancel) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP
                else -> MotionEvent.ACTION_MOVE
            }
            MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, start + (end - start) * step / 12, 0).also {
                it.source = InputDevice.SOURCE_TOUCHSCREEN
                try {
                    assertTrue(instrumentation.uiAutomation.injectInputEvent(it, true))
                } finally {
                    it.recycle()
                }
            }
        }
    }

    internal fun fixture(file: File) = ZipOutputStream(file.outputStream()).use { zip ->
        fun entry(name: String, text: String) {
            zip.putNextEntry(ZipEntry(name))
            zip.write(text.toByteArray())
            zip.closeEntry()
        }
        entry("mimetype", "application/epub+zip")
        entry(
            "META-INF/container.xml",
            """<container xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles>""" +
                """<rootfile full-path="OPS/book.opf" media-type="application/oebps-package+xml"/>""" +
                "</rootfiles></container>",
        )
        entry(
            "OPS/book.opf",
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id">""" +
                """<metadata xmlns:dc="http://purl.org/dc/elements/1.1/">""" +
                """<dc:identifier id="id">${UUID.randomUUID()}</dc:identifier>""" +
                "<dc:title>单导航容器纵向验证</dc:title><dc:language>zh</dc:language></metadata><manifest>" +
                (0..3).joinToString("") { "<item id='c$it' href='c$it.xhtml' media-type='application/xhtml+xml'/>" } +
                "</manifest><spine>" + (0..3).joinToString("") { "<itemref idref='c$it'/>" } + "</spine></package>",
        )
        repeat(4) { chapter ->
            entry(
                "OPS/c$chapter.xhtml",
                """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>第 $chapter 章</title></head>""" +
                    "<body><h1>第 $chapter 章</h1>" +
                    (1..40).joinToString("") { at ->
                        "<p id='p$at'>第 $chapter 章，第 $at 段。" +
                            "这里验证真实纵向滚动、章节边界与原位恢复。".repeat(6) +
                            "</p>"
                    } +
                    "</body></html>",
            )
        }
    }
    private companion object {
        const val FIRST_VISIBLE = "JSON.stringify(Array.from(document.querySelectorAll('p[id]'))" +
            ".find(p=>p.getBoundingClientRect().bottom>1)?.id)"
        const val GEOMETRY = "JSON.stringify({width:innerWidth,height:innerHeight,y:scrollY," +
            "rootHeight:document.documentElement.scrollHeight," +
            "bodyHeight:document.body.scrollHeight,bodyRect:document.body.getBoundingClientRect().height," +
            "rootOverflow:getComputedStyle(document.documentElement).overflow,bodyOverflow:getComputedStyle(document.body).overflow})"
    }
}
