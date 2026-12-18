@file:OptIn(org.readium.r2.shared.ExperimentalReadiumApi::class)

package io.shenread.core.epub

import android.graphics.Rect
import android.os.Bundle
import android.os.SystemClock
import android.view.ActionMode
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.os.BundleCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.*
import org.json.JSONObject
import org.readium.r2.navigator.epub.EpubNavigatorFactory
import org.readium.r2.navigator.epub.EpubNavigatorFragment
import org.readium.r2.shared.publication.Locator
import kotlin.coroutines.resume
import kotlin.math.abs

/** Probe-only state in the isolated core test APK. No application database or reading settings. */
internal object SingleNavigatorProbe {
    lateinit var session: ReadiumSession
    var settings = ReaderSettings(pageTurnEffect = ReaderPageTurnEffect.SCROLL, textSizeSp = 22f)
    var initial: EpubLocation? = null

    @Volatile var activity: SingleNavigatorProbeActivity? = null
    val switches = mutableListOf<JSONObject>()
    val failures = mutableListOf<String>()
}

/** A full-publication navigator, not a navigator per resource. Never used by production routes. */
class SingleNavigatorProbeActivity : FragmentActivity() {
    internal lateinit var navigator: EpubNavigatorFragment
    internal lateinit var paper: SingleNavigatorEdgeProbe
    private val containerId = View.generateViewId()
    private var displayedHref: String? = null
    private var confirming: Job? = null
    private val limiter = ReaderTurnLimiter()
    private data class Pending(val href: String, val edge: Int, val record: JSONObject, var aligned: Boolean = false)
    private var pending: Pending? = null
    internal var selectionMode: ActionMode? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        supportFragmentManager.fragmentFactory = EpubNavigatorFragment.createDummyFactory()
        super.onCreate(savedInstanceState)
        supportFragmentManager.fragments.forEach { supportFragmentManager.beginTransaction().remove(it).commitNow() }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).hide(WindowInsetsCompat.Type.systemBars())
        val session = SingleNavigatorProbe.session
        session.nativeBackground = true
        session.resources(SingleNavigatorProbe.settings, EpubAppearanceResources())
        session.layoutColumns = 1
        paper = SingleNavigatorEdgeProbe(this).apply {
            id = containerId
            setBackgroundColor(0xfff6f1e7.toInt())
            turn = ::requestResource
        }
        setContentView(paper)
        val initial = savedInstanceState?.let { BundleCompat.getParcelable(it, "probe-location", Locator::class.java) }
            ?: SingleNavigatorProbe.initial?.let(session::renderLocation)?.toReadium()
            ?: session.renderOrder.first().toReadium()
        val factory = EpubNavigatorFactory(session.publication).createFragmentFactory(
            initialLocator = initial,
            initialPreferences = session.initialPreferences(),
            paginationListener = object : EpubNavigatorFragment.PaginationListener {
                override fun onPageLoaded() {
                    session.refreshAppearance()
                    confirm()
                }
                override fun onPageChanged(pageIndex: Int, totalPages: Int, locator: Locator) {
                    val href = locator.href.toString()
                    if (displayedHref != href) {
                        displayedHref = href
                        session.refreshAppearance()
                    }
                    confirm()
                }
            },
            configuration = EpubNavigatorFragment.Configuration(
                disablePageTurnsWhileScrolling = true,
                shouldApplyInsetsPadding = false,
                selectionActionModeCallback = EpubSelectionActionMode(
                    this,
                    lifecycleScope,
                    { navigator },
                    onSelectionModeChanged = { mode ->
                        selectionMode = mode
                        paper.selectionActive = mode != null
                    },
                    onLookup = null,
                ),
            ),
        )
        navigator = factory.instantiate(classLoader, EpubNavigatorFragment::class.java.name) as EpubNavigatorFragment
        pending = pending(requireNotNull(initial).toApp(), "open")
        paper.inFlight = true
        supportFragmentManager.beginTransaction().replace(containerId, navigator).commitNow()
        session.navigator = navigator
        session.initialAppearanceSubmitted()
        SingleNavigatorProbe.activity = this
        confirm()
    }

    private fun pending(location: EpubLocation, label: String): Pending = Pending(
        location.href.substringBefore('#'),
        when {
            location.progression == 1.0 -> 1
            location.progression == 0.0 && location.fragments.isEmpty() && location.highlight == null -> -1
            else -> 0
        },
        JSONObject().put("label", label).put("targetHref", location.href)
            .put("startNanos", SystemClock.elapsedRealtimeNanos()),
    )

    internal fun jump(index: Int, end: Boolean = false, label: String = "jump"): Boolean =
        go(SingleNavigatorProbe.session.renderOrder[index].copy(progression = if (end) 1.0 else 0.0), label)

    internal fun go(location: EpubLocation, label: String): Boolean {
        if (pending != null) return false
        val target = SingleNavigatorProbe.session.renderLocation(location)
        pending = pending(target, label)
        paper.inFlight = true
        val accepted = target.toReadium()?.let { navigator.go(it, animated = false) } == true
        if (!accepted) {
            pending = null
            paper.inFlight = false
        } else {
            confirm()
        }
        return accepted
    }

    internal fun requestResource(forward: Boolean): Boolean {
        if (paper.inFlight) return false
        val order = SingleNavigatorProbe.session.renderOrder
        val href = navigator.currentLocator.value.href.toString().substringBefore('#')
        val current = order.indexOfFirst { it.href.substringBefore('#') == href }
        val next = current + if (forward) 1 else -1
        if (current < 0 || next !in order.indices) return false
        val permit = limiter.acquire() ?: return false
        return jump(next, end = !forward, label = if (forward) "edge-next" else "edge-previous")
            .also { if (!it) permit.cancel() }
    }

    private fun confirm() {
        val expected = pending ?: return
        if (confirming?.isActive == true) return
        confirming = lifecycleScope.launch {
            try {
                withTimeout(15_000) {
                    while (pending === expected) {
                        val web = visibleWeb()
                        val placed =
                            navigator.currentLocator.value.href.toString().substringBefore('#') == expected.href
                        val edge = web != null && when (expected.edge) {
                            -1 -> !web.canScrollVertically(-1)
                            1 -> !web.canScrollVertically(1)
                            else -> true
                        }
                        if (placed && web != null && web.progress == 100 && web.url.orEmpty().endsWith(expected.href) &&
                            script(web, READY) == "true"
                        ) {
                            if (!edge && !expected.aligned) {
                                // A newly loaded chapter may gain height when the global style is
                                // injected after the SDK's initial locator. Re-anchor this actual
                                // destination, never visit a speculative neighboring resource.
                                expected.aligned = true
                                expected.record.put("edgeRealignedAfterStyles", true)
                                script(
                                    web,
                                    if (expected.edge >
                                        0
                                    ) {
                                        "window.scrollTo({top:document.documentElement.scrollHeight,behavior:'instant'});true"
                                    } else {
                                        "window.scrollTo({top:0,behavior:'instant'});true"
                                    },
                                )
                                delay(120)
                                continue
                            }
                            if (!edge) {
                                delay(16)
                                continue
                            }
                            visualFrame(web)
                            if (pending === expected && visibleWeb() === web) {
                                expected.record.put("readyNanos", SystemClock.elapsedRealtimeNanos())
                                    .put(
                                        "readyMs",
                                        (SystemClock.elapsedRealtimeNanos() - expected.record.getLong("startNanos")) /
                                            1e6,
                                    )
                                    .put("scrollY", web.scrollY).put("navigatorId", System.identityHashCode(navigator))
                                    .put("webViewId", System.identityHashCode(web)).put("webViewCount", allWebs().size)
                                SingleNavigatorProbe.switches += expected.record
                                pending = null
                                paper.inFlight = false
                                return@withTimeout
                            }
                        }
                        delay(16)
                    }
                }
            } catch (failure: Exception) {
                if (failure is CancellationException && failure !is TimeoutCancellationException) throw failure
                SingleNavigatorProbe.failures += "${expected.href}: ${failure.message}"
            }
        }
    }

    internal fun allWebs(): List<WebView> {
        fun walk(view: View): List<WebView> = if (view is WebView) {
            listOf(view)
        } else if (view is ViewGroup) {
            (0 until view.childCount).flatMap { walk(view.getChildAt(it)) }
        } else {
            emptyList()
        }
        return walk(paper)
    }
    internal fun visibleWeb(): WebView? = allWebs().filter { it.getGlobalVisibleRect(Rect()) }
        .maxByOrNull {
            val rect = Rect()
            it.getGlobalVisibleRect(rect)
            rect.width().toLong() * rect.height()
        }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putParcelable("probe-location", navigator.currentLocator.value)
        super.onSaveInstanceState(outState)
    }
    override fun onDestroy() {
        confirming?.cancel()
        if (SingleNavigatorProbe.session.navigator === navigator) SingleNavigatorProbe.session.navigator = null
        if (SingleNavigatorProbe.activity === this) SingleNavigatorProbe.activity = null
        super.onDestroy()
    }

    private companion object {
        const val READY =
            "document.readyState==='complete' && !!document.getElementById('shenread-reader-appearance') && " +
                "(!document.fonts || document.fonts.status==='loaded') && " +
                "Array.from(document.images).every(i=>i.complete) && " +
                "getComputedStyle(document.documentElement).getPropertyValue('--USER__view').trim()==='readium-scroll-on'"
    }
}

/** A release-to-cross edge adapter, not a seamless multi-chapter fling or a new production engine. */
internal class SingleNavigatorEdgeProbe(context: android.content.Context) : FrameLayout(context) {
    // Optional research-only input owner; the production reader never sees this hook.
    var researchTouch: ((MotionEvent) -> Boolean)? = null
    var enabledAdapter = true
    var inFlight = false
    var selectionActive = false
    var turn: (Boolean) -> Boolean = { false }
    private var tracking = false
    private var protected = false
    private var held = false
    private var direction = 0
    private var distance = 0f
    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private val slop = ViewConfiguration.get(context).scaledTouchSlop

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (researchTouch?.invoke(event) == true) return true
        if (inFlight) {
            tracking = false
            return true
        }
        if (!enabledAdapter) return super.dispatchTouchEvent(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                tracking = true
                protected = selectionActive
                held = false
                distance = 0f
                startX = event.x
                startY = event.y
                lastY = event.y
            }

            MotionEvent.ACTION_POINTER_DOWN -> {
                protected = true
                distance = 0f
            }

            MotionEvent.ACTION_MOVE -> if (tracking && !protected && event.pointerCount == 1) {
                val delta = lastY - event.y
                val vertical = abs(event.y - startY) > abs(event.x - startX) && abs(event.y - startY) > slop
                if (!vertical &&
                    event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
                ) {
                    protected = true
                }
                if (vertical) {
                    val dir = if (delta > 0) 1 else -1
                    val web = SingleNavigatorProbe.activity?.visibleWeb()
                    if (!held && web?.canScrollVertically(dir) == false) {
                        held = true
                        direction = dir
                        MotionEvent.obtain(event).also {
                            it.action = MotionEvent.ACTION_CANCEL
                            super.dispatchTouchEvent(it)
                            it.recycle()
                        }
                    }
                    if (held) distance = (distance + delta * direction).coerceAtLeast(0f)
                }
                lastY = event.y
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val owned = held
                val commit = tracking && held && !protected && event.actionMasked == MotionEvent.ACTION_UP &&
                    distance >= 64 * resources.displayMetrics.density
                tracking = false
                held = false
                if (commit) turn(direction > 0)
                if (owned) return true
            }
        }
        return held || super.dispatchTouchEvent(event)
    }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        if (!hasWindowFocus) {
            tracking = false
            held = false
            protected = true
        }
        super.onWindowFocusChanged(hasWindowFocus)
    }
}

internal suspend fun script(web: WebView, value: String): String = suspendCancellableCoroutine { continuation ->
    web.evaluateJavascript(value) { if (continuation.isActive) continuation.resume(it) }
}

internal suspend fun visualFrame(web: WebView) {
    suspendCancellableCoroutine<Unit> { continuation ->
        web.postVisualStateCallback(
            1L,
            object : WebView.VisualStateCallback() {
                override fun onComplete(requestId: Long) {
                    if (continuation.isActive) continuation.resume(Unit)
                }
            },
        )
        web.postInvalidateOnAnimation()
    }
    if (web.isHardwareAccelerated && web.isAttachedToWindow) {
        suspendCancellableCoroutine<Unit> { continuation ->
            web.viewTreeObserver.registerFrameCommitCallback { if (continuation.isActive) continuation.resume(Unit) }
            web.postInvalidateOnAnimation()
        }
    }
}
