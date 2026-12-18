@file:Suppress("MagicNumber")

package io.shenread.core.epub

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.View
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import io.shenread.core.model.book.EpubNote
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.resolvedBackground
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.io.ByteArrayInputStream

/** A separate renderer: note links never enter the publication navigator. */
@Composable
fun EpubNoteSurface(
    session: EpubSession,
    note: EpubNote,
    settings: ReaderSettings,
    modifier: Modifier = Modifier,
    onError: (String) -> Unit = {},
) {
    val readium = session as? ReadiumSession ?: return
    key(note.id, settings) {
        AndroidView(modifier = modifier, factory = { context ->
            WebView(context).apply {
                tag = "shenread-epub-note"
                configureNoteWebView()
                installEpubImageActions(this, readium)
                setBackgroundColor(settings.resolvedBackground().backgroundArgb)
                webViewClient = NoteWebViewClient(readium, note, onError)
                loadDataWithBaseURL(
                    EpubNoteUrls.absolute(note.href),
                    noteDocument(note.html, settings),
                    "text/html",
                    "UTF-8",
                    null,
                )
            }
        }, onRelease = {
            it.stopLoading()
            it.destroy()
        })
    }
}

@SuppressLint("SetJavaScriptEnabled")
internal fun WebView.configureNoteWebView() {
    settings.javaScriptEnabled = false
    settings.allowFileAccess = false
    settings.allowContentAccess = false
    settings.blockNetworkLoads = true
    settings.domStorageEnabled = false
}

private class NoteWebViewClient(
    private val session: ReadiumSession,
    private val note: EpubNote,
    private val onError: (String) -> Unit,
) : WebViewClient() {
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        if (!request.isForMainFrame) return true
        EpubNoteUrls.linkTarget(request.url.toString())?.let {
            session.followNoteLink(note.id, EpubNoteUrls.absolute(it))
            return true
        }
        val href = EpubNoteUrls.resolve(note.href, request.url.toString()) ?: return true
        if (EpubNoteUrls.internal(href)) {
            session.followNoteLink(note.id, EpubNoteUrls.absolute(href))
        } else if (request.hasGesture()) {
            try {
                view.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(href)))
            } catch (_: ActivityNotFoundException) {
                onError("没有可以打开此链接的应用，请安装浏览器后重试")
            }
        }
        return true
    }
    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (!request.isForMainFrame) return
        view.visibility = View.INVISIBLE
        onError("注释显示失败，请关闭弹层后重试。原阅读位置已保留")
    }
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        // loadDataWithBaseURL's own data: document must reach WebView's local loader.
        if (request.isForMainFrame) return null
        val href = EpubNoteUrls.resolve(note.href, request.url.toString())?.takeIf(EpubNoteUrls::internal)
        val asset = href?.let { runBlocking(Dispatchers.IO) { session.noteDocuments.asset(it) } }
        return if (asset == null) {
            WebResourceResponse(
                "text/plain",
                "UTF-8",
                404,
                "Not Found",
                emptyMap(),
                ByteArrayInputStream(ByteArray(0)),
            )
        } else {
            WebResourceResponse(asset.first, null, ByteArrayInputStream(asset.second))
        }
    }
}

internal fun noteDocument(html: String, settings: ReaderSettings): String {
    val background = settings.resolvedBackground()
    fun colour(value: Int) = "#" + (value and 0xffffff).toString(16).padStart(6, '0')
    return "<!doctype html><html><head><title>书内注释</title>" +
        "<meta name='viewport' content='width=device-width,initial-scale=1'>" +
        "<meta http-equiv='Content-Security-Policy' content=\"default-src 'none'; style-src 'unsafe-inline'; " +
        "img-src https://shenread-note.invalid; base-uri 'none'; form-action 'none'\">" +
        "<style>body{margin:16px;overflow-wrap:anywhere;font-size:" + settings.textSizeSp +
        "px;line-height:" + settings.lineSpacingMultiplier + ";color:" + colour(background.textArgb) +
        ";background:" + colour(background.backgroundArgb) + "}img{max-width:100%;height:auto}" +
        "a{color:inherit;text-decoration:underline}table{border-collapse:collapse}" +
        "td,th{padding:.4em;border:1px solid}" +
        ".reader-note-scroll{overflow:auto;max-width:100%}pre{white-space:pre}ruby{line-height:normal}" +
        "rt{font-size:.55em;font-size:max(.55em,8px)}sup,sub{line-height:0}" +
        "blockquote{margin-inline:1em}</style></head><body>" +
        html + "</body></html>"
}
