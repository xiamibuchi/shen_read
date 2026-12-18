package io.shenread.core.common.animation

import android.app.Activity
import android.content.ContextWrapper
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import kotlin.math.abs

private const val MIN_BACK_SWIPE_DP = 48
private const val MAX_BACK_SWIPE_DURATION_MS = 1_500L

/** The system can cancel a back swipe only after an app has already started dragging. */
class ReaderBackGestureGuard {
    private var reserved = false
    private var fromLeft = false
    private var downX = 0f
    private var downY = 0f

    fun consumes(view: View, event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            val root = view.rootView
            val origin = IntArray(2)
            root.getLocationOnScreen(origin)
            val fallback = 24 * view.resources.displayMetrics.density
            val insets = if (android.os.Build.VERSION.SDK_INT >= 30) {
                root.rootWindowInsets?.getInsets(WindowInsets.Type.systemGestures())
            } else if (android.os.Build.VERSION.SDK_INT >= 29) {
                root.rootWindowInsets?.systemGestureInsets
            } else {
                null
            }
            val x = event.rawX - origin[0]
            fromLeft = x < maxOf(fallback, insets?.left?.toFloat() ?: 0f)
            reserved = fromLeft ||
                x >= root.width - maxOf(fallback, insets?.right?.toFloat() ?: 0f)
            downX = event.rawX
            downY = event.rawY
        }
        val result = reserved
        if (reserved && event.actionMasked == MotionEvent.ACTION_UP) {
            val dx = event.rawX - downX
            val inward = if (fromLeft) dx else -dx
            if (inward >= MIN_BACK_SWIPE_DP * view.resources.displayMetrics.density &&
                abs(event.rawY - downY) < inward / 2 &&
                event.eventTime - event.downTime < MAX_BACK_SWIPE_DURATION_MS
            ) {
                // Immersive/OEM windows can leave this stream with the app. Forward a completed
                // inward swipe to the same back dispatcher. A system-owned swipe sends CANCEL,
                // so it never reaches this branch or causes a second return.
                requestBack(view)
            }
        }
        if (event.actionMasked == MotionEvent.ACTION_UP ||
            event.actionMasked == MotionEvent.ACTION_CANCEL
        ) {
            reserved = false
        }
        return result
    }

    @Suppress("DEPRECATION") // ComponentActivity forwards this virtual call to its back dispatcher.
    private fun requestBack(view: View) {
        generateSequence(view.context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().firstOrNull()?.onBackPressed()
    }
}
