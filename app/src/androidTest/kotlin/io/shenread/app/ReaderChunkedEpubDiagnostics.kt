@file:Suppress("MagicNumber")

package io.shenread.app

import android.graphics.Rect
import org.junit.Assert.assertTrue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/** Test-only A/B override: same APK and reading DOM; no production setting or alternate engine. */
internal fun useOriginalEpubSearchForComparison() {
    onReaderMain { activity ->
        fun fragments(manager: androidx.fragment.app.FragmentManager): Sequence<androidx.fragment.app.Fragment> =
            manager.fragments.asSequence().flatMap {
                sequenceOf(it) +
                    fragments(it.childFragmentManager)
            }
        val host = fragments(activity.supportFragmentManager).first {
            it.javaClass.simpleName ==
                "EpubScrollResourceFragment"
        }
        val session = host.javaClass.getDeclaredField("session").apply { isAccessible = true }.get(host)!!
        val search = session.javaClass.getDeclaredField("search").apply { isAccessible = true }.get(session)
        search.javaClass.getDeclaredField("preparedResource").apply { isAccessible = true }
            .set(search, { _: String -> null })
    }
}

/** Inspect clipped screen geometry, not merely presence in an off-screen preloaded DOM. */
internal fun largeEpubTargetVisible(id: String, needle: String? = null): Boolean {
    val visible = AtomicBoolean(false)
    var latch = CountDownLatch(0)
    onReaderMain { host ->
        val views = readerWorkflowWebViews(host.window.decorView).filter { it.getGlobalVisibleRect(Rect()) }.toList()
        latch = CountDownLatch(views.size)
        views.forEach { web ->
            val rect = Rect().also { web.getGlobalVisibleRect(it) }
            val origin = IntArray(2).also(web::getLocationOnScreen)
            val top = rect.top - origin[1]
            val bottom = rect.bottom - origin[1]
            val left = rect.left - origin[0]
            val right = rect.right - origin[0]
            web.evaluateJavascript(
                "(function(){var e=document.getElementById('" + id + "');if(!e)return false;" +
                    "var needle=" + org.json.JSONObject.quote(needle.orEmpty()) + ";" +
                    "if(needle){var at=e.textContent.indexOf(needle);if(at<0)return false;" +
                    "var walk=document.createTreeWalker(e,NodeFilter.SHOW_TEXT),n,r;" +
                    "while(n=walk.nextNode()){if(at<n.length){r=document.createRange();r.setStart(n,at);" +
                    "r.setEnd(n,Math.min(n.length,at+1));break;}at-=n.length;}if(!r)return false;e=r;}" +
                    // Require a real pixel of overlap; subpixel column-edge noise is not visible text.
                    "return Array.from(e.getClientRects()).some(function(r){" +
                    "return Math.min(r.bottom*devicePixelRatio," +
                    bottom +
                    ")-Math.max(r.top*devicePixelRatio," + top + ")>=1&&Math.min(r.right*devicePixelRatio," + right +
                    ")-Math.max(r.left*devicePixelRatio," + left + ")>=1;});})()",
            ) { value ->
                if (value == "true") visible.set(true)
                latch.countDown()
            }
        }
    }
    latch.await(2, TimeUnit.SECONDS)
    return visible.get()
}

internal fun largeEpubTargetFontSize(id: String): String {
    val result = java.util.concurrent.atomic.AtomicReference("")
    var latch = CountDownLatch(0)
    onReaderMain { host ->
        val views = readerWorkflowWebViews(host.window.decorView).filter { it.getGlobalVisibleRect(Rect()) }.toList()
        latch = CountDownLatch(views.size)
        views.forEach { web ->
            web.evaluateJavascript(
                "(function(){var e=document.getElementById('$id');return e?getComputedStyle(e).fontSize:'';})()",
            ) {
                val size = it.trim('"')
                if (size.isNotEmpty() && size != "null") result.set(size)
                latch.countDown()
            }
        }
    }
    latch.await(2, TimeUnit.SECONDS)
    return result.get()
}

internal fun largeEpubLiveParagraphCount(): Int {
    val maximum = AtomicInteger(0)
    var latch = CountDownLatch(0)
    onReaderMain { host ->
        val views = readerWorkflowWebViews(host.window.decorView).toList()
        latch = CountDownLatch(views.size)
        assertTrue("应加载生成的小资源", views.any { it.url.orEmpty().contains("_shenread_part=") })
        views.forEach { web ->
            web.evaluateJavascript("document.querySelectorAll('p').length") { value ->
                maximum.accumulateAndGet(value.toIntOrNull() ?: 0, ::maxOf)
                latch.countDown()
            }
        }
    }
    latch.await(2, TimeUnit.SECONDS)
    return maximum.get()
}

internal fun firstEpubChunkLastParagraph(): Int {
    val result = AtomicInteger(0)
    val latch = CountDownLatch(1)
    onReaderMain { host ->
        val web = readerWorkflowWebViews(host.window.decorView).first { it.url.orEmpty().contains("_shenread_part=0") }
        web.evaluateJavascript("Array.from(document.querySelectorAll('p')).slice(-1)[0].id") {
            result.set(it.trim('"').removePrefix("p").toInt())
            latch.countDown()
        }
    }
    latch.await(2, TimeUnit.SECONDS)
    return result.get().also { assertTrue(it > 0) }
}
