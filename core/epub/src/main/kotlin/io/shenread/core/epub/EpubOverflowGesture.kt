package io.shenread.core.epub

import android.view.MotionEvent
import android.view.ViewConfiguration
import android.webkit.WebView
import kotlin.math.abs

/** Owns only horizontal drags inside overflowing HTML containers, before SDK page gestures. */
internal class EpubOverflowGesture(private val slop: Int, private val replay: (MotionEvent) -> Boolean) {
    private var serial = 0
    private var web: WebView? = null
    private var startX = 0f
    private var startY = 0f
    private var offset = 0f
    private var available = false
    private var active = false
    private var scheduled = false
    private var probing = false
    private var queuedMove: MotionEvent? = null
    private var queuedEnd: MotionEvent? = null
    private var timeout: Runnable? = null
    val protectsGesture: Boolean get() = probing || available

    fun begin(event: MotionEvent, view: WebView?) {
        clear()
        serial++
        web = view
        startX = event.rawX
        startY = event.rawY
        available = false
        active = false
        if (view == null || view.width <= 0 || view.height <= 0) return
        val ticket = serial
        probing = true
        timeout = Runnable { completeProbe(ticket, false) }.also { view.postDelayed(it, PROBE_TIMEOUT_MS) }
        val origin = IntArray(2)
        view.getLocationOnScreen(origin)
        val x = (event.rawX - origin[0]) / view.width
        val y = (event.rawY - origin[1]) / view.height
        view.evaluateJavascript(
            "(function(){var e=document.elementFromPoint(" + x + "*innerWidth," + y +
                "*innerHeight);e=e&&e.closest('.shenread-reader-overflow');" +
                "window.__shenreadOverflowGesture=e?{element:e,left:e.scrollLeft}:null;" +
                "return !!(e&&e.scrollWidth>e.clientWidth);})();",
        ) { completeProbe(ticket, it == "true") }
    }

    fun clear() {
        serial++
        timeout?.let { web?.removeCallbacks(it) }
        timeout = null
        queuedMove?.recycle()
        queuedEnd?.recycle()
        queuedMove = null
        queuedEnd = null
        probing = false
        available = false
        active = false
        scheduled = false
        web = null
    }

    private fun completeProbe(ticket: Int, result: Boolean) {
        if (ticket != serial || !probing) return
        probing = false
        available = result
        timeout?.let { web?.removeCallbacks(it) }
        timeout = null
        val events = listOfNotNull(queuedMove, queuedEnd)
        queuedMove = null
        queuedEnd = null
        events.forEach { event ->
            try {
                replay(event)
            } finally {
                event.recycle()
            }
        }
    }

    private fun defer(event: MotionEvent): Boolean = when (event.actionMasked) {
        MotionEvent.ACTION_MOVE -> {
            queuedMove?.recycle()
            queuedMove = MotionEvent.obtain(event)
            true
        }

        MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
            queuedEnd?.recycle()
            queuedEnd = MotionEvent.obtain(event)
            true
        }

        else -> {
            completeProbe(serial, false)
            false
        }
    }

    /** [cancelChild] is called once, so Readium cannot also turn the publication page. */
    fun handle(event: MotionEvent, cancelChild: () -> Unit): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) return false
        if (probing) return defer(event)
        if (!active && event.pointerCount > 1) available = false
        if (!active && event.eventTime - event.downTime >= ViewConfiguration.getLongPressTimeout()) available = false
        val dx = event.rawX - startX
        val dy = event.rawY - startY
        if (!active && available && event.actionMasked == MotionEvent.ACTION_MOVE &&
            abs(dx) > slop && abs(dx) > abs(dy)
        ) {
            active = true
            cancelChild()
        }
        if (!active) return false
        if (event.actionMasked == MotionEvent.ACTION_MOVE || event.actionMasked == MotionEvent.ACTION_UP) {
            offset = dx
            scheduleScroll()
        }
        return true
    }

    private fun scheduleScroll() {
        val view = web ?: return
        if (scheduled) return
        scheduled = true
        val ticket = serial
        view.postOnAnimation {
            scheduled = false
            if (ticket == serial) {
                view.evaluateJavascript(
                    "(function(){var g=window.__shenreadOverflowGesture;if(g&&g.element.isConnected)" +
                        "g.element.scrollLeft=g.left-(" + offset + "/" + view.width + "*innerWidth);})();",
                    null,
                )
            }
        }
    }

    private companion object {
        const val PROBE_TIMEOUT_MS = 150L
    }
}
