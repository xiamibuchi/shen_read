package io.shenread.core.mobi

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import kotlinx.coroutines.*
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile

/** Converts into caller-owned EPUB/PDF. Callers own atomic publication, identity and persisted anchors. */
interface MobiConverter {
    suspend fun convert(original: File, output: File): MobiOutputFormat
}

enum class MobiOutputFormat { EPUB, PDF }

object MobiConverters {
    const val MAX_INPUT_BYTES = 128L * 1024 * 1024
    const val VERSION = "foliate-readest-b34a0aa63163d19cd13e2ecd19b678394c32fee5-kindle-v2"
    fun create(context: Context): MobiConverter = FoliateMobiConverter(context.applicationContext)
}

private class FoliateMobiConverter(
    private val context: Context,
    private val main: CoroutineDispatcher = Dispatchers.Main,
    private val io: CoroutineDispatcher = Dispatchers.IO,
) : MobiConverter {
    @SuppressLint("SetJavaScriptEnabled", "JavascriptInterface")
    override suspend fun convert(original: File, output: File): MobiOutputFormat {
        withContext(io) { MobiGuard.validate(original, MobiConverters.MAX_INPUT_BYTES) }
        val completed = CompletableDeferred<MobiOutputFormat>()
        var bridge: ConversionBridge? = null
        var view: WebView? = null
        var success = false
        try {
            withContext(io) { bridge = ConversionBridge(output, completed) }
            withContext(main) {
                val web = WebView(context).also { view = it }
                web.settings.apply {
                    javaScriptEnabled = true
                    allowFileAccess = false
                    allowContentAccess = false
                    blockNetworkLoads = true
                    javaScriptCanOpenWindowsAutomatically = false
                    setSupportMultipleWindows(false)
                }
                web.addJavascriptInterface(requireNotNull(bridge), "MobiOutput")
                web.webViewClient = ConverterClient(context, original, completed)
                web.loadUrl("https://$HOST/index.html")
            }
            val format = withTimeout(TIMEOUT_MS) { completed.await() }
            success = true
            return format
        } catch (error: TimeoutCancellationException) {
            throw IOException("MOBI 转换超时，请使用较小的文件，或更新 Android System WebView 后重试", error)
        } finally {
            try {
                withContext(NonCancellable + main) {
                    view?.apply {
                        stopLoading()
                        removeJavascriptInterface("MobiOutput")
                        destroy()
                    }
                }
            } finally {
                withContext(NonCancellable + io) {
                    try {
                        bridge?.close()
                    } finally {
                        if (!success) output.delete()
                    }
                }
            }
        }
    }
}

private const val HOST = "mobi.invalid"
private const val TIMEOUT_MS = 90_000L
private const val MAX_RANGE = 64L * 1024 * 1024

private class ConverterClient(
    private val context: Context,
    private val original: File,
    private val completed: CompletableDeferred<MobiOutputFormat>,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse = try {
        val uri = request.url
        require(uri.scheme == "https" && uri.host == HOST && request.method == "GET")
        when (uri.path) {
            "/index.html" -> response("text/html", context.assets.open("mobi/index.html"))
            "/converter.js" -> response("text/javascript", context.assets.open("mobi/converter.js"))
            "/bootstrap.js" -> response("text/javascript", context.assets.open("mobi/bootstrap.js"))
            "/vendor/mobi.js" -> response("text/javascript", context.assets.open("mobi/vendor/mobi.js"))
            "/size" -> response("text/plain", ByteArrayInputStream(original.length().toString().toByteArray()))
            "/range" -> range(uri)
            else -> blocked()
        }
    } catch (_: IllegalArgumentException) {
        blocked()
    } catch (_: IOException) {
        blocked()
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        completed.completeExceptionally(IOException("MOBI 转换进程已退出，文件可能过大或损坏，请使用较小文件重试"))
        return true
    }

    private fun range(uri: Uri): WebResourceResponse {
        val start = requireNotNull(uri.getQueryParameter("start")?.toLongOrNull())
        val end = requireNotNull(uri.getQueryParameter("end")?.toLongOrNull())
        require(start in 0..original.length() && end in start..original.length() && end - start <= MAX_RANGE)
        return response("application/octet-stream", FileRange(original, start, end))
    }
    private fun response(type: String, input: InputStream) = WebResourceResponse(
        type,
        "UTF-8",
        java.net.HttpURLConnection.HTTP_OK,
        "OK",
        mapOf("Cache-Control" to "no-store", "Content-Security-Policy" to CSP),
        input,
    )
    private fun blocked() = WebResourceResponse(
        "text/plain",
        "UTF-8",
        java.net.HttpURLConnection.HTTP_FORBIDDEN,
        "Blocked",
        emptyMap(),
        ByteArrayInputStream(byteArrayOf()),
    )
    private companion object {
        const val CSP = "default-src 'none'; script-src 'self'; connect-src 'self' blob:; " +
            "img-src blob: data:; style-src 'unsafe-inline'"
    }
}

private class FileRange(file: File, start: Long, end: Long) : InputStream() {
    private val input = RandomAccessFile(file, "r").apply { seek(start) }
    private var remaining = end - start
    override fun read(): Int {
        if (remaining <= 0) return -1
        return input.read().also { if (it >= 0) remaining-- }
    }
    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (remaining <= 0) return -1
        return input.read(buffer, offset, minOf(length.toLong(), remaining).toInt()).also {
            if (it >
                0
            ) {
                remaining -= it
            }
        }
    }
    override fun close() = input.close()
}
