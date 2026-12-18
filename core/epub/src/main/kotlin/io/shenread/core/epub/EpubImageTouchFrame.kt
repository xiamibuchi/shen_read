package io.shenread.core.epub

import android.content.Context
import android.graphics.Rect
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import org.json.JSONTokener
import org.readium.r2.navigator.input.TapEvent
import kotlin.math.abs

internal open class EpubImageTouchFrame(context: Context) : FrameLayout(context) {
    var openHeldImage: ((String, String) -> Boolean)? = null
    private val slop = ViewConfiguration.get(context).scaledTouchSlop
    private val grip = Runnable { findHeldImage() }
    private var downX = 0f
    private var downY = 0f
    private var downTime = 0L
    private var pointerSource = 0
    private var gesture = 0
    private var opened = false
    private var tapAllowed = false
    private var lastTapUp = 0L
    private var imageTapUp = 0L
    private var pendingImageTap: Runnable? = null
    private val doubleTapWindow = ViewConfiguration.getDoubleTapTimeout().toLong()
    private val doubleTapSlop = ViewConfiguration.get(context).scaledDoubleTapSlop.toFloat()

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            clearHold()
            cancelImageTap()
            tapAllowed = !isSecondTap(event)
            lastTapUp = 0L
            opened = false
            downX = event.rawX
            downY = event.rawY
            downTime = event.downTime
            pointerSource = event.source
            if (openHeldImage != null) postDelayed(grip, ViewConfiguration.getLongPressTimeout().toLong())
        } else if (opened) {
            return true
        } else if (event.actionMasked != MotionEvent.ACTION_MOVE ||
            abs(event.rawX - downX) > slop || abs(event.rawY - downY) > slop
        ) {
            clearHold()
            if (tapAllowed && event.actionMasked == MotionEvent.ACTION_UP &&
                event.eventTime - downTime < ViewConfiguration.getLongPressTimeout()
            ) {
                lastTapUp = event.eventTime
                imageTapUp = lastTapUp
            } else {
                cancelImageTap()
            }
        }
        return super.dispatchTouchEvent(event)
    }

    fun onReaderTap(
        event: TapEvent,
        contentWidth: Int,
        rightIsForward: Boolean = true,
        turn: (Boolean) -> Boolean,
        showMenu: (() -> Unit)?,
    ): Boolean {
        if (contentWidth <= 0) return false
        val forward = when {
            event.point.x < contentWidth / 3f -> !rightIsForward
            event.point.x > contentWidth * 2f / 3f -> rightIsForward
            else -> null
        }
        val action: () -> Boolean = if (forward != null) {
            { turn(forward) }
        } else {
            val menu = showMenu ?: return false
            {
                menu()
                true
            }
        }
        return if (event.targetElement == null) action() else deferImageTap(action)
    }

    private fun deferImageTap(action: () -> Boolean): Boolean {
        if (imageTapUp == 0L || pendingImageTap != null) return false
        // Keep the WebView available for a second touch before turning a page or showing the menu.
        val delay = (imageTapUp + doubleTapWindow - SystemClock.uptimeMillis()).coerceAtLeast(0)
        pendingImageTap = Runnable {
            cancelImageTap()
            action()
        }.also { postDelayed(it, delay) }
        return true
    }

    private fun isSecondTap(event: MotionEvent): Boolean {
        val dx = event.rawX - downX
        val dy = event.rawY - downY
        return lastTapUp != 0L && event.eventTime - lastTapUp <= doubleTapWindow &&
            dx * dx + dy * dy <= doubleTapSlop * doubleTapSlop
    }

    private fun cancelImageTap() {
        tapAllowed = false
        imageTapUp = 0L
        pendingImageTap?.let(::removeCallbacks)
        pendingImageTap = null
    }

    private fun clearHold() {
        gesture++
        removeCallbacks(grip)
    }

    private fun findHeldImage() {
        val web = imageWebViewAt(this, downX.toInt(), downY.toInt()) ?: return
        val document = web.url ?: return
        val origin = IntArray(2).also(web::getLocationOnScreen)
        val xFraction = (downX - origin[0]) / web.width
        val yFraction = (downY - origin[1]) / web.height
        val ticket = gesture
        web.evaluateJavascript(
            "(function(){var hit=document.elementFromPoint($xFraction*innerWidth,$yFraction*innerHeight);" +
                "var image=hit&&hit.closest('img');return image&&(image.currentSrc||image.src);})();",
        ) { result ->
            if (gesture != ticket || !web.isAttachedToWindow || web.url != document) return@evaluateJavascript
            val image = runCatching { JSONTokener(result).nextValue() as? String }.getOrNull()
            if (image != null && openHeldImage?.invoke(document, image) == true) {
                opened = true
                cancelImageTap()
                cancelChildTouch()
            }
        }
    }

    private fun cancelChildTouch() {
        val event = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            event.source = pointerSource
            super.dispatchTouchEvent(event)
        } finally {
            event.recycle()
        }
    }

    override fun onDetachedFromWindow() {
        clearHold()
        cancelImageTap()
        lastTapUp = 0L
        super.onDetachedFromWindow()
    }
}

private fun imageWebViewAt(view: View, x: Int, y: Int): WebView? {
    if (!view.isShown) return null
    if (view is WebView) {
        val visible = Rect()
        val onScreen = IntArray(2).also(view::getLocationOnScreen)
        val inWindow = IntArray(2).also(view::getLocationInWindow)
        return view.takeIf {
            it.width > 0 && it.height > 0 && it.getGlobalVisibleRect(visible) &&
                visible.contains(x - onScreen[0] + inWindow[0], y - onScreen[1] + inWindow[1])
        }
    }
    if (view is ViewGroup) {
        for (index in view.childCount - 1 downTo 0) {
            imageWebViewAt(view.getChildAt(index), x, y)?.let { return it }
        }
    }
    return null
}
