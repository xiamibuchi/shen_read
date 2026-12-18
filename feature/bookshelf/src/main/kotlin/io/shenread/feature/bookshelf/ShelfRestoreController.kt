package io.shenread.feature.bookshelf

import io.shenread.core.data.repository.BookshelfBackupRepository
import io.shenread.core.model.book.ShelfRestoreChoice
import io.shenread.core.model.book.ShelfRestorePlan
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The plan stays in the ViewModel across configuration changes; execution takes an immutable copy. */
internal class ShelfRestoreController(
    private val scope: CoroutineScope,
    private val repository: BookshelfBackupRepository,
    private val message: (String) -> Unit,
    private val migrate: suspend (io.shenread.core.model.book.BookId, io.shenread.core.model.book.Book) -> Unit,
) {
    private val state = MutableStateFlow<ShelfRestorePlan?>(null)
    val preview = state.asStateFlow()
    private val running = MutableStateFlow(false)
    val busy = running.asStateFlow()
    private var job: Job? = null
    private val pauseRequested = java.util.concurrent.atomic.AtomicBoolean(false)
    private var generation = 0L

    fun prepare(uri: String) = work {
        state.value?.let { repository.discardRestore(it.token) }
        state.value = null
        state.value = repository.prepareRestore(uri)
    }

    fun restore(choices: List<ShelfRestoreChoice>) {
        if (running.value) return
        val selected = state.value ?: return
        val ticket = generation
        pauseRequested.set(false)
        val frozen = choices.toList()
        work {
            try {
                message(repository.commitRestore(selected.token, frozen, migrate, pauseRequested::get))
            } catch (paused: io.shenread.core.model.book.ShelfRestorePaused) {
                if (generation == ticket) {
                    state.value = paused.plan
                    message(requireNotNull(paused.message))
                } else {
                    repository.discardRestore(paused.plan.token)
                }
            } finally {
                if (state.value?.token == selected.token) state.value = null
                repository.discardRestore(selected.token)
            }
        }
    }

    fun pause() {
        pauseRequested.set(true)
    }

    // A provider can throw arbitrary IO/decoder failures; the user receives the actual outcome.
    @Suppress("TooGenericExceptionCaught")
    private fun work(action: suspend () -> Unit) {
        if (running.value) return
        running.value = true
        job = scope.launch {
            try {
                action()
            } catch (error: CancellationException) {
                message("恢复已停止；已提交的图书与迁移会保留，重新选择备份可继续")
                throw error
            } catch (error: Exception) {
                message(error.message ?: "恢复失败，请重新选择备份")
            } finally {
                running.value = false
            }
        }
    }

    fun cancel() {
        generation++
        job?.cancel()
        val selected = state.value
        state.value = null
        if (selected != null) {
            // Cleanup must survive the owning ViewModel being cleared.
            CoroutineScope(Dispatchers.IO).launch { repository.discardRestore(selected.token) }
        }
    }
}
