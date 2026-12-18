@file:Suppress("MagicNumber", "TooManyFunctions")

package io.shenread.core.epub

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.webkit.WebView
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.shenread.core.common.animation.ReaderFrameAnimator
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.book.EpubLocation
import io.shenread.core.model.settings.ReaderPageTurnEffect
import io.shenread.core.model.settings.ReaderSettings
import io.shenread.core.model.settings.resolvedBackground
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.*
import io.shenread.core.common.performance.ReaderPerformanceTrace as Perf

/** One old viewport above a live Readium target. Only actual turns change the reading location. */
internal class EpubPageTurnHost(context: Context, private val turnLimiter: ReaderTurnLimiter = ReaderTurnLimiter()) :
    EpubImageTouchFrame(context) {
    private val backgroundScope = CanvasDrawScope()
    private val paperPaint = Paint()
    var pageBackground: Painter? = null
        set(value) {
            if (field === value) return
            cancelTurn()
            field = value
            invalidatePreparedPages()
            invalidate()
        }
    private fun drawPaper(canvas: Canvas) {
        val painter = pageBackground
        if (painter == null) {
            paperPaint.color = settings.resolvedBackground().backgroundArgb
            // drawColor fills the whole clip regardless of translation, erasing the old paper.
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paperPaint)
        } else {
            backgroundScope.draw(
                Density(resources.displayMetrics.density, resources.configuration.fontScale),
                LayoutDirection.Ltr,
                androidx.compose.ui.graphics.Canvas(canvas),
                Size(width.toFloat(), height.toFloat()),
            ) {
                with(painter) { draw(size) }
            }
        }
    }
    var layoutColumns = 1
        set(value) {
            if (field != value) beginLayoutChange()
            field = value
        }
    var settings = ReaderSettings()
        set(value) {
            if (field == value) return
            val contentChanged = field.epubContentSettings() != value.epubContentSettings()
            val changesLayout = (field.pageTurnEffect == ReaderPageTurnEffect.SCROLL) !=
                (value.pageTurnEffect == ReaderPageTurnEffect.SCROLL)
            if (!contentChanged && isTurning) keepPreparedOnRollback = true
            cancelTurn()
            field = value
            if (changesLayout) {
                beginLayoutChange()
            } else if (contentChanged) {
                invalidatePreparedPages()
            }
            prepared.schedule()
        }
    var pagePreparationEnabled = true
        set(value) {
            field = value
            if (value) prepared.schedule() else prepared.stop()
        }
    var nativeTurn: ((Boolean) -> Boolean)? = null
    var canTurn: ((Boolean) -> Boolean)? = null
    var restore: ((EpubLocation) -> Boolean)? = null
    var recover: ((EpubLocation) -> Unit)? = null
    var publish: ((EpubLocation) -> Unit)? = null
    var onUserNavigation: (() -> Unit)? = null
    var selectionActive = false
    private var turnPermit: ReaderTurnLimiter.Permit? = null
    private var gestureBlocked = false
    private var location: EpubLocation? = null
    private var original: EpubLocation? = null
    private var pending: EpubLocation? = null
    private var source: Bitmap? = null
    private var targetReady = false
    private val spareBitmaps = ArrayDeque<Bitmap>(1)
    private var animator: ReaderFrameAnimator? = null
    private var generation = 0
    private var progress = 0f
    private var forward = true
    private var finishing: Boolean? = null
    private var presentationFinished = false
    private var restoring = false

    // Kept independently of bitmaps, even if rollback itself fails or its renderer times out.
    private var recoveryAnchor: EpubLocation? = null
    private var keepPreparedOnRollback = false
    private var rollbackInFlight = false
    private var recoveryRequested = false
    private var rollbackFrom: EpubLocation? = null
    private var discardPointerStream = false
    private var captureInFlight = false
    private var preparingSource = false
    private var sourceOffsets = emptyMap<WebView, Pair<Int, Int>>()
    private val scrollObserver = ViewTreeObserver.OnScrollChangedListener { observeMovedViewport() }
    private var layoutGeneration = 0
    private var obsoleteLayoutViews = emptySet<WebView>()
    private var loadedLayoutViews = emptySet<WebView>()
    private var layoutEventSerial = 0
    private var loadedEventSerial = -1
    private var settledEventSerial = -1
    private var layoutProbeInFlight = false
    private var layoutPendingLocation: EpubLocation? = null
    internal var layoutReady = true
        private set(value) {
            if (field == value) return
            field = value
            onReadyChanged(value)
        }
    internal var writingAxis = EpubWritingAxis.HORIZONTAL
    internal var resourceScrollMode = false

    /** One initial locator may need reapplying after app CSS/fonts replace publisher metrics. */
    internal var restoreInitialPosition: (() -> Boolean)? = null
    internal var fixedLayout = false
    internal var onReadyChanged: (Boolean) -> Unit = {}
    private var downX = 0f
    private var downY = 0f
    private var dragging = false
    private var multiplePointers = false
    private var navigationDownX = 0f
    private var navigationDownY = 0f
    private var navigationMoved = false
    private var scrollEdge = 0
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val overflowGesture = EpubOverflowGesture(slop, ::dispatchTouchEvent)
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shade = Paint()
    private val destination = Rect()
    private var startProgress = 0f
    private var velocity: VelocityTracker? = null
    private var handoffInFlight = false
    private val prepared = EpubPreparedPages(
        this,
        canPrepare = {
            isAttachedToWindow && isShown && hasWindowFocus() && pagePreparationEnabled && layoutReady && !isTurning &&
                recoveryAnchor == null && !resourceScrollMode && !writingAxis.vertical &&
                settings.pageTurnEffect != ReaderPageTurnEffect.NONE &&
                settings.pageTurnEffect != ReaderPageTurnEffect.SCROLL
        },
        visual = { action -> afterVisualState(generation, action) },
        capture = ::snapshot,
    )
    private val watchdog = Runnable { cancelTurn() }
    private val cleanup = Runnable { requestRendererRecovery() }

    internal val isTurning: Boolean get() = preparingSource || source != null

    fun invalidatePreparedPages() {
        keepPreparedOnRollback = false
        prepared.clear(listOfNotNull(source).toSet())
        location?.let(prepared::stable)
    }

    fun beginLayoutChange() {
        invalidatePreparedPages()
        overflowGesture.clear()
        obsoleteLayoutViews = visibleWebViews().toSet()
        loadedLayoutViews = emptySet()
        loadedEventSerial = -1
        settledEventSerial = -1
        layoutProbeInFlight = false
        layoutPendingLocation = null
        layoutGeneration++
        layoutReady = false
    }

    internal fun beginWritingLayoutChange() {
        beginLayoutChange()
        // A writing-mode change can reuse the same WebView. Its loaded/JS/visual fences still apply.
        obsoleteLayoutViews = emptySet()
    }

    /** SDK page-loaded is emitted after queuing its pending locator, unlike isLoaded/pageChanged. */
    fun pageLoaded() {
        val serial = ++layoutEventSerial
        if (layoutReady) return
        probeLoadedPage(layoutGeneration, serial)
    }

    private fun probeLoadedPage(token: Int, serial: Int, attempt: Int = 0) {
        if (token != layoutGeneration || layoutReady || !isAttachedToWindow) return
        fun retryFixedPage() {
            // FXL onPageFinished may arrive before its fitted/centred view becomes visible.
            // Reflowable pages retain their stricter SDK loaded/settled event ordering.
            if (fixedLayout && attempt < 200) postDelayed({ probeLoadedPage(token, serial, attempt + 1) }, 50)
        }
        val views = currentLayoutViews()
        if (views == null) {
            retryFixedPage()
            return
        }
        probeLayout(views) { valid ->
            if (valid && token == layoutGeneration && currentLayoutViews() == views) {
                loadedLayoutViews = views
                loadedEventSerial = serial
                if (resourceScrollMode) settledEventSerial = ++layoutEventSerial
                confirmLayout()
            } else {
                retryFixedPage()
            }
        }
    }

    /** An old debounced pageChanged alone is never evidence that the replacement resource is ready. */
    fun pageSettled(value: EpubLocation? = null) {
        // StateFlow can suppress an equal restored locator; Readium still emits this settled event.
        if (value != null && consumeRecovery(value)) return
        if (!layoutReady && value != null) layoutPendingLocation = value
        settledEventSerial = ++layoutEventSerial
        confirmLayout()
    }

    private fun confirmLayout() {
        if (layoutReady || layoutProbeInFlight || loadedEventSerial < 0 ||
            (if (fixedLayout) settledEventSerial < 0 else settledEventSerial <= loadedEventSerial)
        ) {
            return
        }
        val views = currentLayoutViews() ?: return
        if (views != loadedLayoutViews) return
        layoutProbeInFlight = true
        val token = layoutGeneration
        // A JS reply fences Readium's already queued scrollToPosition before the rendering fence.
        probeLayout(views, waitForAppearance = true) { valid ->
            if (!valid || token != layoutGeneration || currentLayoutViews() != views) {
                if (token == layoutGeneration) {
                    layoutProbeInFlight = false
                    postOnAnimation { if (token == layoutGeneration) confirmLayout() }
                }
            } else {
                if (!restoreInitialLayout(token, views)) completeLayout(token, views)
            }
        }
    }

    private fun restoreInitialLayout(token: Int, views: Set<WebView>): Boolean {
        val restore = restoreInitialPosition ?: return false
        restoreInitialPosition = null
        layoutProbeInFlight = false
        settledEventSerial = -1
        val requested = restore()
        if (requested && resourceScrollMode) {
            views.first().evaluateJavascript("document.readyState") {
                if (token == layoutGeneration && !layoutReady) pageSettled()
            }
        }
        if (!requested) settledEventSerial = ++layoutEventSerial
        return requested
    }

    private fun completeLayout(token: Int, views: Set<WebView>) {
        afterVisualState(generation) {
            if (token != layoutGeneration) return@afterVisualState
            layoutProbeInFlight = false
            if (currentLayoutViews() != views) return@afterVisualState
            layoutReady = true
            traceFirstFrame()
            invalidate()
            obsoleteLayoutViews = emptySet()
            loadedLayoutViews = emptySet()
            val stable = layoutPendingLocation
            layoutPendingLocation = null
            stable?.let(::onLocation)
        }
    }

    private fun currentLayoutViews(): Set<WebView>? = visibleWebViews().toSet()
        .takeIf { views -> views.isNotEmpty() && views.none { it in obsoleteLayoutViews } }

    private fun traceFirstFrame() {
        Perf.mark("epub.layout.ready")
        if (Perf.sink != null && isAttachedToWindow && isHardwareAccelerated) {
            viewTreeObserver.registerFrameCommitCallback { Perf.mark("epub.first-frame.commit") }
        }
    }

    private fun probeLayout(views: Set<WebView>, waitForAppearance: Boolean = false, complete: (Boolean) -> Unit) {
        val mode = if (writingAxis.vertical || settings.pageTurnEffect ==
            ReaderPageTurnEffect.SCROLL
        ) {
            "readium-scroll-on"
        } else {
            "readium-paged-on"
        }
        val script = if (fixedLayout) {
            "document.readyState==='complete' && (!document.fonts || document.fonts.status==='loaded')"
        } else {
            "document.readyState==='complete' && typeof readium!=='undefined' && " +
                "(getComputedStyle(document.documentElement).getPropertyValue('--USER__view').trim()==='" + mode + "'" +
                " || (getComputedStyle(document.body).writingMode.match(/^(vertical|sideways)/) && " +
                "getComputedStyle(document.documentElement).getPropertyValue('--USER__view').trim()===" +
                "'readium-scroll-on'))" +
                if (waitForAppearance) {
                    " && !!document.getElementById('shenread-reader-appearance')" +
                        " && (!document.fonts || document.fonts.status==='loaded')"
                } else {
                    ""
                }
        }
        var remaining = views.size
        var valid = true
        views.forEach { view ->
            view.evaluateJavascript(script) { result ->
                valid = valid && result == "true"
                remaining--
                if (remaining == 0) complete(valid)
            }
        }
    }

    internal fun layoutDiagnostic(): String =
        "ready=$layoutReady epoch=$layoutGeneration loaded=$loadedEventSerial settled=$settledEventSerial " +
            "axis=$writingAxis scroll=$resourceScrollMode probe=$layoutProbeInFlight " +
            "obsolete=" + obsoleteLayoutViews.map(System::identityHashCode) +
            " loadedViews=" + loadedLayoutViews.map(System::identityHashCode) + " " +
            "visible=" + visibleWebViews().joinToString { System.identityHashCode(it).toString() }

    fun onLocation(value: EpubLocation) {
        if (consumeRecovery(value)) return
        if (!layoutReady) {
            layoutPendingLocation = value
            return
        }
        if (!isTurning) {
            location = value
            publish?.invoke(value)
            prepared.stable(value)
            return
        }
        if (preparingSource) return
        pending = value
        if (samePosition(value, original)) return
        if (presentationFinished) {
            complete()
            return
        }
        prepareTarget()
    }

    private fun consumeRecovery(value: EpubLocation): Boolean {
        val saved = recoveryAnchor ?: return false
        if (recoveryRequested) return true
        if (samePosition(value, saved)) {
            // An old original-page notification is not an acknowledgement of a queued rollback.
            if (rollbackInFlight) {
                val token = generation
                afterVisualState(token) {
                    if (token == generation && recoveryAnchor != null && !recoveryRequested) {
                        recoveryAnchor = null
                        location = value
                        val keep = keepPreparedOnRollback
                        release()
                        if (keep) prepared.stable(value) else invalidatePreparedPages()
                    }
                }
            }
        } else if (!samePosition(value, rollbackFrom)) {
            rollbackFrom = value
            requestRollback(saved)
        }
        return true
    }

    private fun requestRollback(saved: EpubLocation) {
        rollbackInFlight = true
        if (restore?.invoke(saved) != true && recoveryAnchor != null) requestRendererRecovery()
    }

    private fun requestRendererRecovery() {
        val saved = recoveryAnchor ?: return
        if (recoveryRequested) return
        recoveryRequested = true
        generation++
        animator?.cancel()
        animator = null
        removeCallbacks(cleanup)
        // Keep covering speculative pixels until the owner replaces this navigator at the anchor.
        recover?.invoke(saved)
    }

    private fun prepareTarget() {
        if (targetReady) {
            if (animator == null) finishing?.let(::settle)
            return
        }
        if (captureInFlight) return
        captureInFlight = true
        val token = generation
        // Readium emits its locator only after the resource has loaded and debounced scrolling.
        // WebView's visual-state callback additionally fences Chromium's rendering of that position.
        val ready = {
            if (token == generation && isTurning && !restoring) {
                captureInFlight = false
                targetReady = true
                invalidate()
                finishing?.let(::settle)
            }
        }
        afterVisualState(token, ready)
    }

    private fun afterVisualState(token: Int, capture: () -> Unit) {
        Perf.mark("epub.visual.request")
        if (!isAttachedToWindow) {
            capture()
            return
        }
        val visible = visibleWebViews()
        var remaining = visible.size
        if (remaining == 0) {
            capture()
        } else {
            visible.forEach { view ->
                view.postVisualStateCallback(
                    token.toLong(),
                    object : WebView.VisualStateCallback() {
                        override fun onComplete(requestId: Long) {
                            remaining--
                            if (remaining == 0) {
                                Perf.mark("epub.visual.ready")
                                capture()
                            }
                        }
                    },
                )
                view.postInvalidateOnAnimation()
            }
        }
    }

    fun turn(next: Boolean): Boolean {
        onUserNavigation?.invoke()
        if (!canStartTurn(next)) return false
        if (resourceScrollMode || writingAxis.vertical || settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL ||
            settings.pageTurnEffect == ReaderPageTurnEffect.NONE
        ) {
            return turnWithoutSnapshot(next)
        }
        return if (begin(next)) {
            finishing = true
            if (targetReady) settle(true)
            true
        } else {
            false
        }
    }

    private fun canStartTurn(next: Boolean): Boolean {
        val stable = layoutReady && !isTurning && !restoring && recoveryAnchor == null
        return stable && turnLimiter.canStart() && canTurn?.invoke(next) != false
    }

    private fun turnWithoutSnapshot(next: Boolean): Boolean {
        val permit = turnLimiter.acquire() ?: return false
        if (writingAxis.vertical) return turnVertical(next, permit)
        val scrollMode =
            resourceScrollMode || writingAxis.vertical || settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL
        val moved = if (scrollMode) scroll(next) else nativeTurn?.invoke(next) == true
        if (!moved) permit.cancel()
        return moved
    }

    private fun turnVertical(next: Boolean, permit: ReaderTurnLimiter.Permit): Boolean {
        val view = visibleWebView()
        if (view == null) {
            permit.cancel()
            return false
        }
        val token = layoutGeneration
        view.evaluateJavascript(EpubVerticalScroll.step(writingAxis.scrollSign(next))) { moved ->
            if (token != layoutGeneration || visibleWebView() !== view) {
                permit.cancel()
            } else if (moved != "true" && nativeTurn?.invoke(next) != true) {
                permit.cancel()
            }
        }
        return true
    }

    private fun begin(next: Boolean): Boolean {
        if (isTurning || restoring || location == null || width <= 0 || height <= 0) return false
        if (canTurn?.invoke(next) == false) return false
        turnPermit = turnLimiter.acquire() ?: return false
        original = location
        pending = null
        forward = next
        progress = 0f
        startProgress = 0f
        finishing = null
        presentationFinished = false
        val token = ++generation
        preparingSource = true
        postDelayed(watchdog, 5_000)
        val start = {
            if (token == generation && preparingSource) {
                source = prepared.current(location) ?: snapshot()
                preparingSource = false
                sourceOffsets = visibleWebViews().associateWith { it.scrollX to it.scrollY }
                if (source == null || nativeTurn?.invoke(next) != true) {
                    release()
                } else {
                    invalidate()
                    observeMovedViewport()
                    if (targetReady) finishing?.let(::settle)
                }
            }
        }
        if (prepared.current(location) != null) start() else afterVisualState(token, start)
        return isTurning
    }

    private fun observeMovedViewport() {
        if (sourceOffsets.isEmpty()) return
        if (!isTurning || preparingSource || restoring || targetReady || captureInFlight) return
        if (visibleWebViews().toSet() == sourceOffsets.keys && sourceOffsets.any { (view, offset) ->
                offset != (view.scrollX to view.scrollY)
            }
        ) {
            prepareTarget()
        }
    }

    private fun snapshot(): Bitmap? = Perf.span("epub.snapshot") { snapshotViewport() }

    /** Reserve footer space inside the paper, keeping its animation and snapshots full-sized. */
    fun setContentInsets(horizontal: Int, bottom: Int, top: Int = 0) {
        setPaperInsets(horizontal, top, horizontal, bottom)
    }

    fun setPaperInsets(left: Int, top: Int, right: Int, bottom: Int) {
        if (paddingLeft == left && paddingRight == right && paddingBottom == bottom && paddingTop == top) return
        // Readium resizes the existing document. Its page-loaded event is only guaranteed for
        // replacement documents, so resetting that handshake here can leave the paper blank.
        cancelTurn()
        invalidatePreparedPages()
        setPadding(left, top, right, bottom)
    }

    private fun snapshotViewport(): Bitmap? {
        val child = getChildAt(0) ?: return null
        if (width <= 0 || height <= 0) return null
        val scale = min(1.0, sqrt(2_000_000.0 / (width.toDouble() * height))).toFloat()
        var allocated: Bitmap? = null
        return try {
            val w = max(1, (width * scale).toInt())
            val h = max(1, (height * scale).toInt())
            (
                spareBitmaps.removeFirstOrNull()?.takeIf { reusable ->
                    (reusable.width == w && reusable.height == h).also { matches ->
                        if (!matches) reusable.recycle()
                    }
                } ?: Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
                )
                .also { bitmap ->
                    allocated = bitmap
                    Canvas(bitmap).apply {
                        scale(scale, scale)
                        drawPaper(this)
                        translate(child.left.toFloat(), child.top.toFloat())
                        child.draw(this)
                    }
                    bitmap.prepareToDraw()
                }
        } catch (_: OutOfMemoryError) {
            allocated?.recycle()
            null
        }
    }

    private fun settle(commit: Boolean) {
        if (!isTurning || restoring) return
        finishing = commit
        if (!targetReady) {
            if (!commit) cancelTurn()
            return
        }
        animator?.cancel()
        val from = progress
        val end = if (commit) 1f else 0f
        val duration = max(1L, (settings.pageTurnDurationMs.coerceIn(100, 600) * abs(end - from)).toLong())
        animator = ReaderFrameAnimator(
            duration,
            update = { fraction ->
                // Smoothstep keeps drag release continuous without a platform animator.
                val eased = fraction * fraction * (3f - 2f * fraction)
                progress = from + (end - from) * eased
                invalidate()
            },
            complete = { if (commit) complete() else cancelTurn() },
        ).also { it.start() }
    }

    private fun complete() {
        presentationFinished = true
        // Presentation can finish before Readium reports a slow locator. Keep the final frame;
        // only its confirmed location is allowed to commit progress.
        val value = pending?.takeUnless { samePosition(it, original) } ?: return
        if (handoffInFlight) return
        handoffInFlight = true
        val token = generation
        afterVisualState(token) {
            if (token == generation && !restoring) {
                // Keep the final target until the underlying WebView has a committed hardware frame.
                val finish = {
                    if (token == generation && !restoring) {
                        publish?.invoke(commitLocation(value))
                    }
                }
                if (isAttachedToWindow && isHardwareAccelerated) {
                    // Include the live child beneath the final snapshot for the handoff frame.
                    handoffReady = true
                    viewTreeObserver.registerFrameCommitCallback { post { finish() } }
                    invalidate()
                } else {
                    finish()
                }
            }
        }
    }

    private var handoffReady = false

    internal fun captureReadingLocation(nativeLocation: EpubLocation?): EpubLocation? {
        if (!layoutReady || selectionActive) return null
        if (restoring || recoveryAnchor != null) return recoveryAnchor ?: location
        if (!isTurning) return nativeLocation ?: location
        if (!presentationFinished || !targetReady || !handoffReady) return original ?: location
        val value = pending?.takeUnless { samePosition(it, original) } ?: return original ?: location
        return commitLocation(value)
    }

    private fun commitLocation(value: EpubLocation): EpubLocation {
        prepared.clear(listOfNotNull(source).toSet())
        release(completed = true)
        location = value
        prepared.stable(value)
        return value
    }

    fun cancelTurn() {
        discardPointerStream = true
        dragging = false
        overflowGesture.clear()
        if (!isTurning || restoring) return
        if (preparingSource) {
            release()
            return
        }
        animator?.cancel()
        animator = null
        restoring = true
        generation++
        handoffInFlight = false
        handoffReady = false
        removeCallbacks(watchdog)
        val saved = original
        recoveryAnchor = saved
        if (saved == null) {
            release()
        } else {
            postDelayed(cleanup, 3_000)
            // Let the outstanding forward/back request arrive before issuing go(original).
            pending?.takeUnless { samePosition(it, saved) }?.let {
                rollbackFrom = it
                requestRollback(saved)
            }
        }
    }

    /** Tools that inspect the live DOM wait for any actual cancelled turn to restore. */
    suspend fun awaitStableViewport(): Boolean {
        cancelTurn()
        return withTimeoutOrNull(5_000) {
            while (isTurning || recoveryAnchor != null) delay(16)
            true
        } ?: false
    }

    fun dispose() {
        overflowGesture.clear()
        layoutGeneration++
        obsoleteLayoutViews = emptySet()
        loadedLayoutViews = emptySet()
        layoutPendingLocation = null
        recoveryAnchor = null
        release()
        prepared.clear()
        discardSpareBitmaps()
        nativeTurn = null
        canTurn = null
        restore = null
        restoreInitialPosition = null
        recover = null
        publish = null
        onUserNavigation = null
    }

    fun abandonForNavigation() {
        recoveryAnchor = null
        release()
        prepared.clear()
    }

    private fun release(completed: Boolean = false) {
        keepPreparedOnRollback = false
        if (!completed) turnPermit?.cancel()
        turnPermit = null
        handoffInFlight = false
        handoffReady = false
        rollbackInFlight = false
        rollbackFrom = null
        recoveryRequested = false
        generation++
        removeCallbacks(watchdog)
        removeCallbacks(cleanup)
        animator?.cancel()
        animator = null
        velocity?.recycle()
        velocity = null
        source?.let(::retainBitmap)
        source = null
        targetReady = false
        original = null
        pending = null
        restoring = false
        captureInFlight = false
        preparingSource = false
        sourceOffsets = emptyMap()
        dragging = false
        progress = 0f
        finishing = null
        presentationFinished = false
        invalidate()
    }

    private fun retainBitmap(bitmap: Bitmap) {
        if (prepared.owns(bitmap)) return
        if (!bitmap.isRecycled && spareBitmaps.isEmpty()) spareBitmaps.addLast(bitmap) else bitmap.recycle()
    }

    private fun discardSpareBitmaps() {
        spareBitmaps.forEach(Bitmap::recycle)
        spareBitmaps.clear()
    }

    private fun scroll(next: Boolean): Boolean = scrollWithinResource(next) || nativeTurn?.invoke(next) == true

    internal fun scrollWithinResource(next: Boolean): Boolean {
        val view = visibleWebView()
        val direction = if (next) 1 else -1
        if (view?.canScrollVertically(direction) == true) {
            view.scrollBy(0, (view.height * .85f * direction).toInt())
            return true
        }
        return false
    }

    private fun visibleWebView(): WebView? = visibleWebViews().maxByOrNull { view ->
        val rect = Rect()
        if (view.getGlobalVisibleRect(rect)) rect.width().toLong() * rect.height() else 0L
    }

    fun canScrollWithinResource(forward: Boolean, rtl: Boolean): Boolean = when {
        writingAxis.vertical -> visibleWebView()?.canScrollHorizontally(writingAxis.scrollSign(forward)) == true
        resourceScrollMode -> visibleWebView()?.canScrollVertically(if (forward) 1 else -1) == true
        else -> visibleWebView()?.canScrollHorizontally(if (forward != rtl) 1 else -1) == true
    }

    private val backGestureGuard = io.shenread.core.common.animation.ReaderBackGestureGuard()

    override fun dispatchGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_SCROLL) onUserNavigation?.invoke()
        return super.dispatchGenericMotionEvent(event)
    }

    override fun dispatchKeyEvent(event: android.view.KeyEvent): Boolean {
        if (event.action == android.view.KeyEvent.ACTION_DOWN && event.keyCode in intArrayOf(
                android.view.KeyEvent.KEYCODE_DPAD_LEFT, android.view.KeyEvent.KEYCODE_DPAD_RIGHT,
                android.view.KeyEvent.KEYCODE_DPAD_UP, android.view.KeyEvent.KEYCODE_DPAD_DOWN,
                android.view.KeyEvent.KEYCODE_PAGE_UP, android.view.KeyEvent.KEYCODE_PAGE_DOWN,
                android.view.KeyEvent.KEYCODE_MOVE_HOME, android.view.KeyEvent.KEYCODE_MOVE_END,
                android.view.KeyEvent.KEYCODE_SPACE,
            )
        ) {
            onUserNavigation?.invoke()
        }
        return super.dispatchKeyEvent(event)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (backGestureGuard.consumes(this, event)) return true
        if (quarantineTouch(event)) return true
        if (!layoutReady) return true
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                navigationDownX = event.x
                navigationDownY = event.y
                navigationMoved = false
            }

            MotionEvent.ACTION_POINTER_DOWN -> onUserNavigation?.invoke()

            MotionEvent.ACTION_MOVE -> if (!navigationMoved &&
                (abs(event.x - navigationDownX) > slop || abs(event.y - navigationDownY) > slop)
            ) {
                navigationMoved = true
                onUserNavigation?.invoke()
            }
        }
        prepared.touch(event)
        if (overflowGesture.handle(event) {
                val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                super.dispatchTouchEvent(cancel)
                cancel.recycle()
            }
        ) {
            return true
        }
        return dispatchPageTouch(event)
    }

    private fun quarantineTouch(event: MotionEvent): Boolean {
        if (restoring || recoveryAnchor != null) {
            discardPointerStream = true
            return true
        }
        if (discardPointerStream) {
            if (event.actionMasked != MotionEvent.ACTION_DOWN) return true
            discardPointerStream = false
        }
        return false
    }

    private fun dispatchPageTouch(event: MotionEvent): Boolean {
        if (dragging || (isTurning && event.actionMasked == MotionEvent.ACTION_DOWN)) {
            return onTouchEvent(event)
        }
        if (intercept(event)) {
            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
            super.dispatchTouchEvent(cancel)
            cancel.recycle()
            return onTouchEvent(event)
        }
        return super.dispatchTouchEvent(event)
    }

    private fun intercept(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            beginGesture(event)
            isTurning
        }

        MotionEvent.ACTION_POINTER_DOWN -> {
            multiplePointers = true
            false
        }

        MotionEvent.ACTION_MOVE -> interceptMove(event)

        else -> false
    }

    private fun beginGesture(event: MotionEvent) {
        val gesture = ++gestureGeneration
        gestureBlocked = false
        downX = event.x
        downY = event.y
        velocity?.recycle()
        velocity = VelocityTracker.obtain().also { it.addMovement(event) }
        startProgress = progress
        multiplePointers = false
        dragging = false
        val web = visibleWebView()
        overflowGesture.begin(event, web)
        scrollEdge = if (writingAxis.vertical) {
            0
        } else {
            when {
                web == null -> 0
                !web.canScrollVertically(1) && !web.canScrollVertically(-1) -> 2
                !web.canScrollVertically(1) -> 1
                !web.canScrollVertically(-1) -> -1
                else -> 0
            }
        }
        if (writingAxis.vertical) {
            web?.evaluateJavascript(EpubVerticalScroll.edge) { edge ->
                if (gesture == gestureGeneration && visibleWebView() === web) scrollEdge = edge.toIntOrNull() ?: 0
            }
        }
    }

    private var gestureGeneration = 0L

    private fun interceptMove(event: MotionEvent): Boolean {
        if (overflowGesture.protectsGesture || selectionActive || multiplePointers || event.pointerCount != 1) {
            return false
        }
        val dx = event.x - downX
        val dy = event.y - downY
        dragging = if (settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL) {
            interceptScrollEdge(dx, dy)
        } else {
            // Own horizontal paging so Readium cannot bypass the effect or request interval.
            abs(dx) > slop
        }
        if (dragging && !isTurning) {
            gestureBlocked = !turnLimiter.canStart()
        }
        return dragging
    }

    private fun interceptScrollEdge(dx: Float, dy: Float): Boolean {
        if (writingAxis.vertical) {
            val motion = -dx * writingAxis.forwardSign
            val edge = if (scrollEdge == 2) (if (motion > 0) 1 else -1) else scrollEdge
            val intercepted = edge != 0 && motion * edge > slop * 3 && abs(dx) > abs(dy)
            if (intercepted) scrollEdge = edge
            return intercepted
        }
        val edge = if (scrollEdge == 2) {
            if (dy < 0) 1 else -1
        } else {
            scrollEdge
        }
        val intercepted = edge != 0 && -dy * edge > slop * 3 && abs(dy) > abs(dx)
        if (intercepted) scrollEdge = edge
        return intercepted
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.pointerCount > 1) {
            multiplePointers = true
            cancelTurn()
            return true
        }
        velocity?.addMovement(event)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                beginGesture(event)
                animator?.cancel()
                animator = null
                if (handoffInFlight) {
                    generation++
                    handoffInFlight = false
                    handoffReady = false
                }
                finishing = null
                presentationFinished = false
                dragging = isTurning
            }

            MotionEvent.ACTION_MOVE -> moveGesture(event)

            MotionEvent.ACTION_UP -> finishGesture(event)

            MotionEvent.ACTION_CANCEL -> {
                dragging = false
                if (isTurning) settle(false)
            }
        }
        return true
    }

    private fun moveGesture(event: MotionEvent) {
        if (!dragging || gestureBlocked || resourceScrollMode || writingAxis.vertical ||
            settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL
        ) {
            return
        }
        val dx = event.x - downX
        if (!isTurning && settings.pageTurnEffect != ReaderPageTurnEffect.NONE) begin(dx < 0)
        progress = (
            startProgress + dx * (if (forward) -1f else 1f) /
                width.coerceAtLeast(1)
            ).coerceIn(0f, 1f)
        invalidate()
    }

    private fun finishGesture(event: MotionEvent) {
        if (dragging && !multiplePointers && !gestureBlocked) {
            val dx = event.x - downX
            val dy = event.y - downY
            val commit = shouldCommit(dx, dy)
            if (isTurning) {
                settle(commit)
            } else if (commit) {
                if (settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL) {
                    turn(scrollEdge > 0)
                } else {
                    turn(writingAxis.gestureForward(dx))
                }
            }
        }
        dragging = false
        velocity?.recycle()
        velocity = null
    }

    private fun shouldCommit(dx: Float, dy: Float): Boolean {
        val expectedForward = if (isTurning) forward else writingAxis.gestureForward(dx)
        return if (settings.pageTurnEffect == ReaderPageTurnEffect.SCROLL) {
            if (writingAxis.vertical) {
                -dx * writingAxis.forwardSign * scrollEdge > width * .08f
            } else {
                -dy * scrollEdge > height * .08f
            }
        } else {
            velocity?.computeCurrentVelocity(1000)
            val speed = (velocity?.xVelocity ?: 0f) * if (expectedForward) -1f else 1f
            val fling = 600f * resources.displayMetrics.density
            if (isTurning) {
                speed > fling || (speed >= -fling && progress > .16f)
            } else {
                abs(dx) > width * .16f && writingAxis.gestureForward(dx) == expectedForward
            }
        }
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0 && (w != oldw || h != oldh)) {
            cancelTurn()
            invalidatePreparedPages()
        }
    }

    override fun onWindowFocusChanged(hasWindowFocus: Boolean) {
        super.onWindowFocusChanged(hasWindowFocus)
        if (hasWindowFocus) {
            prepared.schedule()
        } else {
            cancelTurn()
            discardPointerStream = true
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        viewTreeObserver.addOnScrollChangedListener(scrollObserver)
    }

    override fun onDetachedFromWindow() {
        viewTreeObserver.removeOnScrollChangedListener(scrollObserver)
        cancelTurn()
        release()
        prepared.clear()
        discardSpareBitmaps()
        super.onDetachedFromWindow()
    }

    override fun dispatchDraw(canvas: Canvas) {
        if (!layoutReady) {
            // Chromium needs draw traversal to complete visual fences; keep its pending pixels behind the paper.
            super.dispatchDraw(canvas)
            drawPaper(canvas)
            return
        }
        drawPaper(canvas)
        drawReadyPaper(canvas)
    }

    private fun drawReadyPaper(canvas: Canvas) {
        if (handoffReady) return super.dispatchDraw(canvas)
        val old = source
        if (old == null) return super.dispatchDraw(canvas)
        destination.set(0, 0, width, height)
        if (!targetReady || restoring) {
            // Keep Chromium drawing behind the old paper so visual-state fences can complete.
            super.dispatchDraw(canvas)
            return canvas.drawBitmap(old, null, destination, imagePaint)
        }
        val effect = settings.pageTurnEffect
        val p = progress.coerceIn(0f, 1f)
        val direction = if (forward) 1f else -1f
        canvas.save()
        canvas.clipRect(destination)
        when (effect) {
            ReaderPageTurnEffect.FADE -> {
                super.dispatchDraw(canvas)
                imagePaint.alpha = ((1f - p) * 255).toInt()
                canvas.drawBitmap(old, null, destination, imagePaint)
                imagePaint.alpha = 255
            }

            ReaderPageTurnEffect.SLIDE -> {
                canvas.translate(-direction * p * width, 0f)
                canvas.drawBitmap(old, null, destination, imagePaint)
                canvas.translate(direction * width, 0f)
                drawPaper(canvas)
                super.dispatchDraw(canvas)
            }

            else -> {
                canvas.drawBitmap(old, null, destination, imagePaint)
                canvas.translate(direction * (1f - p) * width, 0f)
                shade.color = Color.argb((55 * sin(p * Math.PI)).toInt(), 0, 0, 0)
                canvas.drawRect(
                    if (forward) -18f else width.toFloat(),
                    0f,
                    if (forward) 0f else width + 18f,
                    height.toFloat(),
                    shade,
                )
                drawPaper(canvas)
                super.dispatchDraw(canvas)
            }
        }
        canvas.restore()
    }
}

private fun samePosition(left: EpubLocation, right: EpubLocation?): Boolean =
    right != null && left.href == right.href &&
        abs((left.progression ?: 0.0) - (right.progression ?: 0.0)) < .00001

private fun ViewGroup.visibleWebViews(): List<WebView> = buildList {
    fun collect(view: View) {
        if (!view.isShown) return
        if (view is WebView && view.getGlobalVisibleRect(Rect())) add(view)
        if (view is ViewGroup) for (index in 0 until view.childCount) collect(view.getChildAt(index))
    }
    collect(this@visibleWebViews)
}
