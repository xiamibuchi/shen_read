package io.shenread.feature.reader.page

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.icu.text.BreakIterator
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.widget.OverScroller
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.settings.ReaderPageTurnEffect
import kotlinx.coroutines.*
import kotlin.math.abs

/**
 * 自绘分页正文控件。
 *
 * 为什么保留 View 而不是用 Compose 重写：
 * 分页排版依赖 [StaticLayout] 的精确换行与行高，Compose 的 Text 不提供等价的
 * 「按可用高度切页」能力。改用 Compose 会直接牺牲排版精度与翻页稳定性，
 * 因此这里保持 View 体系，由 Compose 侧通过 AndroidView 包裹。
 *
 * 职责边界：
 * - 本控件只做 测量 / 分行 / 分页 / 绘制 / 触摸
 * - 不碰网络、不碰数据库、不认识 Book 或 Chapter
 * 分页计算已抽到 [ReaderPagination]（纯函数，可 JVM 单测）。
 */
class PaginatedTextView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : View(context, attrs, defStyleAttr) {

    /** 排版参数，变化时重新分页。 */
    var style: ReaderStyle = ReaderStyle()
        set(value) {
            if (field == value) return
            if (field.pageContentKey == value.pageContentKey) {
                cancelPageTurn()
                field = value
                invalidate()
                return
            }
            val reflow = field.layoutKey != value.layoutKey
            val enteringContinuous = field.pageTurnEffect != ReaderPageTurnEffect.SCROLL &&
                value.pageTurnEffect == ReaderPageTurnEffect.SCROLL
            turn.clearPrepared()
            scroller.abortAnimation()
            if (reflow && pendingReflowOffset == null) pendingReflowOffset = readingOffset
            field = value
            if (enteringContinuous && !reflow) restoreScrollAnchor()
            if (!reflow) {
                applyStyle()
                layout?.paint?.color = value.textColorArgb
                invalidate()
                return
            }
            invalidatePages()
        }

    var text: String = ""
        set(value) {
            if (field == value) return
            field = value
            turn.clearPrepared()
            scroller.abortAnimation()
            continuousTop = 0f
            currentPage = 0
            readingOffset = 0
            pendingReflowOffset = null
            characterBoundaries = null
            invalidatePages()
        }

    /** 当前页码（0 基）。 */
    var currentPage: Int = 0
        private set

    var pageCount: Int = 0
        private set

    /** 页码变化回调，用于刷新进度条与持久化进度。 */
    var onPageChanged: ((page: Int, total: Int) -> Unit)? = null

    /** Presentation failure leaves the current page and selected effect unchanged. */
    var onPageTurnError: ((String) -> Unit)? = null

    /** 最后一页继续后翻，由宿主决定是否加载下一章。 */
    var onRequestNextChapter: (() -> Unit)? = null

    /** 第一页继续前翻，由宿主决定是否加载上一章。 */
    var onRequestPreviousChapter: (() -> Unit)? = null

    var hasNextChapter = true
    var hasPreviousChapter = true

    /** 一次分页完成后回调（参数为总页数），用于「上一章回来停末页」这类定位。 */
    var onPaginationFinished: ((totalPages: Int) -> Unit)? = null

    /** 待绘制的高亮（章内绝对区间）。 */
    var highlights: List<HighlightOverlay> = emptyList()
        set(value) {
            if (field == value) return
            turn.clearPrepared()
            field = value
            invalidate()
        }

    /** 选区变化（拖动过程中持续回调），null 表示没有选区。 */
    var onSelectionChanged: ((IntRange?) -> Unit)? = null

    /** 选区确定（手指抬起），由宿主决定显示「高亮/复制」操作条。 */
    var onSelectionConfirmed: ((IntRange) -> Unit)? = null

    /** 当前选区（章内绝对区间）。 */
    var selection: IntRange? = null
        private set

    private val selectionPainter = HighlightPainter(resources.displayMetrics.density)
    private val selectionHandles = ReaderSelectionHandles(context)
    private var handleDragging = false
    private var selectionDismissTouch = false
    private var handleShiftX = 0f
    private var handleShiftY = 0f
    private val gestureDetector = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onLongPress(e: MotionEvent) {
                if (dragging) return
                turn.cancel()
                scroller.abortAnimation()
                // 长按进入选择模式：以按下点为锚，先选出所在的一个字，避免「长按了但什么都看不到」
                val offset = offsetAt(e.x, e.y)
                selectionAnchor = offset
                handleShiftX = 0f
                handleShiftY = 0f
                applySelection(offset, offset + 1)
            }
        },
    )

    private var selectionAnchor: Int = -1

    private val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG)
    private var pages: List<IntRange> = emptyList()
    private var columnPages: List<IntRange> = emptyList()
    private val columns: Int get() = if (continuous) 1 else style.columns.coerceIn(1, 2)
    private val gutter: Int get() = if (columns == 2) (32 * resources.displayMetrics.density).toInt() else 0
    private fun columnWidth(): Int = (width - paddingLeft - paddingRight - gutter) / columns
    private var layout: StaticLayout? = null
    private val layoutScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var layoutJob: Job? = null
    private var prefetchJob: Job? = null
    private var layoutGeneration = 0L
    internal var isPaginating = false
        private set
    private var pendingReflowOffset: Int? = null

    // Reflow changes page boundaries, not the user's reading action. Retain this until explicit navigation.
    private var readingOffset = 0
    private var characterBoundaries: BreakIterator? = null

    private var downX = 0f
    private var downY = 0f
    private var lastY = 0f
    private var dragging = false
    private var gestureDirection = 0
    private var continuousTop = 0f
    private var downScrollTop = 0f
    private var ignoreGesture = false
    private var pageTurnFailed = false
    private var velocity: VelocityTracker? = null
    private val scroller = OverScroller(context)
    private val turnLimiter = ReaderTurnLimiter()
    private var pageGestureBlocked = false
    private val turn = TextPageTurn(::postInvalidateOnAnimation, { page ->
        currentPage = page
        readingOffset = currentPageStartOffset()
        clearSelection()
        onPageChanged?.invoke(currentPage, pageCount)
        invalidate()
    }, turnLimiter).apply {
        onFailure = {
            pageTurnFailed = true
            val message = "翻页所需内存不足，请重试，或选择“无”效果。"
            onPageTurnError?.invoke(message) ?: announceForAccessibility(message)
        }
    }
    private val warmPages = Runnable {
        if (dragging || selection != null || continuous) return@Runnable
        if (!isPaginating && !isTurning && animated()) {
            val indices = listOf(currentPage, currentPage + 1, currentPage - 1).filter { it in pages.indices }
            turn.warm(indices, width, height, ::drawPage)
        }
    }
    private val backgroundScope = CanvasDrawScope()
    var pageBackground: Painter? = null
        set(value) {
            if (field !== value) {
                turn.clearPrepared()
                field = value
                invalidate()
            }
        }
    internal val isTurning: Boolean get() = turn.target != null
    internal val continuousScrollOffset: Float get() = continuousTop
    private val continuous: Boolean get() = style.pageTurnEffect == ReaderPageTurnEffect.SCROLL

    private val isSelecting: Boolean get() = selectionAnchor >= 0

    init {
        ReaderLayoutCache.observeMemory(context)
        isClickable = true
        applyStyle()
    }

    private fun applyStyle() {
        paint.textSize = style.textSizePx(resources.displayMetrics)
        // 字距按 em 计算：0 时保持字体默认，不设 0f（那会挤成一坨）
        paint.letterSpacing = style.letterSpacingEm
        paint.color = style.textColor
        paint.typeface = style.typeface
        paint.isAntiAlias = true
    }

    /** Margins belong to the paper so the animated bitmap still covers the complete viewport. */
    fun setContentPadding(left: Int, top: Int, right: Int, bottom: Int) {
        if (paddingLeft == left && paddingTop == top && paddingRight == right && paddingBottom == bottom) return
        cancelPageTurn()
        if (pendingReflowOffset == null) pendingReflowOffset = readingOffset
        setPadding(left, top, right, bottom)
        invalidatePages()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (oldw > 0 && oldh > 0 && pendingReflowOffset == null) pendingReflowOffset = readingOffset
        invalidatePages()
    }

    private fun invalidatePages() {
        removeCallbacks(warmPages)
        turn.clearPrepared()
        scroller.abortAnimation()
        val generation = ++layoutGeneration
        layoutJob?.cancel()
        applyStyle()
        val width = columnWidth()
        val height = height - paddingTop - paddingBottom
        if (width <= 0 || height <= 0 || text.isEmpty()) {
            pages = emptyList()
            pageCount = 0
            layout = null
            isPaginating = false
            invalidate()
            return
        }

        val content = text
        val snapshot = style
        val textPaint = TextPaint(paint)
        isPaginating = true
        layoutJob = layoutScope.launch {
            val (fullLayout, resultPages) = withContext(Dispatchers.Default) {
                ReaderLayoutCache.prepare(content, width, height, textPaint, snapshot)
                    .let { it.layout to it.pages }
            }
            if (generation != layoutGeneration) return@launch
            fullLayout.paint.color = style.textColorArgb
            layout = fullLayout
            columnPages = resultPages
            pages = resultPages.chunked(columns).map { it.first().first..it.last().last }
            isPaginating = false
            pageCount = pages.size
            pendingReflowOffset?.let { currentPage = pageOfOffset(it) }
            pendingReflowOffset = null
            restoreScrollAnchor()
            if (currentPage > pageCount - 1) {
                currentPage = (pageCount - 1).coerceAtLeast(0)
            }
            onPageChanged?.invoke(currentPage, pageCount)
            onPaginationFinished?.invoke(pageCount)
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (isPaginating) {
            drawBackground(canvas)
            return
        }
        if (turn.draw(canvas, width, height)) return
        drawPage(canvas, currentPage)
        selectionHandles.draw(canvas, handles())
        removeCallbacks(warmPages)
        if (!continuous && selection == null) postDelayed(warmPages, PREPARE_IDLE_DELAY_MS)
    }

    private fun drawPage(canvas: Canvas, index: Int) {
        drawBackground(canvas)
        val currentLayout = layout ?: return
        currentLayout.paint.color = style.textColorArgb
        repeat(columns) { column ->
            val range = columnPages.getOrNull(index * columns + column) ?: return@repeat
            drawColumn(canvas, currentLayout, range, column)
        }
    }

    private fun drawBackground(canvas: Canvas) {
        val background = pageBackground
        if (background == null) {
            canvas.drawColor(style.backgroundColorArgb)
        } else {
            backgroundScope.draw(
                Density(resources.displayMetrics.density, resources.configuration.fontScale),
                LayoutDirection.Ltr,
                androidx.compose.ui.graphics.Canvas(canvas),
                Size(width.toFloat(), height.toFloat()),
            ) { with(background) { draw(size) } }
        }
    }

    private fun drawColumn(canvas: Canvas, currentLayout: StaticLayout, range: IntRange, column: Int) {
        val firstLine = currentLayout.getLineForOffset(range.first)
        val left = paddingLeft + column * (columnWidth() + gutter)
        // The remaining viewport may expose part of the next page's first line.
        // Paged drawing stops at the last included line; scrolling keeps the full viewport.
        val bottom = if (continuous) {
            height - paddingBottom
        } else {
            val lastLine = currentLayout.getLineForOffset(range.last)
            minOf(
                height - paddingBottom,
                paddingTop + currentLayout.getLineBottom(lastLine) - currentLayout.getLineTop(firstLine),
            )
        }
        canvas.save()
        canvas.clipRect(
            left,
            paddingTop,
            left + columnWidth(),
            bottom,
        )
        canvas.translate(
            left.toFloat(),
            paddingTop - if (continuous) continuousTop else currentLayout.getLineTop(firstLine).toFloat(),
        )
        // 先画高亮与选区，文字压在上面才可读
        val visible = if (continuous) {
            val lastLine = currentLayout.getLineForVertical((continuousTop + contentHeight()).toInt())
            currentReadingOffset() until currentLayout.getLineEnd(lastLine)
        } else {
            range
        }
        selectionPainter.drawHighlights(canvas, currentLayout, visible, highlights)
        selectionPainter.drawSelection(canvas, currentLayout, selection, SELECTION_COLOR)
        currentLayout.draw(canvas)
        canvas.restore()
    }

    private val backGestureGuard = io.shenread.core.common.animation.ReaderBackGestureGuard()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (handleDragging) {
            handleSelectionTouch(event)
            return true
        }
        if (selectionDismissTouch) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                selectionDismissTouch = false
            }
            return true
        }
        if (handleSelectedTextDown(event)) return true
        if (backGestureGuard.consumes(this, event)) return true
        if (isPaginating) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) ignoreGesture = false
        if (event.pointerCount > 1) return ignoreMultiTouch()
        if (ignoreGesture) return true
        gestureDetector.onTouchEvent(event)
        // 选择模式下触摸完全由选区逻辑接管，不进入翻页分支
        if (isSelecting) {
            handleSelectionTouch(event)
            return true
        }
        return handlePageTouch(event)
    }

    private fun handleSelectedTextDown(event: MotionEvent): Boolean {
        val selected = selection ?: return false
        if (event.actionMasked != MotionEvent.ACTION_DOWN || selectionAnchor >= 0) return false
        val handle = selectionHandles.hit(event.x, event.y, handles())
        if (handle != null) {
            selectionAnchor = if (handle.start) selected.last + 1 else selected.first
            handleShiftX = event.x - handle.anchor.x
            handleShiftY = event.y - (handle.anchor.y - (layout?.paint?.textSize ?: 0f) / 2)
            handleDragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
        } else {
            clearSelection()
            selectionDismissTouch = true
        }
        return true
    }

    private fun ignoreMultiTouch(): Boolean {
        stopMotion()
        ignoreGesture = true
        velocity?.recycle()
        velocity = null
        return true
    }

    private fun handlePageTouch(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_DOWN -> {
            removeCallbacks(warmPages)
            val grabbed = !continuous && turn.grab()
            gestureDetector.setIsLongpressEnabled(!grabbed)
            scroller.abortAnimation()
            velocity?.recycle()
            velocity = VelocityTracker.obtain().also { it.addMovement(event) }
            dragging = grabbed
            pageTurnFailed = false
            pageGestureBlocked = false
            gestureDirection = if (grabbed) turn.direction else 0
            rememberDown(event.x, event.y)
            lastY = event.y
            downScrollTop = continuousTop
            true
        }

        MotionEvent.ACTION_MOVE -> {
            velocity?.addMovement(event)
            handleMove(event)
            true
        }

        MotionEvent.ACTION_UP -> {
            velocity?.addMovement(event)
            velocity?.computeCurrentVelocity(1000)
            if (continuous) releaseScroll(event) else releasePage(event)
            velocity?.recycle()
            velocity = null
            true
        }

        MotionEvent.ACTION_CANCEL -> {
            turn.cancel()
            gestureDetector.setIsLongpressEnabled(true)
            dragging = false
            velocity?.recycle()
            velocity = null
            true
        }

        else -> super.onTouchEvent(event)
    }

    private fun handleSelectionTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_MOVE ->
                // 拖动扩展选区
                applySelection(selectionAnchor, offsetAt(event.x - handleShiftX, event.y - handleShiftY))

            MotionEvent.ACTION_UP -> confirmSelection()

            MotionEvent.ACTION_CANCEL -> clearSelection()
        }
    }

    /** 触摸点 → 章内字符偏移。 */
    internal fun offsetAt(x: Float, y: Float): Int {
        val currentLayout = layout ?: return 0
        val column = ((x - paddingLeft) / (columnWidth() + gutter).coerceAtLeast(1)).toInt().coerceIn(0, columns - 1)
        val range = columnPages.getOrNull(currentPage * columns + column) ?: return text.length
        val firstLine = currentLayout.getLineForOffset(range.first)
        val pageTop = if (continuous) continuousTop.toInt() else currentLayout.getLineTop(firstLine)
        val localY = (y - paddingTop + pageTop).toInt().coerceIn(0, (currentLayout.height - 1).coerceAtLeast(0))
        val line = currentLayout.getLineForVertical(localY)
        val localX = (x - paddingLeft - column * (columnWidth() + gutter)).coerceIn(0f, currentLayout.width.toFloat())
        val offset = selectionPainter.geometry.offset(currentLayout, line, localX)
        return if (continuous) offset.coerceIn(0, text.length) else offset.coerceIn(range.first, range.last + 1)
    }

    internal fun applySelection(anchor: Int, focus: Int) {
        turn.clearPrepared()
        if (text.isEmpty()) return
        val boundaries = characterBoundaries ?: BreakIterator.getCharacterInstance().apply {
            setText(this@PaginatedTextView.text)
            characterBoundaries = this
        }
        val rawStart = minOf(anchor, focus).coerceIn(0, text.lastIndex)
        val rawEnd = maxOf(anchor, focus, rawStart + 1).coerceAtMost(text.length)
        val start = if (boundaries.isBoundary(rawStart)) rawStart else boundaries.preceding(rawStart)
        val end = if (boundaries.isBoundary(rawEnd)) rawEnd else boundaries.following(rawEnd)
        selection = start until end
        onSelectionChanged?.invoke(selection)
        invalidate()
    }

    private fun confirmSelection() {
        handleDragging = false
        parent?.requestDisallowInterceptTouchEvent(false)
        val current = selection
        selectionAnchor = -1
        if (current == null || current.isEmpty()) {
            clearSelection()
        } else {
            onSelectionConfirmed?.invoke(current)
        }
    }

    /** 清空选区（宿主点了「取消」或页面切换时调用）。 */
    fun clearSelection() {
        if (selection != null) turn.clearPrepared()
        handleDragging = false
        selectionAnchor = -1
        selection = null
        onSelectionChanged?.invoke(null)
        invalidate()
    }

    private fun handles(): List<ReaderSelectionHandles.Handle> {
        val selected = selection ?: return emptyList()
        val value = layout ?: return emptyList()
        return listOf(true to selected.first, false to (selected.last + 1)).mapNotNull { (start, offset) ->
            val at = if (start) offset else (offset - 1).coerceAtLeast(0)
            val column =
                (0 until columns).firstOrNull {
                    at in
                        (columnPages.getOrNull(currentPage * columns + it) ?: IntRange.EMPTY)
                }
                    ?: return@mapNotNull null
            val page = columnPages[currentPage * columns + column]
            val line = value.getLineForOffset(at)
            val top = if (continuous) continuousTop.toInt() else value.getLineTop(value.getLineForOffset(page.first))
            val x =
                paddingLeft + column * (columnWidth() + gutter) +
                    selectionPainter.geometry.horizontal(value, line, offset)
            val y = paddingTop + selectionPainter.geometry.bottom(value, line) - top
            if (y < paddingTop || y > height - paddingBottom) null else selectionHandles.handle(x, y, start, width)
        }
    }

    fun selectionHandleCenters(): List<android.graphics.PointF> = handles().map { it.center }

    /** First selected line in window coordinates; the floating action menu stays near the text. */
    fun selectionBoundsInWindow(): android.graphics.Rect? {
        val range = selection ?: return null
        val value = layout ?: return null
        val column = if (continuous) {
            0
        } else {
            (0 until columns).firstOrNull {
                range.first in (columnPages.getOrNull(currentPage * columns + it) ?: IntRange.EMPTY)
            } ?: 0
        }
        val page = columnPages.getOrNull(currentPage * columns + column) ?: range
        val line = value.getLineForOffset(range.first)
        val origin = if (continuous) continuousTop.toInt() else value.getLineTop(value.getLineForOffset(page.first))
        val end = minOf(range.last + 1, value.getLineEnd(line))
        val startX = selectionPainter.geometry.horizontal(value, line, range.first)
        val endX = selectionPainter.geometry.horizontal(value, line, end)
        val location = IntArray(2).also(::getLocationInWindow)
        val x = location[0] + paddingLeft + column * (columnWidth() + gutter)
        val y = location[1] + paddingTop - origin
        return android.graphics.Rect(
            x + minOf(startX, endX).toInt(),
            y + selectionPainter.geometry.top(value, line).toInt(),
            x + maxOf(startX, endX).toInt(),
            y + selectionPainter.geometry.bottom(value, line).toInt(),
        )
    }

    /** 当前页起始字符偏移 —— 加书签时用它，而不是页码。 */
    fun currentPageStartOffset(): Int {
        if (continuous) return currentReadingOffset()
        val page = pages.getOrNull(currentPage) ?: return 0
        return page.first
    }

    /** Stable character anchor for persistence; does not drift backwards on repeated reflow. */
    fun currentReadingOffset(): Int = readingOffset.coerceIn(0, text.length)

    /** 把章内字符偏移换算成页码；用于书签跳转。 */
    fun pageOfOffset(offset: Int): Int {
        val currentLayout = layout ?: return 0
        val clamped = offset.coerceIn(0, currentLayout.text.length)
        val line = currentLayout.getLineForOffset(clamped)
        val pageIndex = pages.indexOfFirst { range ->
            currentLayout.getLineForOffset(range.first) <= line &&
                line <= currentLayout.getLineForOffset(range.last)
        }
        return if (pageIndex >= 0) pageIndex else 0
    }

    private fun rememberDown(x: Float, y: Float) {
        downX = x
        downY = y
    }

    private fun handleUp(upX: Float, upY: Float) {
        val dx = upX - downX
        val dy = upY - downY
        val isTap = abs(dx) < style.tapSlopPx && abs(dy) < style.tapSlopPx
        when {
            dx < -style.swipeThresholdPx -> turnNext()
            dx > style.swipeThresholdPx -> turnPrevious()
            isTap -> handleTap(upX)
        }
    }

    private fun handleTap(x: Float) {
        when {
            x > width * style.nextZoneFraction -> turnNext()
            x < width * style.previousZoneFraction -> turnPrevious()
            else -> performClick()
        }
    }

    override fun performClick(): Boolean = super.performClick()

    private fun animated(): Boolean = style.pageTurnEffect != ReaderPageTurnEffect.NONE

    private fun preparePage(index: Int, direction: Int) {
        if (index !in pages.indices) return
        clearSelection()
        turn.prepare(currentPage, index, direction, style.pageTurnEffect, width, height) { canvas, page ->
            drawPage(canvas, page)
        }
    }

    private fun animatePage(index: Int, direction: Int) {
        if (isTurning) return
        if (!animated()) {
            if (turnLimiter.acquire() == null) return
            seekToPage(index)
            return
        }
        preparePage(index, direction)
        turn.settle(true, style.pageTurnDurationMs, true)
    }

    private fun handleMove(event: MotionEvent) {
        val dx = event.x - downX
        val dy = event.y - downY
        if (continuous) {
            if (abs(dy) > style.tapSlopPx) dragging = true
            if (dragging) {
                parent?.requestDisallowInterceptTouchEvent(true)
                gestureDetector.setIsLongpressEnabled(false)
                scrollToTop(continuousTop + lastY - event.y)
            }
            lastY = event.y
            return
        }
        if (!dragging && abs(dx) > style.tapSlopPx && abs(dx) > abs(dy)) {
            dragging = true
            gestureDetector.setIsLongpressEnabled(false)
            gestureDirection = if (dx < 0f) 1 else -1
            pageGestureBlocked = !turnLimiter.canStart()
            if (animated() && !pageGestureBlocked) preparePage(currentPage + gestureDirection, gestureDirection)
        }
        if (dragging && isTurning) {
            parent?.requestDisallowInterceptTouchEvent(true)
            turn.drag(-dx, width)
        }
    }

    private fun releasePage(event: MotionEvent) {
        gestureDetector.setIsLongpressEnabled(true)
        if (pageTurnFailed || pageGestureBlocked) {
            dragging = false
            return
        }
        if (isTurning) {
            val speed = (velocity?.xVelocity ?: 0f) * gestureDirection
            val complete = speed < -MIN_FLING || (speed <= MIN_FLING && turn.progress >= COMMIT_FRACTION)
            turn.settle(complete, style.pageTurnDurationMs, animated())
        } else if (dragging) {
            val dx = event.x - downX
            when {
                dx < -style.swipeThresholdPx -> turnNext()
                dx > style.swipeThresholdPx -> turnPrevious()
            }
        } else {
            handleUp(event.x, event.y)
        }
        dragging = false
    }

    private fun contentHeight(): Int = (height - paddingTop - paddingBottom).coerceAtLeast(1)
    private fun maxScroll(): Float = ((layout?.height ?: 0) - contentHeight()).coerceAtLeast(0).toFloat()

    private fun restoreScrollAnchor() {
        if (!continuous) return
        val current = layout ?: return
        continuousTop = current.getLineTop(current.getLineForOffset(readingOffset.coerceIn(0, text.length)))
            .toFloat().coerceIn(0f, maxScroll())
    }

    private fun scrollToTop(top: Float) {
        val current = layout ?: return
        val clamped = top.coerceIn(0f, maxScroll())
        if (continuousTop == clamped) return
        continuousTop = clamped
        val offset = current.getLineStart(current.getLineForVertical(clamped.toInt()))
        val changed = readingOffset != offset
        readingOffset = offset
        currentPage = pageOfOffset(offset)
        if (changed) onPageChanged?.invoke(currentPage, pageCount)
        invalidate()
    }

    private fun releaseScroll(event: MotionEvent) {
        gestureDetector.setIsLongpressEnabled(true)
        if (!dragging) {
            handleTap(event.x)
            return
        }
        val dy = event.y - downY
        val speed = -(velocity?.yVelocity ?: 0f)
        when {
            downScrollTop >= maxScroll() && continuousTop >= maxScroll() &&
                dy < -style.swipeThresholdPx && hasNextChapter -> onRequestNextChapter?.invoke()

            downScrollTop <= 0f && continuousTop <= 0f &&
                dy > style.swipeThresholdPx && hasPreviousChapter -> onRequestPreviousChapter?.invoke()

            abs(speed) >= MIN_FLING -> {
                scroller.fling(0, continuousTop.toInt(), 0, speed.toInt(), 0, 0, 0, maxScroll().toInt())
                postInvalidateOnAnimation()
            }
        }
        dragging = false
    }

    private fun scrollByAmount(amount: Float) {
        when {
            amount > 0f && continuousTop >= maxScroll() -> if (hasNextChapter) onRequestNextChapter?.invoke()
            amount < 0f && continuousTop <= 0f -> if (hasPreviousChapter) onRequestPreviousChapter?.invoke()
            else -> scrollToTop(continuousTop + amount)
        }
    }

    override fun computeScroll() {
        if (continuous && scroller.computeScrollOffset()) {
            scrollToTop(scroller.currY.toFloat())
            postInvalidateOnAnimation()
        }
    }

    private fun stopMotion() {
        turn.cancel()
        scroller.abortAnimation()
        dragging = false
        gestureDetector.setIsLongpressEnabled(true)
    }

    /** Cancel a preview or fling before backgrounding without committing its target page. */
    fun cancelPageTurn() {
        stopMotion()
        val now = android.os.SystemClock.uptimeMillis()
        MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0).also {
            gestureDetector.onTouchEvent(it)
            it.recycle()
        }
        velocity?.recycle()
        velocity = null
        ignoreGesture = true
    }

    /** Boundary check for hosts that turn pages without a gesture; unknown pagination still counts as able. */
    fun canTurnNext(): Boolean = pageCount == 0 || !(
        currentPage == pageCount - 1 && !hasNextChapter && (!continuous || continuousTop >= maxScroll())
        )

    fun canTurnPrevious(): Boolean = pageCount == 0 || !(
        currentPage == 0 && !hasPreviousChapter && (!continuous || continuousTop <= 0f)
        )

    /**
     * Turns one page or screen on behalf of auto turn and volume keys.
     * Returns false only at the document boundary; busy pagination accepts the request.
     */
    fun requestNextPage(): Boolean {
        if (!canTurnNext()) return false
        if (!isTurning && !isPaginating) turnNext()
        return true
    }

    fun requestPreviousPage(): Boolean {
        if (!canTurnPrevious()) return false
        if (!isTurning && !isPaginating) turnPrevious()
        return true
    }

    fun turnNext() {
        if (isTurning || isPaginating || pageCount == 0) return
        if (currentPage == pageCount - 1 && !hasNextChapter &&
            (!continuous || continuousTop >= maxScroll())
        ) {
            return
        }
        if (continuous) {
            if (turnLimiter.acquire() == null) return
            scrollByAmount(contentHeight() * SCROLL_VIEWPORT_FRACTION)
            return
        }
        if (currentPage < pageCount - 1) {
            animatePage(currentPage + 1, 1)
        } else if (hasNextChapter && onRequestNextChapter != null && turnLimiter.acquire() != null) {
            onRequestNextChapter?.invoke()
        }
    }

    fun turnPrevious() {
        if (isTurning || isPaginating || pageCount == 0) return
        if (currentPage == 0 && !hasPreviousChapter &&
            (!continuous || continuousTop <= 0f)
        ) {
            return
        }
        if (continuous) {
            if (turnLimiter.acquire() == null) return
            scrollByAmount(-contentHeight() * SCROLL_VIEWPORT_FRACTION)
            return
        }
        if (currentPage > 0) {
            animatePage(currentPage - 1, -1)
        } else if (hasPreviousChapter && onRequestPreviousChapter != null && turnLimiter.acquire() != null) {
            onRequestPreviousChapter?.invoke()
        }
    }

    /** 跳转到指定比例（0f..1f），用于进度条拖动。 */
    fun seekToFraction(fraction: Float) {
        stopMotion()
        if (pageCount == 0) return
        currentPage = (fraction * (pageCount - 1)).toInt().coerceIn(0, pageCount - 1)
        readingOffset = pages[currentPage].first
        restoreScrollAnchor()
        onPageChanged?.invoke(currentPage, pageCount)
        invalidate()
    }

    /** 跳到指定页（书签定位用），越界自动裁到有效范围。 */
    fun seekToPage(index: Int) {
        stopMotion()
        if (pageCount == 0) return
        currentPage = index.coerceIn(0, pageCount - 1)
        readingOffset = pages[currentPage].first
        restoreScrollAnchor()
        onPageChanged?.invoke(currentPage, pageCount)
        invalidate()
    }

    /** Restore an exact character rather than degrading a bookmark to its current page boundary. */
    fun seekToOffset(offset: Int) {
        stopMotion()
        if (pageCount == 0) return
        readingOffset = offset.coerceIn(0, text.length)
        currentPage = pageOfOffset(readingOffset)
        restoreScrollAnchor()
        onPageChanged?.invoke(currentPage, pageCount)
        invalidate()
    }

    /** 新章节加载后跳到末页（上一章回翻时用）。 */
    fun jumpToLastPage() {
        stopMotion()
        if (pageCount == 0) return
        currentPage = pageCount - 1
        readingOffset = pages[currentPage].first
        restoreScrollAnchor()
        onPageChanged?.invoke(currentPage, pageCount)
        invalidate()
    }

    fun prefetch(content: String) {
        prefetchJob?.cancel()
        val width = columnWidth()
        val height = height - paddingTop - paddingBottom
        if (width <= 0 || height <= 0 || content.isEmpty()) return
        val snapshot = style
        val copy = TextPaint(paint)
        prefetchJob = layoutScope.launch(Dispatchers.Default) {
            ReaderLayoutCache.prepare(content, width, height, copy, snapshot)
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(warmPages)
        stopMotion()
        turn.clearPrepared()
        velocity?.recycle()
        velocity = null
        prefetchJob?.cancel()
        ++layoutGeneration
        layoutJob?.cancel()
        isPaginating = false
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        invalidatePages()
    }

    private companion object {
        const val PREPARE_IDLE_DELAY_MS = 120L
        const val SCROLL_VIEWPORT_FRACTION = 0.85f
        const val MIN_FLING = 700f
        const val COMMIT_FRACTION = 0.22f

        /** 选区底色：半透明，避免盖住文字。 */
        val SELECTION_COLOR = Color.argb(80, 0x36, 0x59, 0x4C)
    }
}
