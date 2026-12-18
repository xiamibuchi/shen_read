package io.shenread.core.editor

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputConnectionWrapper
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewAssetLoader
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONArray
import org.json.JSONObject

/** Only the bundled main frame can send editor messages. Document text is never executable code. */
@SuppressLint("SetJavaScriptEnabled")
internal class EditorWebView(
    context: Context,
    private val initial: String,
    private val language: EditorLanguage,
    private val label: String,
    private val readOnly: Boolean,
    private val completions: List<EditorCompletion>,
    private var colors: JSONObject,
    private val onEvent: (String, String) -> Unit,
    private val onSnapshot: (String) -> Unit,
) : WebView(context) {
    private val parts = StringBuilder()
    private var expectedLength = -1
    private var chunkIndex = 0
    private var snapshotRevision = -1
    private var disposed = false
    private var composing = false

    init {
        outlineProvider = android.view.ViewOutlineProvider.BOUNDS
        clipToOutline = true
        settings.javaScriptEnabled = true
        settings.allowFileAccess = false
        settings.allowContentAccess = false
        settings.domStorageEnabled = false
        settings.textZoom = (resources.configuration.fontScale * 100).toInt()
        settings.setSupportMultipleWindows(false)
        setBackgroundColor(Color.parseColor(colors.getString("background")))
        val assets = WebViewAssetLoader.Builder()
            .addPathHandler("/assets/", WebViewAssetLoader.AssetsPathHandler(context)).build()
        webViewClient = object : WebViewClient() {
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse =
                assets.shouldInterceptRequest(request.url) ?: WebResourceResponse(
                    "text/plain",
                    "utf-8",
                    HTTP_FORBIDDEN,
                    "Blocked",
                    emptyMap(),
                    "".byteInputStream(),
                )
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean = true
        }
        if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)) {
            WebViewCompat.addWebMessageListener(this, "editorBridge", setOf(ORIGIN)) { _, message, origin, main, _ ->
                if (main && origin.toString().trimEnd('/') == ORIGIN) {
                    val text = message.data.orEmpty()
                    post { if (!disposed) receive(text) }
                }
            }
            loadUrl(URL)
        } else {
            post { onEvent("notice", "当前系统 WebView 不支持编辑器通信，请更新系统 WebView。") }
        }
    }

    override fun onSizeChanged(width: Int, height: Int, oldWidth: Int, oldHeight: Int) {
        super.onSizeChanged(width, height, oldWidth, oldHeight)
        clipBounds = android.graphics.Rect(0, 0, width, height)
    }

    fun command(name: String, value: String = "") {
        if (name == "save" && composing) {
            onEvent("notice", "请先确认或取消输入法候选词，再点保存。")
            return
        }
        evaluateJavascript("window.editorApi.command(${JSONObject.quote(name)},${JSONObject.quote(value)})", null)
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val target = super.onCreateInputConnection(outAttrs) ?: return null
        return object : InputConnectionWrapper(target, false) {
            override fun setComposingText(text: CharSequence?, newCursorPosition: Int): Boolean =
                super.setComposingText(text, newCursorPosition).also { composition(!text.isNullOrEmpty()) }
            override fun setComposingRegion(start: Int, end: Int): Boolean =
                super.setComposingRegion(start, end).also { composition(start != end) }
            override fun commitText(text: CharSequence?, newCursorPosition: Int): Boolean =
                super.commitText(text, newCursorPosition).also { composition(false) }
            override fun finishComposingText(): Boolean = super.finishComposingText().also { composition(false) }
        }
    }

    private fun composition(active: Boolean) {
        post {
            composing = active
            if (!disposed) evaluateJavascript("window.editorApi.nativeComposition($active)", null)
        }
    }

    fun appearance(value: JSONObject) {
        if (colors.toString() == value.toString()) return
        colors = value
        setBackgroundColor(Color.parseColor(value.getString("background")))
        evaluateJavascript("window.editorApi.appearance($colors)", null)
    }

    private fun initialize() {
        if (initial.length > MAX_DOCUMENT_LENGTH) {
            onEvent("notice", "文档超过编辑器的 16 Mi 字符上限，请拆分后编辑。")
            return
        }
        val options = JSONObject().put("language", language.id).put("label", label).put("readOnly", readOnly)
            .put("colors", colors).put(
                "completions",
                JSONArray().apply {
                    completions.forEach {
                        put(JSONObject().put("label", it.label).put("detail", it.detail).put("apply", it.apply))
                    }
                },
            )
        evaluateJavascript("window.editorApi.begin($options)", null)
        sendInitial(0)
    }

    private fun sendInitial(index: Int) {
        if (disposed) return
        val start = index * CHUNK_SIZE
        if (start >= initial.length) {
            evaluateJavascript("window.editorApi.finish(${initial.length})", null)
            return
        }
        val chunk = quoteEditorChunk(initial.substring(start, minOf(start + CHUNK_SIZE, initial.length)))
        evaluateJavascript("window.editorApi.append($index,$chunk)") { post { sendInitial(index + 1) } }
    }

    // Malformed bridge data is an editor error, never a partially applied business document.
    @Suppress("TooGenericExceptionCaught")
    private fun receive(text: String) {
        try {
            val message = JSONObject(text)
            when (val type = message.getString("type")) {
                "boot" -> initialize()

                "snapshotStart" -> {
                    expectedLength = message.getInt("length")
                    require(expectedLength in 0..MAX_DOCUMENT_LENGTH)
                    snapshotRevision = message.getInt("revision")
                    chunkIndex = 0
                    parts.setLength(0)
                }

                "snapshotChunk" -> {
                    val chunk = message.getString("text")
                    require(message.getInt("revision") == snapshotRevision && message.getInt("index") == chunkIndex)
                    require(chunk.length <= CHUNK_SIZE && parts.length + chunk.length <= expectedLength)
                    parts.append(chunk)
                    chunkIndex++
                }

                "snapshotEnd" -> {
                    require(message.getInt("revision") == snapshotRevision && message.getInt("chunks") == chunkIndex)
                    require(parts.length == expectedLength)
                    onSnapshot(parts.toString())
                    parts.setLength(0)
                    expectedLength = -1
                }

                "ready" -> onEvent(type, message.optString("language"))

                "changed", "status" -> onEvent(type, message.optBoolean("dirty").toString())

                else -> onEvent(type, message.optString("message"))
            }
        } catch (error: Exception) {
            parts.setLength(0)
            expectedLength = -1
            onEvent("notice", "编辑器文档传输失败，请重试：${error.message}")
        }
    }

    override fun destroy() {
        disposed = true
        parts.setLength(0)
        super.destroy()
    }

    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        const val URL = "$ORIGIN/assets/code-editor/index.html"
        private const val CHUNK_SIZE = 32768
        private const val HTTP_FORBIDDEN = 403
    }
}

/** A bridge boundary may cut an emoji in half; keep UTF-16 code units intact across JS calls. */
internal fun quoteEditorChunk(value: String): String = buildString {
    JSONObject.quote(value).forEach { char ->
        if (char.isSurrogate()) append("\\u%04x".format(char.code)) else append(char)
    }
}
