package io.shenread.feature.reader.page

import android.content.Context
import android.graphics.Canvas
import android.text.StaticLayout
import android.text.TextPaint
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import kotlinx.coroutines.*
import kotlin.math.max
import kotlin.math.min

/** A lazy paragraph block. The parent owns scrolling and inertia, including chapter boundaries. */
internal class ContinuousTextBlockView(context: Context) : View(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var job: Job? = null
    private var layout: StaticLayout? = null
    private var signature: List<Any?>? = null
    private val painter = HighlightPainter(resources.displayMetrics.density)
    private val pendingPaint = TextPaint(TextPaint.ANTI_ALIAS_FLAG)
    private val selectionHandles = ReaderSelectionHandles(context)
    private var handleDragging = false
    private var handleEnd = false
    private var selectionDismissTouch = false
    private var handleShiftX = 0f
    private var handleShiftY = 0f
    private var selection: IntRange? = null
    private var selectionStart = -1
    var content = ""
        private set
    private var style = ReaderStyle()
    var highlights = emptyList<HighlightOverlay>()
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }
    var onReady: (() -> Unit)? = null
    var onSelection: ((IntRange) -> Unit)? = null
    var onSelectionCleared: (() -> Unit)? = null
    val ready get() = layout != null && job?.isActive != true
    private val gestures = GestureDetector(
        context,
        object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapUp(e: MotionEvent): Boolean {
                performClick()
                return true
            }
            override fun onLongPress(e: MotionEvent) {
                if (!ready || content.isEmpty()) return
                parent.requestDisallowInterceptTouchEvent(true)
                selectionStart = offset(e.x, e.y).coerceAtMost(content.lastIndex)
                handleShiftX = 0f
                handleShiftY = 0f
                selection = selectionStart..selectionStart
                invalidate()
            }
        },
    )

    init {
        ReaderLayoutCache.observeMemory(context)
    }

    fun bind(text: String, value: ReaderStyle) {
        val paintChanged = style.textColorArgb != value.textColorArgb
        content = text
        style = value
        val preparing = prepare(width)
        layout?.paint?.color = value.textColorArgb
        if (preparing || paintChanged) invalidate()
    }

    private fun prepare(width: Int): Boolean {
        if (width <= 0) return false
        val size = style.textSizePx(resources.displayMetrics)
        val locales = resources.configuration.locales
        val key = listOf(content, width, style.continuousLayoutKey, size, locales.toLanguageTags())
        if (key == signature) return false
        signature = key
        job?.cancel()
        layout = null
        clearSelection()
        val text = content
        val snapshot = style
        val paint = TextPaint(TextPaint.ANTI_ALIAS_FLAG).apply {
            textSize = size
            textLocales = locales
            typeface = snapshot.typeface
            letterSpacing = snapshot.letterSpacingEm
            color = snapshot.textColorArgb
        }
        val cached = ReaderLayoutCache.cached(text, width, CONTINUOUS_LAYOUT_HEIGHT, paint, snapshot)
        if (cached != null) {
            showLayout(key, cached.layout)
            return true
        }
        job = scope.launch {
            val result = withContext(Dispatchers.Default) {
                ReaderLayoutCache.prepare(text, width, CONTINUOUS_LAYOUT_HEIGHT, paint, snapshot).layout
            }
            showLayout(key, result)
        }
        return true
    }

    private fun showLayout(key: List<Any?>, result: StaticLayout) {
        if (signature != key) return
        layout = result
        result.paint.color = style.textColorArgb
        requestLayout()
        invalidate()
        post { if (signature == key) onReady?.invoke() }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val width = MeasureSpec.getSize(widthMeasureSpec)
        prepare(width)
        val value = layout
        val height = if (value != null && content.endsWith('\n') &&
            value.getLineStart(value.lineCount - 1) == content.length
        ) {
            value.getLineTop(value.lineCount - 1)
        } else {
            value?.height
        }
        setMeasuredDimension(
            width,
            max(1, height ?: (PLACEHOLDER_HEIGHT_DP * resources.displayMetrics.density).toInt()),
        )
    }

    override fun onDraw(canvas: Canvas) {
        val value = layout
        if (value == null) {
            if (content.isNotEmpty()) drawPendingText(canvas)
            return
        }
        painter.drawHighlights(canvas, value, content.indices, highlights)
        painter.drawSelection(canvas, value, selection, SELECTION_COLOR)
        value.draw(canvas)
        selectionHandles.draw(canvas, handles())
    }

    private fun drawPendingText(canvas: Canvas) {
        pendingPaint.textSize = style.textSizePx(resources.displayMetrics)
        pendingPaint.color = style.textColorArgb
        pendingPaint.alpha = PENDING_TEXT_ALPHA
        canvas.drawText("正在排版…", 0f, (height - pendingPaint.ascent() - pendingPaint.descent()) / 2, pendingPaint)
    }

    fun offsetAtTop(y: Int): Int {
        val value = layout ?: return 0
        return value.getLineStart(value.getLineForVertical(y.coerceAtLeast(0))).coerceIn(0, content.length)
    }

    fun topAtOffset(offset: Int): Int {
        val value = layout ?: return 0
        return value.getLineTop(value.getLineForOffset(offset.coerceIn(0, content.length)))
    }

    private fun offset(x: Float, y: Float): Int {
        val value = layout ?: return 0
        return painter.geometry.offset(value, value.getLineForVertical(y.toInt()), x).coerceIn(0, content.length)
    }

    private val backGestureGuard = io.shenread.core.common.animation.ReaderBackGestureGuard()

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (selectionDismissTouch) {
            if (event.actionMasked == MotionEvent.ACTION_UP ||
                event.actionMasked == MotionEvent.ACTION_CANCEL
            ) {
                selectionDismissTouch = false
            }
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN && selection != null && selectionStart < 0) {
            val handle = selectionHandles.hit(event.x, event.y, handles())
            if (handle != null) {
                selectionStart = if (handle.start) selection!!.last else selection!!.first
                handleShiftX = event.x - handle.anchor.x
                handleShiftY = event.y - (handle.anchor.y - (layout?.paint?.textSize ?: 0f) / 2)
                handleDragging = true
                handleEnd = !handle.start
                parent?.requestDisallowInterceptTouchEvent(true)
            } else {
                clearSelection()
                selectionDismissTouch = true
            }
            return true
        }
        if (backGestureGuard.consumes(this, event)) return true
        if (!handleDragging) gestures.onTouchEvent(event)
        if (selectionStart >= 0) {
            val raw = offset(event.x - handleShiftX, event.y - handleShiftY)
            val end = (if (handleDragging && handleEnd) raw - 1 else raw).coerceIn(0, content.lastIndex)
            selection = min(selectionStart, end)..max(selectionStart, end)
            invalidate()
            if (event.actionMasked == MotionEvent.ACTION_UP) {
                selection?.let { onSelection?.invoke(it) }
                selectionStart = -1
                handleDragging = false
                parent.requestDisallowInterceptTouchEvent(false)
            } else if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
                clearSelection()
            }
        }
        return true
    }

    override fun performClick(): Boolean = super.performClick()

    fun selectionBoundsInWindow(): android.graphics.Rect? {
        val range = selection ?: return null
        val value = layout ?: return null
        val line = value.getLineForOffset(range.first)
        val end = minOf(range.last + 1, value.getLineEnd(line))
        val startX = painter.geometry.horizontal(value, line, range.first)
        val endX = painter.geometry.horizontal(value, line, end)
        val location = IntArray(2).also(::getLocationInWindow)
        return android.graphics.Rect(
            location[0] + minOf(startX, endX).toInt(),
            location[1] + painter.geometry.top(value, line).toInt(),
            location[0] + maxOf(startX, endX).toInt(),
            location[1] + painter.geometry.bottom(value, line).toInt(),
        )
    }

    fun clearSelection() {
        handleDragging = false
        selectionStart = -1
        selection = null
        invalidate()
        parent?.requestDisallowInterceptTouchEvent(false)
        onSelectionCleared?.invoke()
    }

    private fun handles(): List<ReaderSelectionHandles.Handle> {
        val selected = selection ?: return emptyList()
        val value = layout ?: return emptyList()
        return listOf(true to selected.first, false to (selected.last + 1)).map { (start, offset) ->
            val at = if (start) offset else (offset - 1).coerceAtLeast(0)
            val line = value.getLineForOffset(at)
            selectionHandles.handle(
                painter.geometry.horizontal(value, line, offset),
                painter.geometry.bottom(value, line),
                start,
                width,
            )
        }
    }
    fun selectionHandleCenters(): List<android.graphics.PointF> = handles().map { it.center }

    fun release() {
        job?.cancel()
        scope.cancel()
    }
}

private const val PLACEHOLDER_HEIGHT_DP = 48
private const val PENDING_TEXT_ALPHA = 153
private const val CONTINUOUS_LAYOUT_HEIGHT = Int.MAX_VALUE / 4
private const val SELECTION_COLOR = 0x5036594C
