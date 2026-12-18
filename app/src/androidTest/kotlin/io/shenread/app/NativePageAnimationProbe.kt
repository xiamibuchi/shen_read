@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.zip.CRC32

/** Samples inside rendering, never through onActivity()/waitForIdleSync during a transition. */
internal fun ReaderPageTurnWorkflowTest.probePageAnimationFrames(routes: List<String> = listOf("sdk", "app-slide")) =
    runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arguments = InstrumentationRegistry.getArguments()
        val routeFilter = arguments.getString("animationProbeRoute")
        val selectedRoutes = routes.filter { routeFilter == null || routeFilter == it }
        require(selectedRoutes.isNotEmpty())
        val captureScreenshots = arguments.getString("captureAnimationScreenshots", "true") != "false"
        val directory = File(instrumentation.targetContext.cacheDir, "native-animation-frame-probe").apply { mkdirs() }
        val report = JSONArray()
        withBook { deps, settings, id, activity ->
            try {
                for (route in selectedRoutes) {
                    val effect = if (route == "sdk") ReaderPageTurnEffect.NONE else ReaderPageTurnEffect.SLIDE
                    settings.update(ReaderSettings(pageTurnEffect = effect))
                    var screen: MainActivity? = null
                    lateinit var host: View
                    lateinit var pager: View
                    lateinit var navigator: androidx.fragment.app.Fragment
                    activity.onActivity { main ->
                        screen = main
                        host =
                            animationProbeViews(main.window.decorView).first {
                                it.javaClass.simpleName == "EpubPageTurnHost"
                            }
                        fun find(manager: androidx.fragment.app.FragmentManager): androidx.fragment.app.Fragment? =
                            manager.fragments.firstNotNullOfOrNull {
                                if (it.javaClass.simpleName ==
                                    "EpubNavigatorFragment"
                                ) {
                                    it
                                } else {
                                    find(it.childFragmentManager)
                                }
                            }
                        navigator = requireNotNull(find(main.supportFragmentManager))
                        pager =
                            navigator.javaClass.getDeclaredField("resourcePager").apply {
                                isAccessible = true
                            }.get(navigator) as View
                        host.javaClass.getMethod("setPagePreparationEnabled", Boolean::class.javaPrimitiveType).invoke(
                            host,
                            route != "sdk",
                        )
                    }
                    compose.waitUntil(25_000) {
                        var ready = false
                        activity.onActivity {
                            ready =
                                (
                                    host.javaClass.getDeclaredField("settings").apply {
                                        isAccessible = true
                                    }.get(host) as ReaderSettings
                                    )
                                    .pageTurnEffect == effect &&
                                host.javaClass.getDeclaredField("layoutReady").apply {
                                    isAccessible = true
                                }.getBoolean(host)
                        }
                        ready
                    }
                    val scales = if (route == "sdk") listOf(0f, 1f, 10f) else listOf(0f, 10f)
                    for (scale in scales) {
                        android.os.ParcelFileDescriptor.AutoCloseInputStream(
                            instrumentation.uiAutomation.executeShellCommand(
                                "settings put global animator_duration_scale $scale",
                            ),
                        ).use { it.readBytes() }
                        for (case in listOf("within", "forwardChapter", "backwardChapter")) {
                            val backward = case == "backwardChapter"
                            val href = if (backward) "OEBPS/ch2.xhtml" else "OEBPS/ch1.xhtml"
                            val progression = if (case == "forwardChapter") 1.0 else 0.0
                            activity.onActivity {
                                @Suppress("UNCHECKED_CAST")
                                val restore = host.javaClass.getDeclaredField("restore").apply {
                                    isAccessible = true
                                }.get(host)
                                    as (EpubLocation) -> Boolean
                                assertTrue(restore(EpubLocation(href, progression = progression)))
                            }
                            compose.waitUntil(25_000) {
                                var ready = false
                                activity.onActivity {
                                    val web = animationProbeWeb(requireNotNull(screen))
                                    val place = runBlocking { deps.positions().position(id)?.epub }
                                    val layoutReady = host.javaClass.getDeclaredField("layoutReady").apply {
                                        isAccessible =
                                            true
                                    }.getBoolean(host)
                                    ready =
                                        layoutReady && web.url.orEmpty().contains(href.substringAfterLast('/')) &&
                                        place?.href == href &&
                                        if (progression == 1.0) {
                                            !web.canScrollHorizontally(1)
                                        } else {
                                            web.scrollX == 0 && web.canScrollHorizontally(1) &&
                                                (place.progression ?: 1.0) < .05
                                        }
                                }
                                ready
                            }
                            // Before sampling, flush already queued appearance work through the normal idle fence.
                            activity.onActivity { }
                            val before = requireNotNull(deps.positions().position(id))
                            val name = "$route-$case-${scale.toInt()}"
                            val row = JSONObject().put("route", route).put("case", case).put("scale", scale)
                            report.put(row)
                            val frames = JSONArray()
                            val shots = mutableListOf<Triple<Long, Bitmap, String>>()
                            val done = CountDownLatch(1)
                            val root = requireNotNull(screen).window.decorView
                            val marker = android.widget.TextView(requireNotNull(screen)).apply {
                                text = "$route / $case / scale=$scale"
                                setTextColor(android.graphics.Color.BLACK)
                                setBackgroundColor(android.graphics.Color.WHITE)
                                textSize = 14f
                            }
                            instrumentation.runOnMainSync {
                                (root as ViewGroup).addView(
                                    marker,
                                    android.widget.FrameLayout.LayoutParams(
                                        ViewGroup.LayoutParams.WRAP_CONTENT,
                                        ViewGroup.LayoutParams.WRAP_CONTENT,
                                        android.view.Gravity.TOP or android.view.Gravity.LEFT,
                                    ),
                                )
                            }
                            val progressField = host.javaClass.getDeclaredField("progress").apply {
                                isAccessible = true
                            }
                            val sourceField = host.javaClass.getDeclaredField("source").apply { isAccessible = true }
                            val preparingField = host.javaClass.getDeclaredField("preparingSource").apply {
                                isAccessible =
                                    true
                            }
                            val targetField = host.javaClass.getDeclaredField("targetReady").apply {
                                isAccessible = true
                            }
                            var bounds = Rect()
                            instrumentation.runOnMainSync {
                                animationProbeWeb(requireNotNull(screen)).getGlobalVisibleRect(bounds)
                            }
                            var started = SystemClock.uptimeMillis()
                            fun screenshot(label: String) {
                                val bitmap = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
                                try {
                                    val width = minOf(800, bounds.width(), bitmap.width)
                                    val height = minOf(800, bounds.height() / 2, bitmap.height)
                                    val left = (bounds.centerX() - width / 2).coerceIn(0, bitmap.width - width)
                                    val top = (bounds.centerY() - height / 2).coerceIn(0, bitmap.height - height)
                                    val crop = Bitmap.createBitmap(bitmap, left, top, width, height)
                                    val copy = requireNotNull(crop.copy(Bitmap.Config.ARGB_8888, false))
                                    crop.recycle()
                                    shots +=
                                        Triple(
                                            if (label ==
                                                "before"
                                            ) {
                                                -1L
                                            } else {
                                                SystemClock.uptimeMillis() - started
                                            },
                                            copy,
                                            label,
                                        )
                                } finally {
                                    bitmap.recycle()
                                }
                            }
                            if (captureScreenshots) screenshot("before")
                            lateinit var callback: Choreographer.FrameCallback
                            lateinit var drawListener: ViewTreeObserver.OnDrawListener
                            fun sample(kind: String) {
                                frames.put(
                                    JSONObject().put("kind", kind).put("ms", SystemClock.uptimeMillis() - started)
                                        .put(
                                            "webX",
                                            animationProbeWeb(requireNotNull(screen)).scrollX,
                                        ).put("pagerX", pager.scrollX)
                                        .put("progress", progressField.getFloat(host)).put(
                                            "snapshot",
                                            sourceField.get(host) != null,
                                        )
                                        .put(
                                            "preparing",
                                            preparingField.getBoolean(host),
                                        ).put("targetReady", targetField.getBoolean(host)),
                                )
                            }
                            try {
                                instrumentation.runOnMainSync {
                                    started = SystemClock.uptimeMillis()
                                    drawListener = ViewTreeObserver.OnDrawListener { sample("draw") }
                                    root.viewTreeObserver.addOnDrawListener(drawListener)
                                    var sawTurn = false
                                    callback = Choreographer.FrameCallback {
                                        sample("frame")
                                        val elapsed = SystemClock.uptimeMillis() - started
                                        val turning = sourceField.get(host) != null || preparingField.getBoolean(host)
                                        if (turning) sawTurn = true
                                        val finished = if (route == "sdk") {
                                            elapsed >= 1_200
                                        } else {
                                            sawTurn && !turning && elapsed >= 300
                                        }
                                        if (!finished && elapsed < 10_000) {
                                            root.postInvalidateOnAnimation()
                                            Choreographer.getInstance().postFrameCallback(callback)
                                        } else {
                                            done.countDown()
                                        }
                                    }
                                    Choreographer.getInstance().postFrameCallback(callback)
                                    val accepted = if (route == "sdk") {
                                        navigator.javaClass.getMethod(
                                            if (backward) "goBackward" else "goForward",
                                            Boolean::class.javaPrimitiveType,
                                        ).invoke(navigator, true)
                                    } else {
                                        host.javaClass.getMethod(
                                            "turn",
                                            Boolean::class.javaPrimitiveType,
                                        ).invoke(host, !backward)
                                    }
                                    row.put("accepted", accepted).put("triggerMs", SystemClock.uptimeMillis() - started)
                                    assertEquals(true, accepted)
                                }
                                if (captureScreenshots) {
                                    for (at in listOf(16L, 64L, 128L, 224L, 352L, 512L)) {
                                        SystemClock.sleep((started + at - SystemClock.uptimeMillis()).coerceAtLeast(0))
                                        screenshot("$at")
                                    }
                                }
                                assertTrue("绘制帧采样未完成", done.await(12, TimeUnit.SECONDS))
                            } finally {
                                instrumentation.runOnMainSync {
                                    Choreographer.getInstance().removeFrameCallback(callback)
                                    if (root.viewTreeObserver.isAlive) {
                                        root.viewTreeObserver.removeOnDrawListener(
                                            drawListener,
                                        )
                                    }
                                    (root as ViewGroup).removeView(marker)
                                }
                                row.put("frames", frames)
                                val images = JSONArray()
                                for ((ms, bitmap, label) in shots) {
                                    try {
                                        val bytes = ByteBuffer.allocate(bitmap.byteCount)
                                        bitmap.copyPixelsToBuffer(bytes)
                                        val hash = CRC32().apply { update(bytes.array()) }.value
                                        val file = File(directory, "$name-$label.png")
                                        file.outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
                                        images.put(JSONObject().put("ms", ms).put("crc", hash).put("file", file.name))
                                    } finally {
                                        bitmap.recycle()
                                    }
                                }
                                row.put("screenshots", images)
                            }
                            compose.waitUntil(25_000) {
                                val now = runBlocking { deps.positions().position(id) }
                                if (case == "within") {
                                    now != null && now != before && now.epub?.href == href
                                } else {
                                    now?.epub?.href == if (backward) "OEBPS/ch1.xhtml" else "OEBPS/ch2.xhtml"
                                }
                            }
                            assertTrue("未采集到绘制帧", frames.length() > 5)
                            val drawn = (0 until frames.length()).map { frames.getJSONObject(it) }.filter {
                                it.getString("kind") ==
                                    "draw"
                            }
                            if (route == "sdk") {
                                assertTrue("SDK 直调不应使用应用截图层", drawn.none { it.getBoolean("snapshot") })
                                // Scale 0/10 are observations; the SDK doesn't promise to use the system animator clock.
                                if (scale == 1f) {
                                    val key = if (case == "within") "webX" else "pagerX"
                                    val offsets = drawn.map { it.getInt(key) }
                                    assertTrue(
                                        "SDK 正常倍率下未绘制中间位置：$name / $offsets",
                                        offsets.any { it != offsets.first() && it != offsets.last() },
                                    )
                                }
                            } else {
                                assertTrue(
                                    "应用滑动没有绘制中间进度：$name",
                                    drawn.any {
                                        it.getDouble("progress") > 0 && it.getDouble("progress") < 1 &&
                                            it.getBoolean("snapshot")
                                    },
                                )
                            }
                        }
                    }
                }
                assertEquals(selectedRoutes.sumOf { if (it == "sdk") 9 else 6 }, report.length())
            } finally {
                File(directory, "report.json").writeText(report.toString(2))
            }
        }
    }

private fun animationProbeViews(view: View): Sequence<View> = sequence {
    yield(view)
    if (view is ViewGroup) for (at in 0 until view.childCount) yieldAll(animationProbeViews(view.getChildAt(at)))
}

private fun animationProbeWeb(activity: MainActivity): WebView = animationProbeViews(activity.window.decorView)
    .filterIsInstance<WebView>().first { it.isShown && it.getGlobalVisibleRect(Rect()) }
