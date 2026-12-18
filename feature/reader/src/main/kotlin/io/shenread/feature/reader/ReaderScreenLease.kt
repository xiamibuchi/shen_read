package io.shenread.feature.reader

import io.shenread.core.model.settings.ReaderScreenTimeout
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Foreground-only lease, released to Android rather than altering the global screen timeout. */
internal class ReaderScreenLease(
    private val scope: CoroutineScope,
    private val originallyAwake: Boolean,
    private val keepAwake: (Boolean) -> Unit,
) {
    private var timeout = ReaderScreenTimeout.SYSTEM
    private var active = false
    private var autoTurning = false
    private var pending: Job? = null
    fun configure(value: ReaderScreenTimeout, resumed: Boolean, autoTurn: Boolean = autoTurning) {
        if (timeout == value && active == resumed && autoTurning == autoTurn) return
        timeout = value
        active = resumed
        autoTurning = autoTurn
        restart()
    }
    fun setActive(value: Boolean) = configure(timeout, value)
    fun interaction() {
        if (active && !autoTurning && timeout != ReaderScreenTimeout.SYSTEM) restart()
    }
    private fun restart() {
        pending?.cancel()
        pending = null
        val requested = active && (autoTurning || timeout != ReaderScreenTimeout.SYSTEM)
        keepAwake(originallyAwake || requested)
        if (requested && !autoTurning && timeout.durationMillis > 0) {
            pending = scope.launch {
                delay(timeout.durationMillis)
                keepAwake(originallyAwake)
            }
        }
    }
    fun release() {
        active = false
        pending?.cancel()
        pending = null
        keepAwake(originallyAwake)
    }
}
