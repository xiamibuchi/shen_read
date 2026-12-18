package io.shenread.core.data.source

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import io.shenread.core.contracts.repository.BookSourceRepository
import io.shenread.core.data.repository.SourceSessionRepository
import io.shenread.core.model.source.BookSource
import io.shenread.engine.url.RequestSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.util.concurrent.atomic.AtomicReference
import javax.inject.Inject

/** Shared attachment for visible login/verification pages as well as article views. */
class SourceWebPages @Inject constructor(
    private val transport: OkHttpHostServices,
    private val sources: BookSourceRepository,
    private val sessions: SourceSessionRepository,
) {
    fun attach(view: WebView, url: String, cookieTag: String?): SourceWebPageSession {
        val spec = AtomicReference(RequestSpec(url, cookieTag = cookieTag))
        val scriptsState = lazy {
            val source = runBlocking(Dispatchers.IO) { cookieTag?.let { sources.getSource(it) } }
                ?: BookSource(cookieTag ?: url, url)
            SourcePageScripts(source, null, sourcePageHost(view.context, transport), sessions) { spec.get() }
        }
        val network =
            SourcePageTransport(view.context, {
                spec.get()
            }, transport) { method, args -> scriptsState.value.call(method, args) }
        network.onClose = { if (scriptsState.isInitialized()) scriptsState.value.close() }
        network.install(view)
        return SourceWebPageSession(network, spec, transport) {
            SourceScriptSupport.headers(scriptsState.value.call("getHeaders", "[]")) { null }
        }
    }
}

class SourceWebPageSession internal constructor(
    private val network: SourcePageTransport,
    private val spec: AtomicReference<RequestSpec>,
    private val transport: OkHttpHostServices,
    private val headers: () -> Map<String, String>,
) : AutoCloseable {
    @Volatile private var initialized = false

    @Synchronized private fun initialize() {
        if (!initialized) {
            spec.set(spec.get().copy(headers = headers()))
            initialized = true
        }
    }
    fun html(value: String): String = network.html(value)

    @Suppress("TooGenericExceptionCaught") // Translate script/IO failures at the native WebView callback boundary.
    fun intercept(request: WebResourceRequest): WebResourceResponse? = try {
        initialize()
        network.intercept(request) ?: interceptSourceWebRequest(spec.get(), request, transport, network::html)
    } catch (error: Exception) {
        WebResourceResponse(
            "text/plain",
            "utf-8",
            SOURCE_PAGE_FAILURE,
            "Source script failure",
            emptyMap(),
            java.io.ByteArrayInputStream((error.message ?: "网页脚本失败").toByteArray()),
        )
    }
    override fun close() = network.close()
    private companion object {
        const val SOURCE_PAGE_FAILURE = 502
    }
}
