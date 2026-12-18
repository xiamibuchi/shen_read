@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)
@file:Suppress("MagicNumber", "LongMethod", "TooManyFunctions")

package io.shenread.core.epub

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.WebView
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.*
import org.json.JSONObject
import org.readium.r2.navigator.HyperlinkNavigator
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import org.readium.r2.shared.util.AbsoluteUrl
import kotlin.coroutines.resume
import kotlin.math.roundToInt

/** One public Readium navigator restricted to one resource. The outer list owns the reading place. */
class EpubScrollResourceFragment : Fragment() {
    private val containerId = View.generateViewId()
    internal var navigator: EpubNavigatorFragment? = null
        private set
    internal var ready = false
        private set
    private var session: ReadiumSession? = null
    private var resourceIndex = -1
    private var configuration: List<Any?>? = null
    private var layoutConfiguration: List<Any?>? = null
    private var appliedConfiguration: List<Any?>? = null
    private var appearanceJob: Job? = null
    private var onHeight: (Int) -> Unit = {}
    private var disposed: () -> Unit = {}
    private var viewportHeight = 0
    private var lastHeight = 0
    private var reportedHeight = 0
    private var nativeScroll = false
    private var onScroll: () -> Unit = {}
    private var onLookup: ((String) -> Unit)? = null
    private var onEdit: ((EpubLocation) -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        childFragmentManager.fragmentFactory = EpubNavigatorFragment.createDummyFactory()
        super.onCreate(savedInstanceState)
        childFragmentManager.fragments.forEach { childFragmentManager.beginTransaction().remove(it).commitNow() }
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View =
        EpubScrollFrame(requireContext()).apply {
            id =
                containerId
        }

    internal fun bind(
        session: ReadiumSession,
        index: Int,
        settings: ReaderSettings,
        resources: EpubAppearanceResources,
        width: Int,
        viewportHeight: Int,
        onLookup: ((String) -> Unit)?,
        onEdit: ((EpubLocation) -> Unit)?,
        outerDrag: EpubScrollHandoff,
        onHeight: (Int) -> Unit,
        onScroll: () -> Unit,
        disposed: () -> Unit,
    ) {
        val frame = view as? EpubScrollFrame ?: return
        frame.openHeldImage = session::activateImage
        this.onHeight = onHeight
        this.onScroll = onScroll
        this.disposed = disposed
        this.onLookup = onLookup
        this.onEdit = onEdit
        this.viewportHeight = viewportHeight
        frame.outerDrag = outerDrag
        val content = settings.epubContinuousContentSettings()
        val key = listOf(session, index, content, session.textScale, resources, width, viewportHeight)
        if (configuration == key) return
        configuration = key
        val layoutKey =
            listOf(
                session,
                index,
                content.epubContinuousLayoutSettings(),
                session.textScale,
                resources.font,
                width,
                viewportHeight,
            )
        if (layoutConfiguration != layoutKey) {
            layoutConfiguration = layoutKey
            (view as? EpubScrollFrame)?.userScrolled = false
            ready = false
        }
        session.resources(content, resources)
        session.layoutColumns = 1
        if (this.session === session && resourceIndex == index && navigator != null) {
            navigator?.submitPreferences(session.initialPreferences())
            refresh()
            return
        }
        this.session = session
        resourceIndex = index
        val locator = session.renderOrder[index].toReadium() ?: return
        val link =
            session.publication.readingOrder.firstOrNull { it.href.toString() == locator.href.toString() } ?: return
        val factory = EpubNavigatorFactory(session.publication).createFragmentFactory(
            initialLocator = locator,
            readingOrder = listOf(link),
            initialPreferences = session.initialPreferences(),
            listener = object : EpubNavigatorFragment.Listener {
                override fun shouldFollowInternalLink(
                    link: org.readium.r2.shared.publication.Link,
                    context: HyperlinkNavigator.LinkContext?,
                ): Boolean {
                    if (session.reflowable) {
                        session.activateNote(link, context is HyperlinkNavigator.FootnoteContext)
                    } else {
                        session.publication.locatorFromLink(link)?.toApp()?.let(session::go)
                    }
                    return false
                }
                override fun onExternalLinkActivated(url: AbsoluteUrl) {
                    EpubNoteUrls.linkTarget(url.toString())?.let(session::activateNote)
                }
            },
            paginationListener = object : EpubNavigatorFragment.PaginationListener {
                override fun onPageLoaded() {
                    appliedConfiguration = null
                    refresh()
                }
                override fun onPageChanged(pageIndex: Int, totalPages: Int, locator: Locator) {
                    refresh()
                }
            },
            configuration = EpubNavigatorFragment.Configuration(
                decorationTemplates = annotationTemplates(),
                disablePageTurnsWhileScrolling = true,
                shouldApplyInsetsPadding = false,
                selectionActionModeCallback = if (onLookup != null || onEdit != null) {
                    EpubSelectionActionMode(
                        requireContext(),
                        viewLifecycleOwner.lifecycleScope,
                        { navigator },
                        customMenu = true,
                        onSelectionModeChanged = { session.textSelection.attach(it, navigator) },
                        selectAll = { navigator?.evaluateJavascript("document.execCommand('selectAll');") },
                        onEdit = { value -> this.onEdit?.invoke(session.originalLocation(value)) },
                        onReadAloud = session.onReadAloudSelection?.let {
                            { location -> session.onReadAloudSelection?.invoke(session.originalLocation(location)) }
                        },
                    ) { text -> this.onLookup?.invoke(text) }
                } else {
                    null
                },
            ).apply { registerJavascriptInterface("ShenReadScroll") { HeightEvents() } },
        )
        val target = factory.instantiate(
            requireContext().classLoader,
            EpubNavigatorFragment::class.java.name,
        ) as EpubNavigatorFragment
        navigator = target
        target.addInputListener(object : org.readium.r2.navigator.input.InputListener {
            override fun onTap(event: org.readium.r2.navigator.input.TapEvent): Boolean = frame.onReaderTap(
                event,
                contentWidth = frame.width,
                turn = { if (it) session.forward() else session.backward() },
                showMenu = session.onCenterTap,
            )
        })
        childFragmentManager.beginTransaction().replace(containerId, target).commitNow()
    }

    private fun refresh(geometryChanged: Boolean = false) {
        val owner = session ?: return
        val viewOwner = viewLifecycleOwnerLiveData.value ?: return
        if (view == null || viewOwner.lifecycle.currentState == androidx.lifecycle.Lifecycle.State.DESTROYED) return
        if (!geometryChanged && ready && appliedConfiguration == configuration) return
        clearEpubWebViewPaper(view, owner.nativeBackground)
        val expected = configuration
        appearanceJob?.cancel()
        appearanceJob = viewOwner.lifecycleScope.launch {
            if (owner.reflowable && appliedConfiguration != expected) {
                evaluate(
                    "window.__shenreadScrollBlockLimit=" + viewportHeight + "/devicePixelRatio;" +
                        EpubRichContent.script,
                )
                evaluate(EpubFlowImageLayout.script)
                evaluate(
                    "(function(){var s=document.getElementById('shenread-reader-appearance');" +
                        "if(!s){s=document.createElement('style');s.id='shenread-reader-appearance';" +
                        "document.head.appendChild(s);}" +
                        "var css=" + JSONObject.quote(
                            owner.continuousCss() + SCROLL_CSS + EpubFlowImageLayout.galleryCss(paginated = false),
                        ) + ";" +
                        "if(s.textContent!==css)s.textContent=css;" +
                        "document.documentElement.style.setProperty('--shenread-reader-block-limit'," +
                        viewportHeight +
                        "/devicePixelRatio+'px');" +
                        "if(!window.__shenreadSizeObserver){" +
                        "window.__shenreadSizeObserver=new ResizeObserver(function(){" +
                        "ShenReadScroll.changed();});window.__shenreadSizeObserver.observe(document.body);" +
                        "window.addEventListener('scroll',function(){if(window.__shenreadScrollPending)return;" +
                        "window.__shenreadScrollPending=true;setTimeout(function(){" +
                        "window.__shenreadScrollPending=false;" +
                        "ShenReadScroll.scrolled();},100);},{passive:true});}})();",
                )
                evaluate(owner.themeScript())
            }
            if (expected != configuration) return@launch
            appliedConfiguration = expected
            // Paint changes retain the measured document and its scroll ratio. Real size events
            // and layout changes still measure; ordinary navigation and recoloring do not.
            if (ready && !geometryChanged) return@launch
            updateGeometry(evaluate(if (owner.reflowable) FLOW_SIZE else FIXED_SIZE), expected, owner.reflowable)
        }
    }

    private fun updateGeometry(raw: String?, expected: List<Any?>?, reflowable: Boolean) {
        val geometry = raw?.let { runCatching { JSONObject(it) }.getOrNull() } ?: return
        val width = geometry.optDouble("width")
        val height = geometry.optDouble("height")
        val actualWidth = view?.width ?: return
        if (width <= 0 || height <= 0 || !height.isFinite() || expected != configuration) return
        val pixels = (actualWidth * height / width).coerceIn(1.0, Int.MAX_VALUE.toDouble()).roundToInt()
        // Every reflowable chapter owns one viewport. Short chapters retain their blank footer.
        nativeScroll = reflowable
        (view as? EpubScrollFrame)?.nativeScroll = nativeScroll
        val boundedHeight = if (nativeScroll) viewportHeight.coerceAtLeast(1) else pixels
        val report = !ready || boundedHeight != reportedHeight
        lastHeight = pixels
        reportedHeight = boundedHeight
        ready = true
        if (report) onHeight(boundedHeight)
    }

    private inner class HeightEvents {
        @JavascriptInterface fun changed() {
            view?.post { if (isAdded) refresh(geometryChanged = true) }
        }

        @JavascriptInterface fun scrolled() {
            view?.post {
                if (isAdded && ready && nativeScroll && (view as? EpubScrollFrame)?.userScrolled == true) onScroll()
            }
        }
    }

    internal suspend fun topOf(location: EpubLocation): Int {
        if (session?.reflowable != true) return 0
        val raw = evaluate(EpubScrollLocators.topScript(location))
        val y = raw?.toDoubleOrNull()
        val target = if (y != null && y.isFinite() && y >= 0) {
            y.roundToInt().coerceIn(0, lastHeight)
        } else {
            ((location.progression ?: 0.0) * lastHeight).roundToInt().coerceIn(0, lastHeight)
        }
        if (!nativeScroll) return target
        (view as? EpubScrollFrame)?.userScrolled = false
        view?.let(::scrollWebViews)?.firstOrNull()?.scrollTo(0, target)
        return 0
    }

    internal fun turnWithinResource(forward: Boolean): Boolean {
        val web = view?.let(::scrollWebViews)?.firstOrNull() ?: return false
        if (!nativeScroll || !web.canScrollVertically(if (forward) 1 else -1)) return false
        (view as? EpubScrollFrame)?.userScrolled = true
        val top = viewportHeight * .85f * if (forward) 1 else -1
        // Chromium's smooth scroll uses its own frame clock, independent of Android animator scale.
        web.evaluateJavascript("window.scrollBy({top:" + top + "/devicePixelRatio,behavior:'smooth'});", null)
        return true
    }

    internal fun stopScrolling() {
        if (!nativeScroll) return
        val web = view?.let(::scrollWebViews)?.firstOrNull() ?: return
        web.flingScroll(0, 0)
        web.evaluateJavascript("window.scrollTo({top:scrollY,behavior:'instant'});", null)
    }

    internal suspend fun locationAt(top: Int, base: EpubLocation): EpubLocation {
        val owner = session ?: return base
        val absoluteTop = absoluteTop(top)
        val raw = if (owner.reflowable) evaluate(EpubScrollLocators.locationScript(absoluteTop)) else null
        val anchor = raw?.let { runCatching { JSONObject(it) }.getOrNull() }
        return viewportLocation(absoluteTop, base, anchor)
    }

    internal fun absoluteTop(top: Int): Int =
        top + if (nativeScroll) view?.let(::scrollWebViews)?.firstOrNull()?.scrollY ?: 0 else 0

    internal fun viewportLocation(absoluteTop: Int, base: EpubLocation, anchor: JSONObject? = null): EpubLocation {
        val owner = session ?: return base
        val progression = (absoluteTop.toDouble() / lastHeight.coerceAtLeast(1)).coerceIn(0.0, 1.0)
        return base.copy(
            progression = progression,
            totalProgression = epubContinuousProgress(resourceIndex, owner.renderOrder.size, progression),
            cssSelector = anchor?.optString("selector")?.takeIf { it.isNotEmpty() },
            highlight = anchor?.optString("highlight")?.takeIf { it.isNotEmpty() },
            before = anchor?.optString("before")?.takeIf { it.isNotEmpty() },
            after = anchor?.optString("after")?.takeIf { it.isNotEmpty() },
        )
    }

    private suspend fun evaluate(script: String): String? = suspendCancellableCoroutine { continuation ->
        val web = view?.let(::scrollWebViews)?.firstOrNull { it.width > 0 }
        if (web == null) {
            continuation.resume(null)
        } else {
            web.evaluateJavascript(script) {
                if (continuation.isActive) continuation.resume(it)
            }
        }
    }

    override fun onDestroyView() {
        appearanceJob?.cancel()
        if (session?.navigator === navigator) session?.navigator = null
        disposed()
        (view as? EpubScrollFrame)?.release()
        ready = false
        navigator = null
        session = null
        configuration = null
        layoutConfiguration = null
        appliedConfiguration = null
        onScroll = {}
        super.onDestroyView()
    }
}

private fun scrollWebViews(view: View): Sequence<WebView> = sequence {
    if (view is WebView) yield(view)
    if (view is ViewGroup) for (index in 0 until view.childCount) yieldAll(scrollWebViews(view.getChildAt(index)))
}

private const val SCROLL_CSS = "html,body{height:auto!important;min-height:0!important;max-height:none!important;}"
private const val FLOW_SIZE = "(function(){var b=document.body,r=b.getBoundingClientRect();return {width:innerWidth," +
    "height:Math.max(1,scrollY+r.top+Math.max(r.height,b.scrollHeight)+parseFloat(getComputedStyle(b).marginBottom||0))};})()"
private const val FIXED_SIZE = "(function(){var m=document.querySelector('meta[name=viewport]'),s=m?m.content:''," +
    """w=s.match(/width\s*=\s*([0-9.]+)/),h=s.match(/height\s*=\s*([0-9.]+)/);""" +
    "return {width:w?+w[1]:innerWidth,height:h?+h[1]:innerHeight};})()"
