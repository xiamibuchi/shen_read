package io.shenread.core.common.performance

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first

/** Disposable work starts after readers have displayed their first page, never before it. */
class ReaderStartupGate(
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
    private val quietMillis: Long = 500,
) {
    private val pending = MutableStateFlow(0)

    @Synchronized fun begin(): AutoCloseable {
        pending.value++
        var closed = false
        return AutoCloseable {
            synchronized(this) {
                if (!closed) {
                    closed = true
                    pending.value--
                }
            }
        }
    }

    suspend fun awaitReady() {
        pending.first { it == 0 }
    }

    suspend fun awaitIdle() {
        do {
            awaitReady()
            delay(quietMillis)
        } while (pending.value != 0)
    }

    fun defer(action: suspend () -> Unit): Job = scope.launch {
        awaitIdle()
        action()
    }
}

val readerStartupWork = ReaderStartupGate()
