package io.shenread.core.epub

import android.content.Context
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebView
import kotlin.math.abs

/** Keep the Android touch target; explicitly route edge drags into the outer Compose list. */
internal class EpubScrollFrame(context: Context) : EpubImageTouchFrame(context) {
    var nativeScroll = false
    var userScrolled = false
    var outerDrag: EpubScrollHandoff? = null
    private val config = ViewConfiguration.get(context)
    private val overflow = EpubOverflowGesture(config.scaledTouchSlop, ::dispatchTouchEvent)
    private var startX = 0f
    private var startY = 0f
    private var lastY = 0f
    private var vertical = false
    private var handedOff = false
    private var childGesture = false
    private var protectedGesture = false
    private var tracker: VelocityTracker? = null

    override fun requestDisallowInterceptTouchEvent(disallowIntercept: Boolean) {
        super.requestDisallowInterceptTouchEvent(disallowIntercept && childGesture)
    }

    private val backGestureGuard = io.shenread.core.common.animation.ReaderBackGestureGuard()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (backGestureGuard.consumes(this, event)) return true
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            outerDrag?.cancel()
            startX = event.rawX
            startY = event.rawY
            lastY = event.rawY
            vertical = false
            handedOff = false
            protectedGesture = false
            childGesture = nativeScroll
            tracker?.recycle()
            tracker = VelocityTracker.obtain()
            if (nativeScroll) super.requestDisallowInterceptTouchEvent(true)
            overflow.begin(event, webView(this))
        }
        if (overflow.handle(event) { cancelChild(event) }) {
            recycleTrackerAtEnd(event)
            return true
        }
        tracker?.addMovement(event)
        if (event.pointerCount > 1 || (
                !vertical &&
                    event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()
                )
        ) {
            protectedGesture = true
        }
        if (event.actionMasked == MotionEvent.ACTION_MOVE) move(event)
        if (handedOff) {
            when (event.actionMasked) {
                MotionEvent.ACTION_UP -> {
                    tracker?.computeCurrentVelocity(VELOCITY_UNITS, config.scaledMaximumFlingVelocity.toFloat())
                    val speed = if (protectedGesture) 0f else -(tracker?.yVelocity ?: 0f)
                    outerDrag?.finish(if (abs(speed) >= config.scaledMinimumFlingVelocity) speed else 0f)
                }

                MotionEvent.ACTION_CANCEL -> outerDrag?.cancel()
            }
        }
        val consumed = handedOff || super.dispatchTouchEvent(event)
        recycleTrackerAtEnd(event)
        return consumed
    }

    private fun recycleTrackerAtEnd(event: MotionEvent) {
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            tracker?.recycle()
            tracker = null
            handedOff = false
            childGesture = false
            super.requestDisallowInterceptTouchEvent(false)
        }
    }

    private fun move(event: MotionEvent) {
        val dx = event.rawX - startX
        val dy = event.rawY - startY
        val delta = lastY - event.rawY
        lastY = event.rawY
        if (protectedGesture) {
            childGesture = true
            return
        }
        if (!vertical && abs(dy) > config.scaledTouchSlop && abs(dy) > abs(dx)) vertical = true
        if (!nativeScroll) {
            childGesture = abs(dx) > abs(dy)
            return
        }
        // Do not release interception mid-stream: AndroidView already owns this pointer sequence.
        childGesture = true
        super.requestDisallowInterceptTouchEvent(true)
        if (!vertical) return
        userScrolled = true
        val direction = if (delta > 0) 1 else -1
        if (!handedOff && delta != 0f && webView(this)?.canScrollVertically(direction) == false && outerDrag != null) {
            handedOff = true
            cancelChild(event)
            outerDrag?.start()
            super.requestDisallowInterceptTouchEvent(true)
        }
        if (handedOff) outerDrag?.scrollBy(delta)
    }

    private fun cancelChild(event: MotionEvent) {
        val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
        super.dispatchTouchEvent(cancel)
        cancel.recycle()
    }

    fun release() {
        overflow.clear()
        if (handedOff) outerDrag?.cancel()
        outerDrag = null
        tracker?.recycle()
        tracker = null
    }

    private companion object {
        const val VELOCITY_UNITS = 1000
        fun webView(view: View): WebView? {
            if (view is WebView) return view
            if (view is ViewGroup) for (at in 0 until view.childCount) webView(view.getChildAt(at))?.let { return it }
            return null
        }
    }
}
