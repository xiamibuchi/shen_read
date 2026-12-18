package io.shenread.core.epub

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import io.shenread.core.common.animation.ReaderTurnLimiter
import io.shenread.core.model.book.EpubLocation

internal data class EpubScrollRequest(val location: EpubLocation, val serial: Long, val highlight: Boolean = false)

/** App-owned navigation for the continuous adapter. No third-party navigator leaks into its owner. */
internal class EpubScrollNavigation(initial: EpubLocation, private val accepts: (EpubLocation) -> Boolean) {
    private val turnLimiter = ReaderTurnLimiter()
    var location = initial
    var request by mutableStateOf(EpubScrollRequest(initial, 0))
        private set
    var scroll: ((Boolean) -> Unit)? = null
    var stop: (() -> Unit)? = null
    var snapshot: (suspend () -> EpubLocation?)? = null
    var capture: (() -> EpubLocation?)? = null
    var navigate: ((EpubScrollRequest) -> Unit)? = null
    var intercept: ((EpubLocation, Boolean) -> Boolean)? = null
    var turnSerial by mutableStateOf(0L)
        private set
    fun go(target: EpubLocation, highlight: Boolean = false): Boolean {
        if (!accepts(target)) return false
        if (intercept?.invoke(target, highlight) == true) return true
        val navigateNow = navigate
        if (navigateNow == null) stop?.invoke()
        request = EpubScrollRequest(target, request.serial + 1, highlight)
        navigateNow?.invoke(request)
        return true
    }
    fun turn(forward: Boolean): Boolean {
        val action = scroll ?: return false
        if (turnLimiter.acquire() == null) return false
        turnSerial++
        action(forward)
        return true
    }
    fun clearHighlight() {
        if (request.highlight) request = request.copy(highlight = false)
    }
}
