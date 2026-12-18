@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
@file:Suppress("MagicNumber", "LongMethod", "TooManyFunctions")

package io.shenread.core.epub

import android.os.Bundle
import android.view.ActionMode
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import io.shenread.core.model.book.EpubLocation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.readium.r2.navigator.HyperlinkNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.navigator.input.InputListener
import org.readium.r2.navigator.input.TapEvent
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.AbsoluteUrl
import kotlin.math.ceil

/** One resource's DOM, displayed through a viewport-sized native window. */
class EpubFlowChapterFragment : Fragment() {
    internal val index get() = requireArguments().getInt("index")
    private val owner get() = parentFragment as EpubFlowFragment
    private val containerId = View.generateViewId()
    internal var navigator: EpubNavigatorFragment? = null
        private set
    internal var ready = false
        private set
    internal var selection: ActionMode? = null
        private set
    private var epoch = 0
    private var generation = 0
    private var closed = true
    private var refresh: Job? = null
    private var measuredHeight = 0
    private var webCache = emptyList<WebView>()
    private var visualGeneration = -1
    private var imageHints: Job? = null
    private var hintWindow: Pair<Int, Int>? = null
    private var layoutConfiguration: List<Any?>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        childFragmentManager.fragmentFactory = EpubNavigatorFragment.createDummyFactory()
        super.onCreate(savedInstanceState)
        childFragmentManager.fragments.forEach { childFragmentManager.beginTransaction().remove(it).commitNow() }
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        EpubImageTouchFrame(requireContext()).apply {
            id = containerId
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        closed = false
        val ticket = ++epoch
        val session = owner.session ?: return
        val frame = view as EpubImageTouchFrame
        frame.openHeldImage = { base, source ->
            valid(ticket) && session.activateImage(base, source)
        }
        val link = session.publication.readingOrder[index]
        val initial = session.publication.locatorFromLink(link)
        val configuration = EpubNavigatorFragment.Configuration(
            decorationTemplates = annotationTemplates(),
            disablePageTurnsWhileScrolling = true,
            shouldApplyInsetsPadding = false,
            selectionActionModeCallback = EpubSelectionActionMode(
                requireContext(), viewLifecycleOwner.lifecycleScope,
                { navigator }, selectAll = { navigator?.evaluateJavascript("document.execCommand('selectAll');") },
                customMenu = true,
                onEdit = if (owner.canEdit) ({ location -> owner.edit(session.originalLocation(location)) }) else null,
                onReadAloud = session.onReadAloudSelection?.let {
                    { location -> session.onReadAloudSelection?.invoke(session.originalLocation(location)) }
                },
                onSelectionModeChanged = { mode ->
                    selection = mode
                    if (valid(ticket)) session.textSelection.attach(mode, navigator)
                    if (valid(ticket)) owner.selectionChanged(this, mode)
                },
                selectionLocation = { locator ->
                    val raw = navigator?.evaluateJavascript(SELECTION_SELECTOR)
                    val selector = raw?.let {
                        runCatching { org.json.JSONTokener(it).nextValue() as? String }.getOrNull()
                    }
                    locator.toApp().copy(
                        cssSelector =
                            selector?.takeIf { it.isNotBlank() } ?: locator.toApp().cssSelector,
                    )
                },
                onLookup = if (owner.canLookup) ({ text -> owner.lookup(text) }) else null,
            ),
        ).apply { registerJavascriptInterface("ShenReadFlow") { Events(ticket) } }
        val factory = EpubNavigatorFactory(session.publication).createFragmentFactory(
            initialLocator = initial,
            readingOrder = listOf(link),
            initialPreferences = session.initialPreferences(),
            listener = object : EpubNavigatorFragment.Listener {
                override fun shouldFollowInternalLink(
                    link: org.readium.r2.shared.publication.Link,
                    context: HyperlinkNavigator.LinkContext?,
                ): Boolean {
                    if (valid(ticket)) session.activateNote(link, context is HyperlinkNavigator.FootnoteContext)
                    return false
                }
                override fun onExternalLinkActivated(url: AbsoluteUrl) {
                    if (valid(ticket)) EpubNoteUrls.linkTarget(url.toString())?.let(session::activateNote)
                }
            },
            paginationListener = object : EpubNavigatorFragment.PaginationListener {
                override fun onPageLoaded() {
                    if (valid(ticket)) applyAppearance()
                }
                override fun onPageChanged(pageIndex: Int, totalPages: Int, locator: Locator) = Unit
            },
            configuration = configuration,
        )
        navigator =
            factory.instantiate(
                requireContext().classLoader,
                EpubNavigatorFragment::class.java.name,
            ) as EpubNavigatorFragment
        navigator!!.addInputListener(object : InputListener {
            override fun onTap(event: TapEvent): Boolean {
                if (!valid(ticket) || selection != null) return false
                return frame.onReaderTap(
                    event,
                    contentWidth = view.width,
                    turn = { if (it) session.forward() else session.backward() },
                    showMenu = session.onCenterTap,
                )
            }
        })
        childFragmentManager.beginTransaction().replace(containerId, navigator!!).commitNow()
        session.annotations.attach(navigator)
        viewLifecycleOwner.lifecycleScope.launch {
            viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.RESUMED) {
                delay(EPUB_CHAPTER_TIMEOUT_MS)
                if (valid(ticket) && index !in owner.visuals) {
                    owner.chapterFailed(this@EpubFlowChapterFragment, IllegalStateException("章节加载超时"))
                }
            }
        }
    }

    private fun valid(ticket: Int = epoch) = !closed && ticket == epoch && owner.owns(this)

    // Readium and WebView share the chapter error callback at this boundary.
    @Suppress("TooGenericExceptionCaught")
    internal fun applyAppearance(preferencesChanged: Boolean = false) {
        if (!valid()) return
        refresh?.cancel()
        val ticket = epoch
        val revision = ++generation
        val session = owner.session ?: return
        layoutConfiguration = owner.layoutSignature
        refresh = viewLifecycleOwner.lifecycleScope.launch {
            try {
                if (preferencesChanged) navigator?.submitPreferences(session.initialPreferences())
                webCache = collectWebs(view)
                webCache.forEach { it.isNestedScrollingEnabled = false }
                clearEpubWebViewPaper(view, session.nativeBackground)
                val vertical = navigator?.evaluateJavascript(
                    "window.__shenreadScrollBlockLimit=" + owner.viewportHeight + "/devicePixelRatio;" +
                        EpubRichContent.script,
                )
                if (vertical == "true") {
                    session.requireNativeReading(owner.nativeReadingLocation() ?: session.renderOrder[index])
                    return@launch
                }
                navigator?.evaluateJavascript(
                    EpubFlowImageLayout.script,
                )
                navigator?.evaluateJavascript(
                    "(function(){var s=document.getElementById('shenread-reader-appearance');" +
                        "if(!s){s=document.createElement('style');s.id='shenread-reader-appearance';" +
                        "document.head.appendChild(s);}" +
                        "s.textContent=" +
                        JSONObject.quote(
                            session.continuousCss() + WINDOW_CSS + EpubFlowImageLayout.SINGLE_SCROLL_CSS +
                                EpubFlowImageLayout.galleryCss(paginated = false) + EpubInlineImageHints.CSS,
                        ) +
                        ";" +
                        "document.documentElement.style.setProperty('--shenread-reader-block-limit'," +
                        owner.viewportHeight + "/devicePixelRatio+'px');" +
                        "window.__shenreadFlowGeneration=" + revision + ";})();",
                )
                navigator?.evaluateJavascript(session.themeScript())
                val raw = navigator?.evaluateJavascript(MEASURE)
                if (valid(ticket) && revision == generation) accept(raw)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                if (valid(ticket)) owner.chapterFailed(this@EpubFlowChapterFragment, error)
            }
        }
    }

    private fun accept(raw: String?) {
        if (!valid()) return
        val value = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        if (value.optInt("generation", -1) != generation) return
        val width = value.optDouble("width")
        val height = value.optDouble("height")
        val scale = value.optDouble("scale")
        val actualWidth = view?.width ?: return
        if (!width.isFinite() || !height.isFinite() || !scale.isFinite()) return
        if (width <= 0 || height <= 0 || scale <= 0 || actualWidth <= 0) return
        // innerWidth is integer CSS pixels; nativeWidth/innerWidth accumulates rounding error
        // over long resources. Use the same browser scale as locators and scroll positions.
        val pixels = ceil(height * scale)
        if (pixels > Int.MAX_VALUE - owner.viewportHeight.toDouble()) {
            owner.chapterFailed(this, IllegalStateException("章节排版高度超出支持范围"))
            return
        }
        ready = true
        measuredHeight = pixels.toInt().coerceAtLeast(1)
        owner.measured(this, measuredHeight, value)
        syncWindow()
    }

    private inner class Events(private val ticket: Int) {
        @JavascriptInterface fun changed(raw: String) {
            view?.post { if (valid(ticket)) accept(raw) }
        }

        @JavascriptInterface fun decoded(revision: Int) {
            view?.post {
                if (!valid(ticket) || revision != generation || visualGeneration == revision) return@post
                visualGeneration = revision
                webCache.firstOrNull()?.postVisualStateCallback(
                    revision.toLong(),
                    object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            if (valid(ticket) &&
                                revision == generation
                            ) {
                                owner.visuallyReady(this@EpubFlowChapterFragment)
                            }
                        }
                    },
                )
            }
        }
    }

    internal fun syncWindow() {
        if (!valid() || selection != null) return
        val root = view ?: return
        val row = root.parent as? View ?: return
        val visible = row.bottom > 0 && row.top < owner.viewportHeight
        (root as? ViewGroup)?.let { frame ->
            val focusability =
                if (visible) ViewGroup.FOCUS_AFTER_DESCENDANTS else ViewGroup.FOCUS_BLOCK_DESCENDANTS
            if (frame.descendantFocusability != focusability) frame.descendantFocusability = focusability
            if (!visible && frame.hasFocus()) frame.clearFocus()
        }
        val windowHeight = minOf(owner.heightOf(index), owner.viewportHeight).coerceAtLeast(1)
        if (root.layoutParams.height !=
            windowHeight
        ) {
            root.layoutParams = root.layoutParams.apply { height = windowHeight }
        }
        if (!visible) return
        val offset = (-row.top).coerceIn(0, (owner.heightOf(index) - windowHeight).coerceAtLeast(0))
        root.translationY = offset.toFloat()
        webCache.forEach { if (it.scrollY != offset) it.scrollTo(0, offset) }
        prepareImageHints(offset)
    }

    private fun prepareImageHints(offset: Int) {
        val height = owner.viewportHeight
        if (!ready || height <= 0) return
        val key = generation to offset / (height / 2).coerceAtLeast(1)
        if (hintWindow == key) return
        val session = owner.session ?: return
        hintWindow = key
        imageHints?.cancel()
        imageHints = viewLifecycleOwner.lifecycleScope.launch {
            val candidates = navigator?.evaluateJavascript(EpubInlineImageHints.collectScript(offset, height))
                ?: return@launch
            val sizes = session.inlineImageHints.sizes(candidates)
            if (sizes.length() > 0 && valid() && key == hintWindow && key.first == generation) {
                navigator?.evaluateJavascript(EpubInlineImageHints.applyScript(sizes))
            }
        }
    }

    internal suspend fun topOf(location: EpubLocation): Int {
        val raw = navigator?.evaluateJavascript(EpubScrollLocators.topScript(location))
        val target = raw?.toDoubleOrNull()?.takeIf { it.isFinite() && it >= 0 }
            ?: ((location.progression ?: 0.0) * measuredHeight)
        return target.coerceIn(0.0, measuredHeight.toDouble()).toInt()
    }
    internal suspend fun locationAt(top: Int, precise: Boolean = true): EpubLocation? {
        val revision = generation
        val raw = if (precise) navigator?.evaluateJavascript(EpubScrollLocators.locationScript(top)) else null
        if (!valid() || revision != generation) return null
        val anchor = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        return viewportLocation(top, anchor)
    }

    internal fun viewportLocation(top: Int, anchor: JSONObject? = null): EpubLocation? {
        val session = owner.session ?: return null
        val base = session.renderOrder.getOrNull(index) ?: return null
        val progression = (top.toDouble() / measuredHeight.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return session.originalLocation(
            base.copy(
                progression = progression,
                fragments = emptyList(),
                cssSelector = anchor?.optString("selector")?.takeIf(String::isNotEmpty),
                highlight = anchor?.optString("highlight")?.takeIf(String::isNotEmpty),
                before = anchor?.optString("before")?.takeIf(String::isNotEmpty),
                after = anchor?.optString("after")?.takeIf(String::isNotEmpty),
            ),
        ).copy(totalProgression = epubContinuousProgress(index, session.renderOrder.size, progression))
    }
    internal suspend fun capture(rowTop: Int): JSONObject? =
        navigator?.evaluateJavascript(EpubFlowAnchors.capture(rowTop))
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
    internal suspend fun restore(value: JSONObject): JSONObject? =
        navigator?.evaluateJavascript(EpubFlowAnchors.restore(value))
            ?.let { runCatching { JSONObject(it) }.getOrNull() }
    internal fun clearAnchor() {
        webCache.firstOrNull()?.evaluateJavascript(EpubFlowAnchors.CLEAR, null)
    }
    internal fun web(): WebView? = webCache.firstOrNull()

    /** Native scrollTo is asynchronous in Chromium. Do not sample a caret from its old viewport. */
    internal suspend fun awaitWindowProjection(): Boolean = withTimeoutOrNull(3_000) {
        while (valid()) {
            syncWindow()
            val target = view?.translationY?.toDouble() ?: return@withTimeoutOrNull false
            val state = navigator?.evaluateJavascript(
                "({y:scrollY*devicePixelRatio,height:innerHeight*devicePixelRatio,scale:devicePixelRatio})",
            )
                ?.let { runCatching { JSONObject(it) }.getOrNull() }
            val web = webCache.firstOrNull()
            val tolerance = (state?.optDouble("scale", 1.0) ?: 1.0) + 1
            if (state != null && web != null && kotlin.math.abs(state.optDouble("y") - target) <= tolerance &&
                kotlin.math.abs(web.scrollY - target) <= tolerance &&
                kotlin.math.abs(state.optDouble("height") - web.height) <= tolerance
            ) {
                return@withTimeoutOrNull true
            }
            // Readium may still be completing its initial DOM scroll. Explicitly finish that
            // scroll for a requested navigation; ordinary drag frames stay native-only.
            navigator?.evaluateJavascript("window.scrollTo({top:" + target + "/devicePixelRatio,behavior:'instant'});")
            delay(16)
        }
        false
    } == true

    override fun onDestroyView() {
        closed = true
        epoch++
        refresh?.cancel()
        imageHints?.cancel()
        hintWindow = null
        selection?.finish()
        owner.session?.textSelection?.attach(null, navigator)
        owner.session?.annotations?.detach(navigator)
        selection = null
        webCache.forEach { it.removeJavascriptInterface("ShenReadFlow") }
        webCache = emptyList()
        (parentFragment as? EpubFlowFragment)?.session?.let { session ->
            if (session.navigator === navigator) session.navigator = null
        }
        navigator = null
        layoutConfiguration = null
        ready = false
        super.onDestroyView()
    }

    private companion object {
        const val SELECTION_SELECTOR = "(function(){var s=getSelection();if(!s||!s.rangeCount)return null;" +
            "var n=s.getRangeAt(0).startContainer,e=n.nodeType===3?n.parentElement:n,parts=[];" +
            "for(var p=e;p&&p.nodeType===1;p=p.parentElement){if(p.id){parts.unshift('#'+CSS.escape(p.id));break;}" +
            "var at=1;for(var q=p.previousElementSibling;q;q=q.previousElementSibling)" +
            "if(q.localName===p.localName)at++;" +
            "parts.unshift(p.localName+':nth-of-type('+at+')');}return parts.join('>');})();"
        fun collectWebs(view: View?): List<WebView> = when (view) {
            is WebView -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { collectWebs(view.getChildAt(it)) }
            else -> emptyList()
        }
        const val WINDOW_CSS = "html,body{height:auto!important;min-height:0!important;max-height:none!important;}" +
            "html{overflow-y:hidden!important;}body{overflow-y:visible!important;}"
        val MEASURE = """
            (function(){if(!document.body)return null;
              if(!window.__shenreadFlowMeasure){
                window.__shenreadFlowMeasure=function(){var b=document.body,r=b.getBoundingClientRect();
                  var v={generation:window.__shenreadFlowGeneration,width:innerWidth,scale:devicePixelRatio,
                    height:Math.max(1,scrollY+r.top+Math.max(r.height,b.scrollHeight)
                      +parseFloat(getComputedStyle(b).marginBottom||0))};
                  var a=window.__shenreadFlowAnchor;if(a&&a.range.startContainer.isConnected){
                    v.anchorDocY=a.range.getBoundingClientRect().top+scrollY;v.anchorScreenPx=a.screenPx;}
                  return v;};
                var pending=false;function changed(){if(pending)return;pending=true;requestAnimationFrame(function(){
                  pending=false;ShenReadFlow.changed(JSON.stringify(window.__shenreadFlowMeasure()));});}
                new ResizeObserver(changed).observe(document.body);
                document.addEventListener('load',changed,true);
                if(document.fonts)document.fonts.ready.then(changed);
              }
              var revision=window.__shenreadFlowGeneration;
              (document.fonts?document.fonts.ready:Promise.resolve())
                .then(function(){ShenReadFlow.decoded(revision);});
              return window.__shenreadFlowMeasure();})();
        """.trimIndent()
    }
}
