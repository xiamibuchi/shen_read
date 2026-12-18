package io.shenread.core.data.source

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.net.URI
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton

/** A foreground reader owns the page; cancelling the rule dismisses its pending verification. */
@Singleton
class SourceBrowserRequests @Inject constructor() {
    private val current = MutableStateFlow<SourceBrowserPage?>(null)
    val page = current.asStateFlow()

    @Volatile private var foreground = false

    fun setForeground(visible: Boolean) {
        foreground = visible
    }

    fun open(
        url: String,
        title: String,
        html: String? = null,
        cookieTag: String? = null,
        preloadJs: String? = null,
        savePath: String? = null,
        captcha: Boolean = false,
    ): SourceBrowserPage {
        check(foreground) { "请返回应用前台，再重试书源网页验证" }
        require(URI(url).scheme?.lowercase() in setOf("http", "https")) { "书源网页仅支持 HTTP(S) 地址" }
        val request =
            SourceBrowserPage(UUID.randomUUID().toString(), url, title, html, cookieTag, preloadJs, savePath, captcha)
        if (!current.compareAndSet(null, request)) {
            error("请先完成或关闭当前书源网页，再重试")
        }
        return request
    }

    suspend fun await(request: SourceBrowserPage): SourceBrowserResult? {
        try {
            return request.completion.await()
        } finally {
            request.completion.cancel()
            current.compareAndSet(request, null)
        }
    }

    fun finish(id: String, result: SourceBrowserResult?) {
        val request = current.value?.takeIf { it.id == id } ?: return
        request.completion.complete(result)
        current.compareAndSet(request, null)
    }
}

data class SourceBrowserPage(
    val id: String,
    val url: String,
    val title: String,
    val html: String?,
    val cookieTag: String?,
    val preloadJs: String?,
    val savePath: String?,
    val captcha: Boolean,
) {
    internal val completion = CompletableDeferred<SourceBrowserResult?>()
    val isActive: Boolean get() = !completion.isCompleted
}

data class SourceBrowserResult(val url: String, val body: String, val statusCode: Int = 200)
