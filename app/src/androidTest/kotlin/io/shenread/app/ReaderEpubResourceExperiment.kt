@file:Suppress("MagicNumber", "LongMethod", "TooManyFunctions")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Debug
import android.os.Process
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.fragment.app.Fragment
import androidx.fragment.app.FragmentManager
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.epub.EpubSession
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderScreenTimeout
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import java.io.File
import java.io.FileInputStream
import java.lang.ref.WeakReference
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Opt-in, production reader + independent fixture. GC diagnostics never overlap frame windows. */
internal fun ContinuousReadingWorkflowTest.experimentEpubEndurance() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("epubResourceExperiment") == "true")
    workflow("epub", createFixture = ::resourceExperimentFixture) { deps, id, _, activity ->
        val probe = EpubResourceExperiment(activity, "endurance") { condition -> compose.waitUntil(30_000, condition) }
        val originals = deps.books().observeBookshelf().first().filter { it.id != id }
            .associate { it.id to deps.positions().position(it.id) }
        val rounds = InstrumentationRegistry.getArguments().getString("enduranceRounds")?.toIntOrNull() ?: 5
        try {
            probe.awaitMode(ReaderPageTurnEffect.SCROLL)
            probe.sample("opened")
            repeat(rounds) { round ->
                val timings = JSONArray()
                repeat(16) { at ->
                    val index = if (round % 2 == 0) at else 15 - at
                    val started = SystemClock.elapsedRealtime()
                    probe.jump(index, .15)
                    timings.put(SystemClock.elapsedRealtime() - started)
                    if (at % 4 == 0) probe.realSwipe(forward = round % 2 == 0)
                    probe.track()
                    SystemClock.sleep(180)
                }
                probe.row("traversal", JSONObject().put("round", round).put("navigationMs", timings))
                probe.sample("traversal-$round")
            }
            probe.jump(4, .2)
            probe.frames("SCROLL", "real-swipes") {
                repeat(12) {
                    probe.realSwipe(it % 2 == 0)
                    SystemClock.sleep(220)
                }
            }
            probe.sample("after-swipes")
            repeat(4) { cycle ->
                probe.track()
                onReaderMain { it.onBackPressedDispatcher.onBackPressed() }
                probe.awaitShelf()
                SystemClock.sleep(1600)
                probe.sample("closed-$cycle")
                val tag = "shelf-book:${id.value}"
                compose.onNodeWithTag(tag).performClick()
                probe.awaitMode(ReaderPageTurnEffect.SCROLL)
                probe.jump(8, .3)
                probe.sample("reopened-$cycle")
            }
            onReaderMain { it.onBackPressedDispatcher.onBackPressed() }
            probe.awaitShelf()
            SystemClock.sleep(5000)
            probe.sample("final-closed")
            probe.collectReleasedReferences()
            originals.forEach { (book, saved) -> assertEquals("原书阅读位置必须保持不变", saved, deps.positions().position(book)) }
            probe.success()
        } finally {
            probe.save()
        }
    }
}

internal fun ContinuousReadingWorkflowTest.experimentEpubPagedExperience() {
    assumeTrue(InstrumentationRegistry.getArguments().getString("epubResourceExperiment") == "true")
    workflow("epub", createFixture = ::resourceExperimentFixture) { _, _, settings, activity ->
        val probe = EpubResourceExperiment(activity, "paged") { condition -> compose.waitUntil(30_000, condition) }
        val events = Collections.synchronizedList(mutableListOf<Perf.Event>())
        Perf.sink = events::add
        try {
            for (mode in ReaderPageTurnEffect.entries.filter { it != ReaderPageTurnEffect.SCROLL }) {
                val base = ReaderSettings(
                    pageTurnEffect = mode,
                    pageTurnDurationMs = 200,
                    textSizeSp = 22f,
                    useDefaultTextSize = false,
                    screenTimeout = ReaderScreenTimeout.ALWAYS,
                )
                settings.update(base)
                probe.awaitMode(mode)
                probe.jump(4, .2)
                SystemClock.sleep(900)
                probe.frames(mode.name, "turns") {
                    repeat(16) { at ->
                        probe.turn(at % 2 == 0)
                        SystemClock.sleep(240)
                    }
                }
                probe.sample("${mode.name}-after-turns")
                probe.frames(mode.name, "paint") {
                    repeat(8) { at ->
                        settings.update(base.copy(nightMode = at % 2 == 0))
                        probe.awaitPaint(at % 2 == 0)
                        SystemClock.sleep(200)
                    }
                }
                probe.frames(mode.name, "font") {
                    repeat(4) { at ->
                        settings.update(base.copy(textSizeSp = if (at % 2 == 0) 26f else base.textSizeSp))
                        probe.awaitFont(if (at % 2 == 0) 26.0 else base.textSizeSp.toDouble())
                        SystemClock.sleep(250)
                    }
                }
                probe.sample("${mode.name}-after-appearance")
            }
            probe.row(
                "events",
                JSONArray(
                    synchronized(events) {
                        events.map {
                            JSONObject().put("name", it.name).put("durationMs", it.durationNanos / 1e6)
                                .put("startNanos", it.startNanos).put("thread", it.thread)
                        }
                    },
                ),
            )
            probe.success()
        } finally {
            Perf.sink = null
            probe.save()
        }
    }
}

private class EpubResourceExperiment(
    private val activity: ActivityScenario<MainActivity>,
    private val label: String,
    private val waitFor: (() -> Boolean) -> Unit,
) {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val folder = File(instrumentation.targetContext.cacheDir, "epub-resource-experiment").apply { mkdirs() }
    private val start = SystemClock.elapsedRealtime()
    private val rows = JSONArray()
    private val objects = LinkedHashMap<Int, Pair<String, WeakReference<Any>>>()
    private val report = JSONObject().put("case", label).put("pid", Process.myPid()).put("rows", rows)
        .put("fixtureChapters", 16).put("forcedGcDuringTiming", false)

    fun row(kind: String, value: Any) {
        rows.put(
            JSONObject().put("kind", kind).put("elapsedMs", SystemClock.elapsedRealtime() - start).put("value", value),
        )
        save()
    }
    fun success() {
        report.put("success", true)
    }
    fun save() {
        File(folder, "$label.json").writeText(report.toString(2))
    }
    private fun <T> main(action: (MainActivity) -> T): T {
        var result: T? = null
        onReaderMain { result = action(it) }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
    private fun fragments(manager: FragmentManager): Sequence<Fragment> = sequence {
        manager.fragments.forEach {
            yield(it)
            yieldAll(fragments(it.childFragmentManager))
        }
    }
    private fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name).apply {
        isAccessible =
            true
    }.get(owner)
    private fun host(screen: MainActivity) = fragments(screen.supportFragmentManager)
        .firstOrNull { it.javaClass.simpleName in listOf("EpubFlowFragment", "EpubHostFragment") }
    private fun session(screen: MainActivity) = host(screen)?.let { field(it, "session") as? EpubSession }
    private fun views(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (at in 0 until view.childCount) yieldAll(views(view.getChildAt(at)))
    }
    private fun await(message: String, condition: () -> Boolean) {
        try {
            waitFor(condition)
        } catch (error: Throwable) {
            throw IllegalStateException(message, error)
        }
    }
    fun awaitMode(mode: ReaderPageTurnEffect) = await("阅读模式未就绪：$mode") {
        main { screen ->
            val host = host(screen) ?: return@main false
            if (mode == ReaderPageTurnEffect.SCROLL) {
                host.javaClass.simpleName == "EpubFlowFragment" && field(host, "pending") == null &&
                    field(host, "failure") == null
            } else {
                val turn = host.view ?: return@main false
                host.javaClass.simpleName == "EpubHostFragment" && field(turn, "layoutReady") == true &&
                    (field(turn, "settings") as ReaderSettings).pageTurnEffect == mode
            }
        }
    }
    fun awaitShelf() = await("退出后仍有阅读 WebView") {
        main { views(it.window.decorView).none { child -> child is WebView } && host(it) == null }
    }
    fun jump(index: Int, progression: Double) {
        val target = main {
            session(it)!!.metadata.readingOrder[index].copy(
                progression = progression,
                fragments = emptyList(),
                cssSelector = null,
                highlight = null,
                before = null,
                after = null,
            )
        }
        main { assertTrue(session(it)!!.go(target)) }
        await("章节跳转未完成：$index") {
            main { screen ->
                val host = host(screen) ?: return@main false
                if (host.javaClass.simpleName == "EpubFlowFragment") {
                    field(host, "pending") == null && field(host, "failure") == null &&
                        (
                            field(host, "navigation")?.let {
                                field(it, "location")
                            } as? io.shenread.core.model.book.EpubLocation
                            )?.href ==
                        target.href
                } else {
                    val turn = host.view ?: return@main false
                    val current = field(turn, "location") as? io.shenread.core.model.book.EpubLocation
                    current?.href == target.href && !turning(turn)
                }
            }
        }
    }
    fun turn(forward: Boolean) {
        val moved = main { session(it)?.let { s -> if (forward) s.forward() else s.backward() } == true }
        assertTrue("翻页请求必须真实执行", moved)
        await("实际翻页未结束") {
            main { screen ->
                val root = host(screen)?.view ?: return@main false
                !turning(root)
            }
        }
    }
    private fun turning(root: View) = field(root, "preparingSource") == true || field(root, "source") != null
    fun realSwipe(forward: Boolean) {
        val bounds = main { screen ->
            val flow = host(screen) ?: error("阅读容器不存在")
            Rect().also { requireNotNull(flow.view).getGlobalVisibleRect(it) }
        }
        val x = bounds.exactCenterX()
        val from = bounds.top + bounds.height() * if (forward) .78f else .22f
        val to = bounds.top + bounds.height() * if (forward) .22f else .78f
        val down = SystemClock.uptimeMillis()
        fun send(action: Int, y: Float) {
            val event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0)
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, from)
        try {
            repeat(20) { at ->
                SystemClock.sleep(17)
                send(MotionEvent.ACTION_MOVE, from + (to - from) * (at + 1) / 20f)
            }
            send(MotionEvent.ACTION_UP, to)
        } catch (error: Throwable) {
            send(MotionEvent.ACTION_CANCEL, to)
            throw error
        }
        SystemClock.sleep(350)
    }
    fun script(expression: String): String {
        val latch = CountDownLatch(1)
        var result = "null"
        main { screen ->
            val web = views(screen.window.decorView).filterIsInstance<WebView>().first {
                it.getGlobalVisibleRect(Rect())
            }
            web.evaluateJavascript(expression) {
                result = it
                latch.countDown()
            }
        }
        check(latch.await(4, TimeUnit.SECONDS)) { "正文脚本未返回" }
        return result
    }
    fun awaitPaint(night: Boolean) = await("正文颜色未生效") {
        script("!!window.__shenReaderTheme && JSON.parse(window.__shenReaderTheme.key).night === $night") == "true"
    }
    fun awaitFont(size: Double) = await("正文字号未生效") {
        script("Math.abs(parseFloat(getComputedStyle(document.body).fontSize)-$size)<1") == "true"
    }
    suspend fun frames(mode: String, phase: String, action: suspend () -> Unit) {
        val probe = ReaderFrameProbe(activity)
        try {
            action()
            row("frames", probe.finish("epub", mode).put("phase", phase))
        } finally {
            probe.close()
        }
    }
    fun track() = main { screen ->
        fun track(value: Any) {
            objects.putIfAbsent(System.identityHashCode(value), value.javaClass.simpleName to WeakReference(value))
        }
        fragments(screen.supportFragmentManager).filter {
            it.javaClass.name.startsWith("io.shenread.core.epub") ||
                it.javaClass.name.startsWith("org.readium")
        }
            .forEach { track(it) }
        views(screen.window.decorView).filterIsInstance<WebView>().forEach { track(it) }
    }
    fun sample(phase: String) {
        track()
        val processText = shell("dumpsys activity processes")
        val processes = Regex("(?m)(?=^  \\*(?:APP|PERS)\\* )").split(processText).mapNotNull { block ->
            val packages = Regex(
                "packageList=\\{([^}]+)\\}",
            ).find(block)?.groupValues?.get(1)?.split(',')?.map(String::trim).orEmpty()
            if (instrumentation.targetContext.packageName !in packages) return@mapNotNull null
            Regex("ProcessRecord\\{\\S+ (\\d+):([^/}]+)").find(block)?.let {
                it.groupValues[1].toInt() to
                    it.groupValues[2]
            }
        }.distinctBy { it.first }
        check(processes.any { it.first == Process.myPid() }) { "进程归属识别失败" }
        val values = JSONArray()
        var total = 0L
        processes.forEach { (pid, name) ->
            val memory = shell("dumpsys meminfo $pid")
            val pss = Regex("TOTAL PSS:\\s*(\\d+)").find(memory)?.groupValues?.get(1)?.toLong() ?: 0
            total += pss
            values.put(
                JSONObject().put("pid", pid).put(
                    "role",
                    if (pid == Process.myPid()) {
                        "app"
                    } else if ("sandboxed_process" in name) {
                        "webview"
                    } else {
                        "auxiliary"
                    },
                )
                    .put("pssKiB", pss),
            )
        }
        val state = main { screen ->
            JSONObject().put("attachedWebViews", views(screen.window.decorView).filterIsInstance<WebView>().count())
                .put(
                    "residentChapters",
                    host(screen)?.takeIf { it.javaClass.simpleName == "EpubFlowFragment" }
                        ?.let { (field(it, "chapters") as Map<*, *>).size } ?: 0,
                )
        }
        row(
            "memory",
            state.put("phase", phase).put("processes", values).put("totalPssMiB", total / 1024.0)
                .put(
                    "managedHeapMiB",
                    (Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) / 1048576.0,
                )
                .put("nativeHeapMiB", Debug.getNativeHeapAllocatedSize() / 1048576.0),
        )
    }
    fun collectReleasedReferences() {
        repeat(3) {
            Runtime.getRuntime().gc()
            System.runFinalization()
            SystemClock.sleep(1000)
        }
        val alive = objects.values.filter { it.second.get() != null }.groupingBy { it.first }.eachCount()
        row(
            "weakReferences",
            JSONObject().put("tracked", objects.size).put(
                "stillAliveByType",
                JSONObject(alive),
            ),
        )
        sample("final-after-diagnostic-gc")
        if (InstrumentationRegistry.getArguments().getString("checkReleased") == "true") {
            assertTrue("退出后旧的 EPUB 容器和 WebView 必须可回收：$alive", alive.isEmpty())
        }
    }
    private fun shell(command: String) = instrumentation.uiAutomation.executeShellCommand(command).use {
        FileInputStream(it.fileDescriptor).bufferedReader().use { reader -> reader.readText() }
    }
}

private fun resourceExperimentFixture(file: File, title: String) {
    ZipOutputStream(file.outputStream()).use { zip ->
        fun entry(path: String, data: ByteArray) {
            zip.putNextEntry(
                ZipEntry(path).apply {
                    if (path == "mimetype") {
                        method = ZipEntry.STORED
                        size = data.size.toLong()
                        crc = CRC32().apply { update(data) }.value
                    }
                },
            )
            zip.write(data)
            zip.closeEntry()
        }
        fun text(path: String, value: String) = entry(path, value.toByteArray())
        text("mimetype", "application/epub+zip")
        text(
            "META-INF/container.xml",
            """<container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container"><rootfiles><rootfile full-path="OEBPS/book.opf" media-type="application/oebps-package+xml"/></rootfiles></container>""",
        )
        val manifest = StringBuilder()
        val spine = StringBuilder()
        val toc = StringBuilder()
        repeat(16) { at ->
            manifest.append(
                "<item id='c$at' href='c$at.xhtml' media-type='application/xhtml+xml'/><item id='i$at' href='i$at.png' media-type='image/png'/>",
            )
            spine.append("<itemref idref='c$at'/>")
            toc.append("<li><a href='c$at.xhtml'>章节 $at</a></li>")
            val bitmap = Bitmap.createBitmap(768, 1024, Bitmap.Config.ARGB_8888)
            bitmap.eraseColor(Color.rgb(80 + at * 7, 100 + at * 5, 160))
            val image = java.io.ByteArrayOutputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                out.toByteArray()
            }
            bitmap.recycle()
            entry("OEBPS/i$at.png", image)
            val paragraphs = (0 until 75).joinToString("") { p ->
                "<p id='p$p'>章节 $at 段落 $p。" + "连续阅读、章节回收与准确定位的独立实验正文。".repeat(5) + "</p>" +
                    if (p in
                        listOf(0, 25, 50)
                    ) {
                        "<img src='i$at.png' alt='独立实验插图' style='width:75%;height:auto'/>"
                    } else {
                        ""
                    }
            }
            text(
                "OEBPS/c$at.xhtml",
                """<html xmlns="http://www.w3.org/1999/xhtml"><head><title>章节 $at</title></head><body><h1>章节 $at</h1>$paragraphs</body></html>""",
            )
        }
        text(
            "OEBPS/nav.xhtml",
            """<html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops"><head><title>目录</title></head><body><nav epub:type="toc"><ol>$toc</ol></nav></body></html>""",
        )
        text(
            "OEBPS/book.opf",
            """<package xmlns="http://www.idpf.org/2007/opf" version="3.0" unique-identifier="id"><metadata xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:identifier id="id">$title</dc:identifier><dc:title>$title</dc:title><dc:language>zh</dc:language><meta property="dcterms:modified">2026-11-12T00:00:00Z</meta></metadata><manifest><item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>$manifest</manifest><spine>$spine</spine></package>""",
        )
    }
}
