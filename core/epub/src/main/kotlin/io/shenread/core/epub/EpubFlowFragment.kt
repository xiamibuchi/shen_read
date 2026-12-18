@file:Suppress("MagicNumber", "LongMethod", "TooManyFunctions")

package io.shenread.core.epub

import android.os.Bundle
import android.view.ActionMode
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.widget.FrameLayout
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.shenread.core.common.animation.ReaderRetryBackoff
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderSettings
import kotlinx.coroutines.*
import org.json.JSONObject
import kotlin.math.abs

private const val SCROLL_PROGRESS_INTERVAL_MS = 160L
internal const val EPUB_CHAPTER_TIMEOUT_MS = 20_000L

/** App-owned chapter list; owns motion, resource lifetime, navigation and original-book positions. */
class EpubFlowFragment : Fragment() {
    internal var session: ReadiumSession? = null
        private set
    internal lateinit var list: EpubFlowRecycler
        private set
    internal lateinit var layout: LinearLayoutManager
        private set
    internal val chapters = mutableMapOf<Int, EpubFlowChapterFragment>()
    internal val heights = mutableMapOf<Int, Int>()
    internal val visuals = mutableSetOf<Int>()
    internal val viewportHeight get() = if (::list.isInitialized) list.height.coerceAtLeast(1) else 1
    internal var failure: String? = null
        private set
    internal fun nativeReadingLocation(): EpubLocation? = pending?.location ?: navigation?.location
    private var adapter: Chapters? = null
    private var navigation: EpubScrollNavigation? = null
    private var publish: (EpubLocation) -> Unit = {}
    private var lookupAction: ((String) -> Unit)? = null
    private var editAction: ((EpubLocation) -> Unit)? = null
    private var readyAction: (Boolean) -> Unit = {}
    private var errorAction: (String, () -> Unit) -> Unit = { _, _ -> }
    private var settings = ReaderSettings()
    private var resources = EpubAppearanceResources()
    private var layoutKey: List<Any?>? = null
    private var appearanceKey: List<Any?>? = null
    private var width = 0
    private var height = 0
    private var epoch = 0L
    private var motion = 0L
    private var dirtyPosition = false
    private var serial = 0L
    private var pending: Pending? = null
    private var stable: Anchor? = null
    private var restoreJob: Job? = null
    private var jumpTimeout: Job? = null
    private var retryJob: Job? = null
    private val jumpBackoff = ReaderRetryBackoff()
    private var failedJump: Pending? = null
    private var hasRendered = false
    private var returnViewport: Viewport? = null
    private val resourceFailures = mutableMapOf<Int, ResourceFailure>()
    private var publishJob: Job? = null
    private var publishedViewport: Pair<Int, Int>? = null
    private var configJob: Job? = null
    private var budgetPosted = false
    private var paused = true
    private var blocked = false
    private var selected: EpubFlowChapterFragment? = null
    private var selectionBack: OnBackPressedCallback? = null
    private var notice: TextView? = null
    private var chapterNotice: TextView? = null
    private var globalLayoutObserver: ViewTreeObserver? = null
    private val globalLayoutListener = ViewTreeObserver.OnGlobalLayoutListener {
        syncWindows()
        scheduleBudget()
        tryRestore()
    }
    private val layoutAttachListener = object : View.OnAttachStateChangeListener {
        override fun onViewAttachedToWindow(view: View) {
            clearGlobalLayoutObserver()
            globalLayoutObserver = view.viewTreeObserver.also { it.addOnGlobalLayoutListener(globalLayoutListener) }
        }
        override fun onViewDetachedFromWindow(view: View) {
            clearGlobalLayoutObserver()
        }
    }
    private data class Anchor(val index: Int, val value: JSONObject)
    private data class Viewport(val index: Int, val top: Int)
    private class ResourceFailure(val message: String, val backoff: ReaderRetryBackoff = ReaderRetryBackoff()) {
        var work: Job? = null
        var loading = false
    }
    private data class Pending(
        val serial: Long,
        val index: Int,
        val location: EpubLocation,
        val anchor: Anchor? = null,
        val highlight: Boolean = false,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Saved fragments cannot reopen an already-closed Publication/server. Rebind from our Locator.
        childFragmentManager.fragments.forEach { childFragmentManager.beginTransaction().remove(it).commitNow() }
    }
    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        epoch++
        val root = FrameLayout(requireContext())
        list = EpubFlowRecycler(requireContext()).apply {
            itemAnimator = null
            preserveFocusAfterLayout = false
            setItemViewCacheSize(0)
            overScrollMode = View.OVER_SCROLL_NEVER
            protected = { selected != null || blocked || pending != null }
            touched = { if (pending == null && selected == null) clearAnchor() }
            draggedForward = {
                nextUnreadyResource()?.let { retryResource(it, waitForBackoff = false) }
                if (!list.canScrollVertically(1)) scheduleBudget()
            }
        }
        layout = object : LinearLayoutManager(requireContext()) {
            override fun onLayoutChildren(recycler: RecyclerView.Recycler, state: RecyclerView.State) {
                // A detached Chromium focus can otherwise become LinearLayoutManager's next
                // anchor and undo a completed jump on the following measurement pass.
                if (pending != null && selected == null) list.clearFocus()
                super.onLayoutChildren(recycler, state)
            }
            override fun onRequestChildFocus(
                parent: RecyclerView,
                state: RecyclerView.State,
                child: View,
                focused: View?,
            ): Boolean = true
            override fun calculateExtraLayoutSpace(state: RecyclerView.State, extraLayoutSpace: IntArray) {
                extraLayoutSpace[0] = list.height
                extraLayoutSpace[1] = list.height
            }
        }
        list.layoutManager = layout
        list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                motion++
                if (pending == null && list.scrollState != RecyclerView.SCROLL_STATE_IDLE) dirtyPosition = true
                syncWindows()
                scheduleBudget()
                schedulePublish()
            }
            override fun onScrollStateChanged(recyclerView: RecyclerView, state: Int) {
                if (state == RecyclerView.SCROLL_STATE_DRAGGING) clearAnchor()
                if (state == RecyclerView.SCROLL_STATE_IDLE) schedulePublish(immediate = true)
            }
        })
        list.addOnLayoutChangeListener { _, l, t, r, b, _, _, _, _ ->
            if (r - l != width || b - t != height) resized(r - l, b - t)
            syncWindows()
            scheduleBudget()
            tryRestore()
        }
        // Register after attach: the observer belongs to the Activity's view tree. Detaching
        // creates a different observer, so keep the exact registered instance for removal.
        list.addOnAttachStateChangeListener(layoutAttachListener)
        root.addView(list, FrameLayout.LayoutParams(-1, -1))
        notice = TextView(requireContext()).apply {
            text = "正在加载…"
            gravity = android.view.Gravity.CENTER
            setOnClickListener { retry() }
        }.also { root.addView(it, FrameLayout.LayoutParams(-1, -1)) }
        chapterNotice = TextView(requireContext()).apply {
            val padding = (12 * resources.displayMetrics.density).toInt()
            setPadding(padding, padding, padding, padding)
            setOnClickListener { nextUnreadyResource()?.let { retryResource(it, waitForBackoff = true) } }
            visibility = View.GONE
        }.also {
            root.addView(
                it,
                FrameLayout.LayoutParams(
                    -2,
                    -2,
                    android.view.Gravity.BOTTOM or android.view.Gravity.CENTER_HORIZONTAL,
                ),
            )
        }
        return root
    }

    internal fun bind(
        session: ReadiumSession,
        initial: EpubLocation?,
        settings: ReaderSettings,
        resources: EpubAppearanceResources,
        onLocation: (EpubLocation) -> Unit,
        onLookup: ((String) -> Unit)?,
        onEdit: ((EpubLocation) -> Unit)?,
        blocked: Boolean,
        onReady: (Boolean) -> Unit = {},
        onError: (String, () -> Unit) -> Unit = { _, _ -> },
    ) {
        if (view == null) return
        publish = onLocation
        lookupAction = onLookup
        editAction = onEdit
        readyAction = onReady
        errorAction = onError
        if (this.blocked != blocked) {
            this.blocked = blocked
            if (blocked) stop() else schedulePublish()
        }
        this.settings = settings.epubContinuousContentSettings()
        this.resources = resources
        if (this.session == null) {
            this.session = session
            session.resources(this.settings, resources)
            session.layoutColumns = 1
            val start = initial ?: session.metadata.readingOrder.first()
            navigation = EpubScrollNavigation(start) { target ->
                session.metadata.readingOrder.any { it.href.substringBefore('#') == target.href.substringBefore('#') }
            }.also { nav ->
                nav.navigate = { request -> navigate(request.location, highlight = request.highlight) }
                nav.scroll = ::turn
                nav.stop = ::stop
                nav.snapshot = { snapshot() }
                nav.capture = ::captureReadingLocation
                session.continuous = nav
            }
            adapter = Chapters().also { list.adapter = it }
            navigate(start)
        }
        check(this.session === session)
        configure()
    }

    private fun resized(width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        this.width = width
        this.height = height
        configure()
    }
    private fun configure() {
        val session = session ?: return
        if (session.isClosed) return
        if (width <= 0 || height <= 0) return
        val key = listOf(settings, resources, session.textScale, width, height)
        if (appearanceKey == key) return
        appearanceKey = key
        val nextLayout =
            listOf(settings.epubContinuousLayoutSettings(), resources.font, session.textScale, width, height)
        val changed = layoutKey != null && layoutKey != nextLayout
        if (layoutKey != nextLayout) layoutKey = nextLayout
        val ticket = epoch
        configJob?.cancel()
        configJob = viewLifecycleOwner.lifecycleScope.launch {
            val before = if (changed && pending == null) stable ?: captureAnchor() else null
            if (ticket != epoch || appearanceKey != key) return@launch
            session.resources(settings, resources)
            session.layoutColumns = 1
            if (changed) {
                stop()
                heights.clear()
                visuals.clear()
                val target = pending?.location ?: navigation!!.location
                navigate(target, before ?: pending?.anchor, pending?.highlight == true, reconfiguring = true)
                adapter?.resizeRows()
            }
            chapters.values.toList().forEach { it.applyAppearance(preferencesChanged = true) }
            syncWindows()
            scheduleBudget()
        }
    }

    internal fun heightOf(index: Int) = heights[index] ?: viewportHeight
    internal val canEdit get() = editAction != null
    internal val canLookup get() = lookupAction != null
    internal val layoutSignature get() = layoutKey
    internal fun owns(chapter: EpubFlowChapterFragment) =
        view != null && session?.isClosed == false && chapters[chapter.index] === chapter
    internal fun lookup(text: String) {
        val action = lookupAction
        if (action == null) {
            traceSelection("lookup-callback-unavailable")
        } else {
            traceSelection("lookup-callback-dispatched")
            action(text)
            traceSelection("lookup-callback-returned")
        }
    }
    internal fun edit(location: EpubLocation) {
        editAction?.invoke(location)
    }

    private fun navigate(
        location: EpubLocation,
        anchor: Anchor? = null,
        highlight: Boolean = false,
        retrying: Boolean = false,
        reconfiguring: Boolean = false,
    ) {
        val session = session ?: return
        val rendered = session.renderLocation(location)
        val index = session.renderOrder.indexOfFirst {
            it.href.substringBefore('#') ==
                rendered.href.substringBefore('#')
        }
        if (index < 0) return
        if (!retrying && !reconfiguring && anchor == null) {
            if (pending?.let { it.location == location && it.highlight == highlight } == true) return
            if (failedJump?.let { it.location == location && it.highlight == highlight } == true) {
                retry()
                return
            }
        }
        retryJob?.cancel()
        if (!retrying && !reconfiguring) jumpBackoff.reset()
        if (pending == null && hasRendered) {
            val at = layout.findFirstVisibleItemPosition()
            returnViewport = layout.findViewByPosition(at)?.let { Viewport(at, it.top) }
        }
        selected?.selection?.finish()
        stop()
        clearAnchor()
        resourceFailures.remove(index)?.work?.cancel()
        failedJump = null
        failure = null
        val request = Pending(++serial, index, location, anchor, highlight)
        pending = request
        dirtyPosition = false
        readyAction(false)
        notice?.apply {
            text = "正在加载…"
            visibility = if (hasRendered) View.GONE else View.VISIBLE
        }
        chapterNotice?.visibility = View.GONE
        layout.scrollToPositionWithOffset(index, 0)
        armJumpTimeout(request)
        scheduleBudget()
        tryRestore()
    }

    private fun armJumpTimeout(request: Pending) {
        jumpTimeout?.cancel()
        if (paused) return
        jumpTimeout = viewLifecycleOwner.lifecycleScope.launch {
            delay(EPUB_CHAPTER_TIMEOUT_MS)
            if (pending === request) failJump(request, "章节加载超时")
        }
    }

    private fun tryRestore() {
        val request = pending ?: return
        if (paused || !canTransact() || restoreJob?.isActive == true || configJob?.isActive == true) return
        val chapter = chapters[request.index]?.takeIf { it.ready && request.index in visuals } ?: return
        val row = layout.findViewByPosition(request.index) ?: return
        if (row.width <= 0) return
        val ticket = epoch
        restoreJob = viewLifecycleOwner.lifecycleScope.launch { restorePosition(request, chapter, ticket) }
    }

    // The renderer and layout can fail independently while restoring an anchor.
    @Suppress("TooGenericExceptionCaught")
    private suspend fun restorePosition(request: Pending, chapter: EpubFlowChapterFragment, ticket: Long) {
        fun isCurrent() = ticket == epoch && pending === request && owns(chapter) && !paused
        try {
            val raw = request.anchor?.takeIf { it.index == request.index }?.let { chapter.restore(it.value) }
            val top = if (raw != null) {
                (
                    request.anchor.value.getDouble(
                        "screenPx",
                    ) - raw.getDouble("docY") * raw.getDouble("scale")
                    ).toInt()
            } else {
                -chapter.topOf(session!!.renderLocation(request.location))
            }
            if (!isCurrent()) return
            layout.scrollToPositionWithOffset(request.index, top)
            awaitLayout()
            if (!isCurrent()) return
            syncWindows()
            withFrame()
            check(chapter.awaitWindowProjection()) { "阅读位置尚未就绪" }
            if (!isCurrent()) return
            completeRestore(request, chapter, restoredAnchor = raw != null)
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (ticket == epoch && pending === request) chapterFailed(chapter, error)
        }
    }

    private suspend fun completeRestore(request: Pending, chapter: EpubFlowChapterFragment, restoredAnchor: Boolean) {
        syncWindows()
        session!!.navigator = chapter.navigator
        val rendered = session!!.renderLocation(request.location)
        val location = request.location.copy(
            totalProgression = epubContinuousProgress(
                request.index,
                session!!.renderOrder.size,
                rendered.progression,
            ),
        )
        navigation!!.location = location
        publishedViewport = visiblePosition()
        if (request.highlight) session!!.highlightContinuous(request.location)
        jumpTimeout?.cancel()
        pending = null
        returnViewport = null
        hasRendered = true
        jumpBackoff.reset()
        notice?.visibility = View.GONE
        readyAction(true)
        publish(location)
        scheduleBudget()
        if (restoredAnchor) stable = request.anchor else captureAnchor()
    }

    private suspend fun withFrame() = suspendCancellableCoroutine<Unit> { continuation ->
        list.postOnAnimation { if (continuation.isActive) continuation.resumeWith(Result.success(Unit)) }
    }
    private suspend fun awaitLayout() = suspendCancellableCoroutine<Unit> { continuation ->
        val target = list
        val listener = object : View.OnLayoutChangeListener {
            override fun onLayoutChange(
                v: View,
                l: Int,
                t: Int,
                r: Int,
                b: Int,
                oldL: Int,
                oldT: Int,
                oldR: Int,
                oldB: Int,
            ) {
                target.removeOnLayoutChangeListener(this)
                if (continuation.isActive) continuation.resumeWith(Result.success(Unit))
            }
        }
        target.addOnLayoutChangeListener(listener)
        continuation.invokeOnCancellation { target.post { target.removeOnLayoutChangeListener(listener) } }
        target.requestLayout()
    }
    internal fun measured(chapter: EpubFlowChapterFragment, pixels: Int, geometry: JSONObject) {
        if (!owns(chapter)) return
        val row = layout.findViewByPosition(chapter.index) ?: return
        val first = layout.findFirstVisibleItemPosition()
        val offset = layout.findViewByPosition(first)?.top ?: 0
        val changed = heights[chapter.index]?.let { abs(it - pixels) > 2 } ?: true
        heights[chapter.index] = pixels
        if (changed) {
            row.layoutParams = row.layoutParams.apply { height = pixels }
            if (pending == null && stable?.index == chapter.index && geometry.has("anchorDocY") &&
                list.scrollState == RecyclerView.SCROLL_STATE_IDLE
            ) {
                val anchored = (
                    geometry.getDouble("anchorScreenPx") -
                        geometry.getDouble("anchorDocY") * geometry.getDouble("scale")
                    ).toInt()
                layout.scrollToPositionWithOffset(chapter.index, anchored)
            } else if (pending == null && first >= 0 &&
                chapter.index <= first
            ) {
                layout.scrollToPositionWithOffset(first, offset)
            }
        }
        scheduleBudget()
        tryRestore()
        list.post { syncWindows() }
    }
    internal fun visuallyReady(chapter: EpubFlowChapterFragment) {
        if (!owns(chapter)) return
        visuals += chapter.index
        resourceFailures.remove(chapter.index)?.work?.cancel()
        updateChapterNotice()
        tryRestore()
    }
    internal fun chapterFailed(chapter: EpubFlowChapterFragment, error: Exception) {
        if (!owns(chapter)) return
        visuals.remove(chapter.index)
        val message = error.message ?: "章节加载失败"
        val request = pending
        if (request?.index == chapter.index) {
            failJump(request, message)
        } else {
            val existing = resourceFailures[chapter.index]
            if (existing != null && !existing.loading) return
            val backoff = existing?.backoff ?: ReaderRetryBackoff()
            backoff.failed()
            resourceFailures[chapter.index] = ResourceFailure(message, backoff)
            updateChapterNotice()
        }
    }

    private fun failJump(request: Pending, message: String) {
        jumpTimeout?.cancel()
        stop()
        pending = null
        failedJump = request
        jumpBackoff.failed()
        failure = message
        returnViewport?.let { layout.scrollToPositionWithOffset(it.index, it.top) }
        returnViewport = null
        notice?.apply {
            text = "$message，点击重试"
            visibility = if (hasRendered) View.GONE else View.VISIBLE
        }
        scheduleBudget()
        errorAction(message, ::retry)
    }
    private fun retry() {
        val request = failedJump ?: return
        if (!canTransact() || retryJob?.isActive == true) return
        retryJob = viewLifecycleOwner.lifecycleScope.launch {
            delay(jumpBackoff.remainingMillis())
            if (failedJump !== request || !canTransact() || paused) return@launch
            retryJob = null
            adapter?.reload(request.index)
            navigate(request.location, request.anchor, request.highlight, retrying = true)
        }
    }

    private fun nextUnreadyResource(): Int? {
        if (pending != null || blocked || selected != null || !hasRendered) return null
        val first = layout.findFirstVisibleItemPosition().coerceAtLeast(0)
        val last = layout.findLastVisibleItemPosition()
        return (first..last).firstOrNull { it in resourceFailures }
            ?: (last + 1).takeIf { !list.canScrollVertically(1) && it in resourceFailures }
    }

    private fun updateChapterNotice() {
        val label = chapterNotice ?: return
        val failed = nextUnreadyResource()?.let(resourceFailures::get)
        val last = layout.findLastVisibleItemPosition()
        val waiting = pending == null && hasRendered && last >= 0 && last !in visuals
        label.visibility = if (failed != null || waiting) View.VISIBLE else View.GONE
        label.text = if (failed != null && !failed.loading && failed.work?.isActive != true) {
            "${failed.message} · 重试"
        } else {
            "正在加载章节…"
        }
        label.isClickable = failed != null && !failed.loading && failed.work?.isActive != true
    }

    private fun retryResource(index: Int, waitForBackoff: Boolean) {
        val failed = resourceFailures[index] ?: return
        if (failed.loading || failed.work?.isActive == true || !canTransact()) return
        val wait = failed.backoff.remainingMillis()
        if (wait > 0 && !waitForBackoff) return
        failed.work = viewLifecycleOwner.lifecycleScope.launch(start = CoroutineStart.LAZY) {
            delay(wait)
            yield()
            if (nextUnreadyResource() == index && canTransact() && !paused) {
                failed.loading = true
                adapter?.reload(index)
            } else {
                failed.loading = false
            }
            failed.work = null
            updateChapterNotice()
        }
        failed.work?.start()
        updateChapterNotice()
    }

    private fun clearAnchor() {
        stable?.let { chapters[it.index]?.clearAnchor() }
        stable = null
    }
    private suspend fun captureAnchor(): Anchor? {
        val at = layout.findFirstVisibleItemPosition()
        val chapter = chapters[at]?.takeIf { it.ready } ?: return null
        val row = layout.findViewByPosition(at) ?: return null
        val ticket = epoch
        val scroll = motion
        val value = chapter.capture(row.top + (chapter.view?.translationY ?: 0f).toInt()) ?: return null
        if (ticket != epoch || scroll != motion || !owns(chapter)) return null
        return Anchor(at, value).also { stable = it }
    }
    private fun schedulePublish(immediate: Boolean = false) {
        if (!dirtyPosition || !canPublishPosition()) return
        if (!immediate && publishJob?.isActive == true) return
        if (immediate) publishJob?.cancel()
        val ticket = epoch
        publishJob = viewLifecycleOwner.lifecycleScope.launch {
            if (!immediate) delay(SCROLL_PROGRESS_INTERVAL_MS)
            publishPosition(ticket)
        }
    }

    private fun canPublishPosition() = !paused && pending == null && !blocked && selected == null && view != null

    private suspend fun publishPosition(ticket: Long) {
        if (ticket != epoch || !canPublishPosition()) return
        val settled = list.scrollState == RecyclerView.SCROLL_STATE_IDLE
        val scroll = motion
        val position = snapshot(precise = settled) ?: return
        if (ticket != epoch || !canPublishPosition()) return
        publish(position)
        if (!settled || !isStillSettled(scroll)) return
        captureAnchor()
        if (ticket == epoch && isStillSettled(scroll)) dirtyPosition = false
    }

    private fun isStillSettled(scroll: Long) = scroll == motion && list.scrollState == RecyclerView.SCROLL_STATE_IDLE

    private fun visiblePosition(): Pair<Int, Int>? {
        val index = layout.findFirstVisibleItemPosition()
        val row = layout.findViewByPosition(index) ?: return null
        return index to (-row.top).coerceAtLeast(0)
    }

    private fun captureReadingLocation(): EpubLocation? {
        if (pending != null || blocked || selected != null || view == null || !dirtyPosition) return null
        val viewport = visiblePosition() ?: return null
        val nav = navigation ?: return null
        if (viewport == publishedViewport) return nav.location
        val (index, top) = viewport
        val chapter = chapters[index]?.takeIf { it.ready } ?: return null
        val location = chapter.viewportLocation(top) ?: return null
        nav.location = location
        publishedViewport = viewport
        return location
    }

    private suspend fun snapshot(precise: Boolean = true): EpubLocation? {
        if (pending != null || view == null) return navigation?.location
        val at = layout.findFirstVisibleItemPosition()
        val chapter = chapters[at]?.takeIf { it.ready } ?: return navigation?.location
        val rowTop = layout.findViewByPosition(at)?.top ?: 0
        val selectionOffset = if (chapter.selection != null) {
            (chapter.web()?.scrollY ?: 0) - (chapter.view?.translationY ?: 0f).toInt()
        } else {
            0
        }
        val top = -rowTop + selectionOffset
        val ticket = epoch
        val moved = motion
        val result = chapter.locationAt(top.coerceAtLeast(0), precise) ?: return navigation?.location
        if (ticket != epoch || !owns(chapter) || moved != motion || pending != null) return null
        session?.navigator = chapter.navigator
        navigation?.location = result
        if (selectionOffset == 0) publishedViewport = at to top.coerceAtLeast(0)
        return result
    }

    internal fun selectionChanged(chapter: EpubFlowChapterFragment, mode: ActionMode?) {
        if (!owns(chapter)) return
        selectionBack?.remove()
        selectionBack = null
        if (mode != null) {
            stop()
            selected = chapter
            session?.navigator = chapter.navigator
            selectionBack = object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = mode.finish()
            }.also { requireActivity().onBackPressedDispatcher.addCallback(viewLifecycleOwner, it) }
        } else if (selected === chapter) {
            selected = null
            dirtyPosition = true
            val row = layout.findViewByPosition(chapter.index)
            val web = chapter.web()
            if (row != null && web != null) {
                layout.scrollToPositionWithOffset(
                    chapter.index,
                    row.top + (chapter.view?.translationY ?: 0f).toInt() - web.scrollY,
                )
            }
            list.post {
                syncWindows()
                scheduleBudget()
                schedulePublish(immediate = true)
            }
        }
    }
    private fun turn(forward: Boolean) {
        if (pending != null || paused || blocked || selected != null) return
        clearAnchor()
        list.smoothScrollBy(0, (viewportHeight * .85f * if (forward) 1 else -1).toInt(), null, 180)
    }
    private fun stop() {
        if (::list.isInitialized) list.stopScroll()
        publishJob?.cancel()
        restoreJob?.cancel()
        restoreJob = null
    }
    private fun syncWindows() {
        chapters.values.toList().forEach { it.syncWindow() }
        updateChapterNotice()
    }
    private fun clearGlobalLayoutObserver() {
        globalLayoutObserver?.takeIf { it.isAlive }?.removeOnGlobalLayoutListener(globalLayoutListener)
        globalLayoutObserver = null
    }
    private fun canTransact() =
        isAdded && view != null && session?.isClosed == false && !childFragmentManager.isStateSaved &&
            !childFragmentManager.isDestroyed &&
            viewLifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
    private fun scheduleBudget() {
        if (budgetPosted || view == null) return
        budgetPosted = true
        val ticket = epoch
        list.post {
            budgetPosted = false
            if (ticket == epoch && !paused && canTransact()) adapter?.reconcile()
        }
    }
    override fun onResume() {
        super.onResume()
        paused = false
        pending?.let(::armJumpTimeout)
        scheduleBudget()
        tryRestore()
        list.post {
            syncWindows()
            schedulePublish(immediate = true)
        }
    }
    override fun onPause() {
        selected?.selection?.finish()
        stop()
        jumpTimeout?.cancel()
        // Keep the bounded visible renderers while stopped. No transactions after state is saved.
        paused = true
        super.onPause()
    }
    override fun onDestroyView() {
        paused = true
        epoch++
        clearGlobalLayoutObserver()
        list.removeOnAttachStateChangeListener(layoutAttachListener)
        stop()
        jumpTimeout?.cancel()
        retryJob?.cancel()
        resourceFailures.values.forEach { it.work?.cancel() }
        resourceFailures.clear()
        configJob?.cancel()
        selectionBack?.remove()
        selectionBack = null
        navigation?.let {
            it.navigate = null
            it.scroll = null
            it.stop = null
            it.snapshot = null
            it.capture = null
            if (session?.continuous === it) session?.continuous = null
        }
        if (chapters.values.any { it.navigator === session?.navigator }) session?.navigator = null
        list.adapter = null
        chapters.clear()
        heights.clear()
        visuals.clear()
        adapter = null
        navigation = null
        session = null
        notice = null
        chapterNotice = null
        pending = null
        failedJump = null
        hasRendered = false
        returnViewport = null
        selected = null
        stable = null
        width = 0
        height = 0
        appearanceKey = null
        layoutKey = null
        budgetPosted = false
        publish = {}
        lookupAction = null
        editAction = null
        readyAction = {}
        errorAction = { _, _ -> }
        super.onDestroyView()
    }

    private inner class Chapters : RecyclerView.Adapter<Chapters.Holder>() {
        private val tracked = mutableSetOf<Holder>()
        init {
            setHasStableIds(true)
        }
        override fun getItemCount() = session?.renderOrder?.size ?: 0
        override fun getItemId(position: Int) = position.toLong()
        override fun getItemViewType(position: Int) = position
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            list.recycledViewPool.setMaxRecycledViews(viewType, 0)
            return Holder(
                FrameLayout(requireContext()).apply {
                    id = View.generateViewId()
                    layoutParams = RecyclerView.LayoutParams(-1, viewportHeight)
                },
            ).also { tracked += it }
        }
        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.recycled = false
            tracked += holder
            holder.index = position
            holder.frame.tag = "epub-scroll-resource-$position"
            holder.frame.layoutParams.height = heightOf(position)
        }
        override fun onViewAttachedToWindow(holder: Holder) {
            holder.recycled = false
            tracked += holder
            scheduleBudget()
        }
        override fun onViewDetachedFromWindow(holder: Holder) {
            holder.frame.clearFocus()
            scheduleBudget()
        }
        override fun onViewRecycled(holder: Holder) {
            holder.recycled = true
            scheduleBudget()
        }
        fun resizeRows() {
            tracked.forEach {
                it.frame.layoutParams =
                    it.frame.layoutParams.apply { height = heightOf(it.index) }
            }
        }
        fun reconcile() {
            if (!canTransact() || list.isComputingLayout) {
                scheduleBudget()
                return
            }
            val holders = (0 until list.childCount).map { list.getChildViewHolder(list.getChildAt(it)) as Holder }
                .filter { !it.recycled && it.index in 0 until itemCount }
            val visible = holders.filter { it.frame.bottom > 0 && it.frame.top < list.height }
            val selectedHolder = holders.firstOrNull { it.fragment === selected && selected != null }
            val desired = (
                visible + listOfNotNull(selectedHolder) + holders.filter { it !in visible }
                    .sortedBy { minOf(abs(it.frame.bottom), abs(it.frame.top - list.height)) }
                )
                .distinct().take(
                    maxOf(
                        3,
                        visible.size + if (selectedHolder != null && selectedHolder !in visible) 1 else 0,
                    ),
                ).toSet()
            tracked.filter { it !in desired && it.fragment?.selection == null }.toList().forEach(::release)
            tracked.removeAll { it.recycled && it.fragment == null }
            desired.forEach { holder ->
                if (resourceFailures[holder.index]?.loading != false) {
                    create(holder)
                }
            }
            resourceFailures.keys.retainAll(holders.mapTo(mutableSetOf()) { it.index })
        }
        private fun create(holder: Holder) {
            if (!holder.frame.isAttachedToWindow || holder.recycled || holder.fragment != null || !canTransact()) return
            val fragment = EpubFlowChapterFragment().apply {
                arguments =
                    Bundle().apply { putInt("index", holder.index) }
            }
            holder.fragment = fragment
            chapters[holder.index] = fragment
            childFragmentManager.beginTransaction().add(holder.frame.id, fragment).commitNow()
        }
        private fun release(holder: Holder) {
            val fragment = holder.fragment ?: return
            if (!canTransact()) return
            holder.fragment = null
            if (chapters[holder.index] === fragment) {
                chapters.remove(holder.index)
                visuals.remove(holder.index)
            }
            if (session?.navigator === fragment.navigator) session?.navigator = null
            childFragmentManager.beginTransaction().remove(fragment).commitNow()
        }
        fun reload(index: Int) {
            tracked.filter { it.index == index }.forEach(::release)
            scheduleBudget()
        }
        inner class Holder(val frame: FrameLayout) : RecyclerView.ViewHolder(frame) {
            var index = -1
            var fragment: EpubFlowChapterFragment? = null
            var recycled = false
        }
    }
}
