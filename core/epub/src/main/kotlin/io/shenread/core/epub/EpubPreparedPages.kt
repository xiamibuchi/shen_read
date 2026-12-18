package io.shenread.core.epub

import android.graphics.Bitmap
import android.view.MotionEvent
import android.view.View
import io.shenread.core.model.book.EpubLocation

/** One stable viewport only. Preparation has no navigation, rollback or touch replay capability. */
internal class EpubPreparedPages(
    private val view: View,
    private val canPrepare: () -> Boolean,
    private val visual: (() -> Unit) -> Unit,
    private val capture: () -> Bitmap?,
) {
    data class Page(val location: EpubLocation, val bitmap: Bitmap)
    private var current: Page? = null
    private var stable: EpubLocation? = null
    private var epoch = 0
    private var touching = false
    private var selectionPossible = false
    private var capturing = false
    private val idle = Runnable { warm() }

    fun current(location: EpubLocation?): Bitmap? = current?.takeIf { same(it.location, location) }?.bitmap
    fun owns(bitmap: Bitmap): Boolean = current?.bitmap === bitmap

    fun stable(value: EpubLocation) {
        if (!same(stable, value)) clear()
        stable = value
        schedule()
    }

    fun schedule() {
        view.removeCallbacks(idle)
        if (!touching && !selectionPossible && current == null && !capturing) {
            @Suppress("MagicNumber")
            view.postDelayed(idle, 500)
        }
    }

    fun warm() {
        if (capturing || touching || selectionPossible || !canPrepare()) return
        val value = stable ?: return
        if (current(value) != null) return
        val token = epoch
        capturing = true
        visual {
            if (token == epoch) {
                capturing = false
                if (!touching && !selectionPossible && canPrepare() && same(stable, value)) {
                    capture()?.let { put(value, it) }
                }
            }
        }
    }

    /** Input always reaches the real reader immediately; it only disarms an idle capture. */
    fun touch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touching = true
                stop()
            }

            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                touching = false
                if (event.eventTime - event.downTime >= android.view.ViewConfiguration.getLongPressTimeout()) {
                    selectionPossible = true
                }
                schedule()
            }
        }
    }

    fun stop() {
        epoch++
        capturing = false
        view.removeCallbacks(idle)
    }

    fun put(value: EpubLocation, bitmap: Bitmap) {
        clear(setOf(bitmap))
        stable = value
        current = Page(value, bitmap)
    }

    fun clear(preserve: Set<Bitmap> = emptySet()) {
        stop()
        current?.bitmap?.takeUnless { it in preserve }?.recycle()
        current = null
        stable = null
        touching = false
        selectionPossible = false
    }
}

private fun same(left: EpubLocation?, right: EpubLocation?): Boolean = left != null && right != null &&
    left.href == right.href &&
    kotlin.math.abs((left.progression ?: 0.0) - (right.progression ?: 0.0)) < POSITION_EPSILON

private const val POSITION_EPSILON = .00001
