package io.shenread.core.epub

import android.app.Activity
import android.graphics.Bitmap
import android.util.Size
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ActivityScenario
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.Assert.*
import org.junit.Test
import kotlin.coroutines.resume

class EpubVerticalScrollTest {
    @Test fun readsImageSizeFromATruncatedJpegWithoutDecodingPixels() {
        val image = Bitmap.createBitmap(320, 160, Bitmap.Config.ARGB_8888)
        val jpeg = try {
            java.io.ByteArrayOutputStream().use {
                assertTrue(image.compress(Bitmap.CompressFormat.JPEG, 90, it))
                it.toByteArray()
            }
        } finally {
            image.recycle()
        }
        assertTrue(jpeg.size > 1_024)
        assertEquals(Size(320, 160), imageHeaderSize(jpeg.copyOf(1_024)))
        assertNull(imageHeaderSize(byteArrayOf(1, 2, 3)))
    }

    @Test fun pendingInlineImageReservesItsHeightWithoutChangingTheAuthorsSize() = runBlocking {
        val scenario = ActivityScenario.launch(EpubVerticalScrollTestActivity::class.java)
        var owner: Activity? = null
        scenario.onActivity { owner = it }
        try {
            withTimeout(20_000) {
                withContext(Dispatchers.Main) {
                    val view = WebView(requireNotNull(owner))
                    try {
                        view.settings.javaScriptEnabled = true
                        view.settings.blockNetworkLoads = true
                        owner!!.setContentView(view)
                        val loaded = CompletableDeferred<Unit>()
                        view.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                loaded.complete(Unit)
                            }
                        }
                        view.loadDataWithBaseURL(
                            "https://readium_package/chapter.xhtml",
                            """
                            <!doctype html><style>${EpubInlineImageHints.CSS} #pending{display:block;width:160px}</style>
                            <p>先读正文</p><img id="pending" src="pending.jpg">
                            <img id="author" src="author.jpg" width="60" height="40">
                            """.trimIndent(),
                            "text/html",
                            "utf-8",
                            null,
                        )
                        loaded.await()
                        val candidates = org.json.JSONObject(
                            evaluate(view, EpubInlineImageHints.collectScript(0, 500)).orEmpty(),
                        ).getJSONArray("sources")
                        assertEquals(1, candidates.length())
                        assertTrue(candidates.getString(0).endsWith("pending.jpg"))
                        val hints = org.json.JSONArray().put(
                            org.json.JSONArray().put(candidates.getString(0))
                                .put(320).put(160),
                        )
                        evaluate(view, EpubInlineImageHints.applyScript(hints))
                        val probe = evaluate(
                            view,
                            "(()=>{const i=document.querySelector('#pending'),s=getComputedStyle(i);" +
                                "return [i.offsetWidth,i.offsetHeight,s.aspectRatio,s.height,i.outerHTML]})()",
                        )
                        assertEquals(probe, "80", evaluate(view, "document.querySelector('#pending').offsetHeight"))
                        assertEquals("40", evaluate(view, "document.querySelector('#author').offsetHeight"))
                    } finally {
                        view.destroy()
                    }
                }
            }
        } finally {
            scenario.close()
        }
    }

    @Test fun standaloneLargeImagesFitTheColumnWithoutChangingMixedContent() = runBlocking {
        val scenario = ActivityScenario.launch(EpubVerticalScrollTestActivity::class.java)
        var owner: Activity? = null
        scenario.onActivity { owner = it }
        try {
            withTimeout(20_000) {
                withContext(Dispatchers.Main) {
                    val view = WebView(requireNotNull(owner))
                    try {
                        view.settings.javaScriptEnabled = true
                        owner!!.setContentView(view)
                        val loaded = CompletableDeferred<Unit>()
                        view.webViewClient = object : WebViewClient() {
                            override fun onPageFinished(view: WebView, url: String) {
                                loaded.complete(Unit)
                            }
                        }
                        view.loadDataWithBaseURL(
                            null,
                            "<html><body><img width='488' height='1024'></body></html>",
                            "text/html",
                            "utf-8",
                            null,
                        )
                        loaded.await()
                        evaluate(
                            view,
                            "document.head.appendChild(document.createElement('style')).textContent=" +
                                org.json.JSONObject.quote(EpubFlowImageLayout.SINGLE_SCROLL_CSS),
                        )
                        evaluate(view, EpubFlowImageLayout.script)
                        assertEquals(
                            "true",
                            evaluate(
                                view,
                                "getComputedStyle(document.images[0]).width===getComputedStyle(document.body).width",
                            ),
                        )
                        evaluate(
                            view,
                            "document.body.insertAdjacentHTML('beforeend','<p>正文</p>');" +
                                "document.documentElement.removeAttribute('data-shenread-image-page')",
                        )
                        evaluate(view, EpubFlowImageLayout.script)
                        assertEquals(
                            "false",
                            evaluate(view, "document.documentElement.hasAttribute('data-shenread-image-page')"),
                        )
                    } finally {
                        view.destroy()
                    }
                }
            }
        } finally {
            scenario.close()
        }
    }

    @Test fun bothVerticalDirectionsStepAndRecognizeActualCssChapterEdges() = runBlocking {
        val scenario = ActivityScenario.launch(EpubVerticalScrollTestActivity::class.java)
        var owner: Activity? = null
        scenario.onActivity { owner = it }
        try {
            withTimeout(20_000) {
                withContext(Dispatchers.Main) {
                    val view = WebView(requireNotNull(owner))
                    try {
                        view.settings.javaScriptEnabled = true
                        view.settings.useWideViewPort = true
                        owner!!.setContentView(view)
                        for (axis in listOf(EpubWritingAxis.VERTICAL_RL, EpubWritingAxis.VERTICAL_LR)) {
                            val loaded = CompletableDeferred<Unit>()
                            view.webViewClient = object : WebViewClient() {
                                override fun onPageFinished(view: WebView, url: String) {
                                    loaded.complete(Unit)
                                }
                            }
                            val mode = if (axis == EpubWritingAxis.VERTICAL_RL) "vertical-rl" else "vertical-lr"
                            val paragraphs = (1..100).joinToString("") {
                                "<p>第 $it 段" + "縦書きの本文。".repeat(20) + "</p>"
                            }
                            val html = "<html style='writing-mode:$mode'><head>" +
                                "<meta name='viewport' content='width=device-width, initial-scale=1, " +
                                "maximum-scale=1, user-scalable=no, shrink-to-fit=no'/></head>" +
                                "<body style='font-size:18px;height:260px'>$paragraphs</body></html>"
                            view.loadDataWithBaseURL(
                                "https://reader.test/$mode.xhtml",
                                html,
                                "text/html",
                                "UTF-8",
                                null,
                            )
                            loaded.await()
                            suspendCancellableCoroutine<Unit> { pending ->
                                view.postOnAnimation {
                                    view.postOnAnimation { if (pending.isActive) pending.resume(Unit) }
                                }
                            }
                            evaluate(view, "document.scrollingElement.scrollLeft=0")
                            assertEquals(
                                evaluate(
                                    view,
                                    "JSON.stringify({mode:getComputedStyle(document.body).writingMode," +
                                        "x:document.scrollingElement.scrollLeft,width:innerWidth," +
                                        "scrollWidth:document.scrollingElement.scrollWidth})",
                                ),
                                "-1",
                                evaluate(view, EpubVerticalScroll.edge),
                            )
                            assertEquals("true", evaluate(view, EpubVerticalScroll.step(axis.scrollSign(true))))
                            assertEquals("0", evaluate(view, EpubVerticalScroll.edge))
                            assertEquals("true", evaluate(view, EpubVerticalScroll.step(axis.scrollSign(false))))
                            assertEquals("-1", evaluate(view, EpubVerticalScroll.edge))
                            evaluate(view, "document.scrollingElement.scrollLeft=${axis.forwardSign}*1e8")
                            assertEquals("1", evaluate(view, EpubVerticalScroll.edge))
                            assertEquals("false", evaluate(view, EpubVerticalScroll.step(axis.scrollSign(true))))
                            assertEquals("true", evaluate(view, EpubVerticalScroll.step(axis.scrollSign(false))))
                        }
                    } finally {
                        view.destroy()
                    }
                }
            }
        } finally {
            scenario.close()
        }
    }

    private suspend fun evaluate(view: WebView, script: String): String = suspendCancellableCoroutine { pending ->
        view.evaluateJavascript(script) { if (pending.isActive) pending.resume(it ?: "null") }
    }
}

class EpubVerticalScrollTestActivity : Activity()
