@file:Suppress("MagicNumber")

package io.shenread.core.epub

import android.graphics.Rect
import android.util.Log
import android.view.ActionMode
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import java.io.Closeable
import kotlin.coroutines.resume

/** Reads the DOM Range, never the debounced page locator's CSS selector. Polls only during selection. */
internal class ReadiumSelection(private val original: (EpubLocation) -> EpubLocation) : Closeable {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val value = MutableStateFlow<EpubSelection?>(null)
    val state = value.asStateFlow()
    private var mode: ActionMode? = null
    private var owner: EpubNavigatorFragment? = null
    private var selectionWeb: WebView? = null
    private var job: Job? = null
    private var closed = false

    fun attach(next: ActionMode?, navigator: EpubNavigatorFragment?) {
        if (closed || (next == null && navigator !== owner)) return
        if (next != null || mode != null) {
            traceSelection(if (next == null) "action-mode-ended" else "action-mode-started")
        }
        job?.cancel()
        if (navigator !== owner || next == null) selectionWeb = null
        mode = next
        owner = if (next != null) navigator else null
        if (next == null || navigator == null) {
            value.value = null
            return
        }
        job = scope.launch { observeRange(next, navigator) }
    }

    @Suppress("TooGenericExceptionCaught") // WebView/JSON failures must not escape a disappearing resource.
    private suspend fun observeRange(next: ActionMode, navigator: EpubNavigatorFragment) {
        try {
            val seen = mutableSetOf<WebView>()
            while (currentCoroutineContext().isActive && mode === next) {
                readVisibleRange(navigator, seen)
                delay(100)
            }
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            traceSelection("selection-read-failed ${error.javaClass.simpleName}")
            // A disappearing resource ends the selection, never takes down the reader.
            value.value = null
        }
    }

    private suspend fun readVisibleRange(navigator: EpubNavigatorFragment, seen: MutableSet<WebView>) {
        val active = selectionWeb?.takeIf { it.isShown && it.getGlobalVisibleRect(Rect()) }
        if (active != null && readRange(active, navigator, seen)) return
        for (web in visibleWebViews(navigator.view)) {
            if (web !== active && readRange(web, navigator, seen)) return
        }
    }

    private suspend fun readRange(web: WebView, navigator: EpubNavigatorFragment, seen: MutableSet<WebView>): Boolean {
        val raw = evaluate(web, if (seen.add(web)) RESET_STAMP + SNAPSHOT else SNAPSHOT)
        if (raw == "\"unchanged\"") return web === selectionWeb
        if (raw == "null") return false
        val selection = decode(JSONObject(raw), web, navigator)
        selectionWeb = web
        if (value.value == null) traceSelection("selection-range-ready")
        value.value = selection
        return true
    }

    suspend fun current(): EpubSelection? {
        val target = owner ?: return null
        val currentMode = mode
        val web = selectionWeb ?: return null
        val raw = evaluate(web, RESET_STAMP + SNAPSHOT)
        if (raw == "null" || owner !== target || mode !== currentMode) return null
        return decode(JSONObject(raw), web, target)
    }

    private fun decode(data: JSONObject, web: WebView, navigator: EpubNavigatorFragment): EpubSelection {
        val origin = IntArray(2).also(web::getLocationInWindow)
        val scale = web.width / data.getDouble("width")
        val location = navigator.currentLocator.value.toApp().copy(
            cssSelector = data.getString("selector"),
            highlight = data.getString("quote"),
            before = data.getString("before"),
            after = data.optString("after").takeIf { it.isNotEmpty() },
            textOffset = data.getInt("offset"),
            fragments = emptyList(),
            position = null,
        )
        return EpubSelection(
            original(location),
            data.getString("text"),
            origin[0] + (data.getDouble("left") * scale).toInt(),
            origin[1] + (data.getDouble("top") * scale).toInt(),
            origin[0] + (data.getDouble("right") * scale).toInt(),
            origin[1] + (data.getDouble("bottom") * scale).toInt(),
        )
    }

    fun selectAll() {
        val web = selectionWeb ?: return
        scope.launch { evaluate(web, "document.execCommand('selectAll');") }
    }

    fun clear() {
        val target = owner
        val current = mode
        mode = null
        job?.cancel()
        owner = null
        selectionWeb = null
        value.value = null
        current?.finish()
        target?.clearSelection()
    }

    override fun close() {
        clear()
        closed = true
        scope.cancel()
    }

    private fun visibleWebViews(root: View?): List<WebView> {
        val rect = Rect()
        val visible = mutableListOf<Pair<WebView, Long>>()
        fun collect(view: View) {
            if (!view.isShown || !view.getGlobalVisibleRect(rect)) return
            if (view is WebView) visible += view to (rect.width().toLong() * rect.height())
            if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
        }
        root?.let(::collect)
        return visible.sortedWith(
            compareByDescending<Pair<WebView, Long>> { it.first.hasFocus() }.thenByDescending { it.second },
        ).map { it.first }
    }

    private suspend fun evaluate(web: WebView, script: String): String = withTimeout(3_000) {
        suspendCancellableCoroutine { continuation ->
            web.evaluateJavascript(script) { if (continuation.isActive) continuation.resume(it) }
        }
    }

    private companion object {
        const val RESET_STAMP = "window.__shenreadSelectionSeen=null;"

        val SNAPSHOT = """
            (()=>{
              if(!window.__shenreadSelectionInstalled){window.__shenreadSelectionInstalled=true;window.__shenreadSelectionSerial=0;
                document.addEventListener('selectionchange',()=>window.__shenreadSelectionSerial++);}
              const s=getSelection();if(!s||!s.rangeCount||s.isCollapsed)return null;
              const stamp=[window.__shenreadSelectionSerial,scrollX,scrollY,innerWidth,innerHeight].join(':');
              if(window.__shenreadSelectionSeen===stamp)return 'unchanged';
              const r=s.getRangeAt(0);let n=r.startContainer,o=r.startOffset;
              if(n.nodeType!==3){const w=document.createTreeWalker(n,NodeFilter.SHOW_TEXT);let t;
                while(t=w.nextNode()){if(t.textContent.trim()&&r.intersectsNode(t)){n=t;o=0;break;}}}
              if(n.nodeType!==3)return null;
              let b=n.parentElement;while(b&&b!==document.body&&!/^(p|div|section|article|h[1-6]|li|td|th|blockquote|pre|figcaption|address|aside|header|footer|nav|main|dt|dd|dl|ol|ul|table|tr|thead|tbody|tfoot)$/.test(b.localName))b=b.parentElement;
              if(!b)return null;
              const norm=t=>t.replace(/[\u200b\u00ad]/g,'').replace(/[ \t\n\f\r]+/g,' ');
              const p=document.createRange();p.selectNodeContents(b);p.setEnd(n,o);const before=norm(p.toString()).trimStart();
              const selector=e=>{if(e.id&&document.querySelectorAll('#'+CSS.escape(e.id)).length===1)return '#'+CSS.escape(e.id);
                if(!e.parentElement)return e.localName;
                let v=e.localName+[...e.classList].map(c=>'.'+CSS.escape(c)).join('');
                if([...e.parentElement.children].filter(c=>c.matches(v)).length>1)v+=':nth-child('+([...e.parentElement.children].indexOf(e)+1)+')';
                return selector(e.parentElement)+' > '+v;};
              let after='';if(b.contains(r.endContainer)){const a=document.createRange();a.selectNodeContents(b);
                a.setStart(r.endContainer,r.endOffset);after=norm(a.toString()).slice(0,256);}
              const q=[...r.getClientRects()].find(q=>q.width>0&&q.bottom>0&&q.top<innerHeight&&q.right>0&&q.left<innerWidth);
              if(!q)return null;
              window.__shenreadSelectionSeen=stamp;
              return {selector:selector(b),offset:before.length,before:before.slice(-256),after,
                quote:norm(r.toString()).trim(),text:s.toString(),left:q.left,top:q.top,right:q.right,bottom:q.bottom,width:innerWidth};
            })()
        """.trimIndent()
    }
}

internal fun traceSelection(event: String) {
    if (Log.isLoggable("EpubSelection", Log.DEBUG)) Log.d("EpubSelection", event)
}
