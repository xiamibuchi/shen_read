package io.shenread.core.data.source

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import androidx.webkit.ServiceWorkerClientCompat
import androidx.webkit.ServiceWorkerControllerCompat
import androidx.webkit.WebViewFeature
import java.util.concurrent.ConcurrentHashMap

/** WebView owns one process-wide worker client. Route only explicitly registered, live source sessions. */
internal object SourceServiceWorkers {
    private val sessions = ConcurrentHashMap<String, SourcePageTransport>()
    private var installed = false

    @Synchronized fun attach(id: String, page: SourcePageTransport) {
        if (!WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_BASIC_USAGE) ||
            !WebViewFeature.isFeatureSupported(WebViewFeature.SERVICE_WORKER_SHOULD_INTERCEPT_REQUEST)
        ) {
            return
        }
        if (!installed) {
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(object : ServiceWorkerClientCompat() {
                override fun shouldInterceptRequest(request: WebResourceRequest): WebResourceResponse? {
                    sessions.values.firstOrNull { it.owns(request) }?.let { return it.intercept(request) }
                    val navigations = sessions.values.filter { it.ownsWorkerNavigation(request) }
                    navigations.singleOrNull()?.let { return it.workerNavigation(request) }
                    if (request.url.isHierarchical &&
                        (
                            request.url.getQueryParameter("__shenread_worker") != null ||
                                request.url.getQueryParameter("__shenread_transport") != null ||
                                request.url.getQueryParameter("__shenread_worker_get") != null
                            )
                    ) {
                        return WebResourceResponse(
                            "text/plain",
                            "utf-8",
                            WORKER_GONE,
                            "Source page closed",
                            emptyMap(),
                            java.io.ByteArrayInputStream(byteArrayOf()),
                        )
                    }
                    // Untagged imports/GETs have no client ID in Android's API: never guess between sessions.
                    val owners = sessions.values.filter { it.workerOwns(request.url.toString()) }
                    return owners.singleOrNull()?.workerResource(request)
                }
            })
            installed = true
        }
        sessions[id] = page
    }

    fun detach(id: String) {
        sessions.remove(id)
    }

    private const val WORKER_GONE = 410
}
