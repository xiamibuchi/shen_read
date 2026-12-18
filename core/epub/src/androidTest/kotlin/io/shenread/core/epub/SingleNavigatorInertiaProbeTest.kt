@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.VelocityTracker
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.OverScroller
import androidx.test.core.app.ActivityScenario
import androidx.test.core.app.ApplicationProvider
import androidx.test.platform.app.InstrumentationRegistry
import androidx.viewpager.widget.ViewPager
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.Collections
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.math.abs
import kotlin.math.roundToInt
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** Research only: real loaded views, public ViewPager transforms/fake drag and one fling clock. */
class SingleNavigatorInertiaProbeTest {
    private val instrumentation get() = InstrumentationRegistry.getInstrumentation()
    private suspend fun host() = withContext(Dispatchers.Main) { requireNotNull(SingleNavigatorProbe.activity) }
    private suspend fun ready() = withTimeout(20_000) {
        while (true) {
            val value = withContext(Dispatchers.Main) {
                check(SingleNavigatorProbe.failures.isEmpty()) { SingleNavigatorProbe.failures.joinToString() }
                SingleNavigatorProbe.activity?.takeUnless { it.paper.inFlight || !it.paper.hasWindowFocus() }
            }
            if (value != null) return@withTimeout value
            delay(20)
        }
        error("unreachable")
    }

    @Test fun loadedChapterViewsCanShareScreenAndOneFlingCanContinueAcrossThem() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File(context.filesDir, "inertia-probe-${UUID.randomUUID()}.epub")
        SingleNavigatorVerticalProbeTest().fixture(file)
        val session =
            withContext(Dispatchers.IO) {
                EpubEngines.create(context).open(file.path, revision = sha256(file.readBytes())) as ReadiumSession
            }
        SingleNavigatorProbe.session = session
        SingleNavigatorProbe.initial = null
        SingleNavigatorProbe.activity = null
        SingleNavigatorProbe.switches.clear()
        SingleNavigatorProbe.failures.clear()
        val events = Collections.synchronizedList(mutableListOf<Perf.Event>())
        Perf.sink = events::add
        var scenario: ActivityScenario<SingleNavigatorProbeActivity>? = null
        var driver: VerticalPagerResearchDriver? = null
        val report = JSONObject().put("readiumVersion", BuildConfig.READIUM_VERSION)
        try {
            scenario = ActivityScenario.launch(SingleNavigatorProbeActivity::class.java)
            val activity = ready()
            val widthDp = InstrumentationRegistry.getArguments().getString("inertiaProbeWidthDp")?.toIntOrNull()
            if (widthDp != null) {
                withContext(Dispatchers.Main) {
                    activity.paper.layoutParams =
                        android.widget.FrameLayout.LayoutParams(
                            (widthDp * activity.resources.displayMetrics.density).roundToInt(),
                            ViewGroup.LayoutParams.MATCH_PARENT,
                        )
                }
                delay(400)
            }
            val navigatorId = withContext(Dispatchers.Main) { System.identityHashCode(activity.navigator) }
            val pager = withContext(Dispatchers.Main) { requireNotNull(findPager(activity.paper)) }
            val pair = withTimeout(10_000) {
                while (true) {
                    val webs = withContext(Dispatchers.Main) {
                        activity.allWebs().filter {
                            it.progress == 100 && it.visibility == View.VISIBLE
                        }.takeIf { loaded ->
                            loaded.any { it.url.orEmpty().endsWith("c0.xhtml") } &&
                                loaded.any { it.url.orEmpty().endsWith("c1.xhtml") }
                        }
                    }
                    if (webs != null) return@withTimeout webs
                    delay(25)
                }
                error("unreachable")
            }
            val source = withContext(Dispatchers.Main) { pair.first { it.url.orEmpty().endsWith("c0.xhtml") } }
            val target = withContext(Dispatchers.Main) { pair.first { it.url.orEmpty().endsWith("c1.xhtml") } }
            // Production currently injects appearance into the current resource only. A real
            // simultaneous-view path must also style the loaded neighbor before exposing it.
            withContext(Dispatchers.Main) {
                target.setBackgroundColor(android.graphics.Color.TRANSPARENT)
                target.settings.textZoom = source.settings.textZoom
                val css = script(source, "document.getElementById('shenread-reader-appearance').textContent")
                script(
                    target,
                    "(function(){var s=document.createElement('style');s.id='shenread-reader-appearance';" +
                        "s.textContent=$css;document.head.appendChild(s);" +
                        "window.dispatchEvent(new Event('resize'));return true})()",
                )
                script(target, EpubRichContent.script)
                script(target, session.themeScript())
                script(target, "document.fonts.ready.then(()=>true)")
            }
            delay(300)
            withContext(Dispatchers.Main) {
                script(source, "window.scrollTo(0,document.documentElement.scrollHeight);true")
                target.scrollTo(0, 0)
            }
            delay(100)
            report.put("nativeBefore", geometry(activity, pager))
            // Baseline: native fling cannot cross to the preloaded resource.
            withContext(Dispatchers.Main) { source.flingScroll(0, 7000) }
            delay(500)
            assertEquals(
                "OPS/c0.xhtml",
                withContext(Dispatchers.Main) {
                    activity.navigator.currentLocator.value.href.toString()
                },
            )
            report.put("nativeFlingCrossesChapter", false)

            driver =
                withContext(Dispatchers.Main) { VerticalPagerResearchDriver(activity, pager).also { it.install() } }
            val coordinator = driver
            withContext(Dispatchers.Main) {
                for (web in pair) {
                    coordinator.limits[web] =
                        script(
                            web,
                            "Math.round(Math.max(0,document.scrollingElement.scrollHeight-innerHeight)" +
                                "*devicePixelRatio)",
                        ).toDouble().roundToInt()
                }
            }
            // Freeze halfway through an actual pager transition. Both are live views and remain
            // attached to Readium's own fragment hierarchy; no screenshot enters this renderer.
            withContext(Dispatchers.Main) { coordinator.consume(pager.height * .5f) }
            delay(100)
            val both = geometry(activity, pager)
            report.put("halfway", both)
            report.put(
                "halfwayStyles",
                withContext(Dispatchers.Main) {
                    JSONArray(
                        pair.map { web ->
                            JSONObject().put("url", web.url)
                                .put(
                                    "dom",
                                    script(
                                        web,
                                        "JSON.stringify({html:" +
                                            "getComputedStyle(document.documentElement).backgroundColor," +
                                            "body:getComputedStyle(document.body).backgroundColor," +
                                            "font:getComputedStyle(document.querySelector('p')).fontSize," +
                                            "ratio:devicePixelRatio,innerHeight})",
                                    ),
                                )
                                .put(
                                    "ancestors",
                                    JSONArray(
                                        generateSequence(web as View) { it.parent as? View }.map {
                                            val background =
                                                (it.background as? android.graphics.drawable.ColorDrawable)?.color
                                            JSONObject().put(
                                                "type",
                                                it.javaClass.simpleName,
                                            ).put("background", background)
                                                .put("layer", it.layerType).put("alpha", it.alpha)
                                        }.toList(),
                                    ),
                                )
                        },
                    )
                },
            )
            val visible = both.getJSONArray("webs")
            assertEquals(2, (0 until visible.length()).count { visible.getJSONObject(it).getInt("visibleHeight") > 0 })
            val byUrl = (0 until visible.length()).map { visible.getJSONObject(it) }
            val a = byUrl.first { it.getString("url").endsWith("c0.xhtml") }
            val b = byUrl.first { it.getString("url").endsWith("c1.xhtml") }
            assertTrue(abs(a.getInt("bottom") - b.getInt("top")) <= 2)
            assertTrue(abs(a.getInt("left") - b.getInt("left")) <= 2)
            val bitmap = Bitmap.createBitmap(activity.paper.width, activity.paper.height, Bitmap.Config.ARGB_8888)
            val copied = suspendCancellableCoroutine<Int> { continuation ->
                PixelCopy.request(activity.window, bitmap, {
                    if (continuation.isActive) continuation.resume(it)
                }, Handler(Looper.getMainLooper()))
            }
            assertEquals(PixelCopy.SUCCESS, copied)
            // 单个像素可能落在正文笔画上；比较两块区域的主要底色。
            fun dominantPaperColor(centerY: Int): Int {
                val counts = mutableMapOf<Int, Int>()
                for (y in centerY - 24 until centerY + 24) {
                    for (x in 8 until 56) {
                        val color = bitmap.getPixel(x, y)
                        counts[color] = (counts[color] ?: 0) + 1
                    }
                }
                return counts.maxBy { it.value }.key
            }
            val upperColor = dominantPaperColor(bitmap.height / 4)
            val lowerColor = dominantPaperColor(bitmap.height * 3 / 4)
            File(context.filesDir, "single-navigator-live-halves.png").outputStream().use { out ->
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
                bitmap.recycle()
            }
            assertEquals("相邻真实视图必须使用同一原生纸张背景", upperColor, lowerColor)
            withContext(Dispatchers.Main) {
                coordinator.consume(-pager.height * .5f)
                coordinator.stop()
            }
            delay(120)
            assertEquals(0, withContext(Dispatchers.Main) { pager.currentItem })

            suspend fun prepare(index: Int, forward: Boolean) {
                withContext(Dispatchers.Main) {
                    coordinator.stop()
                    assertTrue(activity.jump(index, end = forward))
                }
                ready()
                delay(150)
                withContext(Dispatchers.Main) {
                    val current = requireNotNull(activity.visibleWeb())
                    if (forward) {
                        current.scrollBy(0, -(pager.height * .15f).roundToInt())
                    } else {
                        current.scrollTo(0, (pager.height * .15f).roundToInt())
                    }
                    val neighbor = activity.allWebs().first {
                        it.url.orEmpty().endsWith(if (forward) "c1.xhtml" else "c0.xhtml")
                    }
                    if (forward) {
                        neighbor.scrollTo(
                            0,
                            0,
                        )
                    } else {
                        script(neighbor, "window.scrollTo(0,document.documentElement.scrollHeight);true")
                    }
                    for (web in listOf(current, neighbor)) {
                        coordinator.limits[web] =
                            script(
                                web,
                                "Math.round(Math.max(0,document.scrollingElement.scrollHeight-innerHeight)" +
                                    "*devicePixelRatio)",
                            ).toDouble().roundToInt()
                    }
                    coordinator.frames.clear()
                    coordinator.commits = 0
                }
            }
            suspend fun fling(forward: Boolean) {
                val bounds = withContext(Dispatchers.Main) { Rect().also { activity.paper.getGlobalVisibleRect(it) } }
                val x = bounds.exactCenterX()
                val y = bounds.top + bounds.height() * if (forward) .8f else .2f
                input(MotionEvent.ACTION_DOWN, x, y)
                val down = lastDown
                for (step in 1..7) {
                    delay(12)
                    input(
                        if (step == 7) MotionEvent.ACTION_UP else MotionEvent.ACTION_MOVE,
                        x,
                        y + bounds.height() * .65f * step / 7 * if (forward) -1 else 1,
                        down,
                    )
                }
            }
            suspend fun finished() = withTimeout(10_000) {
                while (withContext(Dispatchers.Main) { coordinator.running || pager.isFakeDragging }) delay(20)
                delay(350)
            }
            // One physical release drives the transition and then actual chapter-native scroll.
            prepare(0, true)
            fling(true)
            finished()
            report.put("forwardFrames", JSONArray(coordinator.frames))
            report.put("forwardReleaseVelocity", coordinator.releaseVelocity)
            report.put("forwardCommits", coordinator.commits)
            assertEquals(1, withContext(Dispatchers.Main) { pager.currentItem })
            assertEquals(
                "OPS/c1.xhtml",
                withContext(Dispatchers.Main) {
                    activity.navigator.currentLocator.value.href.toString()
                },
            )
            assertTrue(withContext(Dispatchers.Main) { target.scrollY > 0 })
            assertTrue(
                coordinator.frames.any {
                    it.getBoolean("fling") && it.getInt("index") == 1 && it.getInt("y") > 0
                },
            )
            assertEquals(1, coordinator.commits)
            val forwardTarget = coordinator.frames.filter { it.getBoolean("fling") && it.getInt("index") == 1 }
            assertTrue(
                "接续时目标位置不能被 SDK 异步回写到章首",
                forwardTarget.zipWithNext().all { (a, b) ->
                    b.getInt("y") >=
                        a.getInt("y")
                },
            )

            prepare(1, false)
            fling(false)
            finished()
            report.put("backwardFrames", JSONArray(coordinator.frames))
            report.put("backwardReleaseVelocity", coordinator.releaseVelocity)
            report.put("backwardCommits", coordinator.commits)
            assertEquals(0, withContext(Dispatchers.Main) { pager.currentItem })
            assertEquals(
                "OPS/c0.xhtml",
                withContext(Dispatchers.Main) {
                    activity.navigator.currentLocator.value.href.toString()
                },
            )
            assertTrue(withContext(Dispatchers.Main) { source.canScrollVertically(1) })
            assertEquals(1, coordinator.commits)
            val backwardTarget = coordinator.frames.filter { it.getBoolean("fling") && it.getInt("index") == 0 }
            assertTrue(
                "反向接续时位置不能被 SDK 异步回写到章尾",
                backwardTarget.zipWithNext().all { (a, b) ->
                    b.getInt("y") <=
                        a.getInt("y")
                },
            )

            // A new touch must terminate the active app-owned fling immediately.
            prepare(0, true)
            fling(true)
            delay(40)
            val bounds = withContext(Dispatchers.Main) { Rect().also { activity.paper.getGlobalVisibleRect(it) } }
            input(MotionEvent.ACTION_DOWN, bounds.exactCenterX(), bounds.exactCenterY())
            assertFalse(withContext(Dispatchers.Main) { coordinator.running })
            input(MotionEvent.ACTION_CANCEL, bounds.exactCenterX(), bounds.exactCenterY(), lastDown)
            delay(150)
            val stoppedIndex = withContext(Dispatchers.Main) { pager.currentItem }
            val stoppedY = withContext(Dispatchers.Main) { activity.visibleWeb()?.scrollY }
            delay(200)
            assertEquals(stoppedIndex, withContext(Dispatchers.Main) { pager.currentItem })
            assertEquals(stoppedY, withContext(Dispatchers.Main) { activity.visibleWeb()?.scrollY })
            report.put("touchInterruptStopsFling", true)
            withContext(Dispatchers.Main) { assertEquals(navigatorId, System.identityHashCode(activity.navigator)) }
            report.put("oneNavigator", true).put("snapshotEvents", events.count { it.name == "epub.snapshot" })
            assertTrue(events.none { it.name == "epub.snapshot" })
            report.put("success", true)
        } catch (failure: Throwable) {
            report.put("error", failure.toString())
            withContext(Dispatchers.Main) {
                SingleNavigatorProbe.activity?.let { active ->
                    report.put(
                        "stateAtFailure",
                        JSONObject().put("inFlight", active.paper.inFlight)
                            .put(
                                "focus",
                                active.paper.hasWindowFocus(),
                            ).put("href", active.navigator.currentLocator.value.href.toString())
                            .put("failures", JSONArray(SingleNavigatorProbe.failures))
                            .put("geometry", findPager(active.paper)?.let { geometry(active, it) }),
                    )
                }
            }
            throw failure
        } finally {
            withContext(Dispatchers.Main) {
                driver?.dispose()
                SingleNavigatorProbe.activity?.finish()
            }
            scenario?.close()
            withContext(Dispatchers.Main) { session.close() }
            Perf.sink = null
            file.delete()
            File(context.filesDir, "single-navigator-inertia-report.json").writeText(report.toString(2))
        }
        Unit
    }

    private var lastDown = 0L
    private fun input(action: Int, x: Float, y: Float, down: Long = SystemClock.uptimeMillis()) {
        if (action == MotionEvent.ACTION_DOWN) lastDown = down
        MotionEvent.obtain(down, SystemClock.uptimeMillis(), action, x, y, 0).also {
            it.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                instrumentation.sendPointerSync(it)
            } finally {
                it.recycle()
            }
        }
    }

    private suspend fun geometry(activity: SingleNavigatorProbeActivity, pager: ViewPager) =
        withContext(Dispatchers.Main) {
            JSONObject().put(
                "index",
                pager.currentItem,
            ).put("pagerScrollX", pager.scrollX).put("pagerHeight", pager.height)
                .put("pagerWidth", pager.width)
                .put(
                    "webs",
                    JSONArray(
                        activity.allWebs().map { web ->
                            val r = Rect()
                            val visible = web.getGlobalVisibleRect(r)
                            JSONObject().put(
                                "url",
                                web.url,
                            ).put("webId", System.identityHashCode(web)).put("y", web.scrollY)
                                .put("textZoom", web.settings.textZoom)
                                .put("left", r.left).put("top", r.top).put("bottom", r.bottom)
                                .put("visibleHeight", if (visible) r.height() else 0)
                        },
                    ),
                )
        }
}

private fun findPager(view: View): ViewPager? = if (view is ViewPager) {
    view
} else if (view is ViewGroup) {
    (0 until view.childCount).firstNotNullOfOrNull { findPager(view.getChildAt(it)) }
} else {
    null
}

/** Deliberately test-only: not a supported Readium API for continuous publications. */
private class VerticalPagerResearchDriver(val activity: SingleNavigatorProbeActivity, val pager: ViewPager) {
    val limits = mutableMapOf<WebView, Int>()
    val frames = mutableListOf<JSONObject>()
    var commits = 0
    var running = false
        private set
    var releaseVelocity = 0
        private set
    private val scroller = OverScroller(activity)
    private var lastFlingY = 0
    private var bridge = 0f
    private var origin = 0
    private var tracker: VelocityTracker? = null
    private var downY = 0f
    private var downX = 0f
    private var lastY = 0f
    private var owned = false
    private var protected = false
    private val tick = object : Runnable {
        override fun run() {
            if (!running) return
            if (!scroller.computeScrollOffset()) {
                running = false
                settle()
                return
            }
            val y = scroller.currY
            consume((y - lastFlingY).toFloat())
            lastFlingY = y
            record(true)
            if (running) pager.postOnAnimation(this)
        }
    }

    fun install() {
        activity.paper.enabledAdapter = false
        pager.setPageTransformer(false, { page, position ->
            page.translationX = -position * page.width
            page.translationY = position * page.height
        }, View.LAYER_TYPE_NONE)
        activity.paper.researchTouch = ::touch
    }

    fun stop() {
        running = false
        scroller.forceFinished(true)
        pager.removeCallbacks(tick)
        settle()
    }
    private fun settle() {
        if (pager.isFakeDragging) pager.endFakeDrag()
        bridge = 0f
    }
    fun dispose() {
        stop()
        tracker?.recycle()
        tracker = null
        activity.paper.researchTouch = null
        activity.paper.enabledAdapter = true
        pager.setPageTransformer(false, null)
    }
    private fun currentWeb() = activity.allWebs().firstOrNull { web ->
        var root: View = web
        while (root.parent is View && root.parent !== pager) root = root.parent as View
        root.parent === pager && abs(root.left - pager.scrollX) <= 1
    } ?: activity.visibleWeb()

    fun consume(delta: Float) {
        if (abs(delta) < .01f) return
        var remaining = delta
        if (!pager.isFakeDragging) {
            val web = currentWeb() ?: return
            val before = web.scrollY
            val limit = limits[web] ?: return
            web.scrollTo(0, (before + remaining.roundToInt()).coerceIn(0, limit))
            remaining -= web.scrollY - before
            if (abs(remaining) < 1f) return
            val next = pager.currentItem + if (remaining > 0) 1 else -1
            if (next !in 0 until (pager.adapter?.count ?: 0)) {
                running = false
                return
            }
            origin = pager.currentItem
            if (!pager.beginFakeDrag()) {
                running = false
                return
            }
            bridge = 0f
        }
        val height = pager.height.toFloat()
        val nextBridge = (bridge + remaining).coerceIn(-height, height)
        pager.fakeDragBy(-(nextBridge - bridge) * pager.width / height)
        val used = nextBridge - bridge
        bridge = nextBridge
        if (abs(bridge) >= height - 1) {
            pager.endFakeDrag()
            if (pager.currentItem != origin) commits++
            bridge = 0f
            val rest = remaining - used
            if (abs(rest) > 1f) consume(rest)
        }
    }

    private fun record(fling: Boolean) {
        frames += JSONObject().put("ms", SystemClock.uptimeMillis()).put("fling", fling)
            .put("index", pager.currentItem).put("bridge", bridge).put("pagerX", pager.scrollX)
            .put("y", currentWeb()?.scrollY ?: -1).put("speed", scroller.currVelocity)
    }
    private fun touch(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                stop()
                tracker?.recycle()
                tracker = VelocityTracker.obtain().also { it.addMovement(event) }
                downY = event.y
                lastY = event.y
                downX = event.x
                owned = false
                protected = activity.paper.selectionActive
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                protected = true
                stop()
            }

            MotionEvent.ACTION_MOVE -> {
                tracker?.addMovement(event)
                if (!owned &&
                    event.eventTime - event.downTime >= android.view.ViewConfiguration.getLongPressTimeout()
                ) {
                    protected =
                        true
                }
                if (activity.paper.selectionActive) protected = true
                if (!protected && !owned && abs(event.y - downY) > 16 && abs(event.y - downY) > abs(event.x - downX)) {
                    // Cancel native ownership once, then one app clock owns all remaining motion.
                    activity.paper.researchTouch = null
                    MotionEvent.obtain(event).also {
                        it.action = MotionEvent.ACTION_CANCEL
                        activity.paper.dispatchTouchEvent(it)
                        it.recycle()
                    }
                    activity.paper.researchTouch = ::touch
                    owned = true
                }
                if (owned && !protected) {
                    consume(lastY - event.y)
                    record(false)
                }
                lastY = event.y
                return owned
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                tracker?.addMovement(event)
                if (owned && event.actionMasked == MotionEvent.ACTION_UP && !protected) {
                    tracker?.computeCurrentVelocity(1000, 12000f)
                    releaseVelocity = -(tracker?.yVelocity ?: 0f).roundToInt()
                    lastFlingY = 0
                    scroller.fling(0, 0, 0, releaseVelocity, 0, 0, -10_000_000, 10_000_000)
                    running = true
                    pager.postOnAnimation(tick)
                } else if (owned) {
                    stop()
                }
                tracker?.recycle()
                tracker = null
                return owned.also { owned = false }
            }
        }
        return false
    }
}
