package io.shenread.core.epub

import android.content.Context
import android.graphics.Rect
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.recyclerview.widget.RecyclerView
import kotlin.math.abs

/** A single native scroll/velocity owner. Selection and horizontal rich content retain touch. */
internal class EpubFlowRecycler(context: Context) : RecyclerView(context) {
    var protected: () -> Boolean = { false }
    var touched: () -> Unit = {}
    var draggedForward: () -> Unit = {}
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private var x = 0f
    private var y = 0f
    private var lastY = 0f
    private var horizontal = false
    private val backGestureGuard = io.shenread.core.common.animation.ReaderBackGestureGuard()
    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (backGestureGuard.consumes(this, event)) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            lastY = event.y
            touched()
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE && event.pointerCount == 1) {
            if (!protected() && !horizontal && event.y < lastY && y - event.y > slop &&
                y - event.y > abs(event.x - x)
            ) {
                draggedForward()
            }
            lastY = event.y
        }
        return super.dispatchTouchEvent(event)
    }
    override fun onInterceptTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            x = event.x
            y = event.y
            horizontal = false
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE && abs(event.x - x) > slop &&
            abs(event.x - x) > abs(event.y - y)
        ) {
            horizontal = true
        }
        return if (protected() || horizontal || event.pointerCount > 1) false else super.onInterceptTouchEvent(event)
    }
    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        super.requestDisallowInterceptTouchEvent(disallowIntercept && (protected() || horizontal))
    }

    // Chromium focus/selection rectangles are local to its scrolling DOM, not the logical row.
    // Let WebView scroll internally; the selection-exit handoff adopts that offset explicitly.
    override fun requestChildRectangleOnScreen(child: android.view.View, rect: Rect, immediate: Boolean) = false
}
