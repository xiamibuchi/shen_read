@file:OptIn(org.readium.r2.shared.InternalReadiumApi::class)

package io.shenread.core.epub

import android.app.Application
import android.content.Context
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.core.app.ApplicationProvider
import io.shenread.core.model.settings.*
import kotlinx.coroutines.*
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.readium.r2.shared.publication.Link
import org.readium.r2.shared.publication.Manifest
import org.readium.r2.shared.publication.Metadata
import org.readium.r2.shared.publication.Publication
import org.readium.r2.shared.util.AbsoluteUrl
import org.readium.r2.shared.util.Url
import org.readium.r2.shared.util.data.EmptyContainer
import org.readium.r2.shared.util.data.ReadError
import org.readium.r2.shared.util.getOrElse
import org.readium.r2.shared.util.resource.Resource
import java.io.ByteArrayInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.Collections
import kotlin.coroutines.resume
import org.readium.r2.shared.util.use as useReadium

/** Actual Android WebView style/resource handling, plus the exact container supplied to Readium. */
class EpubAppearanceWebViewTest {
    @Test fun actualWebViewLoadsPaperAndHonoursParagraphStyleAndPublisherReset() = runBlocking {
        withTimeout(20_000) {
            withContext(Dispatchers.Main) {
                val context = ApplicationProvider.getApplicationContext<Context>()
                val assets = EpubAppearanceAssets { path -> context.assets.open(path).use { it.readBytes() } }
                val paper = ReaderBackgroundPresets.xuan
                val font = requireNotNull(
                    File("/system/fonts").listFiles()?.firstOrNull {
                        it.name.contains("Roboto") && it.extension == "ttf"
                    },
                )
                val settings = ReaderSettings(
                    background = paper,
                    paragraphBeforeDp = 12f,
                    fontId = "a".repeat(64),
                    alignment = ReaderTextAlignment.CENTER,
                )
                assets.update(
                    settings,
                    EpubAppearanceResources(font = font),
                )
                val loaded = CompletableDeferred<Unit>()
                val requests = Collections.synchronizedList(mutableListOf<String>())
                val responses = Collections.synchronizedMap(mutableMapOf<String, ByteArray>())
                val failures = Collections.synchronizedList(mutableListOf<String>())
                val container = assets.wrap(EmptyContainer<Resource>())
                // Listed paper follows WebViewServer's relative-link route; unlisted font
                // follows its absolute-URL fallback, covering both real server behaviours.
                val publication = Publication(
                    Manifest(
                        metadata = Metadata(),
                        resources = listOf(
                            Link(Url.fromDecodedPath(assets.paperUrl.substringAfter("https://readium_package/"))!!),
                        ),
                    ),
                    container,
                )
                val serve = nativeServer(context as Application, publication, failures)
                val view = WebView(context)
                try {
                    view.settings.javaScriptEnabled = true
                    view.webViewClient = object : WebViewClient() {
                        override fun onPageFinished(view: WebView, url: String) {
                            loaded.complete(Unit)
                        }
                        override fun shouldInterceptRequest(
                            view: WebView,
                            request: WebResourceRequest,
                        ): WebResourceResponse? {
                            requests += request.url.toString()
                            // Exercise the actual fixed-version SDK Uri conversion, URL routing,
                            // MIME selection and stream consumption rather than imitating them.
                            return try {
                                serve(request)?.also { response ->
                                    val bytes = response.data.use { it.readBytes() }
                                    responses[request.url.toString()] = bytes
                                    response.data = ByteArrayInputStream(bytes)
                                }
                            } catch (error: Exception) {
                                failures.add(request.url.toString() + ": " + error.stackTraceToString())
                                WebResourceResponse("text/plain", "UTF-8", ByteArrayInputStream(byteArrayOf()))
                            }
                        }
                    }
                    view.loadDataWithBaseURL(
                        "https://readium_package/chapter.xhtml",
                        "<html><head><link rel='icon' href='" + assets.paperUrl + "'/><style>" + assets.css(true) +
                            "body{font-family:ShenReadManagedFont}</style></head>" +
                            "<body><p id='text'>Paper 纸张正文</p></body></html>",
                        "text/html",
                        "UTF-8",
                        null,
                    )
                    loaded.await()
                    evaluate(view, EpubThemeOverrides.script(settings))
                    val computed = evaluate(
                        view,
                        "JSON.stringify({image:getComputedStyle(document.documentElement).backgroundImage," +
                            "margin:getComputedStyle(document.getElementById('text')).marginTop})",
                    )
                    val json = JSONObject(JSONObject("{\"v\":" + computed + "}").getString("v"))
                    assertTrue(json.getString("image").contains(assets.paperUrl))
                    assertEquals("0px", json.getString("margin"))
                    assertEquals(
                        "\"center\"",
                        evaluate(view, "getComputedStyle(document.getElementById('text')).textAlign"),
                    )
                    assertTrue(requests.contains(assets.paperUrl))
                    assertTrue(requests.contains(assets.fontUrl))
                    assertTrue(failures.toString(), failures.isEmpty())
                    assertArrayEquals(font.readBytes(), responses[assets.fontUrl])
                    assertTrue(
                        requireNotNull(responses[assets.paperUrl]).take(4).toByteArray().toString(Charsets.US_ASCII) ==
                            "RIFF",
                    )
                    assertEquals("true", evaluate(view, "document.fonts.check('16px ShenReadManagedFont')"))
                    assertEquals(
                        "true",
                        evaluate(
                            view,
                            "Array.from(document.fonts).some(f=>f.family==='ShenReadManagedFont'&&f.status==='loaded')",
                        ),
                    )
                    assets.update(ReaderSettings(paragraphSpacingEm = 2f), EpubAppearanceResources())
                    evaluate(view, "document.querySelector('style').textContent=" + JSONObject.quote(assets.css(true)))
                    evaluate(view, EpubThemeOverrides.script(ReaderSettings(paragraphSpacingEm = 2f)))
                    val reset = evaluate(view, "getComputedStyle(document.getElementById('text')).marginTop")
                    assertEquals("\"0px\"", reset)
                    assertEquals(
                        "\"36px\"",
                        evaluate(view, "getComputedStyle(document.getElementById('text')).marginBottom"),
                    )
                } finally {
                    view.destroy()
                    publication.close()
                }
            }
        }
    }

    @Test fun sessionResourceAllowlistRejectsTraversalUnselectedFontAndOverBudgetFiles() = runBlocking {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val file = File.createTempFile("appearance-image-", ".png", context.cacheDir).apply {
            writeBytes(byteArrayOf(1, 2, 3))
        }
        val assets = EpubAppearanceAssets()
        val container = assets.wrap(EmptyContainer<Resource>())
        try {
            val background = ReaderBackgroundPresets.white.copy(imageId = "a".repeat(64))
            assets.update(ReaderSettings(background = background), EpubAppearanceResources(background = file))
            assertArrayEquals(
                file.readBytes(),
                container[Url(assets.imageUrl)!!]!!.useReadium {
                    it.read().getOrElse { error -> throw IllegalStateException(error.toString()) }
                },
            )
            val relative = Url.fromDecodedPath(assets.imageUrl.substringAfter("https://readium_package/"))!!
            assertTrue(container.entries.contains(relative))
            assertArrayEquals(
                file.readBytes(),
                container[relative]!!.useReadium {
                    it.read().getOrElse { error -> throw IllegalStateException(error.toString()) }
                },
            )
            assertNull(container[Url(assets.fontUrl)!!])
            assertNull(container[Url(assets.imageUrl + "/../secret")!!])
            assertNull(container[Url("file:///data/data/private")!!])
            RandomAccessFile(file, "rw").use { it.setLength(33L * 1024 * 1024) }
            assets.update(ReaderSettings(fontId = "a".repeat(64)), EpubAppearanceResources(font = file))
            assertNull(container[Url(assets.fontUrl)!!])
            val old = assets.imageUrl
            assets.update(ReaderSettings(), EpubAppearanceResources())
            assertNull(container[Url(old)!!])
            container.close()
            assertNull(container[Url(assets.imageUrl)!!])
        } finally {
            file.delete()
            container.close()
        }
    }

    private suspend fun evaluate(view: WebView, script: String): String = suspendCancellableCoroutine { continuation ->
        view.evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
    }

    /** SDK internals are inspected only in this fixed-version integration test, never in production. */
    private fun nativeServer(
        application: Application,
        publication: Publication,
        failures: MutableList<String>,
    ): (WebResourceRequest) -> WebResourceResponse? {
        val cssClass = Class.forName("org.readium.r2.navigator.epub.css.ReadiumCss")
        val cssConstructor = cssClass.declaredConstructors.single {
            it.parameterTypes.lastOrNull()?.name == "kotlin.jvm.internal.DefaultConstructorMarker"
        }.apply { isAccessible = true }
        val css = cssConstructor.newInstance(
            null,
            null,
            null,
            null,
            null,
            AbsoluteUrl("https://readium_assets/")!!,
            31,
            null,
        )
        val serverClass = Class.forName("org.readium.r2.navigator.epub.WebViewServer")
        val server = serverClass.declaredConstructors.single { it.parameterTypes.size == 5 }
            .apply { isAccessible = true }.newInstance(
                application,
                publication,
                emptyList<String>(),
                false,
                { url: Url, error: ReadError ->
                    failures.add(url.toString() + ": " + error.toString())
                    Unit
                },
            )
        val method = serverClass.getDeclaredMethod("shouldInterceptRequest", WebResourceRequest::class.java, cssClass)
            .apply { isAccessible = true }
        return { request -> method.invoke(server, request, css) as? WebResourceResponse }
    }
}
