package io.shenread.app

import android.graphics.Rect
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.compose.ui.test.*
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import io.shenread.core.epub.EpubSession
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

private fun epubTestViews(view: View): Sequence<View> = sequence {
    yield(view)
    if (view is ViewGroup) for (at in 0 until view.childCount) yieldAll(epubTestViews(view.getChildAt(at)))
}

/** A transient intermediate layout must not satisfy the final navigation assertion. */
internal fun ContinuousReadingWorkflowTest.waitStableEpubTarget(target: String) {
    var visibleSince: Long? = null
    compose.waitUntil(30_000) {
        val now = android.os.SystemClock.uptimeMillis()
        if (!largeEpubTargetVisible(target)) {
            visibleSince = null
            false
        } else {
            val start = visibleSince ?: now.also { visibleSince = it }
            now - start >= 500
        }
    }
}

internal fun ContinuousReadingWorkflowTest.waitEpubModeReady(
    activity: ActivityScenario<MainActivity>,
    effect: ReaderPageTurnEffect,
) {
    compose.waitUntil(60_000) {
        var focused = false
        activity.onActivity { focused = it.window.decorView.hasWindowFocus() }
        if (!focused) return@waitUntil false
        if (compose.onAllNodesWithTag("reader-loading").fetchSemanticsNodes().isNotEmpty()) return@waitUntil false
        if (effect == ReaderPageTurnEffect.SCROLL) {
            compose.onAllNodesWithTag("epub-continuous-ready").fetchSemanticsNodes().isNotEmpty()
        } else {
            var ready = false
            activity.onActivity { host ->
                ready = epubTestViews(host.window.decorView).filter { it.javaClass.simpleName == "EpubPageTurnHost" }
                    .filter { it.isShown && it.getGlobalVisibleRect(Rect()) }.any { frame ->
                        val settings = frame.javaClass.getDeclaredField("settings").apply {
                            isAccessible = true
                        }.get(frame) as ReaderSettings
                        settings.pageTurnEffect == effect &&
                            frame.javaClass.getDeclaredField("layoutReady").apply {
                                isAccessible = true
                            }.getBoolean(frame)
                    }
            }
            ready
        }
    }
}

/** Capture native state as evidence; never invoke an action or modify the reader. */
internal fun captureEpubFailureState(activity: ActivityScenario<MainActivity>, label: String) {
    val report = JSONObject()
    activity.onActivity { host ->
        report.put("windowFocused", host.window.decorView.hasWindowFocus())
        val views = epubTestViews(host.window.decorView).toList()
        report.put(
            "webViews",
            JSONArray(
                views.filterIsInstance<WebView>().map { web ->
                    val rect = Rect()
                    val visible = web.getGlobalVisibleRect(rect)
                    JSONObject().put("url", web.url).put("visible", visible).put("bounds", rect.toString())
                        .put("longClickable", web.isLongClickable).put("hitType", web.hitTestResult.type)
                        .put("hitExtra", web.hitTestResult.extra).put("scrollY", web.scrollY)
                },
            ),
        )
        report.put(
            "pageHosts",
            JSONArray(
                views.filter { it.javaClass.simpleName == "EpubPageTurnHost" }.map { frame ->
                    val settings = frame.javaClass.getDeclaredField("settings").apply {
                        isAccessible = true
                    }.get(frame) as ReaderSettings
                    JSONObject().put("effect", settings.pageTurnEffect.name)
                        .put(
                            "ready",
                            frame.javaClass.getDeclaredField("layoutReady").apply {
                                isAccessible = true
                            }.getBoolean(frame),
                        )
                },
            ),
        )
        val flows = JSONArray()
        fun fragments(manager: androidx.fragment.app.FragmentManager) {
            manager.fragments.forEach { fragment ->
                if (fragment.javaClass.simpleName == "EpubFlowFragment") {
                    val session = fragment.javaClass.getDeclaredField("session").apply {
                        isAccessible = true
                    }.get(fragment) as? EpubSession
                    flows.put(
                        JSONObject().put("height", fragment.view?.height)
                            .put(
                                "pendingRestore",
                                fragment.javaClass.getDeclaredField("pending").apply {
                                    isAccessible = true
                                }.get(fragment) !=
                                    null,
                            )
                            .put(
                                "paused",
                                fragment.javaClass.getDeclaredField("paused").apply {
                                    isAccessible = true
                                }.getBoolean(fragment),
                            )
                            .put(
                                "heights",
                                fragment.javaClass.getDeclaredField("heights").apply {
                                    isAccessible = true
                                }.get(fragment).toString(),
                            )
                            .put("image", session?.image?.value?.href)
                            .put("selection", session?.selection?.value?.text),
                    )
                }
                fragments(fragment.childFragmentManager)
            }
        }
        fragments(host.supportFragmentManager)
        report.put("flows", flows)
    }
    File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "epub-five-$label-state.json")
        .writeText(report.toString(2))
}

internal fun captureEpubTargetState(activity: ActivityScenario<MainActivity>, label: String, target: String) {
    captureEpubFailureState(activity, label)
    val replies = java.util.Collections.synchronizedList(mutableListOf<String>())
    var latch = java.util.concurrent.CountDownLatch(0)
    activity.onActivity { host ->
        val webs = epubTestViews(host.window.decorView).filterIsInstance<WebView>().toList()
        latch = java.util.concurrent.CountDownLatch(webs.size)
        webs.forEach { web ->
            web.evaluateJavascript(
                "JSON.stringify({url:location.href,dpr:devicePixelRatio,width:innerWidth,height:innerHeight," +
                    "x:scrollX,y:scrollY,target:Array.from(document.querySelectorAll('#$target')).map(e=>" +
                    "Array.from(e.getClientRects()).map(r=>({top:r.top,bottom:r.bottom,left:r.left,right:r.right})))," +
                    "paragraphs:Array.from(document.querySelectorAll('p')).map(e=>e.id)})",
            ) { value ->
                replies.add(value)
                latch.countDown()
            }
        }
    }
    latch.await(3, java.util.concurrent.TimeUnit.SECONDS)
    File(InstrumentationRegistry.getInstrumentation().targetContext.cacheDir, "epub-five-$label-dom.txt")
        .writeText(replies.joinToString("\n"))
}
