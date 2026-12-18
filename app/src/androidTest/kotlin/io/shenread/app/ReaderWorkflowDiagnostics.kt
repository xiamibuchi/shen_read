@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Bitmap
import android.graphics.Rect
import android.util.Log
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.io.File
import java.util.Collections
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Frame inspection must not wait for a WebView animation to make the Android queue idle. */
internal fun onReaderMain(action: (MainActivity) -> Unit) {
    InstrumentationRegistry.getInstrumentation().runOnMainSync {
        val activity = ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED)
            .filterIsInstance<MainActivity>().single()
        action(activity)
    }
}

internal fun readerWorkflowWebViews(view: View): Sequence<WebView> = sequence {
    if (view is WebView) yield(view)
    if (view is ViewGroup) {
        for (index in 0 until view.childCount) yieldAll(readerWorkflowWebViews(view.getChildAt(index)))
    }
}

internal fun readerPaperIsFullscreen(
    activity: ActivityScenario<MainActivity>,
    type: String,
    statusBarVisible: Boolean = false,
): Boolean {
    var fullscreen = false
    activity.onActivity { host ->
        val root = host.window.decorView
        fun find(view: View): View? {
            if (view.javaClass.simpleName == type) return view
            if (view is ViewGroup) for (at in 0 until view.childCount) find(view.getChildAt(at))?.let { return it }
            return null
        }
        val paper = find(root) ?: return@onActivity
        val insets = ViewCompat.getRootWindowInsets(root) ?: return@onActivity
        val point = IntArray(2).also(paper::getLocationInWindow)
        fullscreen = insets.isVisible(WindowInsetsCompat.Type.statusBars()) == statusBarVisible &&
            !insets.isVisible(WindowInsetsCompat.Type.navigationBars()) &&
            !insets.isVisible(WindowInsetsCompat.Type.captionBar()) &&
            point.contentEquals(intArrayOf(0, 0)) && paper.width == root.width && paper.height == root.height
    }
    return fullscreen
}

/** Keep the original assertion failure while collecting actual resource, geometry and raster evidence. */
@Suppress("DEPRECATION") // WebView.scale is diagnostic evidence alongside the measured viewport ratio.
internal fun readerWorkflowFailureDiagnostics(activity: ActivityScenario<MainActivity>, label: String): String {
    val instrumentation = InstrumentationRegistry.getInstrumentation()
    val snapshots = Collections.synchronizedList(mutableListOf<String>())
    var responses = CountDownLatch(0)
    val result = runCatching {
        activity.onActivity { host ->
            fun flows(manager: androidx.fragment.app.FragmentManager) {
                manager.fragments.forEach { fragment ->
                    if (fragment.javaClass.simpleName == "EpubFlowFragment") {
                        val details = listOf(
                            "pending",
                            "paused",
                            "width",
                            "height",
                            "visuals",
                            "heights",
                            "failure",
                            "chapters",
                        )
                            .joinToString { name ->
                                name + "=" +
                                    fragment.javaClass.getDeclaredField(name).apply {
                                        isAccessible = true
                                    }.get(fragment)
                            }
                        snapshots.add("EpubFlowFragment $details")
                        val recycler = fragment.javaClass.getDeclaredField("list").apply {
                            isAccessible = true
                        }.get(fragment) as ViewGroup
                        snapshots.add(
                            "flow lifecycle=${fragment.lifecycle.currentState}" +
                                " viewLifecycle=${fragment.viewLifecycleOwner.lifecycle.currentState}" +
                                " saved=${fragment.childFragmentManager.isStateSaved} rows=" +
                                (0 until recycler.childCount).joinToString { at ->
                                    val row = recycler.getChildAt(at)
                                    "${row.tag}:${row.top},${row.height}"
                                },
                        )
                    }
                    flows(fragment.childFragmentManager)
                }
            }
            flows(host.supportFragmentManager)
            val views = readerWorkflowWebViews(host.window.decorView).toList()
            responses = CountDownLatch(views.size)
            views.forEachIndexed { index, web ->
                val bounds = Rect()
                val visible = web.getGlobalVisibleRect(bounds)
                val metadata = "WebView[$index] url=${web.url} shown=${web.isShown} visible=$visible bounds=$bounds" +
                    " nativeScroll=(${web.scrollX},${web.scrollY}) nativeSize=(${web.width},${web.height})" +
                    " scale=${web.scale} contentHeight=${web.contentHeight}"
                web.evaluateJavascript(READER_DOM_DIAGNOSTIC_SCRIPT) { value ->
                    snapshots.add(metadata + "\n" + value)
                    responses.countDown()
                }
            }
        }
        responses.await(3, TimeUnit.SECONDS)
        val detail = snapshots.joinToString("\n\n").ifBlank { "未收到 WebView DOM 诊断" }
        File(instrumentation.targetContext.cacheDir, "$label-dom.txt").writeText(detail)
        instrumentation.uiAutomation.takeScreenshot()?.let { bitmap ->
            File(instrumentation.targetContext.cacheDir, "$label-failure.png").outputStream().use {
                bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            }
            bitmap.recycle()
        }
        detail
    }.getOrElse { "诊断采集失败：${it.message}\n" + snapshots.joinToString("\n") }
    Log.e("ReaderWorkflow", "$label\n$result")
    return result
}

private val READER_DOM_DIAGNOSTIC_SCRIPT = """
    (() => {
      const rect = element => {
        const r = element.getBoundingClientRect();
        return {x:r.x,y:r.y,width:r.width,height:r.height,right:r.right,bottom:r.bottom};
      };
      const root = document.documentElement;
      return JSON.stringify({
        url:location.href,ready:document.readyState,
        viewport:{width:innerWidth,height:innerHeight,scrollX:scrollX,scrollY:scrollY,
          clientWidth:root.clientWidth,clientHeight:root.clientHeight,
          scrollWidth:root.scrollWidth,scrollHeight:root.scrollHeight},
        richGesture:window.__shenreadOverflowGesture?{
          tag:window.__shenreadOverflowGesture.element.tagName,
          left:window.__shenreadOverflowGesture.element.scrollLeft}:null,
        links:Array.from(document.querySelectorAll('a')).slice(0,6).map(e=>[e.id,e.href,rect(e)]),
        tables:Array.from(document.querySelectorAll('.shenread-reader-overflow')).slice(0,4).map(element=>{
          const s=getComputedStyle(element);return {rect:rect(element),
            fragments:Array.from(element.getClientRects()).map(r=>({x:r.x,y:r.y,width:r.width,height:r.height})),
            width:element.clientWidth,scrollWidth:element.scrollWidth,left:element.scrollLeft,
            overflow:s.overflow,overflowX:s.overflowX,widthStyle:s.width,display:s.display};
        }),
        backgrounds:[root,document.body].map(element => {
          const style = getComputedStyle(element);
          return {tag:element.tagName,image:style.backgroundImage,color:style.backgroundColor,rect:rect(element)};
        }),
        fonts:Array.from(document.fonts).map(font => ({family:font.family,status:font.status,weight:font.weight})),
        paragraphs:Array.from(document.querySelectorAll('h1,p')).slice(0,5).map(element => {
          const style = getComputedStyle(element);
          return {text:element.textContent.slice(0,80),font:style.font,fontFamily:style.fontFamily,
            color:style.color,alignment:style.textAlign,rect:rect(element)};
        }),
        images:Array.from(document.images).slice(0,20).map(image => ({
          src:image.src,currentSrc:image.currentSrc,complete:image.complete,
          naturalWidth:image.naturalWidth,naturalHeight:image.naturalHeight,
          display:getComputedStyle(image).display,rect:rect(image)
        }))
      });
    })()
""".trimIndent()
