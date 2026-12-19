@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.net.Uri
import android.os.SystemClock
import android.provider.Settings
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import dagger.hilt.android.EntryPointAccessors
import dagger.hilt.android.testing.HiltAndroidRule
import dagger.hilt.android.testing.HiltAndroidTest
import io.shenread.core.common.animation.ReaderFrameAnimator
import io.shenread.core.data.repository.ScopedReaderSettingsRepository
import io.shenread.core.model.book.*
import io.shenread.core.model.settings.*
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.util.UUID
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Real publication, real Readium pages and real Android rendering; no synthetic WebView or page. */
@HiltAndroidTest
class ReaderPageTurnWorkflowTest {
    @get:Rule(order = 0)
    val hilt = HiltAndroidRule(this)

    @get:Rule(order = 1)
    val compose = createEmptyComposeRule()
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private val gestureHistory = ArrayDeque<String>()

    @Test fun nativeAndAppSlideFramesAreSampledDuringRendering() = probePageAnimationFrames()

    /** Probe only: the production Slide route is not switched to SDK-owned gestures here. */
    @Test fun nativeSlideMovesRealPagesWithinAndAcrossChaptersWithoutSnapshots() = probePageAnimationFrames(
        listOf("sdk"),
    )

    @Test fun epubBookEndsKeepThePageAndAllowImmediateReverse() = runBlocking {
        withBook { deps, scoped, id, activity ->
            lateinit var host: View
            activity.onActivity { screen ->
                host = descendants(screen.window.decorView).first { it.javaClass.simpleName == "EpubPageTurnHost" }
                host.javaClass.getMethod(
                    "setPagePreparationEnabled",
                    Boolean::class.javaPrimitiveType,
                ).invoke(host, false)
            }
            fun turn(forward: Boolean) {
                activity.onActivity {
                    host.javaClass.getMethod("turn", Boolean::class.javaPrimitiveType).invoke(host, forward)
                }
            }
            for (effect in listOf(ReaderPageTurnEffect.NONE, ReaderPageTurnEffect.COVER)) {
                scoped.update(ReaderSettings(pageTurnEffect = effect))
                waitHostSettings(activity, effect)
                for (atEnd in listOf(false, true)) {
                    val href = if (atEnd) "OEBPS/ch2.xhtml" else "OEBPS/ch1.xhtml"
                    activity.onActivity {
                        host.javaClass.getMethod("abandonForNavigation").invoke(host)
                        @Suppress("UNCHECKED_CAST")
                        val go = host.javaClass.getDeclaredField("restore").apply { isAccessible = true }.get(host)
                            as (EpubLocation) -> Boolean
                        assertTrue(go(EpubLocation(href, progression = if (atEnd) 1.0 else 0.0)))
                    }
                    await("未定位到书籍边界", activity) {
                        var edge = false
                        activity.onActivity { screen ->
                            val web = visibleWeb(screen)
                            edge = web != null && !web.canScrollHorizontally(if (atEnd) 1 else -1)
                        }
                        position(deps, id).epub?.href?.substringBefore('#') == href && edge && !isPageTurning(activity)
                    }
                    val initial = position(deps, id)
                    val started = SystemClock.uptimeMillis()
                    turn(atEnd)
                    await("书籍边界翻页未释放", activity, { hostDiagnostics(activity) }) { !isPageTurning(activity) }
                    assertTrue("边界不能等待翻页看门狗才释放", SystemClock.uptimeMillis() - started < 2_000)
                    assertEquals(initial, position(deps, id))
                    turn(!atEnd)
                    await("边界无效翻页不能阻止立即反向翻页", activity, { hostDiagnostics(activity) }) {
                        !isPageTurning(activity) && position(deps, id) != initial
                    }
                    SystemClock.sleep(210)
                }
            }
        }
    }

    @Test fun paginatedEffectsKeepWebViewStylesAndWarmPagePixels() = runBlocking {
        withBook(initialEffect = ReaderPageTurnEffect.COVER) { deps, scoped, id, activity ->
            fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
                .apply { isAccessible = true }.get(owner)
            lateinit var host: View
            activity.onActivity { screen ->
                host = descendants(screen.window.decorView).first { it.javaClass.simpleName == "EpubPageTurnHost" }
            }
            val cache = requireNotNull(field(host, "prepared"))
            await("当前页截图未就绪", activity, { hostDiagnostics(activity) }) {
                field(cache, "current") != null && !isPageTurning(activity)
            }
            activity.onActivity {
                host.javaClass.getMethod(
                    "setPagePreparationEnabled",
                    Boolean::class.javaPrimitiveType,
                ).invoke(host, false)
            }
            // Finish initial appearance callbacks before measuring interaction-only changes.
            SystemClock.sleep(250)
            val current = requireNotNull(field(cache, "current"))
            val before = position(deps, id)
            val web = activity.let { screen ->
                var view: WebView? = null
                screen.onActivity { view = visibleWeb(it) }
                requireNotNull(view)
            }
            val events = java.util.Collections.synchronizedList(mutableListOf<Perf.Event>())
            Perf.sink = events::add
            try {
                for (effect in listOf(
                    ReaderPageTurnEffect.SLIDE,
                    ReaderPageTurnEffect.FADE,
                    ReaderPageTurnEffect.NONE,
                    ReaderPageTurnEffect.COVER,
                )) {
                    scoped.update(ReaderSettings(pageTurnEffect = effect))
                    waitHostSettings(activity, effect)
                    compose.waitForIdle()
                    activity.onActivity { screen ->
                        assertSame("切换效果不能替换正文 WebView", web, visibleWeb(screen))
                        assertSame(current, field(cache, "current"))
                    }
                    assertEquals(before, position(deps, id))
                }
                assertTrue(
                    "切换效果不应执行外观 JS 或准备新截图：$events",
                    events.none {
                        it.name in
                            setOf("epub.appearance.start", "epub.snapshot", "epub.engine.start", "epub.navigator.bind")
                    },
                )
                scoped.update(ReaderSettings(textSizeSp = 24f, pageTurnEffect = ReaderPageTurnEffect.COVER))
                await("字号改变后必须清除旧像素并更新外观", activity) {
                    field(cache, "current") !== current && events.any { it.name == "epub.appearance.start" }
                }
            } finally {
                Perf.sink = null
            }
        }
    }

    @SpecialDeviceTest
    @Test fun diagnoseFirstOpenAndColdPagePreparation() = runBlocking {
        org.junit.Assume.assumeTrue(InstrumentationRegistry.getArguments().getString("diagnoseOpening") == "true")
        val events = java.util.Collections.synchronizedList(mutableListOf<Perf.Event>())
        val frames = java.util.Collections.synchronizedList(mutableListOf<org.json.JSONObject>())
        val report = org.json.JSONObject()
        var methodTracing = false
        val listener = android.view.Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
            frames += org.json.JSONObject()
                .put(
                    "startNanos",
                    frame.getMetric(android.view.FrameMetrics.INTENDED_VSYNC_TIMESTAMP) +
                        SystemClock.elapsedRealtimeNanos() - System.nanoTime(),
                )
                .put("totalMs", frame.getMetric(android.view.FrameMetrics.TOTAL_DURATION) / 1e6)
                .put("drawMs", frame.getMetric(android.view.FrameMetrics.DRAW_DURATION) / 1e6)
                .put("layoutMs", frame.getMetric(android.view.FrameMetrics.LAYOUT_MEASURE_DURATION) / 1e6)
                .put("gpuMs", frame.getMetric(android.view.FrameMetrics.GPU_DURATION) / 1e6)
                .put("droppedReports", dropped)
        }
        Perf.sink = events::add
        try {
            withBook(initialEffect = ReaderPageTurnEffect.COVER, beforeOpen = { activity ->
                if (InstrumentationRegistry.getArguments().getString("profileOpening") == "true") {
                    android.os.Debug.startMethodTracingSampling(
                        File(instrumentation.targetContext.cacheDir, "epub-opening.trace").path,
                        16 * 1024 * 1024,
                        1000,
                    )
                    methodTracing = true
                }
                activity.onActivity { host ->
                    host.window.addOnFrameMetricsAvailableListener(
                        listener,
                        android.os.Handler(android.os.Looper.getMainLooper()),
                    )
                }
            }) { deps, _, probeId, activity ->
                try {
                    await("首屏没有提交硬件帧", activity) {
                        synchronized(events) { events.any { it.name == "epub.first-frame.commit" } }
                    }
                    if (methodTracing) {
                        android.os.Debug.stopMethodTracing()
                        methodTracing = false
                    }
                    // Read the real book through an independent copy: never navigate or change its progress.
                    kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        var source: LocalEpub? = null
                        for (book in deps.books().observeBookshelf().first().filter { it.id != probeId }) {
                            source = deps.publications().epub(book.id)
                            if (source != null) break
                        }
                        if (source != null) {
                            val copy = File(
                                instrumentation.targetContext.cacheDir,
                                "open-probe-" + UUID.randomUUID() + ".epub",
                            )
                            try {
                                File(source.path).copyTo(copy)
                                report.put("referenceBytes", copy.length())
                                for (mode in listOf("cold", "cached")) {
                                    Perf.mark("reference.$mode.start")
                                    io.shenread.core.epub.EpubEngines.create(instrumentation.targetContext)
                                        .open(copy.path).use { session ->
                                            report.put("referenceChapters", session.metadata.readingOrder.size)
                                        }
                                    Perf.mark("reference.$mode.ready")
                                }
                            } finally {
                                copy.delete()
                            }
                        }
                    }
                } finally {
                    activity.onActivity { it.window.removeOnFrameMetricsAvailableListener(listener) }
                }
            }
        } finally {
            if (methodTracing) android.os.Debug.stopMethodTracing()
            Perf.sink = null
            report.put(
                "events",
                org.json.JSONArray(
                    synchronized(events) {
                        events.map { event ->
                            org.json.JSONObject().put("name", event.name).put("startNanos", event.startNanos)
                                .put("durationMs", event.durationNanos / 1e6).put("thread", event.thread)
                        }
                    },
                ),
            )
            report.put("frames", org.json.JSONArray(synchronized(frames) { frames.toList() }))
            File(instrumentation.targetContext.cacheDir, "epub-opening-diagnostic.json").writeText(report.toString(2))
        }
    }

    /** Opt-in real-device drag measurements, kept separate from correctness assertions. */
    @Test fun pageTimingAndFirstLayoutRemainStableWithSystemAnimationsOffOrSlow() = runBlocking {
        withBook { deps, scoped, id, activity ->
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER, pageTurnDurationMs = 300))
            waitHostSettings(activity, ReaderPageTurnEffect.COVER)
            val initialBounds = webState(activity).bounds
            repeat(8) {
                compose.waitForIdle()
                assertEquals("首屏就绪后正文区域不应继续跳动", initialBounds, webState(activity).bounds)
                SystemClock.sleep(32)
            }
            for (scale in listOf(0, 10, 1)) {
                shell("settings put global animator_duration_scale $scale")
                compose.waitUntil(5_000) {
                    android.animation.ValueAnimator.getDurationScale() == scale.toFloat()
                }
                repeat(2) {
                    val samples = mutableListOf<Pair<Long, Float>>()
                    val frames = java.util.Collections.synchronizedList(mutableListOf<Long>())
                    var finishedAt = 0L
                    var drawListener: android.view.ViewTreeObserver.OnDrawListener? = null
                    val metricListener = android.view.Window.OnFrameMetricsAvailableListener { _, metrics, _ ->
                        frames += metrics.getMetric(android.view.FrameMetrics.TOTAL_DURATION)
                    }
                    activity.onActivity { host ->
                        val view = descendants(host.window.decorView).first {
                            it.javaClass.simpleName ==
                                "EpubPageTurnHost"
                        }
                        val animation = view.javaClass.getDeclaredField("animator").apply { isAccessible = true }
                        val progress = view.javaClass.getDeclaredField("progress").apply { isAccessible = true }
                        drawListener = android.view.ViewTreeObserver.OnDrawListener {
                            val now = SystemClock.uptimeMillis()
                            if (animation.get(view) != null) {
                                samples += now to progress.getFloat(view)
                            } else if (samples.isNotEmpty() && finishedAt == 0L) {
                                finishedAt = now
                            }
                        }
                        host.window.decorView.viewTreeObserver.addOnDrawListener(drawListener)
                        host.window.addOnFrameMetricsAvailableListener(
                            metricListener,
                            android.os.Handler(android.os.Looper.getMainLooper()),
                        )
                    }
                    try {
                        val before = position(deps, id)
                        SystemClock.sleep(500)
                        val tappedAt = SystemClock.uptimeMillis()
                        tapButton(activity, "下一页")
                        await("系统倍率 $scale 下翻页未完成", activity, failureDetails = { hostDiagnostics(activity) }) {
                            !isPageTurning(activity) && progression(position(deps, id)) > progression(before)
                        }
                        activity.onActivity { }
                        assertTrue("倍率 $scale 下没有逐帧动画", samples.size >= 5)
                        val duration = finishedAt - samples.first().first
                        assertTrue("倍率 $scale 改变了 300ms 翻页时长：$duration", duration in 250..650)
                        assertTrue("动画必须经过中间态", samples.any { it.second > 0.1f && it.second < 0.9f })
                        val sorted = synchronized(frames) { frames.sorted() }
                        val maxGap = samples.zipWithNext { a, b -> b.first - a.first }.maxOrNull() ?: 0
                        android.util.Log.i(
                            "ReaderPerformance",
                            "scale=$scale durationMs=$duration frames=${samples.size} maxGapMs=$maxGap " +
                                "preparationMs=${samples.first().first - tappedAt} " +
                                "p95FrameMs=${sorted.getOrNull((sorted.size * .95).toInt())?.div(1_000_000.0)} " +
                                "maxFrameMs=${sorted.lastOrNull()?.div(1_000_000.0)}",
                        )
                    } finally {
                        activity.onActivity { host ->
                            drawListener?.let(host.window.decorView.viewTreeObserver::removeOnDrawListener)
                            host.window.removeOnFrameMetricsAvailableListener(metricListener)
                        }
                    }
                }
            }
        }
    }

    @Test fun rapidEdgeTapsCannotFallBackToNativeNavigationWhenLimited() = runBlocking {
        withBook { deps, scoped, id, activity ->
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.NONE))
            waitHostSettings(activity, ReaderPageTurnEffect.NONE)
            val before = webState(activity)
            val started = SystemClock.uptimeMillis()
            tapButton(activity, "下一页")
            tapButton(activity, "下一页")
            assertTrue("必须在间隔内连续触发", SystemClock.uptimeMillis() - started < 200)
            await("首次翻页没有执行", activity) { webState(activity).x > before.x }
            SystemClock.sleep(600)
            val after = webState(activity)
            assertTrue("被拒绝的点击不能交回 Readium 再翻一页", after.x - before.x <= before.bounds.width() + 8)
            assertTrue(progression(position(deps, id)) > 0)
        }
    }

    @Test fun interruptedPaperTurnsRejectStaleTouchesAndRecoverWithoutReopeningBook() = runBlocking {
        withBook { deps, scoped, id, activity ->
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER))
            waitHostSettings(activity, ReaderPageTurnEffect.COVER)
            fun withHost(action: (View) -> Unit) = activity.onActivity { owner ->
                action(descendants(owner.window.decorView).first { it.javaClass.simpleName == "EpubPageTurnHost" })
            }
            fun field(name: String): Any? {
                var result: Any? = null
                withHost { result = it.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(it) }
                return result
            }
            fun invoke(name: String) = withHost {
                it.javaClass.getMethod(name).apply { isAccessible = true }.invoke(it)
            }
            fun stable(): Boolean {
                val cache = field("prepared") ?: return false
                val anchor = cache.javaClass.getDeclaredField("anchor").apply { isAccessible = true }.get(cache)
                return !isPageTurning(activity) && field("recoveryAnchor") == null && anchor == null
            }
            withHost {
                it.javaClass.getMethod("setPagePreparationEnabled", Boolean::class.javaPrimitiveType)
                    .apply { isAccessible = true }.invoke(it, false)
            }
            await("初始预览未恢复", activity, { hostDiagnostics(activity) }) { stable() }
            val bounds = webState(activity).bounds
            fun send(action: Int, x: Float, y: Float, down: Long) = input(
                activity,
                action,
                bounds.left + bounds.width() * x,
                bounds.top + bounds.height() * y,
                down,
            )
            repeat(4) { index ->
                SystemClock.sleep(550)
                val before = position(deps, id)
                val down = SystemClock.uptimeMillis()
                send(MotionEvent.ACTION_DOWN, .82f, .3f, down)
                SystemClock.sleep(20)
                // Side-origin horizontal intent stays owned by the selected paper effect.
                send(MotionEvent.ACTION_MOVE, .68f, .31f, down)
                await("斜向拖动未进入翻页事务", activity, { hostDiagnostics(activity) }) { isPageTurning(activity) }
                if (index % 2 == 1) {
                    await("真实目标页未准备好", activity, { hostDiagnostics(activity) }) { field("targetReady") == true }
                }
                send(MotionEvent.ACTION_CANCEL, .68f, .31f, down)
                invoke("cancelTurn")
                invoke("cancelTurn")
                val interrupted = SystemClock.uptimeMillis()
                send(MotionEvent.ACTION_DOWN, .8f, .4f, interrupted)
                send(MotionEvent.ACTION_MOVE, .45f, .5f, interrupted)
                await("取消后不能恢复接受翻页", activity, { hostDiagnostics(activity) }) { stable() }
                send(MotionEvent.ACTION_UP, .4f, .5f, interrupted)
                assertEquals("取消和迟到的 UP 不得提交预览进度", before, position(deps, id))
                assertFalse(isPageTurning(activity))
            }
            val beforeRecovery = position(deps, id)
            val oldHost = field("prepared")
            SystemClock.sleep(550)
            val down = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, .82f, .3f, down)
            send(MotionEvent.ACTION_MOVE, .55f, .4f, down)
            await("恢复测试未开始翻页", activity) { isPageTurning(activity) }
            invoke("cancelTurn")
            withHost { view ->
                (view.javaClass.getDeclaredField("cleanup").apply { isAccessible = true }.get(view) as Runnable).run()
            }
            await("超时后未自动重建导航器", activity, { hostDiagnostics(activity) }) {
                field("prepared") !== oldHost && field("layoutReady") == true && stable()
            }
            assertEquals(beforeRecovery, position(deps, id))
            SystemClock.sleep(550)
            tapButton(activity, "下一页")
            await("重建后仍无法正常翻页", activity, { hostDiagnostics(activity) }) {
                !isPageTurning(activity) && progression(position(deps, id)) > progression(beforeRecovery)
            }
        }
    }

    @Test fun epubSelectionAndBackgroundInterruptionDoNotLeakIntoNativePageSwipe() = runBlocking {
        withBook { deps, scoped, id, activity ->
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER))
            waitHostSettings(activity, ReaderPageTurnEffect.COVER)
            fun field(name: String): Any? {
                var result: Any? = null
                activity.onActivity { owner ->
                    val view = descendants(owner.window.decorView).first {
                        it.javaClass.simpleName == "EpubPageTurnHost"
                    }
                    result = view.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(view)
                }
                return result
            }
            val bounds = webState(activity).bounds
            fun send(action: Int, x: Float, y: Float, down: Long) = input(
                activity,
                action,
                bounds.left + bounds.width() * x,
                bounds.top + bounds.height() * y,
                down,
            )
            val before = position(deps, id)
            val selectionDown = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, .4f, .4f, selectionDown)
            SystemClock.sleep(1_000)
            await("长按正文没有进入实际选文模式", activity, { hostDiagnostics(activity) }) {
                field("selectionActive") == true
            }
            send(MotionEvent.ACTION_MOVE, .6f, .4f, selectionDown)
            send(MotionEvent.ACTION_UP, .6f, .4f, selectionDown)
            assertFalse("选区拖动不应触发翻页", isPageTurning(activity))
            assertEquals(before, position(deps, id))
            shell("input keyevent KEYCODE_BACK")
            await("选文结束未释放手势", activity) { field("selectionActive") == false }
            SystemClock.sleep(550)
            val down = SystemClock.uptimeMillis()
            send(MotionEvent.ACTION_DOWN, .82f, .3f, down)
            send(MotionEvent.ACTION_MOVE, .55f, .5f, down)
            await("切后台前未进入覆盖翻页", activity) { isPageTurning(activity) }
            shell("input keyevent KEYCODE_HOME")
            compose.waitUntil(10_000) { activity.state == androidx.lifecycle.Lifecycle.State.CREATED }
            shell("am start -W -f 0x20020000 -n io.shenread.app.debug/io.shenread.app.MainActivity")
            compose.waitUntil(10_000) { activity.state == androidx.lifecycle.Lifecycle.State.RESUMED }
            await("后台中断后翻页一直未恢复", activity, { hostDiagnostics(activity) }) {
                field("layoutReady") == true && !isPageTurning(activity) && field("recoveryAnchor") == null
            }
            assertEquals(before, position(deps, id))
            SystemClock.sleep(550)
            tapButton(activity, "下一页")
            await("回到前台后无法继续翻页", activity, { hostDiagnostics(activity) }) {
                !isPageTurning(activity) && progression(position(deps, id)) > progression(before)
            }
        }
    }

    @Test fun pagedEffectsRenderRealSnapshotsAndCancelRestoresOriginal() = runBlocking {
        withBook { deps, scoped, id, activity ->
            for (effect in ReaderPageTurnEffect.entries.filterNot { it == ReaderPageTurnEffect.SCROLL }) {
                val value = ReaderSettings(pageTurnEffect = effect, pageTurnDurationMs = 600)
                scoped.update(value)
                waitHostSettings(activity, effect)
                SystemClock.sleep(500)
                val before = position(deps, id)
                val geometry = webState(activity)
                await("分页正文尚未稳定", activity) { webState(activity).canRight }
                tapButton(activity, "下一页")
                if (effect != ReaderPageTurnEffect.NONE) {
                    waitRasterTransaction(activity, deps, id, before)
                }
                await("$effect 未完成真实翻页", activity) {
                    val after = position(deps, id)
                    !turnState(activity).active && progression(after) > progression(before) + .00001 &&
                        webState(activity).x > geometry.x
                }
                val after = position(deps, id)
                assertEquals(before.revision, after.revision)
                SystemClock.sleep(500)
                tapButton(activity, "上一页")
                await(
                    "$effect 未返回原页",
                    activity,
                    failureDetails = {
                        "before=" + before + " expectedX=" + geometry.x +
                            " current=" + position(deps, id) + " " + hostDiagnostics(activity)
                    },
                ) {
                    !turnState(activity).active && abs(progression(position(deps, id)) - progression(before)) < .005 &&
                        abs(webState(activity).x - geometry.x) < 4
                }
            }

            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER, pageTurnDurationMs = 600))
            waitHostSettings(activity, ReaderPageTurnEffect.COVER)
            SystemClock.sleep(500)
            val before = position(deps, id)
            val frame = webState(activity)
            val down = SystemClock.uptimeMillis()
            input(
                activity,
                MotionEvent.ACTION_DOWN,
                frame.bounds.centerX().toFloat(),
                frame.bounds.centerY().toFloat(),
                down,
            )
            input(
                activity,
                MotionEvent.ACTION_MOVE,
                frame.bounds.centerX() - frame.bounds.width() * .25f,
                frame.bounds.centerY().toFloat(),
                down,
            )
            waitRasterTransaction(activity, deps, id, before)
            input(
                activity,
                MotionEvent.ACTION_CANCEL,
                frame.bounds.centerX() - frame.bounds.width() * .25f,
                frame.bounds.centerY().toFloat(),
                down,
            )
            await("取消卷页未恢复原页", activity) {
                !turnState(activity).active && abs(webState(activity).x - frame.x) < 4
            }
            assertEquals(before, position(deps, id))

            tapButton(activity, "下一页")
            await("重建前翻页未保存", activity) {
                !turnState(activity).active && progression(position(deps, id)) > progression(before) + .00001
            }
            val saved = position(deps, id)
            activity.recreate()
            await("重建后阅读处未恢复", activity) {
                webState(activity).url.contains("ch1.xhtml") &&
                    abs(progression(position(deps, id)) - progression(saved)) < .005 && webState(activity).x > 0
            }
        }
    }

    @Test fun scrollUsesOneListAcrossRealResourcesAndRestoresItsAnchor() = runBlocking {
        withBook { deps, scoped, id, activity ->
            shell("settings put global animator_duration_scale 0")
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL))
            fun ready() = compose.waitUntil(25000) {
                compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty() &&
                    hasReadyWebView(activity)
            }
            ready()
            swipe(activity, webState(activity).bounds, .8f, .2f)
            compose.waitForIdle()
            SystemClock.sleep(500)
            await("纵向位置未保存", activity) { progression(position(deps, id)) > .00001 }
            val saved = position(deps, id)
            activity.recreate()
            ready()
            assertEquals(progression(saved), progression(position(deps, id)), .01)
            val session = epubFlowSession(activity)
            activity.onActivity {
                assertTrue(
                    session.go(EpubLocation("OEBPS/ch1.xhtml", fragments = listOf("p100"), cssSelector = "#p100")),
                )
            }
            await("连续阅读章尾定位未完成", activity) { position(deps, id).epub?.cssSelector == "#p100" }
            ready()
            repeat(2) {
                swipe(activity, webState(activity).bounds, .8f, .2f)
                compose.waitForIdle()
                SystemClock.sleep(500)
            }
            await("连续列表未进入下一章", activity) { position(deps, id).chapterIndex == 1 }
        }
    }

    @Test fun fixedEpubRemainsReadableWhenItInheritsContinuousGlobalSettings() = runBlocking {
        withBook(fixed = true) { deps, scoped, id, activity ->
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL))
            compose.waitUntil(25000) {
                compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithTag("epub-continuous-ready").performScrollToIndex(1)
            tapButton(activity, "下一页")
            await("固定 EPUB 连续列表未进入下一页", activity) { position(deps, id).chapterIndex == 1 }
            scoped.update(ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.COVER))
            waitHostSettings(activity, ReaderPageTurnEffect.COVER)
            tapButton(activity, "上一页")
            await("固定 EPUB 覆盖翻页未完成", activity) {
                !turnState(activity).active && webState(activity).url.contains("ch1.xhtml") &&
                    position(deps, id).chapterIndex == 0
            }
        }
    }

    @Test fun fixedEpubUsesRealDualPagesAndRestoresTheSamePageInPortrait() = runBlocking {
        org.junit.Assume.assumeTrue(instrumentation.targetContext.resources.configuration.smallestScreenWidthDp >= 600)
        withBook(fixed = true, fixedPages = 4) { deps, _, id, activity ->
            activity.onActivity {
                it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            }
            await("固定 EPUB 横屏布局未准备好", activity) {
                instrumentation.targetContext.resources.configuration.orientation ==
                    android.content.res.Configuration.ORIENTATION_LANDSCAPE && turnState(activity).layoutReady
            }
            tapButton(activity, "下一页")
            await("固定 EPUB 未显示两个独立页面并保存翻页位置", activity) {
                visibleResources(activity).size == 2 && position(deps, id).chapterIndex > 0 &&
                    !turnState(activity).active
            }
            val saved = position(deps, id)
            activity.onActivity {
                it.requestedOrientation = android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            if (android.os.Build.VERSION.SDK_INT < 36) {
                await("固定 EPUB 竖屏未回到单页", activity) { visibleResources(activity).size == 1 }
                assertEquals(saved.chapterIndex, position(deps, id).chapterIndex)
                tapButton(activity, "下一页")
                await("固定 EPUB 重排后无法继续翻页", activity) {
                    position(deps, id).chapterIndex > saved.chapterIndex
                }
            }
        }
    }

    private fun visibleResources(activity: ActivityScenario<MainActivity>): Set<String> {
        var urls = emptySet<String>()
        activity.onActivity { host ->
            urls = readerWorkflowWebViews(host.window.decorView).filter { it.getGlobalVisibleRect(Rect()) }
                .mapNotNull { it.url }.toSet()
        }
        return urls
    }

    internal suspend fun withBook(
        fixed: Boolean = false,
        fixedPages: Int = 2,
        initialEffect: ReaderPageTurnEffect = ReaderPageTurnEffect.NONE,
        beforeOpen: (ActivityScenario<MainActivity>) -> Unit = {},
        block: suspend (
            BookSearchWorkflowDependencies,
            ScopedReaderSettingsRepository,
            BookId,
            ActivityScenario<MainActivity>,
        ) -> Unit,
    ) {
        wakeReaderTestDevice()
        hilt.inject()
        val context = instrumentation.targetContext
        initializeTestWorkManager(context)
        val deps = EntryPointAccessors.fromApplication(context, BookSearchWorkflowDependencies::class.java)
        val appearance = EntryPointAccessors.fromApplication(context, ReaderAppearanceWorkflowDependencies::class.java)
        val scoped = appearance.settings() as ScopedReaderSettingsRepository
        val original = scoped.settings.first()
        val group = deps.groups().selectedGroup.first()
        val scale = Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f)
        val title = "翻页EPUB-" + UUID.randomUUID()
        val file = File(context.cacheDir, "$title.epub")
        val source = if (fixed) fixedPageEpubFixture(file, title, fixedPages) else epubFixture(file, title)
        var id: BookId? = null
        try {
            shell("settings put global animator_duration_scale 1")
            scoped.update(ReaderSettings(pageTurnEffect = initialEffect))
            deps.groups().selectGroup(0)
            id = deps.publications().commit(deps.publications().prepare(Uri.fromFile(source).toString()), null).bookId
            val bookId = requireNotNull(id)
            ActivityScenario.launch(MainActivity::class.java).use { activity ->
                activity.onActivity { it.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON) }
                val tag = "shelf-book:" + bookId.value
                compose.waitUntil(20_000) {
                    runCatching {
                        compose.onNodeWithTag("shelf-books").performScrollToNode(hasTestTag(tag))
                    }.isSuccess
                }
                beforeOpen(activity)
                if (Perf.sink != null) {
                    compose.onNodeWithTag(tag).performTouchInput {
                        Perf.mark("reader.shelf.click")
                        click(center)
                    }
                } else {
                    compose.onNodeWithTag(tag).performClick()
                }
                await("EPUB 正文没有准备好", activity, { hostDiagnostics(activity) }) {
                    webState(activity).url.contains("ch1.xhtml") &&
                        runBlocking { deps.positions().position(bookId)?.epub != null }
                }
                try {
                    block(deps, scoped, bookId, activity)
                } finally {
                    input(activity, MotionEvent.ACTION_CANCEL, 0f, 0f, SystemClock.uptimeMillis())
                }
            }
        } finally {
            shell("settings put global animator_duration_scale $scale")
            id?.let {
                scoped.followGlobal(it)
                deps.books().remove(it)
            }
            scoped.update(original)
            deps.groups().selectGroup(group)
            source.delete()
        }
    }

    private fun position(deps: BookSearchWorkflowDependencies, id: BookId) = runBlocking {
        requireNotNull(deps.positions().position(id))
    }

    private fun progression(locator: ReadingLocator) = locator.epub?.progression ?: 0.0

    private fun waitHostSettings(activity: ActivityScenario<MainActivity>, effect: ReaderPageTurnEffect) =
        await("翻页设置未生效：$effect", activity, {
            turnState(activity).toString() +
                " " +
                hostDiagnostics(activity)
        }) {
            val frame = turnState(activity)
            frame.effect == effect && frame.layoutReady
        }

    private fun waitRasterTransaction(
        activity: ActivityScenario<MainActivity>,
        deps: BookSearchWorkflowDependencies,
        id: BookId,
        before: ReadingLocator,
    ) {
        val observed = linkedSetOf<TurnState>()
        try {
            await(
                "没有采集到真实正文的前后页快照",
                activity,
                failureDetails = { observed.joinToString() + " " + hostDiagnostics(activity) },
            ) {
                val frame = turnState(activity, pauseAnimation = true)
                observed += frame
                frame.active && frame.sourceInk && frame.targetInk
            }
            assertEquals("呈现预览不得提前提交阅读位置", before, position(deps, id))
        } finally {
            activity.onActivity { host ->
                val view = descendants(host.window.decorView).first { it.javaClass.simpleName == "EpubPageTurnHost" }
                val animator = view.javaClass.getDeclaredField("animator").apply { isAccessible = true }.get(view)
                (animator as? ReaderFrameAnimator)?.resume()
            }
        }
    }

    private fun await(
        label: String,
        activity: ActivityScenario<MainActivity>,
        failureDetails: () -> String = { "" },
        predicate: () -> Boolean,
    ) {
        try {
            compose.waitUntil(25_000) { runCatching(predicate).getOrDefault(false) }
        } catch (error: Throwable) {
            throw AssertionError(
                label + "\n" + failureDetails() + "\ngestures=" + gestureHistory.joinToString("\n") +
                    "\n" + readerWorkflowFailureDiagnostics(activity, "page-turn"),
                error,
            )
        }
    }

    private fun hostDiagnostics(activity: ActivityScenario<MainActivity>): String {
        var result = ""
        activity.onActivity { host ->
            val view = descendants(host.window.decorView).first { it.javaClass.simpleName == "EpubPageTurnHost" }
            fun field(owner: Any, name: String): Any? = owner.javaClass.getDeclaredField(name)
                .apply { isAccessible = true }.get(owner)
            result = listOf(
                "location",
                "original",
                "pending",
                "progress",
                "restoring",
                "recoveryAnchor",
                "handoffInFlight",
                "preparingSource",
                "layoutReady", "loadedEventSerial", "settledEventSerial", "layoutGeneration",
            )
                .joinToString { it + "=" + field(view, it) }
            val limiter = requireNotNull(field(view, "turnLimiter"))
            result += " limiter=" + field(limiter, "lastStart") + " now=" + SystemClock.uptimeMillis()
            val cache = requireNotNull(field(view, "prepared"))
            result += listOf(
                "stable",
                "current",
                "epoch",
                "touching",
                "selectionPossible",
                "capturing",
            )
                .joinToString(prefix = " cache:") { it + "=" + field(cache, it) }
        }
        return result
    }

    private fun tapButton(activity: ActivityScenario<MainActivity>, text: String) {
        compose.waitUntil(25_000) {
            hasReadyWebView(activity) && compose.onAllNodesWithTag("reader-loading")
                .fetchSemanticsNodes(atLeastOneRootRequired = false).isEmpty()
        }
        // The native reader now keeps page controls hidden; use the real edge-tap gesture.
        val bounds = webState(activity).bounds
        val point = androidx.compose.ui.geometry.Offset(
            if (text == "下一页") bounds.left + bounds.width() * .9f else bounds.left + bounds.width() * .1f,
            bounds.exactCenterY(),
        )
        val time = SystemClock.uptimeMillis()
        input(activity, MotionEvent.ACTION_DOWN, point.x, point.y, time)
        input(activity, MotionEvent.ACTION_UP, point.x, point.y, time)
    }

    private fun swipe(activity: ActivityScenario<MainActivity>, bounds: Rect, fromY: Float, toY: Float) {
        val time = SystemClock.uptimeMillis()
        val x = bounds.centerX().toFloat()
        input(activity, MotionEvent.ACTION_DOWN, x, bounds.top + bounds.height() * fromY, time)
        for (step in 1..8) {
            SystemClock.sleep(16)
            input(
                activity,
                MotionEvent.ACTION_MOVE,
                x,
                bounds.top + bounds.height() * (fromY + (toY - fromY) * step / 8),
                time,
            )
        }
        input(activity, MotionEvent.ACTION_UP, x, bounds.top + bounds.height() * toY, time)
    }

    private fun input(
        activity: ActivityScenario<MainActivity>,
        action: Int,
        x: Float,
        y: Float,
        down: Long,
        screenCoordinates: Boolean = true,
    ) {
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).apply {
            source = InputDevice.SOURCE_TOUCHSCREEN
        }.useEvent {
            activity.onActivity { host ->
                val decor = host.window.decorView
                val origin = IntArray(2).also(decor::getLocationOnScreen)
                if (screenCoordinates) {
                    it.offsetLocation(-origin[0].toFloat(), -origin[1].toFloat())
                }
                // Real Android dispatch through Compose, the snapshot host and native Readium.
                // Unlike UiAutomation this does not wait for WMS animations before returning UP.
                recordGesture(host, it, origin, "before")
                val handled = decor.dispatchTouchEvent(it)
                recordGesture(host, it, origin, "after:$handled")
            }
        }
    }

    private fun recordGesture(activity: MainActivity, event: MotionEvent, origin: IntArray, phase: String) {
        val host = descendants(activity.window.decorView).firstOrNull {
            it.javaClass.simpleName == "EpubPageTurnHost"
        }
        fun field(name: String): Any? = host?.javaClass?.getDeclaredField(name)?.apply {
            isAccessible = true
        }?.get(host)
        val web = runCatching { visibleWeb(activity) }.getOrNull()
        gestureHistory.addLast(
            phase + " action=" + event.actionMasked + " xy=" + event.x + "," + event.y +
                " age=" + (SystemClock.uptimeMillis() - event.eventTime) + " origin=" + origin.joinToString() +
                " web=" + web?.let(System::identityHashCode) + " y=" + web?.scrollY +
                " down=" + web?.canScrollVertically(1) + " ready=" + field("layoutReady") +
                " epoch=" + field("layoutGeneration") + " loaded=" + field("loadedEventSerial") +
                " settled=" + field("settledEventSerial") + " hostDown=" + field("downX") + "," + field("downY") +
                " edge=" + field("scrollEdge") + " dragging=" + field("dragging") +
                " multiple=" + field("multiplePointers"),
        )
        while (gestureHistory.size > 80) gestureHistory.removeFirst()
    }

    private fun shell(command: String) {
        android.os.ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(command))
            .use { it.readBytes() }
    }

    private fun hasReadyWebView(activity: ActivityScenario<MainActivity>): Boolean {
        var ready = false
        activity.onActivity { host ->
            ready = readerWorkflowWebViews(host.window.decorView).any {
                it.getGlobalVisibleRect(Rect()) && it.progress == 100 && it.contentHeight > 0
            }
        }
        return ready
    }

    private fun webState(activity: ActivityScenario<MainActivity>): WebState {
        var value: WebState? = null
        activity.onActivity { host ->
            val web = visibleWeb(host)
            val bounds = Rect().also { web.getGlobalVisibleRect(it) }
            value =
                WebState(
                    web.url.orEmpty(),
                    web.scrollX,
                    web.scrollY,
                    web.canScrollVertically(1),
                    web.canScrollHorizontally(1),
                    bounds,
                )
        }
        return requireNotNull(value)
    }

    private fun visibleWeb(activity: MainActivity): WebView = readerWorkflowWebViews(activity.window.decorView).filter {
        it.getGlobalVisibleRect(Rect())
    }
        .maxBy { view -> Rect().also { view.getGlobalVisibleRect(it) }.let { it.width().toLong() * it.height() } }

    private fun isPageTurning(activity: ActivityScenario<MainActivity>): Boolean {
        var active = false
        activity.onActivity { host ->
            val view = descendants(host.window.decorView).first { it.javaClass.simpleName == "EpubPageTurnHost" }
            fun field(name: String) = view.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(view)
            active = field("preparingSource") == true || field("source") != null
        }
        return active
    }

    private fun turnState(activity: ActivityScenario<MainActivity>, pauseAnimation: Boolean = false): TurnState {
        var result: TurnState? = null
        onReaderMain { host ->
            val view = descendants(host.window.decorView).first { it.javaClass.simpleName == "EpubPageTurnHost" }
            fun field(name: String): Any? =
                view.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(view)
            val source = field("source") as? Bitmap
            val targetReady = field("targetReady") as Boolean
            val sourceInk = hasInk(source)
            // A test-only sample of the live target replaces inspection of the removed target cache.
            val target = if (targetReady) {
                visibleWeb(host).let { web ->
                    val scale = minOf(1f, 320f / web.width.coerceAtLeast(1))
                    Bitmap.createBitmap(
                        (web.width * scale).toInt().coerceAtLeast(1),
                        (web.height * scale).toInt().coerceAtLeast(1),
                        Bitmap.Config.ARGB_8888,
                    ).also { sample ->
                        val canvas = android.graphics.Canvas(sample)
                        canvas.scale(scale, scale)
                        web.draw(canvas)
                    }
                }
            } else {
                null
            }
            val targetInk = hasInk(target)
            // Hold an actual rendered preview while querying Room; a busy device may otherwise finish
            // its 600 ms animation between the frame observation and the database assertion.
            if (pauseAnimation && sourceInk && targetInk) (field("animator") as? ReaderFrameAnimator)?.pause()
            if (pauseAnimation && target != null && !targetInk) {
                val image = File(host.cacheDir, "page-turn-empty-preview.png")
                if (!image.exists()) image.outputStream().use { target.compress(Bitmap.CompressFormat.PNG, 100, it) }
            }
            result =
                TurnState(
                    source != null,
                    sourceInk,
                    targetInk,
                    (field("settings") as ReaderSettings).pageTurnEffect,
                    "down=" + field("downX") + "," + field("downY") + " dragging=" + field("dragging") +
                        " target=" + targetReady + " capturing=" + field("captureInFlight") +
                        " restoring=" + field("restoring"),
                    (field("pending") as? EpubLocation)?.let { it.href + ":" + it.progression },
                    field("layoutReady") as Boolean,
                )
            target?.recycle()
        }
        return requireNotNull(result)
    }

    private fun hasInk(bitmap: Bitmap?): Boolean {
        if (bitmap == null || bitmap.isRecycled) return false
        var ink = 0
        for (y in 0 until bitmap.height step maxOf(1, bitmap.height / 120)) {
            for (x in 0 until bitmap.width step maxOf(1, bitmap.width / 120)) {
                val pixel = bitmap.getPixel(x, y)
                if (Color.red(pixel) < 120 && Color.green(pixel) < 120 && Color.blue(pixel) < 120) ink++
            }
        }
        return ink > 10
    }

    private fun descendants(view: View): Sequence<View> = sequence {
        yield(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(descendants(view.getChildAt(index)))
    }

    private data class WebState(
        val url: String,
        val x: Int,
        val y: Int,
        val canDown: Boolean,
        val canRight: Boolean,
        val bounds: Rect,
    )
    private data class TurnState(
        val active: Boolean,
        val sourceInk: Boolean,
        val targetInk: Boolean,
        val effect: ReaderPageTurnEffect,
        val gesture: String,
        val pending: String?,
        val layoutReady: Boolean,
    )
}

private inline fun MotionEvent.useEvent(block: (MotionEvent) -> Unit) {
    try {
        block(this)
    } finally {
        recycle()
    }
}
